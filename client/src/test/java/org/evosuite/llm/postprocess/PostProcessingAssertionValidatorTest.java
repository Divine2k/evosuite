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
import org.evosuite.runtime.TooManyResourcesException;
import org.evosuite.runtime.mock.java.lang.MockIllegalArgumentException;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.execution.CodeUnderTestException;
import org.evosuite.testcase.execution.ExecutionResult;
import org.evosuite.testcase.execution.Scope;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.UninterpretedStatement;
import org.evosuite.testcase.statements.numeric.IntPrimitiveStatement;
import org.evosuite.testcase.variable.VariableReference;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostProcessingAssertionValidatorTest {

    private Properties.OracleMode originalOracleMode;
    private boolean originalExceptionOracleEnabled;
    private String originalTargetClass;
    private String originalClassPrefix;

    @BeforeEach
    void saveProperties() {
        originalOracleMode = Properties.ORACLE_MODE;
        originalExceptionOracleEnabled = Properties.EXCEPTION_ORACLE_ENABLED;
        originalTargetClass = Properties.TARGET_CLASS;
        originalClassPrefix = Properties.CLASS_PREFIX;
        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        Properties.EXCEPTION_ORACLE_ENABLED = false;
    }

    @AfterEach
    void restoreProperties() {
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.EXCEPTION_ORACLE_ENABLED = originalExceptionOracleEnabled;
        Properties.TARGET_CLASS = originalTargetClass;
        Properties.CLASS_PREFIX = originalClassPrefix;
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

    public static class ValidatorExceptionFixture {
        public ValidatorExceptionFixture() {
        }

        public String compute(int value) {
            return String.valueOf(value);
        }

        public int followUp() {
            return 1;
        }
    }

    private static DefaultTestCase fixtureMethodTest() throws Exception {
        DefaultTestCase test = new DefaultTestCase();
        Constructor<ValidatorExceptionFixture> ctor = ValidatorExceptionFixture.class.getConstructor();
        VariableReference instance = test.addStatement(new ConstructorStatement(
                test, new GenericConstructor(ctor, ValidatorExceptionFixture.class), Collections.emptyList()));
        VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, -1));
        Method compute = ValidatorExceptionFixture.class.getMethod("compute", int.class);
        test.addStatement(new MethodStatement(
                test, new GenericMethod(compute, ValidatorExceptionFixture.class), instance,
                Collections.singletonList(arg)));
        Method followUp = ValidatorExceptionFixture.class.getMethod("followUp");
        test.addStatement(new MethodStatement(
                test, new GenericMethod(followUp, ValidatorExceptionFixture.class), instance,
                Collections.emptyList()));
        return test;
    }

    private static ExecutionResult throwingAt(TestCase test, int position, Throwable throwable) {
        ExecutionResult result = new ExecutionResult(test);
        result.reportNewThrownException(position, throwable);
        return result;
    }

    private static ExecutionResult normalResult(TestCase test) {
        ExecutionResult result = new ExecutionResult(test);
        result.setFinalScope(new Scope());
        return result;
    }

    @Test
    void intendedExceptionModeAcceptsMatchingExpectedExceptionAsPass() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.TARGET_CLASS = ValidatorExceptionFixture.class.getName();
        Properties.CLASS_PREFIX = ValidatorExceptionFixture.class.getPackage().getName();
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = fixtureMethodTest();
        ExecutionResult original = throwingAt(test, 2, new IllegalArgumentException("must be non-negative: Foo@1a2b3c"));
        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                stabilityTest -> throwingAt(stabilityTest, 2,
                        new IllegalArgumentException("must be non-negative: Foo@99aabb")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());

        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.setExpectedOutcome("THROWS");
        response.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                "a0", "s2", "java.lang.RuntimeException", "non-negative", "INTENDED", null));

        ValidatedEditPlan plan = validator.validate(response, test, original, null, null, options);

        assertTrue(plan.getDiagnostics().isEmpty());
        assertEquals(1, plan.getResponse().getAssertions().size());
        assertEquals("PASS", plan.getCutExecutionOutcome("a0"));

        ExecutionResult mockedOriginal = throwingAt(test, 2,
                new MockIllegalArgumentException("must be non-negative"));
        PostProcessingAssertionValidator mockedValidator = new PostProcessingAssertionValidator(
                stabilityTest -> throwingAt(stabilityTest, 2,
                        new MockIllegalArgumentException("must be non-negative")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        LlmPostProcessingResponse mockedResponse = new LlmPostProcessingResponse();
        mockedResponse.setExpectedOutcome("THROWS");
        mockedResponse.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                "a0", "s2", "java.lang.IllegalArgumentException", "non-negative", "INTENDED", null));

        ValidatedEditPlan mockedPlan = mockedValidator.validate(
                mockedResponse, test, mockedOriginal, null, null, options);
        assertTrue(mockedPlan.getDiagnostics().isEmpty());
        assertEquals(1, mockedPlan.getResponse().getAssertions().size());
        assertEquals("PASS", mockedPlan.getCutExecutionOutcome("a0"));
    }

    @Test
    void intendedExceptionModeKeepsMissingWrongTypeWrongMessageAndEarlierThrowAsFail() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.TARGET_CLASS = ValidatorExceptionFixture.class.getName();
        Properties.CLASS_PREFIX = ValidatorExceptionFixture.class.getPackage().getName();
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = fixtureMethodTest();
        LlmPostProcessingResponse.AssertionProposal expected =
                LlmPostProcessingResponse.AssertionProposal.expectException(
                        "a0", "s2", "java.lang.IllegalArgumentException", "negative", "INTENDED", null);

        LlmPostProcessingResponse missingResponse = new LlmPostProcessingResponse();
        missingResponse.setExpectedOutcome("THROWS");
        missingResponse.addAssertion(expected);
        PostProcessingAssertionValidator missingValidator = new PostProcessingAssertionValidator(
                PostProcessingAssertionValidatorTest::normalResult,
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan missingPlan = missingValidator.validate(
                missingResponse, test, normalResult(test), null, null, options);
        assertTrue(missingPlan.getDiagnostics().isEmpty());
        assertEquals(1, missingPlan.getResponse().getAssertions().size());
        assertEquals("FAIL", missingPlan.getCutExecutionOutcome("a0"));

        PostProcessingAssertionValidator wrongTypeValidator = new PostProcessingAssertionValidator(
                stabilityTest -> throwingAt(stabilityTest, 2, new NullPointerException("negative")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan wrongTypePlan = wrongTypeValidator.validate(
                missingResponse, test, throwingAt(test, 2, new NullPointerException("negative")), null, null, options);
        assertTrue(wrongTypePlan.getDiagnostics().isEmpty());
        assertEquals(1, wrongTypePlan.getResponse().getAssertions().size());
        assertEquals("FAIL", wrongTypePlan.getCutExecutionOutcome("a0"));

        PostProcessingAssertionValidator wrongMsgValidator = new PostProcessingAssertionValidator(
                stabilityTest -> throwingAt(stabilityTest, 2, new IllegalArgumentException("other")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan wrongMsgPlan = wrongMsgValidator.validate(
                missingResponse, test, throwingAt(test, 2, new IllegalArgumentException("other")), null, null, options);
        assertTrue(wrongMsgPlan.getDiagnostics().isEmpty());
        assertEquals(1, wrongMsgPlan.getResponse().getAssertions().size());
        assertEquals("FAIL", wrongMsgPlan.getCutExecutionOutcome("a0"));

        PostProcessingAssertionValidator earlierThrowValidator = new PostProcessingAssertionValidator(
                stabilityTest -> throwingAt(stabilityTest, 0, new IllegalArgumentException("negative")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan earlierThrowPlan = earlierThrowValidator.validate(
                missingResponse, test, throwingAt(test, 0, new IllegalArgumentException("negative")), null, null, options);
        assertTrue(earlierThrowPlan.getDiagnostics().isEmpty());
        assertEquals(1, earlierThrowPlan.getResponse().getAssertions().size());
        assertEquals("FAIL", earlierThrowPlan.getCutExecutionOutcome("a0"));
    }

    @Test
    void intendedExceptionModeRejectsFlakyExpectedExceptionAndIgnoresTrailingStatementFlakiness() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.TARGET_CLASS = ValidatorExceptionFixture.class.getName();
        Properties.CLASS_PREFIX = ValidatorExceptionFixture.class.getPackage().getName();
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = fixtureMethodTest();
        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.setExpectedOutcome("THROWS");
        response.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                "a0", "s2", "java.lang.IllegalArgumentException", null, "INTENDED", null));

        PostProcessingAssertionValidator flakyThrowValidator = new PostProcessingAssertionValidator(
                PostProcessingAssertionValidatorTest::normalResult,
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan flakyPlan = flakyThrowValidator.validate(
                response, test, throwingAt(test, 2, new IllegalArgumentException("x")), null, null, options);
        assertTrue(flakyPlan.getResponse().getAssertions().isEmpty());
        assertEquals(1, flakyPlan.getDiagnostics().size());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.STABILITY_EXECUTION,
                flakyPlan.getDiagnostics().get(0).getCode());

        PostProcessingAssertionValidator trailingFlakyValidator = new PostProcessingAssertionValidator(
                PostProcessingAssertionValidatorTest::normalResult,
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan trailingPlan = trailingFlakyValidator.validate(
                response, test, throwingAt(test, 3, new IllegalStateException("after target")), null, null, options);
        assertTrue(trailingPlan.getDiagnostics().isEmpty());
        assertEquals(1, trailingPlan.getResponse().getAssertions().size());
        assertEquals("FAIL", trailingPlan.getCutExecutionOutcome("a0"));
    }

    @Test
    void intendedExceptionModeCompilesValueAssertionsOnThrowingPrefixAndLabelsFail() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.TARGET_CLASS = ValidatorExceptionFixture.class.getName();
        Properties.CLASS_PREFIX = ValidatorExceptionFixture.class.getPackage().getName();
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = fixtureMethodTest();
        ExecutionResult original = throwingAt(test, 2, new IllegalArgumentException("extra mutant throw"));
        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                stabilityTest -> throwingAt(stabilityTest, 2, new IllegalArgumentException("extra mutant throw")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());

        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.setExpectedOutcome("NORMAL");
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a0", LlmPostProcessingResponse.AssertionKind.EQUALS, "\"-1\"", "v2", null, null, "INTENDED", null));
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a1", LlmPostProcessingResponse.AssertionKind.TRUE, null, "v2.isEmpty( +", null, null, "INTENDED", null));
        response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a2", LlmPostProcessingResponse.AssertionKind.NOT_NULL, null, "sun.misc.Unsafe.class",
                null, null, "INTENDED", null));

        ValidatedEditPlan plan = validator.validate(response, test, original, null, null, options);

        assertEquals(1, plan.getResponse().getAssertions().size());
        assertEquals("a0", plan.getResponse().getAssertions().get(0).getAssertionId());
        assertEquals("FAIL", plan.getCutExecutionOutcome("a0"));
        assertEquals(2, plan.getDiagnostics().size());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.COMPILE,
                plan.getDiagnostics().get(0).getCode());
        assertEquals(LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY,
                plan.getDiagnostics().get(1).getReason());
    }

    @Test
    void intendedExceptionModeRejectsInternalExceptionsAndValueOnlyModeStillRejectsThrowing() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.TARGET_CLASS = ValidatorExceptionFixture.class.getName();
        Properties.CLASS_PREFIX = ValidatorExceptionFixture.class.getPackage().getName();
        PostProcessingOptions exceptionOptions = PostProcessingOptions.fromProperties();
        DefaultTestCase test = fixtureMethodTest();
        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.setExpectedOutcome("THROWS");
        response.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                "a0", "s2", "java.lang.IllegalArgumentException", null, "INTENDED", null));

        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                stabilityTest -> throwingAt(stabilityTest, 2, new TooManyResourcesException("limit")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan resourceLimitPlan = validator.validate(
                response, test, throwingAt(test, 2, new TooManyResourcesException("limit")), null, null, exceptionOptions);
        assertTrue(resourceLimitPlan.getResponse().getAssertions().isEmpty());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                resourceLimitPlan.getDiagnostics().get(0).getCode());

        ValidatedEditPlan testExceptionPlan = validator.validate(
                response, test, throwingAt(test, 2, new CodeUnderTestException(new RuntimeException("x"))),
                null, null, exceptionOptions);
        assertTrue(testExceptionPlan.getResponse().getAssertions().isEmpty());

        Properties.EXCEPTION_ORACLE_ENABLED = false;
        PostProcessingOptions valueOnlyOptions = PostProcessingOptions.fromProperties();
        PostProcessingAssertionValidator valueOnlyValidator = new PostProcessingAssertionValidator(
                stabilityTest -> throwingAt(stabilityTest, 2, new IllegalArgumentException("boom")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan valueOnlyPlan = valueOnlyValidator.validate(
                response, test, throwingAt(test, 2, new IllegalArgumentException("boom")),
                null, null, valueOnlyOptions);
        assertTrue(valueOnlyPlan.getResponse().getAssertions().isEmpty());
        assertEquals(LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                valueOnlyPlan.getDiagnostics().get(0).getCode());
    }
}
