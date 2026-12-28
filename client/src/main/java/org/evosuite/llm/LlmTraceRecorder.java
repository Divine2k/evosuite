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
package org.evosuite.llm;

import com.google.gson.Gson;
import org.evosuite.Properties;
import org.evosuite.llm.postprocess.LlmPostProcessingProtocol;
import org.evosuite.llm.prompt.PrefixHash;
import org.evosuite.llm.prompt.PromptContextInfo;
import org.evosuite.llm.prompt.PromptResult;
import org.evosuite.llm.prompt.SystemPromptProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Writes reproducibility traces for LLM interactions in JSONL format.
 */
public class LlmTraceRecorder {

    private static final Logger logger = LoggerFactory.getLogger(LlmTraceRecorder.class);
    private static final Gson GSON = new Gson();
    private static final int TRACE_SCHEMA_VERSION = 4;

    private final LlmConfiguration configuration;
    private final Path traceFile;
    private boolean directoryCreated;

    /** Constructs a trace recorder for the given LLM configuration. */
    public LlmTraceRecorder(LlmConfiguration configuration) {
        this.configuration = configuration;
        this.traceFile = configuration.getTraceDir().resolve("llm-trace.jsonl");
    }

    /** What a call returned, or the error that ended it. */
    public static final class CallOutcome {
        private final String responseText;
        private final int inputTokens;
        private final int cachedInputTokens;
        private final int outputTokens;
        private final long latencyMs;
        private final String parseStatus;
        private final String errorType;

        /**
         * Creates the outcome of a single model call. A {@code null} error type is stored as the empty string.
         */
        public CallOutcome(String responseText, int inputTokens, int cachedInputTokens, int outputTokens,
                           long latencyMs, String parseStatus, String errorType) {
            this.responseText = responseText;
            this.inputTokens = inputTokens;
            this.cachedInputTokens = cachedInputTokens;
            this.outputTokens = outputTokens;
            this.latencyMs = latencyMs;
            this.parseStatus = parseStatus;
            this.errorType = errorType == null ? "" : errorType;
        }
    }

    public static final class PostProcessingAssertionDiagnosticRecord {
        private final int testIndex;
        private final String minimizationStatus;
        private final String minimizationStopCause;
        private final String callKind;
        private final String diagnosticSource;
        private final String diagnosticCode;
        private final String diagnosticPath;
        private final String diagnosticMessage;
        private final String assertionId;
        private final String assertionKind;
        private final String actual;
        private final String expected;
        private final String delta;
        private final String intent;
        private final String placementAfterStatementId;
        private final String purpose;
        private final String assertionSource;
        private final String candidateId;
        private final Map<String, Object> assertionJson;

        /**
         * Creates a diagnostic record with the origin and candidate identifier of the assertion.
         *
         * @param testIndex the index of the test the assertion belongs to
         */
        public PostProcessingAssertionDiagnosticRecord(int testIndex,
                                                       String minimizationStatus,
                                                       String minimizationStopCause,
                                                       String callKind,
                                                       String diagnosticSource,
                                                       String diagnosticCode,
                                                       String diagnosticPath,
                                                       String diagnosticMessage,
                                                       String assertionId,
                                                       String assertionKind,
                                                       String actual,
                                                       String expected,
                                                       String delta,
                                                       String intent,
                                                       String placementAfterStatementId,
                                                       String purpose,
                                                       String assertionSource,
                                                       String candidateId,
                                                       Map<String, Object> assertionJson) {
            this.testIndex = testIndex;
            this.minimizationStatus = minimizationStatus == null ? "" : minimizationStatus;
            this.minimizationStopCause = minimizationStopCause == null ? "" : minimizationStopCause;
            this.callKind = callKind == null ? "" : callKind;
            this.diagnosticSource = diagnosticSource == null ? "" : diagnosticSource;
            this.diagnosticCode = diagnosticCode == null ? "" : diagnosticCode;
            this.diagnosticPath = diagnosticPath == null ? "" : diagnosticPath;
            this.diagnosticMessage = diagnosticMessage == null ? "" : diagnosticMessage;
            this.assertionId = assertionId == null ? "" : assertionId;
            this.assertionKind = assertionKind == null ? "" : assertionKind;
            this.actual = actual == null ? "" : actual;
            this.expected = expected == null ? "" : expected;
            this.delta = delta == null ? "" : delta;
            this.intent = intent == null ? "" : intent;
            this.placementAfterStatementId = placementAfterStatementId == null ? "" : placementAfterStatementId;
            this.purpose = purpose == null ? "" : purpose;
            this.assertionSource = assertionSource == null ? "" : assertionSource;
            this.candidateId = candidateId == null ? "" : candidateId;
            this.assertionJson = assertionJson == null
                    ? Collections.<String, Object>emptyMap()
                    : new LinkedHashMap<>(assertionJson);
        }
    }

