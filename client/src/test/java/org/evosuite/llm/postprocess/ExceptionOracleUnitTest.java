package org.evosuite.llm.postprocess;

import com.examples.with.different.packagename.CrossLoaderBaseException;
import com.examples.with.different.packagename.CrossLoaderSubException;
import com.examples.with.different.packagename.DeepNestedExceptionOuter;
import org.evosuite.Properties;
import org.evosuite.assertion.ExpectedExceptionAssertion;
import org.evosuite.assertion.PrimitiveAssertion;
import org.evosuite.assertion.TemplateCodeAssertion;
import org.evosuite.junit.writer.TestSuiteWriter;
import org.evosuite.llm.LlmBudgetCoordinator;
import org.evosuite.llm.LlmConfiguration;
import org.evosuite.llm.LlmFeature;
import org.evosuite.llm.LlmMessage;
import org.evosuite.llm.LlmResponse;
import org.evosuite.llm.LlmService;
import org.evosuite.llm.LlmStatistics;
import org.evosuite.llm.LlmTraceRecorder;
import org.evosuite.runtime.mock.java.io.MockIOException;
import org.evosuite.runtime.mock.java.lang.MockIllegalArgumentException;
import org.evosuite.runtime.mock.java.lang.MockNullPointerException;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.TestChromosome;
import org.evosuite.testcase.TestCodeVisitor;
import org.evosuite.testcase.TestPresentationMetadata;
import org.evosuite.testcase.execution.ExecutableSnippetEngine;
import org.evosuite.testcase.execution.ExecutionResult;
import org.evosuite.testcase.execution.Scope;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.numeric.IntPrimitiveStatement;
import org.evosuite.testcase.variable.VariableReference;
import org.evosuite.testsuite.MinimizationResult;
import org.evosuite.testsuite.TestSuiteChromosome;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;
import org.evosuite.utils.generic.JavacScratchCompiler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ExceptionOracleUnitTest {

    private static final AtomicInteger PROBE_COUNTER = new AtomicInteger();

    private Properties.OracleMode originalOracleMode;
    private boolean originalExceptionOracleEnabled;
    private boolean originalIncludeRuntimeEvidence;
    private String originalTargetClass;
    private String originalClassPrefix;
    private String originalSubPrefix;
    private String originalProjectPrefix;
    private Properties.OutputFormat originalTestFormat;
    private boolean originalTestScaffolding;
    private boolean originalNoRuntimeDependency;
    private Properties.LlmProvider originalLlmProvider;
    private boolean originalLlmPostProcessingEnabled;
    private boolean originalLlmPostProcessingAssertions;
    private int originalRepairAttempts;
    private Properties.LlmPostProcessingRepairPolicy originalRepairPolicy;
    private Properties.LlmPostProcessingAssertionFallback originalAssertionFallback;
    private Properties.LlmPostProcessingScope originalScope;
    private int originalMaxLiteralChars;
    private int originalMaxTests;
    private int originalMaxCalls;
    private int originalTimeout;

    public enum BehaviorMode {
        ORIGINAL_THROW_IAE,
        MUTANT_NORMAL,
        MUTANT_WRONG_TYPE,
        MUTANT_WRONG_MESSAGE,
        MUTANT_NULL_MESSAGE,
        ORIGINAL_NORMAL,
        MUTANT_EXTRA_THROW,
        ORIGINAL_THROW_ASSERTION_ERROR,
        ORIGINAL_THROW_CUSTOM_ASSERTION_ERROR,
        ORIGINAL_SNEAKY_IO,
        ORIGINAL_THROW_DEEP_NESTED
    }

    public enum CtorMode {
        THROW_ILLEGAL_ARG,
        THROW_WRONG,
        THROW_CHECKED,
        THROW_ERROR,
        THROW_DIRECT_THROWABLE,
        RETURN_NORMALLY
    }

    public static class CustomAssertionSubError extends AssertionError {
        public CustomAssertionSubError(String message) {
            super(message);
        }
    }

    public static class PublicFixtureException extends Exception {
        public PublicFixtureException(String message) {
            super(message);
        }
    }

    public static abstract class AbstractFixtureException extends Exception {
        protected AbstractFixtureException(String message) {
            super(message);
        }
    }

    public static class DeepOuter {
        public static class Middle {
            public static class DeepNestedException extends RuntimeException {
                public DeepNestedException(String message) {
                    super(message);
                }
            }
        }
    }

    static class PackageVisibleNestedException extends Exception {
    }

    protected static class ProtectedNestedException extends Exception {
    }

    private static class PrivateNestedException extends Exception {
    }

    static class PackageEnclosingHolder {
        public static class PublicInsidePackageEnclosingException extends Exception {
        }
    }

    public static class RuntimeOracleFixture {
        public static volatile BehaviorMode mode = BehaviorMode.ORIGINAL_NORMAL;

        public RuntimeOracleFixture() {
        }

        public int compute(int value) {
            switch (mode) {
                case ORIGINAL_THROW_IAE:
                    throw new IllegalArgumentException("must be positive");
                case MUTANT_NORMAL:
                    return value + 1;
                case MUTANT_WRONG_TYPE:
                    throw new NullPointerException("must be positive");
                case MUTANT_WRONG_MESSAGE:
                    throw new IllegalArgumentException("different reason");
                case MUTANT_NULL_MESSAGE:
                    throw new IllegalArgumentException((String) null);
                case ORIGINAL_NORMAL:
                    return 42;
                case MUTANT_EXTRA_THROW:
                    throw new IllegalStateException("unexpected bug");
                case ORIGINAL_THROW_ASSERTION_ERROR:
                    throw new AssertionError("broken invariant");
                case ORIGINAL_THROW_CUSTOM_ASSERTION_ERROR:
                    throw new CustomAssertionSubError("custom invariant");
                case ORIGINAL_SNEAKY_IO:
                    sneakyThrow(new IOException("sneaky io"));
                    return 0;
                case ORIGINAL_THROW_DEEP_NESTED:
                    throw new DeepNestedExceptionOuter.Middle.DeepNestedException("deep boom");
                default:
                    return value;
            }
        }

        public int computeSpecialMessage(int value) {
            throw new IllegalArgumentException("prefix bad \"quote\" \\ slash\nline suffix");
        }

        public int computeByArg(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("negative");
            }
            if (value == 0) {
                throw new IllegalStateException("extra bug");
            }
            return value * 2;
        }

        public int trailingStep(int value) {
            return value + 10;
        }

        public static void staticTrigger(int value) {
            if (mode == BehaviorMode.ORIGINAL_THROW_IAE) {
                throw new IllegalArgumentException("static boom");
            }
        }

        public void declaredSupertype() throws Exception {
            if (mode == BehaviorMode.ORIGINAL_SNEAKY_IO) {
                throw new IOException("declared supertype io");
            }
        }

        public void declaredSubtype() throws FileNotFoundException {
            if (mode == BehaviorMode.ORIGINAL_SNEAKY_IO) {
                throw new FileNotFoundException("declared subtype io");
            }
        }

        public void declaredUnrelated() throws SQLException {
            if (mode == BehaviorMode.ORIGINAL_SNEAKY_IO) {
                sneakyThrow(new IOException("unrelated declared io"));
            }
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> void sneakyThrow(Throwable throwable) throws T {
            throw (T) throwable;
        }
    }

    public static final class PrivateCtorFixture {
        public static volatile CtorMode mode = CtorMode.THROW_ILLEGAL_ARG;

        private PrivateCtorFixture(int value) {
            if (mode == CtorMode.THROW_ILLEGAL_ARG) {
                throw new IllegalArgumentException("private negative");
            }
            if (mode == CtorMode.THROW_WRONG) {
                throw new IllegalStateException("wrong private");
            }
            if (mode == CtorMode.THROW_ERROR) {
                throw new Error("private error");
            }
        }

        private PrivateCtorFixture(boolean flag) throws Throwable {
            if (mode == CtorMode.THROW_DIRECT_THROWABLE) {
                throw new Throwable("direct private throwable");
            }
            if (mode == CtorMode.THROW_WRONG) {
                throw new IllegalStateException("wrong throwable");
            }
        }

        private PrivateCtorFixture(int a, int b) throws IOException {
            if (mode == CtorMode.THROW_CHECKED) {
                throw new IOException("private checked");
            }
            if (mode == CtorMode.THROW_WRONG) {
                throw new IllegalStateException("wrong checked");
            }
        }
    }

    @BeforeEach
    void setUp() {
        originalOracleMode = Properties.ORACLE_MODE;
        originalExceptionOracleEnabled = Properties.EXCEPTION_ORACLE_ENABLED;
        originalIncludeRuntimeEvidence = Properties.INCLUDE_RUNTIME_EVIDENCE;
        originalTargetClass = Properties.TARGET_CLASS;
        originalClassPrefix = Properties.CLASS_PREFIX;
        originalSubPrefix = Properties.SUB_PREFIX;
        originalProjectPrefix = Properties.PROJECT_PREFIX;
        originalTestFormat = Properties.TEST_FORMAT;
        originalTestScaffolding = Properties.TEST_SCAFFOLDING;
        originalNoRuntimeDependency = Properties.NO_RUNTIME_DEPENDENCY;
        originalLlmProvider = Properties.LLM_PROVIDER;
        originalLlmPostProcessingEnabled = Properties.LLM_POSTPROCESSING_ENABLED;
        originalLlmPostProcessingAssertions = Properties.LLM_POSTPROCESSING_ASSERTIONS;
        originalRepairAttempts = Properties.LLM_POSTPROCESSING_ASSERTION_REPAIR_ATTEMPTS;
        originalRepairPolicy = Properties.LLM_POSTPROCESSING_REPAIR_POLICY;
        originalAssertionFallback = Properties.LLM_POSTPROCESSING_ASSERTION_FALLBACK;
        originalScope = Properties.LLM_POSTPROCESSING_SCOPE;
        originalMaxLiteralChars = Properties.LLM_POSTPROCESSING_MAX_LITERAL_CHARS;
        originalMaxTests = Properties.LLM_POSTPROCESSING_MAX_TESTS;
        originalMaxCalls = Properties.LLM_POSTPROCESSING_MAX_CALLS;
        originalTimeout = Properties.LLM_POSTPROCESSING_TIMEOUT;

        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = RuntimeOracleFixture.class.getName();
        Properties.CLASS_PREFIX = ExceptionOracleUnitTest.class.getPackage().getName();
        Properties.TEST_FORMAT = Properties.OutputFormat.JUNIT5;
        Properties.TEST_SCAFFOLDING = false;
        Properties.NO_RUNTIME_DEPENDENCY = true;
        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_NORMAL;
        PrivateCtorFixture.mode = CtorMode.THROW_ILLEGAL_ARG;
        LlmService.resetInstanceForTesting();
    }

    @AfterEach
    void tearDown() {
        Properties.ORACLE_MODE = originalOracleMode;
        Properties.EXCEPTION_ORACLE_ENABLED = originalExceptionOracleEnabled;
        Properties.INCLUDE_RUNTIME_EVIDENCE = originalIncludeRuntimeEvidence;
        Properties.TARGET_CLASS = originalTargetClass;
        Properties.CLASS_PREFIX = originalClassPrefix;
        Properties.SUB_PREFIX = originalSubPrefix;
        Properties.PROJECT_PREFIX = originalProjectPrefix;
        Properties.TEST_FORMAT = originalTestFormat;
        Properties.TEST_SCAFFOLDING = originalTestScaffolding;
        Properties.NO_RUNTIME_DEPENDENCY = originalNoRuntimeDependency;
        Properties.LLM_PROVIDER = originalLlmProvider;
        Properties.LLM_POSTPROCESSING_ENABLED = originalLlmPostProcessingEnabled;
        Properties.LLM_POSTPROCESSING_ASSERTIONS = originalLlmPostProcessingAssertions;
        Properties.LLM_POSTPROCESSING_ASSERTION_REPAIR_ATTEMPTS = originalRepairAttempts;
        Properties.LLM_POSTPROCESSING_REPAIR_POLICY = originalRepairPolicy;
        Properties.LLM_POSTPROCESSING_ASSERTION_FALLBACK = originalAssertionFallback;
        Properties.LLM_POSTPROCESSING_SCOPE = originalScope;
        Properties.LLM_POSTPROCESSING_MAX_LITERAL_CHARS = originalMaxLiteralChars;
        Properties.LLM_POSTPROCESSING_MAX_TESTS = originalMaxTests;
        Properties.LLM_POSTPROCESSING_MAX_CALLS = originalMaxCalls;
        Properties.LLM_POSTPROCESSING_TIMEOUT = originalTimeout;
        Properties.resetTargetClass();
        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_NORMAL;
        PrivateCtorFixture.mode = CtorMode.THROW_ILLEGAL_ARG;
        LlmService.resetInstanceForTesting();
    }

    @Test
    void wrapRendering_missingWrongAndMessageExceptionOraclesCompileAndDistinguishOriginalFromMutant() throws Exception {
        DefaultTestCase withMessage = computeTest(-1);
        withMessage.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                "a0", IllegalArgumentException.class.getCanonicalName(), "must be positive", null));
        Class<?> withMessageProbe = compileProbe(renderVisitor(withMessage, null));

        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_THROW_IAE;
        assertNull(runProbe(withMessageProbe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_NORMAL;
        Throwable missingEx = runProbe(withMessageProbe);
        assertInstanceOf(AssertionError.class, missingEx);
        assertTrue(missingEx.getMessage().contains("Expecting exception: IllegalArgumentException"),
                String.valueOf(missingEx.getMessage()));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_WRONG_TYPE;
        assertInstanceOf(NullPointerException.class, runProbe(withMessageProbe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_WRONG_MESSAGE;
        assertInstanceOf(AssertionError.class, runProbe(withMessageProbe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_NULL_MESSAGE;
        assertInstanceOf(AssertionError.class, runProbe(withMessageProbe));

        DefaultTestCase withoutMessage = computeTest(-1);
        withoutMessage.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                "a0", IllegalArgumentException.class.getCanonicalName(), null, null));
        Class<?> withoutMessageProbe = compileProbe(renderVisitor(withoutMessage, null));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_WRONG_MESSAGE;
        assertNull(runProbe(withoutMessageProbe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_NULL_MESSAGE;
        assertNull(runProbe(withoutMessageProbe));
    }

    @Test
    void unwrapRendering_extraExceptionValueOracleCompilesAndPassesOriginalFailsMutant() throws Exception {
        DefaultTestCase test = computeTest(5);
        LlmPostProcessingReferences references = LlmPostProcessingReferences.from(test);
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        LlmPostProcessingResponse response = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"expectedOutcome\":\"NORMAL\",\"assertions\":[{"
                        + "\"assertionId\":\"a0\",\"kind\":\"EQUALS\",\"expected\":\"42\",\"actual\":\"v2\"}]}",
                references.toParseContext(options)).getResponse();
        ExecutionResult mutantThrow = new ExecutionResult(test);
        mutantThrow.reportNewThrownException(2, new IllegalStateException("unexpected bug"));

        LlmPostProcessingEditApplier.ApplyResult applied = LlmPostProcessingEditApplier.apply(
                test, references, response, true, mutantThrow, options);
        assertEquals(1, applied.getAssertionsApplied());

        TestCodeVisitor visitor = renderVisitor(test, mutantThrow);
        String code = visitor.getCode();
        assertFalse(code.contains("try {"), code);
        assertFalse(code.contains("IllegalStateException"), code);
        assertTrue(code.contains("assertEquals(42, "), code);

        Class<?> probe = compileProbe(visitor);
        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_NORMAL;
        assertNull(runProbe(probe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_EXTRA_THROW;
        assertInstanceOf(IllegalStateException.class, runProbe(probe));
    }

    @Test
    void wrapRendering_assertionErrorAndThrowableFailAfterCatchCompilesAndFailsOnNormalReturn() throws Exception {
        Class<?>[] types = new Class<?>[]{
                AssertionError.class,
                Error.class,
                Throwable.class,
                CustomAssertionSubError.class
        };
        for (Class<?> exType : types) {
            DefaultTestCase test = computeTest(1);
            test.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                    "a0", exType.getCanonicalName(), null, null));
            TestCodeVisitor visitor = renderVisitor(test, null);
            String code = visitor.getCode();
            assertTrue(code.contains("boolean threw = false;"), code);
            assertTrue(code.contains("if (!threw) {"), code);

            Class<?> probe = compileProbe(visitor);

            RuntimeOracleFixture.mode = exType == CustomAssertionSubError.class
                    ? BehaviorMode.ORIGINAL_THROW_CUSTOM_ASSERTION_ERROR
                    : BehaviorMode.ORIGINAL_THROW_ASSERTION_ERROR;
            assertNull(runProbe(probe), "Expected pass when throwing for " + exType.getName());

            RuntimeOracleFixture.mode = BehaviorMode.MUTANT_NORMAL;
            Throwable normalOutcome = runProbe(probe);
            assertInstanceOf(AssertionError.class, normalOutcome,
                    "Expected fail() not to be caught by catch block for " + exType.getName());
            assertTrue(normalOutcome.getMessage().contains("Expecting exception:"),
                    String.valueOf(normalOutcome.getMessage()));
        }
    }

    @Test
    void wrapRendering_checkedExceptionDirectCatchVsThrowableGuardCompilesAndExecutes() throws Exception {
        DefaultTestCase supertypeDeclared = voidMethodTest("declaredSupertype");
        supertypeDeclared.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                "a0", IOException.class.getCanonicalName(), "declared supertype io", null));
        TestCodeVisitor supertypeVisitor = renderVisitor(supertypeDeclared, null);
        assertTrue(supertypeVisitor.getCode().contains("} catch (IOException e) {"), supertypeVisitor.getCode());
        assertFalse(supertypeVisitor.getCode().contains("instanceof IOException"), supertypeVisitor.getCode());
        Class<?> supertypeProbe = compileProbe(supertypeVisitor);
        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_SNEAKY_IO;
        assertNull(runProbe(supertypeProbe));

        DefaultTestCase subtypeDeclared = voidMethodTest("declaredSubtype");
        subtypeDeclared.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                "a0", IOException.class.getCanonicalName(), "declared subtype io", null));
        TestCodeVisitor subtypeVisitor = renderVisitor(subtypeDeclared, null);
        assertTrue(subtypeVisitor.getCode().contains("} catch (IOException e) {"), subtypeVisitor.getCode());
        assertFalse(subtypeVisitor.getCode().contains("instanceof IOException"), subtypeVisitor.getCode());
        Class<?> subtypeProbe = compileProbe(subtypeVisitor);
        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_SNEAKY_IO;
        assertNull(runProbe(subtypeProbe));

        DefaultTestCase unrelatedDeclared = voidMethodTest("declaredUnrelated");
        unrelatedDeclared.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                "a0", IOException.class.getCanonicalName(), "unrelated declared io", null));
        TestCodeVisitor unrelatedVisitor = renderVisitor(unrelatedDeclared, null);
        assertTrue(unrelatedVisitor.getCode().contains("} catch (Throwable e) {"), unrelatedVisitor.getCode());
        assertTrue(unrelatedVisitor.getCode().contains("if (!(e instanceof IOException)) {"), unrelatedVisitor.getCode());
        Class<?> unrelatedProbe = compileProbe(unrelatedVisitor);
        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_SNEAKY_IO;
        assertNull(runProbe(unrelatedProbe));

        DefaultTestCase undeclared = computeTest(1);
        undeclared.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                "a0", IOException.class.getCanonicalName(), "sneaky io", null));
        TestCodeVisitor undeclaredVisitor = renderVisitor(undeclared, null);
        assertTrue(undeclaredVisitor.getCode().contains("} catch (Throwable e) {"), undeclaredVisitor.getCode());
        assertTrue(undeclaredVisitor.getCode().contains("if (!(e instanceof IOException)) {"),
                undeclaredVisitor.getCode());
        Class<?> undeclaredProbe = compileProbe(undeclaredVisitor);

        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_SNEAKY_IO;
        assertNull(runProbe(undeclaredProbe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_WRONG_TYPE;
        assertInstanceOf(NullPointerException.class, runProbe(undeclaredProbe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_NORMAL;
        assertInstanceOf(AssertionError.class, runProbe(undeclaredProbe));
    }

    @Test
    void wrapRendering_reflectivePrivateConstructorUnwrapsCauseAndDirectInvocationTargetExceptionCompilesAndExecutes()
            throws Exception {
        Constructor<PrivateCtorFixture> uncheckedPrivateCtor =
                PrivateCtorFixture.class.getDeclaredConstructor(int.class);
        DefaultTestCase uncheckedTest = new DefaultTestCase();
        VariableReference arg = uncheckedTest.addStatement(new IntPrimitiveStatement(uncheckedTest, -1));
        uncheckedTest.addStatement(new ConstructorStatement(
                uncheckedTest,
                new GenericConstructor(uncheckedPrivateCtor, PrivateCtorFixture.class),
                Collections.singletonList(arg)));
        uncheckedTest.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                "a0", IllegalArgumentException.class.getCanonicalName(), "private negative", null));

        TestCodeVisitor uncheckedVisitor = renderVisitor(uncheckedTest, null);
        assertTrue(uncheckedVisitor.getCode().contains("} catch (InvocationTargetException e) {"),
                uncheckedVisitor.getCode());
        Class<?> uncheckedProbe = compileProbe(uncheckedVisitor);

        PrivateCtorFixture.mode = CtorMode.THROW_ILLEGAL_ARG;
        assertNull(runProbe(uncheckedProbe));

        PrivateCtorFixture.mode = CtorMode.THROW_WRONG;
        assertInstanceOf(IllegalStateException.class, runProbe(uncheckedProbe));

        PrivateCtorFixture.mode = CtorMode.RETURN_NORMALLY;
        assertInstanceOf(AssertionError.class, runProbe(uncheckedProbe));

        Constructor<PrivateCtorFixture> checkedPrivateCtor =
                PrivateCtorFixture.class.getDeclaredConstructor(int.class, int.class);
        DefaultTestCase checkedTest = new DefaultTestCase();
        VariableReference a = checkedTest.addStatement(new IntPrimitiveStatement(checkedTest, 1));
        VariableReference b = checkedTest.addStatement(new IntPrimitiveStatement(checkedTest, 2));
        checkedTest.addStatement(new ConstructorStatement(
                checkedTest,
                new GenericConstructor(checkedPrivateCtor, PrivateCtorFixture.class),
                Arrays.asList(a, b)));
        checkedTest.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                "a0", IOException.class.getCanonicalName(), "private checked", null));

        Class<?> checkedProbe = compileProbe(renderVisitor(checkedTest, null));
        PrivateCtorFixture.mode = CtorMode.THROW_CHECKED;
        assertNull(runProbe(checkedProbe));

        PrivateCtorFixture.mode = CtorMode.THROW_WRONG;
        assertInstanceOf(IllegalStateException.class, runProbe(checkedProbe));

        DefaultTestCase directIteTest = new DefaultTestCase();
        VariableReference arg2 = directIteTest.addStatement(new IntPrimitiveStatement(directIteTest, -1));
        directIteTest.addStatement(new ConstructorStatement(
                directIteTest,
                new GenericConstructor(uncheckedPrivateCtor, PrivateCtorFixture.class),
                Collections.singletonList(arg2)));
        directIteTest.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                "a0", InvocationTargetException.class.getCanonicalName(), null, null));

        TestCodeVisitor directIteVisitor = renderVisitor(directIteTest, null);
        assertTrue(directIteVisitor.getCode().contains("} catch (InvocationTargetException e) {"),
                directIteVisitor.getCode());
        assertFalse(directIteVisitor.getCode().contains(".getCause()"), directIteVisitor.getCode());
        Class<?> directIteProbe = compileProbe(directIteVisitor);

        PrivateCtorFixture.mode = CtorMode.THROW_ILLEGAL_ARG;
        assertNull(runProbe(directIteProbe));

        PrivateCtorFixture.mode = CtorMode.RETURN_NORMALLY;
        assertInstanceOf(AssertionError.class, runProbe(directIteProbe));
    }

    @Test
    void wrapRendering_reflectivePrivateConstructorThrowingErrorAndThrowableCompilesAndExecutes() throws Exception {
        Constructor<PrivateCtorFixture> errorPrivateCtor =
                PrivateCtorFixture.class.getDeclaredConstructor(int.class);
        DefaultTestCase errorTest = new DefaultTestCase();
        VariableReference arg = errorTest.addStatement(new IntPrimitiveStatement(errorTest, 1));
        errorTest.addStatement(new ConstructorStatement(
                errorTest,
                new GenericConstructor(errorPrivateCtor, PrivateCtorFixture.class),
                Collections.singletonList(arg)));
        errorTest.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                "a0", Error.class.getCanonicalName(), "private error", null));

        TestCodeVisitor errorVisitor = renderVisitor(errorTest, null);
        assertTrue(errorVisitor.getCode().contains("} catch (InvocationTargetException e) {"), errorVisitor.getCode());
        assertTrue(errorVisitor.getCode().contains("instanceof Error"), errorVisitor.getCode());
        Class<?> errorProbe = compileProbe(errorVisitor);

        PrivateCtorFixture.mode = CtorMode.THROW_ERROR;
        assertNull(runProbe(errorProbe));

        PrivateCtorFixture.mode = CtorMode.THROW_WRONG;
        assertInstanceOf(IllegalStateException.class, runProbe(errorProbe));

        PrivateCtorFixture.mode = CtorMode.RETURN_NORMALLY;
        assertInstanceOf(AssertionError.class, runProbe(errorProbe));

        Constructor<PrivateCtorFixture> throwablePrivateCtor =
                PrivateCtorFixture.class.getDeclaredConstructor(boolean.class);
        DefaultTestCase throwableTest = new DefaultTestCase();
        VariableReference flag = throwableTest.addStatement(
                new org.evosuite.testcase.statements.numeric.BooleanPrimitiveStatement(throwableTest, true));
        throwableTest.addStatement(new ConstructorStatement(
                throwableTest,
                new GenericConstructor(throwablePrivateCtor, PrivateCtorFixture.class),
                Collections.singletonList(flag)));
        throwableTest.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                "a0", Throwable.class.getCanonicalName(), "direct private throwable", null));

        TestCodeVisitor throwableVisitor = renderVisitor(throwableTest, null);
        assertTrue(throwableVisitor.getCode().contains("} catch (InvocationTargetException e) {"),
                throwableVisitor.getCode());
        Class<?> throwableProbe = compileProbe(throwableVisitor);

        PrivateCtorFixture.mode = CtorMode.THROW_DIRECT_THROWABLE;
        assertNull(runProbe(throwableProbe));

        PrivateCtorFixture.mode = CtorMode.RETURN_NORMALLY;
        Throwable normalReturn = runProbe(throwableProbe);
        assertInstanceOf(AssertionError.class, normalReturn);
        assertTrue(normalReturn.getMessage().contains("Expecting exception: Throwable"),
                String.valueOf(normalReturn.getMessage()));
    }

    @Test
    void nestedException_resolvesInValidatorAndCompilesExecutesInRenderer() throws Exception {
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = computeTest(1);
        String nestedCanonical = DeepNestedExceptionOuter.Middle.DeepNestedException.class.getCanonicalName();
        LlmPostProcessingResponse nestedResponse = singleExceptionResponse("s2", nestedCanonical, "deep boom");

        PostProcessingAssertionValidator matchingValidator = new PostProcessingAssertionValidator(
                t -> throwingAt(t, 2, new DeepNestedExceptionOuter.Middle.DeepNestedException("deep boom")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan passPlan = matchingValidator.validate(
                nestedResponse, test,
                throwingAt(test, 2, new DeepNestedExceptionOuter.Middle.DeepNestedException("deep boom")),
                null, null, options);
        assertTrue(passPlan.getDiagnostics().isEmpty(), String.valueOf(passPlan.getDiagnostics()));
        assertEquals("PASS", passPlan.getCutExecutionOutcome("a0"));

        PostProcessingAssertionValidator wrongValidator = new PostProcessingAssertionValidator(
                t -> throwingAt(t, 2, new IllegalArgumentException("other")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan failPlan = wrongValidator.validate(
                nestedResponse, test, throwingAt(test, 2, new IllegalArgumentException("other")),
                null, null, options);
        assertTrue(failPlan.getDiagnostics().isEmpty(), String.valueOf(failPlan.getDiagnostics()));
        assertEquals("FAIL", failPlan.getCutExecutionOutcome("a0"));

        test.getStatement(2).addAssertion(new ExpectedExceptionAssertion("a0", nestedCanonical, "deep boom", null));
        TestCodeVisitor visitor = renderVisitor(test, null);
        assertTrue(visitor.getCode().contains("DeepNestedException"), visitor.getCode());
        Class<?> probe = compileProbe(visitor);

        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_THROW_DEEP_NESTED;
        assertNull(runProbe(probe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_WRONG_TYPE;
        assertInstanceOf(NullPointerException.class, runProbe(probe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_NORMAL;
        assertInstanceOf(AssertionError.class, runProbe(probe));
    }

    @Test
    void wrapRendering_staticVoidUnusedReturnCatchVarCollisionAndEscapedMessageCompileAndExecute() throws Exception {
        DefaultTestCase staticVoidTest = new DefaultTestCase();
        VariableReference staticArg = staticVoidTest.addStatement(new IntPrimitiveStatement(staticVoidTest, -1));
        staticVoidTest.addStatement(new MethodStatement(
                staticVoidTest,
                new GenericMethod(RuntimeOracleFixture.class.getMethod("staticTrigger", int.class),
                        RuntimeOracleFixture.class),
                null,
                Collections.singletonList(staticArg)));
        staticVoidTest.getStatement(1).addAssertion(new ExpectedExceptionAssertion(
                "a0", IllegalArgumentException.class.getCanonicalName(), "static boom", null));

        Class<?> staticVoidProbe = compileProbe(renderVisitor(staticVoidTest, null));
        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_THROW_IAE;
        assertNull(runProbe(staticVoidProbe));

        RuntimeOracleFixture.mode = BehaviorMode.MUTANT_NORMAL;
        assertInstanceOf(AssertionError.class, runProbe(staticVoidProbe));

        DefaultTestCase collisionTest = computeTest(-1);
        TestPresentationMetadata.getOrCreate(collisionTest).putVariableName(0, "e");
        TestPresentationMetadata.getOrCreate(collisionTest).putVariableName(1, "e1");
        collisionTest.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                "a0", IllegalArgumentException.class.getCanonicalName(), "must be positive", null));
        TestCodeVisitor collisionVisitor = renderVisitor(collisionTest, null);
        String collisionCode = collisionVisitor.getCode();
        assertTrue(collisionCode.contains("} catch (IllegalArgumentException e2) {"), collisionCode);
        assertFalse(collisionCode.contains("= 0;"), collisionCode);
        Class<?> collisionProbe = compileProbe(collisionVisitor);
        RuntimeOracleFixture.mode = BehaviorMode.ORIGINAL_THROW_IAE;
        assertNull(runProbe(collisionProbe));

        DefaultTestCase specialMsgTest = new DefaultTestCase();
        VariableReference arg = specialMsgTest.addStatement(new IntPrimitiveStatement(specialMsgTest, 1));
        VariableReference fixture = specialMsgTest.addStatement(new ConstructorStatement(
                specialMsgTest,
                new GenericConstructor(RuntimeOracleFixture.class.getConstructor(), RuntimeOracleFixture.class),
                Collections.emptyList()));
        specialMsgTest.addStatement(new MethodStatement(
                specialMsgTest,
                new GenericMethod(RuntimeOracleFixture.class.getMethod("computeSpecialMessage", int.class),
                        RuntimeOracleFixture.class),
                fixture,
                Collections.singletonList(arg)));
        specialMsgTest.getStatement(2).addAssertion(new ExpectedExceptionAssertion(
                "a0", IllegalArgumentException.class.getCanonicalName(),
                "bad \"quote\" \\ slash\nline", null));

        Class<?> specialMsgProbe = compileProbe(renderVisitor(specialMsgTest, null));
        assertNull(runProbe(specialMsgProbe));
    }

    @Test
    void unwrapRendering_explicitSuppressOverrideDecouplesVisitorFromGlobalProperties() throws Exception {
        DefaultTestCase test = computeTest(1);
        ExecutionResult throwing = new ExecutionResult(test);
        throwing.reportNewThrownException(2, new NullPointerException("observed crash"));

        Properties.ORACLE_MODE = Properties.OracleMode.REGRESSION;
        Properties.EXCEPTION_ORACLE_ENABLED = false;
        TestCodeVisitor suppressedInRegression = new TestCodeVisitor();
        suppressedInRegression.setSuppressAutomaticExceptionWrapping(true);
        suppressedInRegression.setExceptions(throwing.getCopyOfExceptionMapping());
        test.accept(suppressedInRegression);
        assertFalse(suppressedInRegression.getCode().contains("try {"), suppressedInRegression.getCode());
        assertFalse(suppressedInRegression.getCode().contains("NullPointerException"),
                suppressedInRegression.getCode());

        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        TestCodeVisitor restoredInIntended = new TestCodeVisitor();
        restoredInIntended.setSuppressAutomaticExceptionWrapping(false);
        restoredInIntended.setExceptions(throwing.getCopyOfExceptionMapping());
        test.accept(restoredInIntended);
        assertTrue(restoredInIntended.getCode().contains("catch(NullPointerException"),
                restoredInIntended.getCode());
    }

    @Test
    void testSuiteWriter_mixedSuiteCompilesAcrossJUnit3JUnit4AndJUnit5(@TempDir Path tempDir) throws Exception {
        for (Properties.OutputFormat format : new Properties.OutputFormat[]{
                Properties.OutputFormat.JUNIT3,
                Properties.OutputFormat.JUNIT4,
                Properties.OutputFormat.JUNIT5}) {
            Properties.TEST_FORMAT = format;
            Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
            Properties.EXCEPTION_ORACLE_ENABLED = true;
            Properties.TEST_SCAFFOLDING = false;
            Properties.NO_RUNTIME_DEPENDENCY = true;

            DefaultTestCase exceptionTest = computeByArgTest(-1, true);
            LlmPostProcessingReferences exRefs = LlmPostProcessingReferences.from(exceptionTest);
            PostProcessingOptions options = PostProcessingOptions.fromProperties();
            LlmPostProcessingResponse exResp = LlmPostProcessingResponseParser.parse(
                    "{\"schemaVersion\":2,\"expectedOutcome\":\"THROWS\",\"assertions\":[{"
                            + "\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                            + "\"exceptionType\":\"IllegalArgumentException\",\"expectedMessage\":\"negative\"}]}",
                    exRefs.toParseContext(options)).getResponse();
            LlmPostProcessingEditApplier.apply(exceptionTest, exRefs, exResp, true, null, options);

            DefaultTestCase extraExceptionTest = computeByArgTest(0, false);
            LlmPostProcessingReferences extraRefs = LlmPostProcessingReferences.from(extraExceptionTest);
            LlmPostProcessingResponse extraResp = LlmPostProcessingResponseParser.parse(
                    "{\"schemaVersion\":2,\"expectedOutcome\":\"NORMAL\",\"assertions\":["
                            + "{\"assertionId\":\"a0\",\"kind\":\"EQUALS\",\"expected\":\"0\",\"actual\":\"v2\"},"
                            + "{\"assertionId\":\"a1\",\"kind\":\"NOT_EQUALS\",\"expected\":\"99\",\"actual\":\"v2\"}]}",
                    extraRefs.toParseContext(options)).getResponse();
            LlmPostProcessingEditApplier.apply(extraExceptionTest, extraRefs, extraResp, true, null, options);

            DefaultTestCase normalValueTest = computeByArgTest(5, false);
            LlmPostProcessingReferences normalRefs = LlmPostProcessingReferences.from(normalValueTest);
            LlmPostProcessingResponse normalResp = LlmPostProcessingResponseParser.parse(
                    "{\"schemaVersion\":2,\"expectedOutcome\":\"NORMAL\",\"assertions\":[{"
                            + "\"assertionId\":\"a0\",\"kind\":\"EQUALS\",\"expected\":\"10\",\"actual\":\"v2\"}]}",
                    normalRefs.toParseContext(options)).getResponse();
            LlmPostProcessingEditApplier.apply(normalValueTest, normalRefs, normalResp, true, null, options);

            String suiteName = "MixedExceptionOracle_" + format.name() + "_ESTest";
            TestSuiteWriter writer = new TestSuiteWriter();
            writer.insertTest(exceptionTest);
            writer.insertTest(extraExceptionTest);
            writer.insertTest(normalValueTest);
            List<File> generated = writer.writeTestSuite(suiteName, tempDir.toString(), Collections.emptyList());
            assertFalse(generated.isEmpty(), "Expected generated file for " + format);

            String source = new String(Files.readAllBytes(generated.get(0).toPath()), StandardCharsets.UTF_8);
            assertTrue(source.contains("fail(\"Expecting exception: IllegalArgumentException\");"), source);
            assertTrue(source.contains("} catch (IllegalArgumentException e) {"), source);
            assertTrue(source.contains("assertEquals(0, "), source);
            assertTrue(source.contains("assertEquals(10, "), source);
            assertFalse(source.contains("IllegalStateException"), source);
            assertFalse(source.contains("trailingStep"), source);

            JavacScratchCompiler.Result compiled = JavacScratchCompiler.compile(
                    "evosuite-mixed-exception-suite-" + format.name(), suiteName, source);
            assertTrue(compiled.success,
                    "Suite failed to compile for " + format + ":\n" + source + "\n" + compiled.stderr);
        }
    }

    @Test
    void exceptionTypeResolution_resolvesFqnJavaLangNestedAbstractAndBinaryDollarNames() {
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        LlmPostProcessingResponseParser.ParseContext parseContext = exceptionParseContext(options);

        Map<String, String> expectedCanonicalByInput = new HashMap<>();
        expectedCanonicalByInput.put("java.io.IOException", IOException.class.getCanonicalName());
        expectedCanonicalByInput.put("java.lang.IllegalArgumentException",
                IllegalArgumentException.class.getCanonicalName());
        expectedCanonicalByInput.put("NullPointerException", NullPointerException.class.getCanonicalName());
        expectedCanonicalByInput.put("ArithmeticException", ArithmeticException.class.getCanonicalName());
        expectedCanonicalByInput.put("RuntimeException", RuntimeException.class.getCanonicalName());
        expectedCanonicalByInput.put("Exception", Exception.class.getCanonicalName());
        expectedCanonicalByInput.put("Error", Error.class.getCanonicalName());
        expectedCanonicalByInput.put("Throwable", Throwable.class.getCanonicalName());
        expectedCanonicalByInput.put("AssertionError", AssertionError.class.getCanonicalName());
        expectedCanonicalByInput.put("ExceptionOracleUnitTest.DeepOuter.Middle.DeepNestedException",
                DeepOuter.Middle.DeepNestedException.class.getCanonicalName());
        expectedCanonicalByInput.put(DeepOuter.Middle.DeepNestedException.class.getCanonicalName(),
                DeepOuter.Middle.DeepNestedException.class.getCanonicalName());
        expectedCanonicalByInput.put(DeepOuter.Middle.DeepNestedException.class.getName(),
                DeepOuter.Middle.DeepNestedException.class.getCanonicalName());
        expectedCanonicalByInput.put(AbstractFixtureException.class.getCanonicalName(),
                AbstractFixtureException.class.getCanonicalName());

        for (Map.Entry<String, String> entry : expectedCanonicalByInput.entrySet()) {
            LlmPostProcessingParseResult result = parseExpectException(entry.getKey(), parseContext);
            assertTrue(result.getDiagnostics().isEmpty(),
                    "Unexpected diagnostics for " + entry.getKey() + ": " + result.getDiagnostics());
            assertEquals(1, result.getResponse().getAssertions().size(), "Input: " + entry.getKey());
            assertEquals(entry.getValue(), result.getResponse().getAssertions().get(0).getExceptionType(),
                    "Canonical mismatch for " + entry.getKey());
        }
    }

    @Test
    void exceptionTypeResolution_usesOptionsTargetClassSnapshotForPackageAndVisibilityChecks() {
        Properties.TARGET_CLASS = ExceptionOracleUnitTest.class.getName();
        PostProcessingOptions samePackageOptions = PostProcessingOptions.fromProperties();

        Properties.TARGET_CLASS = "com.example.UnrelatedTarget";
        LlmPostProcessingResponseParser.ParseContext samePackageContext = exceptionParseContext(samePackageOptions);

        assertEquals(TopLevelPackageFixtureException.class.getCanonicalName(),
                parseExpectException("TopLevelPackageFixtureException", samePackageContext)
                        .getResponse().getAssertions().get(0).getExceptionType());
        assertEquals(PackageVisibleNestedException.class.getCanonicalName(),
                parseExpectException("ExceptionOracleUnitTest.PackageVisibleNestedException", samePackageContext)
                        .getResponse().getAssertions().get(0).getExceptionType());
        assertEquals(ProtectedNestedException.class.getCanonicalName(),
                parseExpectException("ExceptionOracleUnitTest.ProtectedNestedException", samePackageContext)
                        .getResponse().getAssertions().get(0).getExceptionType());
        assertEquals(PackageEnclosingHolder.PublicInsidePackageEnclosingException.class.getCanonicalName(),
                parseExpectException(
                        "ExceptionOracleUnitTest.PackageEnclosingHolder.PublicInsidePackageEnclosingException",
                        samePackageContext).getResponse().getAssertions().get(0).getExceptionType());

        PostProcessingOptions foreignPackageOptions = PostProcessingOptions.fromProperties();
        Properties.TARGET_CLASS = ExceptionOracleUnitTest.class.getName();
        LlmPostProcessingResponseParser.ParseContext foreignPackageContext =
                exceptionParseContext(foreignPackageOptions);

        String[] inaccessibleFromForeignPackage = new String[]{
                "TopLevelPackageFixtureException",
                TopLevelPackageFixtureException.class.getCanonicalName(),
                PackageVisibleNestedException.class.getCanonicalName(),
                ProtectedNestedException.class.getCanonicalName(),
                PackageEnclosingHolder.PublicInsidePackageEnclosingException.class.getCanonicalName()
        };
        for (String typeName : inaccessibleFromForeignPackage) {
            LlmPostProcessingParseResult rejected = parseExpectException(typeName, foreignPackageContext);
            assertTrue(rejected.getResponse().getAssertions().isEmpty(),
                    "Expected rejection from foreign package for " + typeName);
            assertEquals(1, countDiagnostics(rejected, LlmPostProcessingParseResult.DiagnosticCode.INVALID_FIELD),
                    "Expected INVALID_FIELD for " + typeName);
        }

        LlmPostProcessingParseResult publicAllowed = parseExpectException(
                PublicFixtureException.class.getCanonicalName(), foreignPackageContext);
        assertTrue(publicAllowed.getDiagnostics().isEmpty());
        assertEquals(PublicFixtureException.class.getCanonicalName(),
                publicAllowed.getResponse().getAssertions().get(0).getExceptionType());
    }

    @Test
    void exceptionTypeResolution_rejectsNonJavaLangSimpleNamesInterfacesPrimitivesGenericsPrivateAndForbiddenTypes() {
        LlmPostProcessingResponseParser.ParseContext parseContext =
                exceptionParseContext(PostProcessingOptions.fromProperties());

        String[] invalidRepairable = new String[]{
                "IOException",
                "NoSuchElementException",
                "java.lang.Object",
                "java.io.Serializable",
                "java.lang.String",
                "int",
                "java.lang.Exception[]",
                "java.lang.Exception<String>",
                "   ",
                "assertThrows(IllegalArgumentException.class)",
                PrivateNestedException.class.getCanonicalName(),
                PrivateNestedException.class.getName()
        };
        for (String badType : invalidRepairable) {
            LlmPostProcessingParseResult result = parseExpectException(badType, parseContext);
            assertTrue(result.getResponse().getAssertions().isEmpty(), "Expected rejection for " + badType);
            assertEquals(1, countDiagnostics(result, LlmPostProcessingParseResult.DiagnosticCode.INVALID_FIELD),
                    "Expected INVALID_FIELD for " + badType);
            assertEquals(LlmPostProcessingParseResult.Repairability.REPAIRABLE,
                    result.getDiagnostics().get(0).getRepairability(),
                    "Expected REPAIRABLE for " + badType);
        }

        String[] forbiddenInternal = new String[]{
                "sun.misc.CEFormatException",
                "com.sun.proxy.ProxyException",
                "jdk.internal.misc.Unsafe",
                "jdk.javadoc.internal.FakeException"
        };
        for (String forbidden : forbiddenInternal) {
            LlmPostProcessingParseResult result = parseExpectException(forbidden, parseContext);
            assertTrue(result.getResponse().getAssertions().isEmpty(), "Expected rejection for " + forbidden);
            assertEquals(LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY,
                    result.getDiagnostics().get(0).getReason(), "Expected SAFETY_POLICY for " + forbidden);
            assertEquals(LlmPostProcessingParseResult.Repairability.NON_REPAIRABLE,
                    result.getDiagnostics().get(0).getRepairability(), "Expected NON_REPAIRABLE for " + forbidden);
        }

        LlmPostProcessingParseResult unexportedComSun = parseExpectException(
                "com.sun.org.apache.xerces.internal.xni.XNIException", parseContext);
        assertTrue(unexportedComSun.getResponse().getAssertions().isEmpty());
        assertEquals(1, countDiagnostics(unexportedComSun, LlmPostProcessingParseResult.DiagnosticCode.INVALID_FIELD));

        assertFalse(ExecutableSnippetEngine.isForbiddenSourceFqn("com.example.sun.DomainException"));
        assertFalse(ExecutableSnippetEngine.isForbiddenSourceFqn("com.example.jdk.internal.DomainException"));
    }

    @Test
    void validatorExceptionTypeResolution_matchesSubtypesMockedJdkNormalizesHashesAndRejectsBypassedInvalidProposals()
            throws Exception {
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = computeTest(-1);

        LlmPostProcessingResponse expectIae = singleExceptionResponse("s2",
                IllegalArgumentException.class.getCanonicalName(), "bad value");
        PostProcessingAssertionValidator subtypeValidator = new PostProcessingAssertionValidator(
                t -> throwingAt(t, 2, new NumberFormatException("bad value Foo@99aabb")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan subtypePlan = subtypeValidator.validate(
                expectIae, test, throwingAt(test, 2, new NumberFormatException("bad value Foo@11cc22")),
                null, null, options);
        assertTrue(subtypePlan.getDiagnostics().isEmpty());
        assertEquals("PASS", subtypePlan.getCutExecutionOutcome("a0"));

        PostProcessingAssertionValidator supertypeValidator = new PostProcessingAssertionValidator(
                t -> throwingAt(t, 2, new RuntimeException("bad value")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan supertypePlan = supertypeValidator.validate(
                expectIae, test, throwingAt(test, 2, new RuntimeException("bad value")),
                null, null, options);
        assertTrue(supertypePlan.getDiagnostics().isEmpty());
        assertEquals(1, supertypePlan.getResponse().getAssertions().size());
        assertEquals("FAIL", supertypePlan.getCutExecutionOutcome("a0"));

        PostProcessingAssertionValidator mockedIaeValidator = new PostProcessingAssertionValidator(
                t -> throwingAt(t, 2, new MockIllegalArgumentException("bad value")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan mockedIaePlan = mockedIaeValidator.validate(
                expectIae, test, throwingAt(test, 2, new MockIllegalArgumentException("bad value")),
                null, null, options);
        assertTrue(mockedIaePlan.getDiagnostics().isEmpty());
        assertEquals("PASS", mockedIaePlan.getCutExecutionOutcome("a0"));

        LlmPostProcessingResponse expectIo = singleExceptionResponse("s2",
                IOException.class.getCanonicalName(), "disk");
        PostProcessingAssertionValidator mockedIoValidator = new PostProcessingAssertionValidator(
                t -> throwingAt(t, 2, new MockIOException("disk full")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan mockedIoPlan = mockedIoValidator.validate(
                expectIo, test, throwingAt(test, 2, new MockIOException("disk full")),
                null, null, options);
        assertTrue(mockedIoPlan.getDiagnostics().isEmpty());
        assertEquals("PASS", mockedIoPlan.getCutExecutionOutcome("a0"));

        LlmPostProcessingResponse expectNpe = singleExceptionResponse("s2",
                NullPointerException.class.getCanonicalName(), null);
        PostProcessingAssertionValidator mockedNpeValidator = new PostProcessingAssertionValidator(
                t -> throwingAt(t, 2, new MockNullPointerException("missing")),
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        ValidatedEditPlan mockedNpePlan = mockedNpeValidator.validate(
                expectNpe, test, throwingAt(test, 2, new MockNullPointerException("missing")),
                null, null, options);
        assertTrue(mockedNpePlan.getDiagnostics().isEmpty());
        assertEquals("PASS", mockedNpePlan.getCutExecutionOutcome("a0"));

        PostProcessingAssertionValidator normalValidator = new PostProcessingAssertionValidator(
                ExceptionOracleUnitTest::normalResult,
                PostProcessingAssertionValidator.defaultEvaluationRunner());
        for (LlmPostProcessingResponse bypassed : Arrays.asList(
                singleExceptionResponse("s2", PrivateNestedException.class.getCanonicalName(), null),
                singleExceptionResponse("s2", String.class.getCanonicalName(), null),
                singleExceptionResponse("s2", "sun.misc.CEFormatException", null),
                singleExceptionResponse("s0", IllegalArgumentException.class.getCanonicalName(), null))) {
            ValidatedEditPlan rejected = normalValidator.validate(
                    bypassed, test, normalResult(test), null, null, options);
            assertTrue(rejected.getResponse().getAssertions().isEmpty());
            assertEquals(1, rejected.getDiagnostics().size());
            assertEquals(LlmPostProcessingParseResult.DiagnosticCode.INVALID_FIELD,
                    rejected.getDiagnostics().get(0).getCode());
        }
    }

    @Test
    void validatorExceptionTypeResolution_matchesCrossClassLoaderExactAndSupertypeExceptions() throws Exception {
        PostProcessingOptions options = PostProcessingOptions.fromProperties();
        DefaultTestCase test = computeTest(-1);

        Set<String> childFirstNames = new HashSet<>(Arrays.asList(
                CrossLoaderBaseException.class.getName(),
                CrossLoaderSubException.class.getName()));
        ClassLoader isolatedLoader = new ChildFirstClassLoader(
                ExceptionOracleUnitTest.class.getClassLoader(), childFirstNames);
        Class<?> foreignSubClass = isolatedLoader.loadClass(CrossLoaderSubException.class.getName());
        Throwable crossLoaderThrown = (Throwable) foreignSubClass.getConstructor(String.class).newInstance("cross boom");

        assertFalse(CrossLoaderSubException.class.isInstance(crossLoaderThrown));
        assertFalse(CrossLoaderBaseException.class.isInstance(crossLoaderThrown));
        assertEquals(CrossLoaderSubException.class.getCanonicalName(),
                crossLoaderThrown.getClass().getCanonicalName());

        PostProcessingAssertionValidator validator = new PostProcessingAssertionValidator(
                t -> throwingAt(t, 2, crossLoaderThrown),
                PostProcessingAssertionValidator.defaultEvaluationRunner());

        LlmPostProcessingResponse exactResponse = singleExceptionResponse(
                "s2", CrossLoaderSubException.class.getCanonicalName(), "cross boom");
        ValidatedEditPlan exactPlan = validator.validate(
                exactResponse, test, throwingAt(test, 2, crossLoaderThrown), null, null, options);
        assertTrue(exactPlan.getDiagnostics().isEmpty(), String.valueOf(exactPlan.getDiagnostics()));
        assertEquals("PASS", exactPlan.getCutExecutionOutcome("a0"));

        LlmPostProcessingResponse superResponse = singleExceptionResponse(
                "s2", CrossLoaderBaseException.class.getCanonicalName(), "cross boom");
        ValidatedEditPlan superPlan = validator.validate(
                superResponse, test, throwingAt(test, 2, crossLoaderThrown), null, null, options);
        assertTrue(superPlan.getDiagnostics().isEmpty(), String.valueOf(superPlan.getDiagnostics()));
        assertEquals("PASS", superPlan.getCutExecutionOutcome("a0"));

        LlmPostProcessingResponse unrelatedResponse = singleExceptionResponse(
                "s2", IllegalArgumentException.class.getCanonicalName(), "cross boom");
        ValidatedEditPlan unrelatedPlan = validator.validate(
                unrelatedResponse, test, throwingAt(test, 2, crossLoaderThrown), null, null, options);
        assertTrue(unrelatedPlan.getDiagnostics().isEmpty(), String.valueOf(unrelatedPlan.getDiagnostics()));
        assertEquals("FAIL", unrelatedPlan.getCutExecutionOutcome("a0"));
    }

    @Test
    void parserInteraction_rejectsMixingValueAndExceptionAssertionsInBothOrdersAndAcrossOutcomes() {
        LlmPostProcessingResponseParser.ParseContext parseContext =
                exceptionParseContext(PostProcessingOptions.fromProperties());

        LlmPostProcessingParseResult exceptionFirstNoOutcome = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"assertions\":["
                        + "{\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                        + "\"exceptionType\":\"IllegalArgumentException\"},"
                        + "{\"assertionId\":\"a1\",\"kind\":\"EQUALS\",\"expected\":\"42\",\"actual\":\"v2\"}]}",
                parseContext);
        assertEquals(1, exceptionFirstNoOutcome.getResponse().getAssertions().size());
        assertEquals("a0", exceptionFirstNoOutcome.getResponse().getAssertions().get(0).getAssertionId());
        assertEquals(1, exceptionFirstNoOutcome.getDiagnostics().size());
        assertEquals(LlmPostProcessingParseResult.DiagnosticReason.SAFETY_POLICY,
                exceptionFirstNoOutcome.getDiagnostics().get(0).getReason());
        assertEquals(LlmPostProcessingParseResult.Repairability.NON_REPAIRABLE,
                exceptionFirstNoOutcome.getDiagnostics().get(0).getRepairability());

        LlmPostProcessingParseResult valueFirstNoOutcome = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"assertions\":["
                        + "{\"assertionId\":\"a0\",\"kind\":\"EQUALS\",\"expected\":\"42\",\"actual\":\"v2\"},"
                        + "{\"assertionId\":\"a1\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                        + "\"exceptionType\":\"IllegalArgumentException\"}]}",
                parseContext);
        assertEquals(1, valueFirstNoOutcome.getResponse().getAssertions().size());
        assertEquals("a0", valueFirstNoOutcome.getResponse().getAssertions().get(0).getAssertionId());
        assertEquals(LlmPostProcessingParseResult.Repairability.NON_REPAIRABLE,
                valueFirstNoOutcome.getDiagnostics().get(0).getRepairability());

        LlmPostProcessingParseResult throwsValueThenException = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"expectedOutcome\":\"THROWS\",\"assertions\":["
                        + "{\"assertionId\":\"a0\",\"kind\":\"EQUALS\",\"expected\":\"42\",\"actual\":\"v2\"},"
                        + "{\"assertionId\":\"a1\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                        + "\"exceptionType\":\"IllegalArgumentException\"}]}",
                parseContext);
        assertEquals(1, throwsValueThenException.getResponse().getAssertions().size());
        assertEquals("a1", throwsValueThenException.getResponse().getAssertions().get(0).getAssertionId());
        assertEquals(LlmPostProcessingParseResult.Repairability.NON_REPAIRABLE,
                throwsValueThenException.getDiagnostics().get(0).getRepairability());

        LlmPostProcessingParseResult throwsExceptionThenValue = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"expectedOutcome\":\"THROWS\",\"assertions\":["
                        + "{\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                        + "\"exceptionType\":\"IllegalArgumentException\"},"
                        + "{\"assertionId\":\"a1\",\"kind\":\"EQUALS\",\"expected\":\"42\",\"actual\":\"v2\"}]}",
                parseContext);
        assertEquals(1, throwsExceptionThenValue.getResponse().getAssertions().size());
        assertEquals("a0", throwsExceptionThenValue.getResponse().getAssertions().get(0).getAssertionId());
        assertEquals(LlmPostProcessingParseResult.Repairability.NON_REPAIRABLE,
                throwsExceptionThenValue.getDiagnostics().get(0).getRepairability());

        LlmPostProcessingParseResult normalWithMiddleException = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"expectedOutcome\":\"NORMAL\",\"assertions\":["
                        + "{\"assertionId\":\"a0\",\"kind\":\"EQUALS\",\"expected\":\"42\",\"actual\":\"v2\"},"
                        + "{\"assertionId\":\"a1\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                        + "\"exceptionType\":\"IllegalArgumentException\"},"
                        + "{\"assertionId\":\"a2\",\"kind\":\"NOT_EQUALS\",\"expected\":\"0\",\"actual\":\"v2\"}]}",
                parseContext);
        assertEquals(2, normalWithMiddleException.getResponse().getAssertions().size());
        assertEquals("a0", normalWithMiddleException.getResponse().getAssertions().get(0).getAssertionId());
        assertEquals("a2", normalWithMiddleException.getResponse().getAssertions().get(1).getAssertionId());
        assertEquals(1, normalWithMiddleException.getDiagnostics().size());
        assertEquals(LlmPostProcessingParseResult.Repairability.NON_REPAIRABLE,
                normalWithMiddleException.getDiagnostics().get(0).getRepairability());

        LlmPostProcessingParseResult unknownWithException = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"expectedOutcome\":\"UNKNOWN\",\"assertions\":[{"
                        + "\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                        + "\"exceptionType\":\"IllegalArgumentException\"}]}",
                parseContext);
        assertTrue(unknownWithException.getResponse().getAssertions().isEmpty());
        assertEquals(LlmPostProcessingParseResult.Repairability.NON_REPAIRABLE,
                unknownWithException.getDiagnostics().get(0).getRepairability());
    }

    @Test
    void editApplierInteraction_enforcesNoMixingChopsTrailingValueAssertionsAndPreservesExtraExceptionValueAssertions()
            throws Exception {
        PostProcessingOptions options = PostProcessingOptions.fromProperties();

        DefaultTestCase chopTrailingTest = computeWithTrailingTest(-1);
        PrimitiveAssertion trailingExisting = new PrimitiveAssertion();
        trailingExisting.setSource(chopTrailingTest.getStatement(3).getReturnValue());
        trailingExisting.setValue(0);
        chopTrailingTest.getStatement(3).addAssertion(trailingExisting);

        LlmPostProcessingReferences chopTrailingRefs = LlmPostProcessingReferences.from(chopTrailingTest);
        LlmPostProcessingResponse singleExResp = new LlmPostProcessingResponse();
        singleExResp.setExpectedOutcome("THROWS");
        singleExResp.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                "a0", "s2", IllegalArgumentException.class.getCanonicalName(), "negative", null, "INTENDED"));

        LlmPostProcessingEditApplier.ApplyResult chopResult = LlmPostProcessingEditApplier.apply(
                chopTrailingTest, chopTrailingRefs, singleExResp, true, null, options);
        assertEquals(1, chopResult.getAssertionsApplied());
        assertEquals(3, chopTrailingTest.size());
        assertEquals(1, chopTrailingTest.getAssertions().size());
        assertInstanceOf(ExpectedExceptionAssertion.class, chopTrailingTest.getAssertions().get(0));

        DefaultTestCase mixedValidTest = computeWithTrailingTest(-1);
        LlmPostProcessingReferences mixedValidRefs = LlmPostProcessingReferences.from(mixedValidTest);
        LlmPostProcessingResponse mixedValidResp = new LlmPostProcessingResponse();
        mixedValidResp.setExpectedOutcome("THROWS");
        mixedValidResp.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                "a0", "s2", IllegalArgumentException.class.getCanonicalName(), "negative", null, "INTENDED"));
        mixedValidResp.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a1", LlmPostProcessingResponse.AssertionKind.EQUALS, "0", "v3", null, null, "INTENDED", null));

        LlmPostProcessingEditApplier.ApplyResult mixedValidResult = LlmPostProcessingEditApplier.apply(
                mixedValidTest, mixedValidRefs, mixedValidResp, true, null, options);
        assertEquals(0, mixedValidResult.getAssertionsApplied());
        assertEquals(4, mixedValidTest.size());
        assertFalse(mixedValidTest.hasAssertions());

        DefaultTestCase mixedInvalidExTest = computeWithTrailingTest(-1);
        LlmPostProcessingReferences mixedInvalidRefs = LlmPostProcessingReferences.from(mixedInvalidExTest);
        LlmPostProcessingResponse mixedInvalidResp = new LlmPostProcessingResponse();
        mixedInvalidResp.setExpectedOutcome("THROWS");
        mixedInvalidResp.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                "   ", "s2", IllegalArgumentException.class.getCanonicalName(), null, null, "INTENDED"));
        mixedInvalidResp.addAssertion(new LlmPostProcessingResponse.AssertionProposal(
                "a1", LlmPostProcessingResponse.AssertionKind.EQUALS, "0", "v3", null, null, "INTENDED", null));

        LlmPostProcessingEditApplier.ApplyResult mixedInvalidResult = LlmPostProcessingEditApplier.apply(
                mixedInvalidExTest, mixedInvalidRefs, mixedInvalidResp, true, null, options);
        assertEquals(0, mixedInvalidResult.getAssertionsApplied());
        assertEquals(4, mixedInvalidExTest.size());
        assertFalse(mixedInvalidExTest.hasAssertions());

        DefaultTestCase extraExTest = computeWithTrailingTest(0);
        ExecutionResult extraThrow = throwingAt(extraExTest, 2, new IllegalStateException("extra bug"));
        LlmPostProcessingReferences extraRefs = LlmPostProcessingReferences.from(extraExTest);
        LlmPostProcessingResponse extraResp = LlmPostProcessingResponseParser.parse(
                "{\"schemaVersion\":2,\"expectedOutcome\":\"NORMAL\",\"assertions\":["
                        + "{\"assertionId\":\"a0\",\"kind\":\"EQUALS\",\"expected\":\"10\",\"actual\":\"v3\"},"
                        + "{\"assertionId\":\"a1\",\"kind\":\"NOT_EQUALS\",\"expected\":\"0\",\"actual\":\"v3\"}]}",
                extraRefs.toParseContext(options)).getResponse();

        LlmPostProcessingEditApplier.ApplyResult extraApplied = LlmPostProcessingEditApplier.apply(
                extraExTest, extraRefs, extraResp, true, extraThrow, options);
        assertEquals(2, extraApplied.getAssertionsApplied());
        assertEquals(4, extraExTest.size());
        assertEquals(2, extraExTest.getStatement(3).getAssertions().size());

        TestCodeVisitor visitor = renderVisitor(extraExTest, extraThrow);
        String code = visitor.getCode();
        assertFalse(code.contains("try {"), code);
        assertTrue(code.contains("assertEquals(10, "), code);
        assertTrue(code.contains("assertNotEquals(0, "), code);
    }

    @Test
    void repairAndProcessorInteraction_enforcesNoMixingAcrossRepairLoopsAndRepairsValidSameKindProposals(
            @TempDir Path traceDir) throws Exception {
        Properties.LLM_POSTPROCESSING_ENABLED = true;
        Properties.LLM_PROVIDER = Properties.LlmProvider.OPENAI;
        Properties.ORACLE_MODE = Properties.OracleMode.INTENDED;
        Properties.EXCEPTION_ORACLE_ENABLED = true;
        Properties.INCLUDE_RUNTIME_EVIDENCE = false;
        Properties.TARGET_CLASS = RuntimeOracleFixture.class.getName();
        Properties.CLASS_PREFIX = ExceptionOracleUnitTest.class.getPackage().getName();
        Properties.LLM_POSTPROCESSING_ASSERTION_REPAIR_ATTEMPTS = 1;
        Properties.LLM_POSTPROCESSING_REPAIR_POLICY = Properties.LlmPostProcessingRepairPolicy.TARGETED_ONE;
        Properties.LLM_POSTPROCESSING_ASSERTION_FALLBACK = Properties.LlmPostProcessingAssertionFallback.NONE;
        Properties.LLM_POSTPROCESSING_SCOPE = Properties.LlmPostProcessingScope.ALL_TESTS;
        Properties.LLM_POSTPROCESSING_MAX_TESTS = 0;
        Properties.LLM_POSTPROCESSING_MAX_CALLS = 0;
        Properties.LLM_POSTPROCESSING_TIMEOUT = 0;

        DefaultTestCase normalRepairCannotMorph = computeTest(5);
        QueueModel normalMorphModel = new QueueModel();
        normalMorphModel.enqueue("{\"schemaVersion\":2,\"expectedOutcome\":\"NORMAL\",\"assertions\":["
                + "{\"assertionId\":\"a0\",\"kind\":\"EQUALS\",\"expected\":\"42\",\"actual\":\"v2\"},"
                + "{\"assertionId\":\"a1\",\"kind\":\"EQUALS\",\"expected\":\"\\\"notInt\\\"\",\"actual\":\"v2\"}]}");
        normalMorphModel.enqueue("[{\"assertionId\":\"a1\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                + "\"exceptionType\":\"IllegalArgumentException\"}]");
        runSingleTestPostProcessing(normalRepairCannotMorph, normalResultWithInt(normalRepairCannotMorph, 42),
                t -> normalResultWithInt(t, 42), normalMorphModel, traceDir.resolve("case1"));
        assertEquals(2, normalMorphModel.messages.size());
        assertEquals(1, normalRepairCannotMorph.getAssertions().size());
        assertInstanceOf(TemplateCodeAssertion.class, normalRepairCannotMorph.getAssertions().get(0));

        DefaultTestCase throwsRepairsTypo = computeTest(-1);
        QueueModel throwsRepairOkModel = new QueueModel();
        throwsRepairOkModel.enqueue("{\"schemaVersion\":2,\"expectedOutcome\":\"THROWS\",\"assertions\":[{"
                + "\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                + "\"exceptionType\":\"IllegalArgException\"}]}");
        throwsRepairOkModel.enqueue("[{\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                + "\"exceptionType\":\"IllegalArgumentException\"}]");
        runSingleTestPostProcessing(throwsRepairsTypo, normalResultWithInt(throwsRepairsTypo, 0),
                t -> normalResultWithInt(t, 0), throwsRepairOkModel, traceDir.resolve("case2"));
        assertEquals(2, throwsRepairOkModel.messages.size());
        assertEquals(1, throwsRepairsTypo.getAssertions().size());
        assertInstanceOf(ExpectedExceptionAssertion.class, throwsRepairsTypo.getAssertions().get(0));

        DefaultTestCase throwsRepairCannotSwitchToValue = computeTest(-1);
        QueueModel throwsRepairValueModel = new QueueModel();
        throwsRepairValueModel.enqueue("{\"schemaVersion\":2,\"expectedOutcome\":\"THROWS\",\"assertions\":[{"
                + "\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                + "\"exceptionType\":\"IllegalArgException\"}]}");
        throwsRepairValueModel.enqueue("[{\"assertionId\":\"a0\",\"kind\":\"EQUALS\","
                + "\"expected\":\"42\",\"actual\":\"v2\"}]");
        runSingleTestPostProcessing(throwsRepairCannotSwitchToValue,
                normalResultWithInt(throwsRepairCannotSwitchToValue, 42),
                t -> normalResultWithInt(t, 42), throwsRepairValueModel, traceDir.resolve("case3"));
        assertEquals(2, throwsRepairValueModel.messages.size());
        assertTrue(throwsRepairCannotSwitchToValue.getAssertions().isEmpty());

        DefaultTestCase throwsAlreadyAcceptedSkipsRepair = computeTest(-1);
        QueueModel throwsSkipRepairModel = new QueueModel();
        throwsSkipRepairModel.enqueue("{\"schemaVersion\":2,\"expectedOutcome\":\"THROWS\",\"assertions\":["
                + "{\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\",\"statementId\":\"s2\","
                + "\"exceptionType\":\"IllegalArgumentException\"},"
                + "{\"assertionId\":\"a1\",\"kind\":\"EQUALS\",\"expected\":\"42\",\"actual\":\"v2\"}]}");
        runSingleTestPostProcessing(throwsAlreadyAcceptedSkipsRepair,
                normalResultWithInt(throwsAlreadyAcceptedSkipsRepair, 42),
                t -> normalResultWithInt(t, 42), throwsSkipRepairModel, traceDir.resolve("case4"));
        assertEquals(1, throwsSkipRepairModel.messages.size());
        assertEquals(1, throwsAlreadyAcceptedSkipsRepair.getAssertions().size());
        assertInstanceOf(ExpectedExceptionAssertion.class, throwsAlreadyAcceptedSkipsRepair.getAssertions().get(0));

        DefaultTestCase extraExRepairsSecondValue = computeWithTrailingTest(0);
        QueueModel extraExRepairModel = new QueueModel();
        extraExRepairModel.enqueue("{\"schemaVersion\":2,\"expectedOutcome\":\"NORMAL\",\"assertions\":["
                + "{\"assertionId\":\"a0\",\"kind\":\"EQUALS\",\"expected\":\"10\",\"actual\":\"v3\"},"
                + "{\"assertionId\":\"a1\",\"kind\":\"EQUALS\",\"expected\":\"\\\"badInt\\\"\",\"actual\":\"v3\"}]}");
        extraExRepairModel.enqueue("[{\"assertionId\":\"a1\",\"kind\":\"NOT_EQUALS\","
                + "\"expected\":\"0\",\"actual\":\"v3\"}]");
        Path case5TraceDir = traceDir.resolve("case5");
        runSingleTestPostProcessing(extraExRepairsSecondValue,
                throwingAt(extraExRepairsSecondValue, 2, new IllegalStateException("extra bug")),
                t -> throwingAt(t, 2, new IllegalStateException("extra bug")),
                extraExRepairModel, case5TraceDir);
        assertEquals(2, extraExRepairModel.messages.size());
        assertEquals(4, extraExRepairsSecondValue.size());
        assertEquals(2, extraExRepairsSecondValue.getAssertions().size());
        assertInstanceOf(TemplateCodeAssertion.class, extraExRepairsSecondValue.getAssertions().get(0));
        assertInstanceOf(TemplateCodeAssertion.class, extraExRepairsSecondValue.getAssertions().get(1));
        String case5Trace = new String(
                Files.readAllBytes(case5TraceDir.resolve("llm-trace.jsonl")), StandardCharsets.UTF_8);
        assertTrue(case5Trace.contains("\"cut_execution_outcome\":\"FAIL\""));
        assertFalse(case5Trace.contains("\"cut_execution_outcome\":\"PASS\""));
    }

    private static void runSingleTestPostProcessing(
            DefaultTestCase test,
            ExecutionResult initialResult,
            LlmPostProcessor.StabilityExecutionRunner stabilityRunner,
            QueueModel model,
            Path traceDir) {
        TestSuiteChromosome suite = new TestSuiteChromosome();
        TestChromosome chromosome = new TestChromosome();
        chromosome.setTestCase(test);
        chromosome.setLastExecutionResult(initialResult);
        suite.addTest(chromosome);

        LlmConfiguration configuration = new LlmConfiguration(
                Properties.LlmProvider.NONE, "mock", "", "", 0.0,
                1024, 6, 0, 1, true, traceDir, "exception-oracle-unit");
        LlmService service = new LlmService(
                model, LlmBudgetCoordinator.of(6), configuration,
                new LlmStatistics(), new LlmTraceRecorder(configuration));
        LlmPostProcessor processor = new LlmPostProcessor(
                service,
                testCase -> 0,
                testCase -> null,
                stabilityRunner,
                PostProcessingAssertionValidator.defaultEvaluationRunner(),
                null,
                null);
        LlmPostProcessingPhaseContext phaseContext = processor.createPhaseContext();
        int applied = processor.runUnifiedPostProcessing(suite, MinimizationResult.disabled(suite), phaseContext);
        processor.publishFinalAssertionReconciliation(phaseContext, suite, applied);
    }

    private static DefaultTestCase computeTest(int argValue) throws Exception {
        DefaultTestCase test = new DefaultTestCase();
        VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, argValue));
        VariableReference fixture = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(RuntimeOracleFixture.class.getConstructor(), RuntimeOracleFixture.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(RuntimeOracleFixture.class.getMethod("compute", int.class),
                        RuntimeOracleFixture.class),
                fixture,
                Collections.singletonList(arg)));
        return test;
    }

    private static DefaultTestCase computeWithTrailingTest(int argValue) throws Exception {
        DefaultTestCase test = computeTest(argValue);
        VariableReference fixture = test.getStatement(1).getReturnValue();
        VariableReference computed = test.getStatement(2).getReturnValue();
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(RuntimeOracleFixture.class.getMethod("trailingStep", int.class),
                        RuntimeOracleFixture.class),
                fixture,
                Collections.singletonList(computed)));
        return test;
    }

    private static DefaultTestCase computeByArgTest(int argValue, boolean withTrailing) throws Exception {
        DefaultTestCase test = new DefaultTestCase();
        VariableReference arg = test.addStatement(new IntPrimitiveStatement(test, argValue));
        VariableReference fixture = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(RuntimeOracleFixture.class.getConstructor(), RuntimeOracleFixture.class),
                Collections.emptyList()));
        VariableReference computed = test.addStatement(new MethodStatement(
                test,
                new GenericMethod(RuntimeOracleFixture.class.getMethod("computeByArg", int.class),
                        RuntimeOracleFixture.class),
                fixture,
                Collections.singletonList(arg)));
        if (withTrailing) {
            test.addStatement(new MethodStatement(
                    test,
                    new GenericMethod(RuntimeOracleFixture.class.getMethod("trailingStep", int.class),
                            RuntimeOracleFixture.class),
                    fixture,
                    Collections.singletonList(computed)));
        }
        return test;
    }

    private static DefaultTestCase voidMethodTest(String methodName) throws Exception {
        DefaultTestCase test = new DefaultTestCase();
        VariableReference fixture = test.addStatement(new ConstructorStatement(
                test,
                new GenericConstructor(RuntimeOracleFixture.class.getConstructor(), RuntimeOracleFixture.class),
                Collections.emptyList()));
        test.addStatement(new MethodStatement(
                test,
                new GenericMethod(RuntimeOracleFixture.class.getMethod(methodName), RuntimeOracleFixture.class),
                fixture,
                Collections.emptyList()));
        return test;
    }

    private static TestCodeVisitor renderVisitor(TestCase test, ExecutionResult executionResult) {
        TestCodeVisitor visitor = new TestCodeVisitor();
        if (executionResult != null) {
            visitor.setExceptions(executionResult.getCopyOfExceptionMapping());
        }
        test.accept(visitor);
        return visitor;
    }

    private static Class<?> compileProbe(TestCodeVisitor visitor) throws Exception {
        String className = "ExceptionOracleProbe_" + PROBE_COUNTER.incrementAndGet();
        String pkg = ExceptionOracleUnitTest.class.getPackage().getName();
        StringBuilder source = new StringBuilder();
        source.append("package ").append(pkg).append(";\n");
        source.append("import static org.junit.jupiter.api.Assertions.*;\n");
        Set<String> seenImports = new LinkedHashSet<>();
        for (Class<?> imported : visitor.getImports()) {
            String canonical = imported.getCanonicalName();
            if (canonical != null && seenImports.add(canonical)) {
                source.append("import ").append(canonical).append(";\n");
            }
        }
        source.append("public class ").append(className).append(" {\n");
        source.append("    public static void run() throws Throwable {\n");
        for (String line : visitor.getCode().split("\\R")) {
            source.append("        ").append(line).append("\n");
        }
        source.append("    }\n");
        source.append("}\n");

        return InMemoryProbeCompiler.compileAndLoad(pkg + "." + className, className, source.toString());
    }

    private static Throwable runProbe(Class<?> probeClass) throws Exception {
        Method run = probeClass.getMethod("run");
        try {
            run.invoke(null);
            return null;
        } catch (InvocationTargetException e) {
            return e.getTargetException();
        }
    }

    private static LlmPostProcessingResponseParser.ParseContext exceptionParseContext(PostProcessingOptions options) {
        Map<String, String> variableTypes = new HashMap<>();
        variableTypes.put("v0", "int");
        variableTypes.put("v1", RuntimeOracleFixture.class.getName());
        variableTypes.put("v2", "int");
        return LlmPostProcessingResponseParser.context(
                new HashSet<>(Arrays.asList("s0", "s1", "s2")),
                new HashSet<>(Arrays.asList("s1", "s2")),
                new HashSet<>(Arrays.asList("v0", "v1", "v2")),
                Collections.<LlmPostProcessingResponseParser.CallableMethod>emptySet(),
                Collections.<String>emptySet(),
                Collections.<String>emptySet(),
                variableTypes,
                Collections.<String, LlmPostProcessingResponseParser.SelectableCandidate>emptyMap(),
                options);
    }

    private static LlmPostProcessingParseResult parseExpectException(
            String exceptionType,
            LlmPostProcessingResponseParser.ParseContext parseContext) {
        String json = "{"
                + "\"schemaVersion\":2,"
                + "\"expectedOutcome\":\"THROWS\","
                + "\"assertions\":[{"
                + "\"assertionId\":\"a0\","
                + "\"kind\":\"EXPECT_EXCEPTION\","
                + "\"statementId\":\"s2\","
                + "\"exceptionType\":\"" + exceptionType + "\""
                + "}]}";
        return LlmPostProcessingResponseParser.parse(json, parseContext);
    }

    private static LlmPostProcessingResponse singleExceptionResponse(String statementId,
                                                                     String exceptionType,
                                                                     String expectedMessage) {
        LlmPostProcessingResponse response = new LlmPostProcessingResponse();
        response.setExpectedOutcome("THROWS");
        response.addAssertion(LlmPostProcessingResponse.AssertionProposal.expectException(
                "a0", statementId, exceptionType, expectedMessage, null, "INTENDED"));
        return response;
    }

    private static ExecutionResult normalResult(TestCase test) {
        ExecutionResult result = new ExecutionResult(test);
        result.setFinalScope(new Scope());
        return result;
    }

    private static ExecutionResult normalResultWithInt(TestCase test, int value) {
        ExecutionResult result = new ExecutionResult(test);
        Scope scope = new Scope();
        if (test.size() > 0) {
            scope.setObject(test.getStatement(0).getReturnValue(), value);
        }
        if (test.size() > 2) {
            scope.setObject(test.getStatement(2).getReturnValue(), value);
        }
        result.setFinalScope(scope);
        return result;
    }

    private static ExecutionResult throwingAt(TestCase test, int position, Throwable throwable) {
        ExecutionResult result = new ExecutionResult(test);
        result.setFinalScope(new Scope());
        result.reportNewThrownException(position, throwable);
        return result;
    }

    private static int countDiagnostics(LlmPostProcessingParseResult result,
                                        LlmPostProcessingParseResult.DiagnosticCode code) {
        int count = 0;
        for (LlmPostProcessingParseResult.Diagnostic diagnostic : result.getDiagnostics()) {
            if (diagnostic.getCode() == code) {
                count++;
            }
        }
        return count;
    }

    private static final class QueueModel implements LlmService.ChatLanguageModel {
        private final List<String> responses = new ArrayList<>();
        private final List<List<LlmMessage>> messages = new ArrayList<>();

        private void enqueue(String response) {
            responses.add(response);
        }

        @Override
        public LlmResponse generate(List<LlmMessage> messages, LlmFeature feature) {
            this.messages.add(messages);
            if (responses.isEmpty()) {
                throw new IllegalStateException("No queued response");
            }
            return new LlmResponse(responses.remove(0), 0, 0);
        }
    }

    private static final class InMemoryProbeCompiler {
        private static final JavaCompiler COMPILER = ToolProvider.getSystemJavaCompiler();

        private static Class<?> compileAndLoad(String fqcn, String simpleName, String source) throws Exception {
            assertNotNull(COMPILER, "System Java compiler is required");
            DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
            StringWriter extraOutput = new StringWriter();
            Map<String, ByteArrayOutputStream> compiledBytes = new HashMap<>();

            try (StandardJavaFileManager standard =
                         COMPILER.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
                String classpath = System.getProperty("java.class.path");
                List<File> entries = new ArrayList<>();
                for (String entry : classpath.split(File.pathSeparator)) {
                    if (!entry.isEmpty()) {
                        entries.add(new File(entry));
                    }
                }
                standard.setLocation(StandardLocation.CLASS_PATH, entries);
                ForwardingJavaFileManager<StandardJavaFileManager> fileManager =
                        new ForwardingJavaFileManager<StandardJavaFileManager>(standard) {
                            @Override
                            public JavaFileObject getJavaFileForOutput(Location location,
                                                                       String className,
                                                                       JavaFileObject.Kind kind,
                                                                       FileObject sibling) {
                                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                                compiledBytes.put(className, buffer);
                                return new SimpleJavaFileObject(
                                        URI.create("mem:///" + className.replace('.', '/') + kind.extension),
                                        kind) {
                                    @Override
                                    public OutputStream openOutputStream() {
                                        return buffer;
                                    }
                                };
                            }
                        };

                JavaFileObject sourceObject = new SimpleJavaFileObject(
                        URI.create("string:///probe/" + simpleName + ".java"),
                        JavaFileObject.Kind.SOURCE) {
                    @Override
                    public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                        return source;
                    }
                };

                boolean success = COMPILER.getTask(
                        extraOutput,
                        fileManager,
                        diagnostics,
                        null,
                        null,
                        Collections.singletonList(sourceObject)).call();
                if (!success) {
                    StringBuilder err = new StringBuilder(extraOutput.toString());
                    for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                        err.append(d).append('\n');
                    }
                    throw new AssertionError("Probe failed to compile:\n" + source + "\n" + err);
                }
            }

            ClassLoader loader = new ClassLoader(ExceptionOracleUnitTest.class.getClassLoader()) {
                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    ByteArrayOutputStream bytes = compiledBytes.get(name);
                    if (bytes == null) {
                        return super.findClass(name);
                    }
                    byte[] data = bytes.toByteArray();
                    return defineClass(name, data, 0, data.length);
                }
            };
            return loader.loadClass(fqcn);
        }
    }

    private static final class ChildFirstClassLoader extends ClassLoader {
        private final Set<String> childFirstClasses;

        private ChildFirstClassLoader(ClassLoader parent, Set<String> childFirstClasses) {
            super(parent);
            this.childFirstClasses = childFirstClasses;
        }

        @Override
        protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!childFirstClasses.contains(name)) {
                return super.loadClass(name, resolve);
            }
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                String resource = name.replace('.', '/') + ".class";
                try (InputStream stream = getParent().getResourceAsStream(resource)) {
                    if (stream == null) {
                        throw new ClassNotFoundException(name);
                    }
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    byte[] chunk = new byte[4096];
                    int read;
                    while ((read = stream.read(chunk)) != -1) {
                        buffer.write(chunk, 0, read);
                    }
                    byte[] bytes = buffer.toByteArray();
                    loaded = defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }
}

class TopLevelPackageFixtureException extends Exception {
}
