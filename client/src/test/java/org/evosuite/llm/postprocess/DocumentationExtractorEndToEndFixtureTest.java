package org.evosuite.llm.postprocess;

import org.evosuite.Properties;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.DocumentationCoverageOutcome;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.ExtractionReasonCode;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.StatementDocumentation;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.TestDocumentationResult;
import org.evosuite.llm.prompt.SourceCodeProvider;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.EnumPrimitiveStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.NullStatement;
import org.evosuite.testcase.statements.StringPrimitiveStatement;
import org.evosuite.testcase.statements.numeric.IntPrimitiveStatement;
import org.evosuite.testcase.variable.VariableReference;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentationExtractorEndToEndFixtureTest {

    @TempDir
    Path tempDir;

    private Properties.OracleMode originalOracleMode;
    private boolean originalIncludeClassJavadoc;
    private boolean originalIncludeMethodJavadoc;
    private boolean originalIncludeMethodComments;
    private boolean originalIncludeRuntimeEvidence;
    private String originalSourceRoots;
    private String originalSourcePath;
    private String originalTargetClass;

    @BeforeEach
    void saveProperties() {
        originalOracleMode = Properties.ORACLE_MODE;
        originalIncludeClassJavadoc = Properties.INCLUDE_CLASS_JAVADOC;
        originalIncludeMethodJavadoc = Properties.INCLUDE_METHOD_JAVADOC;
        originalIncludeMethodComments = Properties.INCLUDE_METHOD_COMMENTS;
        originalIncludeRuntimeEvidence = Properties.INCLUDE_RUNTIME_EVIDENCE;
        originalSourceRoots = Properties.LLM_SOURCE_ROOTS;
        originalSourcePath = Properties.LLM_SOURCE_PATH;
        originalTargetClass = Properties.TARGET_CLASS;
    }

    @AfterEach
    void restoreProperties() {
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.INCLUDE_CLASS_JAVADOC = originalIncludeClassJavadoc;
        Properties.INCLUDE_METHOD_JAVADOC = originalIncludeMethodJavadoc;
        Properties.INCLUDE_METHOD_COMMENTS = originalIncludeMethodComments;
        Properties.INCLUDE_RUNTIME_EVIDENCE = originalIncludeRuntimeEvidence;
        Properties.LLM_SOURCE_ROOTS = originalSourceRoots;
        Properties.LLM_SOURCE_PATH = originalSourcePath;
        Properties.TARGET_CLASS = originalTargetClass;
    }

    @Test
    void matchesOverloadedConstructorsAndMethodsWithPrimitivesBoxedArraysVarargsAndImports() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "E2eOverloadFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "import java.util.Date;",
                "/** Overload fixture class. */",
                "public class E2eOverloadFixture {",
                "    /** No-arg constructor. */",
                "    public E2eOverloadFixture() {}",
                "    /** Int constructor. */",
                "    public E2eOverloadFixture(int seed) {}",
                "    /** Copy constructor. */",
                "    public E2eOverloadFixture(E2eOverloadFixture other) {}",
                "    /** Primitive int overload. */",
                "    public int mix(int value) { return value; }",
                "    /** Boxed Integer overload. */",
                "    public int mix(Integer value) { return value == null ? 0 : value; }",
                "    /** Int array overload. */",
                "    public int mix(int[] values) { return values == null ? 0 : values.length; }",
                "    /** Varargs string overload. */",
                "    public String join(String prefix, String... parts) { return prefix; }",
                "    /** Util date overload. */",
                "    public long stamp(Date date) { return 1L; }",
                "    /** Sql date overload. */",
                "    public long stamp(java.sql.Date date) { return 2L; }",
                "}"));

        TestDocumentationExtractor extractor = newExtractor(
                intendedOptions(root.toString(), E2eOverloadFixture.class.getName(), true, true, true));

        DefaultTestCase test = new DefaultTestCase();
        VariableReference ctor0 = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(E2eOverloadFixture.class.getDeclaredConstructor(),
                        E2eOverloadFixture.class),
                Collections.emptyList()));
        VariableReference intVal = test.addStatement(new IntPrimitiveStatement(test, 5));
        VariableReference ctorInt = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(E2eOverloadFixture.class.getDeclaredConstructor(int.class),
                        E2eOverloadFixture.class),
                Collections.singletonList(intVal)));
        test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        E2eOverloadFixture.class.getDeclaredConstructor(E2eOverloadFixture.class),
                        E2eOverloadFixture.class),
                Collections.singletonList(ctorInt)));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eOverloadFixture.class.getMethod("mix", int.class),
                        E2eOverloadFixture.class),
                ctor0,
                Collections.singletonList(intVal)));
        VariableReference boxedInt = test.addStatement(new NullStatement(test, Integer.class));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eOverloadFixture.class.getMethod("mix", Integer.class),
                        E2eOverloadFixture.class),
                ctor0,
                Collections.singletonList(boxedInt)));
        VariableReference intArray = test.addStatement(new NullStatement(test, int[].class));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eOverloadFixture.class.getMethod("mix", int[].class),
                        E2eOverloadFixture.class),
                ctor0,
                Collections.singletonList(intArray)));
        VariableReference prefix = test.addStatement(new StringPrimitiveStatement(test, "p"));
        VariableReference varArgs = test.addStatement(new NullStatement(test, String[].class));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eOverloadFixture.class.getMethod("join", String.class, String[].class),
                        E2eOverloadFixture.class),
                ctor0,
                Arrays.asList(prefix, varArgs)));
        VariableReference utilDate = test.addStatement(new NullStatement(test, Date.class));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eOverloadFixture.class.getMethod("stamp", Date.class),
                        E2eOverloadFixture.class),
                ctor0,
                Collections.singletonList(utilDate)));
        VariableReference sqlDate = test.addStatement(new NullStatement(test, java.sql.Date.class));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eOverloadFixture.class.getMethod("stamp", java.sql.Date.class),
                        E2eOverloadFixture.class),
                ctor0,
                Collections.singletonList(sqlDate)));

        TestDocumentationResult result = extractor.extract(test);
        assertEquals(DocumentationCoverageOutcome.FULL_DOCUMENTATION, result.coverageOutcome());
        assertEquals(9, result.entries().size());
        assertEquals(Optional.of("No-arg constructor."), result.entries().get(0).documentation().memberJavadoc());
        assertEquals(Optional.of("Int constructor."), result.entries().get(1).documentation().memberJavadoc());
        assertEquals(Optional.of("Copy constructor."), result.entries().get(2).documentation().memberJavadoc());
        assertEquals(Optional.of("Primitive int overload."), result.entries().get(3).documentation().memberJavadoc());
        assertEquals(Optional.of("Boxed Integer overload."), result.entries().get(4).documentation().memberJavadoc());
        assertEquals(Optional.of("Int array overload."), result.entries().get(5).documentation().memberJavadoc());
        assertEquals(Optional.of("Varargs string overload."), result.entries().get(6).documentation().memberJavadoc());
        assertEquals(Optional.of("Util date overload."), result.entries().get(7).documentation().memberJavadoc());
        assertEquals(Optional.of("Sql date overload."), result.entries().get(8).documentation().memberJavadoc());

        DocumentationExtractionStatistics stats = result.statistics();
        assertEquals(9, stats.totalCallableStatements());
        assertEquals(3, stats.constructorStatements());
        assertEquals(6, stats.methodStatements());
        assertEquals(9, stats.memberJavadocFound());
        assertEquals(0, stats.memberJavadocMissing());
    }

    @Test
    void resolvesInheritedOverriddenInterfaceDefaultAndObjectMethodsAcrossMultipleSourceRoots() throws Exception {
        Path cutRoot = tempDir.resolve("cut-root");
        Path depRoot = tempDir.resolve("dep-root");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(depRoot, pkg + "E2eContractInterface.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Interface contract. */",
                "public interface E2eContractInterface {",
                "    /** Default interface behavior. */",
                "    default String defaultTag() { return \"iface\"; }",
                "}"));
        writeJavaFile(depRoot, pkg + "E2eBaseFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Base class contract. */",
                "public class E2eBaseFixture implements E2eContractInterface {",
                "    /** Base inherited operation. */",
                "    public int inheritedOp() { return 10; }",
                "    /** Base version of overridden op. */",
                "    public int overriddenOp() { return 20; }",
                "}"));
        writeJavaFile(cutRoot, pkg + "E2eSubFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Subclass CUT contract. */",
                "public class E2eSubFixture extends E2eBaseFixture {",
                "    /** Subclass constructor. */",
                "    public E2eSubFixture() {}",
                "    /** Subclass version of overridden op. */",
                "    // TODO: refine override",
                "    @Override",
                "    public int overriddenOp() { return 30; }",
                "}"));

        String roots = cutRoot + File.pathSeparator + depRoot;
        TestDocumentationExtractor extractor = newExtractor(
                intendedOptions(roots, E2eSubFixture.class.getName(), true, true, true));

        DefaultTestCase test = new DefaultTestCase();
        VariableReference subRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(E2eSubFixture.class.getDeclaredConstructor(), E2eSubFixture.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eSubFixture.class.getMethod("inheritedOp"), E2eSubFixture.class),
                subRef,
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eSubFixture.class.getMethod("overriddenOp"), E2eSubFixture.class),
                subRef,
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eSubFixture.class.getMethod("defaultTag"), E2eSubFixture.class),
                subRef,
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(Object.class.getMethod("hashCode"), E2eSubFixture.class),
                subRef,
                Collections.emptyList()));

        TestDocumentationResult result = extractor.extract(test);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, result.coverageOutcome());
        assertEquals(Optional.of("Subclass CUT contract."), result.cutClassJavadoc());
        assertEquals(5, result.entries().size());

        StatementDocumentation ctor = result.entries().get(0);
        assertEquals(ExtractionReasonCode.DOCUMENTED, ctor.reasonCode());
        assertEquals(Optional.of("Subclass constructor."), ctor.documentation().memberJavadoc());

        StatementDocumentation inherited = result.entries().get(1);
        assertEquals(E2eBaseFixture.class.getName(), inherited.declaringClassName());
        assertEquals(ExtractionReasonCode.DOCUMENTED, inherited.reasonCode());
        assertEquals(Optional.of("Base class contract."), inherited.documentation().classJavadoc());
        assertEquals(Optional.of("Base inherited operation."), inherited.documentation().memberJavadoc());

        StatementDocumentation overridden = result.entries().get(2);
        assertEquals(E2eSubFixture.class.getName(), overridden.declaringClassName());
        assertEquals(ExtractionReasonCode.DOCUMENTED, overridden.reasonCode());
        assertEquals(Optional.of("Subclass version of overridden op."), overridden.documentation().memberJavadoc());
        assertEquals(Collections.singletonList("TODO: refine override"),
                overridden.documentation().attachedComments());

        StatementDocumentation ifaceDefault = result.entries().get(3);
        assertEquals(E2eContractInterface.class.getName(), ifaceDefault.declaringClassName());
        assertEquals(ExtractionReasonCode.DOCUMENTED, ifaceDefault.reasonCode());
        assertEquals(Optional.of("Interface contract."), ifaceDefault.documentation().classJavadoc());
        assertEquals(Optional.of("Default interface behavior."), ifaceDefault.documentation().memberJavadoc());

        StatementDocumentation objectMethod = result.entries().get(4);
        assertEquals(Object.class.getName(), objectMethod.declaringClassName());
        assertEquals(ExtractionReasonCode.EXTERNAL_CLASS, objectMethod.reasonCode());
        assertEquals("Object.hashCode()->int", objectMethod.memberSignature());
        assertFalse(objectMethod.hasDocumentation());

        DocumentationExtractionStatistics stats = result.statistics();
        assertEquals(4, stats.countFor(ExtractionReasonCode.DOCUMENTED));
        assertEquals(1, stats.countFor(ExtractionReasonCode.EXTERNAL_CLASS));
    }

    @Test
    void extractsNestedClassHierarchyGenericInnerClassAndOuterJavadocFallback() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "E2eNestedOuterFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Outer generic container contract. */",
                "public class E2eNestedOuterFixture<T extends Number> {",
                "    /** Explicit outer constructor. */",
                "    public E2eNestedOuterFixture() {}",
                "    /** Static nested contract. */",
                "    public static class StaticNested {",
                "        /** Static nested ctor. */",
                "        public StaticNested(String name) {}",
                "        /** Static nested helper. */",
                "        public String label() { return \"s\"; }",
                "    }",
                "    public class UndocumentedInner {",
                "        /** Uses outer generic bound T. */",
                "        public double score(T value) { return value.doubleValue(); }",
                "    }",
                "}"));

        TestDocumentationExtractor extractor = newExtractor(
                intendedOptions(root.toString(), E2eNestedOuterFixture.class.getName(), true, true, true));

        DefaultTestCase test = new DefaultTestCase();
        VariableReference outerRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(E2eNestedOuterFixture.class.getDeclaredConstructor(),
                        E2eNestedOuterFixture.class),
                Collections.emptyList()));
        VariableReference nameRef = test.addStatement(new StringPrimitiveStatement(test, "n"));
        VariableReference staticRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        E2eNestedOuterFixture.StaticNested.class.getDeclaredConstructor(String.class),
                        E2eNestedOuterFixture.StaticNested.class),
                Collections.singletonList(nameRef)));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eNestedOuterFixture.StaticNested.class.getMethod("label"),
                        E2eNestedOuterFixture.StaticNested.class),
                staticRef,
                Collections.emptyList()));
        VariableReference innerRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        E2eNestedOuterFixture.UndocumentedInner.class.getDeclaredConstructor(
                                E2eNestedOuterFixture.class),
                        E2eNestedOuterFixture.UndocumentedInner.class),
                Collections.singletonList(outerRef)));
        VariableReference numRef = test.addStatement(new NullStatement(test, Number.class));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(
                        E2eNestedOuterFixture.UndocumentedInner.class.getMethod("score", Number.class),
                        E2eNestedOuterFixture.UndocumentedInner.class),
                innerRef,
                Collections.singletonList(numRef)));

        TestDocumentationResult result = extractor.extract(test);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, result.coverageOutcome());
        assertEquals(5, result.entries().size());

        StatementDocumentation staticCtor = result.entries().get(1);
        assertEquals("new E2eNestedOuterFixture.StaticNested(String)", staticCtor.memberSignature());
        assertEquals(ExtractionReasonCode.DOCUMENTED, staticCtor.reasonCode());
        assertEquals(Optional.of("[E2eNestedOuterFixture]\nOuter generic container contract.\n\n"
                        + "[StaticNested]\nStatic nested contract."),
                staticCtor.documentation().classJavadoc());

        StatementDocumentation innerCtor = result.entries().get(3);
        assertEquals("new E2eNestedOuterFixture.UndocumentedInner()", innerCtor.memberSignature());
        assertEquals(ExtractionReasonCode.IMPLICIT_DEFAULT_CONSTRUCTOR, innerCtor.reasonCode());
        assertTrue(innerCtor.hasDocumentation());
        assertFalse(innerCtor.hasMemberDocumentation());
        assertEquals(Optional.of("Outer generic container contract."),
                innerCtor.documentation().classJavadoc());

        StatementDocumentation innerScore = result.entries().get(4);
        assertEquals(ExtractionReasonCode.DOCUMENTED, innerScore.reasonCode());
        assertEquals(Optional.of("Outer generic container contract."),
                innerScore.documentation().classJavadoc());
        assertEquals(Optional.of("Uses outer generic bound T."),
                innerScore.documentation().memberJavadoc());
    }

    @Test
    void handlesEnumSyntheticMethodsExplicitEnumMethodsAndRepeatedInvocations() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "E2eStatusEnum.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Status enum contract. */",
                "public enum E2eStatusEnum {",
                "    OK, FAIL;",
                "    /** Returns whether this status is healthy. */",
                "    public boolean isOk() { return this == OK; }",
                "}"));

        TestDocumentationExtractor extractor = newExtractor(
                intendedOptions(root.toString(), E2eStatusEnum.class.getName(), true, true, true));

        DefaultTestCase test = new DefaultTestCase();
        VariableReference enumRef = test.addStatement(new EnumPrimitiveStatement<>(test, E2eStatusEnum.OK));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eStatusEnum.class.getMethod("values"), E2eStatusEnum.class),
                null,
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eStatusEnum.class.getMethod("isOk"), E2eStatusEnum.class),
                enumRef,
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eStatusEnum.class.getMethod("isOk"), E2eStatusEnum.class),
                enumRef,
                Collections.emptyList()));

        TestDocumentationResult result = extractor.extract(test);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, result.coverageOutcome());
        assertEquals(Optional.of("Status enum contract."), result.cutClassJavadoc());
        assertEquals(3, result.entries().size());

        StatementDocumentation syntheticValues = result.entries().get(0);
        assertEquals(ExtractionReasonCode.MEMBER_NOT_FOUND, syntheticValues.reasonCode());
        assertTrue(syntheticValues.hasDocumentation());
        assertFalse(syntheticValues.hasMemberDocumentation());
        assertEquals(Optional.of("Status enum contract."), syntheticValues.documentation().classJavadoc());
        assertEquals("E2eStatusEnum.values()->E2eStatusEnum[]", syntheticValues.memberSignature());

        assertEquals(ExtractionReasonCode.DOCUMENTED, result.entries().get(1).reasonCode());
        assertEquals(ExtractionReasonCode.DOCUMENTED, result.entries().get(2).reasonCode());
        assertEquals(Optional.of("Returns whether this status is healthy."),
                result.entries().get(2).documentation().memberJavadoc());

        DocumentationExtractionStatistics stats = result.statistics();
        assertEquals(3, stats.totalCallableStatements());
        assertEquals(2, stats.countFor(ExtractionReasonCode.DOCUMENTED));
        assertEquals(1, stats.countFor(ExtractionReasonCode.MEMBER_NOT_FOUND));
        assertEquals(3, stats.classJavadocFound());
        assertEquals(2, stats.memberJavadocFound());
    }

    @Test
    void handlesMissingJavadocCommentsOnlyAndEvidencePolicyAblationsEndToEnd() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "E2eMixedDocsFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Mixed docs class header. */",
                "public class E2eMixedDocsFixture {",
                "    /** Documented constructor. */",
                "    public E2eMixedDocsFixture() {}",
                "    // Comment-only method header",
                "    public int commentOnly() {",
                "        // Internal branch note",
                "        return 1;",
                "    }",
                "    public int noMemberDocs() { return 2; }",
                "}"));

        DefaultTestCase test = new DefaultTestCase();
        VariableReference ref = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(E2eMixedDocsFixture.class.getDeclaredConstructor(),
                        E2eMixedDocsFixture.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eMixedDocsFixture.class.getMethod("commentOnly"),
                        E2eMixedDocsFixture.class),
                ref,
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(E2eMixedDocsFixture.class.getMethod("noMemberDocs"),
                        E2eMixedDocsFixture.class),
                ref,
                Collections.emptyList()));

        TestDocumentationResult allOn = newExtractor(
                intendedOptions(root.toString(), E2eMixedDocsFixture.class.getName(), true, true, true))
                .extract(test);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, allOn.coverageOutcome());
        assertEquals(ExtractionReasonCode.DOCUMENTED, allOn.entries().get(0).reasonCode());
        assertEquals(ExtractionReasonCode.DOCUMENTED, allOn.entries().get(1).reasonCode());
        assertEquals(ExtractionReasonCode.CLASS_JAVADOC_ONLY, allOn.entries().get(2).reasonCode());
        assertEquals(1, allOn.statistics().memberJavadocFound());
        assertEquals(1, allOn.statistics().methodCommentsFound());
        assertEquals(2, allOn.statistics().memberDocumentationFound());
        assertEquals(3, allOn.statistics().classJavadocFound());

        TestDocumentationResult commentsOnly = newExtractor(
                intendedOptions(root.toString(), E2eMixedDocsFixture.class.getName(), false, false, true))
                .extract(test);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, commentsOnly.coverageOutcome());
        assertFalse(commentsOnly.cutClassJavadoc().isPresent());
        assertEquals(1, commentsOnly.statistics().testsMissingCutClassJavadoc());
        assertEquals(ExtractionReasonCode.NO_DOCUMENTATION, commentsOnly.entries().get(0).reasonCode());
        assertEquals(ExtractionReasonCode.DOCUMENTED, commentsOnly.entries().get(1).reasonCode());
        assertEquals(ExtractionReasonCode.NO_DOCUMENTATION, commentsOnly.entries().get(2).reasonCode());
        assertEquals(0, commentsOnly.statistics().classJavadocFound());
        assertEquals(0, commentsOnly.statistics().memberJavadocFound());
        assertEquals(1, commentsOnly.statistics().methodCommentsFound());

        TestDocumentationResult allOff = newExtractor(
                intendedOptions(root.toString(), E2eMixedDocsFixture.class.getName(), false, false, false))
                .extract(test);
        assertTrue(allOff.shouldProceedWithPrompt());
        assertFalse(allOff.hasAnyDocumentation());
        assertEquals(DocumentationCoverageOutcome.FALLBACK_SIGNATURE_ONLY, allOff.coverageOutcome());
        assertEquals(3, allOff.statistics().countFor(ExtractionReasonCode.NO_DOCUMENTATION));
        assertEquals(0, allOff.statistics().anyDocumentationFound());

        String header = DocumentationExtractionStatistics.csvHeader();
        String row = allOn.statistics().toCsvRow("E2eMixedDocsFixture");
        List<String> headerCols = Arrays.asList(header.split(",", -1));
        List<String> rowCols = Arrays.asList(row.split(",", -1));
        assertEquals(headerCols.size(), rowCols.size());
    }

    private PostProcessingOptions intendedOptions(String sourceRoots,
                                                  String targetClass,
                                                  boolean includeClassJavadoc,
                                                  boolean includeMethodJavadoc,
                                                  boolean includeMethodComments) {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = includeClassJavadoc;
        Properties.INCLUDE_METHOD_JAVADOC = includeMethodJavadoc;
        Properties.INCLUDE_METHOD_COMMENTS = includeMethodComments;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_SOURCE_ROOTS = sourceRoots;
        Properties.LLM_SOURCE_PATH = "";
        Properties.TARGET_CLASS = targetClass;
        return PostProcessingOptions.fromProperties();
    }

    private TestDocumentationExtractor newExtractor(PostProcessingOptions options) {
        return new TestDocumentationExtractor(
                options,
                new DeclaringClassSourceResolver(new SourceCodeProvider(tempDir), options),
                new JavaSourceDocumentationExtractor(),
                new MemberSignatureMatcher());
    }

    private static Path writeJavaFile(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file;
    }
}

