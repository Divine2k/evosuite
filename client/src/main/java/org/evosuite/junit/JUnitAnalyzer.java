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
package org.evosuite.junit;

import org.apache.commons.io.FileUtils;
import org.evosuite.Properties;
import org.evosuite.TestGenerationContext;
import org.evosuite.TimeController;
import org.evosuite.instrumentation.InstrumentingClassLoader;
import org.evosuite.instrumentation.NonInstrumentingClassLoader;
import org.evosuite.junit.writer.TestSuiteWriter;
import org.evosuite.runtime.InitializingListener;
import org.evosuite.runtime.InitializingListenerUtils;
import org.evosuite.runtime.classhandling.ClassStateSupport;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.execution.reset.ClassReInitializer;
import org.evosuite.testcase.statements.FunctionalMockStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.Statement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.tools.Diagnostic;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * This class is used to check if a set of test cases are valid for JUnit: ie,
 * if they can be compiled, they do not fail, and if running them a second time
 * produces same result (ie not fail).
 *
 * @author arcuri
 */
public abstract class JUnitAnalyzer {

    private static final Logger logger = LoggerFactory.getLogger(JUnitAnalyzer.class);

    private static final AtomicInteger dirCounter = new AtomicInteger();

    private static final String JAVA = ".java";
    private static final String CLASS = ".class";
    private static final int MAX_LOGGED_SOURCE_EXCERPT_LINES_PER_FILE = 200;
    private static final int MAX_LOGGED_SOURCE_EXCERPT_CHARS_TOTAL = 20_000;
    /**
     * The class loader of the JUnit check in progress. Every check gets a fresh one, which is
     * released (see {@link #releaseCheckLoader()}) once the check is over, so that the classes
     * it instrumented do not accumulate across the many checks of post-processing.
     */
    private static InstrumentingClassLoader loader = null;


    public static final class OrderSensitivityAnalysis {
        private final Set<String> forwardFailures;
        private final Set<String> reverseFailures;

        private OrderSensitivityAnalysis(Set<String> forwardFailures, Set<String> reverseFailures) {
            this.forwardFailures = forwardFailures;
            this.reverseFailures = reverseFailures;
        }

        public boolean isOrderSensitive() {
            return !forwardFailures.equals(reverseFailures);
        }

        public Set<String> getForwardFailures() {
            return forwardFailures;
        }

        public Set<String> getReverseFailures() {
            return reverseFailures;
        }
    }

    /**
     * Try to compile each test separately, and remove the ones that cannot be
     * compiled.
     *
     * @param tests list of tests
     */
    public static void removeTestsThatDoNotCompile(List<TestCase> tests) {

        logger.info("Going to execute: removeTestsThatDoNotCompile");

        if (tests == null || tests.isEmpty()) { //nothing to do
            return;
        }
        if (JUnitCheckState.isCompileCheckDisabled()) {
            logCompileCheckDisabledIfNeeded();
            return;
        }

        Iterator<TestCase> iter = tests.iterator();

        while (iter.hasNext()) {
            if (!TimeController.getInstance().hasTimeToExecuteATestCase()) {
                JUnitCheckState.recordIncomplete(
                        "ran out of time in the compile filter; remaining test(s) kept unchecked");
                break;
            }
            if (JUnitCheckState.isMemoryExhausted()) {
                break;
            }

            TestCase test = iter.next();

            File dir = createNewTmpDir();
            if (dir == null) {
                logger.warn("Failed to create tmp dir");
                // Infrastructure setup failure, not a judgment on the remaining test(s): they are
                // kept unchecked, so record that the compile filter never actually ran on them.
                JUnitCheckState.recordIncomplete(
                        "compile filter: failed to create tmp dir; remaining test(s) kept unchecked");
                return;
            }
            logger.debug("Created tmp folder: " + dir.getAbsolutePath());

            try {
                List<TestCase> singleList = new ArrayList<>();
                singleList.add(test);
                CompileOutcome compiled = compileTests(singleList, dir);
                if (compiled.isRejected()) {
                    iter.remove();
                    String code = test.toCode();
                    logger.error("Failed to compile test case:\n" + code);
                } else if (compiled.isNotJudged()) {
                    return;
                }
            } finally {
                //let's be sure we clean up all what we wrote on disk
                if (dir != null) {
                    try {
                        FileUtils.deleteDirectory(dir);
                        logger.debug("Deleted tmp folder: " + dir.getAbsolutePath());
                    } catch (Exception e) {
                        logger.error("Cannot delete tmp dir: " + dir.getAbsolutePath(), e);
                    }
                }
            }

        } // end of while
    }

    public static final class IntendedTestOutcome {
        private enum FailureKind {
            NONE,
            ASSERTION_FAILURE,
            EXCEPTION_FAILURE
        }

        private static final Pattern IDENTITY_HASH_PATTERN =
                Pattern.compile("(?<=[A-Za-z0-9_$;])@[0-9a-f]{1,8}(?![A-Za-z0-9_$.])");
        private static final IntendedTestOutcome PASSED = new IntendedTestOutcome(FailureKind.NONE, "", "");

        private final FailureKind failureKind;
        private final String exceptionClassName;
        private final String normalizedMessage;

        private IntendedTestOutcome(FailureKind failureKind,
                                    String exceptionClassName,
                                    String normalizedMessage) {
            this.failureKind = failureKind;
            this.exceptionClassName = exceptionClassName == null ? "" : exceptionClassName;
            this.normalizedMessage = normalizedMessage == null ? "" : normalizedMessage;
        }

        public static IntendedTestOutcome passed() {
            return PASSED;
        }

        public static IntendedTestOutcome assertionFailure(JUnitFailure failure) {
            return createFailure(FailureKind.ASSERTION_FAILURE, failure);
        }

        public static IntendedTestOutcome exceptionFailure(JUnitFailure failure) {
            return createFailure(FailureKind.EXCEPTION_FAILURE, failure);
        }

        private static IntendedTestOutcome createFailure(FailureKind kind, JUnitFailure failure) {
            String exceptionClass = failure == null || failure.getExceptionClassName() == null
                    ? "" : failure.getExceptionClassName();
            String message = failure == null || failure.getMessage() == null
                    ? "" : IDENTITY_HASH_PATTERN.matcher(failure.getMessage()).replaceAll("@<hash>");
            return new IntendedTestOutcome(kind, exceptionClass, message);
        }

        public boolean isAssertionFailure() {
            return failureKind == FailureKind.ASSERTION_FAILURE;
        }

