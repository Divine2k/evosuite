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
package org.evosuite.junit.writer;

import org.apache.commons.lang3.StringEscapeUtils;
import org.evosuite.PhaseMemoryGuard;
import org.evosuite.Properties;
import org.evosuite.Properties.OutputGranularity;
import org.evosuite.TimeController;
import org.evosuite.junit.UnitTestAdapter;
import org.evosuite.junit.naming.methods.CoverageGoalTestNameGenerationStrategy;
import org.evosuite.junit.naming.methods.NumberedTestNameGenerationStrategy;
import org.evosuite.junit.naming.methods.PresentationMetadataTestNameStrategy;
import org.evosuite.junit.naming.methods.TestNameGenerationStrategy;
import org.evosuite.result.TestGenerationResultBuilder;
import org.evosuite.runtime.*;
import org.evosuite.runtime.TooManyResourcesException;
import org.evosuite.runtime.annotation.EvoSuiteEndsOnResourceLimit;
import org.evosuite.runtime.testdata.EnvironmentDataList;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.TestCodeVisitor;
import org.evosuite.testcase.TestFitnessFunction;
import org.evosuite.testcase.dmon.DmonCoordinator;
import org.evosuite.testcase.execution.CodeUnderTestException;
import org.evosuite.testcase.execution.ExecutionResult;
import org.evosuite.testcase.execution.ExecutionTraceImpl;
import org.evosuite.testcase.execution.TestCaseExecutor;
import org.evosuite.testcase.statements.FunctionalMockStatement;
import org.evosuite.testsuite.PrefixMergingInserter;
import org.evosuite.utils.FileIOUtils;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;

import java.io.File;
import java.io.PrintStream;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.evosuite.junit.writer.TestSuiteWriterUtils.*;

/**
 * Class used to generate the source code of the JUnit test cases.
 * <p/>
 * <p/>
 * NOTE: a test case should only access to the following packages
 * <ul>
 * <li> Java API
 * <li> Junit
 * <li> org.evosuite.runtime.*
 * </ul>
 *
 * @author Gordon Fraser
 */
public class TestSuiteWriter implements Opcodes {

    private static final Logger logger = LoggerFactory.getLogger(TestSuiteWriter.class);

    public static final String NOT_GENERATED_TEST_NAME = "notGeneratedAnyTest";

    protected TestCaseExecutor executor = TestCaseExecutor.getInstance();

    protected List<TestCase> testCases = new ArrayList<>();

    protected Map<Integer, String> testComment = new HashMap<>();

    private final UnitTestAdapter adapter = TestSuiteWriterUtils.getAdapter();

    private final TestCodeVisitor visitor = new TestCodeVisitor();

    private static final String NEWLINE = java.lang.System.getProperty("line.separator");

    private TestNameGenerationStrategy nameGenerator = null;
    private List<String> extensionInitializationOrder = Collections.emptyList();
    private Scaffolding.ReplaySnapshot replayScaffoldingSnapshot = null;
    private final Set<String> emittedMethodNames = new HashSet<>();
    private final Map<String, Integer> emittedMethodNameSuffixes = new HashMap<>();
    private final List<String> testMethodNames = new ArrayList<>();

    /**
     * Set the order in which extensions should be initialized.
     *
     * @param extensionInitializationOrder the list of extension names.
     */
    public void setExtensionInitializationOrder(List<String> extensionInitializationOrder) {
        if (extensionInitializationOrder == null || extensionInitializationOrder.isEmpty()) {
            this.extensionInitializationOrder = Collections.emptyList();
            return;
        }
        this.extensionInitializationOrder = new ArrayList<>(extensionInitializationOrder);
    }

    /**
     * Use a stable class-reset snapshot when rendering scaffolding. This is
     * intentionally optional so ordinary generation keeps discovering reset
     * classes through the end of the writer phase.
     */
    public void setReplayScaffoldingSnapshot(Scaffolding.ReplaySnapshot snapshot) {
        this.replayScaffoldingSnapshot = snapshot;
    }

    /**
     * Add test to suite. If the test is a prefix of an existing test, just keep
     * existing test. If an existing test is a prefix of the test, replace the
     * existing test.
     *
     * @return Index of the test case
     */
    public int insertTest(TestCase test) {
        return PrefixMergingInserter.insert(testCases, test, Function.identity(), logger);
    }

    /**
     * Insert test.
     */
    public int insertTest(TestCase test, String comment) {
        int id = insertTest(test);
        if (testComment.containsKey(id)) {
            if (!testComment.get(id).contains(comment)) {
                testComment.put(id, testComment.get(id) + NEWLINE + METHOD_SPACE + "//"
                        + comment);
            }
        } else {
            testComment.put(id, comment);
        }
        return id;
    }