    /** Structured lifecycle event for an assertion accepted by post-processing. */
    public static final class PostProcessingAssertionLifecycleRecord {
        private final int testIndex;
        private final String minimizationStatus;
        private final String minimizationStopCause;
        private final String lifecycleState;
        private final String callKind;
        private final String assertionId;
        private final String assertionKind;
        private final String actual;
        private final String expected;
        private final String delta;
        private final String intent;
        private final String placementAfterStatementId;
        private final String placementSite;
        private final String placementExceptionId;
        private final String purpose;
        private final String assertionSource;
        private final String candidateId;
        private final String cutExecutionOutcome;

        public PostProcessingAssertionLifecycleRecord(int testIndex,
                                                      String minimizationStatus,
                                                      String minimizationStopCause,
                                                      String lifecycleState,
                                                      String callKind,
                                                      String assertionId,
                                                      String assertionKind,
                                                      String actual,
                                                      String expected,
                                                      String delta,
                                                      String intent,
                                                      String placementAfterStatementId,
                                                      String purpose,
                                                      String assertionSource,
                                                      String candidateId,
                                                      String placementSite,
                                                      String placementExceptionId) {
            this(testIndex, minimizationStatus, minimizationStopCause, lifecycleState, callKind,
                    assertionId, assertionKind, actual, expected, delta, intent,
                    placementAfterStatementId, purpose, assertionSource, candidateId,
                    placementSite, placementExceptionId, "");
        }

        public PostProcessingAssertionLifecycleRecord(int testIndex,
                                                      String minimizationStatus,
                                                      String minimizationStopCause,
                                                      String lifecycleState,
                                                      String callKind,
                                                      String assertionId,
                                                      String assertionKind,
                                                      String actual,
                                                      String expected,
                                                      String delta,
                                                      String intent,
                                                      String placementAfterStatementId,
                                                      String purpose,
                                                      String assertionSource,
                                                      String candidateId,
                                                      String placementSite,
                                                      String placementExceptionId,
                                                      String cutExecutionOutcome) {
            this.testIndex = testIndex;
            this.minimizationStatus = minimizationStatus == null ? "" : minimizationStatus;
            this.minimizationStopCause = minimizationStopCause == null ? "" : minimizationStopCause;
            this.lifecycleState = lifecycleState == null ? "" : lifecycleState;
            this.callKind = callKind == null ? "" : callKind;
            this.assertionId = assertionId == null ? "" : assertionId;
            this.assertionKind = assertionKind == null ? "" : assertionKind;
            this.actual = actual == null ? "" : actual;
            this.expected = expected == null ? "" : expected;
            this.delta = delta == null ? "" : delta;
            this.intent = intent == null ? "" : intent;
            this.placementAfterStatementId = placementAfterStatementId == null
                    ? "" : placementAfterStatementId;
            this.placementSite = placementSite == null ? "" : placementSite;
            this.placementExceptionId = placementExceptionId == null ? "" : placementExceptionId;
            this.purpose = purpose == null ? "" : purpose;
            this.assertionSource = assertionSource == null ? "" : assertionSource;
            this.candidateId = candidateId == null ? "" : candidateId;
            this.cutExecutionOutcome = cutExecutionOutcome == null ? "" : cutExecutionOutcome;
        }
    }

