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
import org.evosuite.TestGenerationContext;
import org.evosuite.assertion.TemplateCodeAssertion;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.execution.ExecutableSnippetEngine;
import org.evosuite.testcase.execution.ExecutionResult;
import org.evosuite.testcase.execution.Scope;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.Statement;
import org.evosuite.testcase.variable.VariableReference;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Validates accepted assertion proposals against observed and stable scopes.
 *
 * <p>Structural and expression validation happens before this stage. This
 * component owns only execution-dependent checks for non-throwing tests.</p>
 */
final class PostProcessingAssertionValidator {

    private static final Pattern IDENTITY_HASH_PATTERN =
            Pattern.compile("(?<=[A-Za-z0-9_$;])@[0-9a-f]{1,8}(?![A-Za-z0-9_$.])");

    private final LlmPostProcessor.StabilityExecutionRunner stabilityExecutionRunner;
    private final LlmPostProcessor.AssertionEvaluationRunner assertionEvaluationRunner;

    PostProcessingAssertionValidator(
            LlmPostProcessor.StabilityExecutionRunner stabilityExecutionRunner,
            LlmPostProcessor.AssertionEvaluationRunner assertionEvaluationRunner) {
        this.stabilityExecutionRunner = stabilityExecutionRunner;
        this.assertionEvaluationRunner = assertionEvaluationRunner;
    }

    static LlmPostProcessor.AssertionEvaluationRunner defaultEvaluationRunner() {
        return new TemplateAssertionEvaluationRunner();
    }

    ValidatedEditPlan validate(
            LlmPostProcessingResponse response,
            TestCase validationTest,
            ExecutionResult executionResult,
            TestCase reusableStabilityTest,
            ExecutionResult reusableStabilityExecutionResult,
            PostProcessingOptions options) {
        if (response.getAssertions().isEmpty()) {
            return ValidatedEditPlan.success(response);
        }

        TestCase stabilityTest = reusableStabilityTest;
        ExecutionResult stabilityExecutionResult = reusableStabilityExecutionResult;
        if (stabilityTest == null) {
            stabilityTest = validationTest == null ? null : validationTest.clone();
            if (stabilityTest != null) {
                stabilityTest.removeAssertions();
            }
            stabilityExecutionResult = stabilityTest == null
                    ? null
                    : stabilityExecutionRunner.execute(stabilityTest);
        }
        return filterAssertionsByValidatedScopes(response, validationTest, executionResult,
                stabilityTest, stabilityExecutionResult, options);
    }