    /**
     * Insert tests.
     * Insert all tests.
     */
    public void insertTests(List<TestCase> tests) {
        for (TestCase test : tests) {
            insertTest(test);
        }
    }

    /**
     * Insert all tests.
     */
    public void insertAllTests(List<TestCase> tests) {
        testCases.addAll(tests);
    }

    /**
     * Get all test cases.
     */
    public List<TestCase> getTestCases() {
        return testCases;
    }

    /**
     * Create JUnit test suite for class.
     *
     * @param name      Name of the class
     * @param directory Output directory
     */
    public List<File> writeTestSuite(String name, String directory, List<ExecutionResult> cachedResults)
            throws IllegalArgumentException {

        testMethodNames.clear();
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Empty test class name");
        }
        if (!name.endsWith("Test")) {
            /*
             * This is VERY important, as otherwise tests can get ignored by "mvn test"
             */
            throw new IllegalArgumentException(
                    "Test classes should have name ending with 'Test'. Invalid input name: " + name);
        }
        TestOutputMode outputMode = TestSuiteWriterUtils.resolveTestOutputMode();
        if (Properties.TEST_FORMAT == Properties.OutputFormat.JUNIT3
                && outputMode == TestOutputMode.LEGACY_SCAFFOLDING_FILE) {
            throw new IllegalStateException("JUnit3 output with scaffolding is not supported. "
                    + "Use JUNIT4/JUNIT5, disable scaffolding, or enable no_runtime_dependency.");
        }

        List<File> generated = new ArrayList<>();
        String dir = TestSuiteWriterUtils.makeDirectory(directory);
        String content = "";

        // Execute all tests
        executor.newObservers();
        //be sure it is active here, as JUnit checks might have left it to false
        LoopCounter.getInstance().setActive(true);

        List<ExecutionResult> results = new ArrayList<>();
        // When the writer is invoked after a post-processing failure the JVM may already be near
        // OOM, and re-executing more tests here can push it over the edge.
        PhaseMemoryGuard memoryGuard =
                new PhaseMemoryGuard(this::freeHeapBytes, this::collectGarbage,
                        PhaseMemoryGuard.defaultThresholdBytes());
        for (TestCase test : testCases) {
            boolean budgetExhausted = !TimeController.getInstance().hasTimeToExecuteATestCase();
            if (!budgetExhausted && !memoryGuard.isExhaustedAlready() && memoryGuard.isExhausted()) {
                logger.warn("Test execution during JUnit write skipped: free memory below {} MB threshold; "
                                + "falling back to cached results to avoid OOM",
                        memoryGuard.getThresholdBytes() / 1024 / 1024);
            }
            boolean memoryCritical = memoryGuard.isExhaustedAlready();
            if (budgetExhausted || memoryCritical) {
                // Try to use a cached result; if none exists, fall back to placeholder
                boolean added = false;
                for (ExecutionResult result : cachedResults) {
                    if (result != null && result.test == test) {
                        logger.info("Using cached result");
                        results.add(result);
                        added = true;
                        break;
                    }
                }
                if (!added) {
                    logger.info("{}; using empty result",
                            budgetExhausted ? "No time left and no cached result"
                                    : "Memory critical and no cached result");
                    // Keep results parallel-indexed to testCases for downstream
                    // strategies (e.g. NumberedTestNameGenerationStrategy).
                    // Set a non-null empty trace so goal.isCovered(result) and
                    // other consumers don't NPE on result.getTrace().
                    ExecutionResult placeholder = new ExecutionResult(test, null);
                    placeholder.setTrace(new ExecutionTraceImpl());
                    results.add(placeholder);
                }
            } else {
                ExecutionResult result = runTest(test);
                results.add(result);
            }
        }

        Properties.TestNamingStrategy effectiveNamingStrategy = Properties.TEST_NAMING_STRATEGY;

        if (effectiveNamingStrategy == Properties.TestNamingStrategy.NUMBERED) {
            nameGenerator = new NumberedTestNameGenerationStrategy(testCases);
        } else if (effectiveNamingStrategy == Properties.TestNamingStrategy.COVERAGE) {
            nameGenerator = new CoverageGoalTestNameGenerationStrategy(testCases, results);
        } else {
            throw new RuntimeException("Unsupported naming strategy: " + effectiveNamingStrategy);
        }
        nameGenerator = new PresentationMetadataTestNameStrategy(nameGenerator);

        // Avoid downcasts that could break
        removeUnnecessaryDownCasts(results);

        // Sometimes some timeouts lead to assertions being attached to statements
        // related to exceptions. This is not currently handled, so as a workaround
        // let's try to remove any remaining assertions. TODO: Better solution
        removeAssertionsAfterException(results);

