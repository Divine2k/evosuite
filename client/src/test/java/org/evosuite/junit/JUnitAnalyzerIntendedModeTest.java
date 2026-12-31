package org.evosuite.junit;

import com.examples.with.different.packagename.test.DowncastExample;
import org.evosuite.Properties;
import org.evosuite.TimeController;
import org.evosuite.assertion.NullAssertion;
import org.evosuite.classpath.ClassPathHandler;
import org.evosuite.symbolic.TestCaseBuilder;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.variable.VariableReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JUnitAnalyzerIntendedModeTest {

    private Properties.Criterion[] originalCriterion;
    private String originalTargetClass;
    private Properties.OutputFormat originalTestFormat;
    private boolean originalScaffolding;
    private Properties.TestNamingStrategy originalNaming;
    private Properties.OracleMode originalOracleMode;
    private boolean originalExceptionOracleEnabled;

    @BeforeEach
    void setUp() {
        originalCriterion = Properties.CRITERION;
        originalTargetClass = Properties.TARGET_CLASS;
        originalTestFormat = Properties.TEST_FORMAT;
        originalScaffolding = Properties.TEST_SCAFFOLDING;
        originalNaming = Properties.TEST_NAMING_STRATEGY;
        originalOracleMode = Properties.ORACLE_MODE;
        originalExceptionOracleEnabled = Properties.EXCEPTION_ORACLE_ENABLED;
        Properties.EXCEPTION_ORACLE_ENABLED = false;
        JUnitCheckState.resetForPhase();
        TimeController.resetSingleton();
    }

    @AfterEach
    void tearDown() {
        JUnitCheckState.resetForPhase();
        Properties.CRITERION = originalCriterion;
        Properties.TARGET_CLASS = originalTargetClass;
        Properties.TEST_FORMAT = originalTestFormat;
        Properties.TEST_SCAFFOLDING = originalScaffolding;
        Properties.TEST_NAMING_STRATEGY = originalNaming;
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.EXCEPTION_ORACLE_ENABLED = originalExceptionOracleEnabled;
        TimeController.resetSingleton();
    }

    @Test
    void keepsDeterministicAssertionFailureAcrossPerTestWholeSuiteAndReverseRuns() throws Exception {
        TestCase failing = compilingTestCaseWithAssertion();
        TestCase passing = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

        List<TestCase> firstSingle = new ArrayList<>();
        firstSingle.add(failing);
        int perTest1 = runIntendedWith(firstSingle, baselines,
                failureResult(1, assertionFailure("test0", "expected: <5> but was: <4>")));
        assertEquals(0, perTest1);
        assertEquals(1, firstSingle.size());
        assertFalse(failing.isUnstable());

        List<TestCase> secondSingle = new ArrayList<>();
        secondSingle.add(passing);
        int perTest2 = runIntendedWith(secondSingle, baselines, passingResult(1));
        assertEquals(0, perTest2);
        assertFalse(passing.isUnstable());

        List<TestCase> wholeSuite = new ArrayList<>();
        wholeSuite.add(failing);
        wholeSuite.add(passing);
        int suiteUnstable = runIntendedWith(wholeSuite, baselines,
                failureResult(2, assertionFailure("test0", "expected: <5> but was: <4>")));
        assertEquals(0, suiteUnstable);
        assertEquals(2, wholeSuite.size());
        assertFalse(failing.isUnstable());
        assertFalse(passing.isUnstable());

        Collections.reverse(wholeSuite);
        int reverseUnstable = runIntendedWith(wholeSuite, baselines,
                failureResult(2, assertionFailure("test1", "expected: <5> but was: <4>")));
        assertEquals(0, reverseUnstable);
        assertEquals(2, wholeSuite.size());
        assertFalse(failing.isUnstable());
        assertFalse(passing.isUnstable());
    }

    @Test
    void normalizesObjectIdentityHashesWhenComparingDeterministicAssertionFailures() throws Exception {
        TestCase failing = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

        List<TestCase> tests = new ArrayList<>();
        tests.add(failing);
        assertEquals(0, runIntendedWith(tests, baselines,
                failureResult(1, assertionFailure("test0", "expected: <Foo@1a2b3c> but was: <[Ljava.lang.String;@4d5e6f>"))));
        assertEquals(0, runIntendedWith(tests, baselines,
                failureResult(1, assertionFailure("test0", "expected: <Foo@99aabb> but was: <[Ljava.lang.String;@ccdd00>"))));
        assertFalse(failing.isUnstable());

        TestCase emailFlaky = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> emailBaselines = new IdentityHashMap<>();
        List<TestCase> emailTests = new ArrayList<>();
        emailTests.add(emailFlaky);
        assertEquals(0, runIntendedWith(emailTests, emailBaselines,
                failureResult(1, assertionFailure("test0", "expected: <alice@cafe.com> but was: <@1>"))));
        assertEquals(1, runIntendedWith(emailTests, emailBaselines,
                failureResult(1, assertionFailure("test0", "expected: <alice@beef.com> but was: <@2>"))));
        assertTrue(emailFlaky.isUnstable());
    }

    @Test
    void marksFlakyTestUnstableWhenOutcomeFlipsFailToPassOrPassToFailOrChangesMessage() throws Exception {
        TestCase failThenPass = compilingTestCaseWithAssertion();
        TestCase passThenFail = compilingTestCaseWithAssertion();
        TestCase changedFailure = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

        List<TestCase> tests = new ArrayList<>();
        tests.add(failThenPass);
        tests.add(passThenFail);
        tests.add(changedFailure);

        assertEquals(0, runIntendedWith(tests, baselines,
                failureResult(3,
                        assertionFailure("test0", "expected: <5> but was: <4>"),
                        assertionFailure("test2", "expected: <5> but was: <1>"))));

        int secondPassUnstable = runIntendedWith(tests, baselines,
                failureResult(3,
                        assertionFailure("test1", "expected: <5> but was: <4>"),
                        assertionFailure("test2", "expected: <5> but was: <2>")));

        assertEquals(3, secondPassUnstable);
        assertTrue(failThenPass.isUnstable());
        assertTrue(passThenFail.isUnstable());
        assertTrue(changedFailure.isUnstable());

        int thirdPassUnstable = runIntendedWith(tests, baselines, passingResult(3));
        assertEquals(0, thirdPassUnstable);
    }

    @Test
    void marksFlakyTestUnstableWhenWholeSuiteBecomesFullySuccessfulAfterBaselineFailure() throws Exception {
        TestCase flaky = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();
        List<TestCase> tests = new ArrayList<>();
        tests.add(flaky);

        assertEquals(0, runIntendedWith(tests, baselines,
                failureResult(1, assertionFailure("test0", "expected: <5> but was: <4>"))));
        assertFalse(flaky.isUnstable());

        int secondPass = runIntendedWith(tests, baselines, passingResult(1));
        assertEquals(1, secondPass);
        assertTrue(flaky.isUnstable());
    }

    @Test
    void removesNonAssertionCrashAndEnvironmentFailureButPreservesWatchdogCasualty() throws Exception {
        TestCase crashing = compilingTestCaseWithAssertion();
        TestCase envBroken = compilingTestCaseWithAssertion();
        TestCase hung = compilingTestCaseWithAssertion();
        TestCase casualty = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

        List<TestCase> singleCasualty = new ArrayList<>();
        singleCasualty.add(casualty);
        assertEquals(0, runIntendedWith(singleCasualty, baselines,
                failureResult(1, assertionFailure("test0", "expected: <5> but was: <4>"))));

        List<TestCase> tests = new ArrayList<>();
        tests.add(crashing);
        tests.add(envBroken);
        tests.add(hung);
        tests.add(casualty);

        JUnitFailure crashFailure = new JUnitFailure(
                "boom", "java.lang.IllegalStateException", "test0", false, "trace");
        JUnitFailure envFailure = new JUnitFailure(
                "init", "java.lang.ExceptionInInitializerError", "test1", false, "trace");
        envFailure.addToExceptionStackTrace("at Foo.<clinit>(Foo.java:10)");
        JUnitFailure hungFailure = new JUnitFailure(
                "timeout", "org.evosuite.testcase.execution.TestCaseExecutor$TimeoutExceeded",
                "test2", false, "trace");
        JUnitFailure casualtyFailure = new JUnitFailure(
                "timeout", "org.evosuite.testcase.execution.TestCaseExecutor$TimeoutExceeded",
                "test3", false, "trace");

        JUnitResult result = new JUnitResult(false, 4, 4);
        result.setWatchdogFired(true);
        result.addFailure(crashFailure);
        result.addFailure(envFailure);
        result.addFailure(hungFailure);
        result.addFailure(casualtyFailure);

        int unstable = runIntendedWith(tests, baselines, result);

        assertEquals(2, unstable);
        assertEquals(1, tests.size());
        assertSame(casualty, tests.get(0));
        assertFalse(casualty.isUnstable());
    }

    @Test
    void regressionModeStillMarksAssertionFailureUnstable() throws Exception {
        TestCase failing = compilingTestCaseWithAssertion();
        List<TestCase> tests = new ArrayList<>();
        tests.add(failing);

        int unstable = runRegressionWith(tests,
                failureResult(1, assertionFailure("test0", "expected: <5> but was: <4>")));

        assertEquals(1, unstable);
        assertEquals(1, tests.size());
        assertTrue(failing.isUnstable());
    }

    @Test
    void doesNotCorruptBaselineOnSynthesizedIncompleteOrPartialResults() throws Exception {
        TestCase failing = compilingTestCaseWithAssertion();
        TestCase passing = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

        List<TestCase> single = new ArrayList<>();
        single.add(failing);
        assertEquals(0, runIntendedWith(single, baselines,
                failureResult(1, assertionFailure("test0", "expected: <5> but was: <4>"))));

        List<TestCase> suite = new ArrayList<>();
        suite.add(failing);
        suite.add(passing);

        assertEquals(0, runIntendedWith(suite, baselines,
                JUnitResult.allFailed(2, new OutOfMemoryError("oom"))));
        assertFalse(failing.isUnstable());

        assertEquals(0, runIntendedWith(suite, baselines, new JUnitResult(true, 0, 1)));
        assertFalse(failing.isUnstable());

        int incompleteRun = withMockedRunnerAction(
                () -> {
                    JUnitCheckState.recordIncomplete("abandoned runner");
                    return JUnitResult.allPassed(2);
                },
                () -> JUnitAnalyzer.handleTestsInIntendedMode(suite, baselines));
        assertEquals(0, incompleteRun);
        assertFalse(failing.isUnstable());

        JUnitResult containerFailure = new JUnitResult(false, 1, 2);
        containerFailure.addFailure(new JUnitFailure(
                "beforeAll failed", "java.lang.IllegalStateException",
                "DowncastExample_0_tmp_ESTest", false, "trace"));
        assertEquals(0, runIntendedWith(suite, baselines, containerFailure));
        assertFalse(failing.isUnstable());

        JUnitResult containerEnvFailure = new JUnitResult(false, 1, 2);
        JUnitFailure envFailure = new JUnitFailure(
                "beforeAll init failed", "java.lang.ExceptionInInitializerError",
                "DowncastExample_0_tmp_ESTest", false, "trace");
        envFailure.addToExceptionStackTrace("at Foo.<clinit>(Foo.java:10)");
        containerEnvFailure.addFailure(envFailure);
        assertEquals(0, runIntendedWith(suite, baselines, containerEnvFailure));
        assertFalse(failing.isUnstable());

        JUnitResult abortedAlongsideFailure = new JUnitResult(false, 2, 2);
        abortedAlongsideFailure.addFailure(assertionFailure("test1", "expected: <1> but was: <2>"));
        assertEquals(0, runIntendedWith(suite, baselines, abortedAlongsideFailure));
        assertFalse(failing.isUnstable());
    }

    @Test
    void marksAssertionFreeAssertionErrorUnstableAndAvoidsDoubleCountingMultipleFailures() throws Exception {
        TestCase assertionFree = compilingTestCaseWithoutAssertion();
        TestCase multiFailure = compilingTestCaseWithoutAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

        List<TestCase> tests = new ArrayList<>();
        tests.add(assertionFree);
        tests.add(multiFailure);

        JUnitResult result = failureResult(2,
                assertionFailure("test0", "sut assert failed"),
                assertionFailure("test1", "sut assert failed"),
                new JUnitFailure("after crash", "java.lang.IllegalStateException", "test1", false, "trace"));

        int unstable = runIntendedWith(tests, baselines, result);

        assertEquals(2, unstable);
        assertEquals(1, tests.size());
        assertSame(assertionFree, tests.get(0));
        assertTrue(assertionFree.isUnstable());
    }

    @Test
    void orderSensitivityInIntendedModeTreatsDeterministicMutantFailureAsOrderIndependent() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        List<TestCase> tests = new ArrayList<>();
        tests.add(compilingTestCaseWithAssertion());
        tests.add(compilingTestCaseWithAssertion());

        final int[] call = {0};
        JUnitAnalyzer.OrderSensitivityAnalysis deterministic = withMockedRunnerObject(
                () -> call[0]++ == 0
                        ? failureResult(2, assertionFailure("test0", "expected: <5> but was: <4>"))
                        : failureResult(2, assertionFailure("test1", "expected: <5> but was: <4>")),
                () -> JUnitAnalyzer.analyzeOrderSensitivity(tests));

        assertFalse(deterministic.isOrderSensitive());
        assertEquals(
                Collections.singleton("test#0:ASSERTION_FAILURE(org.opentest4j.AssertionFailedError: expected: <5> but was: <4>)"),
                deterministic.getForwardFailures());
        assertEquals(deterministic.getForwardFailures(), deterministic.getReverseFailures());

        final int[] changedCall = {0};
        JUnitAnalyzer.OrderSensitivityAnalysis changedInReverse = withMockedRunnerObject(
                () -> changedCall[0]++ == 0
                        ? failureResult(2, assertionFailure("test0", "expected: <5> but was: <4>"))
                        : failureResult(2, new JUnitFailure("boom", "java.lang.IllegalStateException", "test1", false, "trace")),
                () -> JUnitAnalyzer.analyzeOrderSensitivity(tests));

        assertTrue(changedInReverse.isOrderSensitive());
    }

    @Test
    void exceptionOracleModeKeepsDeterministicSutExceptionOnAssertedTestAcrossRuns() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        TestCase extraExceptionTest = compilingTestCaseWithAssertion();
        TestCase passingTest = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

        List<TestCase> single = new ArrayList<>();
        single.add(extraExceptionTest);
        assertEquals(0, runIntendedWith(single, baselines,
                failureResult(1, new JUnitFailure(
                        "bad state on Obj@1a2b3c", "java.lang.IllegalArgumentException", "test0", false, "trace"))));
        assertEquals(1, single.size());
        assertFalse(extraExceptionTest.isUnstable());

        List<TestCase> suite = new ArrayList<>();
        suite.add(extraExceptionTest);
        suite.add(passingTest);
        assertEquals(0, runIntendedWith(suite, baselines,
                failureResult(2, new JUnitFailure(
                        "bad state on Obj@99aabb", "java.lang.IllegalArgumentException", "test0", false, "trace"))));
        assertEquals(2, suite.size());
        assertFalse(extraExceptionTest.isUnstable());
        assertFalse(passingTest.isUnstable());

        Collections.reverse(suite);
        assertEquals(0, runIntendedWith(suite, baselines,
                failureResult(2, new JUnitFailure(
                        "bad state on Obj@ccdd00", "java.lang.IllegalArgumentException", "test1", false, "trace"))));
        assertEquals(2, suite.size());
        assertFalse(extraExceptionTest.isUnstable());
        assertFalse(passingTest.isUnstable());
    }

    @Test
    void exceptionOracleModeMarksFlakySutExceptionUnstable() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        TestCase flipsToPass = compilingTestCaseWithAssertion();
        TestCase flipsExceptionType = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

        List<TestCase> tests = new ArrayList<>();
        tests.add(flipsToPass);
        tests.add(flipsExceptionType);

        assertEquals(0, runIntendedWith(tests, baselines,
                failureResult(2,
                        new JUnitFailure("boom", "java.lang.NullPointerException", "test0", false, "trace"),
                        new JUnitFailure("bad arg", "java.lang.IllegalArgumentException", "test1", false, "trace"))));

        int unstable = runIntendedWith(tests, baselines,
                failureResult(2,
                        new JUnitFailure("bad arg", "java.lang.IllegalStateException", "test1", false, "trace")));

        assertEquals(2, unstable);
        assertTrue(flipsToPass.isUnstable());
        assertTrue(flipsExceptionType.isUnstable());
    }

    @Test
    void exceptionOracleModeStillRemovesAssertionFreeThrowingTestsAndFatalOrEvosuiteCrashes() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        TestCase assertionFree = compilingTestCaseWithoutAssertion();
        TestCase oomCrash = compilingTestCaseWithAssertion();
        TestCase evosuiteCrash = compilingTestCaseWithAssertion();
        TestCase sutFailure = compilingTestCaseWithAssertion();
        TestCase mockedJdkFailure = compilingTestCaseWithAssertion();
        Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

        List<TestCase> tests = new ArrayList<>();
        tests.add(assertionFree);
        tests.add(oomCrash);
        tests.add(evosuiteCrash);
        tests.add(sutFailure);
        tests.add(mockedJdkFailure);

        JUnitResult result = failureResult(5,
                new JUnitFailure("unexpected", "java.lang.IllegalArgumentException", "test0", false, "trace"),
                new JUnitFailure("heap", "java.lang.OutOfMemoryError", "test1", false, "trace"),
                new JUnitFailure("internal", "org.evosuite.testcase.execution.EvosuiteError", "test2", false, "trace"),
                new JUnitFailure("wrong ex", "java.lang.NullPointerException", "test3", false, "trace"),
                new JUnitFailure("mocked jdk", "org.evosuite.runtime.mock.java.lang.MockIllegalArgumentException",
                        "test4", false, "trace"));

        int unstable = runIntendedWith(tests, baselines, result);

        assertEquals(3, unstable);
        assertEquals(2, tests.size());
        assertSame(sutFailure, tests.get(0));
        assertFalse(sutFailure.isUnstable());
        assertSame(mockedJdkFailure, tests.get(1));
        assertFalse(mockedJdkFailure.isUnstable());
    }

    @Test
    void orderSensitivityInIntendedExceptionModeTreatsDeterministicSutExceptionAsOrderIndependent() throws Exception {
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        List<TestCase> tests = new ArrayList<>();
        tests.add(compilingTestCaseWithAssertion());
        tests.add(compilingTestCaseWithAssertion());

        final int[] call = {0};
        JUnitAnalyzer.OrderSensitivityAnalysis deterministic = withMockedRunnerObject(
                () -> call[0]++ == 0
                        ? failureResult(2, new JUnitFailure("bad Obj@11aa", "java.lang.IllegalArgumentException",
                                "test0", false, "trace"))
                        : failureResult(2, new JUnitFailure("bad Obj@22bb", "java.lang.IllegalArgumentException",
                                "test1", false, "trace")),
                () -> JUnitAnalyzer.analyzeOrderSensitivity(tests));

        assertFalse(deterministic.isOrderSensitive());
        assertEquals(
                Collections.singleton("test#0:EXCEPTION_FAILURE(java.lang.IllegalArgumentException: bad Obj@<hash>)"),
                deterministic.getForwardFailures());
        assertEquals(deterministic.getForwardFailures(), deterministic.getReverseFailures());
    }

    @Test
    void exceptionOracleModeUsesRunnerClassLoaderForCustomFatalErrorSubclassesNotOnAnalyzerClasspath(
            @TempDir Path dynamicCpDir) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        Path pkgDir = dynamicCpDir.resolve("com/dynamic/sut");
        Files.createDirectories(pkgDir);
        Path linkageSource = pkgDir.resolve("DynamicSutLinkageError.java");
        Path vmSource = pkgDir.resolve("DynamicSutVmError.java");
        Path threadDeathSource = pkgDir.resolve("DynamicSutThreadDeath.java");
        Path runtimeSource = pkgDir.resolve("DynamicSutRuntimeException.java");
        Files.write(linkageSource,
                "package com.dynamic.sut; public class DynamicSutLinkageError extends LinkageError {}"
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(vmSource,
                "package com.dynamic.sut; public class DynamicSutVmError extends VirtualMachineError {}"
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(threadDeathSource,
                "package com.dynamic.sut; public class DynamicSutThreadDeath extends ThreadDeath {}"
                        .getBytes(StandardCharsets.UTF_8));
        Files.write(runtimeSource,
                "package com.dynamic.sut; public class DynamicSutRuntimeException extends RuntimeException {}"
                        .getBytes(StandardCharsets.UTF_8));
        int compileExit = compiler.run(null, null, null,
                "-d", dynamicCpDir.toString(),
                linkageSource.toString(),
                vmSource.toString(),
                threadDeathSource.toString(),
                runtimeSource.toString());
        assertEquals(0, compileExit);

        assertThrows(ClassNotFoundException.class, () -> Class.forName(
                "com.dynamic.sut.DynamicSutLinkageError", false, JUnitAnalyzer.class.getClassLoader()));
        assertThrows(ClassNotFoundException.class, () -> Class.forName(
                "com.dynamic.sut.DynamicSutVmError", false, JUnitAnalyzer.class.getClassLoader()));
        assertThrows(ClassNotFoundException.class, () -> Class.forName(
                "com.dynamic.sut.DynamicSutThreadDeath", false, JUnitAnalyzer.class.getClassLoader()));
        assertThrows(ClassNotFoundException.class, () -> Class.forName(
                "com.dynamic.sut.DynamicSutRuntimeException", false, JUnitAnalyzer.class.getClassLoader()));

        String previousCp = Properties.CP;
        String[] previousElements = ClassPathHandler.getInstance().getClassPathElementsForTargetProject();
        ClassPathHandler.getInstance().addElementToTargetProjectClassPath(dynamicCpDir.toString());
        try {
            Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
            Properties.EXCEPTION_ORACLE_ENABLED = true;

            TestCase linkageCrash = compilingTestCaseWithAssertion();
            TestCase vmCrash = compilingTestCaseWithAssertion();
            TestCase threadDeathCrash = compilingTestCaseWithAssertion();
            TestCase normalSutFailure = compilingTestCaseWithAssertion();
            Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines = new IdentityHashMap<>();

            List<TestCase> tests = new ArrayList<>();
            tests.add(linkageCrash);
            tests.add(vmCrash);
            tests.add(threadDeathCrash);
            tests.add(normalSutFailure);

            JUnitResult result = failureResult(4,
                    new JUnitFailure("custom linkage", "com.dynamic.sut.DynamicSutLinkageError",
                            "test0", false, "trace"),
                    new JUnitFailure("custom vm", "com.dynamic.sut.DynamicSutVmError",
                            "test1", false, "trace"),
                    new JUnitFailure("custom thread death", "com.dynamic.sut.DynamicSutThreadDeath",
                            "test2", false, "trace"),
                    new JUnitFailure("custom sut ex", "com.dynamic.sut.DynamicSutRuntimeException",
                            "test3", false, "trace"));

            int unstable = runIntendedWith(tests, baselines, result);

            assertEquals(3, unstable);
            assertEquals(1, tests.size());
            assertSame(normalSutFailure, tests.get(0));
            assertFalse(normalSutFailure.isUnstable());
        } finally {
            Properties.CP = previousCp;
            ClassPathHandler.resetSingleton();
            List<String> nonEmptyPrevious = new ArrayList<>();
            if (previousElements != null) {
                for (String element : previousElements) {
                    if (element != null && !element.trim().isEmpty()) {
                        nonEmptyPrevious.add(element);
                    }
                }
            }
            if (!nonEmptyPrevious.isEmpty()) {
                ClassPathHandler.getInstance().changeTargetClassPath(nonEmptyPrevious.toArray(new String[0]));
            }
        }
    }

    private static TestCase compilingTestCaseWithoutAssertion() throws Exception {
        Properties.TEST_FORMAT = Properties.OutputFormat.JUNIT4;
        Properties.TEST_SCAFFOLDING = false;
        Properties.TARGET_CLASS = DowncastExample.class.getCanonicalName();
        TestCaseBuilder builder = new TestCaseBuilder();
        builder.appendConstructor(DowncastExample.class.getConstructor());
        return builder.getDefaultTestCase();
    }

    private static TestCase compilingTestCaseWithAssertion() throws Exception {
        Properties.TEST_FORMAT = Properties.OutputFormat.JUNIT4;
        Properties.TEST_SCAFFOLDING = false;
        Properties.TARGET_CLASS = DowncastExample.class.getCanonicalName();
        TestCaseBuilder builder = new TestCaseBuilder();
        VariableReference instance = builder.appendConstructor(DowncastExample.class.getConstructor());
        TestCase testCase = builder.getDefaultTestCase();
        NullAssertion assertion = new NullAssertion();
        assertion.setSource(instance);
        assertion.setValue(Boolean.FALSE);
        testCase.getStatement(0).addAssertion(assertion);
        return testCase;
    }

    private static JUnitFailure assertionFailure(String testName, String message) {
        return new JUnitFailure(message, "org.opentest4j.AssertionFailedError", testName, true, "trace");
    }

    private static JUnitResult passingResult(int runCount) {
        return new JUnitResult(true, 0, runCount);
    }

    private static JUnitResult failureResult(int runCount, JUnitFailure... failures) {
        JUnitResult result = new JUnitResult(false, failures.length, runCount);
        for (JUnitFailure failure : failures) {
            result.addFailure(failure);
        }
        return result;
    }

    private static int runIntendedWith(List<TestCase> tests,
                                       Map<TestCase, JUnitAnalyzer.IntendedTestOutcome> baselines,
                                       JUnitResult result) throws Exception {
        return withMockedRunner(result, () -> JUnitAnalyzer.handleTestsInIntendedMode(tests, baselines));
    }

    private static int runRegressionWith(List<TestCase> tests, JUnitResult result) throws Exception {
        return withMockedRunner(result, () -> JUnitAnalyzer.handleTestsThatAreUnstable(tests));
    }

    private interface IntSupplierThrowing {
        int get() throws Exception;
    }

    private interface ResultSupplier {
        JUnitResult get();
    }

    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    private static int withMockedRunner(JUnitResult result, IntSupplierThrowing action) throws Exception {
        return withMockedRunnerAction(() -> result, action);
    }

    private static int withMockedRunnerAction(ResultSupplier resultSupplier,
                                              IntSupplierThrowing action) throws Exception {
        return withMockedRunnerObject(resultSupplier, action::get);
    }

    private static <T> T withMockedRunnerObject(ResultSupplier resultSupplier,
                                                ThrowingSupplier<T> action) throws Exception {
        Field override = JUnitCheckRunner.class.getDeclaredField("VERSION_DEPENDENT_ANALYZER_FOR_TESTING");
        override.setAccessible(true);
        Class<?> analyzerType = Class.forName("org.evosuite.junit.JUnitCheckRunner$VersionDependentAnalyzing");
        Object analyzer = Mockito.mock(analyzerType, invocation -> resultSupplier.get());
        override.set(null, analyzer);
        try {
            return action.get();
        } finally {
            override.set(null, null);
        }
    }
}