    private ValidatedEditPlan filterAssertionsByValidatedScopes(
            LlmPostProcessingResponse response,
            TestCase validationTest,
            ExecutionResult executionResult,
            TestCase stabilityTest,
            ExecutionResult stabilityExecutionResult,
            PostProcessingOptions options) {
        if (response.getAssertions().isEmpty()) {
            return ValidatedEditPlan.success(response);
        }
        PostProcessingOptions effectiveOptions = options == null
                ? PostProcessingOptions.fromProperties()
                : options;
        boolean intendedMode = effectiveOptions.oracleMode() == Properties.OracleMode.INTENDED;
        boolean exceptionOracleMode = intendedMode && effectiveOptions.exceptionOracleEnabled();
        Scope originalFinalScope = executionResult == null ? null : executionResult.getFinalScope();
        Scope stabilityFinalScope = stabilityExecutionResult == null ? null
                : stabilityExecutionResult.getFinalScope();

        if (!exceptionOracleMode) {
            if (validationTest == null || validationTest.size() == 0
                    || executionResult == null || originalFinalScope == null
                    || executionResult.hasTimeout() || executionResult.hasTestException()
                    || !executionResult.noThrownExceptions()) {
                return ValidatedEditPlan.rejectedAll(response,
                        LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                        "Original observed final scope is unavailable");
            }
            if (stabilityTest == null || stabilityTest.size() == 0
                    || stabilityExecutionResult == null || stabilityFinalScope == null
                    || stabilityExecutionResult.hasTimeout()
                    || stabilityExecutionResult.hasTestException()
                    || !stabilityExecutionResult.noThrownExceptions()) {
                return ValidatedEditPlan.rejectedAll(response,
                        LlmPostProcessingParseResult.DiagnosticCode.STABILITY_EXECUTION,
                        "Stability re-execution did not produce a normal final scope");
            }
        } else {
            if (validationTest == null || validationTest.size() == 0
                    || executionResult == null
                    || executionResult.hasTimeout() || executionResult.hasTestException()
                    || hasDisallowedInternalException(executionResult, validationTest.size())) {
                return ValidatedEditPlan.rejectedAll(response,
                        LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                        "Original execution result is unavailable");
            }
            if (stabilityTest == null || stabilityTest.size() == 0
                    || stabilityExecutionResult == null
                    || stabilityExecutionResult.hasTimeout()
                    || stabilityExecutionResult.hasTestException()
                    || hasDisallowedInternalException(stabilityExecutionResult, stabilityTest.size())) {
                return ValidatedEditPlan.rejectedAll(response,
                        LlmPostProcessingParseResult.DiagnosticCode.STABILITY_EXECUTION,
                        "Stability re-execution did not complete cleanly");
            }
        }

        LlmPostProcessingReferences validationReferences = LlmPostProcessingReferences.from(validationTest);
        LlmPostProcessingReferences stabilityReferences = LlmPostProcessingReferences.from(stabilityTest);
        LlmPostProcessingResponse filtered = response.withoutAssertions();
        List<LlmPostProcessingParseResult.Diagnostic> diagnostics = new ArrayList<>();
        Map<String, String> cutExecutionOutcomes = intendedMode
                ? new LinkedHashMap<String, String>()
                : Collections.<String, String>emptyMap();
        for (LlmPostProcessingResponse.AssertionProposal proposal : response.getAssertions()) {
            if (exceptionOracleMode
                    && proposal.getKind() == LlmPostProcessingResponse.AssertionKind.EXPECT_EXCEPTION) {
                validateExpectedExceptionProposal(
                        proposal,
                        validationTest,
                        validationReferences,
                        executionResult,
                        stabilityTest,
                        stabilityExecutionResult,
                        effectiveOptions,
                        filtered,
                        diagnostics,
                        cutExecutionOutcomes);
                continue;
            }
            if (exceptionOracleMode) {
                ObservedException originalObserved =
                        observedExceptionUpTo(executionResult, validationTest.size() - 1);
                ObservedException stabilityObserved =
                        observedExceptionUpTo(stabilityExecutionResult, stabilityTest.size() - 1);
                if (originalObserved.isPresent() || stabilityObserved.isPresent()) {
                    if (!originalObserved.matchesDeterministically(stabilityObserved)) {
                        diagnostics.add(validationDiagnostic(proposal,
                                LlmPostProcessor.EvaluationOutcome.stabilityFailure(
                                        "Test exception outcome was unstable across executions"),
                                "Test exception outcome was unstable across executions"));
                        continue;
                    }
                    LlmPostProcessor.EvaluationOutcome compileOutcome = assertionEvaluationRunner.compileOnly(
                            proposal, validationTest, validationReferences, effectiveOptions);
                    if (!compileOutcome.isAccepted()) {
                        diagnostics.add(validationDiagnostic(proposal, compileOutcome,
                                "Assertion failed compilation against throwing test"));
                        continue;
                    }
                    filtered.addAssertion(proposal);
                    cutExecutionOutcomes.put(proposal.getAssertionId(), "FAIL");
                    continue;
                }
                if (originalFinalScope == null) {
                    diagnostics.add(validationDiagnostic(proposal,
                            LlmPostProcessor.EvaluationOutcome.observedFailure(
                                    "Original observed final scope is unavailable"),
                            "Original observed final scope is unavailable"));
                    continue;
                }
                if (stabilityFinalScope == null) {
                    diagnostics.add(validationDiagnostic(proposal,
                            LlmPostProcessor.EvaluationOutcome.stabilityFailure(
                                    "Stability re-execution did not produce a normal final scope"),
                            "Stability re-execution did not produce a normal final scope"));
                    continue;
                }
            }
            LlmPostProcessor.EvaluationOutcome originalOutcome = assertionEvaluationRunner.evaluate(
                    proposal, validationTest, validationReferences, originalFinalScope, effectiveOptions);
            if (!intendedMode) {
                if (!originalOutcome.isAccepted()) {
                    diagnostics.add(validationDiagnostic(proposal, originalOutcome,
                            "Assertion rejected against original observed final scope"));
                    continue;
                }

                LlmPostProcessor.EvaluationOutcome stabilityOutcome = assertionEvaluationRunner.evaluate(
                        proposal, stabilityTest, stabilityReferences, stabilityFinalScope, effectiveOptions);
                if (!stabilityOutcome.isAccepted()) {
                    diagnostics.add(validationDiagnostic(proposal, stabilityOutcome.asStabilityFailure(),
                            "Assertion rejected against stability final scope"));
                    continue;
                }
                filtered.addAssertion(proposal);
                continue;
            }

            if (!originalOutcome.isAccepted() && !originalOutcome.isAssertionFalse()) {
                diagnostics.add(validationDiagnostic(proposal, originalOutcome,
                        "Assertion rejected against original observed final scope"));
                continue;
            }
            LlmPostProcessor.EvaluationOutcome stabilityOutcome = assertionEvaluationRunner.evaluate(
                    proposal, stabilityTest, stabilityReferences, stabilityFinalScope, effectiveOptions);
            if (!stabilityOutcome.isAccepted() && !stabilityOutcome.isAssertionFalse()) {
                diagnostics.add(validationDiagnostic(proposal, stabilityOutcome.asStabilityFailure(),
                        "Assertion rejected against stability final scope"));
                continue;
            }
            if (originalOutcome.isAccepted() != stabilityOutcome.isAccepted()) {
                diagnostics.add(validationDiagnostic(proposal,
                        LlmPostProcessor.EvaluationOutcome.stabilityFailure(
                                "Assertion result was unstable across executions"),
                        "Assertion result was unstable across executions"));
                continue;
            }
            filtered.addAssertion(proposal);
            cutExecutionOutcomes.put(proposal.getAssertionId(),
                    originalOutcome.isAccepted() ? "PASS" : "FAIL");
        }
        return ValidatedEditPlan.create(filtered, diagnostics, cutExecutionOutcomes);
    }

