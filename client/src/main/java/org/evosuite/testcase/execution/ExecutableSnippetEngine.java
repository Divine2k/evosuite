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
package org.evosuite.testcase.execution;

import org.evosuite.Properties;
import org.evosuite.TestGenerationContext;
import org.evosuite.junit.CompilerClasspath;
import org.evosuite.junit.GeneratedTestCompiler;
import org.evosuite.rmi.ClientServices;
import org.evosuite.runtime.GuiSupport;
import org.evosuite.runtime.RuntimeSettings;
import org.evosuite.runtime.mock.MockFramework;
import org.evosuite.runtime.sandbox.Sandbox;
import org.evosuite.statistics.RuntimeVariable;
import org.evosuite.utils.ReplaceableWorker;
import org.evosuite.utils.generic.GenericUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compiles and executes Java snippets used by fallback parser artifacts.
 */
public final class ExecutableSnippetEngine {

    private static final Logger logger = LoggerFactory.getLogger(ExecutableSnippetEngine.class);

    public static final ExecutableSnippetEngine INSTANCE = new ExecutableSnippetEngine();
    private static final Pattern THROWS_CLAUSE_PATTERN = Pattern.compile("\\bthrows\\s+([^\\{;]+)");
    private static final Pattern GENERIC_CLAUSE_PATTERN = Pattern.compile("<([^<>]+)>");
    private static final Pattern UNQUALIFIED_TYPE_NAME_PATTERN =
            Pattern.compile("(?<![A-Za-z0-9_$.])([A-Z][A-Za-z0-9_]*)\\b");
    private static final Pattern NOT_A_STATEMENT_PATTERN =
            Pattern.compile("\\.java:(\\d+):\\s+error:\\s+not a statement");
    private static final Pattern PACKAGE_NOT_VISIBLE_PATTERN =
            Pattern.compile("\\.java:(\\d+):\\s+error:\\s+package\\s+.+\\s+is not visible");
    private static final Pattern CANNOT_FIND_SYMBOL_PATTERN =
            Pattern.compile("\\.java:(\\d+):\\s+error:\\s+cannot find symbol");
    private static final Pattern CANNOT_FIND_SYMBOL_CLASS_DETAIL_PATTERN =
            Pattern.compile("(?m)^\\s*symbol:\\s+class\\s+[A-Za-z_][A-Za-z0-9_$.]*\\s*$");
    private static final Pattern STATEMENTS_OUTSIDE_METHOD_PATTERN =
            Pattern.compile("\\.java:(\\d+):\\s+error:\\s+statements\\s+not\\s+expected\\s+"
                    + "outside\\s+of\\s+methods\\s+and\\s+initializers");
    private static final Pattern ABSTRACT_INSTANTIATION_PATTERN =
            Pattern.compile("\\.java:(\\d+):\\s+error:\\s+.*is abstract; cannot be instantiated");
    private static final Pattern PROTECTED_ACCESS_PATTERN =
            Pattern.compile("\\.java:(\\d+):\\s+error:\\s+.*has protected access in .*");
    private static final Pattern CTOR_CANNOT_APPLY_PATTERN =
            Pattern.compile("\\.java:(\\d+):\\s+error:\\s+constructor .* cannot be applied to given types;");
    private static final Pattern NON_PUBLIC_ACCESS_PATTERN =
            Pattern.compile("\\.java:(\\d+):\\s+error:\\s+.* is not public in .*; cannot be "
                    + "accessed from outside package");
    private static final Pattern INCOMPATIBLE_TYPES_PATTERN =
            Pattern.compile("\\.java:(\\d+):\\s+error:\\s+incompatible types:.*");
    /**
     * Matches references to internal-access-only JDK FQNs that javac would reject
     * from application code (module export restrictions / dynamically generated
     * classes). Limited to {@code sun.*}, {@code jdk.internal.*},
     * {@code jdk.javadoc.internal.*}, and {@code com.sun.proxy.*}: {@code com.sun.*} contains public, stable APIs
     * (e.g. {@code com.sun.net.httpserver}) that can legitimately appear in SUT
     * code, so a blanket {@code com.sun.*} filter would drop valid references.
     */
    private static final Pattern FORBIDDEN_FQN_IN_SOURCE_PATTERN =
            Pattern.compile("(?<![A-Za-z0-9_$.])(?:sun\\.|jdk\\.internal\\.|jdk\\.javadoc\\.internal\\."
                    + "|com\\.sun\\.proxy\\.)[A-Za-z0-9_$.]+");
    /**
     * Blocks direct security-manager mutation in LLM fallback snippets.
     * Security manager state is controlled by EvoSuite runtime/sandbox setup,
     * and snippet-level mutation can create generation vs rerun mismatches.
     */
    private static final Pattern FORBIDDEN_SECURITY_MANAGER_MUTATION_PATTERN =
            Pattern.compile("\\b(?:java\\.lang\\.)?System\\s*\\.\\s*setSecurityManager\\s*\\(");
    /**
     * Blocks construction of heavyweight top-level AWT/Swing windows in snippet
     * fallback code. In headless and/or mocked GUI environments these can still
     * trigger peer/X11 initialization paths (eg {@code XWindow.initIDs()},
     * {@code XFramePeer}) and create generation-time seeding failures.
     */
    private static final Pattern FORBIDDEN_HEAVY_GUI_CONSTRUCTION_PATTERN =
            Pattern.compile("\\bnew\\s+(?:(?:java\\.awt\\.)?(?:Window|Frame|Dialog|FileDialog)|"
                    + "(?:javax\\.swing\\.)?(?:JFrame|JDialog|JWindow))\\s*\\(");
    private static final Pattern HEAVY_GUI_NEW_EXPRESSION_PATTERN =
            Pattern.compile("\\bnew\\s+((?:java\\.awt\\.)?(?:Window|Frame|Dialog|FileDialog)|"
                    + "(?:javax\\.swing\\.)?(?:JFrame|JDialog|JWindow))\\s*\\(");
    private static final Pattern VFS_IO_NEW_EXPRESSION_PATTERN =
            Pattern.compile("\\bnew\\s+((?:java\\.io\\.)?(?:File|RandomAccessFile|FileInputStream|"
                    + "FileOutputStream|FileReader|FileWriter|PrintStream|PrintWriter))\\s*\\(");
    private static final Pattern VFS_IO_STATIC_CALL_OWNER_PATTERN =
            Pattern.compile("\\b((?:java\\.io\\.)?File|(?:java\\.nio\\.file\\.)?(?:Files|Paths|FileSystems))\\s*\\.");

    /** Source patterns whose first group is a simple class name the snippet refers to. */
    private static final List<Pattern> SNIPPET_TYPE_REFERENCE_PATTERNS = Arrays.asList(
            Pattern.compile("\\b([A-Z][A-Za-z0-9_]*)\\s*\\."),
            Pattern.compile("\\b([A-Z][A-Za-z0-9_]*)\\s*\\.class\\b"),
            Pattern.compile("\\(\\s*([A-Z][A-Za-z0-9_]*)\\s*\\)"),
            Pattern.compile("\\binstanceof\\s+([A-Z][A-Za-z0-9_]*)\\b"),
            Pattern.compile("\\bnew\\s+([A-Z][A-Za-z0-9_]*)\\s*(?:<[^>]*>)?\\s*\\("),
            Pattern.compile("\\b(?:public|protected|private)\\s+"
                    + "(?:static\\s+|final\\s+|abstract\\s+|synchronized\\s+)*"
                    + "([A-Z][A-Za-z0-9_]*)\\s*(?:<[^\\n\\r{};=]*>)?\\s+"
                    + "[A-Za-z_$][A-Za-z0-9_$]*\\s*\\("),
            Pattern.compile("\\b([A-Z][A-Za-z0-9_]*)\\s*(?:<[^;{}()=]*>)?\\s*(?:\\[\\s*\\])*\\s+"
                    + "[A-Za-z_$][A-Za-z0-9_$]*\\s*(?==|;|,|\\))"));

    private static final class Binding {
        private final Type type;
        private final Object value;

        private Binding(Type type, Object value) {
            this.type = type;
            this.value = value;
        }
    }

    public static final class StatementResult {
        private final Object returnValue;
        private final Map<String, Object> updatedValues;
        private final boolean cannotFindSymbolSanitizationApplied;

        private StatementResult(Object returnValue,
                                Map<String, Object> updatedValues,
                                boolean cannotFindSymbolSanitizationApplied) {
            this.returnValue = returnValue;
            this.updatedValues = updatedValues;
            this.cannotFindSymbolSanitizationApplied = cannotFindSymbolSanitizationApplied;
        }

        public Object getReturnValue() {
            return returnValue;
        }

        public Map<String, Object> getUpdatedValues() {
            return updatedValues;
        }

        public boolean isCannotFindSymbolSanitizationApplied() {
            return cannotFindSymbolSanitizationApplied;
        }
    }

