package org.evosuite.llm.postprocess;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.TypeDeclaration;
import org.evosuite.llm.postprocess.JavaSourceDocumentationExtractor.MemberDocumentation;
import org.evosuite.llm.postprocess.JavaSourceDocumentationExtractor.ParsedCompilationUnit;
import org.evosuite.llm.postprocess.MemberSignatureMatcher.MatchStatus;
import org.evosuite.llm.postprocess.MemberSignatureMatcher.SignatureMatch;
import org.evosuite.llm.prompt.SourceCodeProvider.ResolutionStatus;
import org.evosuite.llm.prompt.SourceCodeProvider.SourceResolutionResult;
import org.evosuite.testcase.TestCase;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.Statement;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class TestDocumentationExtractor {

    private static final Logger logger = LoggerFactory.getLogger(TestDocumentationExtractor.class);

    public enum ExtractionReasonCode {
        DOCUMENTED,
        CLASS_JAVADOC_ONLY,
        IMPLICIT_DEFAULT_CONSTRUCTOR,
        NO_DOCUMENTATION,
        EXTERNAL_CLASS,
        SOURCE_NOT_FOUND,
        FILE_TOO_LARGE,
        SOURCE_IO_ERROR,
        UNSUPPORTED_CLASS,
        PARSE_FAILED,
        TYPE_NOT_FOUND,
        MEMBER_NOT_FOUND,
        SIGNATURE_AMBIGUOUS
    }

    public enum DocumentationCoverageOutcome {
        FULL_DOCUMENTATION,
        PARTIAL_DOCUMENTATION,
        FALLBACK_SIGNATURE_ONLY,
        NO_CALLABLE_STATEMENTS
    }

    public enum MemberKind {
        CONSTRUCTOR,
        METHOD
    }

    private final PostProcessingOptions options;
    private final DeclaringClassSourceResolver sourceResolver;
    private final JavaSourceDocumentationExtractor documentationExtractor;
    private final MemberSignatureMatcher signatureMatcher;

    /** Creates an extractor using default resolver, parser, and matcher collaborators. */
    public TestDocumentationExtractor(PostProcessingOptions options) {
        this(options,
                new DeclaringClassSourceResolver(options),
                new JavaSourceDocumentationExtractor(),
                new MemberSignatureMatcher());
    }

    /** Creates an extractor using explicit resolver, parser, and matcher collaborators. */
    public TestDocumentationExtractor(PostProcessingOptions options,
                                      DeclaringClassSourceResolver sourceResolver,
                                      JavaSourceDocumentationExtractor documentationExtractor,
                                      MemberSignatureMatcher signatureMatcher) {
        if (options == null) {
            throw new IllegalArgumentException("Post-processing options must not be null");
        }
        this.options = options;
        this.sourceResolver = sourceResolver == null
                ? new DeclaringClassSourceResolver(options)
                : sourceResolver;
        this.documentationExtractor = documentationExtractor == null
                ? new JavaSourceDocumentationExtractor()
                : documentationExtractor;
        this.signatureMatcher = signatureMatcher == null
                ? new MemberSignatureMatcher()
                : signatureMatcher;
    }

    /** Extracts documentation and best-effort signature fallback context for all calls in a test. */
    public TestDocumentationResult extract(TestCase test) {
        CutClassContext cutContext = extractCutClassContext();
        if (test == null) {
            return new TestDocumentationResult(
                    options.targetClass(),
                    cutContext.classJavadoc,
                    cutContext.reasonCode,
                    cutContext.detail,
                    Collections.emptyList(),
                    DocumentationCoverageOutcome.NO_CALLABLE_STATEMENTS);
        }
        List<StatementDocumentation> entries = new ArrayList<>();
        int fullyDocumentedCount = 0;
        int anyDocumentedCount = 0;
        for (int position = 0; position < test.size(); position++) {
            Statement statement = test.getStatement(position);
            String statementId = LlmPostProcessingReferences.statementId(position);
            Optional<StatementDocumentation> extracted = extractStatement(statementId, position, statement);
            if (extracted.isPresent()) {
                StatementDocumentation entry = extracted.get();
                entries.add(entry);
                if (entry.reasonCode() == ExtractionReasonCode.DOCUMENTED) {
                    fullyDocumentedCount++;
                }
                if (entry.hasDocumentation()) {
                    anyDocumentedCount++;
                }
            }
        }
        DocumentationCoverageOutcome outcome = classifyOutcome(
                entries.size(), fullyDocumentedCount, anyDocumentedCount, cutContext.classJavadoc != null);
        TestDocumentationResult result = new TestDocumentationResult(
                options.targetClass(),
                cutContext.classJavadoc,
                cutContext.reasonCode,
                cutContext.detail,
                entries,
                outcome);
        logTestSummary(outcome, fullyDocumentedCount, anyDocumentedCount, entries, cutContext);
        logger.debug("Documentation extraction stats for target={}: {}",
                options.targetClass(),
                result.statistics().toSummaryString());
        return result;
    }

    /** Extracts documentation or best-effort fallback details for a single statement. */
    public Optional<StatementDocumentation> extractStatement(Statement statement) {
        if (statement == null) {
            return Optional.empty();
        }
        int position = statementPosition(statement);
        String statementId = position >= 0 ? LlmPostProcessingReferences.statementId(position) : "";
        return extractStatement(statementId, position, statement);
    }

    private Optional<StatementDocumentation> extractStatement(String statementId,
                                                              int position,
                                                              Statement statement) {
        CallableMetadata metadata = extractCallableMetadata(statement);
        if (metadata == null) {
            return Optional.empty();
        }
        StatementDocumentation result = extractForCallable(statementId, position, statement, metadata);
        if (result.reasonCode() != ExtractionReasonCode.DOCUMENTED) {
            logger.debug("Documentation extraction fallback for {} [{}]: reason={}, hasPartialDocs={}, detail={}",
                    result.statementId(),
                    result.memberSignature(),
                    result.reasonCode(),
                    result.hasDocumentation(),
                    result.detail());
        }
        return Optional.of(result);
    }

    private StatementDocumentation extractForCallable(String statementId,
                                                      int position,
                                                      Statement statement,
                                                      CallableMetadata metadata) {
        Class<?> declaringClass = metadata.declaringClass;
        PostProcessingOptions.EvidencePolicy policy = options.evidencePolicy();
        SourceResolutionResult resolution = sourceResolver.resolveClass(declaringClass);
        Path sourcePath = resolution.sourcePath().orElse(null);

        if (!resolution.isFound()) {
            ExtractionReasonCode reason = mapResolutionStatus(resolution.status());
            String detail = nonEmptyOrDefault(
                    resolution.detail(),
                    "Source unavailable for " + declaringClass.getName() + " (" + resolution.status() + ")");
            return new StatementDocumentation(
                    statementId,
                    position,
                    declaringClass.getName(),
                    metadata.memberKind,
                    metadata.signature,
                    reason,
                    MemberDocumentation.empty(),
                    sourcePath,
                    detail);
        }

        String sourceCode = resolution.sourceCode().orElse("");
        ParsedCompilationUnit parsed = documentationExtractor.parse(sourcePath, sourceCode);
        if (!parsed.isParsed() || !parsed.compilationUnit().isPresent()) {
            String detail = nonEmptyOrDefault(parsed.parseError(), "Failed to parse Java source");
            return new StatementDocumentation(
                    statementId,
                    position,
                    declaringClass.getName(),
                    metadata.memberKind,
                    metadata.signature,
                    ExtractionReasonCode.PARSE_FAILED,
                    MemberDocumentation.empty(),
                    sourcePath,
                    detail);
        }

        CompilationUnit compilationUnit = parsed.compilationUnit().get();
        Optional<TypeDeclaration<?>> declaringTypeOpt = documentationExtractor.findTypeDeclaration(
                compilationUnit, declaringClass.getName());
        if (!declaringTypeOpt.isPresent()) {
            String detail = "Declaring type " + declaringClass.getName() + " not found in "
                    + (sourcePath == null ? "source" : sourcePath);
            return new StatementDocumentation(
                    statementId,
                    position,
                    declaringClass.getName(),
                    metadata.memberKind,
                    metadata.signature,
                    ExtractionReasonCode.TYPE_NOT_FOUND,
                    MemberDocumentation.empty(),
                    sourcePath,
                    detail);
        }

        TypeDeclaration<?> declaringType = declaringTypeOpt.get();
        SignatureMatch match = signatureMatcher.matchStatement(compilationUnit, declaringType, statement);
        if (match.status() == MatchStatus.MATCHED && match.declaration().isPresent()) {
            MemberDocumentation rawDocs = documentationExtractor.extractMemberDocumentation(
                    declaringType, match.declaration().get());
            MemberDocumentation filteredDocs = rawDocs.filtered(policy);
            if (filteredDocs.hasMemberDocumentation()) {
                return new StatementDocumentation(
                        statementId,
                        position,
                        declaringClass.getName(),
                        metadata.memberKind,
                        metadata.signature,
                        ExtractionReasonCode.DOCUMENTED,
                        filteredDocs,
                        sourcePath,
                        "");
            }
            if (filteredDocs.hasClassJavadoc()) {
                return new StatementDocumentation(
                        statementId,
                        position,
                        declaringClass.getName(),
                        metadata.memberKind,
                        metadata.signature,
                        ExtractionReasonCode.CLASS_JAVADOC_ONLY,
                        filteredDocs,
                        sourcePath,
                        buildClassJavadocOnlyDetail(rawDocs));
            }
            return new StatementDocumentation(
                    statementId,
                    position,
                    declaringClass.getName(),
                    metadata.memberKind,
                    metadata.signature,
                    ExtractionReasonCode.NO_DOCUMENTATION,
                    filteredDocs,
                    sourcePath,
                    buildNoDocumentationDetail(rawDocs));
        }

        MemberDocumentation partialTypeDocs = documentationExtractor
                .extractTypeDocumentation(declaringType)
                .filtered(policy);

        if (match.status() == MatchStatus.IMPLICIT_DEFAULT_CONSTRUCTOR) {
            String detail = partialTypeDocs.hasAnyDocumentation()
                    ? "Implicit default constructor; extracted class Javadoc only"
                    : "Implicit default constructor; no class Javadoc available";
            return new StatementDocumentation(
                    statementId,
                    position,
                    declaringClass.getName(),
                    metadata.memberKind,
                    metadata.signature,
                    ExtractionReasonCode.IMPLICIT_DEFAULT_CONSTRUCTOR,
                    partialTypeDocs,
                    sourcePath,
                    detail);
        }

        ExtractionReasonCode reason = match.status() == MatchStatus.AMBIGUOUS
                ? ExtractionReasonCode.SIGNATURE_AMBIGUOUS
                : ExtractionReasonCode.MEMBER_NOT_FOUND;
        String detail = nonEmptyOrDefault(match.detail(), "Unable to match declaration for " + metadata.signature);
        return new StatementDocumentation(
                statementId,
                position,
                declaringClass.getName(),
                metadata.memberKind,
                metadata.signature,
                reason,
                partialTypeDocs,
                sourcePath,
                detail);
    }

    private CutClassContext extractCutClassContext() {
        String targetClass = options.targetClass().trim();
        if (targetClass.isEmpty() || !options.evidencePolicy().includeClassJavadoc()) {
            return CutClassContext.absent();
        }
        SourceResolutionResult resolution = sourceResolver.resolveClassName(targetClass);
        if (!resolution.isFound()) {
            ExtractionReasonCode reason = mapResolutionStatus(resolution.status());
            String detail = nonEmptyOrDefault(
                    resolution.detail(),
                    "CUT source unavailable for " + targetClass + " (" + resolution.status() + ")");
            logger.debug("CUT class Javadoc fallback for {}: reason={}, detail={}", targetClass, reason, detail);
            return new CutClassContext(null, reason, detail);
        }
        Path sourcePath = resolution.sourcePath().orElse(null);
        ParsedCompilationUnit parsed = documentationExtractor.parse(
                sourcePath, resolution.sourceCode().orElse(""));
        if (!parsed.isParsed() || !parsed.compilationUnit().isPresent()) {
            String detail = nonEmptyOrDefault(parsed.parseError(), "Failed to parse CUT source");
            logger.debug("CUT class Javadoc fallback for {}: reason={}, detail={}",
                    targetClass, ExtractionReasonCode.PARSE_FAILED, detail);
            return new CutClassContext(null, ExtractionReasonCode.PARSE_FAILED, detail);
        }
        Optional<TypeDeclaration<?>> declaringTypeOpt = documentationExtractor.findTypeDeclaration(
                parsed.compilationUnit().get(), targetClass);
        if (!declaringTypeOpt.isPresent()) {
            String detail = "Target class " + targetClass + " not found in "
                    + (sourcePath == null ? "source" : sourcePath);
            logger.debug("CUT class Javadoc fallback for {}: reason={}, detail={}",
                    targetClass, ExtractionReasonCode.TYPE_NOT_FOUND, detail);
            return new CutClassContext(null, ExtractionReasonCode.TYPE_NOT_FOUND, detail);
        }
        Optional<String> classJavadoc = documentationExtractor.extractClassJavadoc(declaringTypeOpt.get());
        if (classJavadoc.isPresent()) {
            return new CutClassContext(classJavadoc.get(), ExtractionReasonCode.DOCUMENTED, "");
        }
        String detail = "No class Javadoc found for target class " + targetClass;
        logger.debug("CUT class Javadoc fallback for {}: reason={}, detail={}",
                targetClass, ExtractionReasonCode.NO_DOCUMENTATION, detail);
        return new CutClassContext(null, ExtractionReasonCode.NO_DOCUMENTATION, detail);
    }

    private void logTestSummary(DocumentationCoverageOutcome outcome,
                                int fullyDocumentedCount,
                                int anyDocumentedCount,
                                List<StatementDocumentation> entries,
                                CutClassContext cutContext) {
        if (outcome != DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION
                && outcome != DocumentationCoverageOutcome.FALLBACK_SIGNATURE_ONLY) {
            return;
        }
        Map<ExtractionReasonCode, Integer> reasonCounts = new LinkedHashMap<>();
        for (StatementDocumentation entry : entries) {
            reasonCounts.merge(entry.reasonCode(), 1, Integer::sum);
        }
        logger.debug("Best-effort documentation extraction for target={}: outcome={}, fullyDocumented={}/{}, "
                        + "withAnyDocs={}/{}, cutClassJavadoc={}, reasonCodes={}",
                options.targetClass(),
                outcome,
                fullyDocumentedCount,
                entries.size(),
                anyDocumentedCount,
                entries.size(),
                cutContext.classJavadoc != null,
                reasonCounts);
    }

    private static DocumentationCoverageOutcome classifyOutcome(int totalCallableStatements,
                                                                int fullyDocumentedStatements,
                                                                int anyDocumentedStatements,
                                                                boolean hasCutClassJavadoc) {
        if (totalCallableStatements == 0) {
            return DocumentationCoverageOutcome.NO_CALLABLE_STATEMENTS;
        }
        if (fullyDocumentedStatements == totalCallableStatements) {
            return DocumentationCoverageOutcome.FULL_DOCUMENTATION;
        }
        if (anyDocumentedStatements > 0 || hasCutClassJavadoc) {
            return DocumentationCoverageOutcome.PARTIAL_DOCUMENTATION;
        }
        return DocumentationCoverageOutcome.FALLBACK_SIGNATURE_ONLY;
    }

    private static ExtractionReasonCode mapResolutionStatus(ResolutionStatus status) {
        if (status == null) {
            return ExtractionReasonCode.SOURCE_NOT_FOUND;
        }
        switch (status) {
            case EXTERNAL_CLASS:
                return ExtractionReasonCode.EXTERNAL_CLASS;
            case FILE_TOO_LARGE:
                return ExtractionReasonCode.FILE_TOO_LARGE;
            case IO_ERROR:
                return ExtractionReasonCode.SOURCE_IO_ERROR;
            case UNSUPPORTED_CLASS:
                return ExtractionReasonCode.UNSUPPORTED_CLASS;
            case NOT_FOUND:
            case FOUND:
            default:
                return ExtractionReasonCode.SOURCE_NOT_FOUND;
        }
    }

    private static String buildClassJavadocOnlyDetail(MemberDocumentation rawDocs) {
        if (rawDocs.hasMemberDocumentation()) {
            return "Member documentation present in source but excluded by evidence policy; "
                    + "extracted class Javadoc only";
        }
        return "No member Javadoc or comments found in source; extracted class Javadoc only";
    }

    private static String buildNoDocumentationDetail(MemberDocumentation rawDocs) {
        if (rawDocs.hasAnyDocumentation()) {
            return "Documentation present in source but excluded by evidence policy";
        }
        return "No documentation found in source for matched member";
    }

    private static CallableMetadata extractCallableMetadata(Statement statement) {
        if (statement instanceof MethodStatement) {
            GenericMethod genericMethod = ((MethodStatement) statement).getMethod();
            if (genericMethod == null || genericMethod.getMethod() == null) {
                return null;
            }
            Method method = genericMethod.getMethod();
            return new CallableMetadata(
                    method.getDeclaringClass(),
                    MemberKind.METHOD,
                    formatMethodSignature(method));
        }
        if (statement instanceof ConstructorStatement) {
            GenericConstructor genericConstructor = ((ConstructorStatement) statement).getConstructor();
            if (genericConstructor == null || genericConstructor.getConstructor() == null) {
                return null;
            }
            Constructor<?> constructor = genericConstructor.getConstructor();
            return new CallableMetadata(
                    constructor.getDeclaringClass(),
                    MemberKind.CONSTRUCTOR,
                    formatConstructorSignature(constructor));
        }
        return null;
    }

    private static String formatMethodSignature(Method method) {
        StringBuilder builder = new StringBuilder();
        builder.append(formatTypeName(method.getDeclaringClass()))
                .append('.')
                .append(method.getName())
                .append('(');
        appendParameterList(builder, method.getParameterTypes(), method.isVarArgs());
        builder.append(")->")
                .append(formatTypeName(method.getReturnType()));
        appendThrowsClause(builder, method.getExceptionTypes());
        return builder.toString();
    }

    private static String formatConstructorSignature(Constructor<?> constructor) {
        Class<?> declaringClass = constructor.getDeclaringClass();
        Class<?>[] params = normalizeConstructorParameters(constructor);
        StringBuilder builder = new StringBuilder();
        builder.append("new ")
                .append(formatTypeName(declaringClass))
                .append('(');
        appendParameterList(builder, params, constructor.isVarArgs());
        builder.append(')');
        appendThrowsClause(builder, constructor.getExceptionTypes());
        return builder.toString();
    }

    private static Class<?>[] normalizeConstructorParameters(Constructor<?> constructor) {
        Class<?>[] params = constructor.getParameterTypes();
        Class<?> declaringClass = constructor.getDeclaringClass();
        if (declaringClass.isEnum()
                && params.length >= 2
                && params[0] == String.class
                && params[1] == int.class) {
            return Arrays.copyOfRange(params, 2, params.length);
        }
        Class<?> enclosingClass = declaringClass.getEnclosingClass();
        if (enclosingClass != null
                && !Modifier.isStatic(declaringClass.getModifiers())
                && params.length >= 1
                && params[0] == enclosingClass) {
            return Arrays.copyOfRange(params, 1, params.length);
        }
        return params;
    }

    private static void appendParameterList(StringBuilder builder, Class<?>[] params, boolean varArgs) {
        for (int i = 0; i < params.length; i++) {
            if (i > 0) {
                builder.append(", ");
            }
            Class<?> param = params[i];
            if (varArgs && i == params.length - 1 && param.isArray()) {
                builder.append(formatTypeName(param.getComponentType())).append("...");
            } else {
                builder.append(formatTypeName(param));
            }
        }
    }

    private static void appendThrowsClause(StringBuilder builder, Class<?>[] exceptionTypes) {
        if (exceptionTypes == null || exceptionTypes.length == 0) {
            return;
        }
        builder.append(" throws ");
        for (int i = 0; i < exceptionTypes.length; i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(formatTypeName(exceptionTypes[i]));
        }
    }

    private static String formatTypeName(Class<?> type) {
        if (type == null) {
            return "";
        }
        if (type.isArray()) {
            return formatTypeName(type.getComponentType()) + "[]";
        }
        Class<?> enclosing = type.getEnclosingClass();
        String simpleName = type.getSimpleName();
        if (enclosing != null && !simpleName.isEmpty()) {
            return formatTypeName(enclosing) + "." + simpleName;
        }
        return simpleName.isEmpty() ? type.getName() : simpleName;
    }

    private static int statementPosition(Statement statement) {
        try {
            return statement.getPosition();
        } catch (AssertionError e) {
            return -1;
        }
    }

    private static String nonEmptyOrDefault(String value, String fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        return value.trim();
    }

    private static final class CallableMetadata {
        private final Class<?> declaringClass;
        private final MemberKind memberKind;
        private final String signature;

        private CallableMetadata(Class<?> declaringClass, MemberKind memberKind, String signature) {
            this.declaringClass = declaringClass;
            this.memberKind = memberKind;
            this.signature = signature;
        }
    }

    private static final class CutClassContext {
        private final String classJavadoc;
        private final ExtractionReasonCode reasonCode;
        private final String detail;

        private CutClassContext(String classJavadoc, ExtractionReasonCode reasonCode, String detail) {
            this.classJavadoc = classJavadoc;
            this.reasonCode = reasonCode;
            this.detail = detail == null ? "" : detail;
        }

        private static CutClassContext absent() {
            return new CutClassContext(null, null, "");
        }
    }

    public static final class StatementDocumentation {
        private final String statementId;
        private final int statementPosition;
        private final String declaringClassName;
        private final MemberKind memberKind;
        private final String memberSignature;
        private final ExtractionReasonCode reasonCode;
        private final MemberDocumentation documentation;
        private final Path sourcePath;
        private final String detail;

        /** Creates an immutable documentation extraction entry for one callable statement. */
        public StatementDocumentation(String statementId,
                                      int statementPosition,
                                      String declaringClassName,
                                      MemberKind memberKind,
                                      String memberSignature,
                                      ExtractionReasonCode reasonCode,
                                      MemberDocumentation documentation,
                                      Path sourcePath,
                                      String detail) {
            this.statementId = statementId == null ? "" : statementId;
            this.statementPosition = statementPosition;
            this.declaringClassName = declaringClassName == null ? "" : declaringClassName;
            this.memberKind = memberKind;
            this.memberSignature = memberSignature == null ? "" : memberSignature;
            this.reasonCode = reasonCode;
            this.documentation = documentation == null ? MemberDocumentation.empty() : documentation;
            this.sourcePath = sourcePath;
            this.detail = detail == null ? "" : detail;
        }

        public String statementId() {
            return statementId;
        }

        public int statementPosition() {
            return statementPosition;
        }

        public String declaringClassName() {
            return declaringClassName;
        }

        public MemberKind memberKind() {
            return memberKind;
        }

        public String memberSignature() {
            return memberSignature;
        }

        public ExtractionReasonCode reasonCode() {
            return reasonCode;
        }

        public MemberDocumentation documentation() {
            return documentation;
        }

        public boolean hasDocumentation() {
            return documentation.hasAnyDocumentation();
        }

        public boolean hasMemberDocumentation() {
            return documentation.hasMemberDocumentation();
        }

        public Optional<Path> sourcePath() {
            return Optional.ofNullable(sourcePath);
        }

        public String detail() {
            return detail;
        }
    }

    public static final class TestDocumentationResult {
        private final String targetClass;
        private final String cutClassJavadoc;
        private final ExtractionReasonCode cutReasonCode;
        private final String cutDetail;
        private final List<StatementDocumentation> entries;
        private final DocumentationCoverageOutcome coverageOutcome;
        private final DocumentationExtractionStatistics statistics;

        /** Creates an immutable test-level documentation extraction result. */
        public TestDocumentationResult(String targetClass,
                                       String cutClassJavadoc,
                                       ExtractionReasonCode cutReasonCode,
                                       String cutDetail,
                                       List<StatementDocumentation> entries,
                                       DocumentationCoverageOutcome coverageOutcome) {
            this.targetClass = targetClass == null ? "" : targetClass;
            this.cutClassJavadoc = cutClassJavadoc;
            this.cutReasonCode = cutReasonCode;
            this.cutDetail = cutDetail == null ? "" : cutDetail;
            this.entries = entries == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(entries));
            this.coverageOutcome = coverageOutcome;
            this.statistics = DocumentationExtractionStatistics.from(this);
        }

        public String targetClass() {
            return targetClass;
        }

        public Optional<String> cutClassJavadoc() {
            return Optional.ofNullable(cutClassJavadoc);
        }

        public Optional<ExtractionReasonCode> cutReasonCode() {
            return Optional.ofNullable(cutReasonCode);
        }

        public String cutDetail() {
            return cutDetail;
        }

        public List<StatementDocumentation> entries() {
            return entries;
        }

        public DocumentationCoverageOutcome coverageOutcome() {
            return coverageOutcome;
        }

        public DocumentationExtractionStatistics statistics() {
            return statistics;
        }

        public boolean shouldProceedWithPrompt() {
            return true;
        }

        /** Returns whether CUT-level or any statement-level documentation was extracted. */
        public boolean hasAnyDocumentation() {
            if (cutClassJavadoc != null) {
                return true;
            }
            for (StatementDocumentation entry : entries) {
                if (entry.hasDocumentation()) {
                    return true;
                }
            }
            return false;
        }
    }
}