    private static void validateExpectedExceptionProposal(
            LlmPostProcessingResponse.AssertionProposal proposal,
            TestCase validationTest,
            LlmPostProcessingReferences validationReferences,
            ExecutionResult executionResult,
            TestCase stabilityTest,
            ExecutionResult stabilityExecutionResult,
            PostProcessingOptions options,
            LlmPostProcessingResponse filtered,
            List<LlmPostProcessingParseResult.Diagnostic> diagnostics,
            Map<String, String> cutExecutionOutcomes) {
        String statementId = proposal.getStatementId();
        if (statementId == null || !validationReferences.hasCallableStatementId(statementId)) {
            diagnostics.add(validationDiagnostic(proposal,
                    LlmPostProcessor.EvaluationOutcome.safetyFailure(
                            LlmPostProcessingParseResult.DiagnosticCode.INVALID_FIELD,
                            "EXPECT_EXCEPTION target statement is not a valid method or constructor call"),
                    "EXPECT_EXCEPTION target statement is not a valid method or constructor call"));
            return;
        }
        int targetPosition = validationReferences.getStatementPosition(statementId);
        if (targetPosition < 0
                || targetPosition >= validationTest.size()
                || targetPosition >= stabilityTest.size()
                || !isCallableStatement(validationTest.getStatement(targetPosition))
                || !isCallableStatement(stabilityTest.getStatement(targetPosition))) {
            diagnostics.add(validationDiagnostic(proposal,
                    LlmPostProcessor.EvaluationOutcome.safetyFailure(
                            LlmPostProcessingParseResult.DiagnosticCode.INVALID_FIELD,
                            "EXPECT_EXCEPTION target statement is not a valid method or constructor call"),
                    "EXPECT_EXCEPTION target statement is not a valid method or constructor call"));
            return;
        }
        Class<?> expectedClass = resolveExpectedExceptionClass(proposal.getExceptionType(), options);
        if (expectedClass == null) {
            diagnostics.add(validationDiagnostic(proposal,
                    LlmPostProcessor.EvaluationOutcome.safetyFailure(
                            LlmPostProcessingParseResult.DiagnosticCode.INVALID_FIELD,
                            "EXPECT_EXCEPTION exceptionType is not an accessible Throwable"),
                    "EXPECT_EXCEPTION exceptionType is not an accessible Throwable"));
            return;
        }
        ObservedException originalObserved = observedExceptionUpTo(executionResult, targetPosition);
        ObservedException stabilityObserved = observedExceptionUpTo(stabilityExecutionResult, targetPosition);
        if (!originalObserved.matchesDeterministically(stabilityObserved)) {
            diagnostics.add(validationDiagnostic(proposal,
                    LlmPostProcessor.EvaluationOutcome.stabilityFailure(
                            "Observed exception outcome was unstable across executions"),
                    "Observed exception outcome was unstable across executions"));
            return;
        }
        boolean originalMatches = matchesExpectedException(
                originalObserved, targetPosition, expectedClass, proposal.getExpectedMessage());
        boolean stabilityMatches = matchesExpectedException(
                stabilityObserved, targetPosition, expectedClass, proposal.getExpectedMessage());
        if (originalMatches != stabilityMatches) {
            diagnostics.add(validationDiagnostic(proposal,
                    LlmPostProcessor.EvaluationOutcome.stabilityFailure(
                            "Expected exception match was unstable across executions"),
                    "Expected exception match was unstable across executions"));
            return;
        }
        filtered.addAssertion(proposal);
        cutExecutionOutcomes.put(proposal.getAssertionId(), originalMatches ? "PASS" : "FAIL");
    }