        RuntimeRequirements requirements = replayScaffoldingSnapshot == null
                ? RuntimeRequirements.fromResults(results)
                // the bodies follow the results of this execution, so a replayed file needs
                // the imports of whatever they use on top of the snapshot
                : replayScaffoldingSnapshot.getRuntimeRequirements()
                        .union(RuntimeRequirements.fromResults(results));


        if (Properties.OUTPUT_GRANULARITY == OutputGranularity.MERGED || testCases.size() == 0) {
            File file = new File(dir + "/" + name + ".java");
            content = getUnitTestsAllInSameFile(name, results, requirements);
            FileIOUtils.writeFile(content, file);
            generated.add(file);
        } else {
            for (int i = 0; i < testCases.size(); i++) {
                File file = new File(dir + "/" + name + "_" + i + ".java"); // e.g., dir/Foo_ESTest_0.java
                String testCode = getOneUnitTestInAFile(name, i, results, requirements);
                FileIOUtils.writeFile(testCode, file);
                content += testCode;
                generated.add(file);
            }
        }

        if (requirements.isScaffoldingFileMode()) {
            String scaffoldingName = Scaffolding.getFileName(name);
            File file = new File(dir + "/" + scaffoldingName + ".java");
            String scaffoldingContent = Scaffolding.getScaffoldingFileContent(
                    name, results, requirements, replayScaffoldingSnapshot);
            FileIOUtils.writeFile(scaffoldingContent, file);
            generated.add(file);
            content += scaffoldingContent;
        }

        writeCoveredGoalsFile();

