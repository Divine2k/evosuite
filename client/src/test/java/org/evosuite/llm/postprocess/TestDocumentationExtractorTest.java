package org.evosuite.llm.postprocess;

import org.evosuite.Properties;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.DocumentationCoverageOutcome;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.ExtractionReasonCode;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.MemberKind;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.StatementDocumentation;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.TestDocumentationResult;
import org.evosuite.llm.prompt.SourceCodeProvider;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.statements.ConstructorStatement;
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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestDocumentationExtractorTest {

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
    void extractsFullDocumentationInHappyFlowIncludingThrowsAndVarargsSignatures() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "OrchestratorHappyFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "import java.io.IOException;",
                "/** Immutable value wrapper. */",
                "public class OrchestratorHappyFixture {",
                "    /** Creates wrapper with initial count. */",
                "    public OrchestratorHappyFixture(int initial) {}",
                "    /** Joins labels with prefix. */",
                "    // Attached note on join",
                "    public String join(String prefix, String... labels) throws IOException {",
                "        // Body note on join",
                "        return prefix;",
                "    }",
                "}"));

        PostProcessingOptions options = intendedOptions(
                root, OrchestratorHappyFixture.class.getName(), true, true, true);
        TestDocumentationExtractor extractor = newExtractor(options);

        DefaultTestCase test = new DefaultTestCase();
        VariableReference intRef = test.addStatement(new IntPrimitiveStatement(test, 5));
        VariableReference objRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        OrchestratorHappyFixture.class.getDeclaredConstructor(int.class),
                        OrchestratorHappyFixture.class),
                Collections.singletonList(intRef)));
        VariableReference prefixRef = test.addStatement(new StringPrimitiveStatement(test, "p"));
        VariableReference labelsRef = test.addStatement(new NullStatement(test, String[].class));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(
                        OrchestratorHappyFixture.class.getMethod("join", String.class, String[].class),
                        OrchestratorHappyFixture.class),
                objRef,
                Arrays.asList(prefixRef, labelsRef)));

        TestDocumentationResult result = extractor.extract(test);

        assertTrue(result.shouldProceedWithPrompt());
        assertTrue(result.hasAnyDocumentation());
        assertEquals(DocumentationCoverageOutcome.FULL_DOCUMENTATION, result.coverageOutcome());
        assertEquals(Optional.of("Immutable value wrapper."), result.cutClassJavadoc());
        assertEquals(Optional.of(ExtractionReasonCode.DOCUMENTED), result.cutReasonCode());
        assertEquals(2, result.entries().size());

        StatementDocumentation ctor = result.entries().get(0);
        assertEquals("s1", ctor.statementId());
        assertEquals(MemberKind.CONSTRUCTOR, ctor.memberKind());
        assertEquals("new OrchestratorHappyFixture(int)", ctor.memberSignature());
        assertEquals(ExtractionReasonCode.DOCUMENTED, ctor.reasonCode());
        assertTrue(ctor.hasDocumentation());
        assertEquals(Optional.of("Immutable value wrapper."), ctor.documentation().classJavadoc());
        assertEquals(Optional.of("Creates wrapper with initial count."), ctor.documentation().memberJavadoc());

        StatementDocumentation method = result.entries().get(1);
        assertEquals("s4", method.statementId());
        assertEquals(MemberKind.METHOD, method.memberKind());
        assertEquals("OrchestratorHappyFixture.join(String, String...)->String throws IOException",
                method.memberSignature());
        assertEquals(ExtractionReasonCode.DOCUMENTED, method.reasonCode());
        assertTrue(method.hasDocumentation());
        assertEquals(Optional.of("Joins labels with prefix."), method.documentation().memberJavadoc());
        assertEquals(Collections.singletonList("Attached note on join"), method.documentation().attachedComments());
        assertEquals(Collections.singletonList("Body note on join"), method.documentation().bodyComments());
    }

    @Test
    void handlesPartialAndFallbackCasesWithReasonCodesWithoutSkipping() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "OrchestratorImplicitFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Implicit ctor class doc. */",
                "public class OrchestratorImplicitFixture {",
                "    public int undocumented() { return 1; }",
                "}"));
        writeJavaFile(root, pkg + "OrchestratorBrokenSyntaxFixture.java",
                "package org.evosuite.llm.postprocess;\npublic class OrchestratorBrokenSyntaxFixture { public void broken( }");
        writeJavaFile(root, pkg + "OrchestratorWrongTypeFixture.java",
                "package org.evosuite.llm.postprocess;\npublic class SomeOtherType {}");
        writeJavaFile(root, pkg + "OrchestratorMissingMemberFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Salvaged class doc when member missing. */",
                "public class OrchestratorMissingMemberFixture {",
                "}"));

        PostProcessingOptions options = intendedOptions(
                root, OrchestratorImplicitFixture.class.getName(), true, true, true);
        TestDocumentationExtractor extractor = newExtractor(options);

        DefaultTestCase test = new DefaultTestCase();
        VariableReference impRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        OrchestratorImplicitFixture.class.getDeclaredConstructor(),
                        OrchestratorImplicitFixture.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(
                        OrchestratorImplicitFixture.class.getMethod("undocumented"),
                        OrchestratorImplicitFixture.class),
                impRef,
                Collections.emptyList()));
        VariableReference strRef = test.addStatement(new StringPrimitiveStatement(test, "abc"));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(String.class.getMethod("length"), String.class),
                strRef,
                Collections.emptyList()));
        test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        OrchestratorNoSourceFixture.class.getDeclaredConstructor(),
                        OrchestratorNoSourceFixture.class),
                Collections.emptyList()));
        test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        OrchestratorBrokenSyntaxFixture.class.getDeclaredConstructor(),
                        OrchestratorBrokenSyntaxFixture.class),
                Collections.emptyList()));
        test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        OrchestratorWrongTypeFixture.class.getDeclaredConstructor(),
                        OrchestratorWrongTypeFixture.class),
                Collections.emptyList()));
        VariableReference missingMemberRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        OrchestratorMissingMemberFixture.class.getDeclaredConstructor(),
                        OrchestratorMissingMemberFixture.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(
                        OrchestratorMissingMemberFixture.class.getMethod("missingInSource"),
                        OrchestratorMissingMemberFixture.class),
                missingMemberRef,
                Collections.emptyList()));

        TestDocumentationResult result = extractor.extract(test);

        assertTrue(result.shouldProceedWithPrompt());
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, result.coverageOutcome());
        assertEquals(8, result.entries().size());

        StatementDocumentation implicitCtor = result.entries().get(0);
        assertEquals(ExtractionReasonCode.IMPLICIT_DEFAULT_CONSTRUCTOR, implicitCtor.reasonCode());
        assertTrue(implicitCtor.hasDocumentation());
        assertFalse(implicitCtor.hasMemberDocumentation());
        assertEquals(Optional.of("Implicit ctor class doc."), implicitCtor.documentation().classJavadoc());

        StatementDocumentation undocumented = result.entries().get(1);
        assertEquals(ExtractionReasonCode.CLASS_JAVADOC_ONLY, undocumented.reasonCode());
        assertTrue(undocumented.hasDocumentation());
        assertFalse(undocumented.hasMemberDocumentation());
        assertFalse(undocumented.documentation().hasMemberJavadoc());
        assertTrue(undocumented.detail().contains("extracted class Javadoc only"));

        StatementDocumentation external = result.entries().get(2);
        assertEquals(ExtractionReasonCode.EXTERNAL_CLASS, external.reasonCode());
        assertFalse(external.hasDocumentation());
        assertEquals("String.length()->int", external.memberSignature());

        StatementDocumentation missingSource = result.entries().get(3);
        assertEquals(ExtractionReasonCode.SOURCE_NOT_FOUND, missingSource.reasonCode());
        assertFalse(missingSource.hasDocumentation());
        assertEquals("new OrchestratorNoSourceFixture()", missingSource.memberSignature());

        StatementDocumentation parseFailed = result.entries().get(4);
        assertEquals(ExtractionReasonCode.PARSE_FAILED, parseFailed.reasonCode());
        assertFalse(parseFailed.hasDocumentation());

        StatementDocumentation typeNotFound = result.entries().get(5);
        assertEquals(ExtractionReasonCode.TYPE_NOT_FOUND, typeNotFound.reasonCode());
        assertFalse(typeNotFound.hasDocumentation());

        StatementDocumentation memberNotFound = result.entries().get(7);
        assertEquals(ExtractionReasonCode.MEMBER_NOT_FOUND, memberNotFound.reasonCode());
        assertTrue(memberNotFound.hasDocumentation());
        assertEquals(Optional.of("Salvaged class doc when member missing."),
                memberNotFound.documentation().classJavadoc());
        assertEquals("OrchestratorMissingMemberFixture.missingInSource()->int", memberNotFound.memberSignature());
    }

    @Test
    void fallsBackToSignatureOnlyWhenNoDocsExistAndRespectsEvidencePolicy() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "OrchestratorImplicitFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Class doc disabled by policy. */",
                "public class OrchestratorImplicitFixture {",
                "    public int undocumented() { return 1; }",
                "}"));

        writeJavaFile(root, pkg + "OrchestratorUndocumentedFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "public class OrchestratorUndocumentedFixture {",
                "    public OrchestratorUndocumentedFixture() {}",
                "    public int plain() { return 2; }",
                "}"));

        PostProcessingOptions policyDisabledOptions = intendedOptions(
                root, OrchestratorImplicitFixture.class.getName(), false, true, true);
        TestDocumentationExtractor extractor = newExtractor(policyDisabledOptions);

        DefaultTestCase test = new DefaultTestCase();
        VariableReference ref = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        OrchestratorImplicitFixture.class.getDeclaredConstructor(),
                        OrchestratorImplicitFixture.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(
                        OrchestratorImplicitFixture.class.getMethod("undocumented"),
                        OrchestratorImplicitFixture.class),
                ref,
                Collections.emptyList()));

        TestDocumentationResult result = extractor.extract(test);

        assertTrue(result.shouldProceedWithPrompt());
        assertFalse(result.hasAnyDocumentation());
        assertFalse(result.cutClassJavadoc().isPresent());
        assertFalse(result.cutReasonCode().isPresent());
        assertEquals(DocumentationCoverageOutcome.FALLBACK_SIGNATURE_ONLY, result.coverageOutcome());
        assertEquals(2, result.entries().size());
        assertEquals(ExtractionReasonCode.IMPLICIT_DEFAULT_CONSTRUCTOR, result.entries().get(0).reasonCode());
        assertFalse(result.entries().get(0).hasDocumentation());
        assertEquals(ExtractionReasonCode.NO_DOCUMENTATION, result.entries().get(1).reasonCode());
        assertFalse(result.entries().get(1).hasDocumentation());
        assertTrue(result.entries().get(1).detail().contains("excluded by evidence policy"));

        PostProcessingOptions allEnabledOptions = intendedOptions(
                root, OrchestratorUndocumentedFixture.class.getName(), true, true, true);
        TestDocumentationExtractor allEnabledExtractor = newExtractor(allEnabledOptions);
        DefaultTestCase undocumentedTest = new DefaultTestCase();
        VariableReference plainRef = undocumentedTest.addStatement(new ConstructorStatement(
                undocumentedTest,
                new GenericConstructor(
                        OrchestratorUndocumentedFixture.class.getDeclaredConstructor(),
                        OrchestratorUndocumentedFixture.class),
                Collections.emptyList()));
        undocumentedTest.addStatement(new MethodStatement(
                undocumentedTest,
                new GenericMethod(
                        OrchestratorUndocumentedFixture.class.getMethod("plain"),
                        OrchestratorUndocumentedFixture.class),
                plainRef,
                Collections.emptyList()));

        TestDocumentationResult undocumentedResult = allEnabledExtractor.extract(undocumentedTest);
        assertTrue(undocumentedResult.shouldProceedWithPrompt());
        assertFalse(undocumentedResult.hasAnyDocumentation());
        assertEquals(Optional.of(ExtractionReasonCode.NO_DOCUMENTATION), undocumentedResult.cutReasonCode());
        assertEquals(DocumentationCoverageOutcome.FALLBACK_SIGNATURE_ONLY, undocumentedResult.coverageOutcome());
        assertEquals(ExtractionReasonCode.NO_DOCUMENTATION, undocumentedResult.entries().get(1).reasonCode());
        assertTrue(undocumentedResult.entries().get(1).detail().contains("No documentation found in source"));
    }

    @Test
    void handlesAmbiguousSignatureFileTooLargeAndNoCallableStatements() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "OrchestratorAmbiguousFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "import java.util.*;",
                "import java.sql.*;",
                "/** Ambiguous class doc. */",
                "public class OrchestratorAmbiguousFixture {",
                "    public void accept(Date value) {}",
                "    public void accept(Date value) {}",
                "}"));
        StringBuilder oversized = new StringBuilder();
        oversized.append("package org.evosuite.llm.postprocess;\npublic class OrchestratorOversizedFixture {\n");
        while (oversized.length() <= 530_000) {
            oversized.append("    public int f").append(oversized.length()).append(";\n");
        }
        oversized.append("}\n");
        writeJavaFile(root, pkg + "OrchestratorOversizedFixture.java", oversized.toString());

        PostProcessingOptions options = intendedOptions(
                root, OrchestratorNoSourceFixture.class.getName(), true, true, true);
        TestDocumentationExtractor extractor = newExtractor(options);

        DefaultTestCase primitiveOnlyTest = new DefaultTestCase();
        primitiveOnlyTest.addStatement(new IntPrimitiveStatement(primitiveOnlyTest, 42));
        TestDocumentationResult emptyResult = extractor.extract(primitiveOnlyTest);
        assertTrue(emptyResult.shouldProceedWithPrompt());
        assertEquals(DocumentationCoverageOutcome.NO_CALLABLE_STATEMENTS, emptyResult.coverageOutcome());
        assertEquals(Optional.of(ExtractionReasonCode.SOURCE_NOT_FOUND), emptyResult.cutReasonCode());
        assertTrue(emptyResult.entries().isEmpty());

        DefaultTestCase edgeTest = new DefaultTestCase();
        VariableReference ambRef = edgeTest.addStatement(new ConstructorStatement(
                edgeTest,
                new GenericConstructor(
                        OrchestratorAmbiguousFixture.class.getDeclaredConstructor(),
                        OrchestratorAmbiguousFixture.class),
                Collections.emptyList()));
        VariableReference dateRef = edgeTest.addStatement(new NullStatement(edgeTest, java.util.Date.class));
        edgeTest.addStatement(new MethodStatement(
                edgeTest,
                new GenericMethod(
                        OrchestratorAmbiguousFixture.class.getMethod("accept", java.util.Date.class),
                        OrchestratorAmbiguousFixture.class),
                ambRef,
                Collections.singletonList(dateRef)));
        edgeTest.addStatement(new ConstructorStatement(
                edgeTest,
                new GenericConstructor(
                        OrchestratorOversizedFixture.class.getDeclaredConstructor(),
                        OrchestratorOversizedFixture.class),
                Collections.emptyList()));

        TestDocumentationResult edgeResult = extractor.extract(edgeTest);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, edgeResult.coverageOutcome());
        assertEquals(ExtractionReasonCode.SIGNATURE_AMBIGUOUS, edgeResult.entries().get(1).reasonCode());
        assertTrue(edgeResult.entries().get(1).hasDocumentation());
        assertEquals(Optional.of("Ambiguous class doc."),
                edgeResult.entries().get(1).documentation().classJavadoc());
        assertEquals(ExtractionReasonCode.FILE_TOO_LARGE, edgeResult.entries().get(2).reasonCode());
        assertFalse(edgeResult.entries().get(2).hasDocumentation());
    }

    @Test
    void formatsNonStaticInnerConstructorAndUsesCutContextForPartialFallback() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "OrchestratorOuterFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Outer CUT contract. */",
                "public class OrchestratorOuterFixture {",
                "    public class Inner {",
                "        /** Inner constructor doc. */",
                "        public Inner(int value) {}",
                "    }",
                "}"));

        PostProcessingOptions options = intendedOptions(
                root, OrchestratorOuterFixture.class.getName(), true, true, true);
        TestDocumentationExtractor extractor = newExtractor(options);

        DefaultTestCase externalOnlyTest = new DefaultTestCase();
        VariableReference strRef = externalOnlyTest.addStatement(new StringPrimitiveStatement(externalOnlyTest, "x"));
        externalOnlyTest.addStatement(new MethodStatement(
                externalOnlyTest,
                new GenericMethod(String.class.getMethod("length"), String.class),
                strRef,
                Collections.emptyList()));

        TestDocumentationResult partialByCut = extractor.extract(externalOnlyTest);
        assertTrue(partialByCut.hasAnyDocumentation());
        assertEquals(Optional.of("Outer CUT contract."), partialByCut.cutClassJavadoc());
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, partialByCut.coverageOutcome());

        DefaultTestCase innerTest = new DefaultTestCase();
        VariableReference outerRef = innerTest.addStatement(new ConstructorStatement(
                innerTest,
                new GenericConstructor(
                        OrchestratorOuterFixture.class.getDeclaredConstructor(),
                        OrchestratorOuterFixture.class),
                Collections.emptyList()));
        VariableReference intRef = innerTest.addStatement(new IntPrimitiveStatement(innerTest, 9));
        innerTest.addStatement(new ConstructorStatement(
                innerTest,
                new GenericConstructor(
                        OrchestratorOuterFixture.Inner.class.getDeclaredConstructor(
                                OrchestratorOuterFixture.class, int.class),
                        OrchestratorOuterFixture.Inner.class),
                Arrays.asList(outerRef, intRef)));

        TestDocumentationResult innerResult = extractor.extract(innerTest);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, innerResult.coverageOutcome());
        StatementDocumentation outerCtor = innerResult.entries().get(0);
        assertEquals(ExtractionReasonCode.IMPLICIT_DEFAULT_CONSTRUCTOR, outerCtor.reasonCode());
        assertTrue(outerCtor.hasDocumentation());
        assertFalse(outerCtor.hasMemberDocumentation());
        StatementDocumentation innerCtor = innerResult.entries().get(1);
        assertEquals("new OrchestratorOuterFixture.Inner(int)", innerCtor.memberSignature());
        assertEquals(ExtractionReasonCode.DOCUMENTED, innerCtor.reasonCode());
        assertTrue(innerCtor.hasMemberDocumentation());
        assertEquals(Optional.of("Outer CUT contract."), innerCtor.documentation().classJavadoc());
        assertEquals(Optional.of("Inner constructor doc."), innerCtor.documentation().memberJavadoc());
    }

    @Test
    void classJavadocDoesNotMaskUnmatchedOrUndocumentedMembersAsFullDocumentation() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "OrchestratorMissingMemberFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Salvaged class doc when member missing. */",
                "public class OrchestratorMissingMemberFixture {",
                "    /** Explicit constructor doc. */",
                "    public OrchestratorMissingMemberFixture() {}",
                "}"));
        writeJavaFile(root, pkg + "OrchestratorImplicitFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Documented class with undocumented method. */",
                "public class OrchestratorImplicitFixture {",
                "    public int undocumented() { return 1; }",
                "}"));
        writeJavaFile(root, pkg + "OrchestratorHappyFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "import java.io.IOException;",
                "/** Class doc only policy check. */",
                "public class OrchestratorHappyFixture {",
                "    /** Constructor doc excluded by policy. */",
                "    public OrchestratorHappyFixture(int initial) {}",
                "}"));

        PostProcessingOptions allEnabled = intendedOptions(
                root, OrchestratorMissingMemberFixture.class.getName(), true, true, true);
        TestDocumentationExtractor extractor = newExtractor(allEnabled);

        DefaultTestCase missingMemberOnlyTest = new DefaultTestCase();
        VariableReference objRef = missingMemberOnlyTest.addStatement(
                new NullStatement(missingMemberOnlyTest, OrchestratorMissingMemberFixture.class));
        missingMemberOnlyTest.addStatement(new MethodStatement(
                missingMemberOnlyTest,
                new GenericMethod(
                        OrchestratorMissingMemberFixture.class.getMethod("missingInSource"),
                        OrchestratorMissingMemberFixture.class),
                objRef,
                Collections.emptyList()));

        TestDocumentationResult missingMemberResult = extractor.extract(missingMemberOnlyTest);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, missingMemberResult.coverageOutcome());
        assertEquals(ExtractionReasonCode.MEMBER_NOT_FOUND, missingMemberResult.entries().get(0).reasonCode());
        assertTrue(missingMemberResult.entries().get(0).hasDocumentation());
        assertFalse(missingMemberResult.entries().get(0).hasMemberDocumentation());

        DefaultTestCase classDocOnlyMethodTest = new DefaultTestCase();
        VariableReference impRef = classDocOnlyMethodTest.addStatement(
                new NullStatement(classDocOnlyMethodTest, OrchestratorImplicitFixture.class));
        classDocOnlyMethodTest.addStatement(new MethodStatement(
                classDocOnlyMethodTest,
                new GenericMethod(
                        OrchestratorImplicitFixture.class.getMethod("undocumented"),
                        OrchestratorImplicitFixture.class),
                impRef,
                Collections.emptyList()));

        TestDocumentationResult classDocOnlyResult = extractor.extract(classDocOnlyMethodTest);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, classDocOnlyResult.coverageOutcome());
        assertEquals(ExtractionReasonCode.CLASS_JAVADOC_ONLY, classDocOnlyResult.entries().get(0).reasonCode());
        assertTrue(classDocOnlyResult.entries().get(0).hasDocumentation());
        assertFalse(classDocOnlyResult.entries().get(0).hasMemberDocumentation());

        PostProcessingOptions classOnlyPolicy = intendedOptions(
                root, OrchestratorHappyFixture.class.getName(), true, false, false);
        TestDocumentationExtractor classOnlyExtractor = newExtractor(classOnlyPolicy);
        DefaultTestCase policyExcludedMemberTest = new DefaultTestCase();
        VariableReference intRef = policyExcludedMemberTest.addStatement(
                new IntPrimitiveStatement(policyExcludedMemberTest, 1));
        policyExcludedMemberTest.addStatement(new ConstructorStatement(
                policyExcludedMemberTest,
                new GenericConstructor(
                        OrchestratorHappyFixture.class.getDeclaredConstructor(int.class),
                        OrchestratorHappyFixture.class),
                Collections.singletonList(intRef)));

        TestDocumentationResult policyResult = classOnlyExtractor.extract(policyExcludedMemberTest);
        assertEquals(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION, policyResult.coverageOutcome());
        assertEquals(ExtractionReasonCode.CLASS_JAVADOC_ONLY, policyResult.entries().get(0).reasonCode());
        assertTrue(policyResult.entries().get(0).hasDocumentation());
        assertFalse(policyResult.entries().get(0).hasMemberDocumentation());
        assertTrue(policyResult.entries().get(0).detail().contains("excluded by evidence policy"));
    }

    private PostProcessingOptions intendedOptions(Path sourceRoot,
                                                  String targetClass,
                                                  boolean includeClassJavadoc,
                                                  boolean includeMethodJavadoc,
                                                  boolean includeMethodComments) {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = includeClassJavadoc;
        Properties.INCLUDE_METHOD_JAVADOC = includeMethodJavadoc;
        Properties.INCLUDE_METHOD_COMMENTS = includeMethodComments;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_SOURCE_ROOTS = sourceRoot.toString();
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

class OrchestratorHappyFixture {
    public OrchestratorHappyFixture(int initial) {
    }

    public String join(String prefix, String... labels) throws IOException {
        return prefix;
    }
}

class OrchestratorImplicitFixture {
    public int undocumented() {
        return 1;
    }
}

class OrchestratorUndocumentedFixture {
    public OrchestratorUndocumentedFixture() {
    }

    public int plain() {
        return 2;
    }
}

class OrchestratorNoSourceFixture {
    public OrchestratorNoSourceFixture() {
    }
}

class OrchestratorBrokenSyntaxFixture {
    public OrchestratorBrokenSyntaxFixture() {
    }
}

class OrchestratorWrongTypeFixture {
    public OrchestratorWrongTypeFixture() {
    }
}

class OrchestratorMissingMemberFixture {
    public OrchestratorMissingMemberFixture() {
    }

    public int missingInSource() {
        return 0;
    }
}

class OrchestratorAmbiguousFixture {
    public OrchestratorAmbiguousFixture() {
    }

    public void accept(java.util.Date value) {
    }
}

class OrchestratorOversizedFixture {
    public OrchestratorOversizedFixture() {
    }
}

class OrchestratorOuterFixture {
    public OrchestratorOuterFixture() {
    }

    public class Inner {
        public Inner(int value) {
        }
    }
}
