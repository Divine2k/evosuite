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
import org.evosuite.assertion.Assertion;
import org.evosuite.assertion.ExpectedExceptionAssertion;
import org.evosuite.assertion.TemplateCodeAssertion;
import org.evosuite.junit.naming.methods.NumberedTestNameGenerationStrategy;
import org.evosuite.junit.naming.methods.PresentationMetadataTestNameStrategy;
import org.evosuite.junit.writer.TestSuiteWriter;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.TestChromosome;
import org.evosuite.testcase.TestCodeVisitor;
import org.evosuite.testcase.TestPresentationMetadata;
import org.evosuite.testcase.execution.ExecutionResult;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.UninterpretedStatement;
import org.evosuite.testcase.statements.StringPrimitiveStatement;
import org.evosuite.testcase.statements.numeric.IntPrimitiveStatement;
import org.evosuite.testcase.variable.VariableReference;
import org.evosuite.testsuite.TestSuiteChromosome;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LlmPostProcessingEditApplierTest {

    private static LlmPostProcessingEditApplier.ApplyResult apply(
            TestCase test, LlmPostProcessingReferences references, LlmPostProcessingResponse response) {
        return apply(test, references, response, true, null);
    }

    private static LlmPostProcessingEditApplier.ApplyResult apply(
            TestCase test, LlmPostProcessingReferences references, LlmPostProcessingResponse response,
            boolean assertionsAllowed) {
        return apply(test, references, response, assertionsAllowed, null);
    }

    private static LlmPostProcessingEditApplier.ApplyResult apply(
            TestCase test, LlmPostProcessingReferences references, LlmPostProcessingResponse response,
            boolean assertionsAllowed, ExecutionResult executionResult) {
        return LlmPostProcessingEditApplier.apply(test, references, response, assertionsAllowed,
                executionResult, PostProcessingOptions.fromProperties());
    }

    private Properties.OutputFormat originalOutputFormat;
    private Properties.OracleMode originalOracleMode;
    private boolean originalExceptionOracleEnabled;
    private String originalTargetClass;
    private String originalClassPrefix;

    @BeforeEach
    void enableFeatures() {
        originalOutputFormat = Properties.TEST_FORMAT;
        originalOracleMode = Properties.ORACLE_MODE;
        originalExceptionOracleEnabled = Properties.EXCEPTION_ORACLE_ENABLED;
        originalTargetClass = Properties.TARGET_CLASS;
        originalClassPrefix = Properties.CLASS_PREFIX;
        Properties.LLM_POSTPROCESSING_TEST_NAMES = true;
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = true;
        Properties.LLM_POSTPROCESSING_COMMENTS = true;
        Properties.LLM_POSTPROCESSING_SECTION_BREAKS = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
    }

    @AfterEach
    void restoreFeatures() {
        Properties.LLM_POSTPROCESSING_TEST_NAMES = true;
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = true;
        Properties.LLM_POSTPROCESSING_COMMENTS = true;
        Properties.LLM_POSTPROCESSING_SECTION_BREAKS = true;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = true;
        Properties.TEST_FORMAT = originalOutputFormat;
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.EXCEPTION_ORACLE_ENABLED = originalExceptionOracleEnabled;
        Properties.TARGET_CLASS = originalTargetClass;
        Properties.CLASS_PREFIX = originalClassPrefix;
    }

    @Test
    void apply_recordsAcceptedNamesAndReadabilityEdits() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        test.addStatement(new StringPrimitiveStatement(test, "value"));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        String json = "{"
                + "\"schemaVersion\":2,"
                + "\"testName\":\"usesReadableNames\","
                + "\"variableNames\":{\"v0\":\"count\",\"v1\":\"label\"},"
                + "\"comments\":[{\"afterStatementId\":\"s0\",\"text\":\"Initialize the count.\"}],"
                + "\"sectionBreaksAfter\":[\"s0\"]"
                + "}";
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                json, references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        LlmPostProcessingEditApplier.ApplyResult result =
                apply(test, references, response);

        assertEquals(1, result.getTestNamesApplied());
        assertEquals(2, result.getVariableNamesApplied());
        assertEquals(1, result.getCommentsApplied());
        assertEquals(1, result.getSectionBreaksApplied());
        TestPresentationMetadata metadata = TestPresentationMetadata.get(test);
        assertNotNull(metadata);
        assertEquals("usesReadableNames", metadata.getTestName());
        assertEquals("count", metadata.getVariableName(0));
        assertEquals("label", metadata.getVariableName(1));
        assertEquals("Initialize the count.", metadata.getCommentsAfter(0).get(0));
        assertTrue(metadata.hasSectionBreakAfter(0));
    }

    @Test
    void testNameStrategy_prefersAcceptedNameAndFallsBackOtherwise() {
        DefaultTestCase named = new DefaultTestCase();
        named.addStatement(new IntPrimitiveStatement(named, 1));
        TestPresentationMetadata.getOrCreate(named).setTestName("customName");
        DefaultTestCase fallback = new DefaultTestCase();
        fallback.addStatement(new IntPrimitiveStatement(fallback, 2));
        NumberedTestNameGenerationStrategy numbered =
                new NumberedTestNameGenerationStrategy(java.util.Arrays.<TestCase>asList(named, fallback));
        PresentationMetadataTestNameStrategy strategy = new PresentationMetadataTestNameStrategy(numbered);

        assertEquals("customName", strategy.getName(named));
        assertEquals("test1", strategy.getName(fallback));
    }

    @Test
    void testCodeVisitor_usesAcceptedVariableNamesAndReadabilityMetadata() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        test.addStatement(new IntPrimitiveStatement(test, 8));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"variableNames\":{\"v0\":\"count\",\"v1\":\"label\"},"
                        + "\"comments\":[{\"afterStatementId\":\"s0\",\"text\":\"Initialize the count.\"}],"
                        + "\"sectionBreaksAfter\":[\"s0\"]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();
        apply(test, references, response);

        TestCodeVisitor visitor = new TestCodeVisitor();
        test.accept(visitor);
        String code = visitor.getCode();

        assertTrue(code.contains("int count = 7;"));
        assertTrue(code.contains("int label = 8;"));
        assertTrue(code.contains("// Initialize the count."));
        assertTrue(code.indexOf("// Initialize the count.") < code.indexOf("int count = 7;"), code);
        assertTrue(code.indexOf("int count = 7;") < code.indexOf("int label = 8;"), code);
    }

    @Test
    void apply_honorsDisabledFeatureSwitches() {
        Properties.LLM_POSTPROCESSING_VARIABLE_NAMES = false;
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"variableNames\":{\"v0\":\"count\"}}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        LlmPostProcessingEditApplier.ApplyResult result =
                apply(test, references, response);

        assertEquals(0, result.getVariableNamesApplied());
        assertNull(TestPresentationMetadata.get(test).getVariableName(0));
    }

    @Test
    void apply_resolvesDuplicateVariableNamesDeterministically() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        test.addStatement(new IntPrimitiveStatement(test, 8));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"variableNames\":{\"v0\":\"value\",\"v1\":\"value\"}}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        LlmPostProcessingEditApplier.ApplyResult result =
                apply(test, references, response);

        assertEquals(2, result.getVariableNamesApplied());
        TestPresentationMetadata metadata = TestPresentationMetadata.get(test);
        assertEquals("value", metadata.getVariableName(0));
        assertEquals("value2", metadata.getVariableName(1));

        TestCodeVisitor visitor = new TestCodeVisitor();
        test.accept(visitor);
        String code = visitor.getCode();
        assertTrue(code.contains("int value = 7;"), code);
        assertTrue(code.contains("int value2 = 8;"), code);
    }

    @Test
    void apply_resolvesVariableNameCollisionsAgainstExistingRenderedLocals() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        test.addStatement(new IntPrimitiveStatement(test, 8));
        String originalCode = test.toCode();
        assertTrue(originalCode.contains("int int0 = 7;"), originalCode);
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"variableNames\":{\"v0\":\"int0\"}}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        LlmPostProcessingEditApplier.ApplyResult result =
                apply(test, references, response);

        assertEquals(1, result.getVariableNamesApplied());
        TestPresentationMetadata metadata = TestPresentationMetadata.get(test);
        assertEquals("int0", metadata.getVariableName(0),
                "A variable may retain its own collision-free rendered name");

        String code = test.toCode();
        assertTrue(code.contains("int " + metadata.getVariableName(0) + " = 7;"), code);
        assertTrue(code.contains(" = 8;"), code);
    }

    @Test
    void apply_rejectsReadabilityMetadataAtTerminatingExceptionPosition() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        test.addStatement(new IntPrimitiveStatement(test, 8));
        ExecutionResult executionResult = new ExecutionResult(test);
        executionResult.reportNewThrownException(1, new RuntimeException("boom"));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"comments\":["
                        + "{\"afterStatementId\":\"s0\",\"text\":\"Before throw.\"},"
                        + "{\"afterStatementId\":\"s1\",\"text\":\"After throw.\"}],"
                        + "\"sectionBreaksAfter\":[\"s0\",\"s1\"]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        LlmPostProcessingEditApplier.ApplyResult result =
                apply(test, references, response, false, executionResult);

        assertEquals(1, result.getCommentsApplied());
        assertEquals(1, result.getSectionBreaksApplied());
        TestPresentationMetadata metadata = TestPresentationMetadata.get(test);
        assertEquals("Before throw.", metadata.getCommentsAfter(0).get(0));
        assertTrue(metadata.getCommentsAfter(1).isEmpty());
        assertTrue(metadata.hasSectionBreakAfter(0));
        assertFalse(metadata.hasSectionBreakAfter(1));
    }

    @Test
    void apply_attachesTemplateAssertionsRenderedWithAcceptedVariableNames() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"variableNames\":{\"v0\":\"count\"},"
                        + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"EQUALS\","
                        + "\"expected\":\"7\",\"actual\":\"v0\","
                        + "\"purpose\":\"The generated value is retained.\"}]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        LlmPostProcessingEditApplier.ApplyResult result =
                apply(test, references, response);

        assertEquals(1, result.getAssertionsApplied());
        assertEquals(1, test.getStatement(0).getAssertions().size());

        TestCodeVisitor visitor = new TestCodeVisitor();
        test.accept(visitor);
        String code = visitor.getCode();

        assertTrue(code.contains("int count = 7;"));
        assertTrue(code.contains("assertEquals(7, count); // The generated value is retained."));
        assertFalse(code.contains("assertEquals(7, v0);"));
    }

    @Test
    void apply_doesNotChangePrimitiveStatementValues() {
        DefaultTestCase test = new DefaultTestCase();
        IntPrimitiveStatement intStatement = new IntPrimitiveStatement(test, 7);
        StringPrimitiveStatement stringStatement = new StringPrimitiveStatement(test, "original");
        test.addStatement(intStatement);
        test.addStatement(stringStatement);
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"testName\":\"keepsInputs\","
                        + "\"variableNames\":{\"v0\":\"count\"},"
                        + "\"comments\":[{\"afterStatementId\":\"s0\",\"text\":\"Do not rewrite inputs.\"}],"
                        + "\"sectionBreaksAfter\":[\"s0\"],"
                        + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"NOT_EQUALS\","
                        + "\"expected\":\"99\",\"actual\":\"v0\"}]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        apply(test, references, response);

        assertEquals(Integer.valueOf(7), intStatement.getValue());
        assertEquals("original", stringStatement.getValue());
    }

    @Test
    void apply_dropsAssertionWithUnknownSymbolicVariableId() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"EQUALS\","
                        + "\"expected\":\"7\",\"actual\":\"v9\"}]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        LlmPostProcessingEditApplier.ApplyResult result =
                apply(test, references, response);

        assertEquals(0, result.getAssertionsApplied());
        assertTrue(test.getStatement(0).getAssertions().isEmpty());
    }

    @Test
    void templateAssertionRenderer_lowersNotEqualsForJUnit3() {
        Properties.TEST_FORMAT = Properties.OutputFormat.JUNIT3;
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"variableNames\":{\"v0\":\"count\"},"
                        + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"NOT_EQUALS\","
                        + "\"expected\":\"8\",\"actual\":\"v0\"}]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        apply(test, references, response);

        TestCodeVisitor visitor = new TestCodeVisitor();
        test.accept(visitor);
        String code = visitor.getCode();

        assertTrue(code.contains("assertFalse(java.util.Objects.equals(8, count));"));
        assertFalse(code.contains("assertNotEquals"));
    }

    @Test
    void templateAssertionRenderer_usesNotEqualsForJUnit4And5() {
        Properties.TEST_FORMAT = Properties.OutputFormat.JUNIT5;
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"variableNames\":{\"v0\":\"count\"},"
                        + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"NOT_EQUALS\","
                        + "\"expected\":\"8\",\"actual\":\"v0\"}]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();

        apply(test, references, response);

        TestCodeVisitor visitor = new TestCodeVisitor();
        test.accept(visitor);
        String code = visitor.getCode();

        assertTrue(code.contains("assertNotEquals(8, count);"));
    }

    @Test
    void metadataCopyTo_remapsPositionAnchorsAndDropsInvalidTargets() {
        DefaultTestCase source = new DefaultTestCase();
        source.addStatement(new IntPrimitiveStatement(source, 7));
        source.addStatement(new StringPrimitiveStatement(source, "value"));
        TestPresentationMetadata sourceMetadata = TestPresentationMetadata.getOrCreate(source);
        sourceMetadata.setTestName("copiedName");
        sourceMetadata.putVariableName(0, "count");
        sourceMetadata.putVariableName(1, "label");
        sourceMetadata.addCommentAfter(0, "source comment");
        sourceMetadata.addSectionBreakAfter(1);

        DefaultTestCase target = new DefaultTestCase();
        target.addStatement(new UninterpretedStatement(target, void.class, "System.gc();"));
        target.addStatement(new IntPrimitiveStatement(target, 7));

        TestPresentationMetadata.copyTo(source, target, 1);

        TestPresentationMetadata targetMetadata = TestPresentationMetadata.get(target);
        assertNotNull(targetMetadata);
        assertEquals("copiedName", targetMetadata.getTestName());
        assertEquals("count", targetMetadata.getVariableName(1));
        assertNull(targetMetadata.getVariableName(2), "out-of-range target position must be dropped");
        assertEquals("source comment", targetMetadata.getCommentsAfter(1).get(0));
        assertFalse(targetMetadata.hasSectionBreakAfter(2));
    }

    @Test
    void defaultTestCaseClone_preservesPostProcessingMetadata() {
        DefaultTestCase source = new DefaultTestCase();
        source.addStatement(new IntPrimitiveStatement(source, 7));
        source.addStatement(new StringPrimitiveStatement(source, "value"));
        TestPresentationMetadata sourceMetadata = TestPresentationMetadata.getOrCreate(source);
        sourceMetadata.setTestName("cloneKeepsReadableEdits");
        sourceMetadata.putVariableName(0, "count");
        sourceMetadata.putVariableName(1, "label");
        sourceMetadata.addCommentAfter(0, "Prepare the count.");
        sourceMetadata.addSectionBreakAfter(0);

        DefaultTestCase clone = source.clone();

        TestPresentationMetadata cloneMetadata = TestPresentationMetadata.get(clone);
        assertNotNull(cloneMetadata);
        assertEquals("cloneKeepsReadableEdits", cloneMetadata.getTestName());
        assertEquals("count", cloneMetadata.getVariableName(0));
        assertEquals("label", cloneMetadata.getVariableName(1));
        assertEquals("Prepare the count.", cloneMetadata.getCommentsAfter(0).get(0));
        assertTrue(cloneMetadata.hasSectionBreakAfter(0));

        TestCodeVisitor visitor = new TestCodeVisitor();
        clone.accept(visitor);
        String code = visitor.getCode();
        assertTrue(code.contains("int count = 7;"));
        assertTrue(code.contains("// Prepare the count."));
        assertTrue(code.contains("String label = \"value\";"));
    }

    @Test
    void metadataSnapshotRestoreReplacesMutableCollections() {
        TestPresentationMetadata metadata = new TestPresentationMetadata();
        metadata.setTestName("before");
        metadata.putVariableName(0, "count");
        metadata.addCommentAfter(0, "before comment");
        metadata.addSectionBreakAfter(0);
        TestPresentationMetadata snapshot = metadata.copy();

        metadata.setTestName("after");
        metadata.putVariableName(1, "other");
        metadata.addCommentAfter(0, "after comment");
        metadata.addSectionBreakAfter(1);
        metadata.replaceWith(snapshot);

        assertEquals("before", metadata.getTestName());
        assertEquals("count", metadata.getVariableName(0));
        assertNull(metadata.getVariableName(1));
        assertEquals(1, metadata.getCommentsAfter(0).size());
        assertEquals("before comment", metadata.getCommentsAfter(0).get(0));
        assertTrue(metadata.hasSectionBreakAfter(0));
        assertFalse(metadata.hasSectionBreakAfter(1));
    }

    @Test
    void defaultTestCaseSerialization_preservesPostProcessingMetadata() throws Exception {
        DefaultTestCase source = new DefaultTestCase();
        source.addStatement(new IntPrimitiveStatement(source, 7));
        source.addStatement(new StringPrimitiveStatement(source, "value"));
        TestPresentationMetadata sourceMetadata = TestPresentationMetadata.getOrCreate(source);
        sourceMetadata.setTestName("serializedReadableEdits");
        sourceMetadata.putVariableName(0, "count");
        sourceMetadata.putVariableName(1, "label");
        sourceMetadata.addCommentAfter(0, "Prepare the count.");
        sourceMetadata.addSectionBreakAfter(0);

        DefaultTestCase restored = roundTrip(source);

        TestPresentationMetadata restoredMetadata = TestPresentationMetadata.get(restored);
        assertNotNull(restoredMetadata);
        assertEquals("serializedReadableEdits", restoredMetadata.getTestName());
        assertEquals("count", restoredMetadata.getVariableName(0));
        assertEquals("label", restoredMetadata.getVariableName(1));
        assertEquals("Prepare the count.", restoredMetadata.getCommentsAfter(0).get(0));
        assertTrue(restoredMetadata.hasSectionBreakAfter(0));

        TestCodeVisitor visitor = new TestCodeVisitor();
        restored.accept(visitor);
        String code = visitor.getCode();
        assertTrue(code.contains("int count = 7;"));
        assertTrue(code.contains("// Prepare the count."));
        assertTrue(code.contains("String label = \"value\";"));
    }

    @Test
    void defaultTestCaseSerialization_preservesTemplateAssertions() throws Exception {
        DefaultTestCase source = new DefaultTestCase();
        source.addStatement(new IntPrimitiveStatement(source, 7));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(source);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"variableNames\":{\"v0\":\"count\"},"
                        + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"EQUALS\","
                        + "\"expected\":\"7\",\"actual\":\"v0\","
                        + "\"purpose\":\"The value is stable.\"}]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();
        apply(source, references, response);

        DefaultTestCase restored = roundTrip(source);

        assertEquals(1, restored.getAssertions().size());
        Assertion assertion = restored.getAssertions().get(0);
        assertInstanceOf(TemplateCodeAssertion.class, assertion);
        TemplateCodeAssertion template = (TemplateCodeAssertion) assertion;
        assertEquals(TemplateCodeAssertion.Placement.END_OF_TEST, template.getPlacement());
        assertEquals("The value is stable.", template.getPurpose());
        assertDoesNotThrow(() -> template.changeClassLoader(getClass().getClassLoader()));

        TestCodeVisitor visitor = new TestCodeVisitor();
        restored.accept(visitor);
        assertTrue(visitor.getCode().contains("assertEquals(7, count); // The value is stable."),
                visitor.getCode());
    }

    @Test
    void templateAssertionsParticipateInTestCaseAssertionLifecycle() {
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new IntPrimitiveStatement(test, 7));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"EQUALS\","
                        + "\"expected\":\"7\",\"actual\":\"v0\"}]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();
        apply(test, references, response);

        assertTrue(test.hasAssertions());
        assertEquals(1, test.getAssertions().size());
        assertEquals(test.size() + 1, test.sizeWithAssertions());

        Assertion assertion = test.getAssertions().get(0);
        assertSame(test.getStatement(0), assertion.getStatement());
        assertInstanceOf(TemplateCodeAssertion.class, assertion);
        TemplateCodeAssertion template = (TemplateCodeAssertion) assertion;
        assertEquals(TemplateCodeAssertion.Placement.END_OF_TEST, template.getPlacement());
        assertTrue(template.isValid());

        test.removeAssertion(assertion);
        assertFalse(test.hasAssertions());

        apply(test, references, response);
        assertTrue(test.hasAssertions());
        test.removeAssertions();
        assertFalse(test.hasAssertions());
    }

    @Test
    void templateAssertionsCopyThroughAddAssertionsWithHostStatement() {
        DefaultTestCase source = new DefaultTestCase();
        source.addStatement(new IntPrimitiveStatement(source, 7));
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(source);
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,"
                        + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"EQUALS\","
                        + "\"expected\":\"7\",\"actual\":\"v0\"}]}",
                references.toParseContext(PostProcessingOptions.fromProperties())).getResponse();
        apply(source, references, response);

        DefaultTestCase target = new DefaultTestCase();
        target.addStatement(new IntPrimitiveStatement(target, 7));
        target.addAssertions(source);

        assertEquals(1, target.getAssertions().size());
        Assertion copied = target.getAssertions().get(0);
        assertSame(target.getStatement(0), copied.getStatement());
        assertInstanceOf(TemplateCodeAssertion.class, copied);
        assertEquals(TemplateCodeAssertion.Placement.END_OF_TEST,
                ((TemplateCodeAssertion) copied).getPlacement());

        TestCodeVisitor visitor = new TestCodeVisitor();
        target.accept(visitor);
        assertTrue(visitor.getCode().contains("assertEquals(7, "));
        assertFalse(visitor.getCode().contains("assertEquals(7, v0);"));
    }

    public static final class ExceptionApplierFixture {
        public ExceptionApplierFixture(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("negative");
            }
        }

        public int compute(int value) {
            return value + 1;
        }

        public int readChecked(int value) throws IOException {
            if (value < 0) {
                throw new IOException("bad io");
            }
            return value;
        }
    }

    public static final class ReflectiveConstructorFixture {
        private ReflectiveConstructorFixture(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("private negative");
            }
        }
    }

    @Test
    void apply_wrapsMethodStatementWithExpectedExceptionAndChopsTrailingStatements() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.TARGET_CLASS = ExceptionApplierFixture.class.getName();
        Properties.CLASS_PREFIX = ExceptionApplierFixture.class.getPackage().getName();

        DefaultTestCase test = new DefaultTestCase();
        VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, -1));
        VariableReference fixture = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                        ExceptionApplierFixture.class),
                Collections.singletonList(arg)));
        VariableReference firstResult = test.addStatement(new MethodStatement(
                test,
                new GenericMethod(ExceptionApplierFixture.class.getMethod("compute", int.class),
                        ExceptionApplierFixture.class),
                fixture,
                Collections.singletonList(arg)));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(ExceptionApplierFixture.class.getMethod("compute", int.class),
                        ExceptionApplierFixture.class),
                fixture,
                Collections.singletonList(firstResult)));

        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        String json = "{"
                + "\"schemaVersion\":2,"
                + "\"expectedOutcome\":\"THROWS\","
                + "\"variableNames\":{\"v0\":\"negativeInput\",\"v1\":\"fixture\",\"v2\":\"firstOut\",\"v3\":\"trailingOut\"},"
                + "\"comments\":["
                + "{\"afterStatementId\":\"s0\",\"text\":\"Prepare negative input.\"},"
                + "{\"afterStatementId\":\"s2\",\"text\":\"Trigger documented exception.\"},"
                + "{\"afterStatementId\":\"s3\",\"text\":\"Trailing comment.\"}],"
                + "\"sectionBreaksAfter\":[\"s1\",\"s2\",\"s3\"],"
                + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\","
                + "\"statementId\":\"s2\",\"exceptionType\":\"IllegalArgumentException\","
                + "\"expectedMessage\":\"negative\",\"purpose\":\"Negative inputs must fail.\"}]"
                + "}";
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                json, references.toParseContext(options)).getResponse();

        LlmPostProcessingEditApplier.ApplyResult result = LlmPostProcessingEditApplier.apply(
                test, references, response, true, null, options);

        assertEquals(1, result.getAssertionsApplied());
        assertEquals(3, test.size());
        assertTrue(test.hasAssertions());
        assertEquals(1, test.getStatement(2).getAssertions().size());
        assertInstanceOf(ExpectedExceptionAssertion.class, result.getAppliedAssertions().get(0));
        TestPresentationMetadata metadata = TestPresentationMetadata.get(test);
        assertEquals("negativeInput", metadata.getVariableName(0));
        assertNull(metadata.getVariableName(3));
        assertEquals(1, metadata.getCommentsAfter(0).size());
        assertEquals(1, metadata.getCommentsAfter(2).size());
        assertTrue(metadata.getCommentsAfter(3).isEmpty());
        assertTrue(metadata.hasSectionBreakAfter(1));
        assertFalse(metadata.hasSectionBreakAfter(2));

        for (Properties.OutputFormat format : new Properties.OutputFormat[]{
                Properties.OutputFormat.JUNIT3,
                Properties.OutputFormat.JUNIT4,
                Properties.OutputFormat.JUNIT5}) {
            Properties.TEST_FORMAT = format;
            TestCodeVisitor visitor = new TestCodeVisitor();
            test.accept(visitor);
            String code = visitor.getCode();
            assertTrue(code.contains("// Negative inputs must fail."), code);
            assertTrue(code.contains("try {"), code);
            assertTrue(code.contains("fixture.compute(negativeInput);"), code);
            assertTrue(code.contains("fail(\"Expecting exception: IllegalArgumentException\");"), code);
            assertTrue(code.contains("} catch (IllegalArgumentException e) {"), code);
            assertTrue(code.contains("assertTrue(e.getMessage() != null && e.getMessage().contains(\"negative\"));"), code);
            assertFalse(code.contains("verifyException("), code);
            assertFalse(code.contains("// Undeclared exception!"), code);
            assertFalse(code.contains("trailingOut"), code);
            assertFalse(code.contains("Trailing comment."), code);
        }
    }

    @Test
    void apply_wrapsConstructorStatementWithExpectedExceptionAndChopsDependentCalls() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.TARGET_CLASS = ExceptionApplierFixture.class.getName();
        Properties.CLASS_PREFIX = ExceptionApplierFixture.class.getPackage().getName();

        DefaultTestCase test = new DefaultTestCase();
        VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, -5));
        VariableReference fixture = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                        ExceptionApplierFixture.class),
                Collections.singletonList(arg)));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(ExceptionApplierFixture.class.getMethod("compute", int.class),
                        ExceptionApplierFixture.class),
                fixture,
                Collections.singletonList(arg)));

        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        String json = "{"
                + "\"schemaVersion\":2,"
                + "\"expectedOutcome\":\"THROWS\","
                + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\","
                + "\"statementId\":\"s1\",\"exceptionType\":\"java.lang.IllegalArgumentException\"}]"
                + "}";
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                json, references.toParseContext(options)).getResponse();

        LlmPostProcessingEditApplier.ApplyResult result = LlmPostProcessingEditApplier.apply(
                test, references, response, true, null, options);

        assertEquals(1, result.getAssertionsApplied());
        assertEquals(2, test.size());
        TestCodeVisitor visitor = new TestCodeVisitor();
        test.accept(visitor);
        String code = visitor.getCode();
        assertTrue(code.contains("try {"), code);
        assertTrue(code.contains("new LlmPostProcessingEditApplierTest.ExceptionApplierFixture("), code);
        assertTrue(code.contains("fail(\"Expecting exception: IllegalArgumentException\");"), code);
        assertTrue(code.contains("} catch (IllegalArgumentException e) {"), code);
        assertFalse(code.contains(".compute("), code);
        assertFalse(code.contains("= null;"), code);
    }

    @Test
    void testCodeVisitor_usesCheckedExceptionGuardOnlyWhenNotDeclared() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;

        DefaultTestCase declaredTest = new DefaultTestCase();
        VariableReference arg1 = declaredTest.addStatement(new IntPrimitiveStatement(declaredTest, -1));
        VariableReference fixture1 = declaredTest.addStatement(new ConstructorStatement(
                declaredTest,
                new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                        ExceptionApplierFixture.class),
                Collections.singletonList(arg1)));
        declaredTest.addStatement(new MethodStatement(
                declaredTest,
                new GenericMethod(ExceptionApplierFixture.class.getMethod("readChecked", int.class),
                        ExceptionApplierFixture.class),
                fixture1,
                Collections.singletonList(arg1)));
        declaredTest.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                "a0", IOException.class.getCanonicalName(), "bad io", null));

        TestCodeVisitor declaredVisitor = new TestCodeVisitor();
        declaredTest.accept(declaredVisitor);
        String declaredCode = declaredVisitor.getCode();
        assertTrue(declaredCode.contains("} catch (IOException e) {"), declaredCode);
        assertFalse(declaredCode.contains("instanceof IOException"), declaredCode);
        assertTrue(declaredVisitor.getImports().contains(IOException.class));

        DefaultTestCase undeclaredTest = new DefaultTestCase();
        VariableReference arg2 = undeclaredTest.addStatement(new IntPrimitiveStatement(undeclaredTest, -1));
        VariableReference fixture2 = undeclaredTest.addStatement(new ConstructorStatement(
                undeclaredTest,
                new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                        ExceptionApplierFixture.class),
                Collections.singletonList(arg2)));
        undeclaredTest.addStatement(new MethodStatement(
                undeclaredTest,
                new GenericMethod(ExceptionApplierFixture.class.getMethod("compute", int.class),
                        ExceptionApplierFixture.class),
                fixture2,
                Collections.singletonList(arg2)));
        undeclaredTest.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                "a0", IOException.class.getCanonicalName(), "bad io", null));

        TestCodeVisitor undeclaredVisitor = new TestCodeVisitor();
        undeclaredTest.accept(undeclaredVisitor);
        String undeclaredCode = undeclaredVisitor.getCode();
        assertTrue(undeclaredCode.contains("} catch (Throwable e) {"), undeclaredCode);
        assertTrue(undeclaredCode.contains("if (!(e instanceof IOException)) {"), undeclaredCode);
        assertTrue(undeclaredCode.contains("throw e;"), undeclaredCode);
        assertTrue(undeclaredCode.contains("assertTrue(e.getMessage() != null && e.getMessage().contains(\"bad io\"));"),
                undeclaredCode);
        assertTrue(undeclaredVisitor.getImports().contains(IOException.class));
    }

    @Test
    void testCodeVisitor_suppressesAutomaticWrapThrowingInIntendedExceptionMode() throws Exception {
        DefaultTestCase test = new DefaultTestCase();
        VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, 1));
        VariableReference fixture = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                        ExceptionApplierFixture.class),
                Collections.singletonList(arg)));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(ExceptionApplierFixture.class.getMethod("compute", int.class),
                        ExceptionApplierFixture.class),
                fixture,
                Collections.singletonList(arg)));
        ExecutionResult executionResult = new ExecutionResult(test);
        executionResult.reportNewThrownException(2, new NullPointerException("mutant crash"));

        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        Properties.EXCEPTION_ORACLE_ENABLED = false;
        TestCodeVisitor regressionVisitor = new TestCodeVisitor();
        regressionVisitor.setExceptions(executionResult.getCopyOfExceptionMapping());
        test.accept(regressionVisitor);
        assertTrue(regressionVisitor.getCode().contains("catch(NullPointerException"),
                regressionVisitor.getCode());

        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = false;
        TestCodeVisitor intendedValueOnlyVisitor = new TestCodeVisitor();
        intendedValueOnlyVisitor.setExceptions(executionResult.getCopyOfExceptionMapping());
        test.accept(intendedValueOnlyVisitor);
        assertTrue(intendedValueOnlyVisitor.getCode().contains("catch(NullPointerException"),
                intendedValueOnlyVisitor.getCode());

        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        TestCodeVisitor intendedNormalVisitor = new TestCodeVisitor();
        intendedNormalVisitor.setExceptions(executionResult.getCopyOfExceptionMapping());
        test.accept(intendedNormalVisitor);
        String normalCode = intendedNormalVisitor.getCode();
        assertFalse(normalCode.contains("try {"), normalCode);
        assertFalse(normalCode.contains("NullPointerException"), normalCode);
        assertFalse(normalCode.contains("// Undeclared exception!"), normalCode);

        test.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                "a0", IllegalArgumentException.class.getCanonicalName(), null, null));
        TestCodeVisitor intendedExceptionVisitor = new TestCodeVisitor();
        intendedExceptionVisitor.setExceptions(executionResult.getCopyOfExceptionMapping());
        test.accept(intendedExceptionVisitor);
        String exceptionCode = intendedExceptionVisitor.getCode();
        assertTrue(exceptionCode.contains("fail(\"Expecting exception: IllegalArgumentException\");"),
                exceptionCode);
        assertTrue(exceptionCode.contains("} catch (IllegalArgumentException e) {"), exceptionCode);
        assertFalse(exceptionCode.contains("NullPointerException"), exceptionCode);
        assertFalse(exceptionCode.contains("verifyException("), exceptionCode);
    }

    @Test
    void expectedExceptionAssertion_participatesInCloneSerializationUnstableAndReconciliation() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;

        DefaultTestCase test = new DefaultTestCase();
        VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, -1));
        test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                        ExceptionApplierFixture.class),
                Collections.singletonList(arg)));
        ExpectedExceptionAssertion assertion = new ExpectedExceptionAssertion(
                "a0", IllegalArgumentException.class.getCanonicalName(), "negative", "Must reject negative");
        assertion.setComment("// Must reject negative");
        test.getStatement(1).addAssertion(assertion);

        DefaultTestCase cloned = test.clone();
        assertEquals(1, cloned.getAssertions().size());
        assertInstanceOf(ExpectedExceptionAssertion.class, cloned.getAssertions().get(0));

        DefaultTestCase restored = roundTrip(test);
        assertEquals(1, restored.getAssertions().size());
        assertInstanceOf(ExpectedExceptionAssertion.class, restored.getAssertions().get(0));

        restored.setUnstable(true);
        TestCodeVisitor unstableVisitor = new TestCodeVisitor();
        restored.accept(unstableVisitor);
        String unstableCode = unstableVisitor.getCode();
        assertTrue(unstableCode.contains("// fail(\"Expecting exception: IllegalArgumentException\");"),
                unstableCode);
        assertTrue(unstableCode.contains("// assertTrue("), unstableCode);

        TestSuiteChromosome suite = new TestSuiteChromosome();
        TestChromosome chromosome = new TestChromosome();
        chromosome.setTestCase(test);
        suite.addTest(chromosome);
        assertEquals(1, PostProcessingAssertionReconciler.countTemplateAssertions(suite));
        PostProcessingAssertionReconciler.Reconciliation reconciliation =
                PostProcessingAssertionReconciler.reconcile(suite, 1, true);
        assertEquals(1, reconciliation.shipped());
        assertEquals(0, reconciliation.removedUnstable());
        String signature = LlmPostProcessor.assertionSignatureForSession(assertion);
        assertEquals(Integer.valueOf(1), reconciliation.shippedBySignature().get(signature));

        PostProcessingSession session = new PostProcessingSession();
        session.recordCompileRemoved(Collections.<TestCase>singletonList(test));
        assertEquals(Integer.valueOf(1), session.compileRemovedAssertions.get(signature));
    }

    @Test
    void testCodeVisitor_unwrapsInvocationTargetExceptionForReflectiveConstructors() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;

        Constructor<ReflectiveConstructorFixture> privateCtor =
                ReflectiveConstructorFixture.class.getDeclaredConstructor(int.class);

        DefaultTestCase test = new DefaultTestCase();
        VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, -1));
        test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(privateCtor, ReflectiveConstructorFixture.class),
                Collections.singletonList(arg)));
        TestPresentationMetadata.getOrCreate(test).putVariableName(0, "cause");
        test.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                "a0", IllegalArgumentException.class.getCanonicalName(), "private negative", null));

        TestCodeVisitor visitor = new TestCodeVisitor();
        test.accept(visitor);
        String code = visitor.getCode();
        assertTrue(code.contains(".newInstance("), code);
        assertTrue(code.contains("} catch (InvocationTargetException e) {"), code);
        assertTrue(code.contains("Throwable cause1 = e.getCause();"), code);
        assertTrue(code.contains("if (!(cause1 instanceof IllegalArgumentException)) {"), code);
        assertTrue(code.contains("throw cause1 != null ? cause1 : e;"), code);
        assertTrue(code.contains("assertTrue(cause1.getMessage() != null && cause1.getMessage().contains(\"private negative\"));"),
                code);
        assertTrue(visitor.getImports().contains(InvocationTargetException.class));
    }

    @Test
    void testCodeVisitor_placesFailAfterCatchForAssertionErrorAndSupertypes() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;

        for (Class<?> exType : new Class<?>[]{AssertionError.class, Throwable.class}) {
            DefaultTestCase test = new DefaultTestCase();
            VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, 1));
            VariableReference fixture = test.addStatement(new ConstructorStatement(
                    test,
                    new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                            ExceptionApplierFixture.class),
                    Collections.singletonList(arg)));
            test.addStatement(new MethodStatement(
                    test,
                    new GenericMethod(ExceptionApplierFixture.class.getMethod("compute", int.class),
                            ExceptionApplierFixture.class),
                    fixture,
                    Collections.singletonList(arg)));
            TestPresentationMetadata.getOrCreate(test).putVariableName(0, "threw");
            test.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                    "a0", exType.getCanonicalName(), "boom", null));

            TestCodeVisitor visitor = new TestCodeVisitor();
            test.accept(visitor);
            String code = visitor.getCode();
            String simpleName = exType.getSimpleName();
            assertTrue(code.contains("boolean threw1 = false;"), code);
            assertTrue(code.contains("} catch (" + simpleName + " e) {"), code);
            assertTrue(code.contains("threw1 = true;"), code);
            assertTrue(code.contains("if (!threw1) {"), code);
            int catchIndex = code.indexOf("} catch (" + simpleName + " e) {");
            int failIndex = code.indexOf("fail(\"Expecting exception: " + simpleName + "\");");
            assertTrue(catchIndex >= 0 && failIndex > catchIndex, code);
        }
    }

    @Test
    void apply_preservesTrailingReadabilityMetadataWhenExpectedExceptionIsInvalid() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;

        DefaultTestCase test = new DefaultTestCase();
        VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, 1));
        VariableReference fixture = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                        ExceptionApplierFixture.class),
                Collections.singletonList(arg)));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(ExceptionApplierFixture.class.getMethod("compute", int.class),
                        ExceptionApplierFixture.class),
                fixture,
                Collections.singletonList(arg)));

        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.setExpectedOutcome("THROWS");
        response.addVariableName("v2", "computedResult");
        response.addComment(new LlmPostProcessingResponse.CommentProposal("s2", "Compute next value."));
        response.addSectionBreakAfter("s1");
        response.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                "   ", "s1", IllegalArgumentException.class.getCanonicalName(), null, "INTENDED", null));

        LlmPostProcessingEditApplier.ApplyResult result = LlmPostProcessingEditApplier.apply(
                test, references, response, true, null, options);

        assertEquals(0, result.getAssertionsApplied());
        assertEquals(3, test.size());
        assertFalse(test.hasAssertions());
        assertEquals(1, result.getVariableNamesApplied());
        assertEquals(1, result.getCommentsApplied());
        assertEquals(1, result.getSectionBreaksApplied());
        TestPresentationMetadata metadata = TestPresentationMetadata.get(test);
        assertEquals("computedResult", metadata.getVariableName(2));
        assertEquals("Compute next value.", metadata.getCommentsAfter(2).get(0));
        assertTrue(metadata.hasSectionBreakAfter(1));
    }

    @Test
    void testSuiteWriter_preservesExceptionAndTrailingValueOraclesInIntendedExceptionMode(@TempDir Path tempDir)
            throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.TARGET_CLASS = ExceptionApplierFixture.class.getName();
        Properties.CLASS_PREFIX = ExceptionApplierFixture.class.getPackage().getName();
        boolean originalScaffolding = Properties.TEST_SCAFFOLDING;
        try {
            Properties.TEST_SCAFFOLDING = false;

            DefaultTestCase exceptionTest = new DefaultTestCase();
            VariableReference arg1 = exceptionTest.addStatement(new IntPrimitiveStatement(exceptionTest, -1));
            exceptionTest.addStatement(new ConstructorStatement(
                    exceptionTest,
                    new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                            ExceptionApplierFixture.class),
                    Collections.singletonList(arg1)));
            exceptionTest.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                    "a0", IllegalArgumentException.class.getCanonicalName(), "negative", null));
            ExecutionResult exceptionResult = new ExecutionResult(exceptionTest);
            exceptionResult.reportNewThrownException(1, new IllegalArgumentException("negative"));

            DefaultTestCase normalTest = new DefaultTestCase();
            VariableReference arg2 = normalTest.addStatement(new IntPrimitiveStatement(normalTest, -1));
            VariableReference fixture2 = normalTest.addStatement(new ConstructorStatement(
                    normalTest,
                    new GenericConstructor(ExceptionApplierFixture.class.getConstructor(int.class),
                            ExceptionApplierFixture.class),
                    Collections.singletonList(arg2)));
            normalTest.addStatement(new MethodStatement(
                    normalTest,
                    new GenericMethod(ExceptionApplierFixture.class.getMethod("compute", int.class),
                            ExceptionApplierFixture.class),
                    fixture2,
                    Collections.singletonList(arg2)));
            LlmPostProcessingReferences normalRefs = LlmPostProcessingReferences.from(normalTest);
            LlmPostProcessingResponse normalResponse = LlmPostProcessingResponseParser.parse(
                    "{\"schemaVersion\":2,\"expectedOutcome\":\"NORMAL\","
                            + "\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"EQUALS\","
                            + "\"expected\":\"0\",\"actual\":\"v2\"}]}",
                    normalRefs.toParseContext(PostProcessingOptions.fromProperties())).getResponse();
            LlmPostProcessingEditApplier.apply(normalTest, normalRefs, normalResponse, true, null,
                    PostProcessingOptions.fromProperties());
            ExecutionResult normalResult = new ExecutionResult(normalTest);
            normalResult.reportNewThrownException(1, new IllegalArgumentException("negative"));

            TestSuiteWriter writer = new TestSuiteWriter();
            writer.insertTest(exceptionTest);
            writer.insertTest(normalTest);
            List<File> generated = writer.writeTestSuite("ExceptionWriter_ESTest", tempDir.toString(),
                    java.util.Arrays.asList(exceptionResult, normalResult));
            assertFalse(generated.isEmpty());
            String written = new String(
                    Files.readAllBytes(generated.get(0).toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(written.contains("fail(\"Expecting exception: IllegalArgumentException\");"), written);
            assertTrue(written.contains("} catch (IllegalArgumentException e) {"), written);
            assertTrue(written.contains("assertEquals(0, "), written);
            assertFalse(written.contains("verifyException("), written);
        } finally {
            Properties.TEST_SCAFFOLDING = originalScaffolding;
        }
    }

    private static DefaultTestCase roundTrip(DefaultTestCase source) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream output = new ObjectOutputStream(bytes)) {
            output.writeObject(source);
        }
        try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (DefaultTestCase) input.readObject();
        }
    }
}
