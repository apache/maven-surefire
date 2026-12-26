/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.plugin.surefire;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.apache.commons.io.FileUtils;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.ArtifactHandler;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.artifact.versioning.VersionRange;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Exclusion;
import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugin.surefire.booterclient.Platform;
import org.apache.maven.plugin.surefire.log.PluginConsoleLogger;
import org.apache.maven.project.MavenProject;
import org.apache.maven.surefire.api.suite.RunResult;
import org.apache.maven.surefire.api.testset.RunOrderParameters;
import org.apache.maven.surefire.api.testset.TestListResolver;
import org.apache.maven.surefire.api.util.DefaultScanResult;
import org.apache.maven.surefire.api.util.RunOrder;
import org.apache.maven.surefire.booter.ClassLoaderConfiguration;
import org.apache.maven.surefire.booter.Classpath;
import org.apache.maven.surefire.booter.ModularClasspathConfiguration;
import org.apache.maven.surefire.booter.ProviderConfiguration;
import org.apache.maven.surefire.booter.StartupConfiguration;
import org.apache.maven.surefire.extensions.ForkNodeFactory;
import org.apache.maven.surefire.providerapi.ProviderInfo;
import org.apache.maven.toolchain.Toolchain;
import org.assertj.core.api.Assertions;
import org.codehaus.plexus.languages.java.jpms.JavaModuleDescriptor;
import org.codehaus.plexus.languages.java.jpms.LocationManager;
import org.codehaus.plexus.languages.java.jpms.ResolvePathRequest;
import org.codehaus.plexus.languages.java.jpms.ResolvePathResult;
import org.codehaus.plexus.languages.java.jpms.ResolvePathsRequest;
import org.codehaus.plexus.languages.java.jpms.ResolvePathsResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ModuleVisitor;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;