    /**
     * Whether records are written at all; callers skip building them when this is false.
     *
     * @return true when tracing is enabled
     */
    public boolean isTraceEnabled() {
        return configuration.isTraceEnabled();
    }

    /** Records a call with all metadata including dependency summary telemetry. */
    public void recordCall(LlmRequest request, CallOutcome outcome) {
        if (!configuration.isTraceEnabled()) {
            return;
        }

        LlmFeature feature = Objects.requireNonNull(request.getFeature(), "feature");
        List<LlmMessage> safeMessages = request.getMessages() == null
                ? Collections.<LlmMessage>emptyList() : request.getMessages();
        List<String> expanded = request.getExpandedClasses() == null
                ? Collections.<String>emptyList() : request.getExpandedClasses();
        LlmRequest.PostProcessingAttribution attribution = request.getPostProcessingAttribution();
        Map<String, Object> traceRecord = newTraceRecord("llm_call", feature);
        traceRecord.put("postprocessing_call_kind",
                feature == LlmFeature.POST_PROCESSING
                        ? (request.getRepairAttempt() > 1 ? "repair" : "initial")
                        : "");
        traceRecord.put("postprocessing_test_index", attribution.getTestIndex());
        traceRecord.put("postprocessing_minimization_status", attribution.getMinimizationStatus());
        traceRecord.put("postprocessing_minimization_stop_cause", attribution.getMinimizationStopCause());
        traceRecord.put("provider", configuration.getProvider().name());
        traceRecord.put("model", configuration.modelFor(feature));
        traceRecord.put("effective_temperature", configuration.getTemperature());
        traceRecord.put("effective_max_tokens", configuration.getMaxTokens());
        traceRecord.put("effective_timeout_seconds", configuration.getTimeoutSeconds());
        traceRecord.put("effective_retry_max_attempts", configuration.getRetryMaxAttempts());
        traceRecord.put("effective_retry_base_delay_ms", configuration.getRetryBaseDelayMs());
        traceRecord.put("prompt_hash", deterministicPromptHash(safeMessages));
        traceRecord.put("system_prompt_hash", messageContentHash(safeMessages, LlmMessage.Role.SYSTEM));
        // Hash of the system message content: rows with the same value shared a cacheable prefix.
        traceRecord.put("prefix_hash", PrefixHash.of(safeMessages));
        traceRecord.put("user_prompt_hash", messageContentHash(safeMessages, LlmMessage.Role.USER));
        traceRecord.put("postprocessing_prompt_version",
                feature == LlmFeature.POST_PROCESSING
                        ? LlmPostProcessingProtocol.promptVersion() : "");
        traceRecord.put("postprocessing_response_schema_version",
                feature == LlmFeature.POST_PROCESSING
                        ? LlmPostProcessingProtocol.responseSchemaVersion() : 0);
        traceRecord.put("postprocessing_parser_version",
                feature == LlmFeature.POST_PROCESSING
                        ? LlmPostProcessingProtocol.PARSER_VERSION : "");
        traceRecord.put("postprocessing_prompt_variant",
                feature == LlmFeature.POST_PROCESSING
                        ? LlmPostProcessingProtocol.promptVersion() : "");
        traceRecord.put("postprocessing_capabilities",
                feature == LlmFeature.POST_PROCESSING
                        ? configuration.getPostProcessingCapabilities()
                        : Collections.emptyList());
        traceRecord.put("postprocessing_internal_context_truncated",
                feature == LlmFeature.POST_PROCESSING
                        && hasInternalContextTruncation(safeMessages));
        traceRecord.put("postprocessing_repair_policy",
                feature == LlmFeature.POST_PROCESSING
                        ? configuration.getPostProcessingRepairPolicy() : "");
        traceRecord.put("messages", toSerializableMessages(safeMessages));
        traceRecord.put("response_text", outcome.responseText);
        traceRecord.put("parse_status", outcome.parseStatus);
        traceRecord.put("repair_attempt", request.getRepairAttempt());
        traceRecord.put("expansion_attempted", request.isExpansionAttempted());
        traceRecord.put("expanded_classes", expanded);
        traceRecord.put("input_tokens", outcome.inputTokens);
        traceRecord.put("cached_input_tokens", outcome.cachedInputTokens);
        traceRecord.put("output_tokens", outcome.outputTokens);
        traceRecord.put("latency_ms", outcome.latencyMs);
        traceRecord.put("error_type", outcome.errorType);
        PromptContextInfo context = request.getContext() == null ? null : request.getContext().getContextInfo();
        if (context == null) {
            context = PromptContextInfo.empty();
        }
        traceRecord.put("sut_context_mode",
                context.getSutContextMode() == null ? "" : context.getSutContextMode().name());
        traceRecord.put("context_unavailable", context.isContextUnavailable());
        traceRecord.put("context_truncated", context.isContextTruncated());
        traceRecord.put("context_comments_stripped", context.isContextCommentsStripped());
        traceRecord.put("context_selectively_truncated", context.isContextSelectivelyTruncated());
        traceRecord.put("cluster_summary_truncated", context.isClusterSummaryTruncated());
        traceRecord.put("cluster_summary_chars", context.getClusterSummaryChars());
        PromptResult.DependencySummaryMetadata dep = context.getDependencySummaryMetadata();
        traceRecord.put("cluster_summary_budget_chars", dep.getBudgetChars());
        traceRecord.put("cluster_summary_per_class_cap_chars", dep.getPerClassSoftCapChars());
        traceRecord.put("cluster_summary_per_class_cap_auto", dep.isPerClassSoftCapAuto());
        traceRecord.put("cluster_summary_compact_signatures", dep.isCompactSignatures());
        traceRecord.put("cluster_summary_budget_mode", dep.getBudgetMode());
        traceRecord.put("cluster_summary_candidate_classes", dep.getCandidateClasses());
        traceRecord.put("cluster_summary_emitted_classes", dep.getEmittedClasses());
        traceRecord.put("cluster_summary_emitted_tier1_classes", dep.getEmittedTier1Classes());
        traceRecord.put("cluster_summary_emitted_tier2_classes", dep.getEmittedTier2Classes());
        traceRecord.put("cluster_summary_emitted_tier3_classes", dep.getEmittedTier3Classes());
        traceRecord.put("cluster_summary_emitted_instantiators", dep.getEmittedInstantiators());
        traceRecord.put("cluster_summary_emitted_modifiers", dep.getEmittedModifiers());
        traceRecord.put("cluster_summary_dropped_per_class_cap", dep.getDroppedByPerClassCap());
        traceRecord.put("cluster_summary_dropped_global_budget", dep.getDroppedByGlobalBudget());
        writeQuietly(traceRecord, "LLM trace");
    }

