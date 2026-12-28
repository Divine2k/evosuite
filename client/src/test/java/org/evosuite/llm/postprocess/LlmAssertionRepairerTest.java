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
import org.evosuite.llm.LlmMessage;
import org.evosuite.llm.postprocess.JavaSourceDocumentationExtractor.MemberDocumentation;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.DocumentationCoverageOutcome;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.ExtractionReasonCode;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.MemberKind;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.StatementDocumentation;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.TestDocumentationResult;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.execution.ExecutionResult;
import org.evosuite.testcase.execution.Scope;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.numeric.IntPrimitiveStatement;
import org.evosuite.utils.generic.GenericMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmAssertionRepairerTest {

    private Properties.OracleMode originalOracleMode;
    private boolean originalIncludeClassJavadoc;
    private boolean originalIncludeMethodJavadoc;
    private boolean originalIncludeMethodComments;
    private boolean originalIncludeRuntimeEvidence;
    private int originalMaxDocumentationChars;

    @BeforeEach
    void saveProperties() {
        originalOracleMode = Properties.ORACLE_MODE;
        originalIncludeClassJavadoc = Properties.INCLUDE_CLASS_JAVADOC;
        originalIncludeMethodJavadoc = Properties.INCLUDE_METHOD_JAVADOC;
        originalIncludeMethodComments = Properties.INCLUDE_METHOD_COMMENTS;
        originalIncludeRuntimeEvidence = Properties.INCLUDE_RUNTIME_EVIDENCE;
        originalMaxDocumentationChars = Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS;
    }

    @AfterEach
    void restoreProperties() {
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.INCLUDE_CLASS_JAVADOC = originalIncludeClassJavadoc;
        Properties.INCLUDE_METHOD_JAVADOC = originalIncludeMethodJavadoc;
        Properties.INCLUDE_METHOD_COMMENTS = originalIncludeMethodComments;
        Properties.INCLUDE_RUNTIME_EVIDENCE = originalIncludeRuntimeEvidence;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = originalMaxDocumentationChars;
    }

    @Test
    void stabilityFailuresAreNotRepairableAndObservedFailuresKeepExactDiagnostic() {
        String raw = "{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"TRUE\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(raw, booleanContext());
        LlmPostProcessingResponse accepted = new LlmPostProcessingResponse();

        List<LlmPostProcessingParseResult.Diagnostic> stability = Collections.singletonList(
                new LlmPostProcessingParseResult.Diagnostic(
                        LlmPostProcessingParseResult.DiagnosticCode.STABILITY_EXECUTION,
                        "assertions[a0]", "second execution changed the result"));
        assertTrue(LlmAssertionRepairer.collectRepairableRejectedAssertions(
                parsed, accepted, stability).isEmpty());

        List<LlmPostProcessingParseResult.Diagnostic> observed = Collections.singletonList(
                new LlmPostProcessingParseResult.Diagnostic(
                        LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                        "assertions[a0]", "expected true but observed false"));
        List<LlmAssertionRepairer.RejectedAssertion> repairable =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(
                        parsed, accepted, observed);
        assertEquals(1, repairable.size());
        assertTrue(repairable.get(0).getDiagnostics().get(0).contains("expected true but observed false"));
    }

    @Test
    void fencedInitialResponseStillProducesRepairCandidates() {
        String raw = "```json\n{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"UNKNOWN\",\"actual\":\"v0\"}]}\n```";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(raw, booleanContext());

        List<LlmAssertionRepairer.RejectedAssertion> repairable =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(parsed,
                        new LlmPostProcessingResponse(), Collections.emptyList());

        assertEquals(1, repairable.size());
    }

    @Test
    void repairCorrelationUsesOriginalAssertionIndexWhenEarlierEntryHasNoId() {
        String raw = "{\"schemaVersion\":2,\"assertions\":["
                + "{\"kind\":\"TRUE\",\"actual\":\"v0\"},"
                + "{\"assertionId\":\"a1\",\"kind\":\"UNKNOWN\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(raw, booleanContext());

        List<LlmAssertionRepairer.RejectedAssertion> repairable =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(
                        parsed, new LlmPostProcessingResponse(),
                        Collections.<LlmPostProcessingParseResult.Diagnostic>emptyList());

        assertEquals(1, repairable.size());
        assertEquals("a1", repairable.get(0).getAssertionId());
    }

    @Test
    void snippetHarnessCompilationFailuresAreNotSentBackForAssertionRepair() {
        String raw = "{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"TRUE\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(raw, booleanContext());
        List<LlmPostProcessingParseResult.Diagnostic> diagnostics = Collections.singletonList(
                new LlmPostProcessingParseResult.Diagnostic(
                        LlmPostProcessingParseResult.DiagnosticCode.COMPILE, "assertions[a0]",
                        "type Class does not take parameters",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY));

        assertTrue(LlmAssertionRepairer.collectRepairableRejectedAssertions(
                parsed, new LlmPostProcessingResponse(), diagnostics).isEmpty());
    }

    @Test
    void repairParseResultPreservesPerAssertionDiagnostics() {
        String raw = "```json\n[{\"assertionId\":\"a0\",\"kind\":\"UNKNOWN\","
                + "\"actual\":\"v0\"}]\n```";

        LlmPostProcessingParseResult result = LlmAssertionRepairer.parseRepairResponse(
                raw, booleanContext(), new HashSet<>(Arrays.asList("a0")));

        assertFalse(result.isInfrastructureFailure());
        assertTrue(result.getResponse().getAssertions().isEmpty());
        assertEquals(1, result.getDiagnostics().size());
    }

    @Test
    void repairPromptUsesSpecificCorrectionAndOnlyReferencedVariableContext() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        test.addStatement(new IntPrimitiveStatement(test, 9));
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext promptContext = OracleContext.from(test, null,
                Collections.emptyList(), options);
        String raw = "{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"TRUE\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(
                raw, promptContext.toParseContext());

        List<LlmAssertionRepairer.RejectedAssertion> rejected =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(parsed,
                        new LlmPostProcessingResponse(), Collections.emptyList());
        List<LlmMessage> messages = LlmAssertionRepairer.buildRepairMessages(promptContext, rejected, options);
        String repairPrompt = messages.get(1).getContent();

        assertTrue(repairPrompt.contains("exact required type"));
        assertTrue(repairPrompt.contains("s0 v0"));
        assertFalse(repairPrompt.contains("s1 v1"));
        assertTrue(repairPrompt.contains("\"schemaVersion\":2"));
    }

    @Test
    void callablePolicyFailuresAreNotRepairable() {
        String raw = "{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"TRUE\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(raw, booleanContext());
        List<LlmPostProcessingParseResult.Diagnostic> diagnostics = Collections.singletonList(
                new LlmPostProcessingParseResult.Diagnostic(
                        LlmPostProcessingParseResult.DiagnosticCode.INVALID_FIELD,
                        "assertions[a0].actual", "Method is not listed in the callable policy",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY));

        assertTrue(LlmAssertionRepairer.collectRepairableRejectedAssertions(
                parsed, new LlmPostProcessingResponse(), diagnostics).isEmpty());
    }

    @Test
    void intendedModeRepairPromptOmitsObservationsAndIncludesDocumentationByDefault() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext promptContext = intendedRepairContext(options);
        String raw = "{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"TRUE\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(
                raw, promptContext.toParseContext());
        List<LlmAssertionRepairer.RejectedAssertion> rejected =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(parsed,
                        new LlmPostProcessingResponse(), Collections.emptyList());

        String repairPrompt = LlmAssertionRepairer.buildRepairMessages(promptContext, rejected, options)
                .get(1).getContent();

        assertFalse(repairPrompt.contains("\nObservations:\n"));
        assertFalse(repairPrompt.contains("shown in observations"));
        assertFalse(repairPrompt.contains("runtime=java.lang.String"));
        assertTrue(repairPrompt.contains("exact required type"));
        assertTrue(repairPrompt.contains("Generated test statements:\n"));
        assertTrue(repairPrompt.contains("s0 v0 : java.lang.Object |"), repairPrompt);
        assertTrue(repairPrompt.contains("Documentation:\n"));
        assertTrue(repairPrompt.contains("Returns the documented status object."));
        assertTrue(repairPrompt.contains("Callable members:\n"));
    }

    @Test
    void intendedModeRepairPromptIncludesObservationsWhenRuntimeEvidenceEnabled() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = true;

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        OracleContext promptContext = intendedRepairContext(options);
        String raw = "{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"TRUE\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(
                raw, promptContext.toParseContext());
        List<LlmAssertionRepairer.RejectedAssertion> rejected =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(parsed,
                        new LlmPostProcessingResponse(), Collections.emptyList());

        String repairPrompt = LlmAssertionRepairer.buildRepairMessages(promptContext, rejected, options)
                .get(1).getContent();

        assertTrue(repairPrompt.contains("\nObservations:\n"));
        assertTrue(repairPrompt.contains("shown in observations"));
        assertTrue(repairPrompt.contains("Documentation:\n"));
        assertTrue(repairPrompt.contains("Returns the documented status object."));
    }

    @Test
    void intendedModeSanitizesObservedExecutionDiagnosticWhenRuntimeEvidenceDisabled() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;

        PostProcessingOptions noRuntimeOptions = PostProcessingOptions.fromProperties();
        OracleContext noRuntimeContext = intendedRepairContext(noRuntimeOptions);
        String raw = "{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"NOT_NULL\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(
                raw, noRuntimeContext.toParseContext());
        List<LlmPostProcessingParseResult.Diagnostic> observedDiagnostics = Collections.singletonList(
                new LlmPostProcessingParseResult.Diagnostic(
                        LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                        "assertions[a0]", "Assertion did not hold in the final scope"));
        List<LlmAssertionRepairer.RejectedAssertion> rejected =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(
                        parsed, new LlmPostProcessingResponse(), observedDiagnostics);

        String noRuntimePrompt = LlmAssertionRepairer.buildRepairMessages(
                noRuntimeContext, rejected, noRuntimeOptions).get(1).getContent();
        assertFalse(noRuntimePrompt.contains("Assertion did not hold in the final scope"));
        assertTrue(noRuntimePrompt.contains("assertions[a0]: Assertion could not be validated"));
        assertTrue(noRuntimePrompt.contains("available documentation"));

        Properties.INCLUDE_RUNTIME_EVIDENCE = true;
        PostProcessingOptions intendedRuntimeOptions = PostProcessingOptions.fromProperties();
        OracleContext intendedRuntimeContext = intendedRepairContext(intendedRuntimeOptions);
        String intendedRuntimePrompt = LlmAssertionRepairer.buildRepairMessages(
                intendedRuntimeContext, rejected, intendedRuntimeOptions).get(1).getContent();
        assertTrue(intendedRuntimePrompt.contains("Assertion did not hold in the final scope"));
        assertTrue(intendedRuntimePrompt.contains("Treat the Documentation section as the source of truth"));
        assertTrue(intendedRuntimePrompt.contains("available documentation"));
        assertFalse(intendedRuntimePrompt.contains("stable observation"));

        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        PostProcessingOptions regressionOptions = PostProcessingOptions.fromProperties();
        OracleContext regressionContext = intendedRepairContext(regressionOptions);
        String regressionPrompt = LlmAssertionRepairer.buildRepairMessages(
                regressionContext, rejected, regressionOptions).get(1).getContent();
        assertTrue(regressionPrompt.contains("Assertion did not hold in the final scope"));
        assertTrue(regressionPrompt.contains("stable observation"));
        assertFalse(regressionPrompt.contains("Treat the Documentation section as the source of truth"));
    }

    @Test
    void repairSystemPromptMatchesOracleMode() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        PostProcessingOptions intendedOptions = PostProcessingOptions.fromProperties();
        OracleContext intendedContext = intendedRepairContext(intendedOptions);
        String raw = "{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"TRUE\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult intendedParsed = LlmPostProcessingResponseParser.parse(
                raw, intendedContext.toParseContext());
        List<LlmAssertionRepairer.RejectedAssertion> intendedRejected =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(
                        intendedParsed, new LlmPostProcessingResponse(), Collections.emptyList());

        String intendedSystem = LlmAssertionRepairer.buildRepairMessages(
                intendedContext, intendedRejected, intendedOptions).get(0).getContent();
        assertTrue(intendedSystem.contains("documented intended behavior"));
        assertFalse(intendedSystem.contains("preserve the existing runtime values and control flow"));

        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        Properties.INCLUDE_RUNTIME_EVIDENCE = true;
        PostProcessingOptions regressionOptions = PostProcessingOptions.fromProperties();
        OracleContext regressionContext = intendedRepairContext(regressionOptions);
        LlmPostProcessingParseResult regressionParsed = LlmPostProcessingResponseParser.parse(
                raw, regressionContext.toParseContext());
        List<LlmAssertionRepairer.RejectedAssertion> regressionRejected =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(
                        regressionParsed, new LlmPostProcessingResponse(), Collections.emptyList());

        String regressionSystem = LlmAssertionRepairer.buildRepairMessages(
                regressionContext, regressionRejected, regressionOptions).get(0).getContent();
        assertTrue(regressionSystem.contains("preserve the existing runtime values and control flow"));
        assertFalse(regressionSystem.contains("documented intended behavior"));
    }

    @Test
    void repairPromptAppliesDocumentationLengthCapAndMarker() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = 180;

        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = new DefaultTestCase();
        MethodStatement statement = new MethodStatement(
                test,
                new GenericMethod(
                        RepairRuntimeTypeFixture.class.getMethod("status"),
                        RepairRuntimeTypeFixture.class),
                null,
                Collections.emptyList());
        test.addStatement(statement);
        StringBuilder longClassDoc = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            longClassDoc.append("Detailed service documentation sentence. ");
        }
        StatementDocumentation entry = new StatementDocumentation(
                "s0",
                0,
                "org.example.Service",
                MemberKind.METHOD,
                "Service.status()->Object",
                ExtractionReasonCode.DOCUMENTED,
                new MemberDocumentation(longClassDoc.toString(), "Returns the documented status object.",
                        Collections.emptyList(), Collections.emptyList()),
                null,
                "");
        TestDocumentationResult documentation = new TestDocumentationResult(
                "org.example.Service",
                longClassDoc.toString(),
                ExtractionReasonCode.DOCUMENTED,
                "",
                Collections.singletonList(entry),
                DocumentationCoverageOutcome.FULL_DOCUMENTATION);
        OracleContext context = OracleContext.from(test, null, Collections.emptyList(), documentation, options);
        String raw = "{\"schemaVersion\":2,\"assertions\":[{\"assertionId\":\"a0\","
                + "\"kind\":\"TRUE\",\"actual\":\"v0\"}]}";
        LlmPostProcessingParseResult parsed = LlmPostProcessingResponseParser.parse(
                raw, context.toParseContext());
        List<LlmAssertionRepairer.RejectedAssertion> rejected =
                LlmAssertionRepairer.collectRepairableRejectedAssertions(
                        parsed, new LlmPostProcessingResponse(), Collections.emptyList());

        String repairPrompt = LlmAssertionRepairer.buildRepairMessages(context, rejected, options)
                .get(1).getContent();

        assertTrue(repairPrompt.contains("Documentation:\n"));
        assertTrue(repairPrompt.contains("Returns the documented status object."), repairPrompt);
        assertTrue(repairPrompt.contains(LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER), repairPrompt);
    }

    private static OracleContext intendedRepairContext(PostProcessingOptions options) throws Exception {
        DefaultTestCase test = new DefaultTestCase();
        MethodStatement statement = new MethodStatement(
                test,
                new GenericMethod(
                        RepairRuntimeTypeFixture.class.getMethod("status"),
                        RepairRuntimeTypeFixture.class),
                null,
                Collections.emptyList());
        test.addStatement(statement);
        ExecutionResult result = new ExecutionResult(test);
        Scope scope = new Scope();
        scope.setObject(statement.getReturnValue(), "buggy");
        result.setFinalScope(scope);

        StatementDocumentation entry = new StatementDocumentation(
                "s0",
                0,
                "org.example.Service",
                MemberKind.METHOD,
                "Service.status()->Object",
                ExtractionReasonCode.DOCUMENTED,
                new MemberDocumentation(null, "Returns the documented status object.",
                        Collections.emptyList(), Collections.emptyList()),
                null,
                "");
        TestDocumentationResult documentation = new TestDocumentationResult(
                "org.example.Service",
                null,
                ExtractionReasonCode.NO_DOCUMENTATION,
                "",
                Collections.singletonList(entry),
                DocumentationCoverageOutcome.FULL_DOCUMENTATION);
        return OracleContext.from(test, result, Collections.emptyList(), documentation, options);
    }

    private static LlmPostProcessingResponseParser.ParseContext booleanContext() {
        java.util.Map<String, String> types = new java.util.LinkedHashMap<>();
        types.put("v0", "boolean");
        return PostProcessingTestContexts.context(
                new HashSet<>(Arrays.asList("s0")), new HashSet<>(Arrays.asList("v0")),
                Collections.emptySet(), Collections.emptySet(), Collections.emptySet(), types);
    }

    public static final class RepairRuntimeTypeFixture {
        public static Object status() {
            return "buggy";
        }
    }
}
