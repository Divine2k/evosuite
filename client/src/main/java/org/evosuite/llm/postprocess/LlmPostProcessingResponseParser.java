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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import org.evosuite.Properties;
import org.evosuite.TestGenerationContext;
import org.evosuite.assertion.CanonicalAssertionRenderer;
import org.evosuite.assertion.TemplateAssertionKind;
import org.evosuite.testcase.execution.ExecutableSnippetEngine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.evosuite.llm.postprocess.LlmPostProcessingExpressionUtils.allowedFields;
import static org.evosuite.llm.postprocess.LlmPostProcessingParseResult.Diagnostic;
import static org.evosuite.llm.postprocess.LlmPostProcessingParseResult.DiagnosticCode;

/**
 * Parser for the versioned unified LLM post-processing edit-plan schema.
 */
public final class LlmPostProcessingResponseParser {

    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern JAVA_TYPE_NAME = Pattern.compile(
            "^[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*$");
    private static final Set<String> ROOT_FIELDS = allowedFields("schemaVersion", "testName", "variableNames",
            "comments", "sectionBreaksAfter", "assertions", "assertionDecision", "noAssertionReason");
    private static final Set<String> EXCEPTION_ROOT_FIELDS = allowedFields("schemaVersion", "testName",
            "variableNames", "comments", "sectionBreaksAfter", "assertions", "assertionDecision",
            "noAssertionReason", "expectedOutcome");
    private static final Set<String> EXPECTED_OUTCOMES = allowedFields("NORMAL", "THROWS", "UNKNOWN");
    private static final Set<String> ASSERTION_DECISIONS = allowedFields("PROPOSED", "NO_SAFE_ORACLE");
    private static final Set<String> NO_ASSERTION_REASONS = allowedFields(
            "NO_STABLE_OBSERVATION", "NO_LEGAL_CALLABLE", "THROWING_TEST", "CANDIDATE_REDUNDANCY",
            "ONLY_SETUP_VALUES", "TRUNCATED_OBSERVATION", "OTHER");
    private static final Set<String> INTENDED_NO_ASSERTION_REASONS = allowedFields(
            "NO_STABLE_OBSERVATION", "NO_LEGAL_CALLABLE", "THROWING_TEST", "CANDIDATE_REDUNDANCY",
            "ONLY_SETUP_VALUES", "TRUNCATED_OBSERVATION", "MISSING_DOCUMENTATION", "OTHER");
    private static final Set<String> INTENDED_EXCEPTION_NO_ASSERTION_REASONS = allowedFields(
            "NO_STABLE_OBSERVATION", "NO_LEGAL_CALLABLE", "CANDIDATE_REDUNDANCY",
            "ONLY_SETUP_VALUES", "TRUNCATED_OBSERVATION", "MISSING_DOCUMENTATION", "OTHER");
    private static final Set<String> ASSERTION_FIELDS = allowedFields("assertionId", "kind", "expected", "actual",
            "delta", "purpose", "intent", "container", "element", "target", "size", "map", "key",
            "candidateId", "value", "expression");
    private static final Set<String> EXCEPTION_ASSERTION_FIELDS = allowedFields("assertionId", "kind", "expected",
            "actual", "delta", "purpose", "intent", "container", "element", "target", "size", "map", "key",
            "candidateId", "value", "expression", "statementId", "exceptionType", "expectedMessage");
    private static final String[] VALUE_ONLY_FIELDS = {
            "expected", "actual", "delta", "container", "element", "target", "size", "map", "key", "candidateId"
    };
    private static final String[] EXCEPTION_ONLY_FIELDS = {
            "statementId", "exceptionType", "expectedMessage"
    };

    private LlmPostProcessingResponseParser() {
        // Utility class.
    }

    static ParseContext context(Set<String> statementIds, Set<String> variableIds,
                                Set<CallableMethod> callableMethods,
                                Set<String> observedCandidateKeys,
                                Set<String> setupInputVariableIds,
                                Map<String, String> variableTypes,
                                Map<String, SelectableCandidate> selectableCandidates,
                                PostProcessingOptions options) {
        return new ParseContext(statementIds, statementIds, variableIds, callableMethods, observedCandidateKeys,
                setupInputVariableIds, variableTypes, selectableCandidates, options);
    }

    static ParseContext context(Set<String> statementIds, Set<String> callableStatementIds,
                                Set<String> variableIds,
                                Set<CallableMethod> callableMethods,
                                Set<String> observedCandidateKeys,
                                Set<String> setupInputVariableIds,
                                Map<String, String> variableTypes,
                                Map<String, SelectableCandidate> selectableCandidates,
                                PostProcessingOptions options) {
        return new ParseContext(statementIds, callableStatementIds, variableIds, callableMethods,
                observedCandidateKeys, setupInputVariableIds, variableTypes, selectableCandidates, options);
    }

    /**
     * Decodes and validates a post-processing response against the ids and callables that the context allows.
     *
     * @param response the raw text of the response
     * @param context the context that describes what the response may refer to
     * @return the proposals found in the response, together with the diagnostics for what was rejected
     * @throws IllegalArgumentException if the context is null
     */
    public static LlmPostProcessingParseResult parse(String response, ParseContext context) {
        if (context == null) {
            throw new IllegalArgumentException("Post-processing parse context must not be null");
        }
        PostProcessingResponseDecoder.DecodeResult decoded =
                PostProcessingResponseDecoder.decode(response);
        if (!decoded.isSuccess()) {
            return LlmPostProcessingParseResult.infrastructureFailure(decoded.getFailureReason());
        }
        JsonNode root = decoded.getRoot();
        ParserState state = new ParserState(context, new LlmPostProcessingResponse());
        Set<String> allowedRootFields = state.isExceptionOracleEnabled()
                ? EXCEPTION_ROOT_FIELDS : ROOT_FIELDS;
        state.reportUnknownFields(root, "", allowedRootFields);
        state.parseBasicEdits(root);
        state.parseExpectedOutcome(root.get("expectedOutcome"));
        state.parseAssertions(root.get("assertions"));
        state.parseAssertionDecision(root.get("assertionDecision"), root.get("noAssertionReason"));
        return LlmPostProcessingParseResult.success(state.response, state.diagnostics,
                proposedCounts(root), state.assertionEntries(rawAssertions(root)));
    }

    private static PostProcessingCounts proposedCounts(JsonNode root) {
        return new PostProcessingCounts(
                root.hasNonNull("testName") ? 1 : 0,
                sizeIfObject(root.get("variableNames")),
                sizeIfArray(root.get("comments")),
                sizeIfArray(root.get("sectionBreaksAfter")),
                sizeIfArray(root.get("assertions")));
    }

    private static List<LlmPostProcessingParseResult.RawAssertion> rawAssertions(JsonNode root) {
        List<LlmPostProcessingParseResult.RawAssertion> result = new ArrayList<>();
        JsonNode assertions = root == null ? null : root.get("assertions");
        if (assertions == null || !assertions.isArray()) {
            return result;
        }
        for (int index = 0; index < assertions.size(); index++) {
            JsonNode assertion = assertions.get(index);
            String assertionId = assertion != null && assertion.isObject()
                    ? textValue(assertion.get("assertionId")) : null;
            String normalizedId = assertionId == null || assertionId.trim().isEmpty()
                    ? null : assertionId.trim();
            Map<String, Object> fields = assertion != null && assertion.isObject()
                    ? JSON_MAPPER.convertValue(assertion, LinkedHashMap.class)
                    : Collections.<String, Object>emptyMap();
            result.add(new LlmPostProcessingParseResult.RawAssertion(
                    index, normalizedId, assertion.toString(),
                    fields));
        }
        return result;
    }

    private static int sizeIfObject(JsonNode node) {
        return node != null && node.isObject() ? node.size() : 0;
    }

