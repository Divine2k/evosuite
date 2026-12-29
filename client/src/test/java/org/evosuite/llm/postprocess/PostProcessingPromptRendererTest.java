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
package org.evosuite.llm.postprocess;

import org.evosuite.Properties;
import org.evosuite.assertion.NullAssertion;
import org.evosuite.llm.postprocess.JavaSourceDocumentationExtractor.MemberDocumentation;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.DocumentationCoverageOutcome;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.ExtractionReasonCode;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.MemberKind;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.StatementDocumentation;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.TestDocumentationResult;
import org.evosuite.llm.prompt.PromptResult;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.execution.ExecutionResult;
import org.evosuite.testcase.execution.Scope;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.numeric.IntPrimitiveStatement;
import org.evosuite.utils.generic.GenericMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostProcessingPromptRendererTest {

    private boolean originalAssertions;
    private boolean originalTestNames;
    private boolean originalVariableNames;
    private boolean originalComments;
    private boolean originalSectionBreaks;
    private Properties.OracleMode originalOracleMode;
    private boolean originalIncludeClassJavadoc;
    private boolean originalIncludeMethodJavadoc;
    private boolean originalIncludeMethodComments;
    private boolean originalIncludeRuntimeEvidence;
    private boolean originalExceptionOracleEnabled;
    private int originalMaxDocumentationChars;
    private String originalTargetClass;

    @BeforeEach
    void saveProperties() {
        originalAssertions = Properties.LLM_POSTPROCESSING_ASSERTIONS;
        originalTestNames = Properties.LLM_POSTPROCESSING_TEST_NAMES;
        originalVariableNames = Properties.LLM_POSTPROCESSING_VARIABLE_NAMES;
        originalComments = Properties.LLM_POSTPROCESSING_COMMENTS;
        originalSectionBreaks = Properties.LLM_POSTPROCESSING_SECTION_BREAKS;
        originalOracleMode = Properties.ORACLE_MODE;
        originalIncludeClassJavadoc = Properties.INCLUDE_CLASS_JAVADOC;
        originalIncludeMethodJavadoc = Properties.INCLUDE_METHOD_JAVADOC;
        originalIncludeMethodComments = Properties.INCLUDE_METHOD_COMMENTS;
        originalIncludeRuntimeEvidence = Properties.INCLUDE_RUNTIME_EVIDENCE;
        originalExceptionOracleEnabled = Properties.EXCEPTION_ORACLE_ENABLED;
        originalMaxDocumentationChars = Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS;
        originalTargetClass = Properties.TARGET_CLASS;
    }

    @AfterEach
    void restoreProperties() {
        Properties.LLM_POSTPROCESSING_ASSERTIONS = originalAssertions;
        Properties.LLM_POSTPROCESSING_TEST_NAMES = originalTestNames;
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = originalVariableNames;
        Properties.LLM_POSTPROCESSING_COMMENTS = originalComments;
        Properties.LLM_POSTPROCESSING_SECTION_BREAKS = originalSectionBreaks;
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.INCLUDE_CLASS_JAVADOC = originalIncludeClassJavadoc;
        Properties.INCLUDE_METHOD_JAVADOC = originalIncludeMethodJavadoc;
        Properties.INCLUDE_METHOD_COMMENTS = originalIncludeMethodComments;
        Properties.INCLUDE_RUNTIME_EVIDENCE = originalIncludeRuntimeEvidence;
        Properties.EXCEPTION_ORACLE_ENABLED = originalExceptionOracleEnabled;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = originalMaxDocumentationChars;
        Properties.TARGET_CLASS = originalTargetClass;
    }

    @Test
    void build_responseShapeContainsOnlyEnabledEditCategories() {
        Properties.LLM_POSTPROCESSING_TEST_NAMES = true;
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = false;
        Properties.LLM_POSTPROCESSING_COMMENTS = false;
        Properties.LLM_POSTPROCESSING_SECTION_BREAKS = false;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));

        PromptResult prompt = productionPrompt(test, true);
        String userPrompt = prompt.getMessages().get(1).getContent();

        assertTrue(userPrompt.contains("\"schemaVersion\":2"));
        assertTrue(userPrompt.contains("Prompt version: postprocessing-production-v2"));
        assertTrue(userPrompt.contains("\"assertionDecision\""));
        assertTrue(userPrompt.contains("NO_SAFE_ORACLE"));
        assertTrue(userPrompt.contains("\"testName\""));
        assertTrue(userPrompt.contains("\"assertions\""));
        assertTrue(userPrompt.contains("Observations:"));
        assertTrue(userPrompt.contains("EvoSuite-observed candidate facts:"));
        assertTrue(userPrompt.contains("Candidate facts with candidateId are validated EvoSuite assertions"));
        assertTrue(userPrompt.contains("Return up to "
                + Properties.LLM_POSTPROCESSING_MAX_ASSERTIONS_PER_TEST + " grounded assertions"));
        assertTrue(userPrompt.contains("normally return at least one"));
        assertTrue(userPrompt.contains("whether selected candidates or novel assertions"));
        assertTrue(userPrompt.contains("provenance=INPUT"));
        assertTrue(userPrompt.contains("do not assert them directly"));
        assertTrue(userPrompt.contains("complete=false are truncated"));
        assertTrue(userPrompt.contains("Callable members:"));
        assertTrue(userPrompt.contains("purity allowlist"));
        assertTrue(userPrompt.contains("if it says none, do not call instance methods"));
        assertFalse(userPrompt.contains("Propose names for every nameable vN"));
        assertFalse(userPrompt.contains("current rendered name is generic, type-only, or numeric-suffixed"));
        assertTrue(userPrompt.contains("canonical Java expression dialect"));
        assertTrue(userPrompt.contains("Floating-point EQUALS assertions require"));
        assertTrue(userPrompt.contains("Array EQUALS assertions require compatible one-dimensional array operands"));
        assertTrue(userPrompt.contains("preserve Java quoting and escaping"));
        assertTrue(userPrompt.contains("Use CONTAINS, SIZE_EQUALS, MAP_CONTAINS_KEY, or IS_EMPTY only when"));
        assertTrue(userPrompt.contains("\"kind\":\"TRUE\",\"actual\":\"optionalExpression\",\"intent\":\"REGRESSION\""));
        assertFalse(userPrompt.contains("MISSING_DOCUMENTATION"));
        assertFalse(userPrompt.contains("\"kind\":\"TRUE\",\"actual\":\"optionalExpression\",\"expected\""));
        assertFalse(userPrompt.contains("Collection size:"));
        assertTrue(userPrompt.contains("do not emit placement or afterStatementId for assertions"));
        assertFalse(userPrompt.contains("\"variableNames\""));
        assertFalse(userPrompt.contains("\"comments\""));
        assertFalse(userPrompt.contains("\"sectionBreaksAfter\""));
    }

    @Test
    void build_omitsAssertionsWhenDisabledForThisTest() {
        Properties.LLM_POSTPROCESSING_TEST_NAMES = true;
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = false;
        Properties.LLM_POSTPROCESSING_COMMENTS = false;
        Properties.LLM_POSTPROCESSING_SECTION_BREAKS = false;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));

        PromptResult prompt = productionPrompt(test, false);
        String userPrompt = prompt.getMessages().get(1).getContent();

        assertTrue(userPrompt.contains("\"schemaVersion\":2"));
        assertTrue(userPrompt.contains("\"testName\""));
        assertTrue(userPrompt.contains("Assertions are disabled for this test"));
        assertFalse(userPrompt.contains("\"assertions\""));
        assertFalse(userPrompt.contains("Assertion kind must be one of"));
        assertFalse(userPrompt.contains("Candidate facts with candidateId are validated EvoSuite assertions"));
        assertFalse(userPrompt.contains("purity allowlist"));
    }

    @Test
    void build_includesCommentQualityGuidanceWhenCommentsAreEnabled() {
        Properties.LLM_POSTPROCESSING_TEST_NAMES = false;
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = false;
        Properties.LLM_POSTPROCESSING_COMMENTS = true;
        Properties.LLM_POSTPROCESSING_SECTION_BREAKS = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = false;
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));

        PromptResult prompt = productionPrompt(test, false);
        String userPrompt = prompt.getMessages().get(1).getContent();

        assertTrue(userPrompt.contains("\"comments\""));
        assertTrue(userPrompt.contains("\"sectionBreaksAfter\""));
        assertTrue(userPrompt.contains("Add comments only when they clarify test intent"));
        assertTrue(userPrompt.contains("non-obvious setup"));
        assertTrue(userPrompt.contains("Do not comment obvious constructor calls"));
        assertTrue(userPrompt.contains("Prefer no comment over a redundant comment"));
        assertTrue(userPrompt.contains("Use at most one comment per logical phase"));
        assertTrue(userPrompt.contains("sectionBreaksAfter for visual grouping without prose"));
        assertTrue(userPrompt.contains("Add sectionBreaksAfter only between logical phases"));
        assertTrue(userPrompt.contains("setup, action, and verification"));
        assertTrue(userPrompt.contains("only when it would noticeably improve readability"));
        assertTrue(userPrompt.contains("if unsure, omit it"));
        assertTrue(userPrompt.contains("Prefer section breaks over comments when visual grouping is enough"));
        assertTrue(userPrompt.contains("Do not add section breaks after every statement"));
        assertTrue(userPrompt.contains("Do not add a trailing section break"));
        assertTrue(userPrompt.contains("Omit sectionBreaksAfter for very short tests"));
    }

    @Test
    void productionBuildUsesFrozenProtocol() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        String prompt = PostProcessingPromptRenderer.build(
                OracleContext.from(test, null, Collections.emptyList(), options),
                true, options).getMessages().get(1).getContent();

        assertTrue(prompt.contains("Prompt version: postprocessing-production-v2"));
        assertTrue(prompt.contains("\"schemaVersion\":2"));
    }

    @Test
    void productionRendererMatchesTheGoldenPromptHash() {
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.LLM_POSTPROCESSING_TEST_NAMES = true;
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = true;
        Properties.LLM_POSTPROCESSING_COMMENTS = true;
        Properties.LLM_POSTPROCESSING_SECTION_BREAKS = true;
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        String prompt = PostProcessingPromptRenderer.build(
                OracleContext.from(test, null,
                        Collections.emptyList(), options),
                true, options).getMessages().get(1).getContent();

        assertEquals("a35a8be80cbe909d037b619e4c0569728d2a18629aa4d64098062766db4e46a7",
                sha256(prompt));
    }

    @Test
    void intendedMode_omitsRuntimeEvidenceAndIncludesDocumentationByDefault() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.TARGET_CLASS = "org.example.Calculator";

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(options);

        String userPrompt = PostProcessingPromptRenderer.build(context, true, options)
                .getMessages().get(1).getContent();

        assertTrue(userPrompt.contains("Generated test statements:\n"));
        assertTrue(userPrompt.contains("s0 v0 : java.lang.Object |"), userPrompt);
        assertFalse(userPrompt.contains("runtime=java.lang.String"));
        assertFalse(userPrompt.contains("Exceptions:\n"));
        assertFalse(userPrompt.contains("EvoSuite-observed candidate facts:\n"));
        assertFalse(userPrompt.contains("Observations:\n"));
        assertFalse(userPrompt.contains("Context-valid candidate selection:"));
        assertTrue(userPrompt.contains("Documentation:\n"));
        assertTrue(userPrompt.contains("Class org.example.Calculator:"));
        assertTrue(userPrompt.contains("classJavadoc: Performs arithmetic operations."));
        assertTrue(userPrompt.contains("s0 [org.example.Calculator] Calculator.compute(int)->Object"));
        assertTrue(userPrompt.contains("memberJavadoc: Computes the documented result."));
        assertTrue(userPrompt.contains("attachedComments:\n    - Assumes positive input"));
        assertTrue(userPrompt.contains("bodyComments:\n    - Saturates on overflow"));
        assertTrue(userPrompt.contains("s1 [org.example.Helper] Helper.tag()->String"));
        assertTrue(userPrompt.contains("documentation: none (reason=SOURCE_NOT_FOUND)"));
        assertTrue(userPrompt.contains("Callable members:\n"));
        assertEquals(1, countOccurrences(userPrompt, "Performs arithmetic operations."));
    }

    @Test
    void intendedMode_includesRuntimeEvidenceWhenToggleIsEnabled() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.TARGET_CLASS = "org.example.Calculator";

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(options);

        String userPrompt = PostProcessingPromptRenderer.build(context, true, options)
                .getMessages().get(1).getContent();

        assertTrue(userPrompt.contains("s0 v0 : java.lang.Object runtime=java.lang.String |"), userPrompt);
        assertTrue(userPrompt.contains("Exceptions:\n"));
        assertTrue(userPrompt.contains("java.lang.IllegalStateException"));
        assertTrue(userPrompt.contains("EvoSuite-observed candidate facts:\n"));
        assertTrue(userPrompt.contains("Observations:\n"));
        assertTrue(userPrompt.contains("Context-valid candidate selection:"));
        assertTrue(userPrompt.contains("Documentation:\n"));
        assertTrue(userPrompt.contains("Computes the documented result."));
        assertTrue(userPrompt.contains("Callable members:\n"));
    }

    @Test
    void intendedMode_respectsDocumentationEvidenceToggles() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = false;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = false;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = "org.example.Calculator";

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(options);

        String documentation = PostProcessingPromptRenderer.documentationText(context, options);

        assertFalse(documentation.contains("Performs arithmetic operations."));
        assertTrue(documentation.contains("memberJavadoc: Computes the documented result."));
        assertFalse(documentation.contains("Assumes positive input"));
        assertFalse(documentation.contains("Saturates on overflow"));
    }

    @Test
    void intendedMode_rewritesPromptRulesAndGatesObservationRulesWhenRuntimeEvidenceDisabled() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = true;
        Properties.TARGET_CLASS = "org.example.Calculator";

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(options);
        PromptResult prompt = PostProcessingPromptRenderer.build(context, true, options);
        String systemPrompt = prompt.getMessages().get(0).getContent();
        String userPrompt = prompt.getMessages().get(1).getContent();

        assertTrue(systemPrompt.contains("documented intended behavior"));
        assertFalse(systemPrompt.contains("preserve the existing runtime values and control flow"));

        assertTrue(userPrompt.contains("\"intent\":\"INTENDED\""));
        assertFalse(userPrompt.contains("\"intent\":\"REGRESSION\""));
        assertTrue(userPrompt.contains("using constructor arguments, method-call receivers/arguments, and later use sites."));
        assertFalse(userPrompt.contains("receivers/arguments, observations, and later use sites."));
        assertTrue(userPrompt.contains("Derive expected return values and post-call object/collection state from the Documentation section"));
        assertTrue(userPrompt.contains("return assertions as [] with assertionDecision NO_SAFE_ORACLE instead of guessing."));
        assertTrue(userPrompt.contains("Assertion intent is optional and defaults to INTENDED."));
        assertTrue(userPrompt.contains("literal one-dimensional arrays."));
        assertTrue(userPrompt.contains("choose noAssertionReason from NO_LEGAL_CALLABLE, THROWING_TEST, ONLY_SETUP_VALUES, MISSING_DOCUMENTATION, OTHER."));

        assertFalse(userPrompt.contains("do not infer specification-expected behavior"));
        assertFalse(userPrompt.contains("Observations with provenance INPUT"));
        assertFalse(userPrompt.contains("Candidate facts with candidateId"));
        assertFalse(userPrompt.contains("Observations with complete=false"));
        assertFalse(userPrompt.contains("observed-literal one-dimensional arrays"));
        assertFalse(userPrompt.contains("NO_STABLE_OBSERVATION"));
        assertFalse(userPrompt.contains("CANDIDATE_REDUNDANCY"));
        assertFalse(userPrompt.contains("TRUNCATED_OBSERVATION"));
    }

    @Test
    void intendedMode_prioritizesDocumentationOverRuntimeEvidenceWhenToggleIsEnabled() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = true;
        Properties.TARGET_CLASS = "org.example.Calculator";

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(options);
        PromptResult prompt = PostProcessingPromptRenderer.build(context, true, options);
        String systemPrompt = prompt.getMessages().get(0).getContent();
        String userPrompt = prompt.getMessages().get(1).getContent();

        assertTrue(systemPrompt.contains("documented intended behavior"));
        assertTrue(userPrompt.contains("\"intent\":\"INTENDED\""));
        assertFalse(userPrompt.contains("\"intent\":\"REGRESSION\""));
        assertTrue(userPrompt.contains("receivers/arguments, observations, and later use sites."));
        assertTrue(userPrompt.contains("Observations with provenance INPUT"));
        assertTrue(userPrompt.contains("Candidate facts with candidateId"));
        assertTrue(userPrompt.contains("Derive expected return values and post-call object/collection state from the Documentation section"));
        assertTrue(userPrompt.contains("Treat the Documentation section as the source of truth for intended behavior"));
        assertTrue(userPrompt.contains("Assertion intent is optional and defaults to INTENDED."));
        assertTrue(userPrompt.contains("choose noAssertionReason from NO_STABLE_OBSERVATION, NO_LEGAL_CALLABLE, THROWING_TEST, CANDIDATE_REDUNDANCY, ONLY_SETUP_VALUES, TRUNCATED_OBSERVATION, MISSING_DOCUMENTATION, OTHER."));
        assertFalse(userPrompt.contains("do not infer specification-expected behavior"));
    }

    @Test
    void intendedMode_exceptionOracleEnabledIncludesTwoStepSchemaJava8GuardsAndLastResortGuidance() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.TARGET_CLASS = "org.example.Calculator";

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(options);
        String userPrompt = PostProcessingPromptRenderer.build(context, true, options)
                .getMessages().get(1).getContent();

        int expectedOutcomeIndex = userPrompt.indexOf("\"expectedOutcome\":\"NORMAL_or_THROWS_or_UNKNOWN\"");
        int decisionIndex = userPrompt.indexOf("\"assertionDecision\":\"PROPOSED_or_NO_SAFE_ORACLE\"");
        int assertionsIndex = userPrompt.indexOf("\"assertions\":[");
        assertTrue(expectedOutcomeIndex > 0);
        assertTrue(expectedOutcomeIndex < decisionIndex);
        assertTrue(decisionIndex < assertionsIndex);

        assertTrue(userPrompt.contains("EXPECT_EXCEPTION: assertionId, kind, statementId, exceptionType, optional expectedMessage; never expected, actual, or delta."));
        assertTrue(userPrompt.contains("Example EXPECT_EXCEPTION: {\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s1\",\"exceptionType\":\"java.lang.IllegalArgumentException\""));
        assertTrue(userPrompt.contains("GREATER_EQUALS, LESS_EQUALS, EXPECT_EXCEPTION."));
        assertTrue(userPrompt.contains("Step 1 (expectedOutcome):"));
        assertTrue(userPrompt.contains("Step 2 (assertions):"));
        assertTrue(userPrompt.contains("NEVER emit JUnit assertion code or Java exception handling syntax such as assertThrows"));
        assertTrue(userPrompt.contains("JUnit-version-independent try/fail/catch code automatically."));
        assertTrue(userPrompt.contains("Java 8 or project classpath"));
        assertTrue(userPrompt.contains("strictly Java 8 compatible"));
        assertTrue(userPrompt.contains("strictly as a last resort"));
        assertTrue(userPrompt.contains("keep expectedOutcome as NORMAL or THROWS when the outcome is known"));
        assertFalse(userPrompt.contains("set expectedOutcome to UNKNOWN"));
        assertTrue(userPrompt.contains("Value/state assertions are attached after the final test statement, while EXPECT_EXCEPTION wraps its target call statementId sN"));
        assertTrue(userPrompt.contains("choose noAssertionReason from NO_LEGAL_CALLABLE, ONLY_SETUP_VALUES, MISSING_DOCUMENTATION, OTHER."));
        assertFalse(userPrompt.contains("THROWING_TEST"));
        assertFalse(userPrompt.contains("- Assertions are attached after the final test statement;"));
        assertFalse(userPrompt.contains("Exceptions:\n"));
        assertFalse(userPrompt.contains("Observations:\n"));
    }

    @Test
    void intendedMode_exceptionOracleEnabledWithRuntimeEvidencePrioritizesDocumentationOverExceptions()
            throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.TARGET_CLASS = "org.example.Calculator";

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(options);
        String userPrompt = PostProcessingPromptRenderer.build(context, true, options)
                .getMessages().get(1).getContent();

        assertTrue(userPrompt.contains("Exceptions:\n"));
        assertTrue(userPrompt.contains("runtime observations, Exceptions, and candidate facts may reflect bugs in the current implementation"));
        assertTrue(userPrompt.contains("choose noAssertionReason from NO_STABLE_OBSERVATION, NO_LEGAL_CALLABLE, CANDIDATE_REDUNDANCY, ONLY_SETUP_VALUES, TRUNCATED_OBSERVATION, MISSING_DOCUMENTATION, OTHER."));
        assertFalse(userPrompt.contains("THROWING_TEST"));
    }

    @Test
    void intendedMode_exceptionOracleDisabledAndRegressionModeKeepPromptUnchanged() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = false;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.TARGET_CLASS = "org.example.Calculator";

        PostProcessingOptions valueOnlyOptions = PostProcessingOptions.fromProperties();
        OracleContext valueOnlyContext = buildIntendedOracleContext(valueOnlyOptions);
        String valueOnlyPrompt = PostProcessingPromptRenderer.build(valueOnlyContext, true, valueOnlyOptions)
                .getMessages().get(1).getContent();

        assertFalse(valueOnlyPrompt.contains("expectedOutcome"));
        assertFalse(valueOnlyPrompt.contains("EXPECT_EXCEPTION"));
        assertTrue(valueOnlyPrompt.contains("THROWING_TEST"));
        assertTrue(valueOnlyPrompt.contains("- Assertions are attached after the final test statement;"));

        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        Properties.EXCEPTION_ORACLE_ENABLED = false;
        PostProcessingOptions regressionOffOptions = PostProcessingOptions.fromProperties();
        OracleContext regressionOffContext = buildIntendedOracleContext(regressionOffOptions);
        String regressionOffPrompt = PostProcessingPromptRenderer.build(
                regressionOffContext, true, regressionOffOptions).getMessages().get(1).getContent();

        Properties.EXCEPTION_ORACLE_ENABLED = true;
        PostProcessingOptions regressionOnOptions = PostProcessingOptions.fromProperties();
        OracleContext regressionOnContext = buildIntendedOracleContext(regressionOnOptions);
        String regressionOnPrompt = PostProcessingPromptRenderer.build(
                regressionOnContext, true, regressionOnOptions).getMessages().get(1).getContent();

        assertEquals(regressionOffPrompt, regressionOnPrompt);
        assertFalse(regressionOnPrompt.contains("expectedOutcome"));
        assertFalse(regressionOnPrompt.contains("EXPECT_EXCEPTION"));
    }

    @Test
    void intendedMode_exceptionOracleEnabledOmitsExpectedOutcomeWhenAssertionsDisabled() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.TARGET_CLASS = "org.example.Calculator";

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(options);
        String userPrompt = PostProcessingPromptRenderer.build(context, false, options)
                .getMessages().get(1).getContent();

        assertFalse(userPrompt.contains("expectedOutcome"));
        assertFalse(userPrompt.contains("EXPECT_EXCEPTION"));
        assertTrue(userPrompt.contains("Assertions are disabled for this test; omit the assertions field."));
    }

    @Test
    void documentationText_doesNotTruncateWhenWithinLimitOrUnlimited() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = "org.example.Calculator";

        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = 0;
        PostProcessingOptions unlimitedOptions = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(unlimitedOptions);
        String unlimited = PostProcessingPromptRenderer.documentationText(context, unlimitedOptions);
        assertFalse(unlimited.contains(LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER));

        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = unlimited.length();
        PostProcessingOptions exactOptions = PostProcessingOptions.fromProperties();
        String exact = PostProcessingPromptRenderer.documentationText(context, exactOptions);
        assertEquals(unlimited, exact);
        assertFalse(exact.contains(LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER));
    }

    @Test
    void documentationText_keepsMemberJavadocAheadOfOversizedClassJavadocAndComments() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = "org.example.Calculator";

        String longClassDoc = repeatText("Detailed class specification sentence. ", 40);
        String attachedComment = "Attached comment explaining an edge case.";
        String bodyComment = repeatText("Body comment detail. ", 20);
        MemberDocumentation memberDocs = new MemberDocumentation(
                longClassDoc,
                "Returns the sum of both non-negative operands.",
                Collections.singletonList(attachedComment),
                Collections.singletonList(bodyComment));
        StatementDocumentation entry = new StatementDocumentation(
                "s0",
                0,
                "org.example.Calculator",
                MemberKind.METHOD,
                "Calculator.compute(int)->Object",
                ExtractionReasonCode.DOCUMENTED,
                memberDocs,
                null,
                "");
        TestDocumentationResult documentation = new TestDocumentationResult(
                "org.example.Calculator",
                longClassDoc,
                ExtractionReasonCode.DOCUMENTED,
                "",
                Collections.singletonList(entry),
                DocumentationCoverageOutcome.FULL_DOCUMENTATION);

        int cap = 320;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = cap;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildContextWithDocumentation(documentation, options);

        String rendered = PostProcessingPromptRenderer.documentationText(context, options);

        assertTrue(rendered.length() <= cap, "length=" + rendered.length());
        assertTrue(rendered.endsWith(LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER + "\n"), rendered);
        assertTrue(rendered.contains("memberJavadoc: Returns the sum of both non-negative operands."), rendered);
        assertTrue(rendered.contains("Class org.example.Calculator:\n  classJavadoc: Detailed class"), rendered);
        assertFalse(rendered.contains(attachedComment), rendered);
        assertFalse(rendered.contains("bodyComments:"), rendered);
    }

    @Test
    void documentationText_dropsBodyCommentsBeforeAttachedCommentsWhenClassAndMemberFit() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = "org.example.Calculator";

        String attachedComment = "Important precondition comment.";
        String longBodyComment = repeatText("Verbose internal body note. ", 25);
        MemberDocumentation memberDocs = new MemberDocumentation(
                "Short class doc.",
                "Short member doc.",
                Collections.singletonList(attachedComment),
                Collections.singletonList(longBodyComment));
        StatementDocumentation entry = new StatementDocumentation(
                "s0",
                0,
                "org.example.Calculator",
                MemberKind.METHOD,
                "Calculator.compute(int)->Object",
                ExtractionReasonCode.DOCUMENTED,
                memberDocs,
                null,
                "");
        TestDocumentationResult documentation = new TestDocumentationResult(
                "org.example.Calculator",
                "Short class doc.",
                ExtractionReasonCode.DOCUMENTED,
                "",
                Collections.singletonList(entry),
                DocumentationCoverageOutcome.FULL_DOCUMENTATION);

        int cap = 260;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = cap;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildContextWithDocumentation(documentation, options);

        String rendered = PostProcessingPromptRenderer.documentationText(context, options);

        assertTrue(rendered.length() <= cap, "length=" + rendered.length());
        assertTrue(rendered.endsWith(LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER + "\n"), rendered);
        assertTrue(rendered.contains("classJavadoc: Short class doc."), rendered);
        assertTrue(rendered.contains("memberJavadoc: Short member doc."), rendered);
        assertTrue(rendered.contains("attachedComments:\n    - " + attachedComment), rendered);
        assertFalse(rendered.contains("bodyComments:"), rendered);
    }

    @Test
    void documentationText_sharesMemberJavadocBudgetAcrossMultipleCutCallsAndOmitsDanglingClassRef()
            throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = "org.example.Calculator";

        String longClassDoc = repeatText("Class overview text. ", 30);
        String longFirstMethodDoc = repeatText("First method contract clause. ", 25);
        MemberDocumentation firstDocs = new MemberDocumentation(
                longClassDoc,
                longFirstMethodDoc,
                Collections.emptyList(),
                Collections.emptyList());
        MemberDocumentation secondDocs = new MemberDocumentation(
                longClassDoc,
                "Second method returns zero.",
                Collections.emptyList(),
                Collections.emptyList());
        MemberDocumentation classOnlyDocs = new MemberDocumentation(
                longClassDoc,
                null,
                Collections.emptyList(),
                Collections.emptyList());
        StatementDocumentation s0 = new StatementDocumentation(
                "s0",
                0,
                "org.example.Calculator",
                MemberKind.METHOD,
                "Calculator.first()->int",
                ExtractionReasonCode.DOCUMENTED,
                firstDocs,
                null,
                "");
        StatementDocumentation s1 = new StatementDocumentation(
                "s1",
                1,
                "org.example.Calculator",
                MemberKind.METHOD,
                "Calculator.second()->int",
                ExtractionReasonCode.DOCUMENTED,
                secondDocs,
                null,
                "");
        StatementDocumentation s2 = new StatementDocumentation(
                "s2",
                2,
                "org.example.Calculator",
                MemberKind.METHOD,
                "Calculator.third()->int",
                ExtractionReasonCode.CLASS_JAVADOC_ONLY,
                classOnlyDocs,
                null,
                "");
        TestDocumentationResult documentation = new TestDocumentationResult(
                "org.example.Calculator",
                longClassDoc,
                ExtractionReasonCode.DOCUMENTED,
                "",
                Arrays.asList(s0, s1, s2),
                DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION);

        int cap = 300;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = cap;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildContextWithDocumentation(documentation, options);

        String rendered = PostProcessingPromptRenderer.documentationText(context, options);

        assertTrue(rendered.length() <= cap, "length=" + rendered.length());
        assertTrue(rendered.endsWith(LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER + "\n"), rendered);
        assertTrue(rendered.contains("s0 [org.example.Calculator] Calculator.first()->int"), rendered);
        assertTrue(rendered.contains("memberJavadoc: First method contract"), rendered);
        assertTrue(rendered.contains("s1 [org.example.Calculator] Calculator.second()->int"), rendered);
        assertTrue(rendered.contains("memberJavadoc: Second method returns zero."), rendered);
        assertFalse(rendered.contains("Class org.example.Calculator:"), rendered);
        assertFalse(rendered.contains("see classJavadoc for org.example.Calculator"), rendered);
    }

    @Test
    void documentationText_respectsVerySmallCapWithoutThrowing() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = "org.example.Calculator";
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = 12;

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildIntendedOracleContext(options);

        String rendered = PostProcessingPromptRenderer.documentationText(context, options);

        assertEquals(12, rendered.length());
    }

    @Test
    void documentationText_keepsRealCommentsAheadOfMissingDocumentationLines() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = "org.example.Calculator";

        MemberDocumentation commentedDocs = new MemberDocumentation(
                null,
                "Short doc.",
                Collections.singletonList("Preserve rounding."),
                Collections.emptyList());
        StatementDocumentation s0 = new StatementDocumentation(
                "s0",
                0,
                "org.example.Calculator",
                MemberKind.METHOD,
                "Calculator.run()->int",
                ExtractionReasonCode.DOCUMENTED,
                commentedDocs,
                null,
                "");
        StatementDocumentation s1 = new StatementDocumentation(
                "s1",
                1,
                "java.lang.String",
                MemberKind.METHOD,
                "String.trim()->String",
                ExtractionReasonCode.EXTERNAL_CLASS,
                MemberDocumentation.empty(),
                null,
                "External");
        StatementDocumentation s2 = new StatementDocumentation(
                "s2",
                2,
                "java.lang.String",
                MemberKind.METHOD,
                "String.length()->int",
                ExtractionReasonCode.EXTERNAL_CLASS,
                MemberDocumentation.empty(),
                null,
                "External");
        TestDocumentationResult documentation = new TestDocumentationResult(
                "org.example.Calculator",
                null,
                ExtractionReasonCode.NO_DOCUMENTATION,
                "",
                Arrays.asList(s0, s1, s2),
                DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION);

        int cap = 260;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = cap;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildContextWithDocumentation(documentation, options);

        String rendered = PostProcessingPromptRenderer.documentationText(context, options);

        assertTrue(rendered.length() <= cap, "length=" + rendered.length());
        assertTrue(rendered.endsWith(LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER + "\n"), rendered);
        assertTrue(rendered.contains("memberJavadoc: Short doc."), rendered);
        assertTrue(rendered.contains("attachedComments:\n    - Preserve rounding."), rendered);
        assertFalse(rendered.contains("documentation: none (reason=EXTERNAL_CLASS)"), rendered);
    }

    @Test
    void documentationText_keepsShortEarlyMemberJavadocWhenTightBudgetCannotSplitAcrossLongerCall()
            throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = "org.example.Calculator";

        MemberDocumentation shortDocs = new MemberDocumentation(
                null,
                "Short doc",
                Collections.emptyList(),
                Collections.emptyList());
        MemberDocumentation longDocs = new MemberDocumentation(
                null,
                repeatText("Long contract details. ", 15),
                Collections.emptyList(),
                Collections.emptyList());
        StatementDocumentation s0 = new StatementDocumentation(
                "s0",
                0,
                "org.example.Calculator",
                MemberKind.METHOD,
                "Calculator.alpha()->int",
                ExtractionReasonCode.DOCUMENTED,
                shortDocs,
                null,
                "");
        StatementDocumentation s1 = new StatementDocumentation(
                "s1",
                1,
                "org.example.Calculator",
                MemberKind.METHOD,
                "Calculator.omega()->int",
                ExtractionReasonCode.DOCUMENTED,
                longDocs,
                null,
                "");
        TestDocumentationResult documentation = new TestDocumentationResult(
                "org.example.Calculator",
                null,
                ExtractionReasonCode.NO_DOCUMENTATION,
                "",
                Arrays.asList(s0, s1),
                DocumentationCoverageOutcome.FULL_DOCUMENTATION);

        int cap = 128;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = cap;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = buildContextWithDocumentation(documentation, options);

        String rendered = PostProcessingPromptRenderer.documentationText(context, options);

        assertTrue(rendered.length() <= cap, "length=" + rendered.length());
        assertTrue(rendered.endsWith(LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER + "\n"), rendered);
        assertTrue(rendered.contains("s0 [org.example.Calculator] Calculator.alpha()->int"), rendered);
        assertTrue(rendered.contains("memberJavadoc: Short doc"), rendered);
        assertFalse(rendered.contains("Long contract details"), rendered);
    }

    private static OracleContext buildContextWithDocumentation(
            TestDocumentationResult documentation,
            PostProcessingOptions options) throws Exception {
        DefaultTestCase test = new DefaultTestCase();
        MethodStatement statement = new MethodStatement(
                test,
                new GenericMethod(
                        PromptRuntimeTypeFixture.class.getMethod("compute"),
                        PromptRuntimeTypeFixture.class),
                null,
                Collections.emptyList());
        test.addStatement(statement);
        return OracleContext.from(test, null, Collections.emptyList(), documentation, options);
    }

    private static String repeatText(String unit, int count) {
        StringBuilder builder = new StringBuilder(unit.length() * count);
        for (int i = 0; i < count; i++) {
            builder.append(unit);
        }
        return builder.toString();
    }

    private static OracleContext buildIntendedOracleContext(PostProcessingOptions options)
            throws Exception {
        DefaultTestCase test = new DefaultTestCase();
        MethodStatement statement = new MethodStatement(
                test,
                new GenericMethod(
                        PromptRuntimeTypeFixture.class.getMethod("compute"),
                        PromptRuntimeTypeFixture.class),
                null,
                Collections.emptyList());
        test.addStatement(statement);

        ExecutionResult result = new ExecutionResult(test);
        Scope scope = new Scope();
        scope.setObject(statement.getReturnValue(), "buggyRuntimeValue");
        result.setFinalScope(scope);
        result.reportNewThrownException(0, new IllegalStateException("buggy boom"));

        NullAssertion candidate = new NullAssertion();
        candidate.setSource(statement.getReturnValue());
        candidate.setValue(Boolean.FALSE);

        MemberDocumentation memberDocs = new MemberDocumentation(
                "Performs arithmetic operations.",
                "Computes the documented result.",
                Collections.singletonList("Assumes positive input"),
                Collections.singletonList("Saturates on overflow"));
        StatementDocumentation documentedEntry = new StatementDocumentation(
                "s0",
                0,
                "org.example.Calculator",
                MemberKind.METHOD,
                "Calculator.compute(int)->Object",
                ExtractionReasonCode.DOCUMENTED,
                memberDocs,
                null,
                "");
        StatementDocumentation missingEntry = new StatementDocumentation(
                "s1",
                1,
                "org.example.Helper",
                MemberKind.METHOD,
                "Helper.tag()->String",
                ExtractionReasonCode.SOURCE_NOT_FOUND,
                MemberDocumentation.empty(),
                null,
                "Source unavailable");
        TestDocumentationResult documentation = new TestDocumentationResult(
                "org.example.Calculator",
                "Performs arithmetic operations.",
                ExtractionReasonCode.DOCUMENTED,
                "",
                Arrays.asList(documentedEntry, missingEntry),
                DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION);

        return OracleContext.from(test, result, Collections.singletonList(candidate),
                documentation, options);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte valueByte : digest) {
                result.append(String.format("%02x", valueByte & 0xff));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static PromptResult productionPrompt(DefaultTestCase test, boolean assertionsEnabled) {
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext context = OracleContext.from(test, null,
                Collections.emptyList(), options);
        return PostProcessingPromptRenderer.build(context, assertionsEnabled, options);
    }

    public static final class PromptRuntimeTypeFixture {
        public static Object compute() {
            return "buggyRuntimeValue";
        }
    }
}