    private static final class CompiledSnippet {
        private final Method method;
        private final boolean cannotFindSymbolSanitizationApplied;

        private CompiledSnippet(Method method, boolean cannotFindSymbolSanitizationApplied) {
            this.method = method;
            this.cannotFindSymbolSanitizationApplied = cannotFindSymbolSanitizationApplied;
        }
    }

    private static final class SourceSanitizationOutcome {
        private final String sanitizedSource;
        private final boolean cannotFindSymbolSanitizationApplied;

        private SourceSanitizationOutcome(String sanitizedSource,
                                          boolean cannotFindSymbolSanitizationApplied) {
            this.sanitizedSource = sanitizedSource;
            this.cannotFindSymbolSanitizationApplied = cannotFindSymbolSanitizationApplied;
        }
    }

    /**
     * Thrown when a snippet cannot be compiled. The failure is either a compiler diagnostic about
     * the snippet source, or an infrastructure problem (no compiler, I/O, interruption) that no
     * change to the snippet can fix; {@link #isInfrastructureFailure()} tells them apart. A
     * compiler diagnostic failure carries the compiler output in {@link #getCompilerDiagnostics()}.
     */
    public static final class SnippetCompilationException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final boolean infrastructureFailure;
        private final String compilerDiagnostics;

        /**
         * The compiler rejected the snippet; {@code compilerDiagnostics} is its output, possibly empty.
         */
        public SnippetCompilationException(String message, String compilerDiagnostics) {
            super(message);
            this.infrastructureFailure = false;
            this.compilerDiagnostics = compilerDiagnostics;
        }

        private SnippetCompilationException(String message, Throwable cause) {
            super(message, cause);
            this.infrastructureFailure = true;
            this.compilerDiagnostics = null;
        }

        private SnippetCompilationException(String message, boolean infrastructureFailure) {
            super(message);
            this.infrastructureFailure = infrastructureFailure;
            this.compilerDiagnostics = null;
        }

        public boolean isInfrastructureFailure() {
            return infrastructureFailure;
        }