class E2eOverloadFixture {
    public E2eOverloadFixture() {
    }

    public E2eOverloadFixture(int seed) {
    }

    public E2eOverloadFixture(E2eOverloadFixture other) {
    }

    public int mix(int value) {
        return value;
    }

    public int mix(Integer value) {
        return value == null ? 0 : value;
    }

    public int mix(int[] values) {
        return values == null ? 0 : values.length;
    }

    public String join(String prefix, String... parts) {
        return prefix;
    }

    public long stamp(Date date) {
        return 1L;
    }

    public long stamp(java.sql.Date date) {
        return 2L;
    }
}

interface E2eContractInterface {
    default String defaultTag() {
        return "iface";
    }
}

class E2eBaseFixture implements E2eContractInterface {
    public int inheritedOp() {
        return 10;
    }

    public int overriddenOp() {
        return 20;
    }
}

class E2eSubFixture extends E2eBaseFixture {
    public E2eSubFixture() {
    }

    @Override
    public int overriddenOp() {
        return 30;
    }
}

class E2eNestedOuterFixture<T extends Number> {
    public E2eNestedOuterFixture() {
    }

    public static class StaticNested {
        public StaticNested(String name) {
        }

        public String label() {
            return "s";
        }
    }

    public class UndocumentedInner {
        public double score(T value) {
            return value.doubleValue();
        }
    }
}

enum E2eStatusEnum {
    OK, FAIL;

    public boolean isOk() {
        return this == OK;
    }
}

class E2eMixedDocsFixture {
    public E2eMixedDocsFixture() {
    }

    public int commentOnly() {
        return 1;
    }

    public int noMemberDocs() {
        return 2;
    }
}