        public boolean isExceptionFailure() {
            return failureKind == FailureKind.EXCEPTION_FAILURE;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof IntendedTestOutcome)) {
                return false;
            }
            IntendedTestOutcome other = (IntendedTestOutcome) obj;
            return failureKind == other.failureKind
                    && exceptionClassName.equals(other.exceptionClassName)
                    && normalizedMessage.equals(other.normalizedMessage);
        }

        @Override
        public int hashCode() {
            return Objects.hash(failureKind, exceptionClassName, normalizedMessage);
        }

        @Override
        public String toString() {
            if (failureKind == FailureKind.NONE) {
                return "PASS";
            }
            return failureKind.name() + "(" + exceptionClassName + ": " + normalizedMessage + ")";
        }
    }

    public static int handleTestsInIntendedMode(List<TestCase> tests,
                                                Map<TestCase, IntendedTestOutcome> baselineOutcomes) {
        logger.info("Going to execute: handleTestsInIntendedMode");

        if (tests == null || tests.isEmpty()) {
            return 0;
        }
        Map<TestCase, IntendedTestOutcome> outcomes = baselineOutcomes == null
                ? new IdentityHashMap<TestCase, IntendedTestOutcome>()
                : baselineOutcomes;
        return withCompiledSuite(tests, new IntendedInstabilityCheck(tests, outcomes));
    }

    private static final class IntendedInstabilityCheck extends CompiledSuiteCheck<Integer> {

        private final List<TestCase> tests;
        private final Map<TestCase, IntendedTestOutcome> baselineOutcomes;
        private int numUnstable = 0;
        private int incompleteRoundsBeforeRun = 0;

        private IntendedInstabilityCheck(List<TestCase> tests,
                                         Map<TestCase, IntendedTestOutcome> baselineOutcomes) {
            this.tests = tests;
            this.baselineOutcomes = baselineOutcomes;
        }

        @Override
        Integer notRun() {
            return numUnstable;
        }

        @Override
        Integer noTmpDir() {
            logger.error("Failed to create tmp dir");
            JUnitCheckState.recordIncomplete(
                    "intended stability check: failed to create tmp dir; test(s) kept unchecked");
            return numUnstable;
        }

        @Override
        Integer rejected() {
            logger.warn("Failed to compile the test cases ");
            JUnitCheckState.recordIncomplete(
                    "intended stability check: whole-suite compile failed unexpectedly; test(s) kept unchecked");
            return numUnstable;
        }

        @Override
        Integer beforeLoading() {
            if (!TimeController.getInstance().hasTimeToExecuteATestCase()) {
                logger.error("Ran out of time while checking tests");
                JUnitCheckState.recordIncomplete("ran out of time before running the intended stability check");
                return numUnstable;
            }
            incompleteRoundsBeforeRun = JUnitCheckState.getIncompleteRounds();
            return null;
        }

        @Override
        Integer notLoaded() {
            logger.error("Found no classes for compiled tests");
            JUnitCheckState.recordIncomplete(
                    "intended stability check: failed to load compiled test classes; test(s) kept unchecked");
            return numUnstable;
        }

        @Override
        Integer judge(JUnitResult result, Class<?>[] testClasses, List<String> testMethodNames) {
            final List<TestCase> written = new ArrayList<>(tests);
            Set<TestCase> removed = Collections.newSetFromMap(new IdentityHashMap<TestCase, Boolean>());
            Set<TestCase> indeterminate = Collections.newSetFromMap(new IdentityHashMap<TestCase, Boolean>());
            Map<TestCase, IntendedTestOutcome> assertionFailures = new IdentityHashMap<>();
            boolean unmatchedFailure = false;

            if (!result.wasSuccessful()) {
                AtomicBoolean watchdogCulpritSeen = new AtomicBoolean(false);
                for (JUnitFailure failure : result.getFailures()) {
                    String testName = failure.getDescriptionMethodName();
                    int writtenIndex = writtenIndexOf(testMethodNames, testName, written.size());
                    TestCase failingTest = writtenIndex >= 0 ? written.get(writtenIndex) : null;
                    switch (JUnitFailurePolicy.classify(result, failure, failingTest, testClasses,
                            watchdogCulpritSeen)) {
                        case EXPECTED:
                        case AGENT_ATTACH:
                        case RESOURCE_LIMIT:
                        case TIMEOUT:
                        case WATCHDOG_CASUALTY:
                            if (failingTest != null) {
                                indeterminate.add(failingTest);
                            } else {
                                unmatchedFailure = true;
                            }
                            continue;
                        case SUITE_FAILURE:
                            StringBuilder sb = new StringBuilder();
                            sb.append("Issue in scaffolding of the test suite: ").append(failure.getMessage()).append("\n");
                            sb.append("Stack trace:\n");
                            for (String elem : failure.getExceptionStackTrace()) {
                                sb.append(elem).append("\n");
                            }
                            logger.error(sb.toString());
                            numUnstable = tests.size();
                            tests.clear();
                            return numUnstable;
                        case ENVIRONMENT:
                            logger.warn("Removing test {} due deterministic environment failure: {}: {}",
                                    testName, failure.getExceptionClassName(), failure.getMessage());
                            if (failingTest != null) {
                                if (removed.add(failingTest)) {
                                    removeByIdentity(tests, failingTest);
                                    baselineOutcomes.remove(failingTest);
                                }
                            } else {
                                unmatchedFailure = true;
                            }
                            continue;
                        default:
                            break;
                    }

                    if (failingTest == null) {
                        unmatchedFailure = true;
                        continue;
                    }
                    if (removed.contains(failingTest)) {
                        continue;
                    }
                    if (!failure.isAssertionError()) {
                        if (Properties.EXCEPTION_ORACLE_ENABLED
                                && failingTest.hasAssertions()
                                && !isDisallowedCrashInIntendedExceptionMode(failure, testClasses)) {
                            if (!failingTest.isUnstable() && !assertionFailures.containsKey(failingTest)) {
                                assertionFailures.put(failingTest, IntendedTestOutcome.exceptionFailure(failure));
                            }
                            continue;
                        }
                        logger.warn("Removing crashing test named {} -> {}: {}",
                                testName, failure.getExceptionClassName(), failure.getMessage());
                        boolean alreadyUnstable = failingTest.isUnstable();
                        if (removed.add(failingTest)) {
                            FunctionalMockStatement.completePendingStubsWithNulls(failingTest);
                            removeByIdentity(tests, failingTest);
                            baselineOutcomes.remove(failingTest);
                            if (!alreadyUnstable) {
                                numUnstable++;
                            }
                        }
                        continue;
                    }
                    if (!failingTest.hasAssertions()) {
                        logger.warn("Found unstable assertion-free test named {} -> {}: {}",
                                testName, failure.getExceptionClassName(), failure.getMessage());
                        if (!indeterminate.contains(failingTest) && !failingTest.isUnstable()) {
                            FunctionalMockStatement.completePendingStubsWithNulls(failingTest);
                            failingTest.setUnstable(true);
                            numUnstable++;
                        }
                        indeterminate.add(failingTest);
                        baselineOutcomes.remove(failingTest);
                        continue;
                    }
                    if (!failingTest.isUnstable() && !assertionFailures.containsKey(failingTest)) {
                        assertionFailures.put(failingTest, IntendedTestOutcome.assertionFailure(failure));
                    }
                }
            }

            boolean incompleteOrSynthesized = JUnitCheckState.getIncompleteRounds() > incompleteRoundsBeforeRun
                    || unmatchedFailure
                    || result.getFailureCount() != result.getFailures().size()
                    || (!result.wasSuccessful() && result.getFailures().isEmpty())
                    || result.getRunCount() < written.size();
            if (incompleteOrSynthesized) {
                return numUnstable;
            }

            for (TestCase test : written) {
                if (removed.contains(test) || indeterminate.contains(test) || test.isUnstable()) {
                    continue;
                }
                IntendedTestOutcome current = assertionFailures.containsKey(test)
                        ? assertionFailures.get(test)
                        : IntendedTestOutcome.passed();
                IntendedTestOutcome previous = baselineOutcomes.get(test);
                if (previous == null) {
                    baselineOutcomes.put(test, current);
                    continue;
                }
                if (!previous.equals(current)) {
                    logger.warn("Found flaky test in INTENDED mode: previous={} current={}",
                            previous, current);
                    FunctionalMockStatement.completePendingStubsWithNulls(test);
                    test.setUnstable(true);
                    numUnstable++;
                    baselineOutcomes.remove(test);
                }
            }
            return numUnstable;
        }

        @Override
        Integer failed(Exception e) {
            logger.error("" + e, e);
            return numUnstable;
        }

        @Override
        void notDeleted(File dir, Exception e) {
            logger.warn("Cannot delete tmp dir: " + dir.getName(), e);
        }

        private static boolean isDisallowedCrashInIntendedExceptionMode(JUnitFailure failure,
                                                                        Class<?>[] testClasses) {
            if (failure == null) {
                return true;
            }
            String cls = failure.getExceptionClassName();
            if (cls == null || cls.trim().isEmpty()) {
                return true;
            }
            if (cls.startsWith("org.evosuite.")
                    && !cls.startsWith("org.evosuite.runtime.mock.")) {
                return true;
            }
            if ("java.lang.ThreadDeath".equals(cls)
                    || "java.lang.VirtualMachineError".equals(cls)
                    || "java.lang.OutOfMemoryError".equals(cls)
                    || "java.lang.StackOverflowError".equals(cls)
                    || "java.lang.InternalError".equals(cls)
                    || "java.lang.UnknownError".equals(cls)
                    || "java.lang.LinkageError".equals(cls)
                    || "java.lang.NoClassDefFoundError".equals(cls)
                    || "java.lang.ClassFormatError".equals(cls)
                    || "java.lang.NoSuchMethodError".equals(cls)
                    || "java.lang.NoSuchFieldError".equals(cls)
                    || "java.lang.AbstractMethodError".equals(cls)
                    || "java.lang.IncompatibleClassChangeError".equals(cls)
                    || "java.lang.UnsatisfiedLinkError".equals(cls)
                    || "java.lang.VerifyError".equals(cls)
                    || "java.lang.BootstrapMethodError".equals(cls)
                    || "java.lang.ExceptionInInitializerError".equals(cls)) {
                return true;
            }
            ClassLoader runnerLoader = testClasses != null && testClasses.length > 0 && testClasses[0] != null
                    ? testClasses[0].getClassLoader()
                    : null;
            ClassLoader[] loaders = new ClassLoader[]{
                    runnerLoader,
                    TestGenerationContext.getInstance().getClassLoaderForSUT(),
                    JUnitAnalyzer.class.getClassLoader()
            };
            for (ClassLoader loader : loaders) {
                if (loader == null) {
                    continue;
                }
                try {
                    Class<?> loaded = Class.forName(cls, false, loader);
                    return VirtualMachineError.class.isAssignableFrom(loaded)
                            || LinkageError.class.isAssignableFrom(loaded)
                            || ThreadDeath.class.isAssignableFrom(loaded);
                } catch (ClassNotFoundException | LinkageError ignored) {
                    continue;
                }
            }
            return false;
        }
    }

    /**
     * Compile and run all the test cases, and mark as "unstable" all the ones
     * that fail during execution (ie, unstable assertions).
     *
     * <p>If a test fail due to an exception not related to a JUnit assertion, then
     * remove such test from the input list.</p>
     *
     * @param tests list of tests
     * @return the number of unstable tests
     */
    public static int handleTestsThatAreUnstable(List<TestCase> tests) {

        logger.info("Going to execute: handleTestsThatAreUnstable");

        if (tests == null || tests.isEmpty()) { //nothing to do
            return 0;
        }
        return withCompiledSuite(tests, new InstabilityCheck(tests));
    }

    /**
     * The instability check of {@link #handleTestsThatAreUnstable(List)}: it counts the unstable
     * tests, and marks or removes them in the list it checks.
     */
    private static final class InstabilityCheck extends CompiledSuiteCheck<Integer> {

        private final List<TestCase> tests;
        private int numUnstable = 0;

        private InstabilityCheck(List<TestCase> tests) {
            this.tests = tests;
        }

        @Override
        Integer notRun() {
            return numUnstable;
        }

        @Override
        Integer noTmpDir() {
            logger.error("Failed to create tmp dir");
            // Infrastructure setup failure: the test(s) are kept unchecked, exactly as the
            // compile filter's own tmp-dir failure does, so record it the same way.
            JUnitCheckState.recordIncomplete("instability check: failed to create tmp dir; test(s) kept unchecked");
            return numUnstable;
        }

        @Override
        Integer rejected() {
            /*
             * By this point each test already passed the single-test compile filter
             * individually, so this is not that filter's ordinary "rejected test" verdict:
             * it means the whole-suite compile unit (or the writer output it depends on)
             * failed in a way the per-test filter never saw. The suite is kept unchecked,
             * so record that this round never actually validated it, same as the
             * tmp-dir/time-budget give-ups. Infrastructure failures that compileTests
             * already recorded itself (OOM, javac crashes, etc.) are not judged rather than
             * rejected, and are not re-recorded here.
             */
            logger.warn("Failed to compile the test cases ");
            JUnitCheckState.recordIncomplete(
                    "instability check: whole-suite compile failed unexpectedly; test(s) kept unchecked");
            return numUnstable;
        }

        @Override
        Integer beforeLoading() {
            if (!TimeController.getInstance().hasTimeToExecuteATestCase()) {
                logger.error("Ran out of time while checking tests");
                JUnitCheckState.recordIncomplete("ran out of time before running the instability check");
                return numUnstable;
            }
            return null;
        }

        @Override
        Integer notLoaded() {
            // Compilation already succeeded here, so this is an unexpected loading failure,
            // not an ordinary compile rejection: the suite is kept unchecked and the round
            // never validated it.
            logger.error("Found no classes for compiled tests");
            JUnitCheckState.recordIncomplete(
                    "instability check: failed to load compiled test classes; test(s) kept unchecked");
            return numUnstable;
        }

        @Override
        Integer judge(JUnitResult result, Class<?>[] testClasses, List<String> testMethodNames) {
            if (result.wasSuccessful()) {
                return numUnstable; //everything is OK
            }

            AtomicBoolean watchdogCulpritSeen = new AtomicBoolean(false);
            // Test names are positional (and zero-padded by list size), so they are only valid
            // for the list that was written out. Resolve every failure against this snapshot and
            // remove from "tests" by identity; re-deriving names from the shrinking list would
            // point later failures at different tests.
            final List<TestCase> written = new ArrayList<>(tests);
            for (JUnitFailure failure : result.getFailures()) {
                String testName = failure.getDescriptionMethodName();//TODO check if correct
                // A test that hung is not one whose failure was expected: a test recorded as
                // failing during the search may well be the one that was killed there.
                int writtenIndex = writtenIndexOf(testMethodNames, testName, written.size());
                switch (JUnitFailurePolicy.classify(result, failure,
                        writtenIndex >= 0 ? written.get(writtenIndex) : null, testClasses,
                        watchdogCulpritSeen)) {
                    case EXPECTED:
                        logger.info("Failure is expected, continuing...");
                        continue;
                    case SUITE_FAILURE:
                        /*
                         * this can happen if there is a failure in the scaffolding (eg @AfterClass/@BeforeClass).
                         * in such case, everything need to be deleted
                         */
                        StringBuilder sb = new StringBuilder();
                        sb.append("Issue in scaffolding of the test suite: ").append(failure.getMessage()).append("\n");
                        sb.append("Stack trace:\n");
                        for (String elem : failure.getExceptionStackTrace()) {
                            sb.append(elem).append("\n");
                        }
                        logger.error(sb.toString());
                        numUnstable = tests.size();
                        tests.clear();
                        return numUnstable;
                    case AGENT_ATTACH:
                        // On the Sheffield cluster, the "well-known fle is not secure" issue is impossible to
                        // understand, so it might be best to ignore it for now.
                        logger.warn("Likely error with EvoSuite instrumentation, ignoring failure in test execution");
                        continue;
                    case RESOURCE_LIMIT:
                        // TooManyResourcesException during JUnit check means the SUT hit the
                        // per-loop iteration cap (RuntimeSettings.maxNumberOfIterationsPerLoop).
                        // During search this cap is also active, so any test that ran to
                        // completion during generation must also have terminated this way; the
                        // rerun is reproducing the same termination, not exposing a new bug.
                        // Treat the test as valid and keep it in the suite.
                        logger.debug("Ignoring expected TooManyResourcesException for test {} "
                                + "(SUT loop terminated by iteration cap, same as during search): {}",
                                testName, failure.getMessage());
                        continue;
                    case TIMEOUT:
                        // In JUnit re-checks, watchdog timeouts can race with loop-cap termination.
                        // Treat TimeoutException as equivalent to TooManyResourcesException to avoid
                        // dropping tests solely due to phase-specific watchdog scheduling.
                        logger.debug("Ignoring expected TimeoutException for test {} "
                                        + "(equivalent to loop-cap termination during JUnit re-check): {}",
                                testName, failure.getMessage());
                        continue;
                    case WATCHDOG_CASUALTY:
                        // Once the watchdog has given up on the run it raises the kill switch, and every
                        // test after the one that hung times out on its first instrumented line. Only the
                        // first such failure is evidence about a test (the one that hung); the others
                        // were never given a chance to run, and removing them used to throw away most of
                        // the suite for a single stuck static initializer.
                        logger.warn("Keeping test {}: it timed out only because the JUnit-check watchdog "
                                + "had already stopped the run", testName);
                        continue;
                    case ENVIRONMENT:
                        // Class initialization and GUI environment failures are deterministic
                        // environmental issues (e.g., broken static initializers, no display) rather than
                        // assertion instability. Remove those tests, but do not count them as unstable.
                        logger.warn("Removing test {} due deterministic environment failure: {}: {}",
                                testName, failure.getExceptionClassName(), failure.getMessage());
                        if (writtenIndex >= 0) {
                            removeByIdentity(tests, written.get(writtenIndex));
                        }
                        continue;
                    default:
                        break;
                }

                logger.warn("Found unstable test named " + testName + " -> "
                        + failure.getExceptionClassName() + ": " + failure.getMessage());
                if (isReflectiveAssertThrowsMismatch(failure)) {
                    logger.warn("Likely reflective assertThrows mismatch in {}: Method.invoke wraps user "
                            + "exceptions in InvocationTargetException. Prefer direct invocation for accessible "
                            + "methods, or assert InvocationTargetException and then assert on getCause().", testName);
                }

                for (String elem : failure.getExceptionStackTrace()) {
                    logger.info("Exception trace: {}", elem);
                }

                boolean toRemove = !(failure.isAssertionError());
                if (writtenIndex >= 0) {
                    final TestCase failingTest = written.get(writtenIndex);
                    logger.warn("Failing test:\n " + failingTest.toCode());
                    // An unstable test that is kept is written with the stubs its code shows
                    FunctionalMockStatement.completePendingStubsWithNulls(failingTest);
                    numUnstable++;
                    /*
                     * we have a match. should we remove it or mark as unstable?
                     * When we have an Assert.* failing, we can just comment out
                     * all the assertions in the test case. If it is an "assert"
                     * in the SUT that fails, we do want to have the JUnit test fail.
                     * On the other hand, if a test fail due to an uncaught exception,
                     * we should delete it, as it would either represent a bug in EvoSuite
                     * or something we cannot (easily) fix here
                     */
                    if (!toRemove) {
                        logger.debug("Going to mark test as unstable: " + testName);
                        failingTest.setUnstable(true);
                    } else {
                        logger.debug("Going to remove unstable test: " + testName);
                        removeByIdentity(tests, failingTest);
                    }
                }
            }

            //if we arrive here, then it means at least one test was unstable
            return numUnstable;
        }

        @Override
        Integer failed(Exception e) {
            logger.error("" + e, e);
            return numUnstable;
        }

        @Override
        void notDeleted(File dir, Exception e) {
            logger.warn("Cannot delete tmp dir: " + dir.getName(), e);
        }
    }

    /**
     * The index of the test the writer named {@code testName}, or -1 if there is none among the
     * first {@code testCount}.
     */
    private static int writtenIndexOf(List<String> testMethodNames, String testName, int testCount) {
        int index = testName == null ? -1 : testMethodNames.indexOf(testName);
        return index < testCount ? index : -1;
    }

    private static void removeByIdentity(List<TestCase> tests, TestCase test) {
        for (int i = 0; i < tests.size(); i++) {
            if (tests.get(i) == test) {
                tests.remove(i);
                return;
            }
        }
    }

    private static JUnitResult runTests(Class<?>[] testClasses, File testClassDir, Collection<File> generatedFiles)
            throws JUnitExecutionException {
        ClassStateSupport.clearNonInstrumentedClassDetectionFlag();
        JUnitResult result = JUnitCheckRunner.run(testClasses);

        // If JUnit already succeeded, keep that outcome. The InstrumentingClassLoader retry
        // is only a recovery path for failures potentially caused by missing instrumentation.
        if (result.wasSuccessful()) {
            return result;
        }

        // In separate-classloader mode (legacy JUnit4 scaffolding), retrying with a
        // different loader can perturb class identity/static reset behavior and
        // introduce false instability signals.
        if (Properties.USE_SEPARATE_CLASSLOADER) {
            return result;
        }

        // An abandoned runner may still be executing through the current loader. A retry would
        // release its own loader in the abandoned runner's name and clear the abandonment, and
        // the original loader would then be released under the orphan.
        if (JUnitCheckRunner.isCheckRunnerAbandoned()) {
            return result;
        }

        boolean needsInstrumentedRetry = JUnitFailurePolicy.shouldRetryWithInstrumentingAfterFailure(result);

        if (!needsInstrumentedRetry) {
            return result;
        }

        if (generatedFiles == null || generatedFiles.isEmpty()) {
            return result;
        }

        logger.warn("Detected instrumentation/GUI mismatch signals during JUnit check; "
                + "retrying once with InstrumentingClassLoader.");
        InstrumentingClassLoader savedLoader = loader;
        try {
            loader = new InstrumentingClassLoader();
            Class<?>[] retriedClasses = loadTests(new ArrayList<>(generatedFiles));
            if (retriedClasses == null) {
                logger.warn("Retry with InstrumentingClassLoader failed to load test classes");
                return result;
            }

            ClassStateSupport.clearNonInstrumentedClassDetectionFlag();
            JUnitResult retriedResult = JUnitCheckRunner.run(retriedClasses);
            if (ClassStateSupport.hadNonInstrumentedClassDetection()) {
                logger.warn("Retry still observed non-instrumented classes during JUnit check");
            }
            return retriedResult;
        } finally {
            releaseCheckLoader();
            loader = savedLoader;
        }
    }

    /**
     * Analyze if the given list of tests is sensitive to the execution order.
     *
     * @param tests the list of tests to analyze.
     */
    public static OrderSensitivityAnalysis analyzeOrderSensitivity(List<TestCase> tests) {
        if (tests == null || tests.size() < 2) {
            return new OrderSensitivityAnalysis(Collections.<String>emptySet(), Collections.<String>emptySet());
        }
        boolean intendedMode = Properties.ORACLE_MODE == Properties.OracleMode.INTENDED;
        Set<String> forwardFailures = executeAndCollectUnexpectedFailures(cloneTests(tests), intendedMode, false);
        if (isInfrastructureOrderSensitivityFailure(forwardFailures)) {
            logger.warn("Skipping reverse order-sensitivity run after forward infrastructure error: {}",
                    forwardFailures);
            return new OrderSensitivityAnalysis(forwardFailures, Collections.<String>emptySet());
        }
        List<TestCase> reverse = cloneTests(tests);
        Collections.reverse(reverse);
        Set<String> reverseFailures = executeAndCollectUnexpectedFailures(reverse, intendedMode, true);
        return new OrderSensitivityAnalysis(forwardFailures, reverseFailures);
    }

    static boolean isInfrastructureOrderSensitivityFailure(Set<String> failures) {
        return failures != null
                && failures.size() == 1
                && failures.iterator().next().endsWith("-error");
    }


    private static boolean isReflectiveAssertThrowsMismatch(JUnitFailure failure) {
        if (failure == null || !failure.isAssertionError()) {
            return false;
        }
        String message = failure.getMessage();
        if (message == null || !message.contains("Unexpected exception type thrown")
                || !message.contains("InvocationTargetException")) {
            return false;
        }
        List<String> trace = failure.getExceptionStackTrace();
        return trace != null && JUnitFailurePolicy.containsAny(trace, "java.lang.reflect.Method.invoke");
    }


    private static InstrumentingClassLoader createInitialJUnitClassLoader(List<TestCase> tests) {
        // Replacements (Random/UUID/time/gui/etc.) are woven by the instrumenting
        // class loader. If replacements are enabled, JUnit recheck must execute on
        // instrumented classes to preserve deterministic behavior.
        if (Properties.REPLACE_CALLS || Properties.REPLACE_GUI || mayInvokeJvmTermination(tests)) {
            return new InstrumentingClassLoader();
        }
        return new NonInstrumentingClassLoader();
    }

    /**
     * Releases the class loader of the check that just finished and forgets it. Each check
     * instruments the SUT anew in its own loader, registering the result in the static
     * loader-keyed pools; without the release, each check kept its loader and the instrumented
     * SUT alive (tens of megabytes on a large SUT), and a post-processing phase with a hundred
     * checks ran the client out of heap.
     */
    private static void releaseCheckLoader() {
        InstrumentingClassLoader released = loader;
        loader = null;
        if (released == null) {
            return;
        }
        if (JUnitCheckRunner.consumeCheckRunnerAbandoned()) {
            // An orphan runner may still be loading classes through this loader and writing
            // to its pools; leave them alone rather than race it.
            logger.warn("Not releasing the JUnit check class loader, an abandoned runner may still use it");
            return;
        }
        TestGenerationContext.getInstance().releaseClassLoader(released);
    }

    private static InstrumentingClassLoader currentLoader() {
        if (loader == null) {
            loader = new NonInstrumentingClassLoader();
        }
        return loader;
    }

    private static boolean mayInvokeJvmTermination(List<TestCase> tests) {
        if (tests == null || tests.isEmpty()) {
            return false;
        }
        for (TestCase test : tests) {
            if (test == null) {
                continue;
            }
            for (Statement statement : test) {
                if (!(statement instanceof MethodStatement)) {
                    continue;
                }
                MethodStatement ms = (MethodStatement) statement;
                java.lang.reflect.Method m = ms.getMethod() != null ? ms.getMethod().getMethod() : null;
                if (m == null) {
                    continue;
                }
                Class<?> owner = m.getDeclaringClass();
                String name = m.getName();
                if (owner == System.class && "exit".equals(name)) {
                    return true;
                }
                if (owner == Runtime.class && ("exit".equals(name) || "halt".equals(name))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<TestCase> cloneTests(List<TestCase> tests) {
        List<TestCase> clones = new ArrayList<>(tests.size());
        for (TestCase test : tests) {
            clones.add(test.clone());
        }
        return clones;
    }

    private static Set<String> executeAndCollectUnexpectedFailures(List<TestCase> tests) {
        return executeAndCollectUnexpectedFailures(tests, false, false);
    }

    private static Set<String> executeAndCollectUnexpectedFailures(List<TestCase> tests,
                                                                   boolean intendedMode,
                                                                   boolean reversed) {
        return withCompiledSuite(tests, new CompiledSuiteCheck<Set<String>>() {
            @Override
            Set<String> notRun() {
                return Collections.emptySet();
            }

            @Override
            Set<String> noTmpDir() {
                JUnitCheckState.recordIncomplete("order-sensitivity analysis: failed to create tmp dir");
                return Collections.singleton("tmp-dir-error");
            }

            @Override
            Set<String> rejected() {
                JUnitCheckState.recordIncomplete("order-sensitivity analysis: whole-suite compile failed unexpectedly");
                return Collections.singleton("compilation-error");
            }

            @Override
            Set<String> notLoaded() {
                JUnitCheckState.recordIncomplete("order-sensitivity analysis: failed to load compiled test classes");
                return Collections.singleton("load-error");
            }

            @Override
            Set<String> judge(JUnitResult result, Class<?>[] testClasses, List<String> testMethodNames) {
                if (result.wasSuccessful()) {
                    return Collections.emptySet();
                }
                return mapUnexpectedFailureNames(result, tests, testClasses, testMethodNames,
                        intendedMode, reversed);
            }

            @Override
            Set<String> failed(Exception e) {
                logger.warn("Order-sensitivity analysis failed: {}", e.getMessage());
                JUnitCheckState.recordIncomplete(
                        "order-sensitivity analysis: unexpected exception during execution: " + e);
                return Collections.singleton("execution-error");
            }

            @Override
            void notDeleted(File dir, Exception e) {
                logger.warn("Cannot delete tmp dir in order-sensitivity analysis: {}", dir.getName(), e);
            }
        });
    }

    private static Set<String> mapUnexpectedFailureNames(JUnitResult result, List<TestCase> tests,
                                                          Class<?>[] testClasses,
                                                          List<String> testMethodNames,
                                                          boolean intendedMode,
                                                          boolean reversed) {
        Set<String> failures = new LinkedHashSet<>();
        AtomicBoolean watchdogCulpritSeen = new AtomicBoolean(false);
        for (JUnitFailure failure : result.getFailures()) {
            String testName = failure.getDescriptionMethodName();
            int index = writtenIndexOf(testMethodNames, testName, tests.size());
            switch (JUnitFailurePolicy.classify(result, failure, index >= 0 ? tests.get(index) : null,
                    testClasses, watchdogCulpritSeen)) {
                case SUITE_FAILURE:
                    failures.add("suite-initialization");
                    break;
                case UNSTABLE:
                    if (intendedMode && index >= 0) {
                        int canonicalIndex = reversed ? (tests.size() - 1 - index) : index;
                        String outcome = failure.isAssertionError()
                                ? IntendedTestOutcome.assertionFailure(failure).toString()
                                : (Properties.EXCEPTION_ORACLE_ENABLED
                                        ? IntendedTestOutcome.exceptionFailure(failure).toString()
                                        : String.valueOf(failure.getExceptionClassName()));
                        failures.add("test#" + canonicalIndex + ":" + outcome);
                    } else {
                        failures.add(testName);
                    }
                    break;
                default:
                    break;
            }
        }
        return failures;
    }

    /**
     * Check if it is possible to use the Java compiler.
     *
     * @return true if compiler is available
     */
    public static boolean isJavaCompilerAvailable() {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        return compiler != null;
    }

    // We have to have a unique name for this test suite as it is loaded by the
    // EvoSuite classloader, and thus cannot easily be re-loaded
    private static int NUM = 0;

    /** Why javac gave no verdict on the tests it was asked to compile. */
    enum NotJudgedReason {
        /** Compile checks are off for the rest of the run after a javac infrastructure failure. */
        COMPILE_CHECK_DISABLED,
        /** The heap, which javac shares with this client, ran out. */
        OUT_OF_MEMORY
    }

    /**
     * The result of compiling generated tests for a JUnit check: they compiled, javac rejected
     * them, or javac could not judge them. Tests that were not judged are kept unchecked, and so
     * are all tests checked after them, as the conditions that stop javac judging last for the
     * rest of the phase (out of memory) or the run (infrastructure failure).
     */
    static final class CompileOutcome {

        static final CompileOutcome REJECTED = new CompileOutcome(null, null, null);

        private final List<File> files;
        private final List<String> testMethodNames;
        private final NotJudgedReason notJudgedReason;

        private CompileOutcome(List<File> files, List<String> testMethodNames,
                               NotJudgedReason notJudgedReason) {
            this.files = files;
            this.testMethodNames = testMethodNames;
            this.notJudgedReason = notJudgedReason;
        }

        static CompileOutcome compiled(List<File> files, List<String> testMethodNames) {
            return new CompileOutcome(files, testMethodNames, null);
        }

        static CompileOutcome notJudged(NotJudgedReason reason) {
            return new CompileOutcome(null, null, reason);
        }

        boolean isCompiled() {
            return files != null;
        }

        boolean isRejected() {
            return this == REJECTED;
        }

        boolean isNotJudged() {
            return notJudgedReason != null;
        }

        NotJudgedReason getNotJudgedReason() {
            return notJudgedReason;
        }

        /** The names of the written test methods, by position in the list of tests. */
        List<String> getTestMethodNames() {
            return testMethodNames;
        }

        /** The written source files, which javac compiled into class files next to them. */
        List<File> getFiles() {
            return files;
        }
    }

    private static CompileOutcome compileTests(List<TestCase> tests, File dir) {

        TestSuiteWriter suite = new TestSuiteWriter();
        // Rendering performs output-only normalization (for example, removing
        // redundant downcasts and assertions after exceptions). Compile checks
        // must not leak those mutations back into the suite being validated.
        List<TestCase> renderingCopies = tests.stream()
                .map(TestCase::clone)
                .collect(Collectors.toList());
        suite.insertAllTests(renderingCopies);
        if (Properties.TEST_FORMAT == Properties.OutputFormat.JUNIT5
                && Properties.TEST_EXTENSION_MODE
                && Properties.RESET_STATIC_FIELDS) {
            suite.setExtensionInitializationOrder(resolveExtensionInitializationOrderForCompileCheck());
        }

        //to get name, remove all package before last '.'
        int beginIndex = Properties.TARGET_CLASS.lastIndexOf(".") + 1;
        String name = Properties.TARGET_CLASS.substring(beginIndex);
        name += "_" + (NUM++) + "_tmp_" + Properties.JUNIT_SUFFIX; //postfix

        String compilerClasspath = null;
        try {
            //now generate the JUnit test case
            List<File> generated = suite.writeTestSuite(name, dir.getAbsolutePath(), Collections.EMPTY_LIST);
            for (File file : generated) {
                if (!file.exists()) {
                    logger.error("Supposed to generate " + file
                            + " but it does not exist");
                    return CompileOutcome.REJECTED;
                }
            }

            //try to compile the test cases
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            if (compiler == null) {
                logger.error("No Java compiler is available");
                return CompileOutcome.REJECTED;
            }
            if (JUnitCheckState.isCompileCheckDisabled()) {
                logCompileCheckDisabledIfNeeded();
                return CompileOutcome.notJudged(NotJudgedReason.COMPILE_CHECK_DISABLED);
            }

            Locale locale = Locale.getDefault();
            Charset charset = StandardCharsets.UTF_8;
            compilerClasspath = GeneratedTestCompiler.compilerClasspathForGeneratedTests();

            GeneratedTestCompiler.CompilerAttemptResult attempt =
                    GeneratedTestCompiler.runCompilerAttempt(compiler, generated, compilerClasspath, locale, charset);
            if (attempt.hasInfrastructureFailure()) {
                if (GeneratedTestCompiler.isOutOfMemory(attempt.getInfrastructureFailure())) {
                    stopChecksDueToMemoryExhaustion(tests.size(), attempt.getInfrastructureFailure());
                    return CompileOutcome.notJudged(NotJudgedReason.OUT_OF_MEMORY);
                }
                disableCompileCheckDueToInfrastructure(attempt.getInfrastructureFailure());
                return CompileOutcome.notJudged(NotJudgedReason.COMPILE_CHECK_DISABLED);
            }

            if (!attempt.isCompiled()) {
                GeneratedTestCompiler.BoundedDiagnosticListener diagnostics = attempt.getDiagnostics();
                String compilerOutput = attempt.getCompilerOutput();
                if (GeneratedTestCompiler.reportsOutOfMemory(compilerOutput)) {
                    // javac ran out of heap, which it shares with this client: the tests were
                    // never judged, and what is exhausted is the heap, not javac.
                    stopChecksDueToMemoryExhaustion(tests.size(),
                            new OutOfMemoryError("javac: " + firstLine(compilerOutput)));
                    return CompileOutcome.notJudged(NotJudgedReason.OUT_OF_MEMORY);
                }
                logger.error("Compilation failed on {} generated test file(s)", generated.size());
                logger.error("Classpath: {}", compilerClasspath);

                if (diagnostics.sawErrorWhileWriting()) {
                    disableCompileCheckDueToInfrastructure(
                        new IllegalStateException("javac could not write compiled test artifacts"));
                    return CompileOutcome.notJudged(NotJudgedReason.COMPILE_CHECK_DISABLED);
                }

                for (Diagnostic<?> diagnostic : diagnostics.getErrorDiagnostics()) {
                    logger.error("Diagnostic (ERROR): {}: {}", diagnostic.getMessage(null),
                            diagnostic.getLineNumber());
                }
                if (diagnostics.wasErrorsTruncated()) {
                    logger.error("Additional compiler error diagnostics were omitted after {} entries",
                            GeneratedTestCompiler.MAX_STORED_COMPILER_DIAGNOSTICS);
                }
                // Warnings/notes never kept the file from compiling - the compiler task's own
                // boolean result above is what judged that. Logged separately and at a lower
                // level so they cannot be mistaken for the reason compilation failed, which
                // would count warning-only output as a compile failure.
                for (Diagnostic<?> diagnostic : diagnostics.getOtherDiagnostics()) {
                    logger.warn("Diagnostic ({}): {}: {}", diagnostic.getKind(),
                            diagnostic.getMessage(null), diagnostic.getLineNumber());
                }
                if (diagnostics.wasOthersTruncated()) {
                    logger.warn("Additional non-error compiler diagnostics were omitted after {} entries",
                            GeneratedTestCompiler.MAX_STORED_COMPILER_DIAGNOSTICS);
                }
                if (compilerOutput != null && !compilerOutput.isEmpty()) {
                    // Output javac would otherwise have written to its own out stream (distinct
                    // from the diagnostics above), e.g. usage or internal-error messages.
                    logger.error("Compiler output: {}", compilerOutput);
                }

                if (GeneratedTestCompiler.crashedInsteadOfRejecting(compilerOutput)) {
                    // javac died on its own (it catches StackOverflowError internally and prints
                    // "An exception has occurred in the compiler"), so it never judged the test.
                    // Deleting it here would throw away a perfectly good test. Running out of
                    // heap is handled above: that is the client's memory, not a javac problem.
                    disableCompileCheckDueToInfrastructure(
                            new IllegalStateException("javac crashed: " + firstLine(compilerOutput)));
                    return CompileOutcome.notJudged(NotJudgedReason.COMPILE_CHECK_DISABLED);
                }

                logGeneratedSourceExcerptsOnCompilationFailure(generated);
                return CompileOutcome.REJECTED;
            }
            if (!hasCompiledClassFilesForGeneratedSources(generated)) {
                disableCompileCheckDueToInfrastructure(
                        new IllegalStateException(
                                "javac reported success but produced no .class files for generated tests"));
                return CompileOutcome.notJudged(NotJudgedReason.COMPILE_CHECK_DISABLED);
            }
            return CompileOutcome.compiled(generated, suite.getTestMethodNames());

        } catch (OutOfMemoryError e) {
            // Not a verdict on the tests: reporting them as not compiling would delete them.
            stopChecksDueToMemoryExhaustion(tests.size(), e);
            return CompileOutcome.notJudged(NotJudgedReason.OUT_OF_MEMORY);
        } catch (IOException e) {
            logger.error("" + e, e);
            return CompileOutcome.REJECTED;
        } catch (RuntimeException e) {
            if (GeneratedTestCompiler.isOutOfMemory(e)) {
                stopChecksDueToMemoryExhaustion(tests.size(), e);
                return CompileOutcome.notJudged(NotJudgedReason.OUT_OF_MEMORY);
            }
            if (GeneratedTestCompiler.isJavacInfrastructureFailure(e)) {
                disableCompileCheckDueToInfrastructure(e);
                return CompileOutcome.notJudged(NotJudgedReason.COMPILE_CHECK_DISABLED);
            }
            logger.error("Unexpected runtime exception while compiling generated tests", e);
            return CompileOutcome.REJECTED;
        } catch (Error e) {
            if (GeneratedTestCompiler.isOutOfMemory(e)) {
                stopChecksDueToMemoryExhaustion(tests.size(), e);
                return CompileOutcome.notJudged(NotJudgedReason.OUT_OF_MEMORY);
            }
            if (GeneratedTestCompiler.isJavacInfrastructureFailure(e)) {
                disableCompileCheckDueToInfrastructure(e);
                return CompileOutcome.notJudged(NotJudgedReason.COMPILE_CHECK_DISABLED);
            }
            throw e;
        }
    }

    private static void disableCompileCheckDueToInfrastructure(Throwable failure) {
        boolean first = JUnitCheckState.disableCompileCheck();
        logger.error("Javac infrastructure failure during compile check. "
                        + "Disabling compile filtering for the remainder of this run and keeping generated tests.",
                failure);
        if (first) {
            JUnitCheckState.recordIncomplete("javac infrastructure failure disabled compile filtering: " + failure);
        }
    }

    private static void stopChecksDueToMemoryExhaustion(int numTests, Throwable failure) {
        boolean first = JUnitCheckState.markMemoryExhausted();
        if (first) {
            logger.warn("Ran out of memory while compiling {} generated test(s) for the JUnit check ({}). "
                            + "Skipping the remaining checks and keeping the tests not checked yet.",
                    numTests, failure == null ? "no details" : failure.toString());
            JUnitCheckState.recordIncomplete("out of memory during check: " + failure);
        }
    }

    private static void logCompileCheckDisabledIfNeeded() {
        if (!JUnitCheckState.claimCompileCheckDisabledLog()) {
            return;
        }
        logger.warn("Compile check is disabled due to a prior javac infrastructure failure. "
                + "Generated tests will be kept without compile filtering.");
    }

    private static void logCompileDependentExecutionSkippedIfNeeded() {
        if (!JUnitCheckState.isCompileCheckDisabled()) {
            // Skipped because memory ran out, which was reported when it happened.
            return;
        }
        if (!JUnitCheckState.claimCompileDependentExecutionSkippedLog()) {
            return;
        }
        logger.warn("Skipping compile-dependent JUnit execution checks because compile check is disabled "
                + "after a javac infrastructure failure.");
    }

    private static void logCompileDependentExecutionSkippedIfNeeded(CompileOutcome compiled) {
        if (compiled.getNotJudgedReason() == NotJudgedReason.COMPILE_CHECK_DISABLED) {
            logCompileDependentExecutionSkippedIfNeeded();
        }
    }

    private static boolean hasCompiledClassFilesForGeneratedSources(List<File> generated) {
        if (generated == null || generated.isEmpty()) {
            return true;
        }

        final int maxLoggedMissing = 5;
        List<String> missingClassFiles = new ArrayList<>();
        int missingCount = 0;

        for (File file : generated) {
            if (file == null) {
                continue;
            }
            String absolutePath = file.getAbsolutePath();
            if (!absolutePath.endsWith(JAVA)) {
                continue;
            }
            String classPath = absolutePath.substring(0, absolutePath.length() - JAVA.length()) + CLASS;
            File classFile = new File(classPath);
            if (classFile.isFile()) {
                continue;
            }
            missingCount++;
            if (missingClassFiles.size() < maxLoggedMissing) {
                missingClassFiles.add(classFile.getAbsolutePath());
            }
        }

        if (missingCount == 0) {
            return true;
        }

        logger.error("Compilation reported success but {} expected class file(s) are missing. "
                        + "Examples: {}",
                missingCount, missingClassFiles);
        return false;
    }

    private static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        int end = text.indexOf('\n');
        return end < 0 ? text.trim() : text.substring(0, end).trim();
    }

    private static List<String> resolveExtensionInitializationOrderForCompileCheck() {
        if (Properties.TEST_EXTENSION_PRELOAD_INITIALIZED_CLASSES) {
            return buildExtensionInitializationOrder(ClassReInitializer.getInstance().getInitializedClasses());
        }
        if (Properties.TARGET_CLASS != null && !Properties.TARGET_CLASS.trim().isEmpty()) {
            return Collections.singletonList(Properties.TARGET_CLASS.trim());
        }
        return Collections.emptyList();
    }

    /**
     * Orders the classes whose static state the JUnit 5 extension re-initializes: the target
     * class first, then the observed initialization order without blanks or duplicates, capped at
     * {@link Properties#TEST_EXTENSION_PRELOAD_MAX_CLASSES} (at least one).
     */
    public static List<String> buildExtensionInitializationOrder(List<String> observedInitializationOrder) {
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        if (Properties.TARGET_CLASS != null && !Properties.TARGET_CLASS.trim().isEmpty()) {
            ordered.add(Properties.TARGET_CLASS.trim());
        }
        if (observedInitializationOrder != null) {
            for (String className : observedInitializationOrder) {
                if (className == null) {
                    continue;
                }
                String trimmed = className.trim();
                if (!trimmed.isEmpty()) {
                    ordered.add(trimmed);
                }
            }
        }

        int maxClasses = Math.max(1, Properties.TEST_EXTENSION_PRELOAD_MAX_CLASSES);
        List<String> limited = new ArrayList<>(Math.min(maxClasses, ordered.size()));
        for (String className : ordered) {
            limited.add(className);
            if (limited.size() >= maxClasses) {
                break;
            }
        }
        return limited;
    }

    private static void logGeneratedSourceExcerptsOnCompilationFailure(List<File> generated) {
        int remainingChars = MAX_LOGGED_SOURCE_EXCERPT_CHARS_TOTAL;
        for (File source : generated) {
            if (remainingChars <= 0) {
                logger.error("Omitted remaining generated source output after {} characters",
                        MAX_LOGGED_SOURCE_EXCERPT_CHARS_TOTAL);
                break;
            }

            StringBuilder excerpt = new StringBuilder();
            excerpt.append(source.getAbsolutePath()).append('\n');
            int linesLogged = 0;
            boolean truncated = false;

            try (BufferedReader reader = Files.newBufferedReader(source.toPath(), StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (linesLogged >= MAX_LOGGED_SOURCE_EXCERPT_LINES_PER_FILE) {
                        truncated = true;
                        break;
                    }
                    String rendered = (linesLogged + 1) + ": " + line + '\n';
                    if (rendered.length() > remainingChars) {
                        excerpt.append(rendered, 0, Math.max(0, remainingChars));
                        remainingChars = 0;
                        truncated = true;
                        break;
                    }
                    excerpt.append(rendered);
                    remainingChars -= rendered.length();
                    linesLogged++;
                }
            } catch (IOException e) {
                logger.error("Failed to read generated test source {}: {}", source.getAbsolutePath(), e.getMessage());
                continue;
            }

            if (truncated) {
                excerpt.append("... source excerpt truncated ...\n");
            }
            logger.error(excerpt.toString());
        }
    }

    /**
     * How often a tmp dir is attempted before the check gives up on the step that needs it.
     */
    private static final int TMP_DIR_ATTEMPTS = 4;

    protected static File createNewTmpDir() {
        return createTmpDirIn(new File(FileUtils.getTempDirectoryPath()), TMP_DIR_ATTEMPTS);
    }

    /**
     * Creates a fresh, empty directory below {@code parent}.
     *
     * <p>The directory is created atomically, so a name that is already taken (several JVMs on
     * one node share /tmp) makes the attempt pick another name instead of failing, and a failure
     * of the file system is retried a few times and reported with its reason. A tmp dir that
     * cannot be created costs the JUnit check the compile filter, the instability check or the
     * order-sensitivity run, so it is worth more than one try.</p>
     *
     * @return the directory, or null if none could be created
     */
    static File createTmpDirIn(File parent, int attempts) {
        IOException lastFailure = null;
        for (int attempt = 0; attempt < attempts; attempt++) {
            if (attempt > 0 && lastFailure != null) {
                try {
                    Thread.sleep(50L * attempt);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            Path dir = parent.toPath().resolve("EvoSuite_" + dirCounter.getAndIncrement() + "_"
                    + System.currentTimeMillis() + "_"
                    + Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt()));
            try {
                Files.createDirectories(parent.toPath());
                Files.createDirectory(dir);
                return dir.toFile();
            } catch (FileAlreadyExistsException e) {
                if (Files.isDirectory(parent.toPath())) {
                    // The name was taken; the next attempt uses another one
                    lastFailure = null;
                    continue;
                }
                lastFailure = e;
            } catch (IOException | RuntimeException e) {
                lastFailure = e instanceof IOException ? (IOException) e : new IOException(e);
            }
        }
        logger.error("Cannot create tmp dir in {} after {} attempts: {} (usable space: {} bytes)",
                parent, attempts, lastFailure, parent.getUsableSpace());
        return null;
    }

    private static Class<?>[] loadTests(List<File> tests) {

        /*
         * Ideally, when we run a generated test case, it
         * will automatically use JavaAgent to instrument the CUT.
         * But here we have already loaded the CUT by now, so that
         * mechanism will not work.
         *
         * A simple option is to just use an instrumenting class loader,
         * as it does exactly the same type of instrumentation.
         * But a better idea would be to use a new
         * non-instrumenting classloader to re-load the CUT, and so see
         * if the JavaAgent works properly.
         */
        Class<?>[] testClasses = getClassesFromFiles(tests, true);
        if (testClasses == null || testClasses.length == 0) {
            return null;
        }
        List<File> otherClasses = listOnlyFiles(tests);
        /*
         * this is important to force the loading of all files generated
         * in the target folder.
         * If we do not do that, then we will miss all the anonymous classes
         */
        if (otherClasses != null && !otherClasses.isEmpty()) {
            getClassesFromFiles(otherClasses, false);
        }

        return testClasses;
    }

    private static List<File> listOnlyFiles(List<File> tests) throws IllegalArgumentException {
        if (tests == null || tests.isEmpty()) {
            return null;
        }

        Set<String> classNames = new LinkedHashSet<>();

        File parentFolder = tests.get(0).getParentFile();
        for (File file : tests) {
            if (!file.getParentFile().equals(parentFolder)) {
                throw new IllegalArgumentException("Tests file are not in the same folder");
            }
            classNames.add(removeFileExtension(file.getName()));
        }

        /*
         * if we already loaded a CUT due to its .java, do not want
         * to re-loaded it for a .class file that is in the same folder
         */

        List<File> otherClasses = new LinkedList<>();

        for (File file : parentFolder.listFiles()) {
            String name = removeFileExtension(file.getName());

            if (classNames.contains(name)) {
                continue;
            }

            classNames.add(name);
            otherClasses.add(file);
        }

        return otherClasses;
    }


    private static String removeFileExtension(String str) {
        if (str == null) {
            return null;
        }

        int pos = str.lastIndexOf(".");

        if (pos == -1) {
            return str;
        }

        return str.substring(0, pos);
    }

    /**
     * A check that compiles a whole suite into a fresh directory, loads it with a fresh check
     * loader and runs it; see {@link #withCompiledSuite(List, CompiledSuiteCheck)}. Each way of
     * not getting as far as running the suite is handed to the check, which decides what it
     * means and whether the check is left incomplete.
     *
     * @param <R> what the check returns
     */
    private abstract static class CompiledSuiteCheck<R> {

        /** Checks are suspended, or javac could not judge the suite. */
        abstract R notRun();

        /** No directory to compile into could be created. */
        abstract R noTmpDir();

        /** javac rejected the suite. */
        abstract R rejected();

        /**
         * Called once the suite has compiled, before it is loaded.
         *
         * @return what to return without running the suite, or null to go on
         */
        R beforeLoading() {
            return null;
        }

        /** The compiled suite could not be loaded. */
        abstract R notLoaded();

        /**
         * Judges the result of running the suite.
         *
         * @param testMethodNames the names of the test methods the suite was written with, by
         *                        position in the list of tests
         */
        abstract R judge(JUnitResult result, Class<?>[] testClasses, List<String> testMethodNames)
                throws Exception;

        /** Compiling, loading, running or judging the suite threw. */
        abstract R failed(Exception e);

        /** The directory the suite was compiled into could not be deleted afterwards. */
        abstract void notDeleted(File dir, Exception e);
    }

    /**
     * Compiles the tests into a fresh directory, loads them with a fresh check loader and runs
     * them, and hands each outcome to the check. The loader is released and the directory
     * deleted afterwards.
     *
     * @param tests the suite to check
     * @param check what to make of each outcome
     * @param <R>   what the check returns
     * @return what the check made of the outcome
     */
    private static <R> R withCompiledSuite(List<TestCase> tests, CompiledSuiteCheck<R> check) {
        if (JUnitCheckState.isSuspended()) {
            logCompileDependentExecutionSkippedIfNeeded();
            return check.notRun();
        }
        File dir = createNewTmpDir();
        if (dir == null) {
            return check.noTmpDir();
        }
        logger.debug("Created tmp folder: " + dir.getAbsolutePath());

        try {
            CompileOutcome compiled = compileTests(tests, dir);
            if (compiled.isRejected()) {
                return check.rejected();
            }
            if (compiled.isNotJudged()) {
                logCompileDependentExecutionSkippedIfNeeded(compiled);
                return check.notRun();
            }
            R withoutRunning = check.beforeLoading();
            if (withoutRunning != null) {
                return withoutRunning;
            }

            // Create a new classloader so that each test gets freshly loaded classes.
            // Start with a NonInstrumentingClassLoader to avoid duplicate type
            // identities across loader boundaries during JUnit recheck. If we
            // detect instrumentation/GUI mismatch signals, runTests() retries
            // once with InstrumentingClassLoader.
            loader = createInitialJUnitClassLoader(tests);
            Class<?>[] testClasses = loadTests(compiled.getFiles());
            if (testClasses == null) {
                return check.notLoaded();
            }
            return check.judge(runTests(testClasses, dir, compiled.getFiles()), testClasses,
                    compiled.getTestMethodNames());
        } catch (Exception e) {
            return check.failed(e);
        } finally {
            releaseCheckLoader();
            //let's be sure we clean up all what we wrote on disk
            try {
                FileUtils.deleteDirectory(dir);
            } catch (Exception e) {
                check.notDeleted(dir, e);
            }
        }
    }

    /**
     * Given a list of files representing .java/.class classes, load them (it
     * assumes the classpath to be correctly set).
     *
     * @param files collection of files
     * @return array of classes
     */
    private static Class<?>[] getClassesFromFiles(Collection<File> files, boolean failOnLoadError) {
        if (files == null || files.isEmpty()) {
            return new Class<?>[0];
        }
        /*
         * Build-tool integration may provide a legacy scaffolding list file.
         */
        for (String className : extractClassesToInitialize(files)) {
            if (loadClass(className) == null && failOnLoadError) {
                return null;
            }
        }

        /*
         * first load only the scaffolding files
         */
        for (File file : files) {
            if (!isScaffolding(file)) {
                continue;
            }
            if (loadClass(file) == null && failOnLoadError) {
                return null;
            }
        }

        List<Class<?>> classes = new ArrayList<>();

        /*
         * once the scaffoldings are loaded, we can load the tests that
         * depend on them
         */
        for (File file : files) {
            if (isScaffolding(file)) {
                continue;
            }
            Class<?> clazz = loadClass(file);
            if (clazz == null) {
                if (failOnLoadError) {
                    return null;
                }
                continue;
            }
            classes.add(clazz);
        }

        return classes.toArray(new Class<?>[classes.size()]);
    }

    static List<String> extractClassesToInitialize(Collection<File> files) {
        List<String> classesToInit = new ArrayList<>();
        for (File file : files) {
            String fileName = file.getName();
            if (!file.isFile()) {
                continue;
            }
            if (!InitializingListener.SCAFFOLDING_LIST_FILE_STRING.equals(fileName)) {
                continue;
            }
            try {
                classesToInit.addAll(InitializingListenerUtils.readInitializationClassList(file));
            } catch (RuntimeException e) {
                logger.warn("Could not read scaffolding initialization list from {}: {}",
                        file.getAbsolutePath(), e.getMessage());
            }
        }
        return classesToInit;
    }

    private static boolean isScaffolding(File file) {
        String name = file.getName();
        return name.endsWith("_" + Properties.SCAFFOLDING_SUFFIX + JAVA)
                || name.endsWith("_" + Properties.SCAFFOLDING_SUFFIX + CLASS);
    }

    private static Class<?> loadClass(File file) {
        if (!file.isFile()) {
            return null;
        }

        String packagePrefix = Properties.CLASS_PREFIX;
        if (!packagePrefix.isEmpty() && !packagePrefix.endsWith(".")) {
            packagePrefix += ".";
        }

        String name = file.getName();

        if (!name.endsWith(JAVA) && !name.endsWith(CLASS)) {
            /*
             * this could happen when we scan a folder for all src/compiled
             * files
             */
            return null;
        }

        String fileName = file.getAbsolutePath();

        if (name.endsWith(JAVA)) {
            name = name.substring(0, name.length() - JAVA.length());
            fileName = fileName.substring(0, fileName.length() - JAVA.length()) + ".class";
        } else {
            assert name.endsWith(CLASS);
            name = name.substring(0, name.length() - CLASS.length());
        }

        String className = packagePrefix + name;

        Class<?> testClass = null;
        try {
            logger.info("Loading class " + className);
            //testClass = ((InstrumentingClassLoader) TestGenerationContext.getInstance()
            // .getClassLoaderForSUT()).loadClassFromFile(className,
            testClass = currentLoader().loadClassFromFile(className, fileName);
        } catch (ClassNotFoundException e) {
            logger.error("Failed to load test case " + className + " from file "
                    + file.getAbsolutePath() + " , error " + e, e);
        }
        return testClass;
    }

    private static Class<?> loadClass(String className) {
        try {
            logger.info("Loading class {}", className);
            return currentLoader().loadClass(className);
        } catch (ClassNotFoundException e) {
            logger.error("Cannot load class: " + className, e);
            return null;
        }
    }
}