    private static boolean hasDisallowedInternalException(ExecutionResult result, int testSize) {
        if (result == null || result.noThrownExceptions()) {
            return false;
        }
        Integer firstPosition = result.getFirstPositionOfThrownException();
        if (firstPosition == null || firstPosition < 0 || firstPosition >= testSize) {
            return true;
        }
        Throwable thrown = result.getExceptionThrownAtPosition(firstPosition);
        return LlmPostProcessor.isDisallowedInternalThrowable(thrown);
    }

    private static boolean isCallableStatement(Statement statement) {
        return statement instanceof MethodStatement || statement instanceof ConstructorStatement;
    }

    private static ObservedException observedExceptionUpTo(ExecutionResult result, int maxPosition) {
        if (result == null || result.noThrownExceptions()) {
            return ObservedException.NONE;
        }
        Integer firstPosition = result.getFirstPositionOfThrownException();
        if (firstPosition == null || firstPosition > maxPosition) {
            return ObservedException.NONE;
        }
        Throwable thrown = result.getExceptionThrownAtPosition(firstPosition);
        if (thrown == null) {
            return ObservedException.NONE;
        }
        return new ObservedException(firstPosition, thrown);
    }

    private static boolean matchesExpectedException(ObservedException observed,
                                                    int targetPosition,
                                                    Class<?> expectedClass,
                                                    String expectedMessage) {
        if (!observed.isPresent() || observed.position != targetPosition) {
            return false;
        }
        if (!matchesExceptionType(observed.throwable, expectedClass)) {
            return false;
        }
        if (expectedMessage != null && !expectedMessage.isEmpty()) {
            String actualMessage = observed.throwable.getMessage();
            return actualMessage != null && actualMessage.contains(expectedMessage);
        }
        return true;
    }

