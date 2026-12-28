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
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.execution.ExecutionResult;
import org.evosuite.testcase.execution.Scope;
import org.evosuite.testcase.statements.UninterpretedStatement;
import org.evosuite.testcase.variable.VariableReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostProcessingAssertionValidatorTest {

    private Properties.OracleMode originalOracleMode;

    @BeforeEach
    void saveProperties() {
        originalOracleMode = Properties.ORACLE_MODE;
        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
    }

    @AfterEach
    void restoreProperties() {
        Properties.ORACLE_MODE = originalOracleMode;
    }

    private static LlmPostProcessor.EvaluationOutcome evaluate(
            LlmPostProcessingResponse.AssertionKind kind, String actual, Object value) {
        DefaultTestCase test = new DefaultTestCase();
        VariableReference result = test.addStatement(new UninterpretedStatement(test, String.class,
                "String __tmp = null;", Collections.<String, VariableReference>emptyMap(), "__tmp"));
        Scope scope = new Scope();
        scope.setObject(result, value);
        LlmPostProcessingResponse.AssertionProposal proposal =
                new LlmPostProcessingResponse.AssertionProposal(
                        "a0", kind, null, actual, null, null);
        return PostProcessingAssertionValidator.defaultEvaluationRunner().evaluate(proposal, test,
                LlmPostProcessingReferences.from(test), scope, PostProcessingOptions.fromProperties());
    }

    private static DefaultTestCase singleStringTest() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new UninterpretedStatement(test, String.class,
                "String __tmp = null;", Collections.<String, VariableReference>emptyMap(), "__tmp"));
        return test;
    }

    private static ExecutionResult executionResultWithValue(TestCase test, Object value) {
        ExecutionResult result = new ExecutionResult(test);
        Scope scope = new Scope();
        scope.setObject(test.getStatement(0).getReturnValue(), value);
        result.setFinalScope(scope);
        return result;
    }

    @Test
    void assertionThatThrowsWhenEvaluatedIsAnObservedFailure() {
        LlmPostProcessor.EvaluationOutcome outcome = evaluate(
                LlmPostProcessingResponse.AssertionKind.TRUE, "v0.isEmpty()", null);

        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                outcome.diagnosticCode());
        assertFalse(outcome.isAssertionFalse());
    }

    @Test
    void assertionThatDoesNotCompileIsACompileFailure() {
        LlmPostProcessor.EvaluationOutcome outcome = evaluate(
                LlmPostProcessingResponse.AssertionKind.TRUE, "v0.isEmpty( +", "x");

        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.COMPILE, outcome.diagnosticCode());
    }

    @Test
    void acceptsAnAssertionThatHolds() {
        assertTrue(evaluate(LlmPostProcessingResponse.AssertionKind.TRUE, "v0.isEmpty()", "")
                .isAccepted());
    }

    @Test
    void assertionReturningFalseIsMarkedAsAssertionFalse() {
        LlmPostProcessor.EvaluationOutcome outcome = evaluate(
                LlmPostProcessingResponse.AssertionKind.TRUE, "v0.isEmpty()", "mutant");

        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                outcome.diagnosticCode());
        assertTrue(outcome.isAssertionFalse());
    }

    @Test
    void intendedModeKeepsDeterministicFailingAssertionAndLabelsPassAndFail() {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = singleStringTest();
        ExecutionResult original = executionResultWithValue(test, "mutant");
        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                stabilityTest -> executionResultWithValue(stabilityTest, "mutant"),
                PostProcessingAssertionValidator.defaultEvaluationRunner());

        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a0", LlmPostProcessingResponse.AssertionKind.NOT_NULL, null, "v0", null, null, "INTENDED", null));
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a1", LlmPostProcessingResponse.AssertionKind.TRUE, null, "v0.isEmpty()", null, null, "INTENDED", null));

        ValidatedEditPlan plan = validator.validate(response, test, original, null, null, options);

        assertTrue(plan.getDiagnostics().isEmpty());
        assertEquals(2, plan.getResponse().getAssertions().size());
        assertEquals("PASS", plan.getCutExecutionOutcome("a0"));
        assertEquals("FAIL", plan.getCutExecutionOutcome("a1"));
    }

    @Test
    void intendedModeRejectsFlakyAssertionThatChangesBetweenExecutions() {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = singleStringTest();
        ExecutionResult original = executionResultWithValue(test, "");
        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                stabilityTest -> executionResultWithValue(stabilityTest, "changed"),
                PostProcessingAssertionValidator.defaultEvaluationRunner());

        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a0", LlmPostProcessingResponse.AssertionKind.TRUE, null, "v0.isEmpty()", null, null, "INTENDED", null));
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a1", LlmPostProcessingResponse.AssertionKind.FALSE, null, "v0.isEmpty()", null, null, "INTENDED", null));

        ValidatedEditPlan plan = validator.validate(response, test, original, null, null, options);

        assertTrue(plan.getResponse().getAssertions().isEmpty());
        assertEquals(2, plan.getDiagnostics().size());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.STABILITY_EXECUTION,
                plan.getDiagnostics().get(0).getCode());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.STABILITY_EXECUTION,
                plan.getDiagnostics().get(1).getCode());
    }

    @Test
    void intendedModeRejectsCompileFailureRuntimeExceptionAndForbiddenFqn() {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = singleStringTest();
        ExecutionResult original = executionResultWithValue(test, null);
        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                stabilityTest -> executionResultWithValue(stabilityTest, null),
                PostProcessingAssertionValidator.defaultEvaluationRunner());

        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a0", LlmPostProcessingResponse.AssertionKind.TRUE, null, "v0.isEmpty( +", null, null, "INTENDED", null));
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a1", LlmPostProcessingResponse.AssertionKind.TRUE, null, "v0.isEmpty()", null, null, "INTENDED", null));
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a2", LlmPostProcessingResponse.AssertionKind.NOT_NULL, null, "sun.misc.Unsafe.class", null, null, "INTENDED", null));

        ValidatedEditPlan plan = validator.validate(response, test, original, null, null, options);

        assertTrue(plan.getResponse().getAssertions().isEmpty());
        assertEquals(3, plan.getDiagnostics().size());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.COMPILE,
                plan.getDiagnostics().get(0).getCode());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                plan.getDiagnostics().get(1).getCode());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                plan.getDiagnostics().get(2).getCode());
        assertEquals(LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY,
                plan.getDiagnostics().get(2).getReason());
    }

    @Test
    void intendedModeRejectsStabilityFailureAfterAssertionFalse() {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = singleStringTest();
        ExecutionResult original = executionResultWithValue(test, "mutant");
        AtomicInteger calls = new AtomicInteger();
        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                stabilityTest -> executionResultWithValue(stabilityTest, "mutant"),
                (proposal, validationTest, references, finalScope, opts) -> calls.getAndIncrement() == 0
                        ? LlmPostProcessor.EvaluationOutcome.assertionFalse("did not hold")
                        : LlmPostProcessor.EvaluationOutcome.observedFailure("evaluation threw"));

        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a0", LlmPostProcessingResponse.AssertionKind.TRUE, null, "v0.isEmpty()", null, null, "INTENDED", null));

        ValidatedEditPlan plan = validator.validate(response, test, original, null, null, options);

        assertTrue(plan.getResponse().getAssertions().isEmpty());
        assertEquals(1, plan.getDiagnostics().size());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.STABILITY_EXECUTION,
                plan.getDiagnostics().get(0).getCode());
    }

    @Test
    void regressionModeStillRejectsDeterministicFailingAssertion() {
        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = singleStringTest();
        ExecutionResult original = executionResultWithValue(test, "mutant");
        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                stabilityTest -> executionResultWithValue(stabilityTest, "mutant"),
                PostProcessingAssertionValidator.defaultEvaluationRunner());

        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a0", LlmPostProcessingResponse.AssertionKind.TRUE, null, "v0.isEmpty()", null, null, "REGRESSION", null));

        ValidatedEditPlan plan = validator.validate(response, test, original, null, null, options);

        assertTrue(plan.getResponse().getAssertions().isEmpty());
        assertTrue(plan.getCutExecutionOutcomes().isEmpty());
        assertEquals(1, plan.getDiagnostics().size());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                plan.getDiagnostics().get(0).getCode());
    }

    @Test
    void intendedModeResolvesNullOptionsFromProperties() {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        DefaultTestCase test = singleStringTest();
        ExecutionResult original = executionResultWithValue(test, "mutant");
        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                stabilityTest -> executionResultWithValue(stabilityTest, "mutant"),
                PostProcessingAssertionValidator.defaultEvaluationRunner());

        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a0", LlmPostProcessingResponse.AssertionKind.TRUE, null, "v0.isEmpty()", null, null, "INTENDED", null));

        ValidatedEditPlan plan = validator.validate(response, test, original, null, null, null);

        assertTrue(plan.getDiagnostics().isEmpty());
        assertEquals(1, plan.getResponse().getAssertions().size());
        assertEquals("FAIL", plan.getCutExecutionOutcome("a0"));
    }
}
