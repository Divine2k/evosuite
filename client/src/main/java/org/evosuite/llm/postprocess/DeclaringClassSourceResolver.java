package org.evosuite.llm.postprocess;

import org.evosuite.llm.prompt.SourceCodeProvider;
import org.evosuite.llm.prompt.SourceCodeProvider.ResolutionStatus;
import org.evosuite.llm.prompt.SourceCodeProvider.SourceResolutionResult;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.Statement;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class DeclaringClassSourceResolver {

    private final SourceCodeProvider sourceCodeProvider;
    private final List<Path> effectiveSourceRoots;
    private final Map<String, CachedResolution> resolutionCache = new ConcurrentHashMap<>();

    public DeclaringClassSourceResolver(PostProcessingOptions options) {
        this(new SourceCodeProvider(), options);
    }

    public DeclaringClassSourceResolver(SourceCodeProvider sourceCodeProvider, PostProcessingOptions options) {
        if (options == null) {
            throw new IllegalArgumentException("Post-processing options must not be null");
        }
        this.sourceCodeProvider = sourceCodeProvider == null ? new SourceCodeProvider() : sourceCodeProvider;
        this.effectiveSourceRoots = buildEffectiveSourceRoots(options);
    }

    public List<Path> effectiveSourceRoots() {
        return effectiveSourceRoots;
    }

    /** Returns the declaring class of an invoked method or constructor statement. */
    public static Optional<Class<?>> declaringClassOf(Statement statement) {
        if (statement instanceof MethodStatement) {
            GenericMethod method = ((MethodStatement) statement).getMethod();
            if (method != null && method.getMethod() != null) {
                return Optional.of(method.getMethod().getDeclaringClass());
            }
        } else if (statement instanceof ConstructorStatement) {
            GenericConstructor constructor = ((ConstructorStatement) statement).getConstructor();
            if (constructor != null && constructor.getConstructor() != null) {
                return Optional.of(constructor.getConstructor().getDeclaringClass());
            }
        }
        return Optional.empty();
    }

    /** Resolves and caches the source file for the given declaring class. */
    public SourceResolutionResult resolveClass(Class<?> declaringClass) {
        if (declaringClass == null || declaringClass.isPrimitive() || declaringClass.isArray()) {
            return sourceCodeProvider.resolveSource(declaringClass, effectiveSourceRoots);
        }
        CachedResolution cached = resolutionCache.compute(declaringClass.getName(), (ignored, existing) -> {
            if (existing != null
                    && (existing.classBacked || existing.result.status() != ResolutionStatus.NOT_FOUND)) {
                return existing;
            }
            return new CachedResolution(
                    sourceCodeProvider.resolveSource(declaringClass, effectiveSourceRoots), true);
        });
        return cached.result;
    }

    /** Resolves and caches the source file for the given class name. */
    public SourceResolutionResult resolveClassName(String className) {
        if (className == null) {
            return sourceCodeProvider.resolveSource((String) null, effectiveSourceRoots);
        }
        String key = className.trim();
        CachedResolution cached = resolutionCache.computeIfAbsent(
                key,
                name -> new CachedResolution(
                        sourceCodeProvider.resolveSource(name, effectiveSourceRoots), false));
        return cached.result;
    }

    /** Resolves the declaring-class source file for a single statement. */
    public Optional<StatementSourceResolution> resolveStatement(Statement statement) {
        if (statement == null) {
            return Optional.empty();
        }
        int position = statementPosition(statement);
        String statementId = position >= 0 ? LlmPostProcessingReferences.statementId(position) : "";
        return resolveStatement(statementId, position, statement);
    }

    /** Resolves declaring-class source files for all method and constructor calls in a test case. */
    public List<StatementSourceResolution> resolveTestCase(TestCase test) {
        if (test == null) {
            return Collections.emptyList();
        }
        List<StatementSourceResolution> resolutions = new ArrayList<>();
        for (int position = 0; position < test.size(); position++) {
            Statement statement = test.getStatement(position);
            String statementId = LlmPostProcessingReferences.statementId(position);
            resolveStatement(statementId, position, statement).ifPresent(resolutions::add);
        }
        return Collections.unmodifiableList(resolutions);
    }

    private Optional<StatementSourceResolution> resolveStatement(String statementId,
                                                                 int position,
                                                                 Statement statement) {
        Optional<Class<?>> declaringClass = declaringClassOf(statement);
        if (!declaringClass.isPresent()) {
            return Optional.empty();
        }
        Class<?> target = declaringClass.get();
        SourceResolutionResult resolution = resolveClass(target);
        return Optional.of(new StatementSourceResolution(statementId, position, target, resolution));
    }

    private static int statementPosition(Statement statement) {
        try {
            return statement.getPosition();
        } catch (AssertionError e) {
            return -1;
        }
    }

    private static List<Path> buildEffectiveSourceRoots(PostProcessingOptions options) {
        Set<Path> roots = new LinkedHashSet<>(options.sourceRoots());
        String sourcePath = options.sourcePath();
        if (!sourcePath.isEmpty()) {
            roots.add(Paths.get(sourcePath).normalize());
        }
        return Collections.unmodifiableList(new ArrayList<>(roots));
    }

    private static final class CachedResolution {
        private final SourceResolutionResult result;
        private final boolean classBacked;

        private CachedResolution(SourceResolutionResult result, boolean classBacked) {
            this.result = result;
            this.classBacked = classBacked;
        }
    }

    public static final class StatementSourceResolution {
        private final String statementId;
        private final int statementPosition;
        private final Class<?> declaringClass;
        private final SourceResolutionResult resolution;

        public StatementSourceResolution(String statementId,
                                         int statementPosition,
                                         Class<?> declaringClass,
                                         SourceResolutionResult resolution) {
            this.statementId = statementId == null ? "" : statementId;
            this.statementPosition = statementPosition;
            this.declaringClass = declaringClass;
            this.resolution = resolution;
        }

        public String statementId() {
            return statementId;
        }

        public int statementPosition() {
            return statementPosition;
        }

        public Class<?> declaringClass() {
            return declaringClass;
        }

        public SourceResolutionResult resolution() {
            return resolution;
        }
    }
}
