/*
 * Copyright (C) 2010-2026 Gordon Fraser, Andrea Arcuri and EvoSuite
 * contributors
 *
 * This file is part of EvoSuite.
 *
 * EvoSuite is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published
 * by the Free Software Foundation, either version 3.0 of the License, or
 * (at your option) any later version.
 *
 * EvoSuite is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with EvoSuite. If not, see http://www.gnu.org/licenses/.
 */
package org.evosuite.llm.prompt;

import org.evosuite.Properties;
import org.evosuite.llm.prompt.SourceCodeProvider.ResolutionStatus;
import org.evosuite.llm.prompt.SourceCodeProvider.SourceResolutionResult;
import org.evosuite.runtime.mock.java.util.MockRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SourceCodeProviderTest {

    @TempDir
    Path tempDir;

    private final String originalSourcePath = Properties.LLM_SOURCE_PATH;

    @AfterEach
    void restoreProperties() {
        Properties.LLM_SOURCE_PATH = originalSourcePath;
    }

    @Test
    void returnsEmptyForOversizedConfiguredSourceFile() throws Exception {
        Path sourceFile = tempDir.resolve("LargeSource.java");
        byte[] largeContent = new byte[524_289];
        for (int i = 0; i < largeContent.length; i++) {
            largeContent[i] = 'a';
        }
        Files.write(sourceFile, largeContent);

        Properties.LLM_SOURCE_PATH = sourceFile.toString();
        SourceCodeProvider provider = new SourceCodeProvider(tempDir);

        Optional<String> result = provider.getSourceCode("com.example.Foo", PromptSettings.fromProperties());
        assertFalse(result.isPresent());
    }

    @Test
    void readsConfiguredSourceFileWhenWithinLimit() throws Exception {
        Path sourceFile = tempDir.resolve("SmallSource.java");
        String source = "class SmallSource {}";
        Files.write(sourceFile, source.getBytes(StandardCharsets.UTF_8));

        Properties.LLM_SOURCE_PATH = sourceFile.toString();
        SourceCodeProvider provider = new SourceCodeProvider(tempDir);

        Optional<String> result = provider.getSourceCode("com.example.Foo", PromptSettings.fromProperties());
        assertTrue(result.isPresent());
        assertEquals(source, result.get());
    }

    @Test
    void resolvesAcrossMultipleRootsInConfiguredOrder() throws Exception {
        Path rootOne = tempDir.resolve("root1");
        Path rootTwo = tempDir.resolve("root2");
        Path cutInRootOne = writeJavaFile(rootOne, "com/example/Cut.java",
                "package com.example;\npublic class Cut { int v = 1; }");
        writeJavaFile(rootTwo, "com/example/Cut.java",
                "package com.example;\npublic class Cut { int v = 2; }");
        Path depInRootTwo = writeJavaFile(rootTwo, "org/dep/Helper.java",
                "package org.dep;\npublic class Helper {}");

        SourceCodeProvider provider = new SourceCodeProvider(tempDir);
        SourceResolutionResult cutResult = provider.resolveSource(
                "com.example.Cut", Arrays.asList(rootOne, rootTwo));
        SourceResolutionResult depResult = provider.resolveSource(
                "org.dep.Helper", Arrays.asList(rootOne, rootTwo));

        assertEquals(ResolutionStatus.FOUND, cutResult.status());
        assertEquals(cutInRootOne.normalize(), cutResult.sourcePath().get());
        assertTrue(cutResult.sourceCode().get().contains("int v = 1;"));

        assertEquals(ResolutionStatus.FOUND, depResult.status());
        assertEquals(depInRootTwo.normalize(), depResult.sourcePath().get());
        assertEquals("org.dep.Helper", depResult.topLevelClassName());
    }

    @Test
    void resolvesNestedAndDefaultPackageClasses() throws Exception {
        Path root = tempDir.resolve("sources");
        Path outerFile = writeJavaFile(root, "com/example/Outer.java",
                "package com.example;\npublic class Outer { public static class Inner { public static class Deep {} } }");
        Path defaultPkgFile = writeJavaFile(root, "Standalone.java",
                "public class Standalone {}");

        SourceCodeProvider provider = new SourceCodeProvider(tempDir);
        SourceResolutionResult nestedResult = provider.resolveSource(
                "com.example.Outer$Inner$Deep", Collections.singletonList(root));
        SourceResolutionResult defaultPkgResult = provider.resolveSource(
                "Standalone", Collections.singletonList(root));

        assertTrue(nestedResult.isFound());
        assertEquals("com.example.Outer$Inner$Deep", nestedResult.requestedClassName());
        assertEquals("com.example.Outer", nestedResult.topLevelClassName());
        assertEquals(outerFile.normalize(), nestedResult.sourcePath().get());

        assertTrue(defaultPkgResult.isFound());
        assertEquals("Standalone", defaultPkgResult.topLevelClassName());
        assertEquals(defaultPkgFile.normalize(), defaultPkgResult.sourcePath().get());
    }

    @Test
    void singleFileRootMatchesOnlyMatchingClassAndPackage() throws Exception {
        Path cutFile = writeJavaFile(tempDir.resolve("single"), "Foo.java",
                "package com.example;\npublic class Foo {}");
        SourceCodeProvider provider = new SourceCodeProvider(tempDir);

        SourceResolutionResult matching = provider.resolveSource(
                "com.example.Foo", Collections.singletonList(cutFile));
        SourceResolutionResult wrongPackage = provider.resolveSource(
                "com.other.Foo", Collections.singletonList(cutFile));
        SourceResolutionResult wrongClass = provider.resolveSource(
                "com.example.Bar", Collections.singletonList(cutFile));

        assertEquals(ResolutionStatus.FOUND, matching.status());
        assertEquals(cutFile.normalize(), matching.sourcePath().get());
        assertEquals(ResolutionStatus.NOT_FOUND, wrongPackage.status());
        assertEquals(ResolutionStatus.NOT_FOUND, wrongClass.status());
    }

    @Test
    void fallsBackToProjectDefaultSourceDirectoriesOnlyWhenNoRootsConfigured() throws Exception {
        Path mavenFile = writeJavaFile(tempDir.resolve("src/main/java"), "com/example/MavenClass.java",
                "package com.example;\npublic class MavenClass {}");
        Path plainSrcFile = writeJavaFile(tempDir.resolve("src"), "com/example/PlainClass.java",
                "package com.example;\npublic class PlainClass {}");
        Path explicitRoot = tempDir.resolve("explicit-root");
        Files.createDirectories(explicitRoot);

        SourceCodeProvider provider = new SourceCodeProvider(tempDir);
        SourceResolutionResult mavenResult = provider.resolveSource(
                "com.example.MavenClass", Collections.emptyList());
        SourceResolutionResult plainResult = provider.resolveSource(
                "com.example.PlainClass", Collections.emptyList());
        SourceResolutionResult isolatedResult = provider.resolveSource(
                "com.example.MavenClass", Collections.singletonList(explicitRoot));

        assertEquals(ResolutionStatus.FOUND, mavenResult.status());
        assertEquals(mavenFile.normalize(), mavenResult.sourcePath().get());
        assertEquals(ResolutionStatus.FOUND, plainResult.status());
        assertEquals(plainSrcFile.normalize(), plainResult.sourcePath().get());
        assertEquals(ResolutionStatus.NOT_FOUND, isolatedResult.status());
    }

    @Test
    void reportsStructuredStatusesForOversizedMissingAndUnsupportedClasses() throws Exception {
        Path root = tempDir.resolve("sources");
        Path largeFile = root.resolve("com/example/Huge.java");
        Files.createDirectories(largeFile.getParent());
        byte[] content = new byte[524_289];
        Arrays.fill(content, (byte) 'a');
        Files.write(largeFile, content);

        SourceCodeProvider provider = new SourceCodeProvider(tempDir);

        SourceResolutionResult oversized = provider.resolveSource(
                "com.example.Huge", Collections.singletonList(root));
        assertEquals(ResolutionStatus.FILE_TOO_LARGE, oversized.status());
        assertEquals(largeFile.normalize(), oversized.sourcePath().get());
        assertFalse(oversized.sourceCode().isPresent());

        SourceResolutionResult missing = provider.resolveSource(
                "com.example.Missing", Collections.singletonList(root));
        assertEquals(ResolutionStatus.NOT_FOUND, missing.status());
        assertFalse(missing.sourcePath().isPresent());

        assertEquals(ResolutionStatus.UNSUPPORTED_CLASS,
                provider.resolveSource(int.class, Collections.singletonList(root)).status());
        assertEquals(ResolutionStatus.UNSUPPORTED_CLASS,
                provider.resolveSource(String[].class, Collections.singletonList(root)).status());
        assertEquals(ResolutionStatus.UNSUPPORTED_CLASS,
                provider.resolveSource("int", Collections.singletonList(root)).status());
        assertEquals(ResolutionStatus.UNSUPPORTED_CLASS,
                provider.resolveSource("[Ljava.lang.String;", Collections.singletonList(root)).status());
        assertEquals(ResolutionStatus.UNSUPPORTED_CLASS,
                provider.resolveSource("../Outside", Collections.singletonList(root)).status());
        assertEquals(ResolutionStatus.UNSUPPORTED_CLASS,
                provider.resolveSource((String) null, Collections.singletonList(root)).status());
    }

    @Test
    void distinguishesExternalClassesFromMissingProjectClasses() throws Exception {
        Path root = tempDir.resolve("sources");
        Files.createDirectories(root);
        SourceCodeProvider provider = new SourceCodeProvider(tempDir);

        SourceResolutionResult jdkByClass = provider.resolveSource(
                ArrayList.class, Collections.singletonList(root));
        SourceResolutionResult jdkByName = provider.resolveSource(
                "javax.swing.JButton", Collections.singletonList(root));
        SourceResolutionResult mockByClass = provider.resolveSource(
                MockRandom.class, Collections.singletonList(root));
        SourceResolutionResult mockByName = provider.resolveSource(
                "org.evosuite.runtime.mock.java.util.MockRandom", Collections.singletonList(root));
        SourceResolutionResult jarByClass = provider.resolveSource(
                Logger.class, Collections.singletonList(root));
        SourceResolutionResult jarByName = provider.resolveSource(
                "org.slf4j.Logger", Collections.singletonList(root));
        SourceResolutionResult missingProjectClass = provider.resolveSource(
                "com.example.ForgottenProjectClass", Collections.singletonList(root));
        SourceResolutionResult missingCompiledClass = provider.resolveSource(
                SourceCodeProviderTest.class, Collections.singletonList(root));

        assertEquals(ResolutionStatus.EXTERNAL_CLASS, jdkByClass.status());
        assertEquals(ResolutionStatus.EXTERNAL_CLASS, jdkByName.status());
        assertEquals(ResolutionStatus.EXTERNAL_CLASS, mockByClass.status());
        assertEquals(ResolutionStatus.EXTERNAL_CLASS, mockByName.status());
        assertEquals(ResolutionStatus.EXTERNAL_CLASS, jarByClass.status());
        assertEquals(ResolutionStatus.EXTERNAL_CLASS, jarByName.status());
        assertEquals(ResolutionStatus.NOT_FOUND, missingProjectClass.status());
        assertEquals(ResolutionStatus.NOT_FOUND, missingCompiledClass.status());

        Path providedExternal = writeJavaFile(root, "org/slf4j/Logger.java",
                "package org.slf4j;\npublic interface Logger {}");
        SourceResolutionResult resolvedWhenProvided = provider.resolveSource(
                Logger.class, Collections.singletonList(root));
        assertEquals(ResolutionStatus.FOUND, resolvedWhenProvided.status());
        assertEquals(providedExternal.normalize(), resolvedWhenProvided.sourcePath().get());
    }

    @Test
    void matchesSingleFileRootWithLatin1HeaderCommentAndUtf8Bom() throws Exception {
        Path latin1File = tempDir.resolve("latin1/LatinHeader.java");
        Files.createDirectories(latin1File.getParent());
        byte[] latin1Bytes = "/* Copyright \u00A9 2005 S\u00E9bastien */\npackage com.example;\npublic class LatinHeader {}\n"
                .getBytes(StandardCharsets.ISO_8859_1);
        Files.write(latin1File, latin1Bytes);

        Path bomFile = tempDir.resolve("bom/BomHeader.java");
        Files.createDirectories(bomFile.getParent());
        byte[] bomPrefix = new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] bomBody = "package com.example;\npublic class BomHeader {}\n".getBytes(StandardCharsets.UTF_8);
        byte[] bomBytes = new byte[bomPrefix.length + bomBody.length];
        System.arraycopy(bomPrefix, 0, bomBytes, 0, bomPrefix.length);
        System.arraycopy(bomBody, 0, bomBytes, bomPrefix.length, bomBody.length);
        Files.write(bomFile, bomBytes);

        SourceCodeProvider provider = new SourceCodeProvider(tempDir);

        SourceResolutionResult latin1Result = provider.resolveSource(
                "com.example.LatinHeader", Collections.singletonList(latin1File));
        assertEquals(ResolutionStatus.FOUND, latin1Result.status());
        assertEquals(latin1File.normalize(), latin1Result.sourcePath().get());
        assertTrue(latin1Result.sourceCode().isPresent());

        SourceResolutionResult bomResult = provider.resolveSource(
                "com.example.BomHeader", Collections.singletonList(bomFile));
        assertEquals(ResolutionStatus.FOUND, bomResult.status());
        assertEquals(bomFile.normalize(), bomResult.sourcePath().get());
        assertTrue(bomResult.sourceCode().isPresent());
    }

    private static Path writeJavaFile(Path root, String relativePath, String content) throws Exception {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file;
    }
}
