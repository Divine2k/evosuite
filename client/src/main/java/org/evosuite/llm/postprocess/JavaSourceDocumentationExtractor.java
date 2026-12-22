package org.evosuite.llm.postprocess;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.PackageDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.comments.JavadocComment;
import com.github.javaparser.ast.comments.LineComment;
import com.github.javaparser.ast.stmt.BlockStmt;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public final class JavaSourceDocumentationExtractor {

    private final Map<Path, ParsedCompilationUnit> parseCache = new ConcurrentHashMap<>();

    /** Parses Java source code into a compilation unit without caching. */
    public ParsedCompilationUnit parse(String sourceCode) {
        if (sourceCode == null || sourceCode.trim().isEmpty()) {
            return ParsedCompilationUnit.failed("Source code is empty");
        }
        try {
            JavaParser parser = new JavaParser(new ParserConfiguration());
            ParseResult<CompilationUnit> result = parser.parse(sourceCode);
            if (result.isSuccessful() && result.getResult().isPresent()) {
                return ParsedCompilationUnit.parsed(result.getResult().get());
            }
            String message = result.getProblems().stream()
                    .map(problem -> problem.getMessage())
                    .collect(Collectors.joining("; "));
            return ParsedCompilationUnit.failed(message.isEmpty() ? "Failed to parse Java source" : message);
        } catch (RuntimeException e) {
            return ParsedCompilationUnit.failed(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    /** Parses Java source code and caches the parsed compilation unit by file path. */
    public ParsedCompilationUnit parse(Path sourcePath, String sourceCode) {
        if (sourcePath == null) {
            return parse(sourceCode);
        }
        Path normalized = sourcePath.normalize();
        return parseCache.computeIfAbsent(normalized, ignored -> parse(sourceCode));
    }

    public void clearCache() {
        parseCache.clear();
    }

    /** Locates the declaring type inside a compilation unit, including nested classes. */
    public Optional<TypeDeclaration<?>> findTypeDeclaration(CompilationUnit compilationUnit,
                                                            String declaringClassName) {
        if (compilationUnit == null || declaringClassName == null || declaringClassName.trim().isEmpty()) {
            return Optional.empty();
        }
        String trimmed = declaringClassName.trim();
        int lastDot = trimmed.lastIndexOf('.');
        String expectedPackage = lastDot >= 0 ? trimmed.substring(0, lastDot) : "";
        String typePath = lastDot >= 0 ? trimmed.substring(lastDot + 1) : trimmed;
        if (!matchesPackage(compilationUnit, expectedPackage)) {
            return Optional.empty();
        }
        String[] nestedNames = typePath.split("\\$", -1);
        if (nestedNames.length == 0 || nestedNames[0].isEmpty()) {
            return Optional.empty();
        }
        TypeDeclaration<?> current = findTopLevelType(compilationUnit, nestedNames[0]);
        if (current == null) {
            return Optional.empty();
        }
        for (int i = 1; i < nestedNames.length; i++) {
            if (nestedNames[i].isEmpty()) {
                return Optional.empty();
            }
            current = findNestedType(current, nestedNames[i]);
            if (current == null) {
                return Optional.empty();
            }
        }
        return Optional.of(current);
    }

    /** Extracts normalized class-level Javadoc, including enclosing types for nested classes. */
    public Optional<String> extractClassJavadoc(TypeDeclaration<?> typeDeclaration) {
        if (typeDeclaration == null) {
            return Optional.empty();
        }
        List<TypeDeclaration<?>> chain = enclosingTypeChain(typeDeclaration);
        List<String> labels = new ArrayList<>();
        List<String> docs = new ArrayList<>();
        Set<String> seenDocs = new LinkedHashSet<>();
        for (TypeDeclaration<?> type : chain) {
            Optional<String> javadoc = extractJavadoc(type);
            if (javadoc.isPresent() && seenDocs.add(javadoc.get())) {
                labels.add(type.getNameAsString());
                docs.add(javadoc.get());
            }
        }
        if (docs.isEmpty()) {
            return Optional.empty();
        }
        if (docs.size() == 1) {
            return Optional.of(docs.get(0));
        }
        StringBuilder combined = new StringBuilder();
        for (int i = 0; i < docs.size(); i++) {
            if (i > 0) {
                combined.append("\n\n");
            }
            combined.append('[').append(labels.get(i)).append("]\n").append(docs.get(i));
        }
        return Optional.of(combined.toString());
    }

    /** Extracts normalized Javadoc attached directly to a method or constructor declaration. */
    public Optional<String> extractMemberJavadoc(CallableDeclaration<?> declaration) {
        return extractJavadoc(declaration);
    }

    /** Extracts non-Javadoc comments attached directly above a method or constructor declaration. */
    public List<String> extractAttachedComments(CallableDeclaration<?> declaration) {
        if (declaration == null) {
            return Collections.emptyList();
        }
        List<Comment> collected = new ArrayList<>();
        Optional<Comment> directComment = declaration.getComment();
        int anchorStartLine = declarationStartLine(declaration, directComment.orElse(null));
        if (anchorStartLine > 0) {
            for (Comment orphan : findAdjacentPrecedingOrphanComments(declaration, anchorStartLine)) {
                if (!(orphan instanceof JavadocComment)) {
                    collected.add(orphan);
                }
            }
        }
        if (directComment.isPresent() && !(directComment.get() instanceof JavadocComment)) {
            collected.add(directComment.get());
        }
        for (Comment headerComment : findHeaderInternalComments(declaration)) {
            if (!(headerComment instanceof JavadocComment)) {
                collected.add(headerComment);
            }
        }
        return normalizeCommentList(deduplicateAndSort(collected));
    }

    /** Extracts comments inside a method or constructor body in source order. */
    public List<String> extractBodyComments(CallableDeclaration<?> declaration) {
        Optional<BlockStmt> body = bodyOf(declaration);
        if (!body.isPresent()) {
            return Collections.emptyList();
        }
        BlockStmt block = body.get();
        List<Comment> raw = new ArrayList<>();
        block.getComment().ifPresent(raw::add);
        raw.addAll(block.getAllContainedComments());
        List<Comment> ordered = deduplicateAndSort(raw);
        return normalizeCommentList(ordered);
    }

    /** Extracts class Javadoc, member Javadoc, attached comments, and body comments for a member. */
    public MemberDocumentation extractMemberDocumentation(TypeDeclaration<?> declaringType,
                                                          CallableDeclaration<?> declaration) {
        Optional<String> classJavadoc = extractClassJavadoc(declaringType);
        Optional<String> memberJavadoc = extractMemberJavadoc(declaration);
        List<String> attachedComments = extractAttachedComments(declaration);
        List<String> bodyComments = extractBodyComments(declaration);
        return new MemberDocumentation(
                classJavadoc.orElse(null),
                memberJavadoc.orElse(null),
                attachedComments,
                bodyComments);
    }

    /** Extracts class-level Javadoc only, for implicit members such as default constructors. */
    public MemberDocumentation extractTypeDocumentation(TypeDeclaration<?> declaringType) {
        Optional<String> classJavadoc = extractClassJavadoc(declaringType);
        return new MemberDocumentation(
                classJavadoc.orElse(null),
                null,
                Collections.emptyList(),
                Collections.emptyList());
    }

    private static boolean matchesPackage(CompilationUnit compilationUnit, String expectedPackage) {
        Optional<PackageDeclaration> packageDeclaration = compilationUnit.getPackageDeclaration();
        String actualPackage = packageDeclaration.map(pd -> pd.getNameAsString()).orElse("");
        return expectedPackage.equals(actualPackage);
    }

    private static TypeDeclaration<?> findTopLevelType(CompilationUnit compilationUnit, String simpleName) {
        for (TypeDeclaration<?> type : compilationUnit.getTypes()) {
            if (simpleName.equals(type.getNameAsString())) {
                return type;
            }
        }
        return null;
    }

    private static TypeDeclaration<?> findNestedType(TypeDeclaration<?> enclosingType, String simpleName) {
        for (BodyDeclaration<?> member : enclosingType.getMembers()) {
            if (member instanceof TypeDeclaration<?>) {
                TypeDeclaration<?> nested = (TypeDeclaration<?>) member;
                if (simpleName.equals(nested.getNameAsString())) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static List<TypeDeclaration<?>> enclosingTypeChain(TypeDeclaration<?> typeDeclaration) {
        List<TypeDeclaration<?>> chain = new ArrayList<>();
        Node current = typeDeclaration;
        while (current != null) {
            if (current instanceof TypeDeclaration<?>) {
                chain.add((TypeDeclaration<?>) current);
            }
            current = current.getParentNode().orElse(null);
        }
        Collections.reverse(chain);
        return chain;
    }

    private static Optional<String> extractJavadoc(BodyDeclaration<?> declaration) {
        if (declaration == null) {
            return Optional.empty();
        }
        Optional<Comment> directComment = declaration.getComment();
        if (directComment.isPresent() && directComment.get() instanceof JavadocComment) {
            return normalizeBlockText(directComment.get().getContent());
        }
        List<Comment> headerComments = findHeaderInternalComments(declaration);
        for (int i = headerComments.size() - 1; i >= 0; i--) {
            Comment comment = headerComments.get(i);
            if (comment instanceof JavadocComment) {
                return normalizeBlockText(comment.getContent());
            }
        }
        int anchorStartLine = declarationStartLine(declaration, directComment.orElse(null));
        if (anchorStartLine > 0) {
            List<Comment> preceding = findAdjacentPrecedingOrphanComments(declaration, anchorStartLine);
            for (int i = preceding.size() - 1; i >= 0; i--) {
                Comment comment = preceding.get(i);
                if (comment instanceof JavadocComment) {
                    return normalizeBlockText(comment.getContent());
                }
            }
        }
        return Optional.empty();
    }

    private static List<Comment> findHeaderInternalComments(BodyDeclaration<?> declaration) {
        Optional<Position> nameBegin = declarationNameBegin(declaration);
        if (!nameBegin.isPresent()) {
            return Collections.emptyList();
        }
        Position limit = nameBegin.get();
        List<Comment> headerComments = new ArrayList<>();
        for (Comment comment : declaration.getAllContainedComments()) {
            if (comment.getRange().isPresent() && comment.getRange().get().end.isBefore(limit)) {
                headerComments.add(comment);
            }
        }
        return deduplicateAndSort(headerComments);
    }

    private static Optional<Position> declarationNameBegin(BodyDeclaration<?> declaration) {
        if (declaration instanceof TypeDeclaration<?>) {
            return ((TypeDeclaration<?>) declaration).getName().getBegin();
        }
        if (declaration instanceof CallableDeclaration<?>) {
            return ((CallableDeclaration<?>) declaration).getName().getBegin();
        }
        return Optional.empty();
    }

    private static int declarationStartLine(BodyDeclaration<?> declaration, Comment directComment) {
        int line = declaration.getBegin().map(pos -> pos.line).orElse(-1);
        if (directComment != null && directComment.getBegin().isPresent()) {
            int commentLine = directComment.getBegin().get().line;
            if (line < 0 || commentLine < line) {
                line = commentLine;
            }
        }
        return line;
    }

    private static List<Comment> findAdjacentPrecedingOrphanComments(BodyDeclaration<?> declaration,
                                                                     int anchorStartLine) {
        Optional<Node> parentOpt = declaration.getParentNode();
        if (!parentOpt.isPresent()) {
            return Collections.emptyList();
        }
        Node parent = parentOpt.get();
        int previousSiblingEndLine = previousSiblingEndLine(parent, declaration, anchorStartLine);
        List<Comment> candidates = new ArrayList<>();
        for (Comment orphan : parent.getOrphanComments()) {
            if (!orphan.getRange().isPresent()) {
                continue;
            }
            Range range = orphan.getRange().get();
            if (range.end.line < anchorStartLine && range.begin.line > previousSiblingEndLine) {
                candidates.add(orphan);
            }
        }
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }
        candidates.sort(Comparator.comparingInt((Comment c) -> c.getRange().get().end.line)
                .thenComparingInt(c -> c.getRange().get().end.column)
                .reversed());
        List<Comment> adjacent = new ArrayList<>();
        int currentTopLine = anchorStartLine;
        for (Comment candidate : candidates) {
            Range range = candidate.getRange().get();
            if (range.end.line == currentTopLine - 1 || range.end.line == currentTopLine) {
                adjacent.add(candidate);
                currentTopLine = Math.min(currentTopLine, range.begin.line);
            } else {
                break;
            }
        }
        Collections.reverse(adjacent);
        return adjacent;
    }

    private static int previousSiblingEndLine(Node parent,
                                              BodyDeclaration<?> declaration,
                                              int anchorStartLine) {
        int maxEndLine = 0;
        for (Node child : parent.getChildNodes()) {
            if (child == declaration || child instanceof Comment || !child.getRange().isPresent()) {
                continue;
            }
            int endLine = child.getRange().get().end.line;
            if (endLine < anchorStartLine && endLine > maxEndLine) {
                maxEndLine = endLine;
            }
        }
        return maxEndLine;
    }

    private static Optional<BlockStmt> bodyOf(CallableDeclaration<?> declaration) {
        if (declaration instanceof MethodDeclaration) {
            return ((MethodDeclaration) declaration).getBody();
        }
        if (declaration instanceof ConstructorDeclaration) {
            return Optional.of(((ConstructorDeclaration) declaration).getBody());
        }
        return Optional.empty();
    }

    private static List<Comment> deduplicateAndSort(List<Comment> comments) {
        if (comments.isEmpty()) {
            return Collections.emptyList();
        }
        List<Comment> sorted = new ArrayList<>(comments);
        sorted.sort(Comparator.comparingInt(JavaSourceDocumentationExtractor::commentBeginLine)
                .thenComparingInt(JavaSourceDocumentationExtractor::commentBeginColumn));
        Map<String, Comment> unique = new LinkedHashMap<>();
        for (Comment comment : sorted) {
            String key = commentKey(comment);
            unique.putIfAbsent(key, comment);
        }
        return new ArrayList<>(unique.values());
    }

    private static int commentBeginLine(Comment comment) {
        return comment.getBegin().map(pos -> pos.line).orElse(Integer.MAX_VALUE);
    }

    private static int commentBeginColumn(Comment comment) {
        return comment.getBegin().map(pos -> pos.column).orElse(Integer.MAX_VALUE);
    }

    private static String commentKey(Comment comment) {
        Optional<Range> range = comment.getRange();
        if (range.isPresent()) {
            Position begin = range.get().begin;
            Position end = range.get().end;
            return begin.line + ":" + begin.column + "-" + end.line + ":" + end.column;
        }
        return comment.getClass().getSimpleName() + ":" + comment.getContent();
    }

    private static List<String> normalizeCommentList(List<Comment> comments) {
        if (comments.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> normalized = new ArrayList<>();
        for (Comment comment : comments) {
            normalizeComment(comment).ifPresent(normalized::add);
        }
        return Collections.unmodifiableList(normalized);
    }

    private static Optional<String> normalizeComment(Comment comment) {
        if (comment == null) {
            return Optional.empty();
        }
        if (comment instanceof LineComment) {
            String trimmed = comment.getContent().trim();
            return trimmed.isEmpty() ? Optional.empty() : Optional.of(trimmed);
        }
        return normalizeBlockText(comment.getContent());
    }

    private static Optional<String> normalizeBlockText(String rawContent) {
        if (rawContent == null || rawContent.trim().isEmpty()) {
            return Optional.empty();
        }
        String[] rawLines = rawContent.split("\\r?\\n", -1);
        List<String> cleaned = new ArrayList<>();
        boolean previousBlank = false;
        for (String rawLine : rawLines) {
            String line = stripLeadingAsterisk(rawLine);
            line = trimTrailingWhitespace(line);
            if (line.isEmpty()) {
                if (!cleaned.isEmpty() && !previousBlank) {
                    cleaned.add("");
                    previousBlank = true;
                }
            } else {
                cleaned.add(line);
                previousBlank = false;
            }
        }
        while (!cleaned.isEmpty() && cleaned.get(cleaned.size() - 1).isEmpty()) {
            cleaned.remove(cleaned.size() - 1);
        }
        if (cleaned.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(String.join("\n", cleaned));
    }

    private static String stripLeadingAsterisk(String line) {
        int index = 0;
        while (index < line.length() && Character.isWhitespace(line.charAt(index))) {
            index++;
        }
        if (index < line.length() && line.charAt(index) == '*') {
            index++;
            if (index < line.length() && (line.charAt(index) == ' ' || line.charAt(index) == '\t')) {
                index++;
            }
            return line.substring(index);
        }
        return line.substring(index);
    }

    private static String trimTrailingWhitespace(String line) {
        int end = line.length();
        while (end > 0 && Character.isWhitespace(line.charAt(end - 1))) {
            end--;
        }
        return line.substring(0, end);
    }

    public static final class ParsedCompilationUnit {
        private final CompilationUnit compilationUnit;
        private final String parseError;

        private ParsedCompilationUnit(CompilationUnit compilationUnit, String parseError) {
            this.compilationUnit = compilationUnit;
            this.parseError = parseError == null ? "" : parseError;
        }

        public static ParsedCompilationUnit parsed(CompilationUnit compilationUnit) {
            return new ParsedCompilationUnit(compilationUnit, "");
        }

        public static ParsedCompilationUnit failed(String parseError) {
            return new ParsedCompilationUnit(null, parseError);
        }

        public boolean isParsed() {
            return compilationUnit != null;
        }

        public Optional<CompilationUnit> compilationUnit() {
            return Optional.ofNullable(compilationUnit);
        }

        public String parseError() {
            return parseError;
        }
    }

    public static final class MemberDocumentation {
        private final String classJavadoc;
        private final String memberJavadoc;
        private final List<String> attachedComments;
        private final List<String> bodyComments;

        /** Creates an immutable container holding extracted documentation buckets for a member. */
        public MemberDocumentation(String classJavadoc,
                                   String memberJavadoc,
                                   List<String> attachedComments,
                                   List<String> bodyComments) {
            this.classJavadoc = normalizeEmptyToNull(classJavadoc);
            this.memberJavadoc = normalizeEmptyToNull(memberJavadoc);
            this.attachedComments = attachedComments == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(attachedComments));
            this.bodyComments = bodyComments == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(bodyComments));
        }

        public static MemberDocumentation empty() {
            return new MemberDocumentation(null, null, Collections.emptyList(), Collections.emptyList());
        }

        public Optional<String> classJavadoc() {
            return Optional.ofNullable(classJavadoc);
        }

        public Optional<String> memberJavadoc() {
            return Optional.ofNullable(memberJavadoc);
        }

        public List<String> attachedComments() {
            return attachedComments;
        }

        public List<String> bodyComments() {
            return bodyComments;
        }

        public boolean hasClassJavadoc() {
            return classJavadoc != null;
        }

        public boolean hasMemberJavadoc() {
            return memberJavadoc != null;
        }

        public boolean hasAttachedComments() {
            return !attachedComments.isEmpty();
        }

        public boolean hasBodyComments() {
            return !bodyComments.isEmpty();
        }

        public boolean hasAnyMethodComments() {
            return hasAttachedComments() || hasBodyComments();
        }

        public boolean hasMemberDocumentation() {
            return hasMemberJavadoc() || hasAnyMethodComments();
        }

        public boolean hasAnyDocumentation() {
            return hasClassJavadoc() || hasMemberDocumentation();
        }

        /** Checks whether any documentation enabled by the given evidence policy is present. */
        public boolean hasAnyDocumentation(PostProcessingOptions.EvidencePolicy policy) {
            if (policy == null) {
                return hasAnyDocumentation();
            }
            return (policy.includeClassJavadoc() && hasClassJavadoc())
                    || (policy.includeMethodJavadoc() && hasMemberJavadoc())
                    || (policy.includeMethodComments() && hasAnyMethodComments());
        }

        /** Returns a copy containing only the documentation buckets enabled by the given policy. */
        public MemberDocumentation filtered(PostProcessingOptions.EvidencePolicy policy) {
            if (policy == null) {
                return this;
            }
            return new MemberDocumentation(
                    policy.includeClassJavadoc() ? classJavadoc : null,
                    policy.includeMethodJavadoc() ? memberJavadoc : null,
                    policy.includeMethodComments() ? attachedComments : Collections.emptyList(),
                    policy.includeMethodComments() ? bodyComments : Collections.emptyList());
        }

        private static String normalizeEmptyToNull(String value) {
            if (value == null || value.trim().isEmpty()) {
                return null;
            }
            return value;
        }
    }
}