    private static boolean matchesExceptionType(Throwable thrown, Class<?> expectedClass) {
        if (thrown == null || expectedClass == null) {
            return false;
        }
        if (expectedClass.isInstance(thrown)) {
            return true;
        }
        String expectedCanonical = expectedClass.getCanonicalName();
        if (expectedCanonical == null) {
            return false;
        }
        for (Class<?> current = thrown.getClass(); current != null; current = current.getSuperclass()) {
            if (expectedCanonical.equals(current.getCanonicalName())) {
                return true;
            }
        }
        return false;
    }

    private static Class<?> resolveExpectedExceptionClass(String exceptionType,
                                                          PostProcessingOptions options) {
        if (exceptionType == null || exceptionType.trim().isEmpty()) {
            return null;
        }
        String trimmed = exceptionType.trim();
        if (ExecutableSnippetEngine.isForbiddenSourceFqn(trimmed)) {
            return null;
        }
        ClassLoader[] loaders = new ClassLoader[]{
                TestGenerationContext.getInstance().getClassLoaderForSUT(),
                Thread.currentThread().getContextClassLoader(),
                PostProcessingAssertionValidator.class.getClassLoader()
        };
        for (ClassLoader loader : loaders) {
            if (loader == null) {
                continue;
            }
            Class<?> resolved = loadClassByCanonicalName(trimmed, loader);
            if (resolved == null) {
                continue;
            }
            String canonical = resolved.getCanonicalName();
            if (canonical == null || resolved.isArray() || resolved.isPrimitive()) {
                return null;
            }
            if (ExecutableSnippetEngine.isForbiddenSourceFqn(resolved.getName())
                    || ExecutableSnippetEngine.isForbiddenSourceFqn(canonical)) {
                return null;
            }
            if (!Throwable.class.isAssignableFrom(resolved)) {
                return null;
            }
            if (!OracleTypeAccessibility.isAccessible(resolved, options.targetClass())) {
                return null;
            }
            return resolved;
        }
        return null;
    }

    private static Class<?> loadClassByCanonicalName(String canonicalName, ClassLoader loader) {
        String candidate = canonicalName;
        while (true) {
            try {
                return Class.forName(candidate, false, loader);
            } catch (ClassNotFoundException | LinkageError ignored) {
                int lastDot = candidate.lastIndexOf('.');
                if (lastDot < 0) {
                    return null;
                }
                candidate = candidate.substring(0, lastDot) + '$' + candidate.substring(lastDot + 1);
            }
        }
    }

    private static String normalizeMessage(String message) {
        if (message == null) {
            return "";
        }
        return IDENTITY_HASH_PATTERN.matcher(message).replaceAll("@<hash>");
    }

    private static final class ObservedException {
        private static final ObservedException NONE = new ObservedException(-1, null);

        private final int position;
        private final Throwable throwable;
        private final String exceptionClassName;
        private final String normalizedMessage;

        private ObservedException(int position, Throwable throwable) {
            this.position = position;
            this.throwable = throwable;
            this.exceptionClassName = throwable == null ? "" : throwable.getClass().getName();
            this.normalizedMessage = throwable == null ? "" : normalizeMessage(throwable.getMessage());
        }

        private boolean isPresent() {
            return throwable != null;
        }

        private boolean matchesDeterministically(ObservedException other) {
            if (other == null) {
                return false;
            }
            if (!isPresent() && !other.isPresent()) {
                return true;
            }
            return isPresent()
                    && other.isPresent()
                    && position == other.position
                    && Objects.equals(exceptionClassName, other.exceptionClassName)
                    && Objects.equals(normalizedMessage, other.normalizedMessage);
        }
    }

