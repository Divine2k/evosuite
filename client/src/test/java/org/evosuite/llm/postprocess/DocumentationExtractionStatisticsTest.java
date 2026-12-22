package org.evosuite.llm.postprocess;

import org.evosuite.Properties;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.DocumentationCoverageOutcome;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.ExtractionReasonCode;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.TestDocumentationResult;
import org.evosuite.llm.prompt.SourceCodeProvider;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.StringPrimitiveStatement;
import org.evosuite.testcase.statements.numeric.IntPrimitiveStatement;
import org.evosuite.testcase.variable.VariableReference;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentationExtractionStatisticsTest {

    @TempDir
    Path tempDir;

    private Properties.OracleMode originalOracleMode;
    private boolean originalIncludeClassJavadoc;
    private boolean originalIncludeMethodJavadoc;
    private boolean originalIncludeMethodComments;
    private boolean originalIncludeRuntimeEvidence;
    private String originalSourceRoots;
    private String originalSourcePath;
    private String originalTargetClass;

    @BeforeEach
    void saveProperties() {
        originalOracleMode = Properties.ORACLE_MODE;
        originalIncludeClassJavadoc = Properties.INCLUDE_CLASS_JAVADOC;
        originalIncludeMethodJavadoc = Properties.INCLUDE_METHOD_JAVADOC;
        originalIncludeMethodComments = Properties.INCLUDE_METHOD_COMMENTS;
        originalIncludeRuntimeEvidence = Properties.INCLUDE_RUNTIME_EVIDENCE;
        originalSourceRoots = Properties.LLM_SOURCE_ROOTS;
        originalSourcePath = Properties.LLM_SOURCE_PATH;
        originalTargetClass = Properties.TARGET_CLASS;
    }

    @AfterEach
    void restoreProperties() {
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.INCLUDE_CLASS_JAVADOC = originalIncludeClassJavadoc;
        Properties.INCLUDE_METHOD_JAVADOC = originalIncludeMethodJavadoc;
        Properties.INCLUDE_METHOD_COMMENTS = originalIncludeMethodComments;
        Properties.INCLUDE_RUNTIME_EVIDENCE = originalIncludeRuntimeEvidence;
        Properties.LLM_SOURCE_ROOTS = originalSourceRoots;
        Properties.LLM_SOURCE_PATH = originalSourcePath;
        Properties.TARGET_CLASS = originalTargetClass;
    }

    @Test
    void recordsPerTestFoundAndMissingCountsPerEvidenceTypeAndReasonCode() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "StatsSampleFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Sample class contract. */",
                "public class StatsSampleFixture {",
                "    /** Explicit constructor doc. */",
                "    public StatsSampleFixture() {}",
                "    // Attached comment only",
                "    public int withAttachedOnly() { return 1; }",
                "    public int withBodyOnly() {",
                "        // Body comment only",
                "        return 2;",
                "    }",
                "    public int undocumentedMethod() { return 3; }",
                "}"));

        PostProcessingOptions options = intendedOptions(root, StatsSampleFixture.class.getName());
        TestDocumentationExtractor extractor = newExtractor(options);

        DefaultTestCase test = new DefaultTestCase();
        VariableReference fixtureRef = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        StatsSampleFixture.class.getDeclaredConstructor(),
                        StatsSampleFixture.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(
                        StatsSampleFixture.class.getMethod("withAttachedOnly"),
                        StatsSampleFixture.class),
                fixtureRef,
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(
                        StatsSampleFixture.class.getMethod("withBodyOnly"),
                        StatsSampleFixture.class),
                fixtureRef,
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(
                        StatsSampleFixture.class.getMethod("undocumentedMethod"),
                        StatsSampleFixture.class),
                fixtureRef,
                Collections.emptyList()));
        VariableReference strRef = test.addStatement(new StringPrimitiveStatement(test, "hi"));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(String.class.getMethod("length"), String.class),
                strRef,
                Collections.emptyList()));

        TestDocumentationResult result = extractor.extract(test);
        DocumentationExtractionStatistics stats = result.statistics();

        assertEquals(1, stats.totalTests());
        assertEquals(1, stats.testsWithCutClassJavadoc());
        assertEquals(0, stats.testsMissingCutClassJavadoc());
        assertEquals(1, stats.countFor(DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION));
        assertEquals(0, stats.countFor(DocumentationCoverageOutcome.FULL_DOCUMENTATION));

        assertEquals(5, stats.totalCallableStatements());
        assertEquals(1, stats.constructorStatements());
        assertEquals(4, stats.methodStatements());

        assertEquals(4, stats.classJavadocFound());
        assertEquals(1, stats.classJavadocMissing());
        assertEquals(0.8, stats.classJavadocCoverageRate(), 1e-6);

        assertEquals(1, stats.memberJavadocFound());
        assertEquals(4, stats.memberJavadocMissing());
        assertEquals(0.2, stats.memberJavadocCoverageRate(), 1e-6);

        assertEquals(1, stats.attachedCommentsFound());
        assertEquals(4, stats.attachedCommentsMissing());

        assertEquals(1, stats.bodyCommentsFound());
        assertEquals(4, stats.bodyCommentsMissing());

        assertEquals(2, stats.methodCommentsFound());
        assertEquals(3, stats.methodCommentsMissing());
        assertEquals(0.4, stats.methodCommentsCoverageRate(), 1e-6);

        assertEquals(3, stats.memberDocumentationFound());
        assertEquals(2, stats.memberDocumentationMissing());
        assertEquals(0.6, stats.memberDocumentationCoverageRate(), 1e-6);

        assertEquals(4, stats.anyDocumentationFound());
        assertEquals(1, stats.anyDocumentationMissing());
        assertEquals(0.8, stats.anyDocumentationCoverageRate(), 1e-6);

        assertEquals(3, stats.countFor(ExtractionReasonCode.DOCUMENTED));
        assertEquals(1, stats.countFor(ExtractionReasonCode.CLASS_JAVADOC_ONLY));
        assertEquals(1, stats.countFor(ExtractionReasonCode.EXTERNAL_CLASS));
        assertEquals(0, stats.countFor(ExtractionReasonCode.SOURCE_NOT_FOUND));
    }

    @Test
    void handlesEmptyAndPrimitiveOnlyTestsWithoutDivideByZero() {
        PostProcessingOptions options = intendedOptions(tempDir.resolve("empty"), "");
        TestDocumentationExtractor extractor = newExtractor(options);

        DefaultTestCase primitiveOnly = new DefaultTestCase();
        primitiveOnly.addStatement(new IntPrimitiveStatement(primitiveOnly, 7));

        DocumentationExtractionStatistics stats = extractor.extract(primitiveOnly).statistics();
        assertEquals(1, stats.totalTests());
        assertEquals(0, stats.testsWithCutClassJavadoc());
        assertEquals(0, stats.testsMissingCutClassJavadoc());
        assertEquals(0, stats.totalCallableStatements());
        assertEquals(0.0, stats.classJavadocCoverageRate(), 1e-6);
        assertEquals(0.0, stats.memberJavadocCoverageRate(), 1e-6);
        assertEquals(0.0, stats.memberDocumentationCoverageRate(), 1e-6);
        assertEquals(0.0, stats.anyDocumentationCoverageRate(), 1e-6);
        assertEquals(1, stats.countFor(DocumentationCoverageOutcome.NO_CALLABLE_STATEMENTS));

        DocumentationExtractionStatistics empty = DocumentationExtractionStatistics.empty();
        assertEquals(stats.totalTests(), empty.merge(stats).totalTests());
        assertEquals(stats.totalTests(), stats.merge(empty).totalTests());
    }

    @Test
    void mergesAcrossTestsViaCollectorAndExportsConsistentCsvMapAndSummary() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "StatsSampleFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Sample class contract. */",
                "public class StatsSampleFixture {",
                "    /** Explicit constructor doc. */",
                "    public StatsSampleFixture() {}",
                "}"));

        TestDocumentationExtractor documentedExtractor = newExtractor(
                intendedOptions(root, StatsSampleFixture.class.getName()));
        TestDocumentationExtractor missingCutExtractor = newExtractor(
                intendedOptions(root, StatsMissingCutFixture.class.getName()));

        DefaultTestCase test1 = new DefaultTestCase();
        test1.addStatement(new ConstructorStatement(
                test1,
                new GenericConstructor(
                        StatsSampleFixture.class.getDeclaredConstructor(),
                        StatsSampleFixture.class),
                Collections.emptyList()));

        DefaultTestCase test2 = new DefaultTestCase();
        test2.addStatement(new ConstructorStatement(
                test2,
                new GenericConstructor(
                        StatsMissingCutFixture.class.getDeclaredConstructor(),
                        StatsMissingCutFixture.class),
                Collections.emptyList()));

        DocumentationExtractionStatistics.Collector collector = DocumentationExtractionStatistics.collector();
        collector.record(documentedExtractor.extract(test1));
        collector.record(missingCutExtractor.extract(test2));

        DocumentationExtractionStatistics aggregated = collector.snapshot();
        assertEquals(2, aggregated.totalTests());
        assertEquals(1, aggregated.testsWithCutClassJavadoc());
        assertEquals(1, aggregated.testsMissingCutClassJavadoc());
        assertEquals(1, aggregated.countFor(DocumentationCoverageOutcome.FULL_DOCUMENTATION));
        assertEquals(1, aggregated.countFor(DocumentationCoverageOutcome.FALLBACK_SIGNATURE_ONLY));
        assertEquals(2, aggregated.totalCallableStatements());
        assertEquals(2, aggregated.constructorStatements());
        assertEquals(0, aggregated.methodStatements());
        assertEquals(1, aggregated.memberDocumentationFound());
        assertEquals(1, aggregated.memberDocumentationMissing());
        assertEquals(0.5, aggregated.memberDocumentationCoverageRate(), 1e-6);
        assertEquals(1, aggregated.countFor(ExtractionReasonCode.DOCUMENTED));
        assertEquals(1, aggregated.countFor(ExtractionReasonCode.SOURCE_NOT_FOUND));

        String header = DocumentationExtractionStatistics.csvHeader();
        String row = aggregated.toCsvRow("suite, \"A\"");
        assertTrue(row.startsWith("\"suite, \"\"A\"\"\",2,"));
        String unquotedRow = aggregated.toCsvRow("suite_A");
        assertEquals(header.split(",", -1).length, unquotedRow.split(",", -1).length);
        assertTrue(unquotedRow.contains(",0.5000,"));

        Map<String, Object> map = aggregated.toMap();
        assertEquals(2, map.get("totalTests"));
        assertEquals(1, map.get("memberDocumentationFound"));
        assertEquals(1, map.get("memberDocumentationMissing"));

        String summary = aggregated.toSummaryString();
        assertTrue(summary.contains("tests=2"));
        assertTrue(summary.contains("memberDocs=1/2 (50.0%)"));
        assertTrue(summary.contains("DOCUMENTED=1"));
        assertTrue(summary.contains("SOURCE_NOT_FOUND=1"));

        collector.reset();
        assertEquals(0, collector.snapshot().totalTests());
    }

    @Test
    void countsCutClassJavadocAsMissingWhenDisabledByPolicyForRealTargetClass() throws Exception {
        Path root = tempDir.resolve("src");
        String pkg = "org/evosuite/llm/postprocess/";
        writeJavaFile(root, pkg + "StatsSampleFixture.java", String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Sample class contract. */",
                "public class StatsSampleFixture {",
                "    /** Explicit constructor doc. */",
                "    public StatsSampleFixture() {}",
                "}"));

        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = false;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_SOURCE_ROOTS = root.toString();
        Properties.LLM_SOURCE_PATH = "";
        Properties.TARGET_CLASS = StatsSampleFixture.class.getName();
        PostProcessingOptions options = PostProcessingOptions.fromProperties();

        TestDocumentationExtractor extractor = newExtractor(options);
        DefaultTestCase test = new DefaultTestCase();
        test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(
                        StatsSampleFixture.class.getDeclaredConstructor(),
                        StatsSampleFixture.class),
                Collections.emptyList()));

        DocumentationExtractionStatistics stats = extractor.extract(test).statistics();
        assertEquals(1, stats.totalTests());
        assertEquals(0, stats.testsWithCutClassJavadoc());
        assertEquals(1, stats.testsMissingCutClassJavadoc());
        assertEquals(0, stats.classJavadocFound());
        assertEquals(1, stats.classJavadocMissing());
        assertEquals(1, stats.memberJavadocFound());
        assertEquals(0, stats.memberJavadocMissing());
    }

    private PostProcessingOptions intendedOptions(Path sourceRoot, String targetClass) {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.INCLUDE_CLASS_JAVADOC = true;
        Properties.INCLUDE_METHOD_JAVADOC = true;
        Properties.INCLUDE_METHOD_COMMENTS = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.LLM_SOURCE_ROOTS = sourceRoot.toString();
        Properties.LLM_SOURCE_PATH = "";
        Properties.TARGET_CLASS = targetClass;
        return PostProcessingOptions.fromProperties();
    }

    private TestDocumentationExtractor newExtractor(PostProcessingOptions options) {
        return new TestDocumentationExtractor(
                options,
                new DeclaringClassSourceResolver(new SourceCodeProvider(tempDir), options),
                new JavaSourceDocumentationExtractor(),
                new MemberSignatureMatcher());
    }

    private static Path writeJavaFile(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        return file;
    }
}

class StatsSampleFixture {
    public StatsSampleFixture() {
    }

    public int withAttachedOnly() {
        return 1;
    }

    public int withBodyOnly() {
        return 2;
    }

    public int undocumentedMethod() {
        return 3;
    }
}

class StatsMissingCutFixture {
    public StatsMissingCutFixture() {
    }
}
