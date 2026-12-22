package org.evosuite.llm.postprocess;

import org.evosuite.Properties;
import org.evosuite.llm.prompt.SourceCodeProvider;
import org.evosuite.llm.prompt.SourceCodeProvider.ResolutionStatus;
import org.evosuite.runtime.mock.java.util.MockRandom;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.numeric.IntPrimitiveStatement;
import org.evosuite.testcase.variable.VariableReference;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeclaringClassSourceResolverTest {

    @TempDir
    Path tempDir;

    private String originalSourceRoots;
    private String originalSourcePath;

    @BeforeEach
    void saveProperties() {
        originalSourceRoots = Properties.LLM_SOURCE_ROOTS;
        originalSourcePath = Properties.LLM_SOURCE_PATH;
    }

    @AfterEach
    void restoreProperties() {
        Properties.LLM_SOURCE_ROOTS = originalSourceRoots;
        Properties.LLM_SOURCE_PATH = originalSourcePath;
    }

    @Test
    void resolvesDeclaringClassForConstructorsInheritedMethodsNestedClassesAndDependencies() throws Exception {
        Path cutRoot = tempDir.resolve("cut-src");
        Path depRoot = tempDir.resolve("dep-src");
        String pkgPath = "org/evosuite/llm/postprocess/";
        Path baseFile = writeJavaFile(cutRoot, pkgPath + "ResolverBaseFixture.java",
                "package org.evosuite.llm.postprocess;\nclass ResolverBaseFixture { public int inheritedValue() { return 1; } }");
        Path subFile = writeJavaFile(cutRoot, pkgPath + "ResolverSubFixture.java",
                "package org.evosuite.llm.postprocess;\nclass ResolverSubFixture extends ResolverBaseFixture { public static class Nested { public int nestedValue() { return 3; } } }");
        Path depFile = writeJavaFile(depRoot, pkgPath + "ResolverDependencyFixture.java",
                "package org.evosuite.llm.postprocess;\nclass ResolverDependencyFixture { public String helperText() { return \"ok\"; } }");

        Properties.LLM_SOURCE_ROOTS = cutRoot + File.pathSeparator + depRoot;
        Properties.LLM_SOURCE_PATH = "";
        PostProcessingOptions options = PostProcessingOptions.fromProperties();

        Properties.LLM_SOURCE_ROOTS = tempDir.resolve("mutated-root").toString();

        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));

        VariableReference depRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(ResolverDependencyFixture.class.getDeclaredConstructor(),
                        ResolverDependencyFixture.class),
                Collections.emptyList()));
        VariableReference textRef = test.addStatement(new MethodStatement(
                test,
                new GenericMethod(ResolverDependencyFixture.class.getMethod("helperText"),
                        ResolverDependencyFixture.class),
                depRef,
                Collections.emptyList()));
        VariableReference subRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(ResolverSubFixture.class.getDeclaredConstructor(),
                        ResolverSubFixture.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(ResolverSubFixture.class.getMethod("inheritedValue"),
                        ResolverSubFixture.class),
                subRef,
                Collections.emptyList()));
        VariableReference nestedRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(ResolverSubFixture.Nested.class.getDeclaredConstructor(),
                        ResolverSubFixture.Nested.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(ResolverSubFixture.Nested.class.getMethod("nestedValue"),
                        ResolverSubFixture.Nested.class),
                nestedRef,
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(String.class.getMethod("length"), String.class),
                textRef,
                Collections.emptyList()));
        test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(MockRandom.class.getDeclaredConstructor(), MockRandom.class),
                Collections.emptyList()));
        test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(ResolverMissingProjectFixture.class.getDeclaredConstructor(),
                        ResolverMissingProjectFixture.class),
                Collections.emptyList()));

        DeclaringClassSourceResolver resolver = new DeclaringClassSourceResolver(
                new SourceCodeProvider(tempDir), options);
        List<DeclaringClassSourceResolver.StatementSourceResolution> results = resolver.resolveTestCase(test);

        assertEquals(9, results.size());

        assertEquals("s1", results.get(0).statementId());
        assertEquals(ResolverDependencyFixture.class, results.get(0).declaringClass());
        assertEquals(ResolutionStatus.FOUND, results.get(0).resolution().status());
        assertEquals(depFile.normalize(), results.get(0).resolution().sourcePath().get());

        assertEquals("s2", results.get(1).statementId());
        assertEquals(ResolverDependencyFixture.class, results.get(1).declaringClass());
        assertEquals(depFile.normalize(), results.get(1).resolution().sourcePath().get());

        assertEquals("s3", results.get(2).statementId());
        assertEquals(ResolverSubFixture.class, results.get(2).declaringClass());
        assertEquals(subFile.normalize(), results.get(2).resolution().sourcePath().get());

        assertEquals("s4", results.get(3).statementId());
        assertEquals(ResolverBaseFixture.class, results.get(3).declaringClass());
        assertEquals(ResolutionStatus.FOUND, results.get(3).resolution().status());
        assertEquals(baseFile.normalize(), results.get(3).resolution().sourcePath().get());

        assertEquals("s5", results.get(4).statementId());
        assertEquals(ResolverSubFixture.Nested.class, results.get(4).declaringClass());
        assertEquals(subFile.normalize(), results.get(4).resolution().sourcePath().get());

        assertEquals("s6", results.get(5).statementId());
        assertEquals(ResolverSubFixture.Nested.class, results.get(5).declaringClass());
        assertEquals(subFile.normalize(), results.get(5).resolution().sourcePath().get());

        assertEquals("s7", results.get(6).statementId());
        assertEquals(String.class, results.get(6).declaringClass());
        assertEquals(ResolutionStatus.EXTERNAL_CLASS, results.get(6).resolution().status());
        assertFalse(results.get(6).resolution().isFound());

        assertEquals("s8", results.get(7).statementId());
        assertEquals(MockRandom.class, results.get(7).declaringClass());
        assertEquals(ResolutionStatus.EXTERNAL_CLASS, results.get(7).resolution().status());
        assertFalse(results.get(7).resolution().isFound());

        assertEquals("s9", results.get(8).statementId());
        assertEquals(ResolverMissingProjectFixture.class, results.get(8).declaringClass());
        assertEquals(ResolutionStatus.NOT_FOUND, results.get(8).resolution().status());
        assertFalse(results.get(8).resolution().isFound());
    }

    @Test
    void sourcePathFallbackDoesNotLeakIntoUnrelatedDeclaringClasses() throws Exception {
        Path cutFile = writeJavaFile(tempDir.resolve("override"), "ResolverSubFixture.java",
                "package org.evosuite.llm.postprocess;\nclass ResolverSubFixture {}");
        Properties.LLM_SOURCE_ROOTS = "";
        Properties.LLM_SOURCE_PATH = cutFile.toString();

        DeclaringClassSourceResolver resolver = new DeclaringClassSourceResolver(
                new SourceCodeProvider(tempDir), PostProcessingOptions.fromProperties());

        assertTrue(resolver.resolveClass(ResolverSubFixture.class).isFound());
        assertEquals(cutFile.normalize(), resolver.resolveClass(ResolverSubFixture.class).sourcePath().get());
        assertEquals(ResolutionStatus.NOT_FOUND, resolver.resolveClass(ResolverDependencyFixture.class).status());
    }

    @Test
    void resolveStatementHandlesDetachedStatementWithoutThrowing() throws Exception {
        Path root = tempDir.resolve("src-root");
        Path depFile = writeJavaFile(root, "org/evosuite/llm/postprocess/ResolverDependencyFixture.java",
                "package org.evosuite.llm.postprocess;\nclass ResolverDependencyFixture {}");
        Properties.LLM_SOURCE_ROOTS = root.toString();
        Properties.LLM_SOURCE_PATH = "";

        DefaultTestCase test = new DefaultTestCase();
        ConstructorStatement detached = new ConstructorStatement(
                test,
                new GenericConstructor(ResolverDependencyFixture.class.getDeclaredConstructor(),
                        ResolverDependencyFixture.class),
                Collections.emptyList());

        DeclaringClassSourceResolver resolver = new DeclaringClassSourceResolver(
                new SourceCodeProvider(tempDir), PostProcessingOptions.fromProperties());
        Optional<DeclaringClassSourceResolver.StatementSourceResolution> resolved = resolver.resolveStatement(detached);

        assertTrue(resolved.isPresent());
        assertEquals("", resolved.get().statementId());
        assertEquals(-1, resolved.get().statementPosition());
        assertEquals(ResolverDependencyFixture.class, resolved.get().declaringClass());
        assertEquals(depFile.normalize(), resolved.get().resolution().sourcePath().get());
    }

    @Test
    void resolveClassUpgradesCachedNameOnlyNotFoundForJarLoadedClass() throws Exception {
        Path jarSrcRoot = tempDir.resolve("jar-src");
        Path jarClasses = tempDir.resolve("jar-classes");
        Files.createDirectories(jarClasses);
        String relativeJava = "com/example/externaljar/JarOnlyFixture.java";
        Path javaFile = writeJavaFile(jarSrcRoot, relativeJava,
                "package com.example.externaljar;\npublic class JarOnlyFixture {}\n");

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null);
        int compileCode = compiler.run(null, null, null,
                "-d", jarClasses.toString(),
                javaFile.toString());
        assertEquals(0, compileCode);

        Path classFile = jarClasses.resolve("com/example/externaljar/JarOnlyFixture.class");
        Path jarFile = tempDir.resolve("external-fixture.jar");
        try (JarOutputStream jarOut = new JarOutputStream(Files.newOutputStream(jarFile))) {
            jarOut.putNextEntry(new JarEntry("com/example/externaljar/JarOnlyFixture.class"));
            jarOut.write(Files.readAllBytes(classFile));
            jarOut.closeEntry();
        }

        Properties.LLM_SOURCE_ROOTS = tempDir.resolve("empty-src").toString();
        Properties.LLM_SOURCE_PATH = "";
        DeclaringClassSourceResolver resolver = new DeclaringClassSourceResolver(
                new SourceCodeProvider(tempDir), PostProcessingOptions.fromProperties());

        String className = "com.example.externaljar.JarOnlyFixture";
        assertEquals(ResolutionStatus.NOT_FOUND, resolver.resolveClassName(className).status());

        try (URLClassLoader loader = new URLClassLoader(new URL[] {jarFile.toUri().toURL()}, null)) {
            Class<?> jarLoadedClass = Class.forName(className, false, loader);
            assertEquals(ResolutionStatus.EXTERNAL_CLASS, resolver.resolveClass(jarLoadedClass).status());
            assertEquals(ResolutionStatus.EXTERNAL_CLASS, resolver.resolveClassName(className).status());
        }
    }

    private static Path writeJavaFile(Path root, String relativePath, String content) throws Exception {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file;
    }
}

class ResolverBaseFixture {
    public ResolverBaseFixture() {
    }

    public int inheritedValue() {
        return 1;
    }
}

class ResolverSubFixture extends ResolverBaseFixture {
    public ResolverSubFixture() {
    }

    public static class Nested {
        public Nested() {
        }

        public int nestedValue() {
            return 3;
        }
    }
}

class ResolverDependencyFixture {
    public ResolverDependencyFixture() {
    }

    public String helperText() {
        return "ok";
    }
}

class ResolverMissingProjectFixture {
    public ResolverMissingProjectFixture() {
    }
}