import static java.io.File.separatorChar;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.write;
import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;
import static java.util.Collections.emptyMap;
import static java.util.Collections.singleton;
import static java.util.Collections.singletonList;
import static java.util.Collections.singletonMap;
import static org.apache.maven.artifact.ArtifactUtils.artifactMapByVersionlessId;
import static org.apache.maven.artifact.versioning.VersionRange.createFromVersion;
import static org.apache.maven.artifact.versioning.VersionRange.createFromVersionSpec;
import static org.apache.maven.surefire.shared.lang3.JavaVersion.JAVA_9;
import static org.apache.maven.surefire.shared.lang3.JavaVersion.JAVA_RECENT;
import static org.apache.maven.surefire.shared.lang3.SystemUtils.IS_OS_WINDOWS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.codehaus.plexus.languages.java.jpms.ModuleNameSource.MODULEDESCRIPTOR;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Test for {@link AbstractSurefireMojo}.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class AbstractSurefireMojoTest {

    @TempDir
    Path tempFolder;

    @Mock
    private ArtifactHandler handler;

    private final Mojo mojo = new Mojo();

    @BeforeEach
    public void setupMojo() {
        Artifact mojoArtifact = mojo.getMojoArtifact();

        mojo.setProperties(new Properties());

        mojo.setPluginArtifactMap(new LinkedHashMap<>());
        mojo.getPluginArtifactMap().put(mojoArtifact.getGroupId() + ":" + mojoArtifact.getArtifactId(), mojoArtifact);
        Artifact forkedBooter = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-booter",
                mojoArtifact.getVersion(),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));
        mojo.getPluginArtifactMap().put("org.apache.maven.surefire:surefire-booter", forkedBooter);

        mojo.setProjectArtifactMap(new LinkedHashMap<>());

        MavenSession session = mock(MavenSession.class);
        mojo.setSession(session);

        PluginDescriptor pluginDescriptor = mock(PluginDescriptor.class);
        Plugin plugin = new Plugin();
        plugin.setGroupId(mojoArtifact.getGroupId());
        plugin.setArtifactId(mojoArtifact.getArtifactId());
        plugin.setVersion(mojoArtifact.getVersion());
        when(pluginDescriptor.getPlugin()).thenReturn(plugin);
        mojo.setPluginDescriptor(pluginDescriptor);
    }

    @Test
    public void selectsClasspathArtifactsInEncounterOrder() {
        MavenProject project = mock(MavenProject.class);
        Artifact first = mock(Artifact.class);
        Artifact excluded = mock(Artifact.class);
        Artifact second = mock(Artifact.class);
        ArtifactHandler classpathHandler = mock(ArtifactHandler.class);
        ArtifactHandler excludedHandler = mock(ArtifactHandler.class);
        when(classpathHandler.isAddedToClasspath()).thenReturn(true);
        when(first.getArtifactHandler()).thenReturn(classpathHandler);
        when(excluded.getArtifactHandler()).thenReturn(excludedHandler);
        when(second.getArtifactHandler()).thenReturn(classpathHandler);
        Set<Artifact> artifacts = new LinkedHashSet<>(asList(first, excluded, second));
        when(project.getArtifacts()).thenReturn(artifacts);
        mojo.setProject(project);

        assertThat(mojo.productionProjectTestArtifacts()).containsExactly(first, second);

        artifacts.clear();
        assertThat(mojo.productionProjectTestArtifacts()).isEmpty();
    }

    @Test
    public void shouldAddRunOrderParametersToProviderProperties() throws Exception {
        MavenProject project = mock(MavenProject.class);
        Artifact projectArtifact = mojo.getMojoArtifact();
        when(project.getArtifact()).thenReturn(projectArtifact);
        mojo.setProject(project);
        RunOrderParameters runOrderParameters = new RunOrderParameters(new RunOrder[] {RunOrder.RANDOM}, null, 1234L);

        ProviderConfiguration providerConfiguration =
                invokeMethod(mojo, "createProviderConfiguration", runOrderParameters);

        assertThat(providerConfiguration.getProviderProperties())
                .containsEntry("runOrder", "random")
                .containsEntry("runOrderRandomSeed", "1234");
    }

    @Test
    public void noModuleDescriptorFile() throws Exception {
        AbstractSurefireMojo mojo = spy(new Mojo());
        mojo.setMainBuildPath(Files.createTempDirectory(tempFolder, "test").toFile());
        File testClassesDir = Files.createTempDirectory(tempFolder, "test").toFile();
        mojo.setTestClassesDirectory(testClassesDir);
        File jdkHome = new File(System.getProperty("java.home"));
        ResolvePathResultWrapper wrapper = invokeMethod(mojo, "findModuleDescriptor", jdkHome);

        assertThat(wrapper).isNotNull();

        assertThat(wrapper.getResolvePathResult()).isNull();

        assertThat((boolean) invokeMethod(mojo, "existsModuleDescriptor", wrapper))
                .isEqualTo(false);

        when(mojo.useModulePath()).thenReturn(true);

        File jvmExecutable = new File(jdkHome, IS_OS_WINDOWS ? "bin\\java.exe" : "bin/java");
        JdkAttributes jdkAttributes = new JdkAttributes(jvmExecutable, jdkHome, true);
        Platform platform = new Platform().withJdkExecAttributesForTests(jdkAttributes);
        assertThat((boolean) invokeMethod(mojo, "canExecuteProviderWithModularPath", platform, wrapper))
                .isEqualTo(false);
    }

    @Test
    public void correctModuleDescriptor() throws Exception {
        AbstractSurefireMojo mojo = spy(new Mojo());
        LocationManager locationManager = mock(LocationManager.class);
        ResolvePathResult result = mock(ResolvePathResult.class);
        when(result.getModuleNameSource()).thenReturn(MODULEDESCRIPTOR);
        JavaModuleDescriptor descriptor = mock(JavaModuleDescriptor.class);
        when(result.getModuleDescriptor()).thenReturn(descriptor);
        when(locationManager.resolvePath(any(ResolvePathRequest.class))).thenReturn(result);
        setInternalState(mojo, "locationManager", locationManager);
        File classesDir = Files.createTempDirectory(tempFolder, "test").toFile();
        mojo.setMainBuildPath(classesDir);
        File testClassesDir = Files.createTempDirectory(tempFolder, "test").toFile();
        mojo.setTestClassesDirectory(testClassesDir);
        File descriptorFile = new File(classesDir, "module-info.class");
        assertThat(descriptorFile.createNewFile()).isTrue();
        File jdkHome = new File(System.getProperty("java.home"));
        ResolvePathResultWrapper wrapper = invokeMethod(mojo, "findModuleDescriptor", jdkHome);

        assertThat(wrapper).isNotNull();

        assertThat(wrapper.getResolvePathResult()).isSameAs(result);

        assertThat(wrapper.getResolvePathResult().getModuleNameSource()).isSameAs(MODULEDESCRIPTOR);

        assertThat(wrapper.getResolvePathResult().getModuleDescriptor()).isSameAs(descriptor);

        assertThat((boolean) invokeMethod(mojo, "existsModuleDescriptor", wrapper))
                .isEqualTo(true);

        when(mojo.useModulePath()).thenReturn(true);

        File jvmExecutable = new File(jdkHome, IS_OS_WINDOWS ? "bin\\java.exe" : "bin/java");
        JdkAttributes jdkAttributes = new JdkAttributes(jvmExecutable, jdkHome, true);
        Platform platform = new Platform().withJdkExecAttributesForTests(jdkAttributes);
        assertThat((boolean) invokeMethod(mojo, "canExecuteProviderWithModularPath", platform, wrapper))
                .isEqualTo(true);

        jdkAttributes = new JdkAttributes(jvmExecutable, jdkHome, false);
        platform = new Platform().withJdkExecAttributesForTests(jdkAttributes);
        assertThat((boolean) invokeMethod(mojo, "canExecuteProviderWithModularPath", platform, wrapper))
                .isEqualTo(false);

        when(mojo.useModulePath()).thenReturn(false);

        jdkAttributes = new JdkAttributes(jvmExecutable, jdkHome, true);
        platform = new Platform().withJdkExecAttributesForTests(jdkAttributes);
        assertThat((boolean) invokeMethod(mojo, "canExecuteProviderWithModularPath", platform, wrapper))
                .isEqualTo(false);
    }

    @Test
    @SuppressWarnings("checkstyle:magicnumber")
    public void corruptedModuleDescriptor() throws Exception {
        if (!JAVA_RECENT.atLeast(JAVA_9)) {
            return;
        }

        AbstractSurefireMojo mojo = spy(new Mojo());
        setInternalState(mojo, "locationManager", new LocationManager());
        File classesDir = Files.createTempDirectory(tempFolder, "test").toFile();
        mojo.setMainBuildPath(classesDir);
        File testClassesDir = Files.createTempDirectory(tempFolder, "test").toFile();
        mojo.setTestClassesDirectory(testClassesDir);

        File descriptorFile = new File(classesDir, "module-info.class");
        assertThat(descriptorFile.createNewFile()).isTrue();
        write(descriptorFile.toPath(), new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});

        File jdkHome = new File(System.getProperty("java.home"));
        ResolvePathResultWrapper wrapper = invokeMethod(mojo, "findModuleDescriptor", jdkHome);

        assertThat(wrapper).isNotNull();

        assertThat(wrapper.getResolvePathResult()).isNull();

        assertThat((boolean) invokeMethod(mojo, "existsModuleDescriptor", wrapper))
                .isEqualTo(false);
    }

    @Test
    public void shouldFindModuleDescriptorAtRootOfJar() throws Exception {
        File jar = createJar(false, entry("module-info.class", "app.root"));

        assertThat(findMainModuleName(jar, "17")).isEqualTo("app.root");
    }

    @Test
    public void shouldFindVersionedModuleDescriptorOfMultiReleaseJar() throws Exception {
        File jar = createJar(true, entry("META-INF/versions/9/module-info.class", "app.v9"));

        assertThat(findMainModuleName(jar, "9")).isEqualTo("app.v9");
        assertThat(findMainModuleName(jar, "17.0.2")).isEqualTo("app.v9");
    }

    @Test
    public void shouldFindModuleDescriptorForJavaVersionRunningTests() throws Exception {
        File jar = createJar(
                true,
                entry("META-INF/versions/11/module-info.class", "app.v11"),
                entry("META-INF/versions/17/module-info.class", "app.v17"));

        assertThat(findMainModuleName(jar, "1.8.0_402")).isNull();
        assertThat(findMainModuleName(jar, "10.0.2")).isNull();
        assertThat(findMainModuleName(jar, "11.0.2")).isEqualTo("app.v11");
        assertThat(findMainModuleName(jar, "17.0.2")).isEqualTo("app.v17");
    }

    @Test
    public void shouldIgnoreVersionedModuleDescriptorWithoutMultiReleaseAttribute() throws Exception {
        File jar = createJar(false, entry("META-INF/versions/9/module-info.class", "app.v9"));

        assertThat(findMainModuleName(jar, "17")).isNull();
    }

    private String findMainModuleName(File jar, String javaVersion) throws Exception {
        Path jdkHome = Files.createTempDirectory(tempFolder, "jdk");
        write(jdkHome.resolve("release"), singletonList("JAVA_VERSION=\"" + javaVersion + "\""));
        AbstractSurefireMojo mojo = new Mojo();
        setInternalState(mojo, "locationManager", new LocationManager());
        mojo.setMainBuildPath(jar);
        mojo.setTestClassesDirectory(
                Files.createTempDirectory(tempFolder, "test").toFile());

        ResolvePathResultWrapper wrapper = invokeMethod(mojo, "findModuleDescriptor", jdkHome.toFile());

        assertThat(wrapper.isMainModuleDescriptor()).isTrue();
        ResolvePathResult result = wrapper.getResolvePathResult();
        return result == null ? null : result.getModuleDescriptor().name();
    }

    @SafeVarargs
    private final File createJar(boolean multiRelease, Map.Entry<String, String>... moduleDescriptors)
            throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (multiRelease) {
            manifest.getMainAttributes().putValue("Multi-Release", "true");
        }
        Path jar = Files.createTempFile(tempFolder, "app", ".jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            for (Map.Entry<String, String> moduleDescriptor : moduleDescriptors) {
                out.putNextEntry(new JarEntry(moduleDescriptor.getKey()));
                out.write(moduleInfo(moduleDescriptor.getValue()));
                out.closeEntry();
            }
        }
        return jar.toFile();
    }

    private static byte[] moduleInfo(String moduleName) {
        ClassWriter classWriter = new ClassWriter(0);
        classWriter.visit(Opcodes.V9, Opcodes.ACC_MODULE, "module-info", null, null, null);
        ModuleVisitor module = classWriter.visitModule(moduleName, 0, null);
        module.visitRequire("java.base", Opcodes.ACC_MANDATED, null);
        module.visitEnd();
        classWriter.visitEnd();
        return classWriter.toByteArray();
    }

    @Test
    public void shouldShowArray() throws Exception {
        Logger logger = mock(Logger.class);
        when(logger.isDebugEnabled()).thenReturn(true);
        doNothing().when(logger).debug(anyString());

        AbstractSurefireMojo mojo = spy(this.mojo);

        when(mojo.getConsoleLogger()).thenReturn(new PluginConsoleLogger(logger));

        Object[] array = {"ABC", "XYZ"};
        invokeMethod(mojo, "showArray", array, "prefix");

        ArgumentCaptor<String> argument = ArgumentCaptor.forClass(String.class);
        verify(logger, times(2)).debug(argument.capture());
        assertThat(argument.getAllValues()).containsExactly("Setting prefix [ABC]", "Setting prefix [XYZ]");
    }

    @Test
    public void shouldShowMap() throws Exception {
        Logger logger = mock(Logger.class);
        when(logger.isDebugEnabled()).thenReturn(true);
        doNothing().when(logger).debug(anyString());

        AbstractSurefireMojo mojo = spy(this.mojo);

        when(mojo.getConsoleLogger()).thenReturn(new PluginConsoleLogger(logger));

        Map<String, String> map = new LinkedHashMap<>();
        map.put("ABC", "123");
        map.put("XYZ", "987");
        invokeMethod(mojo, "showMap", map, "prefix");

        ArgumentCaptor<String> argument = ArgumentCaptor.forClass(String.class);
        verify(logger, times(2)).debug(argument.capture());
        assertThat(argument.getAllValues()).containsExactly("Setting prefix [ABC]=[123]", "Setting prefix [XYZ]=[987]");
    }

    @Test
    public void shouldRetainInPluginArtifacts() throws Exception {
        Artifact provider = new DefaultArtifact("g", "a", createFromVersionSpec("1"), "compile", "jar", "", null);
        Artifact common = new DefaultArtifact("g", "c", createFromVersionSpec("1"), "compile", "jar", "", null);
        Artifact api = new DefaultArtifact("g", "a", createFromVersionSpec("1"), "compile", "jar", "", null);

        Set<Artifact> providerArtifacts = singleton(provider);
        Artifact[] inPluginArtifacts = {common, api};
        Set<Artifact> inPluginClasspath = invokeMethod(
                AbstractSurefireMojo.class, "retainInProcArtifactsUnique", providerArtifacts, inPluginArtifacts);

        assertThat(inPluginClasspath).containsOnly(common);
    }

    @Test
    public void shouldRetainInProcArtifactsUnique() throws Exception {
        Artifact provider = new DefaultArtifact("g", "p", createFromVersionSpec("1"), "compile", "jar", "", null);
        Artifact common = new DefaultArtifact("g", "c", createFromVersionSpec("1"), "compile", "jar", "", null);
        Artifact api = new DefaultArtifact("g", "a", createFromVersionSpec("1"), "compile", "jar", "", null);

        Set<Artifact> providerArtifacts = singleton(provider);
        Artifact[] inPluginArtifacts = {common, api};
        Set<Artifact> inPluginClasspath = invokeMethod(
                AbstractSurefireMojo.class, "retainInProcArtifactsUnique", providerArtifacts, inPluginArtifacts);

        assertThat(inPluginClasspath).containsOnly(common, api);
    }

    @Test
    public void shouldCreateInProcClasspath() throws Exception {
        Artifact provider = new DefaultArtifact("g", "p", createFromVersionSpec("1"), "compile", "jar", "", null);
        provider.setFile(mockFile("provider.jar"));

        Artifact common = new DefaultArtifact("g", "c", createFromVersionSpec("1"), "compile", "jar", "", null);
        common.setFile(mockFile("maven-surefire-common.jar"));

        Artifact api = new DefaultArtifact("g", "a", createFromVersionSpec("1"), "compile", "jar", "", null);
        api.setFile(mockFile("surefire-api.jar"));

        Set<Artifact> newArtifacts = new LinkedHashSet<>();
        newArtifacts.add(common);
        newArtifacts.add(api);

        Classpath providerClasspath = new Classpath(singleton(provider.getFile().getAbsolutePath()));

        Classpath inPluginClasspath =
                invokeMethod(AbstractSurefireMojo.class, "createInProcClasspath", providerClasspath, newArtifacts);

        Classpath expectedClasspath = new Classpath(asList(
                provider.getFile().getAbsolutePath(),
                common.getFile().getAbsolutePath(),
                api.getFile().getAbsolutePath()));

        assertThat((Object) inPluginClasspath).isEqualTo(expectedClasspath);
    }

    @Test
    public void shouldGenerateTestClasspath() throws Exception {
        AbstractSurefireMojo mojo = spy(this.mojo);

        when(mojo.getMainBuildPath()).thenReturn(new File("target" + separatorChar + "classes"));
        when(mojo.getTestClassesDirectory()).thenReturn(new File("target" + separatorChar + "test-classes"));
        when(mojo.getClasspathDependencyScopeExclude()).thenReturn("runtime");
        when(mojo.getClasspathDependencyExcludes()).thenReturn(new String[] {"g3:a3"});

        Set<Artifact> artifacts = new HashSet<>();

        Artifact a1 = mock(Artifact.class);
        when(a1.getGroupId()).thenReturn("g1");
        when(a1.getArtifactId()).thenReturn("a1");
        when(a1.getVersion()).thenReturn("1");
        when(a1.getScope()).thenReturn("runtime");
        when(a1.getDependencyConflictId()).thenReturn("g1:a1:jar");
        when(a1.getId()).thenReturn("g1:a1:jar:1");
        artifacts.add(a1);

        ArtifactHandler artifactHandler = mock(ArtifactHandler.class);
        when(artifactHandler.isAddedToClasspath()).thenReturn(true);

        Artifact a2 = mock(Artifact.class);
        when(a2.getGroupId()).thenReturn("g2");
        when(a2.getArtifactId()).thenReturn("a2");
        when(a2.getVersion()).thenReturn("2");
        when(a2.getScope()).thenReturn("test");
        when(a2.getDependencyConflictId()).thenReturn("g2:a2:jar");
        when(a2.getId()).thenReturn("g2:a2:jar:2");
        when(a2.getFile()).thenReturn(new File("a2-2.jar"));
        when(a2.getArtifactHandler()).thenReturn(artifactHandler);
        artifacts.add(a2);

        Artifact a3 = mock(Artifact.class);
        when(a3.getGroupId()).thenReturn("g3");
        when(a3.getArtifactId()).thenReturn("a3");
        when(a3.getVersion()).thenReturn("3");
        when(a3.getScope()).thenReturn("test");
        when(a3.getDependencyConflictId()).thenReturn("g3:a3:jar");
        when(a3.getId()).thenReturn("g3:a3:jar:3");
        when(a3.getFile()).thenReturn(new File("a3-3.jar"));
        when(a3.getArtifactHandler()).thenReturn(artifactHandler);
        artifacts.add(a3);

        MavenProject project = mock(MavenProject.class);
        when(project.getArtifacts()).thenReturn(artifacts);
        when(mojo.getProject()).thenReturn(project);

        TestClassPath cp = invokeMethod(mojo, "generateTestClasspath");

        verify(mojo, times(1)).getMainBuildPath();
        verify(mojo, times(1)).getTestClassesDirectory();
        verify(mojo, times(3)).getClasspathDependencyScopeExclude();
        verify(mojo, times(2)).getClasspathDependencyExcludes();
        verify(mojo, times(1)).getAdditionalClasspathElements();

        assertThat(cp.toClasspath().getClassPath()).hasSize(3);
        assertThat(cp.toClasspath().getClassPath().get(0)).endsWith("test-classes");
        assertThat(cp.toClasspath().getClassPath().get(1)).endsWith("classes");
        assertThat(cp.toClasspath().getClassPath().get(2)).endsWith("a2-2.jar");
    }

    @Test
    @SuppressWarnings("checkstyle:linelength")
    public void shouldHaveStartupConfigForNonModularClasspath() throws Exception {
        AbstractSurefireMojo mojo = spy(this.mojo);

        Artifact common = new DefaultArtifact(
                "org.apache.maven.surefire",
                "maven-surefire-common",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        common.setFile(mockFile("maven-surefire-common.jar"));

        Artifact ext = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-extensions-api",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        ext.setFile(mockFile("surefire-extensions-api.jar"));

        Artifact api = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-api", createFromVersion("1"), "runtime", "jar", "", handler);
        api.setFile(mockFile("surefire-api.jar"));

        Artifact loggerApi = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-logger-api",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        loggerApi.setFile(mockFile("surefire-logger-api.jar"));

        Artifact spi = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-extensions-spi",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        spi.setFile(mockFile("surefire-extensions-spi.jar"));

        Artifact booter = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-booter", createFromVersion("1"), "runtime", "jar", "", handler);
        booter.setFile(mockFile("surefire-booter.jar"));

        Artifact utils = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-shared-utils",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        utils.setFile(mockFile("surefire-shared-utils.jar"));

        Map<String, Artifact> providerArtifactsMap = new HashMap<>();
        providerArtifactsMap.put("org.apache.maven.surefire:maven-surefire-common", common);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-extensions-api", ext);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-api", api);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-logger-api", loggerApi);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-extensions-spi", spi);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-booter", booter);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-shared-utils", utils);

        when(mojo.getPluginArtifactMap()).thenReturn(providerArtifactsMap);

        when(handler.isAddedToClasspath()).thenReturn(true);

        VersionRange v1 = createFromVersion("4.12");
        Artifact junit = new DefaultArtifact("junit", "junit", v1, "test", "jar", "", handler);
        junit.setFile(mockFile("junit.jar"));

        VersionRange v2 = createFromVersion("1.3.0");
        Artifact hamcrest = new DefaultArtifact("org.hamcrest", "hamcrest-core", v2, "test", "jar", "", handler);
        hamcrest.setFile(mockFile("hamcrest.jar"));

        File classesDir = mockFile("classes");
        File testClassesDir = mockFile("test-classes");
        TestClassPath testClasspath = new TestClassPath(asList(junit, hamcrest), classesDir, testClassesDir, null);

        doReturn(1).when(mojo).getEffectiveForkCount();
        doReturn(true).when(mojo).effectiveIsEnableAssertions();
        when(mojo.isChildDelegation()).thenReturn(false);

        ClassLoaderConfiguration classLoaderConfiguration = new ClassLoaderConfiguration(false, true);

        VersionRange v3 = createFromVersion("1");
        Artifact provider = new DefaultArtifact("x", "surefire-provider", v3, "runtime", "jar", "", handler);
        provider.setFile(mockFile("surefire-provider.jar"));
        Set<Artifact> providerArtifacts = singleton(provider);

        Logger logger = mock(Logger.class);
        when(logger.isDebugEnabled()).thenReturn(true);
        doNothing().when(logger).debug(anyString());
        when(mojo.getConsoleLogger()).thenReturn(new PluginConsoleLogger(logger));

        ProviderInfo providerInfo = mock(ProviderInfo.class);
        when(providerInfo.getProviderName()).thenReturn("org.asf.Provider");
        when(providerInfo.getProviderClasspath()).thenReturn(providerArtifacts);
        when(providerInfo.decorateTestClassPath(any())).thenReturn(testClasspath);

        StartupConfiguration conf = invokeMethod(
                mojo, "newStartupConfigWithClasspath", classLoaderConfiguration, providerInfo, testClasspath);

        verify(mojo, times(1)).effectiveIsEnableAssertions();
        verify(mojo, times(1)).isChildDelegation();
        ArgumentCaptor<String> argument = ArgumentCaptor.forClass(String.class);
        verify(logger, times(6)).debug(argument.capture());
        assertThat(argument.getAllValues())
                .containsExactly(
                        "test classpath:  test-classes  classes  junit.jar  hamcrest.jar",
                        "provider classpath:  surefire-provider.jar",
                        "test(compact) classpath:  test-classes  classes  junit.jar  hamcrest.jar",
                        "provider(compact) classpath:  surefire-provider.jar",
                        "in-process classpath:  surefire-provider.jar  maven-surefire-common.jar  surefire-booter.jar  surefire-extensions-api.jar  surefire-api.jar  surefire-extensions-spi.jar  surefire-logger-api.jar  surefire-shared-utils.jar",
                        "in-process(compact) classpath:  surefire-provider.jar  maven-surefire-common.jar  surefire-booter.jar  surefire-extensions-api.jar  surefire-api.jar  surefire-extensions-spi.jar  surefire-logger-api.jar  surefire-shared-utils.jar");

        assertThat(conf.getClassLoaderConfiguration()).isSameAs(classLoaderConfiguration);

        assertThat((Object) conf.getClasspathConfiguration().getTestClasspath()).isEqualTo(testClasspath.toClasspath());

        Collection<String> files = new ArrayList<>();
        for (Artifact providerArtifact : providerArtifacts) {
            files.add(providerArtifact.getFile().getAbsolutePath());
        }
        assertThat((Object) conf.getClasspathConfiguration().getProviderClasspath())
                .isEqualTo(new Classpath(files));

        assertThat((Object) conf.getClasspathConfiguration().isClassPathConfig())
                .isEqualTo(true);

        assertThat((Object) conf.getClasspathConfiguration().isModularPathConfig())
                .isEqualTo(false);

        assertThat((Object) conf.getClasspathConfiguration().isEnableAssertions())
                .isEqualTo(true);

        assertThat(conf.getProviderClassName()).isEqualTo("org.asf.Provider");
    }

    @Test
    public void providerClasspathCachingIsNotSharedAcrossMojoInstances() throws Exception {
        ProviderInfo providerInfo = mock(ProviderInfo.class);
        when(providerInfo.getProviderName()).thenReturn("test-provider");
        Artifact provider =
                new DefaultArtifact("com.example", "provider", createFromVersion("1"), "runtime", "jar", "", handler);
        provider.setFile(mockFile("original-test-provider.jar"));
        Set<Artifact> providerClasspath = singleton(provider);
        when(providerInfo.getProviderClasspath()).thenReturn(providerClasspath);
        TestClassPath testClassPath =
                new TestClassPath(providerClasspath, new File("target"), new File("target"), Collections.emptyList());
        when(providerInfo.decorateTestClassPath(any())).thenReturn(testClassPath);

        StartupConfiguration startupConfiguration = startupConfigurationForProvider(providerInfo);
        assertThat(startupConfiguration
                        .getClasspathConfiguration()
                        .getProviderClasspath()
                        .getClassPath())
                .containsExactly("original-test-provider.jar");

        provider.setFile(mockFile("modified-test-provider.jar"));
        startupConfiguration = startupConfigurationForProvider(providerInfo);
        assertThat(startupConfiguration
                        .getClasspathConfiguration()
                        .getProviderClasspath()
                        .getClassPath())
                .containsExactly("modified-test-provider.jar");
    }

    private StartupConfiguration startupConfigurationForProvider(ProviderInfo providerInfo) throws Exception {
        AbstractSurefireMojo mojo = spy(new Mojo());

        Logger logger = mock(Logger.class);
        when(logger.isDebugEnabled()).thenReturn(true);
        doNothing().when(logger).debug(anyString());
        when(mojo.getConsoleLogger()).thenReturn(new PluginConsoleLogger(logger));

        File classesDir = mockFile("classes");
        File testClassesDir = mockFile("test-classes");
        TestClassPath testClassPath =
                new TestClassPath(new ArrayList<>(), classesDir, testClassesDir, Collections.emptyList());

        Artifact common = new DefaultArtifact(
                "org.apache.maven.surefire",
                "maven-surefire-common",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        common.setFile(mockFile("maven-surefire-common.jar"));

        Artifact ext = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-extensions-api",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        ext.setFile(mockFile("surefire-extensions-api.jar"));

        Artifact api = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-api", createFromVersion("1"), "runtime", "jar", "", handler);
        api.setFile(mockFile("surefire-api.jar"));

        Artifact loggerApi = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-logger-api",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        loggerApi.setFile(mockFile("surefire-logger-api.jar"));

        Artifact spi = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-extensions-spi",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        spi.setFile(mockFile("surefire-extensions-spi.jar"));

        Artifact booter = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-booter", createFromVersion("1"), "runtime", "jar", "", handler);
        booter.setFile(mockFile("surefire-booter.jar"));

        Artifact utils = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-shared-utils",
                createFromVersion("1"),
                "runtime",
                "jar",
                "",
                handler);
        utils.setFile(mockFile("surefire-shared-utils.jar"));

        Map<String, Artifact> providerArtifactsMap = new HashMap<>();
        providerArtifactsMap.put("org.apache.maven.surefire:maven-surefire-common", common);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-extensions-api", ext);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-api", api);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-logger-api", loggerApi);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-extensions-spi", spi);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-booter", booter);
        providerArtifactsMap.put("org.apache.maven.surefire:surefire-shared-utils", utils);

        when(mojo.getPluginArtifactMap()).thenReturn(providerArtifactsMap);

        doReturn(1).when(mojo).getEffectiveForkCount();

        return invokeMethod(
                mojo, "createStartupConfiguration", providerInfo, false, null, null, testClassPath, null, null);
    }

    @Test
    public void shouldCreateStartupConfigWithModularPath() throws Exception {
        String baseDir = System.getProperty("user.dir");

        Mojo mojo = new Mojo();

        // ### BEGIN
        // we cannot mock private method newStartupConfigWithModularPath() - mocking the data to prevent from errors
        LocationManager locationManager = mock(LocationManager.class);
        ResolvePathsResult resolvePathsResult = mock(ResolvePathsResult.class);
        when(locationManager.resolvePaths(any(ResolvePathsRequest.class))).thenReturn(resolvePathsResult);
        when(resolvePathsResult.getPathExceptions()).thenReturn(emptyMap());
        when(resolvePathsResult.getClasspathElements()).thenReturn(emptyList());
        when(resolvePathsResult.getModulepathElements()).thenReturn(emptyMap());

        mojo.setLogger(mock(Logger.class));
        mojo.setUseModulePath(true);
        setInternalState(mojo, "locationManager", locationManager);

        File jdkHome = new File(System.getProperty("java.home"));
        File jvmExecutable = new File(jdkHome, IS_OS_WINDOWS ? "bin\\java.exe" : "bin/java");
        JdkAttributes jdkAttributes = new JdkAttributes(jvmExecutable, jdkHome, true);
        Platform platform = new Platform().withJdkExecAttributesForTests(jdkAttributes);

        File classesDirectory = new File(baseDir, "mock-dir");
        File testClassesDirectory = new File(baseDir, "mock-dir");
        mojo.setTestClassesDirectory(testClassesDirectory);
        TestClassPath testClassPath = new TestClassPath(
                Collections.emptySet(), classesDirectory, testClassesDirectory, Collections.emptyList());

        ProviderInfo providerInfo = mock(ProviderInfo.class);
        when(providerInfo.getProviderName()).thenReturn("provider mock");
        when(providerInfo.getProviderClasspath()).thenReturn(Collections.emptySet());

        DefaultScanResult defaultScanResult = mock(DefaultScanResult.class);
        when(defaultScanResult.getClasses()).thenReturn(Collections.emptyList());

        Path pathToModularDescriptor =
                Paths.get(baseDir, "src", "test", "resources", "org", "apache", "maven", "plugin", "surefire");
        mojo.setMainBuildPath(pathToModularDescriptor.toFile());

        Map<String, Artifact> artifacts = new HashMap<>();
        Artifact dummyArtifact = mock(Artifact.class);
        when(dummyArtifact.getFile()).thenReturn(new File(baseDir, "mock-file"));
        artifacts.put("org.apache.maven.surefire:maven-surefire-common", dummyArtifact);
        artifacts.put("org.apache.maven.surefire:surefire-extensions-api", dummyArtifact);
        artifacts.put("org.apache.maven.surefire:surefire-api", dummyArtifact);
        artifacts.put("org.apache.maven.surefire:surefire-logger-api", dummyArtifact);
        artifacts.put("org.apache.maven.surefire:surefire-extensions-spi", dummyArtifact);
        artifacts.put("org.apache.maven.surefire:surefire-booter", dummyArtifact);
        artifacts.put("org.apache.maven.surefire:surefire-shared-utils", dummyArtifact);
        mojo.setPluginArtifactMap(artifacts);

        ResolvePathResult resolvePathResult = mock(ResolvePathResult.class);
        JavaModuleDescriptor desc = mock(JavaModuleDescriptor.class);
        when(desc.name()).thenReturn("");
        when(resolvePathResult.getModuleDescriptor()).thenReturn(desc);
        ResolvePathResultWrapper wrapper = new ResolvePathResultWrapper(resolvePathResult, true);
        // ### END

        StartupConfiguration actualConfig = invokeMethod(
                mojo,
                "createStartupConfiguration",
                new Class[] {
                    ProviderInfo.class,
                    boolean.class,
                    ClassLoaderConfiguration.class,
                    DefaultScanResult.class,
                    TestClassPath.class,
                    Platform.class,
                    ResolvePathResultWrapper.class
                },
                providerInfo,
                true,
                mock(ClassLoaderConfiguration.class),
                defaultScanResult,
                testClassPath,
                platform,
                wrapper);

        assertThat(actualConfig).isNotNull();

        assertThat(actualConfig.getClasspathConfiguration()).isInstanceOf(ModularClasspathConfiguration.class);
    }

    @Test
    public void shouldExistTmpDirectory() throws IOException {
        String systemTmpDir = System.getProperty("java.io.tmpdir");
        String usrDir = new File(System.getProperty("user.dir")).getCanonicalPath();

        String tmpDir = "surefireX" + System.currentTimeMillis();

        //noinspection ResultOfMethodCallIgnored
        new File(systemTmpDir, tmpDir).delete();

        File targetDir = new File(usrDir, "target");
        //noinspection ResultOfMethodCallIgnored
        new File(targetDir, tmpDir).delete();

        AbstractSurefireMojo mojo = mock(AbstractSurefireMojo.class);
        Logger logger = mock(Logger.class);
        when(logger.isDebugEnabled()).thenReturn(false);
        when(logger.isErrorEnabled()).thenReturn(false);
        doNothing().when(logger).debug(anyString());
        doNothing().when(logger).error(anyString(), any(Throwable.class));
        when(mojo.getConsoleLogger()).thenReturn(new PluginConsoleLogger(logger));
        when(mojo.getTempDir()).thenReturn(tmpDir);
        when(mojo.getProjectBuildDirectory()).thenReturn(targetDir);
        when(mojo.createSurefireBootDirectoryInTemp()).thenCallRealMethod();
        when(mojo.createSurefireBootDirectoryInBuild()).thenCallRealMethod();
        when(mojo.getSurefireTempDir()).thenCallRealMethod();

        File bootDir = null;
        try {
            bootDir = mojo.createSurefireBootDirectoryInTemp();
            assertThat(bootDir).isNotNull();
            assertThat(bootDir).isDirectory();

            assertThat(new File(systemTmpDir, bootDir.getName())).isDirectory();
            assertThat(bootDir.getName()).startsWith(tmpDir);

            File buildTmp = mojo.createSurefireBootDirectoryInBuild();
            assertThat(buildTmp).isNotNull();
            assertThat(buildTmp).isDirectory();
            assertThat(buildTmp.getParentFile().getCanonicalFile().getParent()).isEqualTo(usrDir);
            assertThat(buildTmp.getName()).isEqualTo(tmpDir);

            File tmp = mojo.getSurefireTempDir();
            assertThat(tmp).isNotNull();
            assertThat(tmp).isDirectory();
            assertThat(IS_OS_WINDOWS ? new File(systemTmpDir, bootDir.getName()) : new File(targetDir, tmpDir))
                    .isDirectory();
        } finally {
            if (bootDir != null) {
                FileUtils.deleteDirectory(bootDir);
            }
            FileUtils.deleteDirectory(new File(systemTmpDir, tmpDir));
            FileUtils.deleteDirectory(new File(targetDir, tmpDir));
        }
    }

    @Test
    public void shouldSmartlyResolveJUnit5ProviderWithJUnit4() throws Exception {
        MavenProject mavenProject = new MavenProject();
        mavenProject.setArtifact(new DefaultArtifact(
                "dummy", "pom", createFromVersion("1.0.0"), null, "jar", null, mock(ArtifactHandler.class)));
        mojo.setProject(mavenProject);

        final VersionRange surefireVersion = createFromVersion("1");

        Artifact testClasspathJUnit = new DefaultArtifact(
                "junit", "junit", createFromVersion("4.12"), null, "jar", null, mock(ArtifactHandler.class));

        Artifact testClasspathHamcrest = new DefaultArtifact(
                "org.hamcrest",
                "hamcrest-core",
                createFromVersion("1.3"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        setProjectDepedenciesToMojo(testClasspathJUnit, testClasspathHamcrest);

        Collection<Artifact> testArtifacts = new ArrayList<>();
        testArtifacts.add(testClasspathJUnit);
        testArtifacts.add(testClasspathHamcrest);

        File classesDirectory = new File("target/classes");

        File testClassesDirectory = new File("target/test-classes");

        TestClassPath testClasspathWrapper =
                new TestClassPath(testArtifacts, classesDirectory, testClassesDirectory, null);

        SurefireDependencyResolver dependencyResolver = mock(SurefireDependencyResolver.class);
        mojo.setSurefireDependencyResolver(dependencyResolver);

        when(dependencyResolver.getProviderClasspathAsMap(any(), any(), anyString(), anyString()))
                .thenReturn(artifactMapByVersionlessId(createSurefireProviderResolutionResult(surefireVersion)));

        when(dependencyResolver.resolveArtifacts(any(), any(), any(Artifact.class)))
                .thenReturn(createExpectedJUnitPlatformLauncherResolutionResult());

        final Artifact pluginDep1 = new DefaultArtifact(
                "org.junit.vintage", "junit-vintage-engine", createFromVersion("5.4.0"), null, "jar", "", null);

        final Artifact pluginDep2 = new DefaultArtifact(
                "org.apiguardian", "apiguardian-api", createFromVersion("1.0.0"), null, "jar", "", null);

        final Artifact pluginDep3 = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-engine",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact pluginDep4 = new DefaultArtifact(
                "junit", "junit", createFromVersion("4.12"), null, "jar", null, mock(ArtifactHandler.class));

        final Artifact pluginDep5 = new DefaultArtifact(
                "org.hamcrest",
                "hamcrest-core",
                createFromVersion("1.3"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact pluginDep6 = new DefaultArtifact(
                "org.opentest4j",
                "opentest4j",
                createFromVersion("1.1.1"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact pluginDep7 = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-commons",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        addPluginDependencies(pluginDep1, pluginDep2, pluginDep3, pluginDep4, pluginDep5, pluginDep6, pluginDep7);

        mojo.setLogger(mock(Logger.class));

        Set<Artifact> pluginDependencyArtifacts = new HashSet<>();
        pluginDependencyArtifacts.add(pluginDep1);
        pluginDependencyArtifacts.add(pluginDep2);
        pluginDependencyArtifacts.add(pluginDep3);
        pluginDependencyArtifacts.add(pluginDep4);
        pluginDependencyArtifacts.add(pluginDep5);
        pluginDependencyArtifacts.add(pluginDep6);
        pluginDependencyArtifacts.add(pluginDep7);

        when(dependencyResolver.resolvePluginDependencies(any(), any(), any(), any()))
                .thenReturn(artifactMapByVersionlessId(pluginDependencyArtifacts));

        PluginDescriptor pluginDescriptor = mock(PluginDescriptor.class);
        mojo.setPluginDescriptor(pluginDescriptor);
        Plugin p = mock(Plugin.class);
        when(pluginDescriptor.getPlugin()).thenReturn(p);

        Artifact junitPlatformArtifact = invokeMethod(mojo, "getJUnit5Artifact");
        assertThat(junitPlatformArtifact.getGroupId()).isEqualTo("org.junit.platform");
        assertThat(junitPlatformArtifact.getArtifactId()).isEqualTo("junit-platform-engine");
        assertThat(junitPlatformArtifact.getVersion()).isEqualTo("1.4.0");

        AbstractSurefireMojo.JUnitPlatformProviderInfo prov =
                mojo.createJUnitPlatformProviderInfo(junitPlatformArtifact, testClasspathWrapper);

        assertThat(prov.isApplicable()).isTrue();

        Artifact expectedProvider = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-junit-platform", surefireVersion, null, "jar", "", null);
        Artifact expectedCommonJava5 = new DefaultArtifact(
                "org.apache.maven.surefire", "common-java5", surefireVersion, null, "jar", "", null);
        Artifact expectedLauncher = new DefaultArtifact(
                "org.junit.platform", "junit-platform-launcher", createFromVersion("1.4.0"), null, "jar", "", null);
        Artifact expectedApiguardian = new DefaultArtifact(
                "org.apiguardian", "apiguardian-api", createFromVersion("1.0.0"), null, "jar", "", null);
        Artifact expectedJUnit5Engine = new DefaultArtifact(
                "org.junit.platform", "junit-platform-engine", createFromVersion("1.4.0"), null, "jar", "", null);
        Artifact expectedOpentest4j =
                new DefaultArtifact("org.opentest4j", "opentest4j", createFromVersion("1.1.1"), null, "jar", "", null);
        Artifact expectedPlatformCommons = new DefaultArtifact(
                "org.junit.platform", "junit-platform-commons", createFromVersion("1.4.0"), null, "jar", "", null);
        Artifact expectedEngine = new DefaultArtifact(
                "org.junit.vintage", "junit-vintage-engine", createFromVersion("5.4.0"), null, "jar", "", null);

        assertThat(prov.getProviderClasspath())
                .hasSize(8)
                .containsOnly(
                        expectedProvider,
                        expectedCommonJava5,
                        expectedLauncher,
                        expectedApiguardian,
                        expectedJUnit5Engine,
                        expectedOpentest4j,
                        expectedPlatformCommons,
                        expectedEngine);

        assertThat(testClasspathWrapper.getTestDependencies())
                .hasSize(2)
                .containsEntry("junit:junit", testClasspathJUnit)
                .containsEntry("org.hamcrest:hamcrest-core", testClasspathHamcrest);
    }

    @Test
    public void shouldSmartlyResolveJUnit5ProviderWithVintage() throws Exception {
        MavenProject mavenProject = new MavenProject();
        mavenProject.setArtifact(new DefaultArtifact(
                "dummy", "pom", createFromVersion("1.0.0"), null, "jar", null, mock(ArtifactHandler.class)));
        mojo.setProject(mavenProject);

        VersionRange surefireVersion = createFromVersion("1");

        Artifact testClasspathSomeTestArtifact = new DefaultArtifact(
                "third.party", "artifact", createFromVersion("1.0"), null, "jar", null, mock(ArtifactHandler.class));

        Artifact testClasspathVintage = new DefaultArtifact(
                "org.junit.vintage",
                "junit-vintage-engine",
                createFromVersion("5.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Artifact testClasspathApiguardian = new DefaultArtifact(
                "org.apiguardian",
                "apiguardian-api",
                createFromVersion("1.0.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Artifact testClasspathPlatformEng = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-engine",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Artifact testClasspathJUnit4 = new DefaultArtifact(
                "junit", "junit", createFromVersion("4.12"), null, "jar", null, mock(ArtifactHandler.class));

        Artifact testClasspathHamcrest = new DefaultArtifact(
                "org.hamcrest",
                "hamcrest-core",
                createFromVersion("1.3"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Artifact testClasspathOpentest4j = new DefaultArtifact(
                "org.opentest4j",
                "opentest4j",
                createFromVersion("1.1.1"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Artifact testClasspathCommons = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-commons",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Collection<Artifact> testArtifacts = asList(
                testClasspathSomeTestArtifact,
                testClasspathVintage,
                testClasspathApiguardian,
                testClasspathPlatformEng,
                testClasspathJUnit4,
                testClasspathHamcrest,
                testClasspathOpentest4j,
                testClasspathCommons);

        setProjectDepedenciesToMojo(testArtifacts.toArray(new Artifact[0]));

        File classesDirectory = new File("target/classes");

        File testClassesDirectory = new File("target/test-classes");

        TestClassPath testClasspathWrapper =
                new TestClassPath(testArtifacts, classesDirectory, testClassesDirectory, null);

        SurefireDependencyResolver dependencyResolver = mock(SurefireDependencyResolver.class);
        mojo.setSurefireDependencyResolver(dependencyResolver);

        when(dependencyResolver.getProviderClasspathAsMap(any(), any(), anyString(), anyString()))
                .thenReturn(artifactMapByVersionlessId(createSurefireProviderResolutionResult(surefireVersion)));

        when(dependencyResolver.resolveArtifacts(any(), any(), any(Artifact.class)))
                .thenReturn(createExpectedJUnitPlatformLauncherResolutionResult());

        mojo.setLogger(mock(Logger.class));

        PluginDescriptor pluginDescriptor = mock(PluginDescriptor.class);
        mojo.setPluginDescriptor(pluginDescriptor);
        Plugin p = mock(Plugin.class);
        when(pluginDescriptor.getPlugin()).thenReturn(p);
        when(p.getDependencies()).thenReturn(Collections.emptyList());

        Artifact junitPlatformArtifact = invokeMethod(mojo, "getJUnit5Artifact");
        assertThat(junitPlatformArtifact.getGroupId()).isEqualTo("org.junit.platform");
        assertThat(junitPlatformArtifact.getArtifactId()).isEqualTo("junit-platform-commons");
        assertThat(junitPlatformArtifact.getVersion()).isEqualTo("1.4.0");

        AbstractSurefireMojo.JUnitPlatformProviderInfo prov =
                mojo.createJUnitPlatformProviderInfo(junitPlatformArtifact, testClasspathWrapper);

        assertThat(prov.isApplicable()).isTrue();

        Artifact expectedProvider = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-junit-platform", surefireVersion, null, "jar", "", null);
        Artifact expectedCommonJava5 = new DefaultArtifact(
                "org.apache.maven.surefire", "common-java5", surefireVersion, null, "jar", "", null);
        Artifact expectedLauncher = new DefaultArtifact(
                "org.junit.platform", "junit-platform-launcher", createFromVersion("1.4.0"), null, "jar", "", null);
        assertThat(prov.getProviderClasspath())
                .hasSize(3)
                .containsOnly(expectedProvider, expectedCommonJava5, expectedLauncher);

        assertThat(testClasspathWrapper.getTestDependencies())
                .hasSize(8)
                .containsEntry("third.party:artifact", testClasspathSomeTestArtifact)
                .containsEntry("org.junit.vintage:junit-vintage-engine", testClasspathVintage)
                .containsEntry("org.apiguardian:apiguardian-api", testClasspathApiguardian)
                .containsEntry("org.junit.platform:junit-platform-engine", testClasspathPlatformEng)
                .containsEntry("junit:junit", testClasspathJUnit4)
                .containsEntry("org.hamcrest:hamcrest-core", testClasspathHamcrest)
                .containsEntry("org.opentest4j:opentest4j", testClasspathOpentest4j)
                .containsEntry("org.junit.platform:junit-platform-commons", testClasspathCommons);
    }

    @Test
    public void shouldSmartlyResolveJUnit5ProviderWithJUnit5Commons() throws Exception {
        MavenProject mavenProject = new MavenProject();
        mavenProject.setArtifact(new DefaultArtifact(
                "dummy", "pom", createFromVersion("1.0.0"), null, "jar", null, mock(ArtifactHandler.class)));
        mojo.setProject(mavenProject);

        final VersionRange surefireVersion = createFromVersion("1");

        Artifact testClasspathSomeTestArtifact = new DefaultArtifact(
                "third.party", "artifact", createFromVersion("1.0"), null, "jar", null, mock(ArtifactHandler.class));

        Artifact testClasspathCommons = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-commons",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Artifact testClasspathApiguardian = new DefaultArtifact(
                "org.apiguardian",
                "apiguardian-api",
                createFromVersion("1.0.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Collection<Artifact> testArtifacts =
                asList(testClasspathSomeTestArtifact, testClasspathApiguardian, testClasspathCommons);

        setProjectDepedenciesToMojo(testArtifacts.toArray(new Artifact[0]));

        File classesDirectory = new File("target/classes");

        File testClassesDirectory = new File("target/test-classes");

        TestClassPath testClasspathWrapper =
                new TestClassPath(testArtifacts, classesDirectory, testClassesDirectory, null);

        SurefireDependencyResolver dependencyResolver = mock(SurefireDependencyResolver.class);
        mojo.setSurefireDependencyResolver(dependencyResolver);

        when(dependencyResolver.getProviderClasspathAsMap(any(), any(), anyString(), anyString()))
                .thenReturn(artifactMapByVersionlessId(createSurefireProviderResolutionResult(surefireVersion)));

        when(dependencyResolver.resolveArtifacts(any(), any(), any(Artifact.class)))
                .thenReturn(createExpectedJUnitPlatformLauncherResolutionResult());

        mojo.setLogger(mock(Logger.class));

        invokeMethod(mojo, "setupStuff");

        PluginDescriptor pluginDescriptor = mock(PluginDescriptor.class);
        mojo.setPluginDescriptor(pluginDescriptor);
        Plugin p = mock(Plugin.class);
        when(pluginDescriptor.getPlugin()).thenReturn(p);
        when(p.getDependencies()).thenReturn(Collections.emptyList());

        Artifact junitPlatformArtifact = invokeMethod(mojo, "getJUnit5Artifact");
        assertThat(junitPlatformArtifact.getGroupId()).isEqualTo("org.junit.platform");
        assertThat(junitPlatformArtifact.getArtifactId()).isEqualTo("junit-platform-commons");
        assertThat(junitPlatformArtifact.getVersion()).isEqualTo("1.4.0");

        AbstractSurefireMojo.JUnitPlatformProviderInfo prov =
                mojo.createJUnitPlatformProviderInfo(junitPlatformArtifact, testClasspathWrapper);

        assertThat(prov.isApplicable()).isTrue();

        Set<Artifact> resolvedProviderArtifacts = prov.getProviderClasspath();

        Artifact provider = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-junit-platform", surefireVersion, null, "jar", "", null);
        Artifact java5 = new DefaultArtifact(
                "org.apache.maven.surefire", "common-java5", surefireVersion, null, "jar", "", null);
        Artifact launcher = new DefaultArtifact(
                "org.junit.platform", "junit-platform-launcher", createFromVersion("1.4.0"), null, "jar", "", null);
        Artifact engine = new DefaultArtifact(
                "org.junit.platform", "junit-platform-engine", createFromVersion("1.4.0"), null, "jar", "", null);
        Artifact opentest4j =
                new DefaultArtifact("org.opentest4j", "opentest4j", createFromVersion("1.1.1"), null, "jar", "", null);
        assertThat(resolvedProviderArtifacts).hasSize(5).containsOnly(provider, java5, launcher, engine, opentest4j);

        assertThat(testClasspathWrapper.getTestDependencies())
                .hasSize(3)
                .containsEntry("third.party:artifact", testClasspathSomeTestArtifact)
                .containsEntry("org.junit.platform:junit-platform-commons", testClasspathCommons)
                .containsEntry("org.apiguardian:apiguardian-api", testClasspathApiguardian);
    }

    @Test
    public void shouldSmartlyResolveJUnit5ProviderWithJUnit5Engine() throws Exception {
        MavenProject mavenProject = new MavenProject();
        mavenProject.setArtifact(new DefaultArtifact(
                "dummy", "pom", createFromVersion("1.0.0"), null, "jar", null, mock(ArtifactHandler.class)));
        mojo.setProject(mavenProject);

        final VersionRange surefireVersion = createFromVersion("1");

        final Artifact testClasspathSomeTestArtifact = new DefaultArtifact(
                "third.party", "artifact", createFromVersion("1.0"), null, "jar", null, mock(ArtifactHandler.class));

        final Artifact testClasspathJUnit5 = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-engine",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathApiguardian = new DefaultArtifact(
                "org.apiguardian",
                "apiguardian-api",
                createFromVersion("1.0.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathCommons = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-commons",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathOpentest4j = new DefaultArtifact(
                "org.opentest4j",
                "opentest4j",
                createFromVersion("1.1.1"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Collection<Artifact> testArtifacts = asList(
                testClasspathSomeTestArtifact,
                testClasspathJUnit5,
                testClasspathApiguardian,
                testClasspathCommons,
                testClasspathOpentest4j);

        setProjectDepedenciesToMojo(testArtifacts.toArray(new Artifact[0]));

        File classesDirectory = new File("target/classes");

        File testClassesDirectory = new File("target/test-classes");

        TestClassPath testClasspathWrapper =
                new TestClassPath(testArtifacts, classesDirectory, testClassesDirectory, null);

        SurefireDependencyResolver dependencyResolver = mock(SurefireDependencyResolver.class);
        mojo.setSurefireDependencyResolver(dependencyResolver);

        when(dependencyResolver.getProviderClasspathAsMap(any(), any(), anyString(), anyString()))
                .thenReturn(artifactMapByVersionlessId(createSurefireProviderResolutionResult(surefireVersion)));

        when(dependencyResolver.resolveArtifacts(any(), any(), any(Artifact.class)))
                .thenReturn(createExpectedJUnitPlatformLauncherResolutionResult());

        mojo.setLogger(mock(Logger.class));

        invokeMethod(mojo, "setupStuff");

        Artifact junitPlatformArtifact = invokeMethod(mojo, "getJUnit5Artifact");
        assertThat(junitPlatformArtifact.getGroupId()).isEqualTo("org.junit.platform");
        assertThat(junitPlatformArtifact.getArtifactId()).isEqualTo("junit-platform-commons");
        assertThat(junitPlatformArtifact.getVersion()).isEqualTo("1.4.0");

        AbstractSurefireMojo.JUnitPlatformProviderInfo prov =
                mojo.createJUnitPlatformProviderInfo(junitPlatformArtifact, testClasspathWrapper);

        assertThat(prov.isApplicable()).isTrue();

        Artifact surefireProvider = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-junit-platform", surefireVersion, null, "jar", "", null);

        Artifact java5 = new DefaultArtifact(
                "org.apache.maven.surefire", "common-java5", surefireVersion, null, "jar", "", null);
        Artifact launcher = new DefaultArtifact(
                "org.junit.platform", "junit-platform-launcher", createFromVersion("1.4.0"), null, "jar", "", null);

        Set<Artifact> resolvedProviderArtifacts = prov.getProviderClasspath();

        assertThat(resolvedProviderArtifacts).hasSize(3).containsOnly(surefireProvider, java5, launcher);

        assertThat(testClasspathWrapper.getTestDependencies())
                .hasSize(5)
                .containsEntry("third.party:artifact", testClasspathSomeTestArtifact)
                .containsEntry("org.junit.platform:junit-platform-engine", testClasspathJUnit5)
                .containsEntry("org.apiguardian:apiguardian-api", testClasspathApiguardian)
                .containsEntry("org.junit.platform:junit-platform-commons", testClasspathCommons)
                .containsEntry("org.opentest4j:opentest4j", testClasspathOpentest4j);
    }

    @Test
    public void shouldSmartlyResolveJUnit5ProviderWithJupiterApi() throws Exception {
        MavenProject mavenProject = new MavenProject();
        mavenProject.setArtifact(new DefaultArtifact(
                "dummy", "pom", createFromVersion("1.0.0"), null, "jar", null, mock(ArtifactHandler.class)));
        mojo.setProject(mavenProject);

        final VersionRange surefireVersion = createFromVersion("1");

        final Artifact testClasspathSomeTestArtifact = new DefaultArtifact(
                "third.party", "artifact", createFromVersion("1.0"), null, "jar", null, mock(ArtifactHandler.class));

        final Artifact testClasspathJupiterApi = new DefaultArtifact(
                "org.junit.jupiter",
                "junit-jupiter-api",
                createFromVersion("5.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathApiguardian = new DefaultArtifact(
                "org.apiguardian",
                "apiguardian-api",
                createFromVersion("1.0.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathCommons = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-commons",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathOpentest4j = new DefaultArtifact(
                "org.opentest4j",
                "opentest4j",
                createFromVersion("1.1.1"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Collection<Artifact> testArtifacts = asList(
                testClasspathSomeTestArtifact,
                testClasspathJupiterApi,
                testClasspathApiguardian,
                testClasspathCommons,
                testClasspathOpentest4j);

        setProjectDepedenciesToMojo(testArtifacts.toArray(new Artifact[0]));

        File classesDirectory = new File("target/classes");

        File testClassesDirectory = new File("target/test-classes");

        TestClassPath testClasspathWrapper =
                new TestClassPath(testArtifacts, classesDirectory, testClassesDirectory, null);

        SurefireDependencyResolver dependencyResolver = mock(SurefireDependencyResolver.class);
        mojo.setSurefireDependencyResolver(dependencyResolver);

        when(dependencyResolver.getProviderClasspathAsMap(any(), any(), anyString(), anyString()))
                .thenReturn(artifactMapByVersionlessId(createSurefireProviderResolutionResult(surefireVersion)));

        Artifact jUnitPlatformLauncherArtifact = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-launcher",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        when(dependencyResolver.resolveArtifacts(any(), any(), eq(jUnitPlatformLauncherArtifact)))
                .thenReturn(createExpectedJUnitPlatformLauncherResolutionResult());

        Artifact jupiterEngineArtifact = new DefaultArtifact(
                "org.junit.jupiter",
                "junit-jupiter-engine",
                createFromVersion("5.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        when(dependencyResolver.resolveArtifacts(any(), any(), eq(jupiterEngineArtifact)))
                .thenReturn(createJupiterEngineResolutionResult());

        mojo.setLogger(mock(Logger.class));

        PluginDescriptor pluginDescriptor = mock(PluginDescriptor.class);
        mojo.setPluginDescriptor(pluginDescriptor);
        Plugin p = mock(Plugin.class);
        when(pluginDescriptor.getPlugin()).thenReturn(p);
        when(p.getDependencies()).thenReturn(Collections.emptyList());

        Artifact junitPlatformArtifact = invokeMethod(mojo, "getJUnit5Artifact");
        assertThat(junitPlatformArtifact.getGroupId()).isEqualTo("org.junit.platform");
        assertThat(junitPlatformArtifact.getArtifactId()).isEqualTo("junit-platform-commons");
        assertThat(junitPlatformArtifact.getVersion()).isEqualTo("1.4.0");

        AbstractSurefireMojo.JUnitPlatformProviderInfo prov =
                mojo.createJUnitPlatformProviderInfo(junitPlatformArtifact, testClasspathWrapper);

        assertThat(prov.isApplicable()).isTrue();

        final Artifact surefireProvider = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-junit-platform", surefireVersion, null, "jar", "", null);

        Artifact java5 = new DefaultArtifact(
                "org.apache.maven.surefire", "common-java5", surefireVersion, null, "jar", "", null);
        Artifact launcher = new DefaultArtifact(
                "org.junit.platform", "junit-platform-launcher", createFromVersion("1.4.0"), null, "jar", "", null);
        Artifact jupiterEngine = new DefaultArtifact(
                "org.junit.jupiter",
                "junit-jupiter-engine", ///// <------
                createFromVersion("5.4.0"),
                null,
                "jar",
                "",
                null);
        Artifact platformEngine = new DefaultArtifact(
                "org.junit.platform", "junit-platform-engine", createFromVersion("1.4.0"), null, "jar", "", null);

        Set<Artifact> resolvedProviderArtifacts = prov.getProviderClasspath();

        assertThat(resolvedProviderArtifacts)
                .hasSize(5)
                .containsOnly(surefireProvider, java5, launcher, jupiterEngine, platformEngine);

        assertThat(testClasspathWrapper.getTestDependencies())
                .hasSize(5)
                .containsEntry("third.party:artifact", testClasspathSomeTestArtifact)
                .containsEntry("org.junit.jupiter:junit-jupiter-api", testClasspathJupiterApi)
                .containsEntry("org.apiguardian:apiguardian-api", testClasspathApiguardian)
                .containsEntry("org.junit.platform:junit-platform-commons", testClasspathCommons)
                .containsEntry("org.opentest4j:opentest4j", testClasspathOpentest4j);
    }

    @Test
    public void shouldSmartlyResolveJUnit5ProviderWithJupiterEngine() throws Exception {
        MavenProject mavenProject = new MavenProject();
        mavenProject.setArtifact(new DefaultArtifact(
                "dummy", "pom", createFromVersion("1.0.0"), null, "jar", null, mock(ArtifactHandler.class)));
        mojo.setProject(mavenProject);

        final VersionRange surefireVersion = createFromVersion("1");

        final Artifact testClasspathSomeTestArtifact = new DefaultArtifact(
                "third.party", "artifact", createFromVersion("1.0"), null, "jar", null, mock(ArtifactHandler.class));

        final Artifact testClasspathJupiterEngine = new DefaultArtifact(
                "org.junit.jupiter",
                "junit-jupiter-engine",
                createFromVersion("5.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathPlatformEngine = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-engine",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathJupiterApi = new DefaultArtifact(
                "org.junit.jupiter",
                "junit-jupiter-api",
                createFromVersion("5.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathApiguardian = new DefaultArtifact(
                "org.apiguardian",
                "apiguardian-api",
                createFromVersion("1.0.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathCommons = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-commons",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathOpentest4j = new DefaultArtifact(
                "org.opentest4j",
                "opentest4j",
                createFromVersion("1.1.1"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Collection<Artifact> testArtifacts = asList(
                testClasspathSomeTestArtifact,
                testClasspathJupiterEngine,
                testClasspathPlatformEngine,
                testClasspathJupiterApi,
                testClasspathApiguardian,
                testClasspathCommons,
                testClasspathOpentest4j);

        setProjectDepedenciesToMojo(testArtifacts.toArray(new Artifact[0]));

        File classesDirectory = new File("target/classes");

        File testClassesDirectory = new File("target/test-classes");

        TestClassPath testClasspathWrapper =
                new TestClassPath(testArtifacts, classesDirectory, testClassesDirectory, null);

        SurefireDependencyResolver dependencyResolver = mock(SurefireDependencyResolver.class);
        mojo.setSurefireDependencyResolver(dependencyResolver);

        when(dependencyResolver.getProviderClasspathAsMap(any(), any(), anyString(), anyString()))
                .thenReturn(artifactMapByVersionlessId(createSurefireProviderResolutionResult(surefireVersion)));

        when(dependencyResolver.resolveArtifacts(any(), any(), any(Artifact.class)))
                .thenReturn(createExpectedJUnitPlatformLauncherResolutionResult());

        mojo.setLogger(mock(Logger.class));

        Artifact junitPlatformArtifact = invokeMethod(mojo, "getJUnit5Artifact");
        assertThat(junitPlatformArtifact.getGroupId()).isEqualTo("org.junit.platform");
        assertThat(junitPlatformArtifact.getArtifactId()).isEqualTo("junit-platform-commons");
        assertThat(junitPlatformArtifact.getVersion()).isEqualTo("1.4.0");

        AbstractSurefireMojo.JUnitPlatformProviderInfo prov =
                mojo.createJUnitPlatformProviderInfo(junitPlatformArtifact, testClasspathWrapper);

        assertThat(prov.isApplicable()).isTrue();

        Artifact surefireProvider = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-junit-platform", surefireVersion, null, "jar", "", null);
        Artifact java5 = new DefaultArtifact(
                "org.apache.maven.surefire", "common-java5", surefireVersion, null, "jar", "", null);
        Artifact launcher = new DefaultArtifact(
                "org.junit.platform", "junit-platform-launcher", createFromVersion("1.4.0"), null, "jar", "", null);

        Set<Artifact> resolvedProviderArtifacts = prov.getProviderClasspath();

        assertThat(resolvedProviderArtifacts).hasSize(3).containsOnly(surefireProvider, java5, launcher);

        assertThat(testClasspathWrapper.getTestDependencies())
                .hasSize(7)
                .containsEntry("third.party:artifact", testClasspathSomeTestArtifact)
                .containsEntry("org.junit.jupiter:junit-jupiter-engine", testClasspathJupiterEngine)
                .containsEntry("org.junit.platform:junit-platform-engine", testClasspathPlatformEngine)
                .containsEntry("org.junit.jupiter:junit-jupiter-api", testClasspathJupiterApi)
                .containsEntry("org.apiguardian:apiguardian-api", testClasspathApiguardian)
                .containsEntry("org.junit.platform:junit-platform-commons", testClasspathCommons)
                .containsEntry("org.opentest4j:opentest4j", testClasspathOpentest4j);
    }

    @Test
    public void shouldSmartlyResolveJUnit5ProviderWithJupiterEngineInPluginDependencies() throws Exception {
        final VersionRange surefireVersion = createFromVersion("1");

        final Artifact plugin = new DefaultArtifact(
                "org.apache.maven.surefire",
                "maven-surefire-plugin",
                surefireVersion,
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact forkedBooter = new DefaultArtifact(
                "org.apache.maven.surefire",
                "surefire-booter",
                surefireVersion,
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact pluginDepJupiterEngine = new DefaultArtifact(
                "org.junit.jupiter", "junit-jupiter-engine", createFromVersion("5.4.0"), null, "jar", "", null);

        final Artifact pluginDepPlatformEngine = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-engine",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact pluginDepJupiterApi = new DefaultArtifact(
                "org.junit.jupiter",
                "junit-jupiter-api",
                createFromVersion("5.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact pluginDepApiguardian = new DefaultArtifact(
                "org.apiguardian",
                "apiguardian-api",
                createFromVersion("1.0.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact pluginDepCommons = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-commons",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact pluginDepOpentest4j = new DefaultArtifact(
                "org.opentest4j",
                "opentest4j",
                createFromVersion("1.1.1"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        addPluginDependencies(
                plugin,
                forkedBooter,
                pluginDepJupiterEngine,
                pluginDepPlatformEngine,
                pluginDepJupiterApi,
                pluginDepApiguardian,
                pluginDepCommons,
                pluginDepOpentest4j);

        MavenProject mavenProject = new MavenProject();
        mavenProject.setArtifact(new DefaultArtifact(
                "dummy", "pom", createFromVersion("1.0.0"), null, "jar", null, mock(ArtifactHandler.class)));
        mojo.setProject(mavenProject);

        final Artifact testClasspathSomeTestArtifact = new DefaultArtifact(
                "third.party", "artifact", createFromVersion("1.0"), null, "jar", null, mock(ArtifactHandler.class));

        final Artifact testClasspathJupiterApi = new DefaultArtifact(
                "org.junit.jupiter",
                "junit-jupiter-api",
                createFromVersion("5.3.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathApiguardian = new DefaultArtifact(
                "org.apiguardian",
                "apiguardian-api",
                createFromVersion("1.0.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathCommons = new DefaultArtifact(
                "org.junit.platform",
                "junit-platform-commons",
                createFromVersion("1.4.0"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        final Artifact testClasspathOpentest4j = new DefaultArtifact(
                "org.opentest4j",
                "opentest4j",
                createFromVersion("1.1.1"),
                null,
                "jar",
                null,
                mock(ArtifactHandler.class));

        Collection<Artifact> testArtifacts = asList(
                testClasspathSomeTestArtifact,
                testClasspathJupiterApi,
                testClasspathApiguardian,
                testClasspathCommons,
                testClasspathOpentest4j);

        setProjectDepedenciesToMojo(testArtifacts.toArray(new Artifact[0]));

        File classesDirectory = new File("target/classes");

        File testClassesDirectory = new File("target/test-classes");

        TestClassPath testClasspathWrapper =
                new TestClassPath(testArtifacts, classesDirectory, testClassesDirectory, null);

        SurefireDependencyResolver dependencyResolver = mock(SurefireDependencyResolver.class);
        mojo.setSurefireDependencyResolver(dependencyResolver);

        when(dependencyResolver.getProviderClasspathAsMap(any(), any(), anyString(), anyString()))
                .thenReturn(artifactMapByVersionlessId(createSurefireProviderResolutionResult(surefireVersion)));

        when(dependencyResolver.resolveArtifacts(any(), any(), any(Artifact.class)))
                .thenReturn(createExpectedJUnitPlatformLauncherResolutionResult());

        mojo.setLogger(mock(Logger.class));

        Set<Artifact> pluginDepJupiterEngineArtifacts = new HashSet<>();
        pluginDepJupiterEngineArtifacts.add(pluginDepJupiterEngine);
        pluginDepJupiterEngineArtifacts.add(pluginDepPlatformEngine);
        pluginDepJupiterEngineArtifacts.add(pluginDepJupiterApi);
        pluginDepJupiterEngineArtifacts.add(pluginDepApiguardian);
        pluginDepJupiterEngineArtifacts.add(pluginDepCommons);
        pluginDepJupiterEngineArtifacts.add(pluginDepOpentest4j);

        when(dependencyResolver.resolvePluginDependencies(any(), any(), any(), any()))
                .thenReturn(artifactMapByVersionlessId(pluginDepJupiterEngineArtifacts));

        Artifact junitPlatformArtifact = invokeMethod(mojo, "getJUnit5Artifact");
        assertThat(junitPlatformArtifact.getGroupId()).isEqualTo("org.junit.platform");
        assertThat(junitPlatformArtifact.getArtifactId()).isEqualTo("junit-platform-engine");
        assertThat(junitPlatformArtifact.getVersion()).isEqualTo("1.4.0");

        PluginDescriptor pluginDescriptor = mock(PluginDescriptor.class);
        mojo.setPluginDescriptor(pluginDescriptor);
        Plugin p = mock(Plugin.class);
        when(pluginDescriptor.getPlugin()).thenReturn(p);
        List<Dependency> directPluginDependencies = toDependencies(pluginDepJupiterEngine);
        when(p.getDependencies()).thenReturn(directPluginDependencies);

        AbstractSurefireMojo.JUnitPlatformProviderInfo prov =
                mojo.createJUnitPlatformProviderInfo(junitPlatformArtifact, testClasspathWrapper);

        assertThat(prov.isApplicable()).isTrue();

        Artifact surefireProvider = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-junit-platform", surefireVersion, null, "jar", "", null);
        Artifact java5 = new DefaultArtifact(
                "org.apache.maven.surefire", "common-java5", surefireVersion, null, "jar", "", null);
        Artifact launcher = new DefaultArtifact(
                "org.junit.platform", "junit-platform-launcher", createFromVersion("1.4.0"), null, "jar", "", null);
        Artifact jupiterEngine = new DefaultArtifact(
                "org.junit.jupiter", "junit-jupiter-engine", createFromVersion("5.4.0"), null, "jar", "", null);
        Artifact platformEngine = new DefaultArtifact(
                "org.junit.platform", "junit-platform-engine", createFromVersion("1.4.0"), null, "jar", "", null);

        Set<Artifact> resolvedProviderArtifacts = prov.getProviderClasspath();

        assertThat(resolvedProviderArtifacts)
                .hasSize(5)
                .containsOnly(surefireProvider, java5, launcher, jupiterEngine, platformEngine);

        assertThat(testClasspathWrapper.getTestDependencies())
                .hasSize(5)
                .containsEntry("third.party:artifact", testClasspathSomeTestArtifact)
                .containsEntry("org.junit.jupiter:junit-jupiter-api", testClasspathJupiterApi)
                .containsEntry("org.apiguardian:apiguardian-api", testClasspathApiguardian)
                .containsEntry("org.junit.platform:junit-platform-commons", testClasspathCommons)
                .containsEntry("org.opentest4j:opentest4j", testClasspathOpentest4j);
    }

    @Test
    public void shouldConvertJunitEngineParameters() throws Exception {
        Properties properties = new Properties();
        setInternalState(mojo, "properties", properties);

        invokeMethod(mojo, "convertJunitEngineParameters");
        assertThat(properties).isEmpty();

        mojo.setIncludeJUnit5Engines(new String[0]);
        mojo.setExcludeJUnit5Engines(new String[0]);
        invokeMethod(mojo, "convertJunitEngineParameters");
        assertThat(properties).isEmpty();

        mojo.setIncludeJUnit5Engines(new String[] {"e1", "e2"});
        invokeMethod(mojo, "convertJunitEngineParameters");
        assertThat(properties).containsEntry("includejunit5engines", "e1,e2");

        mojo.setExcludeJUnit5Engines(new String[] {"e1", "e2"});
        invokeMethod(mojo, "convertJunitEngineParameters");
        assertThat(properties).containsEntry("excludejunit5engines", "e1,e2");
    }

    private static Set<Artifact> createJUnitPlatformLauncherResolutionResult(
            Artifact junit5Engine, Artifact apiguardian, Artifact commons, Artifact opentest4j) {
        Set<Artifact> resolvedLauncherArtifacts = new HashSet<>();
        Artifact launcher = new DefaultArtifact(
                "org.junit.platform", "junit-platform-launcher", commons.getVersionRange(), null, "jar", "", null);
        resolvedLauncherArtifacts.add(launcher);
        resolvedLauncherArtifacts.add(apiguardian);
        resolvedLauncherArtifacts.add(junit5Engine);
        resolvedLauncherArtifacts.add(commons);
        resolvedLauncherArtifacts.add(opentest4j);
        resolvedLauncherArtifacts.remove(null);
        return resolvedLauncherArtifacts;
    }

    private static Set<Artifact> createJupiterEngineResolutionResult() {
        Set<Artifact> resolvedLauncherArtifacts = new HashSet<>();
        resolvedLauncherArtifacts.add(new DefaultArtifact(
                "org.junit.jupiter", "junit-jupiter-engine", createFromVersion("5.4.0"), null, "jar", "", null));
        resolvedLauncherArtifacts.add(new DefaultArtifact(
                "org.junit.jupiter", "junit-jupiter-api", createFromVersion("5.4.0"), null, "jar", "", null));
        resolvedLauncherArtifacts.add(new DefaultArtifact(
                "org.junit.platform", "junit-platform-engine", createFromVersion("1.4.0"), null, "jar", "", null));
        resolvedLauncherArtifacts.add(new DefaultArtifact(
                "org.apiguardian", "apiguardian-api", createFromVersion("1.0.0"), null, "jar", "", null));
        resolvedLauncherArtifacts.add(
                new DefaultArtifact("org.opentest4j", "opentest4j", createFromVersion("1.1.1"), null, "jar", "", null));
        resolvedLauncherArtifacts.add(new DefaultArtifact(
                "org.junit.platform", "junit-platform-commons", createFromVersion("1.4.0"), null, "jar", "", null));
        return resolvedLauncherArtifacts;
    }

    private static Set<Artifact> createExpectedJUnitPlatformLauncherResolutionResult() {
        Artifact engine = new DefaultArtifact(
                "org.junit.platform", "junit-platform-engine", createFromVersion("1.4.0"), null, "jar", "", null);
        Artifact commons = new DefaultArtifact(
                "org.junit.platform", "junit-platform-commons", createFromVersion("1.4.0"), null, "jar", "", null);
        Artifact apiguardian = new DefaultArtifact(
                "org.apiguardian", "apiguardian-api", createFromVersion("1.0.0"), null, "jar", "", null);
        Artifact opentest4j =
                new DefaultArtifact("org.opentest4j", "opentest4j", createFromVersion("1.1.1"), null, "jar", "", null);
        return createJUnitPlatformLauncherResolutionResult(engine, apiguardian, commons, opentest4j);
    }

    private static Set<Artifact> createSurefireProviderResolutionResult(VersionRange surefireVersion) {

        Artifact provider = new DefaultArtifact(
                "org.apache.maven.surefire", "surefire-junit-platform", surefireVersion, null, "jar", "", null);
        Artifact java5 = new DefaultArtifact(
                "org.apache.maven.surefire", "common-java5", surefireVersion, null, "jar", "", null);
        Artifact launcher = new DefaultArtifact(
                "org.junit.platform", "junit-platform-launcher", createFromVersion("1.3.2"), null, "jar", "", null);
        Artifact apiguardian = new DefaultArtifact(
                "org.apiguardian", "apiguardian-api", createFromVersion("1.0.0"), null, "jar", "", null);
        Artifact engine = new DefaultArtifact(
                "org.junit.platform", "junit-platform-engine", createFromVersion("1.3.2"), null, "jar", "", null);
        Artifact commons = new DefaultArtifact(
                "org.junit.platform", "junit-platform-commons", createFromVersion("1.3.2"), null, "jar", "", null);
        Artifact opentest4j =
                new DefaultArtifact("org.opentest4j", "opentest4j", createFromVersion("1.1.1"), null, "jar", "", null);

        Set<Artifact> providerArtifacts = new HashSet<>();
        providerArtifacts.add(provider);
        providerArtifacts.add(java5);
        providerArtifacts.add(launcher);
        providerArtifacts.add(apiguardian);
        providerArtifacts.add(engine);
        providerArtifacts.add(commons);
        providerArtifacts.add(opentest4j);

        return providerArtifacts;
    }

    @Test
    public void shouldVerifyConfigParameters() throws Exception {

        Mojo mojo = new Mojo() {
            @Override
            public File getTestClassesDirectory() {
                return new File(System.getProperty("user.dir"), "target/test-classes");
            }

            @Override
            protected String getEnableProcessChecker() {
                return "fake";
            }
        };

        MojoFailureException m = assertThrows(MojoFailureException.class, mojo::verifyParameters);
        assertThat(m.getMessage())
                .isEqualTo("Unexpected value 'fake' in the configuration parameter 'enableProcessChecker'.");
    }

    @Test
    public void shouldFailWhenSuiteXmlFilesAreSet() {
        Mojo mojo = new Mojo() {
            @Override
            protected File[] getSuiteXmlFiles() {
                return new File[] {new File("testng.xml")};
            }

            @Override
            protected String getPluginName() {
                return "surefire";
            }
        };

        MojoFailureException m = assertThrows(MojoFailureException.class, mojo::verifyParameters);
        assertThat(m.getMessage())
                .startsWith("Parameter \"suiteXmlFiles\" is not supported since 3.6.0")
                .endsWith("or keep using maven-surefire-plugin 3.5.x.");
    }

    @Test
    public void shouldAcceptEmptySuiteXmlFiles() throws Exception {
        Mojo mojo = new Mojo() {
            @Override
            protected File[] getSuiteXmlFiles() {
                return new File[0];
            }
        };

        mojo.ensureNoSuiteXmlFiles();
    }

    @Test
    public void shouldNotRequireTestFrameworkWhenNoGroupsSelected() throws Exception {
        givenProjectArtifact();

        invokeMethod(mojo, "warnIfDefunctGroupsCombinations");
    }

    @Test
    public void shouldFailWhenGroupsSelectedAndNoTestFrameworkOnClasspath() {
        givenProjectArtifact();
        setInternalState(mojo, "excludedGroups", "SlowTest");

        Exception e = assertThrows(Exception.class, () -> invokeMethod(mojo, "warnIfDefunctGroupsCombinations"));
        assertThat(e.getCause())
                .isInstanceOf(MojoFailureException.class)
                .hasMessageStartingWith("groups/excludedGroups are specified but no test framework");
    }

    @Test
    public void shouldLeaveAnUnsupportedJunitVersionToProviderResolution() throws Exception {
        givenProjectArtifact();
        givenJunitOnTestClasspath("4.11");
        setInternalState(mojo, "excludedGroups", "SlowTest");

        // createProviders() rejects this JUnit and names its version, so this check stays quiet
        invokeMethod(mojo, "warnIfDefunctGroupsCombinations");
    }

    @Test
    public void shouldAcceptGroupsWithSupportedJunit4() throws Exception {
        givenProjectArtifact();
        givenJunitOnTestClasspath("4.12");
        setInternalState(mojo, "excludedGroups", "SlowTest");

        invokeMethod(mojo, "warnIfDefunctGroupsCombinations");
    }

    private void givenProjectArtifact() {
        Artifact projectArtifact = mojo.getMojoArtifact();
        MavenProject project = mock(MavenProject.class);
        when(project.getArtifact()).thenReturn(projectArtifact);
        mojo.setProject(project);
    }

    private void givenJunitOnTestClasspath(String version) {
        mojo.setJunitArtifactName("junit:junit");
        setProjectDepedenciesToMojo(new DefaultArtifact(
                "junit", "junit", createFromVersion(version), "test", "jar", null, mock(ArtifactHandler.class)));
    }

    @Test
    public void shouldAcceptTestNgOnlyParallelModesWithTestNg() throws Exception {
        Artifact projectArtifact = mojo.getMojoArtifact();
        MavenProject project = mock(MavenProject.class);
        when(project.getArtifact()).thenReturn(projectArtifact);
        mojo.setProject(project);
        mojo.setTestNGArtifactName("org.testng:testng");
        setProjectDepedenciesToMojo(new DefaultArtifact(
                "org.testng", "testng", createFromVersion("7.4.0"), "test", "jar", null, mock(ArtifactHandler.class)));

        invokeMethod(mojo, "checkNonForkedThreads", "tests");
        invokeMethod(mojo, "checkNonForkedThreads", "instances");
    }

    @Test
    public void shouldRejectTestNgOnlyParallelModesWithoutTestNg() {
        Artifact projectArtifact = mojo.getMojoArtifact();
        MavenProject project = mock(MavenProject.class);
        when(project.getArtifact()).thenReturn(projectArtifact);
        mojo.setProject(project);
        mojo.setTestNGArtifactName("org.testng:testng");

        Exception e = assertThrows(Exception.class, () -> invokeMethod(mojo, "checkNonForkedThreads", "tests"));
        assertThat(e.getCause()).isInstanceOf(MojoFailureException.class).hasMessage("Illegal parallel='tests'");
    }

    @Test
    public void shouldWarnAboutParametersIgnoredByJUnitPlatform() {
        Logger logger = mock(Logger.class);
        Mojo mojo = new Mojo();
        mojo.setLogger(logger);
        mojo.setUseUnlimitedThreads(true);
        mojo.setThreadCountSuites(2);
        mojo.setParallelOptimized(false);
        mojo.setObjectFactory("org.example.MyObjectFactory");

        mojo.warnIfIgnoredByJUnitPlatform();

        verify(logger)
                .warn("These parameters are ignored when tests run on the JUnit Platform and are deprecated: "
                        + "useUnlimitedThreads, threadCountSuites, parallelOptimized, objectFactory.");
    }

    @Test
    public void shouldLeaveVintageParallelUnsetWhenParallelIsNotConfigured() throws Exception {
        assertThat(vintageParallelEnabledFor(null)).isNull();
    }

    @Test
    public void shouldDisableVintageParallelWhenParallelIsNone() throws Exception {
        assertThat(vintageParallelEnabledFor("none")).isEqualTo("false");
    }

    @Test
    public void shouldEnableVintageParallelWhenParallelIsClasses() throws Exception {
        assertThat(vintageParallelEnabledFor("classes")).isEqualTo("true");
    }

    private static String vintageParallelEnabledFor(String parallel) throws Exception {
        Mojo mojo = new Mojo();
        mojo.setLogger(mock(Logger.class));
        Properties properties = new Properties();
        mojo.setProperties(properties);
        mojo.setParallel(parallel);

        mojo.convertJunitCoreParameters();

        return properties.getProperty("junit.vintage.execution.parallel.enabled");
    }

    @Test
    public void shouldNotWarnWhenIgnoredParametersKeepTheirDefaults() {
        Logger logger = mock(Logger.class);
        Mojo mojo = new Mojo();
        mojo.setLogger(logger);
        mojo.setParallelOptimized(true);

        mojo.warnIfIgnoredByJUnitPlatform();

        verify(logger, times(0)).warn(anyString());
    }

    @Test
    public void shouldStringifyNonStringSystemPropertyVariableValues() {
        Mojo mojo = new Mojo();

        mojo.setSystemPropertyVariables(singletonMap("isOffline", true));

        assertThat(mojo.getSystemPropertyVariables()).containsExactly(entry("isOffline", "true"));
    }

    @Test
    public void shouldFailWhenArgLineIsSetAndNotForking() {
        givenProjectWithModelProperties(new Properties());
        mojo.forkCount = "0";
        mojo.setArgLine("-javaagent:jacocoagent.jar");

        InvocationTargetException e = assertThrows(
                InvocationTargetException.class, () -> invokeMethod(mojo, "ensureNoArgLineWhenNotForking"));
        assertThat(e.getCause())
                .isInstanceOf(MojoFailureException.class)
                .hasMessage("argLine cannot be applied because forkCount is 0 and the tests run "
                        + "inside the Maven JVM. Remove argLine or set forkCount to 1 or more.");
    }

    @Test
    public void shouldFailWhenArgLinePlaceholderResolvesToJvmOptionsAndNotForking() {
        Properties modelProperties = new Properties();
        modelProperties.setProperty("jacocoArgLine", "-javaagent:jacocoagent.jar");
        givenProjectWithModelProperties(modelProperties);
        mojo.forkCount = "0";
        mojo.setArgLine("@{jacocoArgLine}");

        InvocationTargetException e = assertThrows(
                InvocationTargetException.class, () -> invokeMethod(mojo, "ensureNoArgLineWhenNotForking"));
        assertThat(e.getCause())
                .isInstanceOf(MojoFailureException.class)
                .hasMessageStartingWith("argLine cannot be applied because forkCount is 0");
    }

    @Test
    public void shouldAcceptArgLineWhenForking() throws Exception {
        givenProjectWithModelProperties(new Properties());
        mojo.forkCount = "1";
        mojo.setArgLine("-javaagent:jacocoagent.jar");

        invokeMethod(mojo, "ensureNoArgLineWhenNotForking");
    }

    @Test
    public void shouldAcceptMissingArgLineWhenNotForking() throws Exception {
        mojo.forkCount = "0";

        invokeMethod(mojo, "ensureNoArgLineWhenNotForking");
    }

    @Test
    public void shouldAcceptBlankArgLineWhenNotForking() throws Exception {
        mojo.forkCount = "0";
        mojo.setArgLine(" \n ");

        invokeMethod(mojo, "ensureNoArgLineWhenNotForking");
    }

    @Test
    public void shouldAcceptArgLineResolvingToNothingWhenNotForking() throws Exception {
        Properties modelProperties = new Properties();
        modelProperties.setProperty("jacocoArgLine", "");
        givenProjectWithModelProperties(modelProperties);
        mojo.forkCount = "0";
        mojo.setArgLine("@{jacocoArgLine}");

        invokeMethod(mojo, "ensureNoArgLineWhenNotForking");
    }

    private void givenProjectWithModelProperties(Properties modelProperties) {
        Model model = new Model();
        model.setProperties(modelProperties);
        MavenProject project = mock(MavenProject.class);
        when(project.getModel()).thenReturn(model);
        mojo.setProject(project);
    }

    private void setProjectDepedenciesToMojo(Artifact... deps) {
        for (Artifact dep : deps) {
            mojo.getProjectArtifactMap().put(dep.getGroupId() + ":" + dep.getArtifactId(), dep);
        }
    }

    private void addPluginDependencies(Artifact... deps) {
        for (Artifact dep : deps) {
            mojo.getPluginArtifactMap().put(dep.getGroupId() + ":" + dep.getArtifactId(), dep);
        }
    }

    /**
     *
     */
    public static class Mojo extends AbstractSurefireMojo implements SurefireReportParameters {
        private File mainBuildPath;

        private File testClassesDirectory;

        private boolean useModulePath;

        private int failOnFlakeCount;

        private String[] includeJUnit5Engines;

        private String[] excludeJUnit5Engines;

        private List<Artifact> projectTestArtifacts;

        private File includesFile;

        private File excludesFile;

        private List<String> includes;

        private List<String> excludes;

        private String test;

        private boolean testFailureIgnore;

        private JUnitPlatformProviderInfo createJUnitPlatformProviderInfo(
                Artifact junitPlatformArtifact, TestClassPath testClasspathWrapper) {
            return new JUnitPlatformProviderInfo(
                    null,
                    junitPlatformArtifact,
                    testClasspathWrapper,
                    null,
                    getBooterArtifact(),
                    getSurefireDependencyResolver(),
                    mock(MavenSession.class),
                    mock(MavenProject.class),
                    getPluginDescriptor(),
                    getPluginArtifactMap(),
                    getConsoleLogger(),
                    null);
        }

        void setProjectTestArtifacts(List<Artifact> projectTestArtifacts) {
            this.projectTestArtifacts = projectTestArtifacts;
        }

        List<Artifact> productionProjectTestArtifacts() {
            return super.getProjectTestArtifacts();
        }

        @Override
        List<Artifact> getProjectTestArtifacts() {
            return projectTestArtifacts;
        }

        @Override
        protected void logDebugOrCliShowErrors(String s) {
            // do nothing
        }

        @Override
        protected String getPluginName() {
            return null;
        }

        @Override
        protected int getRerunFailingTestsCount() {
            return 0;
        }

        @Override
        protected boolean isRunLastFailed() {
            return false;
        }

        @Override
        public boolean isSkipTests() {
            return false;
        }

        @Override
        public void setSkipTests(boolean skipTests) {}

        @Override
        public boolean isSkipExec() {
            return false;
        }

        @Override
        public void setSkipExec(boolean skipExec) {}

        @Override
        public boolean isSkip() {
            return false;
        }

        @Override
        public void setSkip(boolean skip) {}

        @Override
        public boolean isTestFailureIgnore() {
            return testFailureIgnore;
        }

        @Override
        public void setTestFailureIgnore(boolean testFailureIgnore) {
            this.testFailureIgnore = testFailureIgnore;
        }

        @Override
        public File getBasedir() {
            return null;
        }

        @Override
        public void setBasedir(File basedir) {}

        @Override
        public File getTestClassesDirectory() {
            return testClassesDirectory;
        }

        @Override
        public void setTestClassesDirectory(File testClassesDirectory) {
            this.testClassesDirectory = testClassesDirectory;
        }

        @Override
        public File getMainBuildPath() {
            return mainBuildPath;
        }

        @Override
        public void setMainBuildPath(File mainBuildPath) {
            this.mainBuildPath = mainBuildPath;
        }

        @Override
        public File getReportsDirectory() {
            return null;
        }

        @Override
        public void setReportsDirectory(File reportsDirectory) {}

        @Override
        public String getTest() {
            return test;
        }

        @Override
        public void setTest(String test) {
            this.test = test;
        }

        @Override
        public List<String> getIncludes() {
            return includes;
        }

        @Override
        public void setIncludes(List<String> includes) {
            this.includes = includes;
        }

        void setIncludesFile(File includesFile) {
            this.includesFile = includesFile;
        }

        @Override
        public File getIncludesFile() {
            return includesFile;
        }

        @Override
        public List<String> getExcludes() {
            return excludes;
        }

        @Override
        public void setExcludes(List<String> excludes) {
            this.excludes = excludes;
        }

        @Override
        public boolean isPrintSummary() {
            return false;
        }

        @Override
        public void setPrintSummary(boolean printSummary) {}

        @Override
        public String getReportFormat() {
            return null;
        }

        @Override
        public void setReportFormat(String reportFormat) {}

        @Override
        public boolean isUseFile() {
            return false;
        }

        @Override
        public void setUseFile(boolean useFile) {}

        @Override
        public String getDebugForkedProcess() {
            return null;
        }

        @Override
        public void setDebugForkedProcess(String debugForkedProcess) {}

        @Override
        public int getForkedProcessTimeoutInSeconds() {
            return 0;
        }

        @Override
        public void setForkedProcessTimeoutInSeconds(int forkedProcessTimeoutInSeconds) {}

        @Override
        public int getForkedProcessExitTimeoutInSeconds() {
            return 0;
        }

        @Override
        public void setForkedProcessExitTimeoutInSeconds(int forkedProcessTerminationTimeoutInSeconds) {}

        @Override
        public double getParallelTestsTimeoutInSeconds() {
            return 0;
        }

        @Override
        public void setParallelTestsTimeoutInSeconds(double parallelTestsTimeoutInSeconds) {}

        @Override
        public double getParallelTestsTimeoutForcedInSeconds() {
            return 0;
        }

        @Override
        public void setParallelTestsTimeoutForcedInSeconds(double parallelTestsTimeoutForcedInSeconds) {}

        @Override
        public boolean isUseSystemClassLoader() {
            return false;
        }

        @Override
        public void setUseSystemClassLoader(boolean useSystemClassLoader) {}

        @Override
        public boolean isUseManifestOnlyJar() {
            return false;
        }

        @Override
        public void setUseManifestOnlyJar(boolean useManifestOnlyJar) {}

        @Override
        public String getEncoding() {
            return null;
        }

        @Override
        public void setEncoding(String encoding) {}

        @Override
        public boolean getFailIfNoSpecifiedTests() {
            return false;
        }

        @Override
        public void setFailIfNoSpecifiedTests(boolean failIfNoSpecifiedTests) {}

        @Override
        public int getSkipAfterFailureCount() {
            return 0;
        }

        @Override
        public String getShutdown() {
            return null;
        }

        void setExcludesFile(File excludesFile) {
            this.excludesFile = excludesFile;
        }

        @Override
        public File getExcludesFile() {
            return excludesFile;
        }

        @Override
        protected String[] getExcludedEnvironmentVariables() {
            return new String[0];
        }

        @Override
        public String getRunOrder() {
            return null;
        }

        @Override
        public void setRunOrder(String runOrder) {}

        @Override
        public Long getRunOrderRandomSeed() {
            return null;
        }

        @Override
        public void setRunOrderRandomSeed(Long runOrderRandomSeed) {}

        @Override
        public String getRunOrderStatisticsFileChecksum() {
            return null;
        }

        @Override
        public void setRunOrderStatisticsFileChecksum(String runOrderStatisticsFileChecksum) {}

        @Override
        protected void handleSummary(RunResult summary, Exception firstForkException) {}

        @Override
        protected boolean isSkipExecution() {
            return false;
        }

        @Override
        protected String[] getDefaultIncludes() {
            return new String[0];
        }

        @Override
        protected String getReportSchemaLocation() {
            return null;
        }

        @Override
        protected boolean useModulePath() {
            return useModulePath;
        }

        @Override
        protected void setUseModulePath(boolean useModulePath) {
            this.useModulePath = useModulePath;
        }

        @Override
        protected String getEnableProcessChecker() {
            return null;
        }

        @Override
        protected ForkNodeFactory getForkNode() {
            return null;
        }

        @Override
        protected Artifact getMojoArtifact() {
            return new DefaultArtifact(
                    "org.apache.maven.surefire",
                    "maven-surefire-plugin",
                    createFromVersion("1"),
                    null,
                    "jar",
                    null,
                    mock(ArtifactHandler.class));
        }

        @Override
        public File getSystemPropertiesFile() {
            return null;
        }

        @Override
        public void setSystemPropertiesFile(File systemPropertiesFile) {}

        public void setToolchain(Toolchain toolchain) {
            setInternalState(this, "toolchain", toolchain);
        }

        public void setJvm(String jvm) {
            setInternalState(this, "jvm", jvm);
        }

        @Override
        public int getFailOnFlakeCount() {
            return failOnFlakeCount;
        }

        @Override
        public void setFailOnFlakeCount(int failOnFlakeCount) {
            this.failOnFlakeCount = failOnFlakeCount;
        }

        @Override
        public String[] getIncludeJUnit5Engines() {
            return includeJUnit5Engines;
        }

        @Override
        public void setIncludeJUnit5Engines(String[] includeJUnit5Engines) {
            this.includeJUnit5Engines = includeJUnit5Engines;
        }

        @Override
        public String[] getExcludeJUnit5Engines() {
            return excludeJUnit5Engines;
        }

        @Override
        public void setExcludeJUnit5Engines(String[] excludeJUnit5Engines) {
            this.excludeJUnit5Engines = excludeJUnit5Engines;
        }
    }

    @Test
    public void shouldNotPerformMethodFilteringOnIncludes() throws Exception {
        Mojo plugin = new Mojo();

        File includesExcludes =
                Files.createTempFile(tempFolder, "surefire", "includes").toFile();
        FileUtils.write(includesExcludes, "AnotherTest#method", UTF_8);
        plugin.setIncludesFile(includesExcludes);

        List<String> includes = new LinkedList<>();
        includes.add("AnotherTest#method ");
        plugin.setIncludes(includes);

        VersionRange version = VersionRange.createFromVersion("1.0");
        ArtifactHandler handler = new DefaultArtifactHandler();
        Artifact testDeps = new DefaultArtifact("g", "a", version, "compile", "jar", null, handler);
        File artifactFile = Files.createTempFile(tempFolder, "surefire", ".jar").toFile();
        testDeps.setFile(artifactFile);
        plugin.setProjectTestArtifacts(singletonList(testDeps));
        plugin.setDependenciesToScan(new String[] {"g:a"});

        Exception e = assertThrows(Exception.class, plugin::scanDependencies);
        assertThat(e.getMessage()).isEqualTo("Method filter prohibited in includes parameter: AnotherTest#method ");
    }

    @Test
    public void shouldFilterTestsOnIncludesFile() throws Exception {
        Mojo plugin = new Mojo();

        plugin.setLogger(mock(Logger.class));

        File includes = Files.createTempFile(tempFolder, "surefire", "includes").toFile();
        FileUtils.write(includes, "AnotherTest#method", UTF_8);
        plugin.setIncludesFile(includes);

        VersionRange version = VersionRange.createFromVersion("1.0");
        ArtifactHandler handler = new DefaultArtifactHandler();
        Artifact testDeps = new DefaultArtifact("g", "a", version, "compile", "test-jar", null, handler);
        File classes = Files.createTempDirectory(tempFolder, "surefire-classes").toFile();
        testDeps.setFile(classes);
        assertThat(new File(classes, "AnotherTest.class").createNewFile()).isTrue();
        plugin.setProjectTestArtifacts(singletonList(testDeps));
        plugin.setDependenciesToScan(new String[] {"g:a"});

        DefaultScanResult result = plugin.scanDependencies();
        assertThat(result.getClasses()).hasSize(1);
        assertThat(result.getClasses().iterator().next()).isEqualTo("AnotherTest");
    }

    @Test
    public void shouldFilterTestsOnExcludesFile() throws Exception {
        Mojo plugin = new Mojo();

        plugin.setLogger(mock(Logger.class));

        File excludes =
                Files.createTempFile(tempFolder, "surefire", "-excludes").toFile();
        FileUtils.write(excludes, "AnotherTest", UTF_8);
        plugin.setExcludesFile(excludes);

        VersionRange version = VersionRange.createFromVersion("1.0");
        ArtifactHandler handler = new DefaultArtifactHandler();
        Artifact testDeps = new DefaultArtifact("g", "a", version, "compile", "test-jar", null, handler);
        File classes = Files.createTempDirectory(tempFolder, "surefire-classes").toFile();
        testDeps.setFile(classes);
        assertThat(new File(classes, "AnotherTest.class").createNewFile()).isTrue();
        plugin.setProjectTestArtifacts(singletonList(testDeps));
        plugin.setDependenciesToScan(new String[] {"g:a"});

        DefaultScanResult result = plugin.scanDependencies();
        assertThat(result.getClasses()).isEmpty();
    }

    @Test
    public void shouldFilterTestsOnExcludes() throws Exception {
        Mojo plugin = new Mojo();

        plugin.setLogger(mock(Logger.class));

        plugin.setExcludes(singletonList("AnotherTest"));

        VersionRange version = VersionRange.createFromVersion("1.0");
        ArtifactHandler handler = new DefaultArtifactHandler();
        Artifact testDeps = new DefaultArtifact("g", "a", version, "compile", "jar", null, handler);
        File classes = Files.createTempDirectory(tempFolder, "surefire-classes").toFile();
        testDeps.setFile(classes);
        assertThat(new File(classes, "AnotherTest.class").createNewFile()).isTrue();
        plugin.setProjectTestArtifacts(singletonList(testDeps));
        plugin.setDependenciesToScan(new String[] {"g:a"});

        DefaultScanResult result = plugin.scanDependencies();
        assertThat(result.getClasses()).isEmpty();
    }

    @Test
    public void shouldFilterTestMethodsOnExcludes() throws Exception {
        Mojo plugin = new Mojo();

        plugin.setLogger(mock(Logger.class));

        plugin.setExcludes(singletonList("AnotherTest#method"));

        VersionRange version = VersionRange.createFromVersion("1.0");
        ArtifactHandler handler = new DefaultArtifactHandler();
        Artifact testDeps = new DefaultArtifact("g", "a", version, "compile", "test-jar", null, handler);
        File classes = Files.createTempDirectory(tempFolder, "surefire-classes").toFile();
        testDeps.setFile(classes);
        assertThat(new File(classes, "AnotherTest.class").createNewFile()).isTrue();
        plugin.setProjectTestArtifacts(singletonList(testDeps));
        plugin.setDependenciesToScan(new String[] {"g:a"});

        // the class is kept, only its method is skipped
        DefaultScanResult result = plugin.scanDependencies();
        assertThat(result.getClasses()).containsExactly("AnotherTest");

        TestListResolver specificTests = plugin.getSpecificTests();
        assertThat(specificTests.shouldRun("AnotherTest.class", "method")).isFalse();
        assertThat(specificTests.shouldRun("AnotherTest.class", "otherMethod")).isTrue();
    }

    @Test
    public void shouldPassOnlyMethodExcludesToMethodFilter() throws Exception {
        Mojo plugin = new Mojo();

        plugin.setExcludes(asList("**/SlowTest.java", "pkg/AnotherTest#method, **/UnstableTest.java", null));

        TestListResolver specificTests = plugin.getSpecificTests();
        assertThat(specificTests.getIncludedPatterns()).isEmpty();
        assertThat(specificTests.getExcludedPatterns()).hasSize(1);
        assertThat(specificTests.shouldRun("pkg/AnotherTest.class", "method")).isFalse();
        assertThat(specificTests.shouldRun("pkg/SlowTest.class", "method")).isTrue();
    }

    @Test
    public void shouldIgnoreMethodExcludesWhenTestIsSet() throws Exception {
        Mojo plugin = new Mojo();

        plugin.setExcludes(singletonList("AnotherTest#method"));
        plugin.setTest("AnotherTest");

        TestListResolver specificTests = plugin.getSpecificTests();
        assertThat(specificTests.getExcludedPatterns()).isEmpty();
        assertThat(specificTests.shouldRun("AnotherTest.class", "method")).isTrue();
    }

    @Test
    public void shouldUseLastFailedTestsInsteadOfTheTestParameter() throws Exception {
        Mojo plugin = new Mojo();

        plugin.setExcludes(singletonList("**/SlowTest.java"));
        plugin.setTest("FooTest");

        setInternalState(plugin, "lastFailedTests", "pkg.FooTest#b,!pkg.FooTest#c");

        TestListResolver specificTests = plugin.getSpecificTests();
        assertThat(specificTests.shouldRun("pkg/FooTest.class", "b")).isTrue();
        assertThat(specificTests.shouldRun("pkg/FooTest.class", "a")).isFalse();
        assertThat(specificTests.shouldRun("pkg/FooTest.class", "c")).isFalse();
        assertThat(specificTests.shouldRun("pkg/OtherTest.class", null)).isFalse();
        // a failed test may have been removed since, that's not a failure
        assertThat(invokeMethod(plugin, "getEffectiveFailIfNoTests").toString()).isEqualTo("NONE");
        // the test parameter doesn't change, so neither does the config checksum
        assertThat(plugin.getTest()).isEqualTo("FooTest");
    }

    @Test
    public void shouldUseOnlySpecificTests() throws Exception {
        Mojo plugin = new Mojo();

        plugin.setLogger(mock(Logger.class));

        File includes =
                Files.createTempFile(tempFolder, "surefire", "-includes").toFile();
        FileUtils.write(includes, "AnotherTest", UTF_8);
        plugin.setIncludesFile(includes);
        plugin.setTest("DifferentTest");

        VersionRange version = VersionRange.createFromVersion("1.0");
        ArtifactHandler handler = new DefaultArtifactHandler();
        Artifact testDeps = new DefaultArtifact("g", "a", version, "compile", "test-jar", null, handler);
        File classes = Files.createTempDirectory(tempFolder, "surefire-classes").toFile();
        testDeps.setFile(classes);
        assertThat(new File(classes, "AnotherTest.class").createNewFile()).isTrue();
        plugin.setProjectTestArtifacts(singletonList(testDeps));
        plugin.setDependenciesToScan(new String[] {"g:a"});

        DefaultScanResult result = plugin.scanDependencies();
        assertThat(result.getClasses()).isEmpty();
    }

    @Test
    public void testSetupProperties() {
        Mojo plugin = new Mojo() {

            @Override
            Properties getUserProperties() {
                Properties properties = new Properties();
                properties.put("userProperties1", "source4");
                return properties;
            }

            @Override
            public File getBasedir() {
                return new File("target");
            }

            @Override
            public String getLocalRepositoryPath() {
                return "local/repository/path";
            }

            @Override
            public File getSystemPropertiesFile() {
                Properties systemProperties = new Properties();
                systemProperties.put("systemProperties2", "source2");
                systemProperties.put("systemProperties3", "source2");
                systemProperties.put("userProperties1", "source2");
                try {
                    File propertiesFile =
                            Files.createTempFile(tempFolder, "test", ".tmp").toFile();
                    try (OutputStream outputStream = Files.newOutputStream(propertiesFile.toPath())) {
                        systemProperties.store(outputStream, "comments");
                    }
                    return propertiesFile;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };

        plugin.setLogger(mock(Logger.class));
        /* expected order of precedence:
         * 1. systemProperties
         * 2. getSystemPropertiesFile()
         * 3. systemPropertyVariables
         * 4. getUserProperties()
         */
        plugin.forkCount = "1";
        plugin.promoteUserPropertiesToSystemProperties = true;
        Properties systemProperties = new Properties();
        systemProperties.put("systemProperties1", "source1");
        systemProperties.put("systemProperties2", "source1");
        systemProperties.put("systemProperties3", "source1");
        systemProperties.put("userProperties1", "source1");
        plugin.systemProperties = systemProperties;
        Map<String, String> systemPropertyVariables = new HashMap<>();
        systemPropertyVariables.put("systemProperties3", "source3");
        systemPropertyVariables.put("userProperties1", "source3");
        plugin.systemPropertyVariables = systemPropertyVariables;
        SurefireProperties properties = plugin.setupProperties();
        assertThat(properties)
                .containsOnly(
                        Assertions.entry("systemProperties1", "source1"),
                        Assertions.entry("systemProperties2", "source2"),
                        Assertions.entry("systemProperties3", "source3"),
                        Assertions.entry("userProperties1", "source4"),
                        Assertions.entry("localRepository", "local/repository/path"),
                        Assertions.entry("basedir", new File("target").getAbsolutePath()));

        // and without user properties
        plugin.promoteUserPropertiesToSystemProperties = false;
        properties = plugin.setupProperties();
        assertThat(properties)
                .containsOnly(
                        Assertions.entry("systemProperties1", "source1"),
                        Assertions.entry("systemProperties2", "source2"),
                        Assertions.entry("systemProperties3", "source3"),
                        Assertions.entry("userProperties1", "source3"),
                        Assertions.entry("localRepository", "local/repository/path"),
                        Assertions.entry("basedir", new File("target").getAbsolutePath()));
    }

    @Test
    public void shouldNotSkipWhenOnlyIncludesFileExcludesFileExtraDependenciesOrToolchainChange() {
        Mojo plugin = new Mojo() {
            @Override
            public String getLocalRepositoryPath() {
                return "local/repository/path";
            }
        };
        plugin.setLogger(mock(Logger.class));
        plugin.setProjectArtifactMap(new LinkedHashMap<>());
        Artifact projectArtifact = plugin.getMojoArtifact();
        MavenProject project = mock(MavenProject.class);
        when(project.getArtifact()).thenReturn(projectArtifact);
        plugin.setProject(project);
        plugin.setPluginContext(new HashMap<>());

        assertThat(plugin.hasExecutedBefore()).isFalse();
        assertThat(plugin.hasExecutedBefore()).isTrue();

        // each change gives a configuration that has not run yet
        plugin.setIncludesFile(new File("a-includes.txt"));
        assertThat(plugin.hasExecutedBefore()).isFalse();

        plugin.setExcludesFile(new File("excludes.txt"));
        assertThat(plugin.hasExecutedBefore()).isFalse();

        Dependency dependency = new Dependency();
        dependency.setGroupId("g");
        dependency.setArtifactId("a");
        dependency.setVersion("1");
        setInternalState(plugin, "additionalClasspathDependencies", singletonList(dependency));
        assertThat(plugin.hasExecutedBefore()).isFalse();

        plugin.setJdkToolchain(singletonMap("version", "11"));
        assertThat(plugin.hasExecutedBefore()).isFalse();

        assertThat(plugin.hasExecutedBefore()).isTrue();
    }

    @Test
    public void shouldNotSkipWhenOnlyExtraDependencyClassifierChanges() {
        Mojo plugin = newChecksumMojo();

        setInternalState(plugin, "additionalClasspathDependencies", singletonList(newDependency()));
        assertThat(plugin.hasExecutedBefore()).isFalse();

        Dependency withClassifier = newDependency();
        withClassifier.setClassifier("tests");
        setInternalState(plugin, "additionalClasspathDependencies", singletonList(withClassifier));
        assertThat(plugin.hasExecutedBefore()).isFalse();
    }

    @Test
    public void shouldNotSkipWhenOnlyExtraDependencyExclusionsChange() {
        Mojo plugin = newChecksumMojo();

        setInternalState(plugin, "additionalClasspathDependencies", singletonList(newDependency()));
        assertThat(plugin.hasExecutedBefore()).isFalse();

        Exclusion exclusion = new Exclusion();
        exclusion.setGroupId("x");
        exclusion.setArtifactId("y");
        Dependency withExclusion = newDependency();
        withExclusion.addExclusion(exclusion);
        setInternalState(plugin, "additionalClasspathDependencies", singletonList(withExclusion));
        assertThat(plugin.hasExecutedBefore()).isFalse();
    }

    private static Mojo newChecksumMojo() {
        Mojo plugin = new Mojo() {
            @Override
            public String getLocalRepositoryPath() {
                return "local/repository/path";
            }
        };
        plugin.setLogger(mock(Logger.class));
        plugin.setProjectArtifactMap(new LinkedHashMap<>());
        Artifact projectArtifact = plugin.getMojoArtifact();
        MavenProject project = mock(MavenProject.class);
        when(project.getArtifact()).thenReturn(projectArtifact);
        plugin.setProject(project);
        plugin.setPluginContext(new HashMap<>());
        return plugin;
    }

    private static Dependency newDependency() {
        Dependency dependency = new Dependency();
        dependency.setGroupId("g");
        dependency.setArtifactId("a");
        dependency.setVersion("1");
        return dependency;
    }

    @SuppressWarnings("unchecked")
    private static <T> T invokeMethod(Object target, String methodName, Object... args) throws Exception {
        Class<?> clazz = target instanceof Class ? (Class<?>) target : target.getClass();
        while (clazz != null) {
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.getName().equals(methodName)) {
                    int paramCount = method.getParameterCount();
                    if (paramCount == args.length || (method.isVarArgs() && args.length >= paramCount - 1)) {
                        method.setAccessible(true);
                        Object instance = target instanceof Class ? null : target;
                        if (method.isVarArgs() && args.length < paramCount) {
                            // Fill missing varargs with empty array
                            Object[] fullArgs = new Object[paramCount];
                            System.arraycopy(args, 0, fullArgs, 0, args.length);
                            Class<?> varArgType = method.getParameterTypes()[paramCount - 1].getComponentType();
                            fullArgs[paramCount - 1] = java.lang.reflect.Array.newInstance(varArgType, 0);
                            return (T) method.invoke(instance, fullArgs);
                        }
                        return (T) method.invoke(instance, args);
                    }
                }
            }
            clazz = clazz.getSuperclass();
        }
        throw new NoSuchMethodException(methodName);
    }

    @SuppressWarnings("unchecked")
    private static <T> T invokeMethod(Object target, String methodName, Class<?>[] paramTypes, Object... args)
            throws Exception {
        Class<?> clazz = target instanceof Class ? (Class<?>) target : target.getClass();
        while (clazz != null) {
            try {
                Method method = clazz.getDeclaredMethod(methodName, paramTypes);
                method.setAccessible(true);
                return (T) method.invoke(target instanceof Class ? null : target, args);
            } catch (NoSuchMethodException e) {
                clazz = clazz.getSuperclass();
            }
        }
        throw new NoSuchMethodException(methodName);
    }

    private static void setInternalState(Object target, String fieldName, Object value) {
        try {
            Class<?> clazz = target.getClass();
            while (clazz != null) {
                try {
                    Field field = clazz.getDeclaredField(fieldName);
                    field.setAccessible(true);
                    field.set(target, value);
                    return;
                } catch (NoSuchFieldException e) {
                    clazz = clazz.getSuperclass();
                }
            }
            throw new NoSuchFieldException(fieldName);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    private static File mockFile(String absolutePath) {
        File f = mock(File.class);
        when(f.getAbsolutePath()).thenReturn(absolutePath);
        return f;
    }

    private static Dependency toDependency(Artifact artifact) {
        Dependency dependency = new Dependency();
        dependency.setGroupId(artifact.getGroupId());
        dependency.setArtifactId(artifact.getArtifactId());
        dependency.setVersion(artifact.getBaseVersion());
        dependency.setType("jar");
        return dependency;
    }

    private static List<Dependency> toDependencies(Artifact... artifacts) {
        List<Dependency> dependencies = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            dependencies.add(toDependency(artifact));
        }
        return dependencies;
    }
}