    /**
     * Writes the trace record for an assertion that post-processing rejected, if tracing is enabled.
     *
     * @param record the diagnostic to record; null is ignored
     */
    public void recordPostProcessingAssertionDiagnostic(PostProcessingAssertionDiagnosticRecord record) {
        if (!configuration.isTraceEnabled() || record == null) {
            return;
        }

        Map<String, Object> traceRecord = newTraceRecord("postprocessing_assertion_rejection",
                LlmFeature.POST_PROCESSING);
        addPostProcessingProtocolMetadata(traceRecord);
        traceRecord.put("postprocessing_call_kind", record.callKind);
        traceRecord.put("postprocessing_test_index", record.testIndex);
        traceRecord.put("postprocessing_minimization_status", record.minimizationStatus);
        traceRecord.put("postprocessing_minimization_stop_cause", record.minimizationStopCause);
        traceRecord.put("diagnostic_source", record.diagnosticSource);
        traceRecord.put("diagnostic_code", record.diagnosticCode);
        traceRecord.put("diagnostic_path", record.diagnosticPath);
        traceRecord.put("diagnostic_message", record.diagnosticMessage);
        traceRecord.put("assertion_id", record.assertionId);
        traceRecord.put("assertion_kind", record.assertionKind);
        traceRecord.put("assertion_actual", record.actual);
        traceRecord.put("assertion_expected", record.expected);
        traceRecord.put("assertion_delta", record.delta);
        traceRecord.put("assertion_intent", record.intent);
        traceRecord.put("assertion_placement_after_statement_id", record.placementAfterStatementId);
        traceRecord.put("assertion_placement_site",
                placementJsonField(record.assertionJson, "site"));
        traceRecord.put("assertion_placement_exception_id",
                placementJsonField(record.assertionJson, "exceptionId"));
        traceRecord.put("assertion_purpose", record.purpose);
        traceRecord.put("assertion_source", record.assertionSource);
        traceRecord.put("candidate_id", record.candidateId);
        traceRecord.put("assertion_json", record.assertionJson);

        writeQuietly(traceRecord, "LLM post-processing diagnostic trace");
    }

