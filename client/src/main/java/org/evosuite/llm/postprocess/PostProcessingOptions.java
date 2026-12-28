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

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable snapshot of the configuration used by one post-processing phase.
 *
 * <p>The application boundary is the only place where mutable {@link Properties}
 * are read. A running phase keeps and passes this immutable snapshot.</p>
 */
public final class PostProcessingOptions {

    private final Features features;
    private final ContextLimits contextLimits;
    private final AssertionPolicy assertionPolicy;
    private final PhaseBudget phaseBudget;
    private final RepairFallbackPolicy repairFallbackPolicy;
    private final EvidencePolicy evidencePolicy;
    private final List<Path> sourceRoots;
    private final String sourcePath;
    private final String targetClass;
    private final boolean enabled;
    private final Properties.LlmProvider provider;
    private final Properties.OracleMode oracleMode;
    private final boolean exceptionOracleEnabled;
    private final int callTimeoutSeconds;
    private final long minimumFreeMemoryBytes;

    private PostProcessingOptions(Features features, ContextLimits contextLimits,
                                  AssertionPolicy assertionPolicy, PhaseBudget phaseBudget,
                                  RepairFallbackPolicy repairFallbackPolicy, EvidencePolicy evidencePolicy,
                                  List<Path> sourceRoots, String sourcePath,
                                  String targetClass, boolean enabled, Properties.LlmProvider provider,
                                  Properties.OracleMode oracleMode, boolean exceptionOracleEnabled,
                                  int callTimeoutSeconds, long minimumFreeMemoryBytes) {
        this.features = features;
        this.contextLimits = contextLimits;
        this.assertionPolicy = assertionPolicy;
        this.phaseBudget = phaseBudget;
        this.repairFallbackPolicy = repairFallbackPolicy;
        this.evidencePolicy = evidencePolicy == null
                ? new EvidencePolicy(false, false, false, true)
                : evidencePolicy;
        this.sourceRoots = sourceRoots == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(sourceRoots));
        this.sourcePath = sourcePath == null ? "" : sourcePath.trim();
        this.targetClass = targetClass == null ? "" : targetClass;
        this.enabled = enabled;
        this.provider = provider == null ? Properties.LlmProvider.NONE : provider;
        this.oracleMode = oracleMode == null ? Properties.OracleMode.REGRESSION : oracleMode;
        this.exceptionOracleEnabled =
                this.oracleMode == Properties.OracleMode.INTENDED && exceptionOracleEnabled;
        this.callTimeoutSeconds = nonNegative(callTimeoutSeconds);
        this.minimumFreeMemoryBytes = Math.max(0L, minimumFreeMemoryBytes);
    }

    /**
     * Reads the current values of the global {@link Properties} into an immutable snapshot.
     *
     * @return the snapshot of the post-processing configuration
     */
    public static PostProcessingOptions fromProperties() {
        Properties.OracleMode oracleMode = Properties.ORACLE_MODE == null
                ? Properties.OracleMode.REGRESSION
                : Properties.ORACLE_MODE;
        boolean intendedMode = oracleMode == Properties.OracleMode.INTENDED;
        EvidencePolicy evidencePolicy = intendedMode
                ? new EvidencePolicy(
                        Properties.INCLUDE_CLASS_JAVADOC,
                        Properties.INCLUDE_METHOD_JAVADOC,
                        Properties.INCLUDE_METHOD_COMMENTS,
                        Properties.INCLUDE_RUNTIME_EVIDENCE)
                : new EvidencePolicy(false, false, false, true);
        boolean exceptionOracleEnabled = intendedMode && Properties.EXCEPTION_ORACLE_ENABLED;
        return new PostProcessingOptions(
                new Features(Properties.LLM_POSTPROCESSING_ASSERTIONS,
                        Properties.LLM_POSTPROCESSING_TEST_NAMES,
                        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES,
                        Properties.LLM_POSTPROCESSING_COMMENTS,
                        Properties.LLM_POSTPROCESSING_SECTION_BREAKS),
                new ContextLimits(Properties.LLM_POSTPROCESSING_MAX_OBSERVATION_CHARS,
                        Properties.LLM_POSTPROCESSING_MAX_CANDIDATE_FACTS,
                        Properties.LLM_POSTPROCESSING_MAX_CANDIDATE_CHARS,
                        Properties.LLM_POSTPROCESSING_MAX_CALLABLE_CHARS,
                        Properties.LLM_POSTPROCESSING_MAX_COLLECTION_ELEMENTS,
                        Properties.LLM_POSTPROCESSING_MAX_COMMENT_CHARS,
                        Properties.LLM_POSTPROCESSING_MAX_COMMENTS_PER_TEST,
                        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS),
                new AssertionPolicy(Properties.LLM_POSTPROCESSING_MAX_ASSERTIONS_PER_TEST,
                        Properties.LLM_POSTPROCESSING_MAX_CHAIN_DEPTH,
                        Properties.LLM_POSTPROCESSING_CALLABLE_POLICY,
                        Properties.LLM_POSTPROCESSING_ALLOW_CHAINED_CALLS,
                        Properties.LLM_POSTPROCESSING_MAX_CALLABLE_ARGS,
                        Properties.LLM_POSTPROCESSING_MAX_CALLABLE_MEMBERS_PER_TYPE,
                        Properties.LLM_POSTPROCESSING_MAX_CALLABLE_TYPES_PER_TEST,
                        Properties.LLM_POSTPROCESSING_PURE_STATIC_ALLOWLIST,
                        Properties.LLM_POSTPROCESSING_ALLOW_IMMUTABLE_CONSTRUCTORS,
                        Properties.LLM_POSTPROCESSING_IMMUTABLE_TYPES,
                        Properties.LLM_POSTPROCESSING_MAX_EXPRESSION_CHARS,
                        Properties.LLM_POSTPROCESSING_MAX_EXPRESSION_NODES,
                        Properties.LLM_POSTPROCESSING_MAX_CONSTRUCTED_ARRAY_ELEMENTS,
                        Properties.LLM_POSTPROCESSING_MAX_LITERAL_CHARS,
                        Properties.LLM_POSTPROCESSING_ASSERTION_COMPILE_TIMEOUT_MS,
                        Properties.LLM_POSTPROCESSING_ASSERTION_EVAL_TIMEOUT_MS),
                new PhaseBudget(Properties.LLM_POSTPROCESSING_MAX_TESTS,
                        Properties.LLM_POSTPROCESSING_MAX_TOTAL_STATEMENTS,
                        Properties.LLM_POSTPROCESSING_MAX_CALLS,
                        Properties.LLM_POSTPROCESSING_TIMEOUT,
                        Properties.LLM_POSTPROCESSING_ON_INCOMPLETE_MINIMIZATION,
                        Properties.LLM_POSTPROCESSING_LIMITED_MAX_TESTS,
                        Properties.LLM_POSTPROCESSING_LIMITED_MAX_TOTAL_STATEMENTS,
                        Properties.LLM_POSTPROCESSING_LIMITED_MAX_CALLS,
                        Properties.LLM_POSTPROCESSING_SCOPE),
                new RepairFallbackPolicy(Properties.LLM_POSTPROCESSING_ASSERTION_REPAIR_ATTEMPTS > 0,
                        Properties.LLM_POSTPROCESSING_REPAIR_POLICY,
                        Properties.LLM_POSTPROCESSING_ASSERTION_FALLBACK),
                evidencePolicy,
                parsePathList(Properties.LLM_SOURCE_ROOTS),
                Properties.LLM_SOURCE_PATH,
                Properties.TARGET_CLASS,
                Properties.LLM_POSTPROCESSING_ENABLED,
                Properties.LLM_PROVIDER,
                oracleMode,
                exceptionOracleEnabled,
                Properties.LLM_TIMEOUT_SECONDS,
                Properties.MIN_FREE_MEM);
    }

    /**
     * Fresh requests always use the winning treatment.
     */
    public String promptVersion() {
        return LlmPostProcessingProtocol.PRODUCTION_PROMPT_VERSION;
    }

    public int responseSchemaVersion() {
        return LlmPostProcessingProtocol.RESPONSE_SCHEMA_VERSION;
    }

    public Features features() {
        return features;
    }

    public ContextLimits contextLimits() {
        return contextLimits;
    }

    public AssertionPolicy assertionPolicy() {
        return assertionPolicy;
    }

    public PhaseBudget phaseBudget() {
        return phaseBudget;
    }

    public RepairFallbackPolicy repairFallbackPolicy() {
        return repairFallbackPolicy;
    }

    public EvidencePolicy evidencePolicy() {
        return evidencePolicy;
    }

    public List<Path> sourceRoots() {
        return sourceRoots;
    }

    public String sourcePath() {
        return sourcePath;
    }

    public String targetClass() {
        return targetClass;
    }

    public boolean enabled() {
        return enabled;
    }

    public Properties.LlmProvider provider() {
        return provider;
    }

    public Properties.OracleMode oracleMode() {
        return oracleMode;
    }

    public boolean exceptionOracleEnabled() {
        return exceptionOracleEnabled;
    }

    public int callTimeoutSeconds() {
        return callTimeoutSeconds;
    }

    public long minimumFreeMemoryBytes() {
        return minimumFreeMemoryBytes;
    }

    public static final class Features {
        private final boolean assertions;
        private final boolean testNames;
        private final boolean variableNames;
        private final boolean comments;
        private final boolean sectionBreaks;

        /**
         * Creates the feature switches.
         *
         * @param assertions whether assertions are proposed
         * @param testNames whether test names are proposed
         * @param variableNames whether variable names are proposed
         * @param comments whether comments are proposed
         * @param sectionBreaks whether section breaks are proposed
         */
        public Features(boolean assertions, boolean testNames, boolean variableNames,
                        boolean comments, boolean sectionBreaks) {
            this.assertions = assertions;
            this.testNames = testNames;
            this.variableNames = variableNames;
            this.comments = comments;
            this.sectionBreaks = sectionBreaks;
        }

        public boolean assertions() {
            return assertions;
        }

        public boolean testNames() {
            return testNames;
        }

        public boolean variableNames() {
            return variableNames;
        }

        public boolean comments() {
            return comments;
        }

        public boolean sectionBreaks() {
            return sectionBreaks;
        }

        public boolean any() {
            return assertions || testNames || variableNames || comments || sectionBreaks;
        }
    }

    public static final class ContextLimits {
        private final int observationChars;
        private final int candidateFacts;
        private final int candidateChars;
        private final int callableChars;
        private final int collectionElements;
        private final int commentChars;
        private final int commentsPerTest;
        private final int documentationChars;

        public ContextLimits(int observationChars, int candidateFacts, int candidateChars,
                             int callableChars, int collectionElements,
                             int commentChars, int commentsPerTest) {
            this(observationChars, candidateFacts, candidateChars, callableChars,
                    collectionElements, commentChars, commentsPerTest, 0);
        }

        public ContextLimits(int observationChars, int candidateFacts, int candidateChars,
                             int callableChars, int collectionElements,
                             int commentChars, int commentsPerTest, int documentationChars) {
            this.observationChars = nonNegative(observationChars);
            this.candidateFacts = nonNegative(candidateFacts);
            this.candidateChars = nonNegative(candidateChars);
            this.callableChars = nonNegative(callableChars);
            this.collectionElements = nonNegative(collectionElements);
            this.commentChars = nonNegative(commentChars);
            this.commentsPerTest = nonNegative(commentsPerTest);
            this.documentationChars = nonNegative(documentationChars);
        }

        public int observationChars() {
            return observationChars;
        }

        public int candidateFacts() {
            return candidateFacts;
        }

        public int candidateChars() {
            return candidateChars;
        }

        public int callableChars() {
            return callableChars;
        }

        public int collectionElements() {
            return collectionElements;
        }

        public int commentChars() {
            return commentChars;
        }

        public int commentsPerTest() {
            return commentsPerTest;
        }

        public int documentationChars() {
            return documentationChars;
        }
    }

    public static final class AssertionPolicy {
        private final int maxAssertions;
        private final int maxChainDepth;
        private final Properties.LlmPostProcessingCallablePolicy callablePolicy;
        private final boolean allowChainedCalls;
        private final int maxCallableArgs;
        private final int maxCallableMembersPerType;
        private final int maxCallableTypesPerTest;
        private final Set<String> pureStaticAllowlist;
        private final boolean allowImmutableConstructors;
        private final Set<String> immutableTypes;
        private final int maxExpressionChars;
        private final int maxExpressionNodes;
        private final int maxConstructedArrayElements;
        private final int maxLiteralChars;
        private final int compileTimeoutMs;
        private final int evalTimeoutMs;

        /**
         * Creates the policy for assertions; negative limits are treated as zero and a null callable policy as
         * {@code PURE_BOUNDED}.
         *
         * @param maxAssertions the maximum number of assertions per test
         * @param maxChainDepth the maximum depth of member chains in expressions
         * @param callablePolicy the policy that selects which methods expressions may call
         * @param allowChainedCalls whether calls may be chained
         * @param maxCallableArgs the maximum number of arguments of a callable method
         * @param maxCallableMembersPerType the maximum number of callable members per type
         * @param maxCallableTypesPerTest the maximum number of types with callable members per test
         * @param pureStaticAllowlist comma-separated static methods that are known to be pure
         * @param allowImmutableConstructors whether constructors of immutable types may be called
         * @param immutableTypes comma-separated names of immutable types
         * @param maxExpressionChars the maximum number of characters of an expression
         * @param maxExpressionNodes the maximum number of syntax nodes of an expression
         * @param maxConstructedArrayElements the maximum number of elements of an array an expression constructs
         * @param maxLiteralChars the maximum number of characters of a literal
         * @param compileTimeoutMs the timeout for compiling an assertion in milliseconds
         * @param evalTimeoutMs the timeout for evaluating an assertion in milliseconds
         */
        public AssertionPolicy(int maxAssertions, int maxChainDepth,
                               Properties.LlmPostProcessingCallablePolicy callablePolicy,
                               boolean allowChainedCalls, int maxCallableArgs,
                               int maxCallableMembersPerType, int maxCallableTypesPerTest,
                               String pureStaticAllowlist, boolean allowImmutableConstructors,
                               String immutableTypes, int maxExpressionChars, int maxExpressionNodes,
                               int maxConstructedArrayElements, int maxLiteralChars,
                               int compileTimeoutMs, int evalTimeoutMs) {
            this.maxAssertions = nonNegative(maxAssertions);
            this.maxChainDepth = nonNegative(maxChainDepth);
            this.callablePolicy = callablePolicy == null
                    ? Properties.LlmPostProcessingCallablePolicy.PURE_BOUNDED : callablePolicy;
            this.allowChainedCalls = allowChainedCalls;
            this.maxCallableArgs = nonNegative(maxCallableArgs);
            this.maxCallableMembersPerType = nonNegative(maxCallableMembersPerType);
            this.maxCallableTypesPerTest = nonNegative(maxCallableTypesPerTest);
            this.pureStaticAllowlist = parseList(pureStaticAllowlist);
            this.allowImmutableConstructors = allowImmutableConstructors;
            this.immutableTypes = parseList(immutableTypes);
            this.maxExpressionChars = nonNegative(maxExpressionChars);
            this.maxExpressionNodes = nonNegative(maxExpressionNodes);
            this.maxConstructedArrayElements = nonNegative(maxConstructedArrayElements);
            this.maxLiteralChars = nonNegative(maxLiteralChars);
            this.compileTimeoutMs = nonNegative(compileTimeoutMs);
            this.evalTimeoutMs = nonNegative(evalTimeoutMs);
        }

        public int maxAssertions() {
            return maxAssertions;
        }

        public int maxChainDepth() {
            return maxChainDepth;
        }

        public Properties.LlmPostProcessingCallablePolicy callablePolicy() {
            return callablePolicy;
        }

        public boolean allowChainedCalls() {
            return allowChainedCalls;
        }

        public int maxCallableArgs() {
            return maxCallableArgs;
        }

        public int maxCallableMembersPerType() {
            return maxCallableMembersPerType;
        }

        public int maxCallableTypesPerTest() {
            return maxCallableTypesPerTest;
        }

        public Set<String> pureStaticAllowlist() {
            return pureStaticAllowlist;
        }

        public boolean allowImmutableConstructors() {
            return allowImmutableConstructors;
        }

        public Set<String> immutableTypes() {
            return immutableTypes;
        }

        public int maxExpressionChars() {
            return maxExpressionChars;
        }

        public int maxExpressionNodes() {
            return maxExpressionNodes;
        }

        public int maxConstructedArrayElements() {
            return maxConstructedArrayElements;
        }

        public int maxLiteralChars() {
            return maxLiteralChars;
        }

        public int compileTimeoutMs() {
            return compileTimeoutMs;
        }

        public int evalTimeoutMs() {
            return evalTimeoutMs;
        }
    }

    public static final class PhaseBudget {
        private final int maxTests;
        private final int maxTotalStatements;
        private final int maxCalls;
        private final int timeoutSeconds;
        private final Properties.LlmPostProcessingOnIncompleteMinimization incompletePolicy;
        private final int limitedMaxTests;
        private final int limitedMaxTotalStatements;
        private final int limitedMaxCalls;
        private final Properties.LlmPostProcessingScope scope;

        /**
         * Creates the budget of a phase; negative values are treated as zero.
         *
         * @param maxTests the maximum number of tests processed
         * @param maxTotalStatements the maximum number of statements over all processed tests
         * @param maxCalls the maximum number of model calls
         * @param timeoutSeconds the timeout of the phase in seconds
         * @param incompletePolicy the handling of tests whose minimization is incomplete; null skips them
         * @param limitedMaxTests the maximum number of tests in the limited mode
         * @param limitedMaxTotalStatements the maximum number of statements in the limited mode
         * @param limitedMaxCalls the maximum number of model calls in the limited mode
         * @param scope the tests the phase applies to; null selects all tests
         */
        public PhaseBudget(int maxTests, int maxTotalStatements, int maxCalls, int timeoutSeconds,
                           Properties.LlmPostProcessingOnIncompleteMinimization incompletePolicy,
                           int limitedMaxTests, int limitedMaxTotalStatements, int limitedMaxCalls,
                           Properties.LlmPostProcessingScope scope) {
            this.maxTests = nonNegative(maxTests);
            this.maxTotalStatements = nonNegative(maxTotalStatements);
            this.maxCalls = nonNegative(maxCalls);
            this.timeoutSeconds = nonNegative(timeoutSeconds);
            this.incompletePolicy = incompletePolicy == null
                    ? Properties.LlmPostProcessingOnIncompleteMinimization.SKIP : incompletePolicy;
            this.limitedMaxTests = nonNegative(limitedMaxTests);
            this.limitedMaxTotalStatements = nonNegative(limitedMaxTotalStatements);
            this.limitedMaxCalls = nonNegative(limitedMaxCalls);
            this.scope = scope == null ? Properties.LlmPostProcessingScope.ALL_TESTS : scope;
        }

        public int maxTests() {
            return maxTests;
        }

        public int maxTotalStatements() {
            return maxTotalStatements;
        }

        public int maxCalls() {
            return maxCalls;
        }

        public int timeoutSeconds() {
            return timeoutSeconds;
        }

        public Properties.LlmPostProcessingOnIncompleteMinimization incompletePolicy() {
            return incompletePolicy;
        }

        public int limitedMaxTests() {
            return limitedMaxTests;
        }

        public int limitedMaxTotalStatements() {
            return limitedMaxTotalStatements;
        }

        public int limitedMaxCalls() {
            return limitedMaxCalls;
        }

        public Properties.LlmPostProcessingScope scope() {
            return scope;
        }
    }

    public static final class RepairFallbackPolicy {
        private final boolean assertionRepairEnabled;
        private final Properties.LlmPostProcessingRepairPolicy repairPolicy;
        private final Properties.LlmPostProcessingAssertionFallback fallback;

        /**
         * Creates the policy for repairing and replacing rejected assertions; null values select the defaults.
         *
         * @param assertionRepairEnabled whether rejected assertions are sent back to the model for repair
         * @param repairPolicy the repair policy
         * @param fallback the fallback used when repair does not succeed
         */
        public RepairFallbackPolicy(boolean assertionRepairEnabled,
                                    Properties.LlmPostProcessingRepairPolicy repairPolicy,
                                    Properties.LlmPostProcessingAssertionFallback fallback) {
            this.assertionRepairEnabled = assertionRepairEnabled;
            this.repairPolicy = repairPolicy == null
                    ? Properties.LlmPostProcessingRepairPolicy.TARGETED_ONE : repairPolicy;
            this.fallback = fallback == null
                    ? Properties.LlmPostProcessingAssertionFallback.NONE : fallback;
        }

        public boolean assertionRepairEnabled() {
            return assertionRepairEnabled;
        }

        public Properties.LlmPostProcessingRepairPolicy repairPolicy() {
            return repairPolicy;
        }

        public Properties.LlmPostProcessingAssertionFallback fallback() {
            return fallback;
        }
    }

    public static final class EvidencePolicy {
        private final boolean includeClassJavadoc;
        private final boolean includeMethodJavadoc;
        private final boolean includeMethodComments;
        private final boolean includeRuntimeEvidence;

        public EvidencePolicy(boolean includeClassJavadoc, boolean includeMethodJavadoc,
                              boolean includeMethodComments, boolean includeRuntimeEvidence) {
            this.includeClassJavadoc = includeClassJavadoc;
            this.includeMethodJavadoc = includeMethodJavadoc;
            this.includeMethodComments = includeMethodComments;
            this.includeRuntimeEvidence = includeRuntimeEvidence;
        }

        public boolean includeClassJavadoc() {
            return includeClassJavadoc;
        }

        public boolean includeMethodJavadoc() {
            return includeMethodJavadoc;
        }

        public boolean includeMethodComments() {
            return includeMethodComments;
        }

        public boolean includeRuntimeEvidence() {
            return includeRuntimeEvidence;
        }
    }

    private static int nonNegative(int value) {
        return Math.max(0, value);
    }

    private static Set<String> parseList(String value) {
        if (value == null || value.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String item : Arrays.asList(value.split(","))) {
            if (item != null && !item.trim().isEmpty()) {
                result.add(item.trim());
            }
        }
        return Collections.unmodifiableSet(result);
    }

    private static List<Path> parsePathList(String value) {
        if (value == null || value.trim().isEmpty()) {
            return Collections.emptyList();
        }
        Set<Path> result = new LinkedHashSet<>();
        for (String item : value.split(Pattern.quote(File.pathSeparator))) {
            if (item != null && !item.trim().isEmpty()) {
                result.add(Paths.get(item.trim()).normalize());
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(result));
    }
}
