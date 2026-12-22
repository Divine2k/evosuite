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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Locates source code for the CUT so it can be included in prompt context.
 */
public class SourceCodeProvider {

    private static final Logger logger = LoggerFactory.getLogger(SourceCodeProvider.class);
    private static final long MAX_SOURCE_FILE_BYTES = 524_288L;
    private static final int MAX_PACKAGE_SCAN_LINES = 200;
    private static final Set<String> PRIMITIVE_TYPE_NAMES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "boolean", "byte", "char", "short", "int", "long", "float", "double", "void")));
    private static final List<String> JDK_PACKAGE_PREFIXES = Collections.unmodifiableList(
            Arrays.asList(
                    "java.", "javax.", "jdk.", "sun.", "com.sun.",
                    "org.w3c.dom.", "org.xml.sax.", "org.ietf.jgss."));
    private static final List<String> EVOSUITE_MOCK_PACKAGE_PREFIXES = Collections.unmodifiableList(
            Arrays.asList(
                    "org.evosuite.runtime.mock.", "org.evosuite.runtime.testdata."));

    public enum ResolutionStatus {
        FOUND,
        NOT_FOUND,
        EXTERNAL_CLASS,
        FILE_TOO_LARGE,
        IO_ERROR,
        UNSUPPORTED_CLASS
    }

    public static final class SourceResolutionResult {
        private final ResolutionStatus status;
        private final String requestedClassName;
        private final String topLevelClassName;
        private final Path sourcePath;
        private final String sourceCode;
        private final String detail;

        private SourceResolutionResult(ResolutionStatus status,
                                       String requestedClassName,
                                       String topLevelClassName,
                                       Path sourcePath,
                                       String sourceCode,
                                       String detail) {
            this.status = status;
            this.requestedClassName = requestedClassName == null ? "" : requestedClassName;
            this.topLevelClassName = topLevelClassName == null ? "" : topLevelClassName;
            this.sourcePath = sourcePath;
            this.sourceCode = sourceCode;
            this.detail = detail == null ? "" : detail;
        }

        /** Creates a result representing a resolved source file. */
        public static SourceResolutionResult found(String requestedClassName,
                                                   String topLevelClassName,
                                                   Path sourcePath,
                                                   String sourceCode) {
            return new SourceResolutionResult(
                    ResolutionStatus.FOUND, requestedClassName, topLevelClassName,
                    sourcePath, sourceCode, "");
        }

        /** Creates a result indicating no matching source file was found. */
        public static SourceResolutionResult notFound(String requestedClassName,
                                                      String topLevelClassName) {
            return new SourceResolutionResult(
                    ResolutionStatus.NOT_FOUND, requestedClassName, topLevelClassName,
                    null, null, "");
        }

        /** Creates a result indicating the class belongs to the JDK, an EvoSuite mock, or an external JAR. */
        public static SourceResolutionResult externalClass(String requestedClassName,
                                                           String topLevelClassName,
                                                           String detail) {
            return new SourceResolutionResult(
                    ResolutionStatus.EXTERNAL_CLASS, requestedClassName, topLevelClassName,
                    null, null, detail);
        }

        /** Creates a result indicating the matched source file exceeds the size limit. */
        public static SourceResolutionResult fileTooLarge(String requestedClassName,
                                                          String topLevelClassName,
                                                          Path sourcePath,
                                                          String detail) {
            return new SourceResolutionResult(
                    ResolutionStatus.FILE_TOO_LARGE, requestedClassName, topLevelClassName,
                    sourcePath, null, detail);
        }

        /** Creates a result indicating an I/O error occurred while reading the source file. */
        public static SourceResolutionResult ioError(String requestedClassName,
                                                     String topLevelClassName,
                                                     Path sourcePath,
                                                     String detail) {
            return new SourceResolutionResult(
                    ResolutionStatus.IO_ERROR, requestedClassName, topLevelClassName,
                    sourcePath, null, detail);
        }

        /** Creates a result indicating the requested class cannot be mapped to a source file. */
        public static SourceResolutionResult unsupported(String requestedClassName,
                                                         String detail) {
            return new SourceResolutionResult(
                    ResolutionStatus.UNSUPPORTED_CLASS, requestedClassName, "",
                    null, null, detail);
        }

        public ResolutionStatus status() {
            return status;
        }

        public boolean isFound() {
            return status == ResolutionStatus.FOUND;
        }

        public String requestedClassName() {
            return requestedClassName;
        }

        public String topLevelClassName() {
            return topLevelClassName;
        }

        public Optional<Path> sourcePath() {
            return Optional.ofNullable(sourcePath);
        }

        public Optional<String> sourceCode() {
            return Optional.ofNullable(sourceCode);
        }

        public String detail() {
            return detail;
        }
    }

    private final Path projectRoot;

    public SourceCodeProvider() {
        this(Paths.get(System.getProperty("user.dir")));
    }

    public SourceCodeProvider(Path projectRoot) {
        this.projectRoot = projectRoot;
    }

    /** Returns the source code for the given class name, or empty if unavailable. */
    public Optional<String> getSourceCode(String className, PromptSettings settings) {
        Path configured = configuredSourcePath(settings);
        if (configured != null) {
            return readFile(configured);
        }

        Path inferred = inferSourcePath(className);
        if (inferred != null) {
            return readFile(inferred);
        }
        return Optional.empty();
    }

    public Optional<String> getSourceCode(String className, List<Path> sourceRoots) {
        return resolveSource(className, sourceRoots).sourceCode();
    }

    public Optional<String> getSourceCode(Class<?> declaringClass, List<Path> sourceRoots) {
        return resolveSource(declaringClass, sourceRoots).sourceCode();
    }

    /** Resolves the Java source file for the given declaring class across the configured roots. */
    public SourceResolutionResult resolveSource(Class<?> declaringClass, List<Path> sourceRoots) {
        if (declaringClass == null) {
            return SourceResolutionResult.unsupported("", "Declaring class is null");
        }
        if (declaringClass.isPrimitive() || declaringClass.isArray()) {
            return SourceResolutionResult.unsupported(
                    declaringClass.getName(), "Primitive and array types have no Java source file");
        }
        return resolveSourceInternal(declaringClass, declaringClass.getName(), sourceRoots);
    }

    /** Resolves the Java source file for the given class name across the configured roots. */
    public SourceResolutionResult resolveSource(String className, List<Path> sourceRoots) {
        return resolveSourceInternal(null, className, sourceRoots);
    }

    private SourceResolutionResult resolveSourceInternal(Class<?> declaringClass,
                                                         String className,
                                                         List<Path> sourceRoots) {
        String topLevelClassName = normalizeTopLevelClassName(className);
        if (topLevelClassName == null) {
            return SourceResolutionResult.unsupported(className, "Unsupported class name");
        }
        String relativePath = topLevelClassName.replace('.', '/') + ".java";
        Path resolved = findFirstMatchingFile(topLevelClassName, relativePath, sourceRoots);
        if (resolved == null) {
            String externalReason = classifyExternalClass(declaringClass, topLevelClassName);
            if (externalReason != null) {
                return SourceResolutionResult.externalClass(className, topLevelClassName, externalReason);
            }
            return SourceResolutionResult.notFound(className, topLevelClassName);
        }
        return readResolvedFile(resolved, className, topLevelClassName);
    }

    private String classifyExternalClass(Class<?> declaringClass, String topLevelClassName) {
        for (String prefix : JDK_PACKAGE_PREFIXES) {
            if (topLevelClassName.startsWith(prefix)) {
                return "JDK class";
            }
        }
        for (String prefix : EVOSUITE_MOCK_PACKAGE_PREFIXES) {
            if (topLevelClassName.startsWith(prefix)) {
                return "EvoSuite mock class";
            }
        }
        if (declaringClass != null) {
            ClassLoader classLoader = declaringClass.getClassLoader();
            if (classLoader == null) {
                return "Bootstrap classloader";
            }
            URL codeLocation = codeSourceLocation(declaringClass);
            if (isExternalLocation(codeLocation)) {
                return "External JAR or runtime image";
            }
            URL classResource = classLoader.getResource(topLevelClassName.replace('.', '/') + ".class");
            if (isExternalLocation(classResource)) {
                return "External JAR or runtime image";
            }
            return null;
        }
        ClassLoader defaultLoader = SourceCodeProvider.class.getClassLoader();
        if (defaultLoader != null) {
            URL classResource = defaultLoader.getResource(topLevelClassName.replace('.', '/') + ".class");
            if (isExternalLocation(classResource)) {
                return "External JAR or runtime image";
            }
        }
        return null;
    }

    private static URL codeSourceLocation(Class<?> declaringClass) {
        try {
            ProtectionDomain domain = declaringClass.getProtectionDomain();
            CodeSource codeSource = domain == null ? null : domain.getCodeSource();
            return codeSource == null ? null : codeSource.getLocation();
        } catch (SecurityException ignored) {
            return null;
        }
    }

    private static boolean isExternalLocation(URL location) {
        if (location == null) {
            return false;
        }
        String protocol = location.getProtocol();
        if ("jar".equalsIgnoreCase(protocol) || "jrt".equalsIgnoreCase(protocol)) {
            return true;
        }
        String path = location.getPath();
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    /** Normalizes a class name to its enclosing top-level binary name, or null if unsupported. */
    public static String normalizeTopLevelClassName(String className) {
        if (className == null) {
            return null;
        }
        String trimmed = className.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("[") || trimmed.endsWith("[]")) {
            return null;
        }
        if (PRIMITIVE_TYPE_NAMES.contains(trimmed)) {
            return null;
        }
        int dollarIndex = trimmed.indexOf('$');
        String topLevel = dollarIndex >= 0 ? trimmed.substring(0, dollarIndex) : trimmed;
        if (topLevel.isEmpty() || topLevel.startsWith(".") || topLevel.endsWith(".")) {
            return null;
        }
        if (topLevel.contains("/") || topLevel.contains("\\") || topLevel.contains("..")) {
            return null;
        }
        String[] segments = topLevel.split("\\.", -1);
        for (String segment : segments) {
            if (!isValidJavaIdentifier(segment)) {
                return null;
            }
        }
        return topLevel;
    }

    private static boolean isValidJavaIdentifier(String segment) {
        if (segment == null || segment.isEmpty() || !Character.isJavaIdentifierStart(segment.charAt(0))) {
            return false;
        }
        for (int i = 1; i < segment.length(); i++) {
            if (!Character.isJavaIdentifierPart(segment.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private Path configuredSourcePath(PromptSettings settings) {
        if (settings == null) {
            return null;
        }
        String configuredPath = settings.sourcePath();
        if (configuredPath.isEmpty()) {
            return null;
        }
        return Paths.get(configuredPath);
    }

    private Path inferSourcePath(String className) {
        if (projectRoot == null) {
            return null;
        }
        String topLevelClassName = normalizeTopLevelClassName(className);
        if (topLevelClassName == null) {
            return null;
        }
        String relative = topLevelClassName.replace('.', '/') + ".java";
        Path candidate = projectRoot.resolve("src/main/java").resolve(relative);
        return Files.isRegularFile(candidate) ? candidate : null;
    }

    private Path findFirstMatchingFile(String topLevelClassName,
                                       String relativePath,
                                       List<Path> sourceRoots) {
        boolean hasConfiguredRoots = false;
        if (sourceRoots != null) {
            for (Path root : sourceRoots) {
                if (root == null) {
                    continue;
                }
                hasConfiguredRoots = true;
                Path match = matchInRoot(root, topLevelClassName, relativePath);
                if (match != null) {
                    return match;
                }
            }
        }
        if (!hasConfiguredRoots && projectRoot != null) {
            Path mavenMatch = matchInDirectory(
                    projectRoot.resolve("src").resolve("main").resolve("java"), relativePath);
            if (mavenMatch != null) {
                return mavenMatch;
            }
            return matchInDirectory(projectRoot.resolve("src"), relativePath);
        }
        return null;
    }

    private Path matchInRoot(Path root, String topLevelClassName, String relativePath) {
        if (Files.isDirectory(root)) {
            return matchInDirectory(root, relativePath);
        }
        if (Files.isRegularFile(root) && matchesClassFile(root, topLevelClassName)) {
            return root.normalize();
        }
        return null;
    }

    private Path matchInDirectory(Path directory, String relativePath) {
        if (directory == null || !Files.isDirectory(directory)) {
            return null;
        }
        Path candidate = directory.resolve(relativePath).normalize();
        return Files.isRegularFile(candidate) ? candidate : null;
    }

    private boolean matchesClassFile(Path file, String topLevelClassName) {
        int lastDot = topLevelClassName.lastIndexOf('.');
        String expectedPackage = lastDot >= 0 ? topLevelClassName.substring(0, lastDot) : "";
        String simpleName = lastDot >= 0 ? topLevelClassName.substring(lastDot + 1) : topLevelClassName;
        Path fileName = file.getFileName();
        if (fileName == null || !fileName.toString().equals(simpleName + ".java")) {
            return false;
        }
        String declaredPackage = readDeclaredPackage(file);
        if (declaredPackage == null) {
            return false;
        }
        return expectedPackage.equals(declaredPackage);
    }

    private String readDeclaredPackage(Path file) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(Files.newInputStream(file), decoder))) {
            boolean inBlockComment = false;
            String line;
            int lineCount = 0;
            while ((line = reader.readLine()) != null && lineCount < MAX_PACKAGE_SCAN_LINES) {
                lineCount++;
                if (lineCount == 1 && !line.isEmpty() && line.charAt(0) == '\uFEFF') {
                    line = line.substring(1);
                }
                StringBuilder cleaned = new StringBuilder();
                int index = 0;
                while (index < line.length()) {
                    if (inBlockComment) {
                        int end = line.indexOf("*/", index);
                        if (end < 0) {
                            break;
                        }
                        inBlockComment = false;
                        index = end + 2;
                    } else if (index + 1 < line.length()
                            && line.charAt(index) == '/'
                            && line.charAt(index + 1) == '/') {
                        break;
                    } else if (index + 1 < line.length()
                            && line.charAt(index) == '/'
                            && line.charAt(index + 1) == '*') {
                        inBlockComment = true;
                        index += 2;
                    } else {
                        cleaned.append(line.charAt(index));
                        index++;
                    }
                }
                String statement = cleaned.toString().trim();
                if (statement.isEmpty()) {
                    continue;
                }
                if (statement.startsWith("package ") || statement.startsWith("package\t")) {
                    int semicolon = statement.indexOf(';');
                    if (semicolon > "package".length()) {
                        return statement.substring("package".length(), semicolon).replaceAll("\\s+", "");
                    }
                }
                if (statement.startsWith("import ")
                        || statement.startsWith("public ")
                        || statement.startsWith("class ")
                        || statement.startsWith("interface ")
                        || statement.startsWith("enum ")
                        || statement.startsWith("abstract ")
                        || statement.startsWith("final ")) {
                    return "";
                }
            }
            return "";
        } catch (IOException e) {
            return null;
        }
    }

    private SourceResolutionResult readResolvedFile(Path path,
                                                    String requestedClassName,
                                                    String topLevelClassName) {
        try {
            long fileSize = Files.size(path);
            if (fileSize > MAX_SOURCE_FILE_BYTES) {
                logger.warn("Skipping source file {} because size {} exceeds {}",
                        path, fileSize, MAX_SOURCE_FILE_BYTES);
                return SourceResolutionResult.fileTooLarge(
                        requestedClassName,
                        topLevelClassName,
                        path,
                        "File size " + fileSize + " exceeds " + MAX_SOURCE_FILE_BYTES);
            }
            String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            return SourceResolutionResult.found(requestedClassName, topLevelClassName, path, content);
        } catch (IOException e) {
            logger.debug("Failed to read source file {}: {}", path, e.getMessage());
            return SourceResolutionResult.ioError(
                    requestedClassName, topLevelClassName, path, e.getMessage());
        }
    }

    private Optional<String> readFile(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return Optional.empty();
        }
        return readResolvedFile(path, "", "").sourceCode();
    }
}
