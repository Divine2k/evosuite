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
package org.evosuite;

import org.evosuite.llm.postprocess.LlmPostProcessingPhaseContext;
import org.evosuite.llm.postprocess.LlmPostProcessor;
import org.evosuite.testcase.DefaultTestCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestSuiteGeneratorPostProcessingTest {

    private boolean originalAssertions;
    private boolean originalPostProcessingEnabled;
    private boolean originalPostProcessingAssertions;
    private Properties.LlmProvider originalProvider;
    private Properties.OracleMode originalOracleMode;
    private String originalReplayInput;
    private Properties.OracleReplayStrategy originalReplayStrategy;

    @BeforeEach
    void saveProperties() {
        originalAssertions = Properties.ASSERTIONS;
        originalPostProcessingEnabled = Properties.LLM_POSTPROCESSING_ENABLED;
        originalPostProcessingAssertions = Properties.LLM_POSTPROCESSING_ASSERTIONS;
        originalProvider = Properties.LLM_PROVIDER;
        originalOracleMode = Properties.ORACLE_MODE;
        originalReplayInput = Properties.ORACLE_REPLAY_INPUT;
        originalReplayStrategy = Properties.ORACLE_REPLAY_STRATEGY;
    }

    @AfterEach
    void restoreProperties() {
        Properties.ASSERTIONS = originalAssertions;
        Properties.LLM_POSTPROCESSING_ENABLED = originalPostProcessingEnabled;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = originalPostProcessingAssertions;
        Properties.LLM_PROVIDER = originalProvider;
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.ORACLE_REPLAY_INPUT = originalReplayInput;
        Properties.ORACLE_REPLAY_STRATEGY = originalReplayStrategy;
    }

    @Test
    void unifiedAssertionsSuppressEagerStandardAssertionGeneration() {
        Properties.ORACLE_REPLAY_INPUT = "";
        Properties.ASSERTIONS = true;
        Properties.LLM_POSTPROCESSING_ENABLED = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.LLM_PROVIDER = Properties.LlmProvider.OPENAI;

        assertFalse(OraclePhase.shouldGenerateStandardAssertions(true));

        Properties.LLM_POSTPROCESSING_ASSERTIONS = false;
        assertTrue(OraclePhase.shouldGenerateStandardAssertions(true));
    }

    @Test
    void unavailableUnifiedAssertionsDoNotSuppressStandardAssertions() {
        Properties.ORACLE_REPLAY_INPUT = "";
        Properties.ASSERTIONS = true;
        Properties.LLM_POSTPROCESSING_ENABLED = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.LLM_PROVIDER = Properties.LlmProvider.NONE;

        assertTrue(OraclePhase.shouldGenerateStandardAssertions(true));
    }

    @Test
    void configuredButUnavailableServiceDoesNotSuppressStandardAssertions() {
        Properties.ORACLE_REPLAY_INPUT = "";
        Properties.ASSERTIONS = true;
        Properties.LLM_POSTPROCESSING_ENABLED = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.LLM_PROVIDER = Properties.LlmProvider.OPENAI;

        assertTrue(OraclePhase.shouldGenerateStandardAssertions(false));
        assertFalse(OraclePhase.shouldGenerateStandardAssertions(true));
    }

    @Test
    void mutationLlmReplayRunsStandardAssertionsBeforeUnifiedAssertions() {
        Properties.ORACLE_REPLAY_INPUT = "suite.structural";
        Properties.ORACLE_REPLAY_STRATEGY = Properties.OracleReplayStrategy.MUTATION_LLM;
        Properties.ASSERTIONS = true;
        Properties.LLM_POSTPROCESSING_ENABLED = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.LLM_PROVIDER = Properties.LlmProvider.OPENAI;

        assertTrue(OraclePhase.shouldGenerateStandardAssertions(true));
    }

    @Test
    void intendedModeSuppressesStandardAssertionsEvenWhenLlmUnavailableOrReplayActive() {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.ASSERTIONS = true;
        Properties.LLM_POSTPROCESSING_ENABLED = false;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = false;
        Properties.LLM_PROVIDER = Properties.LlmProvider.NONE;
        Properties.ORACLE_REPLAY_INPUT = "";

        assertFalse(OraclePhase.shouldGenerateStandardAssertions(false));
        assertFalse(OraclePhase.shouldGenerateStandardAssertions(true));

        Properties.ORACLE_REPLAY_INPUT = "suite.structural";
        Properties.ORACLE_REPLAY_STRATEGY = Properties.OracleReplayStrategy.MUTATION_LLM;
        assertFalse(OraclePhase.shouldGenerateStandardAssertions(true));

        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        assertTrue(OraclePhase.shouldGenerateStandardAssertions(false));
    }

    @Test
    void intendedModeDisablesSuiteLevelStandardAssertionFallback() {
        Properties.LLM_POSTPROCESSING_ENABLED = false;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        DefaultTestCase testCase = new DefaultTestCase();

        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        LlmPostProcessor postProcessor = new LlmPostProcessor();
        LlmPostProcessingPhaseContext intendedContext = postProcessor.createPhaseContext();
        postProcessor.publishSkippedPostProcessingMetrics(intendedContext, "timeout", null);

        assertFalse(intendedContext.requiresStandardAssertionFallback());
        assertFalse(intendedContext.shouldGenerateStandardAssertionsFor(testCase));

        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        LlmPostProcessingPhaseContext regressionContext = postProcessor.createPhaseContext();
        postProcessor.publishSkippedPostProcessingMetrics(regressionContext, "timeout", null);

        assertTrue(regressionContext.requiresStandardAssertionFallback());
        assertTrue(regressionContext.shouldGenerateStandardAssertionsFor(testCase));
    }
}