    /** Records one transition in the accepted assertion's lifecycle. */
    public void recordPostProcessingAssertionLifecycle(PostProcessingAssertionLifecycleRecord record) {
        if (!configuration.isTraceEnabled() || record == null) {
            return;
        }

        Map<String, Object> traceRecord = newTraceRecord("postprocessing_assertion_lifecycle",
                LlmFeature.POST_PROCESSING);
        addPostProcessingProtocolMetadata(traceRecord);
        traceRecord.put("postprocessing_test_index", record.testIndex);
        traceRecord.put("postprocessing_minimization_status", record.minimizationStatus);
        traceRecord.put("postprocessing_minimization_stop_cause", record.minimizationStopCause);
        traceRecord.put("lifecycle_state", record.lifecycleState);
        traceRecord.put("postprocessing_call_kind", record.callKind);
        traceRecord.put("assertion_id", record.assertionId);
        traceRecord.put("assertion_kind", record.assertionKind);
        traceRecord.put("assertion_actual", record.actual);
        traceRecord.put("assertion_expected", record.expected);
        traceRecord.put("assertion_delta", record.delta);
        traceRecord.put("assertion_intent", record.intent);
        traceRecord.put("assertion_placement_after_statement_id", record.placementAfterStatementId);
        traceRecord.put("assertion_placement_site", record.placementSite);
        traceRecord.put("assertion_placement_exception_id", record.placementExceptionId);
        traceRecord.put("assertion_purpose", record.purpose);
        traceRecord.put("assertion_source", record.assertionSource);
        traceRecord.put("candidate_id", record.candidateId);
        if (!record.cutExecutionOutcome.isEmpty()) {
            traceRecord.put("cut_execution_outcome", record.cutExecutionOutcome);
        }

        writeQuietly(traceRecord, "LLM post-processing lifecycle trace");
    }

    private Map<String, Object> newTraceRecord(String eventType, LlmFeature feature) {
        Map<String, Object> traceRecord = new LinkedHashMap<>();
        traceRecord.put("schema_version", TRACE_SCHEMA_VERSION);
        traceRecord.put("event_type", eventType);
        traceRecord.put("run_id", configuration.getRunId());
        traceRecord.put("target_class", Properties.TARGET_CLASS == null ? "" : Properties.TARGET_CLASS);
        traceRecord.put("timestamp", Instant.now().toString());
        traceRecord.put("feature", feature.name());
        return traceRecord;
    }

    private void writeQuietly(Map<String, Object> traceRecord, String label) {
        try {
            writeJsonLine(GSON.toJson(traceRecord));
        } catch (Throwable writeFailure) {
            logger.warn("Failed writing {}: {}", label, writeFailure.getMessage());
            logger.debug(label + " write failure details", writeFailure);
        }
    }

    String deterministicPromptHash(List<LlmMessage> messages) {
        MessageDigest digest = PrefixHash.sha256();
        for (LlmMessage message : messages) {
            if (message == null) {
                continue;
            }
            digest.update(message.getRole().name().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0x1F);
            digest.update(message.getContent().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0x1E);
        }
        return PrefixHash.hex(digest.digest());
    }

    private String messageContentHash(List<LlmMessage> messages, LlmMessage.Role role) {
        MessageDigest digest = PrefixHash.sha256();
        boolean found = false;
        for (LlmMessage message : messages) {
            if (message != null && message.getRole() == role) {
                digest.update(message.getContent().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0x1E);
                found = true;
            }
        }
        return found ? PrefixHash.hex(digest.digest()) : "";
    }