        TestGenerationResultBuilder.getInstance().setTestSuiteCode(content);
        return generated;
    }

    /**
     * To avoid having completely empty test classes, a no-op test is created.
     *
     * @return code for empty test
     */
    private String getEmptyTest() {
        StringBuilder bd = new StringBuilder();
        bd.append(METHOD_SPACE);
        bd.append("@Test\n");
        bd.append(METHOD_SPACE);
        bd.append("public void " + NOT_GENERATED_TEST_NAME + "() {\n");
        bd.append(BLOCK_SPACE);
        bd.append("// EvoSuite did not generate any tests\n");
        bd.append(METHOD_SPACE);
        bd.append("}\n");
        return bd.toString();
    }

    private void removeUnnecessaryDownCasts(List<ExecutionResult> results) {
        for (ExecutionResult result : results) {
            if (result.test instanceof DefaultTestCase) {
                ((DefaultTestCase) result.test).removeDownCasts();
            }
        }
    }

    private static boolean shouldPreserveIntendedExceptionOracle() {
        return Properties.ORACLE_MODE == Properties.OracleMode.INTENDED
                && Properties.EXCEPTION_ORACLE_ENABLED;
    }

    private void removeAssertionsAfterException(List<ExecutionResult> results) {
        if (shouldPreserveIntendedExceptionOracle()) {
            return;
        }
        for (ExecutionResult result : results) {
            if (result.noThrownExceptions()) {
                continue;
            }
            int exceptionPosition = result.getFirstPositionOfThrownException();
            if (result.test.size() > exceptionPosition) {
                result.test.getStatement(exceptionPosition).removeAssertions();
            }
        }
    }


    /**
     * Create JUnit file for given class name.
     *
     * @param name Name of the class file
     * @return String representation of JUnit test file
     */
    private String getUnitTestsAllInSameFile(String name, List<ExecutionResult> results,
                                             RuntimeRequirements requirements) {

        List<Integer> testIds = IntStream.range(0, testCases.size()).boxed().collect(Collectors.toList());
        return assembleTestFile(name, name, testIds, requirements.needsThreadWrapper(), results, requirements);
    }

    /**
     * Create JUnit file for given class name.
     *
     * @param name   Name of the class file
     * @return String representation of JUnit test file
     */
    private String getOneUnitTestInAFile(String name, int testId, List<ExecutionResult> results,
                                         RuntimeRequirements requirements) {

        ExecutionResult testResult = results.get(testId);
        boolean needsThreadWrapper = testResult.hasSecurityException() || testResult.hasTimeout();

        return assembleTestFile(name + "_" + testId, name, Collections.singletonList(testId),
                needsThreadWrapper, results, requirements);
    }

    /**
     * Assemble one JUnit file declaring {@code className} that extends the scaffolding of
     * {@code scaffoldingName}; an empty {@code testIds} emits the no-op test.
     */
    private String assembleTestFile(String className, String scaffoldingName, List<Integer> testIds,
                                    boolean needsThreadWrapper, List<ExecutionResult> results,
                                    RuntimeRequirements requirements) {
        StringBuilder builder = new StringBuilder();
        resetEmittedMethodNameTracking();

        builder.append(getHeader(className, scaffoldingName, results, requirements));

        if (requirements.isInlineScaffoldingMode()) {
            builder.append(new Scaffolding().getBeforeAndAfterMethods(
                    className, needsThreadWrapper, results, requirements, replayScaffoldingSnapshot));
        }

        if (testIds.isEmpty()) {
            builder.append(getEmptyTest());
        } else {
            for (int testId : testIds) {
                builder.append(testToString(testId, testId, results.get(testId)));
            }
        }
        builder.append(getFooter());

        return builder.toString();
    }

    /** Free heap, including the part the JVM has not claimed from the OS yet. */
    long freeHeapBytes() {
        return PhaseMemoryGuard.currentFreeHeapBytes();
    }

    void collectGarbage() {
        java.lang.System.gc();
    }

    /**
     * Run test.
     */
    protected ExecutionResult runTest(TestCase test) {

        ExecutionResult result = new ExecutionResult(test, null);

        try (DmonCoordinator.Suppression ignored = DmonCoordinator.suppressDmon()) {
            logger.debug("Executing test");
            result = executor.execute(test);
        } catch (Exception e) {
            throw new Error(e);
        }

        return result;
    }


    // -----------------------------------------------------------
    // --------------   code generation methods ------------------
    // -----------------------------------------------------------


    /**
     * Determine packages that need to be imported in the JUnit file.
     */
    protected String getImports(List<ExecutionResult> results, RuntimeRequirements requirements) {
        StringBuilder builder = new StringBuilder();
        Set<Class<?>> imports = new HashSet<>();
        Set<Class<?>> accessedClasses = new HashSet<>();
        boolean wasSecurityException = requirements.hasSecurityException();
        boolean hasException = false;

        for (ExecutionResult result : results) {
            visitor.clearExceptions();
            visitor.setExceptions(result.getCopyOfExceptionMapping());
            result.test.accept(visitor);
            // This is the first rendering since the tests were executed above: from here on
            // their mocks hold the stubs that are written
            FunctionalMockStatement.completePendingStubsWithNulls(result.test);
            imports.addAll(visitor.getImports());
            accessedClasses.addAll(result.test.getAccessedClasses());
            if (!hasException) {
                hasException = !result.noThrownExceptions();
            }
        }
        visitor.clearExceptions();

        if (requirements.usesMocks()) {
            String mockito = Mockito.class.getCanonicalName();
            builder.append("import static " + mockito + ".*;" + NEWLINE);
            imports.add(ViolatedAssumptionAnswer.class);
            imports.add(LenientMockAnswer.class);
        }

        if (hasException && requirements.isRuntimeEnabled()) {
            builder.append("import static " + EvoAssertions.class.getCanonicalName() + ".*;" + NEWLINE);
        }

        if (Properties.RESET_STANDARD_STREAMS) {
            imports.add(PrintStream.class);
            imports.add(DebugGraphics.class);
        }

        if (requirements.needsAgent()) {
            imports.add(EvoRunnerParameters.class);
            if (Properties.TEST_FORMAT == Properties.OutputFormat.JUNIT5) {
                if (requirements.isNewExtensionMode()) {
                    imports.add(EvoSuiteExtension.class);
                } else {
                    imports.add(EvoRunnerJUnit5.class);
                }
                imports.add(RegisterExtension.class);
            } else {
                imports.add(RunWith.class);
                imports.add(EvoRunner.class);
            }
        }

        Set<String> importNames = new HashSet<>();
        for (Class<?> imp : imports) {
            while (imp.isArray()) {
                imp = imp.getComponentType();
            }
            if (imp.isPrimitive()) {
                continue;
            }
            if (imp.getName().startsWith("java.lang")) {
                String name = imp.getName().replace("java.lang.", "");
                if (!name.contains(".")) {
                    continue;
                }
            }
            if (!imp.getName().contains(".")) {
                continue;
            }
            // Avoid single-type imports of nested classes (eg Outer.Inner), which can
            // easily collide on simple names such as "Factory" across different owners.
            // Import the top-level declaring class instead; references are emitted as
            // Outer.Inner (or fully-qualified when needed), which remains compilable.
            if (imp.getName().contains("$")) {
                Class<?> topLevel = imp;
                while (topLevel.getEnclosingClass() != null) {
                    topLevel = topLevel.getEnclosingClass();
                }
                if (topLevel.getCanonicalName() != null && !topLevel.getCanonicalName().isEmpty()) {
                    importNames.add(topLevel.getCanonicalName());
                }
            } else {
                importNames.add(imp.getName());
            }
        }

        for (Class<?> klass : EnvironmentDataList.getListOfClasses()) {
            //TODO: not paramount, but best if could check if actually used in the test suite
            if (accessedClasses.contains(klass)) {
                importNames.add(klass.getCanonicalName());
            }
        }

        boolean needsThreadWrapper = wasSecurityException
                || results.stream().anyMatch(ExecutionResult::hasTimeout);
        if (needsThreadWrapper) {
            //Add import info for EvoSuite classes used in the generated test suite
            importNames.add(java.util.concurrent.ExecutorService.class.getCanonicalName());
            importNames.add(java.util.concurrent.Executors.class.getCanonicalName());
            importNames.add(java.util.concurrent.Future.class.getCanonicalName());
        }

        if (requirements.isInlineScaffoldingMode()) {
            importNames.addAll(Scaffolding.getScaffoldingImports(requirements));
        }

        // If a CodeUnderTestException happens, the test will be chopped before that exception
        // but it would still be in the imports
        importNames.remove(CodeUnderTestException.class.getCanonicalName());

        List<String> importsSorted = new ArrayList<>(importNames);

        Collections.sort(importsSorted);
        for (String imp : importsSorted) {
            builder.append("import ");
            builder.append(imp);
            builder.append(";");
            builder.append(NEWLINE);
        }

        builder.append(NEWLINE);

        return builder.toString();
    }

    private String getSortedImports(List<ExecutionResult> results, RuntimeRequirements requirements) {
        String rawImports = adapter.getImports() + getImports(results, requirements);
        SortedSet<String> normalImports = new TreeSet<>();
        SortedSet<String> staticImports = new TreeSet<>();
        Set<String> seenNormalSimpleNames = new LinkedHashSet<>();
        Set<String> seenStaticSimpleNames = new LinkedHashSet<>();

        String[] lines = rawImports.split("\\R");
        for (String line : lines) {
            String trimmed = line == null ? "" : line.trim();
            if (!trimmed.startsWith("import ")) {
                continue;
            }
            if (trimmed.startsWith("import static ")) {
                String normalized = normalizeImportLine(trimmed);
                String simpleName = TestSuiteWriterUtils.importSimpleName(normalized);
                if (simpleName == null || !seenStaticSimpleNames.add(simpleName)) {
                    continue;
                }
                staticImports.add(normalized);
            } else {
                String normalized = normalizeImportLine(trimmed);
                String simpleName = TestSuiteWriterUtils.importSimpleName(normalized);
                if (simpleName == null || !seenNormalSimpleNames.add(simpleName)) {
                    continue;
                }
                normalImports.add(normalized);
            }
        }

        StringBuilder builder = new StringBuilder();
        for (String importLine : normalImports) {
            builder.append(importLine).append(NEWLINE);
        }
        if (!normalImports.isEmpty() && !staticImports.isEmpty()) {
            builder.append(NEWLINE);
        }
        for (String importLine : staticImports) {
            builder.append(importLine).append(NEWLINE);
        }
        builder.append(NEWLINE);
        return builder.toString();
    }

    private String normalizeImportLine(String importLine) {
        String trimmed = importLine == null ? "" : importLine.trim();
        if (!trimmed.endsWith(";")) {
            trimmed = trimmed + ";";
        }
        return trimmed;
    }


    /**
     * JUnit file header.
     */
    protected String getHeader(String testName, String scaffoldingName, List<ExecutionResult> results,
                               RuntimeRequirements requirements) {
        StringBuilder builder = new StringBuilder();
        builder.append("/*");
        builder.append(NEWLINE);
        builder.append(" * This file was automatically generated by EvoSuite");
        builder.append(NEWLINE);
        builder.append(" * Generation timestamp omitted for deterministic output");
        builder.append(NEWLINE);
        builder.append(" */");
        builder.append(NEWLINE);
        builder.append(NEWLINE);

        if (!Properties.CLASS_PREFIX.equals("")) {
            builder.append("package ");
            builder.append(Properties.CLASS_PREFIX);
            builder.append(";");
            builder.append(NEWLINE);
        }
        builder.append(NEWLINE);

        builder.append(getSortedImports(results, requirements));

        if (requirements.needsAgent()) {
            builder.append(getRunner());
        }

        builder.append(adapter.getClassDefinition(testName));

        if (requirements.isScaffoldingFileMode()) {
            builder.append(" extends ").append(Scaffolding.getFileName(scaffoldingName));
        }

        builder.append(" {");
        builder.append(NEWLINE);
        if (Properties.TEST_FORMAT == Properties.OutputFormat.JUNIT5
                && requirements.needsAgent()) {
            boolean setsProperties = requirements.isNewExtensionMode() && requirements.shouldResetProperties();
            if (requirements.isNewExtensionMode() && !extensionInitializationOrder.isEmpty()) {
                builder.append(METHOD_SPACE).append("private static final String[] EVO_INIT_ORDER = {");
                for (int i = 0; i < extensionInitializationOrder.size(); i++) {
                    if (i > 0) {
                        builder.append(", ");
                    }
                    builder.append("\"").append(escapeClassName(extensionInitializationOrder.get(i))).append("\"");
                }
                builder.append("};").append(NEWLINE);
            }
            if (setsProperties) {
                builder.append(METHOD_SPACE).append("private static final String[] EVO_PROPERTIES = {");
                boolean first = true;
                for (String property : TestSuiteWriterUtils.mergeProperties(results)) {
                    String value = java.lang.System.getProperty(property);
                    if (value == null) {
                        continue;
                    }
                    if (!first) {
                        builder.append(", ");
                    }
                    first = false;
                    builder.append("\"").append(StringEscapeUtils.escapeJava(property)).append("\", \"")
                            .append(StringEscapeUtils.escapeJava(value)).append("\"");
                }
                builder.append("};").append(NEWLINE);
            }
            builder.append(METHOD_SPACE).append("@RegisterExtension").append(NEWLINE);
            if (requirements.isNewExtensionMode()) {
                builder.append(METHOD_SPACE).append("static EvoSuiteExtension runner = new EvoSuiteExtension(")
                        .append(testName).append(".class");
                if (!extensionInitializationOrder.isEmpty()) {
                    builder.append(", EVO_INIT_ORDER");
                } else if (setsProperties) {
                    builder.append(", new String[0]");
                }
                if (setsProperties) {
                    builder.append(", EVO_PROPERTIES");
                }
                builder.append(");").append(NEWLINE);
            } else {
                builder.append(METHOD_SPACE).append("static EvoRunnerJUnit5 runner = new EvoRunnerJUnit5(")
                        .append(testName).append(".class);").append(NEWLINE);
            }
        }
        return builder.toString();
    }

    private static String escapeClassName(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");
    }

    private Object getRunner() {


        String s = Properties.TEST_FORMAT == Properties.OutputFormat.JUNIT5 ? "@EvoRunnerParameters("
                : "@RunWith(EvoRunner.class) @EvoRunnerParameters(";
        List<String> list = new ArrayList<>();

        if (Properties.REPLACE_CALLS) {
            list.add("mockJVMNonDeterminism = true");
        }

        if (Properties.VIRTUAL_FS) {
            list.add("useVFS = true");
        }

        if (Properties.VIRTUAL_NET) {
            list.add("useVNET = true");
        }

        if (Properties.RESET_STATIC_FIELDS) {
            list.add("resetStaticState = true");
        }

        if (Properties.USE_SEPARATE_CLASSLOADER) {
            list.add("separateClassLoader = true");
        }

        if (Properties.REPLACE_GUI) {
            list.add("mockGUI = true");
        }

        list.add("timeout = " + Properties.TIMEOUT);

        if (Properties.REPLACE_CALLS) {
            list.add("maxNumberOfThreads = " + Properties.MAX_STARTED_THREADS);
        }
        list.add("maxNumberOfIterationsPerLoop = " + Properties.MAX_LOOP_ITERATIONS);

        if (Properties.IGNORE_THREADS.length > 0) {
            StringBuilder sb = new StringBuilder();
            sb.append("ignoreThreads = {");
            for (int i = 0; i < Properties.IGNORE_THREADS.length; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append("\"").append(escapeClassName(Properties.IGNORE_THREADS[i])).append("\"");
            }
            sb.append("}");
            list.add(sb.toString());
        }

        if (!list.isEmpty()) {
            s += list.get(0);

            for (int i = 1; i < list.size(); i++) {
                s += ", " + list.get(i);
            }
        }

        s += ") " + NEWLINE;

        return s;
    }

    /**
     * JUnit file footer.
     */
    protected String getFooter() {
        return "}" + NEWLINE;
    }


    /**
     * Whether the test ends on one of EvoSuite's resource limits: the exception that ends it
     * is or wraps a {@link TooManyResourcesException}. Such a test is rendered without a
     * try/catch around that statement and is marked so that the JUnit rule also accepts the
     * stack overflow the same unbounded recursion can end on in a cold JVM. JUnit 3 has no rule
     * to hook into, so its tests are not marked.
     */
    static boolean endsOnResourceLimit(ExecutionResult result) {
        if (Properties.TEST_FORMAT == Properties.OutputFormat.JUNIT3) {
            return false;
        }
        Integer pos = result.getFirstPositionOfThrownException();
        return pos != null && TooManyResourcesException.isOrWraps(result.getExceptionThrownAtPosition(pos));
    }

    /**
     * Convert one test case to a Java method.
     *
     * @param number Number of the test case
     * @param id     Index of the test case
     * @return String representation of test case
     */
    protected String testToString(int number, int id, ExecutionResult result) {

        boolean wasSecurityException = result.hasSecurityException();
        boolean needsThreadWrapper = wasSecurityException || result.hasTimeout();

        String testInfo = getInformation(id);

        StringBuilder builder = new StringBuilder();
        builder.append(NEWLINE);
        if (Properties.TEST_COMMENTS || testComment.containsKey(id)) {
            builder.append(METHOD_SPACE);
            builder.append("//");
            builder.append(testInfo);
            builder.append(NEWLINE);
        }

        // Get the test method name generated in TestNameGenerator
        String methodName = nameGenerator.getName(testCases.get(id));
        if (methodName == null) {
            // if TestNameGenerator did not generate a name, fall back to original naming
            methodName = TestSuiteWriterUtils.getNameOfTest(testCases, number);
        }
        methodName = ensureUniqueMethodName(methodName);
        recordTestMethodName(id, methodName);
        if (endsOnResourceLimit(result)) {
            builder.append(METHOD_SPACE).append("@").append(EvoSuiteEndsOnResourceLimit.class.getName())
                    .append(NEWLINE);
        }
        builder.append(adapter.getMethodDefinition(methodName));

        /*
         * A test case might throw a lot of different kinds of exceptions.
         * These might come from SUT, and might also come from the framework itself (eg, see ExecutorService.submit).
         * Regardless of whether they are declared or not, an exception that propagates to the JUnit framework will
         * result in a failure for the test case. However, there might be some checked exceptions, and for those
         * we need to declare them in the signature with "throws". So, the easiest (but still correct) option
         * is to just declare once to throw any generic Exception, and be done with it once and for all
         */
        builder.append(" throws Throwable ");
        builder.append(" {");
        builder.append(NEWLINE);

        // ---------   start with the body -------------------------
        String codeSpace = INNER_BLOCK_SPACE;

        // No code after an exception should be printed as it would break compilability
        TestCase test = testCases.get(id);

        Integer pos = result.getFirstPositionOfThrownException();
        if (pos != null) {
            if (shouldPreserveIntendedExceptionOracle()) {
                if (result.getExceptionThrownAtPosition(pos) instanceof CodeUnderTestException
                        && !test.hasAssertions()) {
                    test.chop(pos);
                }
            } else if (result.getExceptionThrownAtPosition(pos) instanceof CodeUnderTestException) {
                test.chop(pos);
            } else {
                test.chop(pos + 1);
            }
        }

        if (needsThreadWrapper) {
            if (!Properties.TEST_SCAFFOLDING) {
                builder.append(BLOCK_SPACE);
                builder.append("ExecutorService " + Scaffolding.EXECUTOR_SERVICE
                        + " = Executors.newCachedThreadPool();");
                builder.append(NEWLINE);
            }
            builder.append(BLOCK_SPACE);
            builder.append("Future<?> future = " + Scaffolding.EXECUTOR_SERVICE
                    + ".submit(new Runnable(){ ");
            builder.append(NEWLINE);
            builder.append(INNER_BLOCK_SPACE);
            builder.append(INNER_BLOCK_SPACE);
            builder.append("@Override public void run() { ");
            builder.append(NEWLINE);
            // run() cannot throw checked exceptions, and the body may throw some that are not
            // among the statements' declared exceptions (reflective fallbacks, PrivateAccess
            // helpers, assertion calls on methods that declare checked exceptions), so always wrap
            builder.append(INNER_INNER_BLOCK_SPACE);
            builder.append("try {");
            builder.append(NEWLINE);
            codeSpace = INNER_INNER_INNER_BLOCK_SPACE;
        }

        for (String line : adapter.getTestString(id, test,
                result.getCopyOfExceptionMapping(), visitor).split("\\r?\\n")) {
            builder.append(codeSpace);
            builder.append(line);
            builder.append(NEWLINE);
        }

        if (needsThreadWrapper) {
            Set<Class<?>> exceptions = test.getDeclaredExceptions();
            builder.append(INNER_INNER_BLOCK_SPACE);
            if (!exceptions.isEmpty()) {
                builder.append("} catch(Throwable t) {");
                builder.append(NEWLINE);
                builder.append(INNER_INNER_INNER_BLOCK_SPACE);
                builder.append("  // Need to catch declared exceptions");
                builder.append(NEWLINE);
            } else {
                // Not declared by any statement: still surface it through future.get()
                builder.append("} catch(RuntimeException | Error e) {");
                builder.append(NEWLINE);
                builder.append(INNER_INNER_INNER_BLOCK_SPACE);
                builder.append("  throw e;");
                builder.append(NEWLINE);
                builder.append(INNER_INNER_BLOCK_SPACE);
                builder.append("} catch(Throwable t) {");
                builder.append(NEWLINE);
                builder.append(INNER_INNER_INNER_BLOCK_SPACE);
                builder.append("  throw new RuntimeException(t);");
                builder.append(NEWLINE);
            }
            builder.append(INNER_INNER_BLOCK_SPACE);
            builder.append("}");
            builder.append(NEWLINE);

            builder.append(INNER_BLOCK_SPACE);
            builder.append("} "); //closing run(){
            builder.append(NEWLINE);
            builder.append(BLOCK_SPACE);
            builder.append("});"); //closing submit
            builder.append(NEWLINE);

            builder.append(BLOCK_SPACE);
            builder.append("future.get(" + Properties.TIMEOUT + ", java.util.concurrent.TimeUnit.MILLISECONDS);");
            builder.append(NEWLINE);
            if (!Properties.TEST_SCAFFOLDING) {
                builder.append(BLOCK_SPACE);
                builder.append(Scaffolding.EXECUTOR_SERVICE + ".shutdownNow();");
                builder.append(NEWLINE);
            }
        }

        // ---------   end of the body ----------------------------

        builder.append(METHOD_SPACE);
        builder.append("}");
        builder.append(NEWLINE);

        String testCode = builder.toString();
        TestGenerationResultBuilder.getInstance().setTestCase(methodName, testCode, test,
                testInfo, result);
        return testCode;
    }

    private void recordTestMethodName(int id, String methodName) {
        while (testMethodNames.size() <= id) {
            testMethodNames.add(null);
        }
        testMethodNames.set(id, methodName);
    }

    /**
     * The names of the test methods written by the last call to {@link #writeTestSuite}, by
     * position in the list of tests. The names come from the naming strategy, so they are not
     * necessarily the positional ones; a test that was not written has a null name.
     */
    public List<String> getTestMethodNames() {
        return Collections.unmodifiableList(testMethodNames);
    }

    private void resetEmittedMethodNameTracking() {
        emittedMethodNames.clear();
        emittedMethodNameSuffixes.clear();
    }

    private String ensureUniqueMethodName(String baseName) {
        if (emittedMethodNames.add(baseName)) {
            return baseName;
        }

        int suffix = emittedMethodNameSuffixes.getOrDefault(baseName, 1);
        String candidate = baseName + "_" + suffix;
        while (!emittedMethodNames.add(candidate)) {
            suffix++;
            candidate = baseName + "_" + suffix;
        }
        emittedMethodNameSuffixes.put(baseName, suffix + 1);
        return candidate;
    }

    /**
     * When writing out the JUnit test file, each test can have a text comment.
     *
     * @param num Index of test case
     * @return Comment for test case
     */
    protected String getInformation(int num) {

        if (testComment.containsKey(num)) {
            String comment = testComment.get(num);
            if (!comment.endsWith("\n")) {
                comment = comment + NEWLINE;
            }
            return comment;
        }

        TestCase test = testCases.get(num);
        Set<TestFitnessFunction> coveredGoals = test.getCoveredGoals();

        StringBuilder builder = new StringBuilder();
        builder.append("Test case number: " + num);

        if (!coveredGoals.isEmpty()) {
            builder.append(NEWLINE);
            builder.append("  /*");
            builder.append(NEWLINE);
            builder.append("   * ");
            builder.append(coveredGoals.size() + " covered goal");
            if (coveredGoals.size() != 1) {
                builder.append("s");
            }
            builder.append(":");
            int nr = 1;
            for (TestFitnessFunction goal : coveredGoals) {
                builder.append(NEWLINE);
                builder.append("   * Goal " + nr + ". " + goal.toString());
                nr++;
            }

            builder.append(NEWLINE);
            builder.append("   */");
            builder.append(NEWLINE);
        }

        return builder.toString();
    }

    private void writeCoveredGoalsFile() {
        if (Properties.WRITE_COVERED_GOALS_FILE) {
            StringBuilder builder = new StringBuilder();
            File file = new File(Properties.COVERED_GOALS_FILE);
            for (int i = 0; i < testCases.size(); i++) {
                TestCase test = testCases.get(i);
                String generatedName = nameGenerator.getName(test);
                String testName = (generatedName != null) ? generatedName
                        : TestSuiteWriterUtils.getNameOfTest(testCases, i);
                Set<TestFitnessFunction> coveredGoals = test.getCoveredGoals();
                for (TestFitnessFunction goal : coveredGoals) {
                    builder.append(testName + "," + goal.toString() + NEWLINE);
                }
            }
            FileIOUtils.writeFile(builder.toString(), file);
        }
    }
}