        /** The compiler output, or null when the failure did not come from compiler diagnostics. */
        public String getCompilerDiagnostics() {
            return compilerDiagnostics;
        }
    }

    /** Thrown when a compiled snippet cannot be invoked, independently of what the snippet does. */
    public static final class SnippetEngineRuntimeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private SnippetEngineRuntimeException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class AssertionCompilationTimeoutException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private AssertionCompilationTimeoutException(String message) {
            super(message);
        }
    }

    public static final class AssertionEvaluationTimeoutException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private AssertionEvaluationTimeoutException(String message) {
            super(message);
        }
    }

    /** Upper bound on the compiled snippets kept; the least recently used one is dropped first. */
    private static final int DEFAULT_MAX_CACHED_SNIPPETS = 512;

    /**
     * Compiled snippets by key. Each one strongly retains its snippet class loader and so the
     * SUT class loader it was compiled against, hence the bound: keys name a loader by identity,
     * so the entries of a loader from an earlier generation are never hit again.
     */
    private final Map<String, CompiledSnippet> cache;
    private final Path compilationDir;
    /**
     * Parent-loader-keyed cache of snippet {@link URLClassLoader}s. Keys are weak
     * so that SUT loaders from previous generations can be garbage-collected when
     * no longer referenced elsewhere; values are {@link WeakReference}s because a
     * {@code URLClassLoader} strongly retains its parent, which would otherwise
     * pin the weak key through the map.
     */
    private final Map<ClassLoader, WeakReference<URLClassLoader>> snippetClassLoaders =
            Collections.synchronizedMap(new WeakHashMap<ClassLoader, WeakReference<URLClassLoader>>());
    private final AtomicInteger compileFailures = new AtomicInteger();
    private final AtomicInteger runtimeFailures = new AtomicInteger();
    private final AtomicInteger statementExecutionFailures = new AtomicInteger();
    private final AtomicInteger assertionEvaluationFailures = new AtomicInteger();

    /**
     * Single worker used for snippet compilation.  Its thread is
     * registered as privileged with the EvoSuite sandbox so that filesystem
     * I/O (writing source files, invoking javac) is not blocked by the
     * security manager even when compilation is triggered from an
     * unprivileged test-execution thread.  A compilation that hangs is
     * abandoned and the worker replaced, so later snippets do not queue
     * behind it.
     */
    private final ReplaceableWorker compilationWorker;

    /** How long a compilation without an explicit timeout may take before it is abandoned. */
    private static final long DEFAULT_COMPILE_TIMEOUT_MS = 120_000L;

    private static final Map<String, String> HEAVY_GUI_MOCK_CONSTRUCTOR_REPLACEMENTS =
            createHeavyGuiMockConstructorReplacements();
    private static final Map<String, String> VFS_IO_MOCK_CONSTRUCTOR_REPLACEMENTS =
            createVfsIoMockConstructorReplacements();
    private static final Map<String, String> VFS_IO_MOCK_STATIC_OWNER_REPLACEMENTS =
            createVfsIoMockStaticOwnerReplacements();

    private ExecutableSnippetEngine() {
        this.compilationDir = new File(System.getProperty("java.io.tmpdir"), "evosuite-snippets").toPath();
        this.compilationWorker = newCompilationWorker();
        this.cache = newCache(DEFAULT_MAX_CACHED_SNIPPETS);
    }

    ExecutableSnippetEngine(ExecutorService compilationExecutor) {
        this(compilationExecutor, DEFAULT_MAX_CACHED_SNIPPETS);
    }

    ExecutableSnippetEngine(ExecutorService compilationExecutor, int maxCachedSnippets) {
        this.compilationDir = new File(System.getProperty("java.io.tmpdir"), "evosuite-snippets").toPath();
        this.compilationWorker = newCompilationWorker();
        this.compilationWorker.setForTesting(compilationExecutor);
        this.cache = newCache(maxCachedSnippets);
    }

    private static Map<String, CompiledSnippet> newCache(int maxEntries) {
        return Collections.synchronizedMap(new LinkedHashMap<String, CompiledSnippet>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CompiledSnippet> eldest) {
                return size() > maxEntries;
            }
        });
    }

    private static ReplaceableWorker newCompilationWorker() {
        return new ReplaceableWorker(r -> {
            Thread t = new Thread(r, "EvoSuite-SnippetCompiler");
            t.setDaemon(true);
            // The factory runs on the submitting thread, before the new thread starts. A
            // replacement worker is created while the sandbox may already be active.
            if (Sandbox.isSecurityManagerInitialized()) {
                try {
                    Sandbox.addPrivilegedThread(t);
                } catch (SecurityException e) {
                    logger.debug("Could not mark snippet compilation thread as privileged: {}", e.getMessage());
                }
            }
            return t;
        });
    }

    /**
     * Registers the compilation executor's thread as privileged with the
     * EvoSuite sandbox.  Must be called from a thread that is itself
     * privileged (e.g. the main EvoSuite thread) <em>after</em> the sandbox
     * has been initialized.  Safe to call multiple times or when the sandbox
     * is not active — both cases are no-ops.
     */
    public void registerCompilationThreadAsPrivileged() {
        if (!Sandbox.isSecurityManagerInitialized()) {
            return;
        }
        try {
            Thread compilerThread = compilationWorker.call(Thread::currentThread, 10, TimeUnit.SECONDS);
            Sandbox.addPrivilegedThread(compilerThread);
            logger.debug("Registered snippet compilation thread '{}' as privileged",
                    compilerThread.getName());
        } catch (Exception e) {
            logger.warn("Could not register snippet compilation thread as privileged: {}",
                    e.getMessage());
        }
    }

    /** Executes the given source code snippet with the provided variable bindings and returns the result. */
    public StatementResult executeStatement(String sourceCode,
                                            Map<String, Type> variableTypes,
                                            Map<String, Object> variableValues,
                                            String returnExpression) throws Throwable {
        try {
            Map<String, Binding> bindings = toBindings(variableTypes, variableValues);
            ClassLoader parentLoader = resolveSnippetParentClassLoader();
            String cacheKey = "STMT|" + classLoaderKey(parentLoader) + "|"
                    + sourceCode + "|" + returnExpression + "|" + signature(bindings);
            CompiledSnippet snippet = cache.get(cacheKey);
            if (snippet == null) {
                CompiledSnippet compiled = compileSnippet(cacheKey,
                        buildStatementClassSource(cacheKey, sourceCode, bindings, returnExpression),
                        parentLoader, 0, true);
                CompiledSnippet existing = cache.putIfAbsent(cacheKey, compiled);
                snippet = existing == null ? compiled : existing;
            }
            Map<String, Object> values = new LinkedHashMap<>(variableValues);
            Object returnValue = invoke(snippet, values);
            return new StatementResult(returnValue,
                    values,
                    snippet.cannotFindSymbolSanitizationApplied);
        } catch (Throwable t) {
            increment(RuntimeVariable.LLM_Fallback_Statement_Execution_Failures, statementExecutionFailures);
            if (t instanceof SnippetEngineRuntimeException) {
                increment(RuntimeVariable.LLM_Fallback_Snippet_Runtime_Failures, runtimeFailures);
            }
            throw t;
        }
    }

    /**
     * Evaluates the given assertion code snippet with the provided variable bindings
     * and returns the boolean result.
     */
    public boolean evaluateAssertion(String assertionCode,
                                     Map<String, Type> variableTypes,
                                     Map<String, Object> variableValues) throws Throwable {
        return evaluateAssertion(assertionCode, variableTypes, variableValues, 0, 0);
    }

    /**
     * Evaluates an assertion snippet with separate compilation and evaluation timeouts.
     */
    public static boolean isForbiddenSourceFqn(String source) {
        return source != null && FORBIDDEN_FQN_IN_SOURCE_PATTERN.matcher(source).find();
    }

    public boolean containsForbiddenSourceFqn(String source) {
        return isForbiddenSourceFqn(source);
    }

    public void compileAssertion(String assertionCode,
                                 Map<String, Type> variableTypes,
                                 long compileTimeoutMs) {
        if (containsForbiddenSourceFqn(assertionCode)) {
            throw new SnippetCompilationException("Assertion references a forbidden internal JDK type", false);
        }
        compileAssertionSnippet(assertionCode, variableTypes, Collections.emptyMap(), compileTimeoutMs);
    }

    public boolean evaluateAssertion(String assertionCode,
                                     Map<String, Type> variableTypes,
                                     Map<String, Object> variableValues,
                                     long compileTimeoutMs,
                                     long evaluationTimeoutMs) throws Throwable {
        if (containsForbiddenSourceFqn(assertionCode)) {
            return false;
        }
        try {
            CompiledSnippet snippet = compileAssertionSnippet(
                    assertionCode, variableTypes, variableValues, compileTimeoutMs);
            Map<String, Object> values = new LinkedHashMap<>(variableValues);
            Object result = evaluationTimeoutMs > 0
                    ? invokeWithTimeout(snippet, values, evaluationTimeoutMs)
                    : invoke(snippet, values);
            return Boolean.TRUE.equals(result);
        } catch (AssertionError assertionError) {
            return false;
        } catch (Throwable t) {
            increment(RuntimeVariable.LLM_Fallback_Assertion_Evaluation_Failures, assertionEvaluationFailures);
            if (t instanceof SnippetEngineRuntimeException) {
                increment(RuntimeVariable.LLM_Fallback_Snippet_Runtime_Failures, runtimeFailures);
            }
            throw t;
        }
    }

    private CompiledSnippet compileAssertionSnippet(String assertionCode,
                                                    Map<String, Type> variableTypes,
                                                    Map<String, Object> variableValues,
                                                    long compileTimeoutMs) {
        Map<String, Binding> bindings = toBindings(variableTypes, variableValues);
        ClassLoader parentLoader = resolveSnippetParentClassLoader();
        String cacheKey = "ASSERT|" + classLoaderKey(parentLoader) + "|"
                + assertionCode + "|" + signature(bindings);
        CompiledSnippet snippet = cache.get(cacheKey);
        if (snippet == null) {
            CompiledSnippet compiled = compileSnippet(cacheKey,
                    buildAssertionClassSource(cacheKey, assertionCode, bindings),
                    parentLoader,
                    compileTimeoutMs,
                    false);
            CompiledSnippet existing = cache.putIfAbsent(cacheKey, compiled);
            snippet = existing == null ? compiled : existing;
        }
        return snippet;
    }

    private Object invokeWithTimeout(CompiledSnippet snippet, Map<String, Object> values,
                                     long timeoutMs) throws Throwable {
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "EvoSuite-SnippetAssertionEvaluator");
            t.setDaemon(true);
            return t;
        });
        Future<Object> future = executor.submit(() -> {
            try {
                return invoke(snippet, values);
            } catch (Throwable throwable) {
                throw new SnippetInvocationCarrier(throwable);
            }
        });
        try {
            return future.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new AssertionEvaluationTimeoutException("Assertion evaluation timed out after "
                    + timeoutMs + " ms");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SnippetInvocationCarrier) {
                throw ((SnippetInvocationCarrier) cause).cause;
            }
            throw cause;
        } finally {
            executor.shutdownNow();
        }
    }

    private static final class SnippetInvocationCarrier extends Exception {
        private static final long serialVersionUID = 1L;
        private final Throwable cause;

        private SnippetInvocationCarrier(Throwable cause) {
            this.cause = cause;
        }
    }

    private Object invoke(CompiledSnippet snippet, Map<String, Object> values) throws Throwable {
        boolean shouldEnableMockFramework =
                RuntimeSettings.mockJVMNonDeterminism || Properties.REPLACE_GUI || RuntimeSettings.mockGUI;
        boolean guiGuardEnabled = Properties.REPLACE_GUI || RuntimeSettings.mockGUI;
        boolean wasMockFrameworkEnabled = MockFramework.isEnabled();
        boolean disabledHeadless = false;
        try {
            if (shouldEnableMockFramework) {
                MockFramework.enable();
            }
            if (guiGuardEnabled) {
                GuiSupport.disableHeadlessForMockConstruction();
                disabledHeadless = true;
            }
            return snippet.method.invoke(null, values);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        } catch (IllegalAccessException | IllegalArgumentException e) {
            throw new SnippetEngineRuntimeException("Could not execute compiled snippet", e);
        } finally {
            if (disabledHeadless) {
                GuiSupport.restoreHeadlessAfterMockConstruction();
            }
            if (!wasMockFrameworkEnabled) {
                MockFramework.disable();
            }
        }
    }

    private Map<String, Binding> toBindings(Map<String, Type> variableTypes, Map<String, Object> variableValues) {
        Map<String, Binding> bindings = new LinkedHashMap<>();
        for (Map.Entry<String, Type> entry : variableTypes.entrySet()) {
            String name = entry.getKey();
            bindings.put(name, new Binding(entry.getValue(), variableValues.get(name)));
        }
        return bindings;
    }

    /**
     * Compiles a snippet, delegating the filesystem I/O to the privileged
     * compilation executor so that the sandbox does not block it.
     */
    private CompiledSnippet compileSnippet(String key, String source, ClassLoader parentLoader,
                                           long timeoutMs, boolean repairSource) {
        Callable<CompiledSnippet> task = () -> doCompileSnippet(key, source, parentLoader, repairSource);
        long effectiveTimeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_COMPILE_TIMEOUT_MS;
        try {
            return compilationWorker.call(task, effectiveTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            increment(RuntimeVariable.LLM_Fallback_Snippet_Compile_Failures, compileFailures);
            throw new AssertionCompilationTimeoutException("Snippet compilation timed out after "
                    + effectiveTimeoutMs + " ms");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SnippetCompilationException) {
                throw (SnippetCompilationException) cause;
            }
            increment(RuntimeVariable.LLM_Fallback_Snippet_Compile_Failures, compileFailures);
            throw new SnippetCompilationException("Snippet compilation failed", cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            increment(RuntimeVariable.LLM_Fallback_Snippet_Compile_Failures, compileFailures);
            throw new SnippetCompilationException("Snippet compilation interrupted", e);
        }
    }

    /**
     * Performs the actual compilation — always runs on the privileged compilation thread.
     * Source repair comments out the statements javac rejects. That is acceptable for a
     * statement, which then has less effect, but an assertion without its failing line
     * holds vacuously, so assertions are compiled as written.
     */
    private CompiledSnippet doCompileSnippet(String key, String source, ClassLoader parentLoader,
                                             boolean repairSource) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            increment(RuntimeVariable.LLM_Fallback_Snippet_Compile_Failures, compileFailures);
            throw new SnippetCompilationException("No Java compiler available in current runtime", true);
        }

        try {
            Files.createDirectories(compilationDir);
            String className = classNameFor(key);
            Path sourceFile = compilationDir.resolve(className + ".java");
            Path classFile = compilationDir.resolve(className + ".class");
            String workingSource = sanitizeForbiddenPackageUsageInSource(source);
            Files.write(sourceFile, workingSource.getBytes(StandardCharsets.UTF_8));

            String classpath = CompilerClasspath.forClassLoader(parentLoader);
            String diagnostics = null;
            boolean cannotFindSymbolSanitizationApplied = false;
            final int maxRepairPasses = 3;
            for (int pass = 0; pass <= maxRepairPasses; pass++) {
                diagnostics = compileSource(compiler, classpath, sourceFile);
                if (diagnostics == null) {
                    break;
                }
                boolean repaired = false;
                String repairedClasspath = CompilerClasspath.repairUnreadableEntries(classpath, diagnostics);
                if (repairedClasspath != null && !repairedClasspath.equals(classpath)) {
                    classpath = repairedClasspath;
                    repaired = true;
                }
                SourceSanitizationOutcome repairedSource = repairSource
                        ? sanitizeSourceForKnownCompileIssuesWithOutcome(workingSource, diagnostics)
                        : null;
                if (repairedSource != null && repairedSource.sanitizedSource != null
                        && !repairedSource.sanitizedSource.equals(workingSource)) {
                    workingSource = repairedSource.sanitizedSource;
                    if (repairedSource.cannotFindSymbolSanitizationApplied) {
                        cannotFindSymbolSanitizationApplied = true;
                    }
                    Files.write(sourceFile, workingSource.getBytes(StandardCharsets.UTF_8));
                    repaired = true;
                }
                if (!repaired) {
                    break;
                }
            }
            if (diagnostics != null) {
                increment(RuntimeVariable.LLM_Fallback_Snippet_Compile_Failures, compileFailures);
                String message = "Snippet compilation failed for " + className;
                if (!diagnostics.isEmpty()) {
                    message += ": " + diagnostics;
                }
                logger.debug("Snippet compilation classpath: {}", classpath);
                logger.debug("Snippet source:\n{}", workingSource);
                throw new SnippetCompilationException(message, diagnostics);
            }

            URLClassLoader snippetClassLoader = getOrCreateSnippetClassLoader(parentLoader);
            Class<?> compiledClass = Class.forName(className, true, snippetClassLoader);
            Method method = compiledClass.getMethod("run", Map.class);
            safeDelete(sourceFile);
            safeDelete(classFile);
            return new CompiledSnippet(method, cannotFindSymbolSanitizationApplied);
        } catch (IOException | ReflectiveOperationException e) {
            increment(RuntimeVariable.LLM_Fallback_Snippet_Compile_Failures, compileFailures);
            throw new SnippetCompilationException("Could not compile snippet", e);
        }
    }

    private String compileSource(JavaCompiler compiler, String classpath, Path sourceFile) throws IOException {
        // The class file lands next to the source, in the compilation directory.
        GeneratedTestCompiler.CompilerAttemptResult attempt = GeneratedTestCompiler.compileWithPrintedDiagnostics(
                compiler, Collections.singletonList(sourceFile.toFile()), classpath);
        if (attempt.hasInfrastructureFailure()) {
            increment(RuntimeVariable.LLM_Fallback_Snippet_Compile_Failures, compileFailures);
            throw new SnippetCompilationException("Snippet compilation failed", attempt.getInfrastructureFailure());
        }
        return attempt.isCompiled() ? null : attempt.getCompilerOutput().trim();
    }

    private SourceSanitizationOutcome sanitizeSourceForKnownCompileIssuesWithOutcome(
            String source, String diagnostics) {
        boolean changed = false;
        Set<Integer> targetLines = new LinkedHashSet<>();
        Set<Integer> cannotFindSymbolLines = new LinkedHashSet<>();
        boolean hasCannotFindSymbolClassDetail =
                diagnostics != null && CANNOT_FIND_SYMBOL_CLASS_DETAIL_PATTERN.matcher(diagnostics).find();
        collectDiagnosticLineNumbers(diagnostics, NOT_A_STATEMENT_PATTERN, targetLines);
        collectDiagnosticLineNumbers(diagnostics, PACKAGE_NOT_VISIBLE_PATTERN, targetLines);
        collectDiagnosticLineNumbers(diagnostics, CANNOT_FIND_SYMBOL_PATTERN, cannotFindSymbolLines);
        collectDiagnosticLineNumbers(diagnostics, CANNOT_FIND_SYMBOL_PATTERN, targetLines);
        collectDiagnosticLineNumbers(diagnostics, STATEMENTS_OUTSIDE_METHOD_PATTERN, targetLines);
        collectDiagnosticLineNumbers(diagnostics, ABSTRACT_INSTANTIATION_PATTERN, targetLines);
        collectDiagnosticLineNumbers(diagnostics, PROTECTED_ACCESS_PATTERN, targetLines);
        collectDiagnosticLineNumbers(diagnostics, CTOR_CANNOT_APPLY_PATTERN, targetLines);
        collectDiagnosticLineNumbers(diagnostics, NON_PUBLIC_ACCESS_PATTERN, targetLines);
        collectDiagnosticLineNumbers(diagnostics, INCOMPATIBLE_TYPES_PATTERN, targetLines);
        boolean cannotFindSymbolSanitizationApplied = false;

        String candidate = source;
        if (!targetLines.isEmpty()) {
            String[] lines = source.split("\\R", -1);
            for (int lineNumber : targetLines) {
                int index = lineNumber - 1;
                if (index < 0 || index >= lines.length) {
                    continue;
                }
                String original = lines[index];
                if (original.trim().isEmpty()) {
                    continue;
                }
                String indent = leadingWhitespace(original);
                lines[index] = indent + "/* evosuite: removed uncompilable llm statement */";
                if (cannotFindSymbolLines.contains(lineNumber)
                        && hasCannotFindSymbolClassDetail) {
                    cannotFindSymbolSanitizationApplied = true;
                }
                changed = true;
            }
            candidate = String.join("\n", lines);
        }

        if (diagnostics != null && diagnostics.contains("missing return statement")) {
            String withTrailingReturn = ensureMissingReturnFixes(candidate);
            if (!withTrailingReturn.equals(candidate)) {
                candidate = withTrailingReturn;
                changed = true;
            }
        }

        return changed
                ? new SourceSanitizationOutcome(candidate, cannotFindSymbolSanitizationApplied)
                : null;
    }

    /**
     * Adds a conservative trailing {@code return null;} to the generated
     * {@code run(...)} method when javac reports a missing return statement.
     */
    private String ensureMissingReturnFixes(String source) {
        String fixed = ensureRunMethodTrailingReturn(source);
        fixed = ensureNestedNonVoidMethodsHaveTrailingReturn(fixed);
        return fixed;
    }

    private String ensureRunMethodTrailingReturn(String source) {
        final String signature = "public static Object run(";
        int signatureIndex = source.indexOf(signature);
        if (signatureIndex < 0) {
            return source;
        }
        int openBraceIndex = source.indexOf('{', signatureIndex);
        if (openBraceIndex < 0) {
            return source;
        }

        int depth = 0;
        int closeBraceIndex = -1;
        for (int i = openBraceIndex; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    closeBraceIndex = i;
                    break;
                }
            }
        }
        if (closeBraceIndex <= openBraceIndex) {
            return source;
        }

        String body = source.substring(openBraceIndex + 1, closeBraceIndex).trim();
        String[] bodyLines = body.split("\\R");
        String lastNonEmpty = "";
        for (String line : bodyLines) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                lastNonEmpty = trimmed;
            }
        }
        if (lastNonEmpty.startsWith("return ") || "return;".equals(lastNonEmpty)
                || lastNonEmpty.startsWith("throw ")) {
            return source;
        }

        String insertion = "\n    return null;\n";
        return source.substring(0, closeBraceIndex) + insertion + source.substring(closeBraceIndex);
    }

    private String ensureNestedNonVoidMethodsHaveTrailingReturn(String source) {
        java.util.regex.Pattern methodHeader = java.util.regex.Pattern.compile(
                "(?m)^([ \\t]*)(?:public|protected|private)\\s+(?:static\\s+)?(?:final\\s+)?"
                        + "([A-Za-z_$][A-Za-z0-9_$\\[\\]<>?,\\s.]*)\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s*"
                        + "\\([^;{}\\n]*\\)\\s*(?:throws\\s+[^{\\n]+)?\\{");
        java.util.regex.Matcher matcher = methodHeader.matcher(source);

        List<Integer> insertPositions = new ArrayList<>();
        List<String> insertTexts = new ArrayList<>();

        while (matcher.find()) {
            String indent = matcher.group(1);
            String returnType = normalizeReturnType(matcher.group(2));
            if (isVoidReturnType(returnType)) {
                continue;
            }

            int openBraceIndex = source.indexOf('{', matcher.end() - 1);
            if (openBraceIndex < 0) {
                continue;
            }
            int closeBraceIndex = findMatchingBrace(source, openBraceIndex);
            if (closeBraceIndex <= openBraceIndex) {
                continue;
            }

            String body = source.substring(openBraceIndex + 1, closeBraceIndex).trim();
            if (body.isEmpty()) {
                insertPositions.add(closeBraceIndex);
                insertTexts.add("\n" + indent + "  " + defaultReturnStatement(returnType) + "\n");
                continue;
            }

            String[] bodyLines = body.split("\\R");
            String lastNonEmpty = "";
            for (String line : bodyLines) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    lastNonEmpty = trimmed;
                }
            }
            if (lastNonEmpty.startsWith("return ") || "return;".equals(lastNonEmpty)
                    || lastNonEmpty.startsWith("throw ")) {
                continue;
            }

            insertPositions.add(closeBraceIndex);
            insertTexts.add("\n" + indent + "  " + defaultReturnStatement(returnType) + "\n");
        }

        if (insertPositions.isEmpty()) {
            return source;
        }

        StringBuilder out = new StringBuilder(source);
        for (int i = insertPositions.size() - 1; i >= 0; i--) {
            out.insert(insertPositions.get(i), insertTexts.get(i));
        }
        return out.toString();
    }

    private int findMatchingBrace(String source, int openBraceIndex) {
        int depth = 0;
        for (int i = openBraceIndex; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private String normalizeReturnType(String rawReturnType) {
        if (rawReturnType == null) {
            return "";
        }
        return rawReturnType.trim().replaceAll("\\s+", " ");
    }

    private boolean isVoidReturnType(String returnType) {
        return "void".equals(returnType) || "Void".equals(returnType) || "java.lang.Void".equals(returnType);
    }

    private String defaultReturnStatement(String returnType) {
        if ("boolean".equals(returnType)) {
            return "return false;";
        }
        if ("byte".equals(returnType)) {
            return "return (byte)0;";
        }
        if ("short".equals(returnType)) {
            return "return (short)0;";
        }
        if ("int".equals(returnType)) {
            return "return 0;";
        }
        if ("long".equals(returnType)) {
            return "return 0L;";
        }
        if ("float".equals(returnType)) {
            return "return 0.0f;";
        }
        if ("double".equals(returnType)) {
            return "return 0.0d;";
        }
        if ("char".equals(returnType)) {
            return "return '\\0';";
        }
        return "return null;";
    }

    private String sanitizeForbiddenPackageUsageInSource(String source) {
        String[] lines = source.split("\\R", -1);
        boolean changed = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (FORBIDDEN_FQN_IN_SOURCE_PATTERN.matcher(line).find()) {
                String indent = leadingWhitespace(line);
                lines[i] = indent + "/* evosuite: removed forbidden jdk internal reference */";
                changed = true;
            } else if (FORBIDDEN_SECURITY_MANAGER_MUTATION_PATTERN.matcher(line).find()) {
                i = sanitizeSecurityManagerMutation(lines, i);
                changed = true;
            } else if (FORBIDDEN_HEAVY_GUI_CONSTRUCTION_PATTERN.matcher(line).find()) {
                String rewritten = rewriteConstructionToMocks(line, HEAVY_GUI_NEW_EXPRESSION_PATTERN,
                        HEAVY_GUI_MOCK_CONSTRUCTOR_REPLACEMENTS);
                if (rewritten != null) {
                    lines[i] = rewritten;
                } else {
                    String indent = leadingWhitespace(line);
                    lines[i] = indent + "/* evosuite: removed forbidden heavyweight gui construction */";
                }
                changed = true;
            } else if (isVirtualFsRewriteEnabled()) {
                String rewrittenLine = line;
                boolean lineChanged = false;

                if (VFS_IO_NEW_EXPRESSION_PATTERN.matcher(rewrittenLine).find()) {
                    String rewrittenCtor = rewriteConstructionToMocks(rewrittenLine, VFS_IO_NEW_EXPRESSION_PATTERN,
                            VFS_IO_MOCK_CONSTRUCTOR_REPLACEMENTS);
                    if (rewrittenCtor != null) {
                        rewrittenLine = rewrittenCtor;
                        lineChanged = true;
                    }
                }

                if (VFS_IO_STATIC_CALL_OWNER_PATTERN.matcher(rewrittenLine).find()) {
                    String rewrittenStatic = rewriteVfsIoStaticCallOwnersToMocks(rewrittenLine);
                    if (rewrittenStatic != null) {
                        rewrittenLine = rewrittenStatic;
                        lineChanged = true;
                    }
                }

                if (lineChanged) {
                    lines[i] = rewrittenLine;
                    changed = true;
                }
            }
        }
        return changed ? String.join("\n", lines) : source;
    }

    /**
     * Replaces the entire {@code System.setSecurityManager(...);} statement, including
     * multiline anonymous-class arguments, with comments. This avoids leaving orphaned
     * method fragments (eg checkPermission/checkExit) in snippet method scope.
     *
     * @return index of the last consumed line
     */
    private int sanitizeSecurityManagerMutation(String[] lines, int startLine) {
        int lineCount = lines.length;
        int lineIndex = startLine;
        int parenthesisDepth = 0;
        int braceDepth = 0;
        boolean sawTerminator = false;
        boolean firstLine = true;
        int scanStart = 0;

        Matcher matcher = FORBIDDEN_SECURITY_MANAGER_MUTATION_PATTERN.matcher(lines[startLine]);
        if (matcher.find()) {
            scanStart = matcher.start();
        }

        while (lineIndex < lineCount) {
            String original = lines[lineIndex];
            String segment = firstLine && scanStart < original.length()
                    ? original.substring(scanStart)
                    : original;
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (c == '(') {
                    parenthesisDepth++;
                } else if (c == ')') {
                    parenthesisDepth--;
                } else if (c == '{') {
                    braceDepth++;
                } else if (c == '}') {
                    braceDepth--;
                } else if (c == ';') {
                    sawTerminator = true;
                }
            }

            String indent = leadingWhitespace(original);
            lines[lineIndex] = indent + (lineIndex == startLine
                    ? "/* evosuite: removed forbidden security-manager mutation */"
                    : "/* evosuite: removed forbidden security-manager mutation (cont.) */");

            if (sawTerminator && parenthesisDepth <= 0 && braceDepth <= 0) {
                break;
            }
            lineIndex++;
            firstLine = false;
        }
        return Math.min(lineIndex, lineCount - 1);
    }

    private String rewriteConstructionToMocks(String line, Pattern newExpression,
                                              Map<String, String> replacements) {
        Matcher matcher = newExpression.matcher(line);
        StringBuffer rewritten = new StringBuffer();
        boolean anyReplacement = false;
        boolean unresolvedCtor = false;
        while (matcher.find()) {
            String typeToken = matcher.group(1);
            String replacementType = replacements.get(typeToken);
            if (replacementType == null) {
                unresolvedCtor = true;
                continue;
            }
            anyReplacement = true;
            matcher.appendReplacement(rewritten, Matcher.quoteReplacement("new " + replacementType + "("));
        }
        if (!anyReplacement || unresolvedCtor) {
            return null;
        }
        matcher.appendTail(rewritten);
        return rewritten.toString();
    }

    private String rewriteVfsIoStaticCallOwnersToMocks(String line) {
        Matcher matcher = VFS_IO_STATIC_CALL_OWNER_PATTERN.matcher(line);
        StringBuffer rewritten = new StringBuffer();
        boolean anyReplacement = false;
        while (matcher.find()) {
            String ownerToken = matcher.group(1);
            String replacementOwner = VFS_IO_MOCK_STATIC_OWNER_REPLACEMENTS.get(ownerToken);
            if (replacementOwner == null || !isLoadableClass(replacementOwner)) {
                continue;
            }
            anyReplacement = true;
            matcher.appendReplacement(rewritten, Matcher.quoteReplacement(replacementOwner + "."));
        }
        if (!anyReplacement) {
            return null;
        }
        matcher.appendTail(rewritten);
        return rewritten.toString();
    }

    private boolean isLoadableClass(String className) {
        try {
            Class.forName(className, false, ExecutableSnippetEngine.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isVirtualFsRewriteEnabled() {
        return Properties.VIRTUAL_FS;
    }

    private static Map<String, String> createHeavyGuiMockConstructorReplacements() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("Window", "org.evosuite.runtime.mock.java.awt.MockWindow");
        map.put("java.awt.Window", "org.evosuite.runtime.mock.java.awt.MockWindow");
        map.put("Frame", "org.evosuite.runtime.mock.java.awt.MockFrame");
        map.put("java.awt.Frame", "org.evosuite.runtime.mock.java.awt.MockFrame");
        map.put("Dialog", "org.evosuite.runtime.mock.javax.swing.MockJDialog");
        map.put("java.awt.Dialog", "org.evosuite.runtime.mock.javax.swing.MockJDialog");
        map.put("FileDialog", "org.evosuite.runtime.mock.java.awt.MockFileDialog");
        map.put("java.awt.FileDialog", "org.evosuite.runtime.mock.java.awt.MockFileDialog");
        map.put("JFrame", "org.evosuite.runtime.mock.javax.swing.MockJFrame");
        map.put("javax.swing.JFrame", "org.evosuite.runtime.mock.javax.swing.MockJFrame");
        map.put("JDialog", "org.evosuite.runtime.mock.javax.swing.MockJDialog");
        map.put("javax.swing.JDialog", "org.evosuite.runtime.mock.javax.swing.MockJDialog");
        map.put("JWindow", "org.evosuite.runtime.mock.javax.swing.MockJWindow");
        map.put("javax.swing.JWindow", "org.evosuite.runtime.mock.javax.swing.MockJWindow");
        return map;
    }

    private static Map<String, String> createVfsIoMockConstructorReplacements() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("File", "org.evosuite.runtime.mock.java.io.MockFile");
        map.put("java.io.File", "org.evosuite.runtime.mock.java.io.MockFile");
        map.put("RandomAccessFile", "org.evosuite.runtime.mock.java.io.MockRandomAccessFile");
        map.put("java.io.RandomAccessFile", "org.evosuite.runtime.mock.java.io.MockRandomAccessFile");
        map.put("FileInputStream", "org.evosuite.runtime.mock.java.io.MockFileInputStream");
        map.put("java.io.FileInputStream", "org.evosuite.runtime.mock.java.io.MockFileInputStream");
        map.put("FileOutputStream", "org.evosuite.runtime.mock.java.io.MockFileOutputStream");
        map.put("java.io.FileOutputStream", "org.evosuite.runtime.mock.java.io.MockFileOutputStream");
        map.put("FileReader", "org.evosuite.runtime.mock.java.io.MockFileReader");
        map.put("java.io.FileReader", "org.evosuite.runtime.mock.java.io.MockFileReader");
        map.put("FileWriter", "org.evosuite.runtime.mock.java.io.MockFileWriter");
        map.put("java.io.FileWriter", "org.evosuite.runtime.mock.java.io.MockFileWriter");
        map.put("PrintStream", "org.evosuite.runtime.mock.java.io.MockPrintStream");
        map.put("java.io.PrintStream", "org.evosuite.runtime.mock.java.io.MockPrintStream");
        map.put("PrintWriter", "org.evosuite.runtime.mock.java.io.MockPrintWriter");
        map.put("java.io.PrintWriter", "org.evosuite.runtime.mock.java.io.MockPrintWriter");
        return map;
    }

    private static Map<String, String> createVfsIoMockStaticOwnerReplacements() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("File", "org.evosuite.runtime.mock.java.io.MockFile");
        map.put("java.io.File", "org.evosuite.runtime.mock.java.io.MockFile");
        map.put("Files", "org.evosuite.runtime.mock.java.nio.file.MockFiles");
        map.put("java.nio.file.Files", "org.evosuite.runtime.mock.java.nio.file.MockFiles");
        map.put("Paths", "org.evosuite.runtime.mock.java.nio.file.MockPaths");
        map.put("java.nio.file.Paths", "org.evosuite.runtime.mock.java.nio.file.MockPaths");
        map.put("FileSystems", "org.evosuite.runtime.mock.java.nio.file.MockFileSystems");
        map.put("java.nio.file.FileSystems", "org.evosuite.runtime.mock.java.nio.file.MockFileSystems");
        return map;
    }

    private void collectDiagnosticLineNumbers(String diagnostics, Pattern pattern, Set<Integer> targetLines) {
        Matcher matcher = pattern.matcher(diagnostics);
        while (matcher.find()) {
            try {
                targetLines.add(Integer.parseInt(matcher.group(1)));
            } catch (NumberFormatException ignored) {
                // Ignore malformed compiler diagnostic line numbers.
            }
        }
    }

    private String leadingWhitespace(String line) {
        int i = 0;
        while (i < line.length() && Character.isWhitespace(line.charAt(i))) {
            i++;
        }
        return line.substring(0, i);
    }

    private String buildStatementClassSource(String key,
                                             String sourceCode,
                                             Map<String, Binding> bindings,
                                             String returnExpression) {
        String className = classNameFor(key);
        String normalizedBody = sanitizeUnmatchedTopLevelClosingBraces(sourceCode);
        StringBuilder src = new StringBuilder();
        appendImports(src, bindings, normalizedBody, returnExpression);
        src.append("public class ").append(className).append(" {\n");
        appendCompatibilityHelpers(src);
        src.append("  @SuppressWarnings(\"unchecked\")\n");
        src.append("  public static Object run(java.util.Map<String,Object> __vars) throws Throwable {\n");
        appendVariableDeclarations(src, bindings);
        // Rewrite bare "return;" → "return null;" so it is compatible with the
        // Object return type of this wrapper method.  The LLM sometimes produces
        // void-style returns inside try/catch or guard blocks.
        src.append(normalizedBody.replaceAll("(?m)^(\\s*)return\\s*;", "$1return null;")).append("\n");
        appendVariableWriteBack(src, bindings);
        if (returnExpression != null && !returnExpression.trim().isEmpty()) {
            src.append("    return ").append(returnExpression).append(";\n");
        } else {
            src.append("    return null;\n");
        }
        src.append("  }\n");
        src.append("}\n");
        return src.toString();
    }

    /**
     * Best-effort guard for malformed preserved snippet fragments that contain
     * unmatched top-level closing braces. Such braces can prematurely close the
     * generated run(...) method, causing subsequent "__vars.put(...)" lines to be
     * compiled at class scope ("class, interface, enum, or record expected").
     */
    private String sanitizeUnmatchedTopLevelClosingBraces(String sourceCode) {
        if (sourceCode == null || sourceCode.isEmpty()) {
            return sourceCode;
        }
        String[] lines = sourceCode.split("\\R", -1);
        int depth = 0;
        boolean changed = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int localDepth = depth;
            boolean unmatchedClose = false;
            for (int j = 0; j < line.length(); j++) {
                char c = line.charAt(j);
                if (c == '{') {
                    localDepth++;
                } else if (c == '}') {
                    if (localDepth == 0) {
                        unmatchedClose = true;
                        break;
                    }
                    localDepth--;
                }
            }
            if (unmatchedClose) {
                String indent = leadingWhitespace(line);
                lines[i] = indent + "/* evosuite: removed unmatched top-level closing brace */";
                changed = true;
                continue;
            }
            depth = localDepth;
        }
        return changed ? String.join("\n", lines) : sourceCode;
    }

    private String buildAssertionClassSource(String key,
                                             String assertionCode,
                                             Map<String, Binding> bindings) {
        String className = classNameFor(key);
        StringBuilder src = new StringBuilder();
        appendImports(src, bindings, assertionCode, null);
        src.append("public class ").append(className).append(" {\n");
        appendCompatibilityHelpers(src);
        src.append("  @SuppressWarnings(\"unchecked\")\n");
        src.append("  public static Object run(java.util.Map<String,Object> __vars) throws Throwable {\n");
        appendVariableDeclarations(src, bindings);
        src.append(assertionCode).append("\n");
        src.append("    return Boolean.TRUE;\n");
        src.append("  }\n");
        src.append("}\n");
        return src.toString();
    }

    private void appendVariableDeclarations(StringBuilder src, Map<String, Binding> bindings) {
        for (Map.Entry<String, Binding> entry : bindings.entrySet()) {
            String name = entry.getKey();
            Type type = entry.getValue().type;
            Class<?> raw = GenericUtils.rawClassOrObject(type);
            src.append("    ").append(typeName(raw)).append(" ").append(name).append(" = ");
            src.append(readExpression(raw, name)).append(";\n");
        }
    }

    private void appendVariableWriteBack(StringBuilder src, Map<String, Binding> bindings) {
        for (String name : bindings.keySet()) {
            src.append("    __vars.put(\"").append(escape(name)).append("\", ").append(name).append(");\n");
        }
    }

    /**
     * Emits import statements for all classes known to the TestCluster and
     * all binding types, so that unqualified class names (including inner
     * classes like enums) used in the snippet source code resolve correctly.
     */
    private void appendImports(StringBuilder src,
                               Map<String, Binding> bindings,
                               String sourceCode,
                               String returnExpression) {
        Set<String> imports = new LinkedHashSet<>();
        Set<String> targetWildcardPackageImports = new LinkedHashSet<>();
        Set<Class<?>> knownClasses = new LinkedHashSet<>();

        // TestCluster classes are candidates for resolving names that actually
        // occur in the snippet. Do not import the entire cluster: an unrelated
        // inaccessible nested type can otherwise make every assertion snippet
        // fail compilation.
        Map<String, String> simpleNameToFqn = new LinkedHashMap<>();
        Set<String> collidingSimpleNames = new LinkedHashSet<>();
        try {
            for (Class<?> cls : org.evosuite.setup.TestCluster.getInstance().getAnalyzedClasses()) {
                rememberKnownClass(cls, knownClasses);
            }
        } catch (Exception ignored) {
            // TestCluster may not be initialized
        }

        // Also import the SUT package explicitly so same-package collaborators
        // (often referenced with simple names by LLM output) resolve reliably.
        String targetClass = Properties.TARGET_CLASS;
        if (targetClass != null) {
            int lastDot = targetClass.lastIndexOf('.');
            if (lastDot > 0) {
                String targetPkg = targetClass.substring(0, lastDot);
                if (!isForbiddenSnippetImportPackage(targetPkg)
                        && !"java.lang".equals(targetPkg)
                        && isKnownImportableTargetPackage(targetPkg, knownClasses)) {
                    targetWildcardPackageImports.add(targetPkg);
                }
            }
        }

        // Bindings can introduce many packages (eg java.sql.*) that create
        // ambiguous simple-name resolution (Date/Element/Document). Import
        // binding raw types as single-type imports instead of package wildcards.
        for (Binding binding : bindings.values()) {
            Class<?> raw = GenericUtils.rawClassOrObject(binding.type);
            if (raw.isArray()) {
                raw = rawComponentType(raw);
            }
            rememberKnownClass(raw, knownClasses);
            addClassImport(raw, simpleNameToFqn, collidingSimpleNames);
        }

        seedKnownClassesFromSource(sourceCode, returnExpression, knownClasses);
        ensureSnippetImports(sourceCode, returnExpression, bindings, knownClasses,
                simpleNameToFqn, collidingSimpleNames);

        for (Map.Entry<String, String> entry : simpleNameToFqn.entrySet()) {
            if (!collidingSimpleNames.contains(entry.getKey())) {
                imports.add(entry.getValue());
            }
        }

        // JUnit 5 assertion/assumption methods (assertEquals, assertThrows, assumeTrue, etc.)
        src.append("import static org.junit.jupiter.api.Assertions.*;\n");
        src.append("import static org.junit.jupiter.api.Assumptions.*;\n");
        src.append("import org.junit.jupiter.api.*;\n");
        src.append("import java.util.*;\n");
        // Frequently used JDK types referenced by LLM output without FQN.
        src.append("import java.io.*;\n");
        // Use package wildcard imports for XML helpers to avoid duplicate
        // single-type imports (eg other libraries also defining Document/Element).
        src.append("import javax.xml.parsers.*;\n");
        src.append("import org.w3c.dom.*;\n");
        src.append("import org.xml.sax.*;\n");

        for (String name : imports) {
            src.append("import ").append(name).append(";\n");
        }
        for (String pkg : targetWildcardPackageImports) {
            src.append("import ").append(pkg).append(".*;\n");
        }
    }

    private void rememberKnownClass(Class<?> cls, Set<Class<?>> knownClasses) {
        if (cls == null) {
            return;
        }
        Class<?> raw = cls;
        while (raw.isArray()) {
            raw = raw.getComponentType();
        }
        if (!raw.isPrimitive()) {
            knownClasses.add(raw);
        }
    }

    private void seedKnownClassesFromSource(String sourceCode,
                                            String returnExpression,
                                            Set<Class<?>> knownClasses) {
        String combined = ((sourceCode == null) ? "" : sourceCode) + "\n"
                + ((returnExpression == null) ? "" : returnExpression);
        if (combined.trim().isEmpty()) {
            return;
        }

        Matcher matcher = Pattern.compile(
                "\\b((?:[a-z_][A-Za-z0-9_]*\\.)+[A-Z][A-Za-z0-9_$]*(?:\\.[A-Z][A-Za-z0-9_$]*)*)\\b")
                .matcher(combined);
        while (matcher.find()) {
            Class<?> resolved = tryLoadSourceLevelClassName(matcher.group(1));
            if (resolved != null) {
                rememberKnownClass(resolved, knownClasses);
            }
        }
    }

    private void ensureSnippetImports(String sourceCode,
                                      String returnExpression,
                                      Map<String, Binding> bindings,
                                      Set<Class<?>> knownClasses,
                                      Map<String, String> simpleNameToFqn,
                                      Set<String> collidingSimpleNames) {
        String combined = ((sourceCode == null) ? "" : sourceCode) + "\n"
                + ((returnExpression == null) ? "" : returnExpression);
        if (combined.trim().isEmpty()) {
            return;
        }

        SnippetImportScope scope = new SnippetImportScope(bindings, knownClasses, simpleNameToFqn,
                collidingSimpleNames);
        for (Pattern pattern : SNIPPET_TYPE_REFERENCE_PATTERNS) {
            scope.scan(combined, pattern);
        }
        scope.scanClauses(combined, GENERIC_CLAUSE_PATTERN);
        scope.scanClauses(combined, THROWS_CLAUSE_PATTERN);
    }

    /** Resolves the simple class names a snippet uses and records the imports they need. */
    private final class SnippetImportScope {
        private final Set<String> boundNames = new LinkedHashSet<>();
        private final Set<String> seen = new LinkedHashSet<>();
        private final Set<Class<?>> knownClasses;
        private final Map<String, String> simpleNameToFqn;
        private final Set<String> collidingSimpleNames;

        private SnippetImportScope(Map<String, Binding> bindings,
                                   Set<Class<?>> knownClasses,
                                   Map<String, String> simpleNameToFqn,
                                   Set<String> collidingSimpleNames) {
            if (bindings != null) {
                boundNames.addAll(bindings.keySet());
            }
            this.knownClasses = knownClasses;
            this.simpleNameToFqn = simpleNameToFqn;
            this.collidingSimpleNames = collidingSimpleNames;
        }

        /**
         * Registers the first group of every match of {@code pattern} in {@code text}.
         */
        private void scan(String text, Pattern pattern) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                register(matcher.group(1));
            }
        }

        /** Registers the type names inside the first group of every match, a generic or throws clause. */
        private void scanClauses(String text, Pattern clausePattern) {
            Matcher matcher = clausePattern.matcher(text);
            while (matcher.find()) {
                scan(matcher.group(1), UNQUALIFIED_TYPE_NAME_PATTERN);
            }
        }

        private void register(String simpleName) {
            if (!seen.add(simpleName) || boundNames.contains(simpleName)) {
                return;
            }
            Class<?> resolved = resolveSimpleClassName(simpleName, knownClasses);
            if (resolved != null) {
                rememberKnownClass(resolved, knownClasses);
                addClassImport(resolved, simpleNameToFqn, collidingSimpleNames);
            }
        }
    }

    private Class<?> resolveSimpleClassName(String simpleName, Set<Class<?>> knownClasses) {
        if (simpleName == null || simpleName.isEmpty()) {
            return null;
        }

        for (Class<?> knownClass : knownClasses) {
            if (simpleName.equals(knownClass.getSimpleName())) {
                return knownClass;
            }
        }

        for (Class<?> knownClass : knownClasses) {
            Class<?> nested = resolveNestedSimpleName(knownClass, simpleName);
            if (nested != null) {
                return nested;
            }
        }

        String[] commonPackages = new String[]{
                "java.lang",
                "java.util",
                "java.util.concurrent",
                "java.util.regex",
                "java.util.stream",
                "java.nio",
                "java.nio.charset",
                "java.nio.file",
                "java.io",
                "java.net",
                "java.time",
                "java.math",
                "java.lang.reflect",
                "java.awt",
                "javax.naming",
                "javax.naming.directory",
                "javax.naming.ldap",
                "javax.swing",
                "org.junit.jupiter.api"
        };

        for (String pkg : commonPackages) {
            Class<?> resolved = tryLoadClass(pkg + "." + simpleName);
            if (resolved != null) {
                return resolved;
            }
        }

        for (Class<?> knownClass : knownClasses) {
            Package knownPackage = knownClass.getPackage();
            if (knownPackage == null || knownPackage.getName() == null || knownPackage.getName().isEmpty()) {
                continue;
            }
            Class<?> sibling = tryLoadClass(knownPackage.getName() + "." + simpleName);
            if (sibling != null) {
                return sibling;
            }
        }

        if (Properties.CLASS_PREFIX != null && !Properties.CLASS_PREFIX.trim().isEmpty()) {
            return tryLoadClass(Properties.CLASS_PREFIX + "." + simpleName);
        }
        return null;
    }

    private Class<?> resolveNestedSimpleName(Class<?> owner, String simpleName) {
        if (owner == null || simpleName == null || simpleName.isEmpty()) {
            return null;
        }
        for (Class<?> nested : safeDeclaredClasses(owner)) {
            if (simpleName.equals(nested.getSimpleName())) {
                return nested;
            }
        }
        return null;
    }

    private List<Class<?>> safeDeclaredClasses(Class<?> owner) {
        try {
            Class<?>[] declared = owner.getDeclaredClasses();
            List<Class<?>> result = new ArrayList<>(declared.length);
            Collections.addAll(result, declared);
            return result;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private Class<?> tryLoadClass(String className) {
        if (className == null || className.isEmpty()) {
            return null;
        }
        ClassLoader loader = resolveSnippetParentClassLoader();
        try {
            return Class.forName(className, false, loader);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean isKnownImportableTargetPackage(String targetPackage,
                                                   Set<Class<?>> knownClasses) {
        for (Class<?> knownClass : knownClasses) {
            Package pkg = knownClass.getPackage();
            if (pkg != null && targetPackage.equals(pkg.getName())) {
                return true;
            }
        }
        return false;
    }

    private Class<?> tryLoadSourceLevelClassName(String typeName) {
        if (typeName == null || typeName.isEmpty()) {
            return null;
        }
        Class<?> direct = tryLoadClass(typeName);
        if (direct != null) {
            return direct;
        }

        int packageEnd = -1;
        Matcher packageMatcher = Pattern.compile("^(?:[a-z_][A-Za-z0-9_]*\\.)+").matcher(typeName);
        if (packageMatcher.find()) {
            packageEnd = packageMatcher.end();
        }
        String packagePrefix = packageEnd > 0 ? typeName.substring(0, packageEnd) : "";
        String remainder = typeName.substring(packagePrefix.length());
        if (remainder.indexOf('.') < 0) {
            return null;
        }

        String[] classSegments = remainder.split("\\.");
        StringBuilder candidate = new StringBuilder(packagePrefix).append(classSegments[0]);
        for (int i = 1; i < classSegments.length; i++) {
            candidate.append('$').append(classSegments[i]);
            Class<?> resolved = tryLoadClass(candidate.toString());
            if (resolved != null) {
                return resolved;
            }
        }
        return null;
    }

    private void appendCompatibilityHelpers(StringBuilder src) {
        src.append("  @SuppressWarnings(\"unchecked\")\n");
        src.append("  private static <T> T mock(java.lang.Class<T> type) {\n");
        src.append("    if (type == null) return null;\n");
        src.append("    if (type.isInterface()) {\n");
        src.append("      Object proxy = java.lang.reflect.Proxy.newProxyInstance(\n");
        src.append("          type.getClassLoader(),\n");
        src.append("          new java.lang.Class<?>[]{type},\n");
        src.append("          (p, m, a) -> defaultValue(m.getReturnType()));\n");
        src.append("      return (T) proxy;\n");
        src.append("    }\n");
        src.append("    return null;\n");
        src.append("  }\n");
        src.append("  private static java.lang.Object defaultValue(java.lang.Class<?> returnType) {\n");
        src.append("    if (returnType == null || !returnType.isPrimitive()) return null;\n");
        src.append("    if (returnType == boolean.class) return Boolean.FALSE;\n");
        src.append("    if (returnType == byte.class) return Byte.valueOf((byte)0);\n");
        src.append("    if (returnType == short.class) return Short.valueOf((short)0);\n");
        src.append("    if (returnType == int.class) return Integer.valueOf(0);\n");
        src.append("    if (returnType == long.class) return Long.valueOf(0L);\n");
        src.append("    if (returnType == float.class) return Float.valueOf(0.0f);\n");
        src.append("    if (returnType == double.class) return Double.valueOf(0.0d);\n");
        src.append("    if (returnType == char.class) return Character.valueOf('\\0');\n");
        src.append("    return null;\n");
        src.append("  }\n");
    }

    private void addClassImport(Class<?> cls,
                                Map<String, String> simpleNameToFqn,
                                Set<String> collidingSimpleNames) {
        Class<?> importCandidate = cls;
        while (importCandidate.isArray()) {
            importCandidate = importCandidate.getComponentType();
        }
        if (importCandidate.isPrimitive()) {
            return;
        }
        if (!isPubliclyAccessibleClass(importCandidate)) {
            return;
        }
        String name = importCandidate.getCanonicalName();
        if (!isImportableFqn(name) || name.startsWith("java.lang.")) {
            return;
        }
        Package pkg = importCandidate.getPackage();
        if (pkg != null && isForbiddenSnippetImportPackage(pkg.getName())) {
            return;
        }
        String simpleName = importCandidate.getSimpleName();
        if (simpleNameToFqn.containsKey(simpleName)) {
            collidingSimpleNames.add(simpleName);
        } else {
            simpleNameToFqn.put(simpleName, name);
        }
    }

    private boolean isPubliclyAccessibleClass(Class<?> cls) {
        Class<?> current = cls;
        while (current != null) {
            if (!java.lang.reflect.Modifier.isPublic(current.getModifiers())) {
                return false;
            }
            current = current.getEnclosingClass();
        }
        return true;
    }

    private Class<?> rawComponentType(Class<?> arrayType) {
        Class<?> component = arrayType;
        while (component.isArray()) {
            component = component.getComponentType();
        }
        return component;
    }

    private String readExpression(Class<?> rawType, String varName) {
        String accessor = "__vars.get(\"" + escape(varName) + "\")";
        if (!rawType.isPrimitive()) {
            return "(" + typeName(rawType) + ")" + accessor;
        }
        if (rawType == boolean.class) {
            return "((java.lang.Boolean)" + accessor + ").booleanValue()";
        }
        if (rawType == byte.class) {
            return "((java.lang.Number)" + accessor + ").byteValue()";
        }
        if (rawType == short.class) {
            return "((java.lang.Number)" + accessor + ").shortValue()";
        }
        if (rawType == int.class) {
            return "((java.lang.Number)" + accessor + ").intValue()";
        }
        if (rawType == long.class) {
            return "((java.lang.Number)" + accessor + ").longValue()";
        }
        if (rawType == float.class) {
            return "((java.lang.Number)" + accessor + ").floatValue()";
        }
        if (rawType == double.class) {
            return "((java.lang.Number)" + accessor + ").doubleValue()";
        }
        if (rawType == char.class) {
            return "((java.lang.Character)" + accessor + ").charValue()";
        }
        return "(" + typeName(rawType) + ")" + accessor;
    }

    private String typeName(Class<?> rawType) {
        if (rawType.isArray()) {
            return rawType.getCanonicalName();
        }
        if (rawType.isPrimitive()) {
            return rawType.getName();
        }
        String canonical = rawType.getCanonicalName();
        return canonical != null ? canonical : rawType.getName().replace('$', '.');
    }

    private boolean isImportableFqn(String canonicalName) {
        return canonicalName != null && canonicalName.indexOf('.') >= 0;
    }

    private boolean isForbiddenSnippetImportPackage(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return true;
        }
        return packageName.startsWith("jdk.")
                || packageName.startsWith("sun.")
                || packageName.startsWith("com.sun.");
    }

    private String classNameFor(String key) {
        return "EvosuiteSnippet_" + hash(key);
    }

    private URLClassLoader getOrCreateSnippetClassLoader(ClassLoader parentLoader) {
        ClassLoader key = parentLoader != null ? parentLoader : ClassLoader.getSystemClassLoader();
        synchronized (snippetClassLoaders) {
            WeakReference<URLClassLoader> existing = snippetClassLoaders.get(key);
            URLClassLoader cached = existing == null ? null : existing.get();
            if (cached != null) {
                return cached;
            }
            try {
                URLClassLoader fresh = new URLClassLoader(
                        new URL[]{compilationDir.toUri().toURL()}, key);
                snippetClassLoaders.put(key, new WeakReference<>(fresh));
                return fresh;
            } catch (IOException e) {
                throw new IllegalStateException("Could not initialize snippet class loader", e);
            }
        }
    }

    private ClassLoader resolveSnippetParentClassLoader() {
        try {
            ClassLoader sutLoader = TestGenerationContext.getInstance().getClassLoaderForSUT();
            if (sutLoader != null) {
                return sutLoader;
            }
        } catch (Throwable ignored) {
            // Best effort: TestGenerationContext may be unavailable in some test-only contexts.
        }
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null) {
            return contextLoader;
        }
        ClassLoader ownLoader = ExecutableSnippetEngine.class.getClassLoader();
        return ownLoader != null ? ownLoader : ClassLoader.getSystemClassLoader();
    }

    private String classLoaderKey(ClassLoader loader) {
        if (loader == null) {
            return "null";
        }
        return loader.getClass().getName() + "@" + System.identityHashCode(loader);
    }

    private String signature(Map<String, Binding> bindings) {
        StringBuilder signature = new StringBuilder();
        for (Map.Entry<String, Binding> entry : bindings.entrySet()) {
            signature.append(entry.getKey())
                    .append(":")
                    .append(entry.getValue().type == null ? "java.lang.Object" : entry.getValue().type.getTypeName())
                    .append(";");
        }
        return signature.toString();
    }

    private String hash(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 10; i++) {
                out.append(String.format("%02x", hashed[i]));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 digest unavailable", e);
        }
    }

    private String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private void safeDelete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Best effort temp cleanup.
        }
    }

    private void increment(RuntimeVariable variable, AtomicInteger counter) {
        ClientServices.track(variable, counter.incrementAndGet());
    }

    /** Resets all metric counters to zero (for use in tests only). */
    public void resetMetricsForTesting() {
        compileFailures.set(0);
        runtimeFailures.set(0);
        statementExecutionFailures.set(0);
        assertionEvaluationFailures.set(0);
    }

    /** Returns the number of snippet compilation failures recorded since this engine was created. */
    public int getCompileFailures() {
        return compileFailures.get();
    }

    public int getRuntimeFailures() {
        return runtimeFailures.get();
    }

    public int getStatementExecutionFailures() {
        return statementExecutionFailures.get();
    }

    public int getAssertionEvaluationFailures() {
        return assertionEvaluationFailures.get();
    }
}