    private static boolean hasInternalContextTruncation(List<LlmMessage> messages) {
        for (LlmMessage message : messages) {
            if (message == null || message.getRole() != LlmMessage.Role.USER) {
                continue;
            }
            String content = message.getContent();
            if (content != null && (content.contains(LlmPostProcessingProtocol.OBSERVATIONS_TRUNCATED_MARKER)
                    || content.contains(LlmPostProcessingProtocol.CANDIDATES_TRUNCATED_MARKER)
                    || content.contains(LlmPostProcessingProtocol.CALLABLE_TYPES_TRUNCATED_MARKER)
                    || content.contains(LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER))) {
                return true;
            }
        }
        return false;
    }

    private static String placementJsonField(Map<String, Object> assertionJson, String field) {
        if (assertionJson == null) {
            return "";
        }
        Object placement = assertionJson.get("placement");
        if (!(placement instanceof Map<?, ?>)) {
            return "";
        }
        Object value = ((Map<?, ?>) placement).get(field);
        return value == null ? "" : String.valueOf(value);
    }

    private void addPostProcessingProtocolMetadata(Map<String, Object> traceRecord) {
        traceRecord.put("provider", configuration.getProvider().name());
        traceRecord.put("model", configuration.getModel());
        traceRecord.put("effective_temperature", configuration.getTemperature());
        traceRecord.put("effective_max_tokens", configuration.getMaxTokens());
        traceRecord.put("effective_timeout_seconds", configuration.getTimeoutSeconds());
        traceRecord.put("effective_retry_max_attempts", configuration.getRetryMaxAttempts());
        traceRecord.put("effective_retry_base_delay_ms", configuration.getRetryBaseDelayMs());
        traceRecord.put("postprocessing_prompt_version", LlmPostProcessingProtocol.promptVersion());
        traceRecord.put("postprocessing_response_schema_version",
                LlmPostProcessingProtocol.responseSchemaVersion());
        traceRecord.put("postprocessing_parser_version", LlmPostProcessingProtocol.PARSER_VERSION);
        traceRecord.put("postprocessing_prompt_variant",
                LlmPostProcessingProtocol.promptVersion());
        traceRecord.put("postprocessing_capabilities",
                configuration.getPostProcessingCapabilities());
        traceRecord.put("postprocessing_repair_policy",
                configuration.getPostProcessingRepairPolicy());
        traceRecord.put("system_prompt_hash",
                PostProcessingSystemPromptHash.forMode(Properties.ORACLE_MODE));
    }

    private static final class PostProcessingSystemPromptHash {
        private static final String REGRESSION_VALUE = contentHash(
                new SystemPromptProvider().getPostProcessingSystemPrompt(Properties.OracleMode.REGRESSION));
        private static final String INTENDED_VALUE = contentHash(
                new SystemPromptProvider().getPostProcessingSystemPrompt(Properties.OracleMode.INTENDED));

        static String forMode(Properties.OracleMode oracleMode) {
            return oracleMode == Properties.OracleMode.INTENDED ? INTENDED_VALUE : REGRESSION_VALUE;
        }
    }

    private static String contentHash(String content) {
        MessageDigest digest = PrefixHash.sha256();
        digest.update((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0x1E);
        return PrefixHash.hex(digest.digest());
    }

    public Path getTraceFile() {
        return traceFile;
    }

    private List<Map<String, String>> toSerializableMessages(List<LlmMessage> messages) {
        List<Map<String, String>> serialized = new ArrayList<>();
        for (LlmMessage message : messages) {
            if (message == null) {
                continue;
            }
            Map<String, String> jsonMessage = new LinkedHashMap<>();
            jsonMessage.put("role", message.getRole().name());
            jsonMessage.put("content", message.getContent());
            serialized.add(jsonMessage);
        }
        return serialized;
    }

    private void writeJsonLine(String json) throws IOException {
        synchronized (this) {
            if (!directoryCreated) {
                Files.createDirectories(traceFile.getParent());
                directoryCreated = true;
            }
            Files.write(traceFile,
                    Collections.singleton(json),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
    }
}