    private static LlmPostProcessingParseResult.Diagnostic validationDiagnostic(
            LlmPostProcessingResponse.AssertionProposal proposal,
            LlmPostProcessor.EvaluationOutcome outcome,
            String defaultMessage) {
        String id = proposal == null ? "?" : proposal.getAssertionId();
        String message = outcome.message() == null ? defaultMessage : outcome.message();
        if (outcome.diagnosticReason() == null) {
            return new LlmPostProcessingParseResult.Diagnostic(outcome.diagnosticCode(),
                    "assertions[" + id + "]", message);
        }
        return new LlmPostProcessingParseResult.Diagnostic(outcome.diagnosticCode(),
                "assertions[" + id + "]", message, outcome.diagnosticReason());
    }

    private static final class TemplateAssertionEvaluationRunner
            implements LlmPostProcessor.AssertionEvaluationRunner {
        @Override
        public LlmPostProcessor.EvaluationOutcome evaluate(
                LlmPostProcessingResponse.AssertionProposal proposal,
                TestCase validationTest,
                LlmPostProcessingReferences references,
                Scope finalScope,
                PostProcessingOptions options) {
            if (proposal != null
                    && proposal.getKind() == LlmPostProcessingResponse.AssertionKind.EXPECT_EXCEPTION) {
                return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                        LlmPostProcessingParseResult.DiagnosticCode.UNSUPPORTED_KIND,
                        "EXPECT_EXCEPTION requires INTENDED mode with exception_oracle_enabled");
            }
            try {
                TemplateCodeAssertion assertion = LlmPostProcessingEditApplier
                        .toTemplateAssertionForValidation(proposal, references);
                if (assertion == null || validationTest == null || validationTest.size() == 0
                        || finalScope == null) {
                    return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                            LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                            "Assertion could not be bound to the final scope");
                }
                assertion.setStatement(validationTest.getStatement(validationTest.size() - 1));
                Map<String, Type> variableTypes = new LinkedHashMap<>();
                Map<String, Object> variableValues = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> entry : assertion.getBindings().entrySet()) {
                    int position = entry.getValue();
                    if (position < 0 || position >= validationTest.size()) {
                        return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                                LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                                "Assertion binding is outside the test");
                    }
                    VariableReference variable = validationTest.getStatement(position).getReturnValue();
                    if (variable == null) {
                        return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                                LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                                "Assertion binding has no variable");
                    }
                    Class<?> accessibleType = OracleTypeAccessibility.accessibleView(
                            variable.getVariableClass(), options.targetClass());
                    variableTypes.put(entry.getKey(),
                            accessibleType == null ? variable.getType() : accessibleType);
                    variableValues.put(entry.getKey(), variable.getObject(finalScope));
                }
                String renderedAssertion = assertion.render(null);
                if (ExecutableSnippetEngine.INSTANCE.containsForbiddenSourceFqn(renderedAssertion)) {
                    return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                            LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                            "Assertion references a forbidden internal JDK type");
                }
                return ExecutableSnippetEngine.INSTANCE.evaluateAssertion(renderedAssertion,
                        variableTypes, variableValues,
                        options.assertionPolicy().compileTimeoutMs(),
                        options.assertionPolicy().evalTimeoutMs())
                        ? LlmPostProcessor.EvaluationOutcome.accepted()
                        : LlmPostProcessor.EvaluationOutcome.assertionFalse(
                        "Assertion did not hold in the final scope");
            } catch (ExecutableSnippetEngine.AssertionCompilationTimeoutException e) {
                return LlmPostProcessor.EvaluationOutcome.compileFailure(e.getMessage());
            } catch (ExecutableSnippetEngine.AssertionEvaluationTimeoutException e) {
                return LlmPostProcessor.EvaluationOutcome.observedFailure(e.getMessage());
            } catch (ExecutableSnippetEngine.SnippetCompilationException e) {
                return e.isInfrastructureFailure()
                        ? infrastructureFailure(e)
                        : LlmPostProcessor.EvaluationOutcome.compileFailure(e.getMessage());
            } catch (ExecutableSnippetEngine.SnippetEngineRuntimeException | SecurityException e) {
                return infrastructureFailure(e);
            } catch (RuntimeException e) {
                // The assertion expression itself threw while it was evaluated.
                return LlmPostProcessor.EvaluationOutcome.observedFailure(e.getMessage());
            } catch (Throwable e) {
                return LlmPostProcessor.EvaluationOutcome.observedFailure(e.getMessage());
            }
        }

        @Override
        public LlmPostProcessor.EvaluationOutcome compileOnly(
                LlmPostProcessingResponse.AssertionProposal proposal,
                TestCase validationTest,
                LlmPostProcessingReferences references,
                PostProcessingOptions options) {
            if (proposal != null
                    && proposal.getKind() == LlmPostProcessingResponse.AssertionKind.EXPECT_EXCEPTION) {
                return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                        LlmPostProcessingParseResult.DiagnosticCode.UNSUPPORTED_KIND,
                        "EXPECT_EXCEPTION does not use value assertion compilation");
            }
            try {
                TemplateCodeAssertion assertion = LlmPostProcessingEditApplier
                        .toTemplateAssertionForValidation(proposal, references);
                if (assertion == null || validationTest == null || validationTest.size() == 0) {
                    return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                            LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                            "Assertion could not be bound to the test");
                }
                assertion.setStatement(validationTest.getStatement(validationTest.size() - 1));
                Map<String, Type> variableTypes = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> entry : assertion.getBindings().entrySet()) {
                    int position = entry.getValue();
                    if (position < 0 || position >= validationTest.size()) {
                        return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                                LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                                "Assertion binding is outside the test");
                    }
                    VariableReference variable = validationTest.getStatement(position).getReturnValue();
                    if (variable == null) {
                        return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                                LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                                "Assertion binding has no variable");
                    }
                    Class<?> accessibleType = OracleTypeAccessibility.accessibleView(
                            variable.getVariableClass(), options.targetClass());
                    variableTypes.put(entry.getKey(),
                            accessibleType == null ? variable.getType() : accessibleType);
                }
                String renderedAssertion = assertion.render(null);
                if (ExecutableSnippetEngine.INSTANCE.containsForbiddenSourceFqn(renderedAssertion)) {
                    return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                            LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                            "Assertion references a forbidden internal JDK type");
                }
                ExecutableSnippetEngine.INSTANCE.compileAssertion(renderedAssertion,
                        variableTypes,
                        options.assertionPolicy().compileTimeoutMs());
                return LlmPostProcessor.EvaluationOutcome.accepted();
            } catch (ExecutableSnippetEngine.AssertionCompilationTimeoutException e) {
                return LlmPostProcessor.EvaluationOutcome.compileFailure(e.getMessage());
            } catch (ExecutableSnippetEngine.SnippetCompilationException e) {
                return e.isInfrastructureFailure()
                        ? infrastructureFailure(e)
                        : LlmPostProcessor.EvaluationOutcome.compileFailure(e.getMessage());
            } catch (ExecutableSnippetEngine.SnippetEngineRuntimeException | SecurityException e) {
                return infrastructureFailure(e);
            } catch (RuntimeException e) {
                return LlmPostProcessor.EvaluationOutcome.observedFailure(e.getMessage());
            } catch (Throwable e) {
                return LlmPostProcessor.EvaluationOutcome.observedFailure(e.getMessage());
            }
        }

        /** A failure of the evaluation machinery; rewriting the assertion cannot fix it. */
        private static LlmPostProcessor.EvaluationOutcome infrastructureFailure(RuntimeException e) {
            return LlmPostProcessor.EvaluationOutcome.safetyFailure(
                    LlmPostProcessingParseResult.DiagnosticCode.OBSERVED_EXECUTION,
                    "Assertion could not be evaluated: " + e.getMessage());
        }
    }
}
