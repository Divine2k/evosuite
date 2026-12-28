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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Paths;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostProcessingOptionsTest {

    private boolean originalEnabled;
    private Properties.LlmProvider originalProvider;
    private Properties.OracleMode originalOracleMode;
    private boolean originalIncludeClassJavadoc;
    private boolean originalIncludeMethodJavadoc;
    private boolean originalIncludeMethodComments;
    private boolean originalIncludeRuntimeEvidence;
    private boolean originalExceptionOracleEnabled;
    private int originalCallTimeout;
    private int originalObservationChars;
    private int originalDocumentationChars;
    private int originalMinimumFreeMemory;
    private String originalStaticAllowlist;
    private String originalSourceRoots;
    private String originalSourcePath;

    @BeforeEach
    void saveProperties() {
        originalEnabled = Properties.LLM_POSTPROCESSING_ENABLED;
        originalProvider = Properties.LLM_PROVIDER;
        originalOracleMode = Properties.ORACLE_MODE;
        originalIncludeClassJavadoc = Properties.INCLUDE_CLASS_JAVADOC;
        originalIncludeMethodJavadoc = Properties.INCLUDE_METHOD_JAVADOC;
        originalIncludeMethodComments = Properties.INCLUDE_METHOD_COMMENTS;
        originalIncludeRuntimeEvidence = Properties.INCLUDE_RUNTIME_EVIDENCE;
        originalExceptionOracleEnabled = Properties.EXCEPTION_ORACLE_ENABLED;
        originalCallTimeout = Properties.LLM_TIMEOUT_SECONDS;
        originalObservationChars = Properties.LLM_POSTPROCESSING_MAX_OBSERVATION_CHARS;
        originalDocumentationChars = Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS;
        originalMinimumFreeMemory = Properties.MIN_FREE_MEM;
        originalStaticAllowlist = Properties.LLM_POSTPROCESSING_PURE_STATIC_ALLOWLIST;
        originalSourceRoots = Properties.LLM_SOURCE_ROOTS;
        originalSourcePath = Properties.LLM_SOURCE_PATH;
    }

    @AfterEach
    void restoreProperties() {
        Properties.LLM_POSTPROCESSING_ENABLED = originalEnabled;
        Properties.LLM_PROVIDER = originalProvider;
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.INCLUDE_CLASS_JAVADOC = originalIncludeClassJavadoc;
        Properties.INCLUDE_METHOD_JAVADOC = originalIncludeMethodJavadoc;
        Properties.INCLUDE_METHOD_COMMENTS = originalIncludeMethodComments;
        Properties.INCLUDE_RUNTIME_EVIDENCE = originalIncludeRuntimeEvidence;
        Properties.EXCEPTION_ORACLE_ENABLED = originalExceptionOracleEnabled;
        Properties.LLM_TIMEOUT_SECONDS = originalCallTimeout;
        Properties.LLM_POSTPROCESSING_MAX_OBSERVATION_CHARS = originalObservationChars;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = originalDocumentationChars;
        Properties.MIN_FREE_MEM = originalMinimumFreeMemory;
        Properties.LLM_POSTPROCESSING_PURE_STATIC_ALLOWLIST = originalStaticAllowlist;
        Properties.LLM_SOURCE_ROOTS = originalSourceRoots;
        Properties.LLM_SOURCE_PATH = originalSourcePath;
    }

    @Test
    void fromPropertiesFreezesPhaseBoundaryValuesAndNormalizesAllowlists() {
        Properties.LLM_POSTPROCESSING_ENABLED = true;
        Properties.LLM_PROVIDER = Properties.LlmProvider.OPENAI;
        Properties.LLM_TIMEOUT_SECONDS = 17;
        Properties.LLM_POSTPROCESSING_MAX_OBSERVATION_CHARS = 321;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = 654;
        Properties.MIN_FREE_MEM = 1234;
        Properties.LLM_POSTPROCESSING_PURE_STATIC_ALLOWLIST = " max, ,min,max ";

        PostProcessingOptions options = PostProcessingOptions.fromProperties();

        Properties.LLM_POSTPROCESSING_ENABLED = false;
        Properties.LLM_PROVIDER = Properties.LlmProvider.NONE;
        Properties.LLM_TIMEOUT_SECONDS = 0;
        Properties.LLM_POSTPROCESSING_MAX_OBSERVATION_CHARS = 1;
        Properties.LLM_POSTPROCESSING_MAX_DOCUMENTATION_CHARS = 1;
        Properties.MIN_FREE_MEM = 1;
        Properties.LLM_POSTPROCESSING_PURE_STATIC_ALLOWLIST = "changed";

        assertTrue(options.enabled());
        assertEquals(Properties.LlmProvider.OPENAI, options.provider());
        assertEquals(17, options.callTimeoutSeconds());
        assertEquals(1234L, options.minimumFreeMemoryBytes());
        assertEquals(321, options.contextLimits().observationChars());
        assertEquals(654, options.contextLimits().documentationChars());
        assertEquals(2, options.assertionPolicy().pureStaticAllowlist().size());
        assertTrue(options.assertionPolicy().pureStaticAllowlist().contains("max"));
        assertTrue(options.assertionPolicy().pureStaticAllowlist().contains("min"));
    }

    @Test
    void groupedConstructorsClampNegativeSafetyBounds() {
        PostProcessingOptions.AssertionPolicy policy = new PostProcessingOptions.AssertionPolicy(
                -1, -2, null, false, -3, -4, -5, null, false, null,
                -6, -7, -8, -9, -10, -11);
        PostProcessingOptions.ContextLimits limits = new PostProcessingOptions.ContextLimits(
                -1, -2, -3, -4, -5, -6, -7, -8);
        PostProcessingOptions.ContextLimits legacyLimits = new PostProcessingOptions.ContextLimits(
                -1, -2, -3, -4, -5, -6, -7);

        assertEquals(0, policy.maxAssertions());
        assertEquals(0, policy.maxExpressionNodes());
        assertEquals(0, policy.compileTimeoutMs());
        assertEquals(0, limits.observationChars());
        assertEquals(0, limits.documentationChars());
        assertEquals(0, legacyLimits.documentationChars());
        assertFalse(policy.allowChainedCalls());
    }

    @Test
    void repairPolicyExposesItsSingleRequestContract() {
        PostProcessingOptions.RepairFallbackPolicy enabled = new PostProcessingOptions.RepairFallbackPolicy(
                true, null, null);
        PostProcessingOptions.RepairFallbackPolicy disabled = new PostProcessingOptions.RepairFallbackPolicy(
                false, null, null);

        assertTrue(enabled.assertionRepairEnabled());
        assertFalse(disabled.assertionRepairEnabled());
    }

    @Test
    void regressionModeLocksEvidenceAndDisablesExceptionOracle() {
        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.EXCEPTION_ORACLE_ENABLED = true;

        PostProcessingOptions options = PostProcessingOptions.fromProperties();

        assertEquals(Properties.OracleMode.REGRESSION, options.oracleMode());
        assertFalse(options.evidencePolicy().includeClassJavadoc());
        assertFalse(options.evidencePolicy().includeMethodJavadoc());
        assertFalse(options.evidencePolicy().includeMethodComments());
        assertTrue(options.evidencePolicy().includeRuntimeEvidence());
        assertFalse(options.exceptionOracleEnabled());
    }

    @Test
    void nullOracleModeFallsBackToRegression() {
        Properties.ORACLE_MODE = null;
        Properties.EXCEPTION_ORACLE_ENABLED = true;

        PostProcessingOptions options = PostProcessingOptions.fromProperties();

        assertEquals(Properties.OracleMode.REGRESSION, options.oracleMode());
        assertFalse(options.evidencePolicy().includeClassJavadoc());
        assertFalse(options.evidencePolicy().includeMethodJavadoc());
        assertFalse(options.evidencePolicy().includeMethodComments());
        assertTrue(options.evidencePolicy().includeRuntimeEvidence());
        assertFalse(options.exceptionOracleEnabled());
    }

    @Test
    void intendedModeUsesConfiguredEvidenceTogglesAndFreezesSnapshot() {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.EXCEPTION_ORACLE_ENABLED = false;

        PostProcessingOptions defaults = PostProcessingOptions.fromProperties();

        Properties.INCLUDE_CLASS_JAVADOC = false;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = false;
        Properties.INCLUDE_RUNTIME_EVIDENCE = true;
        Properties.EXCEPTION_ORACLE_ENABLED = true;

        PostProcessingOptions custom = PostProcessingOptions.fromProperties();

        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = false;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.EXCEPTION_ORACLE_ENABLED = false;

        assertEquals(Properties.OracleMode.INTENDED, defaults.oracleMode());
        assertTrue(defaults.evidencePolicy().includeClassJavadoc());
        assertTrue(defaults.evidencePolicy().includeMethodJavadoc());
        assertTrue(defaults.evidencePolicy().includeMethodComments());
        assertFalse(defaults.evidencePolicy().includeRuntimeEvidence());
        assertFalse(defaults.exceptionOracleEnabled());

        assertEquals(Properties.OracleMode.INTENDED, custom.oracleMode());
        assertFalse(custom.evidencePolicy().includeClassJavadoc());
        assertTrue(custom.evidencePolicy().includeMethodJavadoc());
        assertFalse(custom.evidencePolicy().includeMethodComments());
        assertTrue(custom.evidencePolicy().includeRuntimeEvidence());
        assertTrue(custom.exceptionOracleEnabled());
    }

    @Test
    void oracleModeAndEvidencePropertiesParseFromStringKeys() throws Exception {
        Properties.getInstance().setValue("oracle_mode", "intended");
        Properties.getInstance().setValue("include_class_javadoc", "false");
        Properties.getInstance().setValue("include_method_javadoc", "false");
        Properties.getInstance().setValue("include_method_comments", "true");
        Properties.getInstance().setValue("include_runtime_evidence", "true");
        Properties.getInstance().setValue("exception_oracle_enabled", "true");
        Properties.getInstance().setValue("llm_postprocessing_max_documentation_chars", "4321");

        PostProcessingOptions options = PostProcessingOptions.fromProperties();

        assertEquals(Properties.OracleMode.INTENDED, options.oracleMode());
        assertFalse(options.evidencePolicy().includeClassJavadoc());
        assertFalse(options.evidencePolicy().includeMethodJavadoc());
        assertTrue(options.evidencePolicy().includeMethodComments());
        assertTrue(options.evidencePolicy().includeRuntimeEvidence());
        assertTrue(options.exceptionOracleEnabled());
        assertEquals(4321, options.contextLimits().documentationChars());

        assertThrows(IllegalArgumentException.class,
                () -> Properties.getInstance().setValue("oracle_mode", "invalid_mode"));
    }

    @Test
    void sourceRootsAndSourcePathAreParsedDeduplicatedAndFrozen() throws Exception {
        String rootA = Paths.get("modules", "cut", "src", "main", "java").toString();
        String rootB = Paths.get("modules", "dep", "src", "main", "java").toString();
        String duplicateA = Paths.get("modules", "cut", ".", "src", "main", "java").toString();
        String configuredRoots = " " + rootA + File.pathSeparator + File.pathSeparator
                + rootB + File.pathSeparator + duplicateA + " ";
        String explicitFile = Paths.get("single", "Target.java").toString();

        Properties.getInstance().setValue("llm_source_roots", configuredRoots);
        Properties.getInstance().setValue("llm_source_path", " " + explicitFile + " ");

        PostProcessingOptions snapshot = PostProcessingOptions.fromProperties();

        Properties.LLM_SOURCE_ROOTS = Paths.get("other", "src").toString();
        Properties.LLM_SOURCE_PATH = Paths.get("other", "Other.java").toString();

        assertEquals(
                Arrays.asList(Paths.get(rootA).normalize(), Paths.get(rootB).normalize()),
                snapshot.sourceRoots());
        assertEquals(explicitFile, snapshot.sourcePath());
    }
}