    private static int sizeIfArray(JsonNode node) {
        return node != null && node.isArray() ? node.size() : 0;
    }

    private static String textValue(JsonNode node) {
        return node == null || node.isNull() || !node.isTextual() ? null : node.asText();
    }

    public static final class ParseContext {
        private final Set<String> statementIds;
        private final Set<String> callableStatementIds;
        private final Set<String> variableIds;
        private final Set<CallableMethod> callableMethods;
        private final Set<String> observedCandidateKeys;
        private final Set<String> setupInputVariableIds;
        private final Map<String, String> variableTypes;
        private final Map<String, SelectableCandidate> selectableCandidates;
        private final PostProcessingOptions options;

        private ParseContext(Set<String> statementIds, Set<String> callableStatementIds,
                             Set<String> variableIds,
                             Set<CallableMethod> callableMethods,
                             Set<String> observedCandidateKeys,
                             Set<String> setupInputVariableIds,
                             Map<String, String> variableTypes,
                             Map<String, SelectableCandidate> selectableCandidates,
                             PostProcessingOptions options) {
            this.statementIds = copy(statementIds);
            this.callableStatementIds = copy(callableStatementIds);
            this.variableIds = copy(variableIds);
            this.callableMethods = copy(callableMethods);
            this.observedCandidateKeys = copy(observedCandidateKeys);
            this.setupInputVariableIds = copy(setupInputVariableIds);
            this.variableTypes = copyMap(variableTypes);
            this.selectableCandidates = copyMap(selectableCandidates);
            if (options == null) {
                throw new IllegalArgumentException("Production parse context requires options");
            }
            this.options = options;
        }

        private static <T> Set<T> copy(Set<T> values) {
            if (values == null || values.isEmpty()) {
                return Collections.emptySet();
            }
            return Collections.unmodifiableSet(new HashSet<>(values));
        }

        private static <K, V> Map<K, V> copyMap(Map<K, V> values) {
            if (values == null || values.isEmpty()) {
                return Collections.emptyMap();
            }
            return Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        boolean knowsStatementIds() {
            return !statementIds.isEmpty();
        }

        boolean knowsVariableIds() {
            return !variableIds.isEmpty();
        }

        boolean hasStatementId(String id) {
            return statementIds.contains(id);
        }

        boolean hasCallableStatementId(String id) {
            return callableStatementIds.contains(id);
        }

        boolean hasVariableId(String id) {
            return variableIds.contains(id);
        }

        String variableType(String variableId) {
            return variableTypes.get(variableId);
        }

        boolean hasObservedCandidateKey(String key) {
            return observedCandidateKeys.contains(key);
        }

        boolean isSetupInputVariableId(String id) {
            return setupInputVariableIds.contains(id);
        }

        PostProcessingOptions options() {
            return options;
        }

        Set<CallableMethod> callableMethods() {
            return callableMethods;
        }
    }

    public static final class SelectableCandidate {
        private final LlmPostProcessingResponse.AssertionKind kind;
        private final String expected;
        private final String actual;
        private final String delta;

        /**
         * Creates a candidate assertion that the response may select.
         *
         * @param kind the kind of the assertion
         * @param expected the expected expression
         * @param actual the actual expression
         * @param delta the delta for floating-point comparisons, may be null
         */
        public SelectableCandidate(LlmPostProcessingResponse.AssertionKind kind, String expected,
                                   String actual, String delta) {
            this.kind = kind;
            this.expected = expected;
            this.actual = actual;
            this.delta = delta;
        }

        public LlmPostProcessingResponse.AssertionKind getKind() {
            return kind;
        }

        public String getExpected() {
            return expected;
        }

        public String getActual() {
            return actual;
        }

        public String getDelta() {
            return delta;
        }

        String canonicalKey() {
            return canonicalKey(kind, expected, actual, delta);
        }

        static String canonicalKey(LlmPostProcessingResponse.AssertionKind kind,
                                   String expected, String actual, String delta) {
            return kind.name()
                    + "|" + normalize(expected)
                    + "|" + normalize(actual)
                    + "|" + normalize(delta);
        }

        /** Removes all whitespace, so that formatting does not distinguish two expressions. */
        static String normalize(String expression) {
            return expression == null ? "" : WHITESPACE.matcher(expression).replaceAll("");
        }

    }

    public static final class CallableMethod {
        private final String receiverId;
        private final String ownerType;
        private final String canonicalOwnerType;
        private final String methodName;
        private final int argumentCount;
        private final JvmMethodDescriptor signature;
        private final String returnType;

        public CallableMethod(String receiverId, String methodName, int argumentCount) {
            this(receiverId, null, methodName, argumentCount, null);
        }

        public CallableMethod(String receiverId, String methodName, int argumentCount, String returnType) {
            this(receiverId, null, methodName, argumentCount, returnType);
        }

        /**
         * Creates a callable method that is identified by its number of arguments.
         *
         * @param receiverId the id of the receiver variable
         * @param ownerType the declaring type of the method
         * @param methodName the name of the method
         * @param argumentCount the number of arguments
         * @param returnType the return type of the method
         */
        public CallableMethod(String receiverId, String ownerType, String methodName, int argumentCount,
                              String returnType) {
            this.receiverId = receiverId;
            this.ownerType = ownerType;
            this.canonicalOwnerType = ExprType.canonicalRawName(ownerType);
            this.methodName = methodName;
            this.argumentCount = argumentCount;
            this.signature = null;
            this.returnType = returnType;
        }

        /**
         * Creates a callable method that is identified by its JVM descriptor.
         *
         * @param receiverId the id of the receiver variable
         * @param ownerType the declaring type of the method
         * @param methodName the name of the method
         * @param descriptor the JVM descriptor of the method
         * @param returnType the return type of the method
         */
        public CallableMethod(String receiverId, String ownerType, String methodName, String descriptor,
                              String returnType) {
            this.receiverId = receiverId;
            this.ownerType = ownerType;
            this.canonicalOwnerType = ExprType.canonicalRawName(ownerType);
            this.methodName = methodName;
            this.signature = JvmMethodDescriptor.parse(descriptor);
            this.argumentCount = signature == null ? 0 : signature.argumentCount();
            this.returnType = returnType;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof CallableMethod)) {
                return false;
            }
            CallableMethod that = (CallableMethod) other;
            return argumentCount == that.argumentCount
                    && java.util.Objects.equals(receiverId, that.receiverId)
                    && java.util.Objects.equals(canonicalOwnerType, that.canonicalOwnerType)
                    && java.util.Objects.equals(methodName, that.methodName)
                    && java.util.Objects.equals(signatureText(), that.signatureText());
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(receiverId, canonicalOwnerType, methodName, argumentCount,
                    signatureText());
        }

        private String signatureText() {
            return signature == null ? null : signature.descriptor();
        }

        String receiverId() {
            return receiverId;
        }

        String ownerType() {
            return ownerType;
        }

        String canonicalOwnerType() {
            return canonicalOwnerType;
        }

        String methodName() {
            return methodName;
        }

        int argumentCount() {
            return argumentCount;
        }

        JvmMethodDescriptor signatureDescriptor() {
            return signature;
        }

