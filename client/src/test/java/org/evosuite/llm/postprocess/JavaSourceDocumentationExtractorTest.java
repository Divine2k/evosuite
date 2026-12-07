package org.evosuite.llm.postprocess;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import org.evosuite.llm.postprocess.JavaSourceDocumentationExtractor.MemberDocumentation;
import org.evosuite.llm.postprocess.JavaSourceDocumentationExtractor.ParsedCompilationUnit;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaSourceDocumentationExtractorTest {

    @Test
    void extractsClassMemberJavadocAttachedAndBodyComments() {
        String source = String.join("\n",
                "package com.example;",
                "/**",
                " * Represents a bounded counter.",
                " *",
                " * Thread-unsafe utility.",
                " */",
                "public class Counter {",
                "    private int value;",
                "",
                "    /**",
                "     * Creates a counter with an initial value.",
                "     * @param initial starting count",
                "     */",
                "    public Counter(int initial) {",
                "        // Reject negative starting values",
                "        if (initial < 0) {",
                "            throw new IllegalArgumentException(\"negative\");",
                "        }",
                "        this.value = initial; // store validated count",
                "    }",
                "",
                "    // Section separator unrelated to next method",
                "",
                "    /* Precondition note above javadoc */",
                "    /**",
                "     * Increments by step.",
                "     * @return updated value",
                "     */",
                "    public int increment(int step) {",
                "        /* Validate step range",
                "         * must be positive",
                "         */",
                "        if (step <= 0) {",
                "            // zero or negative is invalid",
                "            throw new IllegalArgumentException();",
                "        }",
                "        value += step;",
                "        // return new total",
                "        return value;",
                "    }",
                "}");

        JavaSourceDocumentationExtractor extractor = new JavaSourceDocumentationExtractor();
        ParsedCompilationUnit parsed = extractor.parse(source);
        assertTrue(parsed.isParsed());

        CompilationUnit cu = parsed.compilationUnit().get();
        TypeDeclaration<?> type = extractor.findTypeDeclaration(cu, "com.example.Counter").get();
        ConstructorDeclaration ctor = type.getConstructors().get(0);
        MethodDeclaration increment = type.getMethodsByName("increment").get(0);

        MemberDocumentation ctorDoc = extractor.extractMemberDocumentation(type, ctor);
        assertEquals("Represents a bounded counter.\n\nThread-unsafe utility.", ctorDoc.classJavadoc().get());
        assertEquals("Creates a counter with an initial value.\n@param initial starting count",
                ctorDoc.memberJavadoc().get());
        assertEquals(Collections.emptyList(), ctorDoc.attachedComments());
        assertEquals(
                Arrays.asList("Reject negative starting values", "store validated count"),
                ctorDoc.bodyComments());

        MemberDocumentation methodDoc = extractor.extractMemberDocumentation(type, increment);
        assertEquals("Represents a bounded counter.\n\nThread-unsafe utility.", methodDoc.classJavadoc().get());
        assertEquals("Increments by step.\n@return updated value", methodDoc.memberJavadoc().get());
        assertEquals(Collections.singletonList("Precondition note above javadoc"), methodDoc.attachedComments());
        assertEquals(
                Arrays.asList(
                        "Validate step range\nmust be positive",
                        "zero or negative is invalid",
                        "return new total"),
                methodDoc.bodyComments());
    }

    @Test
    void extractsStackedAttachedCommentsWithoutStealingPreviousMemberTrailingComment() {
        String source = String.join("\n",
                "package com.example;",
                "public class CommentsFixture {",
                "    public void first() {} // trailing comment on first",
                "    // line one for second",
                "    // line two for second",
                "    public void second() {}",
                "",
                "    public void undocumented() {",
                "        int x = 1;",
                "    }",
                "}");

        JavaSourceDocumentationExtractor extractor = new JavaSourceDocumentationExtractor();
        CompilationUnit cu = extractor.parse(source).compilationUnit().get();
        TypeDeclaration<?> type = extractor.findTypeDeclaration(cu, "com.example.CommentsFixture").get();

        MethodDeclaration second = type.getMethodsByName("second").get(0);
        MemberDocumentation secondDoc = extractor.extractMemberDocumentation(type, second);
        assertFalse(secondDoc.classJavadoc().isPresent());
        assertFalse(secondDoc.memberJavadoc().isPresent());
        assertEquals(
                Arrays.asList("line one for second", "line two for second"),
                secondDoc.attachedComments());
        assertEquals(Collections.emptyList(), secondDoc.bodyComments());

        MethodDeclaration undocumented = type.getMethodsByName("undocumented").get(0);
        MemberDocumentation undoc = extractor.extractMemberDocumentation(type, undocumented);
        assertFalse(undoc.hasAnyDocumentation());
    }

    @Test
    void extractsDocumentationForNestedInterfacesEnumsAndDefaultPackageTypes() {
        String source = String.join("\n",
                "package com.example;",
                "/** Outer docs. */",
                "public class Outer {",
                "    /** Inner docs. */",
                "    public static class Inner {",
                "        /** Deep docs. */",
                "        public interface Deep {",
                "            /** Abstract method docs. */",
                "            int compute();",
                "        }",
                "    }",
                "}");

        JavaSourceDocumentationExtractor extractor = new JavaSourceDocumentationExtractor();
        CompilationUnit cu = extractor.parse(source).compilationUnit().get();

        assertFalse(extractor.findTypeDeclaration(cu, "com.other.Outer").isPresent());
        TypeDeclaration<?> inner = extractor.findTypeDeclaration(cu, "com.example.Outer$Inner").get();
        TypeDeclaration<?> deep = extractor.findTypeDeclaration(cu, "com.example.Outer$Inner$Deep").get();

        assertEquals("[Outer]\nOuter docs.\n\n[Inner]\nInner docs.", extractor.extractClassJavadoc(inner).get());
        MethodDeclaration compute = deep.getMethodsByName("compute").get(0);
        MemberDocumentation deepDoc = extractor.extractMemberDocumentation(deep, compute);
        assertEquals(
                "[Outer]\nOuter docs.\n\n[Inner]\nInner docs.\n\n[Deep]\nDeep docs.",
                deepDoc.classJavadoc().get());
        assertEquals("Abstract method docs.", deepDoc.memberJavadoc().get());
        assertEquals(Collections.emptyList(), deepDoc.bodyComments());

        String outerOnlyNestedSource = String.join("\n",
                "package com.example;",
                "/** Outer contract for all locales. */",
                "public class Localized {",
                "    public class Localizer {",
                "        public String getField(String key) { return key; }",
                "    }",
                "}");
        CompilationUnit outerOnlyCu = extractor.parse(outerOnlyNestedSource).compilationUnit().get();
        TypeDeclaration<?> localizer = extractor.findTypeDeclaration(outerOnlyCu, "com.example.Localized$Localizer")
                .get();
        assertEquals("Outer contract for all locales.", extractor.extractClassJavadoc(localizer).get());

        String defaultPkgSource = "/** Default pkg docs. */\nclass Standalone { void run() {} }";
        CompilationUnit defaultCu = extractor.parse(defaultPkgSource).compilationUnit().get();
        Optional<TypeDeclaration<?>> standalone = extractor.findTypeDeclaration(defaultCu, "Standalone");
        assertTrue(standalone.isPresent());
        MemberDocumentation typeOnly = extractor.extractTypeDocumentation(standalone.get());
        assertEquals("Default pkg docs.", typeOnly.classJavadoc().get());
        assertFalse(typeOnly.hasMemberJavadoc());
        assertFalse(typeOnly.hasAnyMethodComments());
    }

    @Test
    void respectsEvidencePolicyPredicatesCachesByPathAndHandlesParseFailures() {
        JavaSourceDocumentationExtractor extractor = new JavaSourceDocumentationExtractor();
        Path path = Paths.get("src", "main", "java", "com", "example", "Cached.java");

        ParsedCompilationUnit first = extractor.parse(path, "package com.example; public class Cached {}");
        ParsedCompilationUnit second = extractor.parse(path, "this is not valid java {{{");

        assertTrue(first.isParsed());
        assertSame(first, second);

        extractor.clearCache();
        ParsedCompilationUnit broken = extractor.parse(path, "public class Broken {");
        assertFalse(broken.isParsed());
        assertFalse(broken.compilationUnit().isPresent());
        assertFalse(broken.parseError().isEmpty());

        ParsedCompilationUnit empty = extractor.parse("   ");
        assertFalse(empty.isParsed());

        MemberDocumentation doc = new MemberDocumentation(
                "Class doc",
                "Method doc",
                Collections.singletonList("Leading note"),
                Collections.singletonList("Body note"));
        PostProcessingOptions.EvidencePolicy classOnly =
                new PostProcessingOptions.EvidencePolicy(true, false, false, false);
        PostProcessingOptions.EvidencePolicy methodOnly =
                new PostProcessingOptions.EvidencePolicy(false, true, false, false);
        PostProcessingOptions.EvidencePolicy commentsOnly =
                new PostProcessingOptions.EvidencePolicy(false, false, true, false);
        PostProcessingOptions.EvidencePolicy runtimeOnly =
                new PostProcessingOptions.EvidencePolicy(false, false, false, true);

        assertTrue(doc.hasAnyDocumentation(classOnly));
        assertTrue(doc.hasAnyDocumentation(methodOnly));
        assertTrue(doc.hasAnyDocumentation(commentsOnly));
        assertFalse(doc.hasAnyDocumentation(runtimeOnly));

        assertSame(doc, doc.filtered(null));

        MemberDocumentation filteredClass = doc.filtered(classOnly);
        assertEquals("Class doc", filteredClass.classJavadoc().get());
        assertFalse(filteredClass.hasMemberJavadoc());
        assertFalse(filteredClass.hasAnyMethodComments());
        assertTrue(filteredClass.hasAnyDocumentation());

        MemberDocumentation filteredMethod = doc.filtered(methodOnly);
        assertFalse(filteredMethod.hasClassJavadoc());
        assertEquals("Method doc", filteredMethod.memberJavadoc().get());
        assertFalse(filteredMethod.hasAnyMethodComments());

        MemberDocumentation filteredComments = doc.filtered(commentsOnly);
        assertFalse(filteredComments.hasClassJavadoc());
        assertFalse(filteredComments.hasMemberJavadoc());
        assertEquals(Collections.singletonList("Leading note"), filteredComments.attachedComments());
        assertEquals(Collections.singletonList("Body note"), filteredComments.bodyComments());

        MemberDocumentation filteredNone = doc.filtered(runtimeOnly);
        assertFalse(filteredNone.hasAnyDocumentation());
        assertFalse(filteredNone.hasClassJavadoc());
        assertFalse(filteredNone.hasMemberJavadoc());
        assertEquals(Collections.emptyList(), filteredNone.attachedComments());
        assertEquals(Collections.emptyList(), filteredNone.bodyComments());
    }

    @Test
    void extractsJavadocWhenFollowedByLineCommentOrPrecededByAnnotation() {
        String source = String.join("\n",
                "package com.example;",
                "/**",
                " * Class contract.",
                " */",
                "// Class note",
                "public class MixedComments {",
                "    // Note above javadoc",
                "    /**",
                "     * Documented contract.",
                "     */",
                "    // TODO: refactor",
                "    public void run() {}",
                "",
                "    @Override",
                "    /**",
                "     * Annotated contract.",
                "     */",
                "    // header note",
                "    public String toString() {",
                "        // body note",
                "        return \"ok\";",
                "    }",
                "}");

        JavaSourceDocumentationExtractor extractor = new JavaSourceDocumentationExtractor();
        CompilationUnit cu = extractor.parse(source).compilationUnit().get();
        TypeDeclaration<?> type = extractor.findTypeDeclaration(cu, "com.example.MixedComments").get();

        MethodDeclaration run = type.getMethodsByName("run").get(0);
        MemberDocumentation runDoc = extractor.extractMemberDocumentation(type, run);
        assertEquals("Class contract.", runDoc.classJavadoc().get());
        assertEquals("Documented contract.", runDoc.memberJavadoc().get());
        assertEquals(Arrays.asList("Note above javadoc", "TODO: refactor"), runDoc.attachedComments());
        assertEquals(Collections.emptyList(), runDoc.bodyComments());

        MethodDeclaration toString = type.getMethodsByName("toString").get(0);
        MemberDocumentation toStringDoc = extractor.extractMemberDocumentation(type, toString);
        assertEquals("Class contract.", toStringDoc.classJavadoc().get());
        assertEquals("Annotated contract.", toStringDoc.memberJavadoc().get());
        assertEquals(Collections.singletonList("header note"), toStringDoc.attachedComments());
        assertEquals(Collections.singletonList("body note"), toStringDoc.bodyComments());

        String annotatedClassSource = String.join("\n",
                "package com.example;",
                "@Deprecated",
                "/**",
                " * Annotated class contract.",
                " */",
                "public class AnnotatedClass {",
                "    /** Member doc should not be treated as class doc. */",
                "    public void ping() {}",
                "}");
        CompilationUnit annotatedCu = extractor.parse(annotatedClassSource).compilationUnit().get();
        TypeDeclaration<?> annotatedType = extractor.findTypeDeclaration(annotatedCu, "com.example.AnnotatedClass")
                .get();
        assertEquals("Annotated class contract.", extractor.extractClassJavadoc(annotatedType).get());
    }
}