        String returnType() {
            return returnType;
        }
    }

    private static final class ParserState {
        private final ParseContext context;
        private final LlmPostProcessingResponse response;
        private final PostProcessingOptions options;
        private final PostProcessingExpressionTypeResolver expressionTypes;
        private final PostProcessingCallablePolicy callablePolicy;
        private final PostProcessingOperandPolicy operandPolicy;
        private final PostProcessingExpressionSafetyPolicy expressionSafety;
        private final java.util.List<Diagnostic> diagnostics = new java.util.ArrayList<>();
        private final Map<Integer, LlmPostProcessingResponse.AssertionProposal> acceptedAssertions
                = new LinkedHashMap<>();
        private int currentAssertionIndex = -1;
        private String currentAssertionId;
        private boolean hasAcceptedExceptionAssertion;
        private boolean hasAcceptedValueAssertion;

        private ParserState(ParseContext context, LlmPostProcessingResponse response) {
            this.context = context;
            this.response = response;
            this.options = context.options();
            this.expressionTypes = new PostProcessingExpressionTypeResolver(context, this::resolveMethodCallType);
            this.callablePolicy = new PostProcessingCallablePolicy(context, options, expressionTypes::resolve);
            this.operandPolicy = new PostProcessingOperandPolicy(expressionTypes);
            this.expressionSafety = new PostProcessingExpressionSafetyPolicy(context, options);
        }

        private PostProcessingOptions options() {
            return options;
        }

        private void parseBasicEdits(JsonNode root) {
            PostProcessingEditValidator.validate(root, context, response, diagnostics);
        }

        private void parseExpectedOutcome(JsonNode outcomeNode) {
            if (!isExceptionOracleEnabled() || outcomeNode == null || outcomeNode.isNull()) {
                return;
            }
            String outcome = text(outcomeNode);
            if (outcome == null || !EXPECTED_OUTCOMES.contains(outcome.trim())) {
                diagnostic(DiagnosticCode.INVALID_FIELD, "expectedOutcome",
                        "expectedOutcome must be NORMAL, THROWS, or UNKNOWN");
                return;
            }
            response.setExpectedOutcome(outcome.trim());
        }

        private void parseAssertions(JsonNode node) {
            if (node == null || node.isNull()) {
                return;
            }
            if (!node.isArray()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, "assertions", "assertions must be an array");
                return;
            }
            Set<String> allowedAssertionFields = isExceptionOracleEnabled()
                    ? EXCEPTION_ASSERTION_FIELDS : ASSERTION_FIELDS;
            Set<String> assertionIds = new LinkedHashSet<>();
            Set<String> assertionKeys = new LinkedHashSet<>();
            int accepted = 0;
            for (int i = 0; i < node.size(); i++) {
                currentAssertionIndex = i;
                currentAssertionId = null;
                String path = "assertions[" + i + "]";
                if (accepted >= options().assertionPolicy().maxAssertions()) {
                    diagnostic(DiagnosticCode.LIMIT_EXCEEDED, path, "Assertion limit exceeded");
                    break;
                }
                JsonNode entry = node.get(i);
                if (entry == null || !entry.isObject()) {
                    diagnostic(DiagnosticCode.INVALID_FIELD, path, "Assertion entry must be an object");
                    continue;
                }
                entry = normalizeAssertionEntry(entry);
                reportUnknownFields(entry, path, allowedAssertionFields);
                String assertionId = text(entry.get("assertionId"));
                if (assertionId == null || assertionId.trim().isEmpty()) {
                    diagnostic(DiagnosticCode.INVALID_FIELD, path + ".assertionId",
                            "assertionId must be a non-empty string");
                    continue;
                }
                assertionId = assertionId.trim();
                currentAssertionId = assertionId;
                if (!assertionIds.add(assertionId)) {
                    diagnostic(DiagnosticCode.DUPLICATE, path + ".assertionId",
                            "Duplicate assertion ID: " + assertionId);
                    continue;
                }
                String candidateId = text(entry.get("candidateId"));
                boolean selectedCandidate = candidateId != null && !candidateId.trim().isEmpty();
                boolean parsed;
                if (selectedCandidate) {
                    SelectableCandidate candidate = context.selectableCandidates.get(candidateId.trim());
                    if (candidate == null) {
                        diagnostic(DiagnosticCode.UNKNOWN_ID, path + ".candidateId",
                                "Unknown candidate ID: " + candidateId.trim());
                        continue;
                    }
                    parsed = parseSelectedCandidate(entry, path, assertionId, candidate, candidateId.trim());
                } else {
                    parsed = parseSynthesizedAssertion(entry, path, assertionId, assertionKeys);
                }
                if (parsed) {
                    acceptedAssertions.put(i, response.getAssertions()
                            .get(response.getAssertions().size() - 1));
                    accepted++;
                }
            }
            currentAssertionIndex = -1;
            currentAssertionId = null;
        }

        private List<LlmPostProcessingParseResult.AssertionParseEntry> assertionEntries(
                List<LlmPostProcessingParseResult.RawAssertion> rawAssertions) {
            Map<Integer, List<Diagnostic>> diagnosticsByIndex = new LinkedHashMap<>();
            for (Diagnostic diagnostic : diagnostics) {
                if (diagnostic != null && diagnostic.getAssertionIndex() >= 0) {
                    diagnosticsByIndex.computeIfAbsent(diagnostic.getAssertionIndex(),
                            ignored -> new ArrayList<>()).add(diagnostic);
                }
            }
            List<LlmPostProcessingParseResult.AssertionParseEntry> result = new ArrayList<>();
            for (LlmPostProcessingParseResult.RawAssertion raw : rawAssertions) {
                result.add(new LlmPostProcessingParseResult.AssertionParseEntry(
                        raw, acceptedAssertions.get(raw.getIndex()),
                        diagnosticsByIndex.get(raw.getIndex())));
            }
            return result;
        }

        private boolean parseSelectedCandidate(JsonNode entry, String path, String assertionId,
                                               SelectableCandidate candidate, String candidateId) {
            if (!validateValueAssertionAllowedByOutcome(path)) {
                return false;
            }
            String rawKind = text(entry.get("kind"));
            if (rawKind != null && "EXPECT_EXCEPTION".equals(rawKind.trim())) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path + ".kind",
                        "Selected candidates cannot use EXPECT_EXCEPTION");
                return false;
            }
            if (isExceptionOracleEnabled()
                    && !rejectForbiddenFields(entry, path, EXCEPTION_ONLY_FIELDS, candidate.kind.name())) {
                return false;
            }
            if (!hasCompatibleOperands(candidate.kind, candidate.expected, candidate.actual,
                    candidate.delta, path)
                    || !canRenderCanonicalAssertion(candidate.kind, candidate.expected,
                    candidate.actual, candidate.delta, path)) {
                return false;
            }
            String intent = parseAssertionIntent(entry.get("intent"), path + ".intent");
            if (intent == null) {
                return false;
            }
            String purpose = parseAssertionPurpose(entry, path);
            response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                    assertionId, candidate.kind, candidate.expected, candidate.actual,
                    candidate.delta, purpose, intent, candidateId));
            hasAcceptedValueAssertion = true;
            return true;
        }

        private boolean parseSynthesizedAssertion(JsonNode entry, String path, String assertionId,
                                                  Set<String> assertionKeys) {
            LlmPostProcessingResponse.AssertionKind kind = parseKind(entry.get("kind"), path + ".kind");
            if (kind == null) {
                return false;
            }
            if (PostProcessingAssertionKindRules.isExceptionKind(kind)) {
                return parseExceptionAssertion(entry, path, assertionId);
            }
            if (!validateValueAssertionAllowedByOutcome(path) || !hasValidOperandShape(kind, entry, path)) {
                return false;
            }
            ExpressionParseResult expectedResult = expression(
                    PostProcessingAssertionKindRules.expectedNode(kind, entry),
                    path + PostProcessingAssertionKindRules.expectedPathSuffix(kind),
                    PostProcessingAssertionKindRules.requiresExpected(kind));
            ExpressionParseResult actualResult = expression(
                    PostProcessingAssertionKindRules.actualNode(kind, entry),
                    path + PostProcessingAssertionKindRules.actualPathSuffix(kind),
                    PostProcessingAssertionKindRules.requiresActual(kind));
            ExpressionParseResult deltaResult = expression(entry.get("delta"), path + ".delta", false);
            String expected = expectedResult.value;
            String actual = actualResult.value;
            String delta = deltaResult.value;
            if (!expectedResult.valid || !actualResult.valid || !deltaResult.valid
                    || (PostProcessingAssertionKindRules.requiresExpected(kind) && expected == null)
                    || (PostProcessingAssertionKindRules.requiresActual(kind) && actual == null)) {
                return false;
            }
            ExprType originalExpectedType = resolveExpressionType(expected);
            ExprType originalActualType = resolveExpressionType(actual);
            expected = canonicalSpecialFloatingLiteral(expected, originalActualType);
            actual = canonicalSpecialFloatingLiteral(actual, originalExpectedType);
            String intent = parseAssertionIntent(entry.get("intent"), path + ".intent");
            if (intent == null) {
                return false;
            }
            if (delta == null && (kind == LlmPostProcessingResponse.AssertionKind.EQUALS
                    || kind == LlmPostProcessingResponse.AssertionKind.NOT_EQUALS)) {
                delta = defaultFloatingDelta(expected, actual);
            }
            if (!hasCompatibleOperands(kind, expected, actual, delta, path)
                    || !canRenderCanonicalAssertion(kind, expected, actual, delta, path)) {
                return false;
            }
            String assertionKey = SelectableCandidate.canonicalKey(kind, expected, actual, delta);
            if (!assertionKeys.add(assertionKey)) {
                diagnostic(DiagnosticCode.DUPLICATE, path, "Duplicate assertion expression");
                return false;
            }
            if (context.hasObservedCandidateKey(assertionKey)) {
                diagnostic(DiagnosticCode.DUPLICATE, path,
                        "Assertion duplicates an EvoSuite-observed candidate fact");
                return false;
            }
            if (isDirectSetupInputAssertion(kind, expected, actual)) {
                diagnostic(DiagnosticCode.DUPLICATE, path,
                        "Assertion directly restates an immutable setup input");
                return false;
            }
            if (isObviousTautology(kind, expected, actual)) {
                diagnostic(DiagnosticCode.DUPLICATE, path, "Assertion is an obvious tautology");
                return false;
            }
            String purpose = parseAssertionPurpose(entry, path);
            response.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                    assertionId, kind, expected, actual, delta, purpose, intent,
                    null));
            hasAcceptedValueAssertion = true;
            return true;
        }

        private boolean parseExceptionAssertion(JsonNode entry, String path, String assertionId) {
            if (!validateExceptionAssertionAllowedByOutcome(path)) {
                return false;
            }
            boolean valid = hasValidOperandShape(LlmPostProcessingResponse.AssertionKind.EXPECT_EXCEPTION,
                    entry, path);
            String statementId = parseExceptionStatementId(entry.get("statementId"), path + ".statementId");
            String exceptionType = parseExceptionType(entry.get("exceptionType"), path + ".exceptionType");
            ExpressionParseResult expectedMessage = parseExpectedMessage(
                    entry.get("expectedMessage"), path + ".expectedMessage");
            String intent = parseAssertionIntent(entry.get("intent"), path + ".intent");
            if (!valid || statementId == null || exceptionType == null
                    || !expectedMessage.valid || intent == null) {
                return false;
            }
            String purpose = parseAssertionPurpose(entry, path);
            response.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                    assertionId, statementId, exceptionType, expectedMessage.value, purpose, intent));
            hasAcceptedExceptionAssertion = true;
            return true;
        }

        private boolean validateValueAssertionAllowedByOutcome(String path) {
            if (!isExceptionOracleEnabled()) {
                return true;
            }
            String expectedOutcome = response.getExpectedOutcome();
            if ("THROWS".equals(expectedOutcome)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Value assertions are not allowed when expectedOutcome is THROWS",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return false;
            }
            if ("UNKNOWN".equals(expectedOutcome)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Assertions are not allowed when expectedOutcome is UNKNOWN",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return false;
            }
            if (hasAcceptedExceptionAssertion) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Value assertions cannot be combined with EXPECT_EXCEPTION",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return false;
            }
            return true;
        }

        private boolean validateExceptionAssertionAllowedByOutcome(String path) {
            String expectedOutcome = response.getExpectedOutcome();
            if ("NORMAL".equals(expectedOutcome)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "EXPECT_EXCEPTION is not allowed when expectedOutcome is NORMAL",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return false;
            }
            if ("UNKNOWN".equals(expectedOutcome)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Assertions are not allowed when expectedOutcome is UNKNOWN",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return false;
            }
            if (hasAcceptedExceptionAssertion) {
                diagnostic(DiagnosticCode.LIMIT_EXCEEDED, path,
                        "At most one EXPECT_EXCEPTION assertion is allowed per test");
                return false;
            }
            if (hasAcceptedValueAssertion) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "EXPECT_EXCEPTION cannot be combined with value assertions",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return false;
            }
            return true;
        }

        private String parseExceptionStatementId(JsonNode node, String path) {
            String statementId = text(node);
            if (statementId == null || statementId.trim().isEmpty()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "statementId must be a non-empty string");
                return null;
            }
            statementId = statementId.trim();
            if (!context.hasStatementId(statementId)) {
                diagnostic(DiagnosticCode.UNKNOWN_ID, path, "Unknown statement ID: " + statementId);
                return null;
            }
            if (!context.hasCallableStatementId(statementId)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "statementId must refer to a method or constructor call: " + statementId);
                return null;
            }
            return statementId;
        }

        private String parseExceptionType(JsonNode node, String path) {
            String rawName = text(node);
            if (rawName == null || rawName.trim().isEmpty()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "exceptionType must be a non-empty Throwable class name");
                return null;
            }
            rawName = rawName.trim();
            if (!JAVA_TYPE_NAME.matcher(rawName).matches()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "exceptionType must be a valid Java Throwable class name");
                return null;
            }
            if (ExecutableSnippetEngine.isForbiddenSourceFqn(rawName)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "exceptionType references a forbidden internal JDK class: " + rawName,
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return null;
            }
            Class<?> resolved = resolveExceptionClass(rawName);
            if (resolved == null) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "exceptionType could not be resolved as a Throwable class on the test classpath: "
                                + rawName);
                return null;
            }
            String canonicalName = resolved.getCanonicalName();
            if (canonicalName == null || resolved.isArray() || resolved.isPrimitive()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "exceptionType must be a named Throwable class: " + rawName);
                return null;
            }
            if (ExecutableSnippetEngine.isForbiddenSourceFqn(resolved.getName())
                    || ExecutableSnippetEngine.isForbiddenSourceFqn(canonicalName)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "exceptionType references a forbidden internal JDK class: " + canonicalName,
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return null;
            }
            if (!Throwable.class.isAssignableFrom(resolved)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "exceptionType must be a java.lang.Throwable subtype: " + canonicalName);
                return null;
            }
            if (!OracleTypeAccessibility.isAccessible(resolved, options().targetClass())) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "exceptionType is not accessible from the target test package: " + canonicalName);
                return null;
            }
            return canonicalName;
        }

        private ExpressionParseResult parseExpectedMessage(JsonNode node, String path) {
            if (node == null || node.isNull()) {
                return ExpressionParseResult.missing();
            }
            if (!node.isTextual()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path, "expectedMessage must be a string");
                return ExpressionParseResult.invalid();
            }
            String message = node.asText();
            if (message.trim().isEmpty()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path, "expectedMessage must not be blank");
                return ExpressionParseResult.invalid();
            }
            int maxLiteralChars = options().assertionPolicy().maxLiteralChars();
            if (maxLiteralChars > 0 && message.length() > maxLiteralChars) {
                diagnostic(DiagnosticCode.LIMIT_EXCEEDED, path,
                        "expectedMessage exceeds maximum literal length");
                return ExpressionParseResult.invalid();
            }
            return ExpressionParseResult.valid(message);
        }

        private Class<?> resolveExceptionClass(String rawName) {
            String targetPackage = targetPackageName();
            if (rawName.contains(".")) {
                Class<?> direct = loadClassWithNestedFallback(rawName);
                if (direct != null) {
                    return direct;
                }
                if (!targetPackage.isEmpty()) {
                    return loadClassWithNestedFallback(targetPackage + "." + rawName);
                }
                return null;
            }
            if (!targetPackage.isEmpty()) {
                Class<?> inTargetPackage = loadClass(targetPackage + "." + rawName);
                if (inTargetPackage != null) {
                    return inTargetPackage;
                }
            }
            Class<?> inJavaLang = loadClass("java.lang." + rawName);
            if (inJavaLang != null) {
                return inJavaLang;
            }
            return loadClass(rawName);
        }

        private Class<?> loadClassWithNestedFallback(String dottedName) {
            Class<?> direct = loadClass(dottedName);
            if (direct != null) {
                return direct;
            }
            String candidate = dottedName;
            int lastDot = candidate.lastIndexOf('.');
            while (lastDot > 0) {
                candidate = candidate.substring(0, lastDot) + '$' + candidate.substring(lastDot + 1);
                Class<?> nested = loadClass(candidate);
                if (nested != null) {
                    return nested;
                }
                lastDot = candidate.lastIndexOf('.');
            }
            return null;
        }

        private Class<?> loadClass(String binaryName) {
            ClassLoader sutLoader = null;
            try {
                sutLoader = TestGenerationContext.getInstance().getClassLoaderForSUT();
            } catch (Throwable ignored) {
                sutLoader = null;
            }
            Class<?> loaded = tryLoadClass(binaryName, sutLoader);
            if (loaded != null) {
                return loaded;
            }
            ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
            if (contextLoader != sutLoader) {
                loaded = tryLoadClass(binaryName, contextLoader);
                if (loaded != null) {
                    return loaded;
                }
            }
            ClassLoader ownLoader = LlmPostProcessingResponseParser.class.getClassLoader();
            if (ownLoader != sutLoader && ownLoader != contextLoader) {
                return tryLoadClass(binaryName, ownLoader);
            }
            return null;
        }

        private Class<?> tryLoadClass(String binaryName, ClassLoader loader) {
            if (loader == null) {
                return null;
            }
            try {
                return Class.forName(binaryName, false, loader);
            } catch (ClassNotFoundException | LinkageError | SecurityException ignored) {
                return null;
            }
        }

        private String targetPackageName() {
            String targetClass = options().targetClass();
            if (targetClass == null || targetClass.isEmpty()) {
                return "";
            }
            int lastDot = targetClass.lastIndexOf('.');
            return lastDot < 0 ? "" : targetClass.substring(0, lastDot);
        }

        private String parseAssertionPurpose(JsonNode entry, String path) {
            String purpose = sanitizeComment(text(entry.get("purpose")));
            if (purpose != null && purpose.length() > options().contextLimits().commentChars()) {
                diagnostic(DiagnosticCode.LIMIT_EXCEEDED, path + ".purpose",
                        "Assertion purpose is too long");
                return null;
            }
            return purpose;
        }

        private void parseAssertionDecision(JsonNode decisionNode, JsonNode reasonNode) {
            String decision = text(decisionNode);
            String reason = text(reasonNode);
            if (decisionNode != null && !decisionNode.isNull()
                    && (decision == null || !ASSERTION_DECISIONS.contains(decision.trim()))) {
                diagnostic(DiagnosticCode.INVALID_FIELD, "assertionDecision",
                        "assertionDecision must be PROPOSED or NO_SAFE_ORACLE");
                decision = null;
            }
            Set<String> allowedNoAssertionReasons = isExceptionOracleEnabled()
                    ? INTENDED_EXCEPTION_NO_ASSERTION_REASONS
                    : (isIntendedMode() ? INTENDED_NO_ASSERTION_REASONS : NO_ASSERTION_REASONS);
            if (reasonNode != null && !reasonNode.isNull()
                    && (reason == null || !allowedNoAssertionReasons.contains(reason.trim()))) {
                diagnostic(DiagnosticCode.INVALID_FIELD, "noAssertionReason",
                        "Unknown noAssertionReason");
                reason = null;
            }
            if (decision != null) {
                decision = decision.trim();
            }
            if (reason != null) {
                reason = reason.trim();
            }
            if (!response.getAssertions().isEmpty() && "NO_SAFE_ORACLE".equals(decision)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, "assertionDecision",
                        "NO_SAFE_ORACLE cannot accompany accepted assertions");
                decision = null;
                reason = null;
            } else if (response.getAssertions().isEmpty() && "PROPOSED".equals(decision)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, "assertionDecision",
                        "PROPOSED requires at least one accepted assertion");
                decision = null;
            }
            if (!"NO_SAFE_ORACLE".equals(decision) && reason != null) {
                diagnostic(DiagnosticCode.INVALID_FIELD, "noAssertionReason",
                        "noAssertionReason is only valid with NO_SAFE_ORACLE");
                reason = null;
            }
            response.setAssertionDecision(decision);
            response.setNoAssertionReason(reason);
        }

        private JsonNode normalizeAssertionEntry(JsonNode original) {
            ObjectNode entry = ((ObjectNode) original).deepCopy();
            String rawKind = text(entry.get("kind"));
            String kind = rawKind == null ? null : rawKind.trim();
            if (!entry.has("actual") && entry.has("expression")) {
                entry.set("actual", entry.get("expression"));
            }
            if (entry.has("value")) {
                if (!entry.has("expected") && entry.has("actual")
                        && ("EQUALS".equals(kind) || "NOT_EQUALS".equals(kind)
                        || "SAME".equals(kind) || "NOT_SAME".equals(kind))) {
                    entry.set("expected", entry.get("value"));
                } else if (!entry.has("actual")) {
                    entry.set("actual", entry.get("value"));
                }
            }
            entry.remove("value");
            entry.remove("expression");
            if ("TRUE".equals(kind) || "FALSE".equals(kind) || "NULL".equals(kind)
                    || "NOT_NULL".equals(kind) || "IS_EMPTY".equals(kind)) {
                entry.remove("expected");
            }
            for (String field : new String[]{"expected", "actual", "delta", "container", "element",
                    "target", "size", "map", "key"}) {
                JsonNode value = entry.get(field);
                if (value != null && (value.isNumber() || value.isBoolean())) {
                    entry.put(field, value.asText());
                } else if (value != null && value.isNull() && "expected".equals(field)
                        && !"EXPECT_EXCEPTION".equals(kind)) {
                    entry.put(field, "null");
                }
            }
            return entry;
        }

        private String defaultFloatingDelta(String expected, String actual) {
            ExprType expectedType = resolveExpressionType(expected);
            ExprType actualType = resolveExpressionType(actual);
            if (!expectedType.isFloatingPoint() && !actualType.isFloatingPoint()) {
                return null;
            }
            ExprType floatingType = expectedType.isFloatingPoint() ? expectedType : actualType;
            return floatingType.isFloatLike() ? "0.0F" : "0.0D";
        }

        /**
         * Runtime floating values are commonly rendered by libraries as
         * {@code Infinity}, {@code -Infinity}, or {@code NaN}. Those are not
         * Java expressions. Normalize the complete bare token using the other
         * operand's declared type, defaulting to {@code Double} when no type is
         * available.
         */
        private String canonicalSpecialFloatingLiteral(String expression, ExprType inferredType) {
            if (expression == null) {
                return null;
            }
            String token = expression.trim();
            String member;
            if ("Infinity".equals(token) || "+Infinity".equals(token)) {
                member = "POSITIVE_INFINITY";
            } else if ("-Infinity".equals(token)) {
                member = "NEGATIVE_INFINITY";
            } else if ("NaN".equals(token)) {
                member = "NaN";
            } else {
                return expression;
            }
            String owner = inferredType != null && inferredType.isFloatLike() ? "Float" : "Double";
            return owner + "." + member;
        }

        private boolean isIntendedMode() {
            return options().oracleMode() == Properties.OracleMode.INTENDED;
        }

        private boolean isExceptionOracleEnabled() {
            return options().exceptionOracleEnabled();
        }

        private String parseAssertionIntent(JsonNode node, String path) {
            boolean intendedMode = isIntendedMode();
            if (node == null || node.isNull()) {
                return intendedMode ? "INTENDED" : "REGRESSION";
            }
            String intent = text(node);
            if (intent == null || intent.trim().isEmpty()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path, "Assertion intent must be a non-empty string");
                return null;
            }
            intent = intent.trim();
            if (intendedMode) {
                if ("INTENDED".equals(intent) || "SPECIFICATION".equals(intent)) {
                    return "INTENDED";
                }
                if ("REGRESSION".equals(intent)) {
                    return "REGRESSION";
                }
                diagnostic(DiagnosticCode.UNSUPPORTED_KIND, path,
                        "Only INTENDED, SPECIFICATION, or REGRESSION assertion intent is supported in INTENDED mode");
                return null;
            }
            if (!"REGRESSION".equals(intent)) {
                diagnostic(DiagnosticCode.UNSUPPORTED_KIND, path,
                        "Only REGRESSION assertion intent is supported by schema version 2");
                return null;
            }
            return intent;
        }

        private boolean hasCompatibleOperands(LlmPostProcessingResponse.AssertionKind kind, String expected,
                                              String actual, String delta, String path) {
            ExprType actualType = resolveExpressionType(actual);
            ExprType expectedType = resolveExpressionType(expected);
            ExprType deltaType = resolveExpressionType(delta);
            switch (kind) {
                case TRUE:
                case FALSE:
                    if (actualType.isKnown() && !actualType.isBoolean()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".actual",
                                "TRUE/FALSE actual must be boolean-compatible");
                        return false;
                    }
                    return true;
                case NULL:
                case NOT_NULL:
                    if (actualType.isKnown() && !actualType.isReferenceLike()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".actual",
                                "NULL/NOT_NULL actual must be reference-typed");
                        return false;
                    }
                    return true;
                case SAME:
                case NOT_SAME:
                    if ((expectedType.isKnown() && !expectedType.isReferenceLike())
                            || (actualType.isKnown() && !actualType.isReferenceLike())) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path,
                                "SAME/NOT_SAME operands must be reference-typed");
                        return false;
                    }
                    return true;
                case EQUALS:
                case NOT_EQUALS:
                    if (actualType.isArray() || expectedType.isArray()) {
                        return hasCompatibleArrayOperands(kind, expectedType, actualType, path);
                    }
                    if (actualType.isKnown() && expectedType.isKnown()
                            && !areEqualsCompatible(expectedType, actualType)) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path,
                                "EQUALS/NOT_EQUALS operands are not type-compatible");
                        return false;
                    }
                    boolean floating = actualType.isFloatingPoint() || expectedType.isFloatingPoint();
                    boolean bothOperandsKnown = actualType.isKnown() && expectedType.isKnown();
                    if (floating && delta == null) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".delta",
                                "Floating-point equality requires a delta");
                        return false;
                    }
                    if (bothOperandsKnown && !floating && delta != null) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".delta",
                                "Delta is only allowed for floating-point equality");
                        return false;
                    }
                    if (delta != null && deltaType.isKnown() && !deltaType.isNumeric()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".delta", "Delta must be numeric");
                        return false;
                    }
                    if (delta != null && isNegativeNumericLiteral(delta)) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".delta", "Delta must be non-negative");
                        return false;
                    }
                    return true;
                case CONTAINS:
                case NOT_CONTAINS:
                    if (actualType.isKnown() && !actualType.isReferenceLike()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".actual",
                                "CONTAINS/NOT_CONTAINS container must be reference-typed");
                        return false;
                    }
                    return hasCallableForRenderedPredicate(actual, "contains", expected, path + ".actual");
                case SIZE_EQUALS:
                    if (actualType.isKnown() && !actualType.isReferenceLike()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".actual",
                                "SIZE_EQUALS target must be reference-typed");
                        return false;
                    }
                    if (expectedType.isKnown() && !expectedType.isNumericLike()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".expected",
                                "SIZE_EQUALS size must be numeric-compatible");
                        return false;
                    }
                    return hasCallableForRenderedPredicate(actual, "size", null, path + ".actual");
                case MAP_CONTAINS_KEY:
                    if (actualType.isKnown() && !actualType.isReferenceLike()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".actual",
                                "MAP_CONTAINS_KEY map must be reference-typed");
                        return false;
                    }
                    return hasCallableForRenderedPredicate(actual, "containsKey", expected, path + ".actual");
                case IS_EMPTY:
                    if (actualType.isKnown() && !actualType.isReferenceLike()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".actual",
                                "IS_EMPTY target must be reference-typed");
                        return false;
                    }
                    return hasCallableForRenderedPredicate(actual, "isEmpty", null, path + ".actual");
                case GREATER:
                case LESS:
                case GREATER_EQUALS:
                case LESS_EQUALS:
                    if (actualType.isKnown() && !actualType.isNumericLike()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".actual",
                                "Relational operands must be numeric-compatible");
                        return false;
                    }
                    if (expectedType.isKnown() && !expectedType.isNumericLike()) {
                        diagnostic(DiagnosticCode.INVALID_FIELD, path + ".expected",
                                "Relational operands must be numeric-compatible");
                        return false;
                    }
                    return true;
                default:
                    return true;
            }
        }

        private boolean hasCallableForRenderedPredicate(String receiverExpression, String methodName,
                                                        String argumentExpression,
                                                        String path) {
            try {
                Expression parsed = expressionTypes.parse(receiverExpression);
                Expression argument = argumentExpression == null ? null : expressionTypes.parse(argumentExpression);
                if (parsed != null && (argumentExpression == null || argument != null)) {
                    MethodCallExpr renderedCall = new MethodCallExpr(parsed.clone(), methodName);
                    if (argument != null) {
                        renderedCall.addArgument(argument.clone());
                    }
                    if (parsed instanceof NameExpr) {
                        String receiverId = ((NameExpr) parsed).getNameAsString();
                        if (callablePolicy.isCallableMethod(receiverId, null, renderedCall)) {
                            return true;
                        }
                    }
                    ExprType receiverType = resolveExpressionType(parsed);
                    if (receiverType.isKnown()
                            && callablePolicy.isCallableMethod(null, receiverType.typeName, renderedCall)) {
                        return true;
                    }
                }
            } catch (RuntimeException ignored) {
                // Syntax has already been validated by expression().
            }
            diagnostic(DiagnosticCode.INVALID_FIELD, path,
                    "Rendered predicate requires a matching callable member " + methodName);
            return false;
        }

        private boolean hasCompatibleArrayOperands(LlmPostProcessingResponse.AssertionKind kind, ExprType expectedType,
                                                   ExprType actualType, String path) {
            switch (operandPolicy.arrayCompatibility(kind, expectedType, actualType)) {
                case VALID:
                case UNKNOWN_OPERAND:
                    return true;
                case NOT_EQUALS:
                    diagnostic(DiagnosticCode.UNSUPPORTED_KIND, path,
                            "NOT_EQUALS on arrays is unsupported in schema version 2");
                    return false;
                case NOT_ARRAY:
                    diagnostic(DiagnosticCode.INVALID_FIELD, path,
                            "Array equality requires array operands on both sides");
                    return false;
                case MULTI_DIMENSIONAL:
                    diagnostic(DiagnosticCode.INVALID_FIELD, path,
                            "Array equality supports one-dimensional arrays only");
                    return false;
                case COMPONENT_MISMATCH:
                    diagnostic(DiagnosticCode.INVALID_FIELD, path,
                            "Array equality requires matching component types");
                    return false;
                default:
                    return false;
            }
        }

        private boolean canRenderCanonicalAssertion(LlmPostProcessingResponse.AssertionKind kind, String expected,
                                                    String actual, String delta, String path) {
            try {
                ExprType actualType = resolveExpressionType(actual);
                ExprType expectedType = resolveExpressionType(expected);
                boolean arrayEquality = kind == LlmPostProcessingResponse.AssertionKind.EQUALS
                        && delta == null
                        && (actualType.isArray() || expectedType.isArray());
                String rendered = CanonicalAssertionRenderer.forConfiguredFormat().render(
                        TemplateAssertionKind.valueOf(kind.name()), expected, actual, delta,
                        arrayEquality);
                if (rendered == null || rendered.trim().isEmpty()) {
                    diagnostic(DiagnosticCode.INVALID_FIELD, path, "Assertion cannot be rendered");
                    return false;
                }
                return true;
            } catch (RuntimeException e) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Assertion cannot be rendered for the configured output format");
                return false;
            }
        }

        private boolean areEqualsCompatible(ExprType expectedType, ExprType actualType) {
            return operandPolicy.areEqualsCompatible(expectedType, actualType);
        }

        private ExprType resolveExpressionType(String expression) {
            return expressionTypes.resolve(expression);
        }

        private ExprType resolveExpressionType(Expression expression) {
            return expressionTypes.resolve(expression);
        }

        private ExprType resolveMethodCallType(MethodCallExpr methodCall) {
            if (methodCall.getScope().isPresent() && methodCall.getScope().get() instanceof NameExpr) {
                String receiverId = ((NameExpr) methodCall.getScope().get()).getNameAsString();
                String returnType = callablePolicy.callableReturnType(receiverId, null, methodCall);
                if (returnType != null) {
                    return ExprType.fromTypeName(returnType);
                }
            }
            if (methodCall.getScope().isPresent()
                    && options().assertionPolicy().allowChainedCalls()
                    && callablePolicy.isInstanceCallScope(methodCall.getScope().get())) {
                ExprType receiverType = expressionTypes.resolve(methodCall.getScope().get());
                String returnType = callablePolicy.callableReturnType(null, receiverType.typeName, methodCall);
                if (returnType != null) {
                    return ExprType.fromTypeName(returnType);
                }
            }
            if (methodCall.getScope().isPresent()
                    && !callablePolicy.isInstanceCallScope(methodCall.getScope().get())) {
                return callablePolicy.staticMethodReturnType(methodCall.getScope().get().toString(), methodCall);
            }
            return ExprType.unknown();
        }

        private boolean isNegativeNumericLiteral(String expression) {
            return operandPolicy.isNegativeNumericLiteral(expression);
        }

        private boolean isDirectSetupInputAssertion(LlmPostProcessingResponse.AssertionKind kind,
                                                    String expected, String actual) {
            String normalizedActual = SelectableCandidate.normalize(actual);
            String normalizedExpected = SelectableCandidate.normalize(expected);
            if (normalizedActual.isEmpty()) {
                return false;
            }
            if (isDirectSetupInputVariable(normalizedActual)
                    && (normalizedExpected.isEmpty() || isLiteralOrNullExpression(normalizedExpected))) {
                return true;
            }
            return PostProcessingAssertionKindRules.requiresExpected(kind)
                    && isDirectSetupInputVariable(normalizedExpected)
                    && isLiteralOrNullExpression(normalizedActual);
        }

        private boolean isDirectSetupInputVariable(String expression) {
            return context.isSetupInputVariableId(expression);
        }

        private boolean isLiteralOrNullExpression(String expression) {
            Expression parsed = expressionTypes.parse(expression);
            return parsed != null && (parsed.isLiteralExpr() || parsed.isNullLiteralExpr());
        }

        private boolean isObviousTautology(LlmPostProcessingResponse.AssertionKind kind, String expected,
                                           String actual) {
            String normalizedExpected = SelectableCandidate.normalize(expected);
            String normalizedActual = SelectableCandidate.normalize(actual);
            if ((kind == LlmPostProcessingResponse.AssertionKind.EQUALS
                    || kind == LlmPostProcessingResponse.AssertionKind.SAME)
                    && !normalizedExpected.isEmpty()
                    && normalizedExpected.equals(normalizedActual)) {
                return true;
            }
            if (PostProcessingAssertionKindRules.isRelational(kind)
                    && !normalizedExpected.isEmpty()
                    && normalizedExpected.equals(normalizedActual)) {
                // actual OP actual is degenerate: strict forms are always false,
                // non-strict forms are always true. Neither adds value.
                return true;
            }
            if (kind == LlmPostProcessingResponse.AssertionKind.NOT_EQUALS
                    || kind == LlmPostProcessingResponse.AssertionKind.NOT_SAME) {
                return false;
            }
            if ((kind == LlmPostProcessingResponse.AssertionKind.TRUE
                    || kind == LlmPostProcessingResponse.AssertionKind.FALSE)
                    && isSelfComparison(actual, kind == LlmPostProcessingResponse.AssertionKind.TRUE)) {
                return true;
            }
            return false;
        }

        private boolean isSelfComparison(String expression, boolean assertedTrue) {
            Expression parsed = expressionTypes.parse(expression);
            if (!(parsed instanceof BinaryExpr)) {
                return false;
            }
            BinaryExpr binary = (BinaryExpr) parsed;
            if (!SelectableCandidate.normalize(binary.getLeft().toString())
                    .equals(SelectableCandidate.normalize(binary.getRight().toString()))) {
                return false;
            }
            BinaryExpr.Operator operator = binary.getOperator();
            if (assertedTrue) {
                return operator == BinaryExpr.Operator.EQUALS
                        || operator == BinaryExpr.Operator.LESS_EQUALS
                        || operator == BinaryExpr.Operator.GREATER_EQUALS;
            }
            return operator == BinaryExpr.Operator.NOT_EQUALS
                    || operator == BinaryExpr.Operator.LESS
                    || operator == BinaryExpr.Operator.GREATER;
        }

        private boolean hasValidOperandShape(LlmPostProcessingResponse.AssertionKind kind, JsonNode entry,
                                             String path) {
            if (PostProcessingAssertionKindRules.isExceptionKind(kind)) {
                return rejectForbiddenFields(entry, path, VALUE_ONLY_FIELDS, kind.name());
            }
            boolean valid = true;
            if (isForbidden(entry, "expected") && !PostProcessingAssertionKindRules.requiresExpected(kind)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path + ".expected",
                        "expected is not allowed for assertion kind " + kind);
                valid = false;
            }
            if (isForbidden(entry, "actual") && !PostProcessingAssertionKindRules.requiresActual(kind)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path + ".actual",
                        "actual is not allowed for assertion kind " + kind);
                valid = false;
            }
            if (isForbidden(entry, "delta") && !PostProcessingAssertionKindRules.allowsDelta(kind)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path + ".delta",
                        "delta is not allowed for assertion kind " + kind);
                valid = false;
            }
            if (isExceptionOracleEnabled()
                    && !rejectForbiddenFields(entry, path, EXCEPTION_ONLY_FIELDS, kind.name())) {
                valid = false;
            }
            return valid;
        }

        private boolean rejectForbiddenFields(JsonNode entry, String path, String[] fieldNames, String kindName) {
            boolean valid = true;
            for (String field : fieldNames) {
                if (isForbidden(entry, field)) {
                    diagnostic(DiagnosticCode.INVALID_FIELD, path + "." + field,
                            field + " is not allowed for assertion kind " + kindName);
                    valid = false;
                }
            }
            return valid;
        }

        private LlmPostProcessingResponse.AssertionKind parseKind(JsonNode node, String path) {
            String kind = text(node);
            if (kind == null || kind.trim().isEmpty()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path, "Assertion kind must be a non-empty string");
                return null;
            }
            try {
                LlmPostProcessingResponse.AssertionKind parsed =
                        LlmPostProcessingResponse.AssertionKind.valueOf(kind.trim());
                if (parsed == LlmPostProcessingResponse.AssertionKind.EXPECT_EXCEPTION
                        && !isExceptionOracleEnabled()) {
                    diagnostic(DiagnosticCode.UNSUPPORTED_KIND, path,
                            "EXPECT_EXCEPTION is only supported when exception oracles are enabled");
                    return null;
                }
                return parsed;
            } catch (IllegalArgumentException e) {
                diagnostic(DiagnosticCode.UNSUPPORTED_KIND, path, "Unsupported assertion kind: " + kind);
                return null;
            }
        }

        private ExpressionParseResult expression(JsonNode node, String path, boolean required) {
            if (node == null || node.isNull()) {
                if (required) {
                    diagnostic(DiagnosticCode.INVALID_FIELD, path, "Expression is required");
                }
                return required ? ExpressionParseResult.invalid() : ExpressionParseResult.missing();
            }
            if (!node.isTextual()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path, "Expression must be a string");
                return ExpressionParseResult.invalid();
            }
            String expression = node.asText().trim();
            if (expression.isEmpty()) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path, "Expression must be non-empty");
                return ExpressionParseResult.invalid();
            }
            if (expression.endsWith(";")) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path, "Expression must not end with a semicolon");
                return ExpressionParseResult.invalid();
            }
            if (expression.length() > options().assertionPolicy().maxExpressionChars()) {
                diagnostic(DiagnosticCode.LIMIT_EXCEEDED, path, "Expression is too long");
                return ExpressionParseResult.invalid();
            }
            Expression parsed;
            try {
                parsed = StaticJavaParser.parseExpression(expression);
            } catch (RuntimeException e) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path, "Expression is not valid Java syntax");
                return ExpressionParseResult.invalid();
            }
            boolean normalizedVariableAlias = normalizeProposedVariableAliases(parsed);
            if (expressionSafety.exceedsNodeLimit(parsed)) {
                diagnostic(DiagnosticCode.LIMIT_EXCEEDED, path, "Expression AST node limit exceeded");
                return ExpressionParseResult.invalid();
            }
            if (LlmPostProcessingExpressionUtils.containsUnsupportedExpressionConstruct(parsed)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Expression contains unsupported mutation or code block constructs",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return ExpressionParseResult.invalid();
            }
            if (LlmPostProcessingExpressionUtils.containsRawAssertionCall(parsed)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Expression must not contain raw assertion calls",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return ExpressionParseResult.invalid();
            }
            if (LlmPostProcessingExpressionUtils.containsArbitraryToStringCall(parsed)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Expression must not use arbitrary toString() calls",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return ExpressionParseResult.invalid();
            }
            if (callablePolicy.containsDisallowedObjectConstruction(parsed)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Expression contains non-allowlisted object construction",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return ExpressionParseResult.invalid();
            }
            if (expressionSafety.referencesUnknownVariableId(parsed)) {
                diagnostic(DiagnosticCode.UNKNOWN_ID, path, "Expression references an unknown variable ID");
                return ExpressionParseResult.invalid();
            }
            if (callablePolicy.containsDisallowedStaticMethodCall(parsed)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Expression contains a non-allowlisted static method call",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return ExpressionParseResult.invalid();
            }
            if (expressionSafety.exceedsChainDepthLimit(parsed)) {
                diagnostic(DiagnosticCode.LIMIT_EXCEEDED, path, "Expression member-chain depth exceeded");
                return ExpressionParseResult.invalid();
            }
            if (callablePolicy.containsDisallowedInstanceMethodCall(parsed)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Expression contains a non-allowlisted instance method call",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return ExpressionParseResult.invalid();
            }
            if (expressionSafety.exceedsLiteralCharLimit(parsed)) {
                diagnostic(DiagnosticCode.LIMIT_EXCEEDED, path, "Expression literal character limit exceeded");
                return ExpressionParseResult.invalid();
            }
            if (expressionSafety.exceedsConstructedArrayElementLimit(parsed)) {
                diagnostic(DiagnosticCode.LIMIT_EXCEEDED, path, "Constructed array element limit exceeded");
                return ExpressionParseResult.invalid();
            }
            if (expressionSafety.containsDisallowedArrayConstruction(parsed)) {
                diagnostic(DiagnosticCode.INVALID_FIELD, path,
                        "Constructed arrays must be one-dimensional and contain only literal or null elements",
                        LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY);
                return ExpressionParseResult.invalid();
            }
            String value = normalizedVariableAlias ? parsed.toString() : expression;
            expressionTypes.remember(value, parsed);
            return ExpressionParseResult.valid(value);
        }

        private boolean normalizeProposedVariableAliases(Expression expression) {
            if (expression == null || response.getVariableNames().isEmpty()) {
                return false;
            }
            Map<String, String> uniqueAliases = new LinkedHashMap<>();
            Set<String> ambiguousAliases = new LinkedHashSet<>();
            for (Map.Entry<String, String> rename : response.getVariableNames().entrySet()) {
                String variableId = rename.getKey();
                String alias = rename.getValue();
                if (alias == null || alias.equals(variableId)) {
                    continue;
                }
                String previous = uniqueAliases.put(alias, variableId);
                if (previous != null && !previous.equals(variableId)) {
                    ambiguousAliases.add(alias);
                }
            }
            for (String alias : ambiguousAliases) {
                uniqueAliases.remove(alias);
            }
            boolean changed = false;
            for (NameExpr name : expression.findAll(NameExpr.class)) {
                String variableId = uniqueAliases.get(name.getNameAsString());
                if (variableId != null) {
                    name.setName(variableId);
                    changed = true;
                }
            }
            return changed;
        }

        private static final class ExpressionParseResult {
            private final String value;
            private final boolean valid;

            private ExpressionParseResult(String value, boolean valid) {
                this.value = value;
                this.valid = valid;
            }

            private static ExpressionParseResult valid(String value) {
                return new ExpressionParseResult(value, true);
            }

            private static ExpressionParseResult missing() {
                return valid(null);
            }

            private static ExpressionParseResult invalid() {
                return new ExpressionParseResult(null, false);
            }
        }

        private boolean isForbidden(JsonNode entry, String fieldName) {
            JsonNode node = entry.get(fieldName);
            return node != null && !node.isNull();
        }

        private void diagnostic(DiagnosticCode code, String path, String message) {
            diagnostics.add(Diagnostic.withReason(code, path, message, null,
                    currentAssertionIndex, currentAssertionId));
        }

        private void diagnostic(DiagnosticCode code, String path, String message,
                                LlmPostProcessingParseResult.DiagnosticReason reason) {
            diagnostics.add(Diagnostic.withReason(code, path, message, reason,
                    currentAssertionIndex, currentAssertionId));
        }

        private void reportUnknownFields(JsonNode object, String path, Set<String> allowed) {
            if (object == null || !object.isObject()) {
                return;
            }
            Iterator<String> fieldNames = object.fieldNames();
            while (fieldNames.hasNext()) {
                String fieldName = fieldNames.next();
                if (!allowed.contains(fieldName)) {
                    diagnostic(DiagnosticCode.INVALID_FIELD, path.isEmpty() ? fieldName : path + "." + fieldName,
                            "Unknown field: " + fieldName);
                }
            }
        }

        private static String text(JsonNode node) {
            if (node == null || node.isNull() || !node.isTextual()) {
                return null;
            }
            return node.asText();
        }

        private static String sanitizeComment(String text) {
            return PostProcessingTextPolicy.sanitizeComment(text);
        }

    }
}
