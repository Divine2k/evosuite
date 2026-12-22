package org.evosuite.llm.postprocess;

import org.evosuite.llm.postprocess.JavaSourceDocumentationExtractor.MemberDocumentation;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.DocumentationCoverageOutcome;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.ExtractionReasonCode;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.MemberKind;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.StatementDocumentation;
import org.evosuite.llm.postprocess.TestDocumentationExtractor.TestDocumentationResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class DocumentationExtractionStatistics {

    private static final DocumentationExtractionStatistics EMPTY = new DocumentationExtractionStatistics(
            0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0,
            new EnumMap<>(ExtractionReasonCode.class),
            new EnumMap<>(DocumentationCoverageOutcome.class));

    private final int totalTests;
    private final int testsWithCutClassJavadoc;
    private final int testsMissingCutClassJavadoc;
    private final int totalCallableStatements;
    private final int constructorStatements;
    private final int methodStatements;
    private final int classJavadocFound;
    private final int memberJavadocFound;
    private final int attachedCommentsFound;
    private final int bodyCommentsFound;
    private final int methodCommentsFound;
    private final int memberDocumentationFound;
    private final int anyDocumentationFound;
    private final Map<ExtractionReasonCode, Integer> reasonCodeCounts;
    private final Map<DocumentationCoverageOutcome, Integer> outcomeCounts;

    private DocumentationExtractionStatistics(int totalTests,
                                              int testsWithCutClassJavadoc,
                                              int testsMissingCutClassJavadoc,
                                              int totalCallableStatements,
                                              int constructorStatements,
                                              int methodStatements,
                                              int classJavadocFound,
                                              int memberJavadocFound,
                                              int attachedCommentsFound,
                                              int bodyCommentsFound,
                                              int methodCommentsFound,
                                              int memberDocumentationFound,
                                              int anyDocumentationFound,
                                              Map<ExtractionReasonCode, Integer> reasonCodeCounts,
                                              Map<DocumentationCoverageOutcome, Integer> outcomeCounts) {
        this.totalTests = totalTests;
        this.testsWithCutClassJavadoc = testsWithCutClassJavadoc;
        this.testsMissingCutClassJavadoc = testsMissingCutClassJavadoc;
        this.totalCallableStatements = totalCallableStatements;
        this.constructorStatements = constructorStatements;
        this.methodStatements = methodStatements;
        this.classJavadocFound = classJavadocFound;
        this.memberJavadocFound = memberJavadocFound;
        this.attachedCommentsFound = attachedCommentsFound;
        this.bodyCommentsFound = bodyCommentsFound;
        this.methodCommentsFound = methodCommentsFound;
        this.memberDocumentationFound = memberDocumentationFound;
        this.anyDocumentationFound = anyDocumentationFound;
        this.reasonCodeCounts = Collections.unmodifiableMap(copyNonZeroEnumMap(
                reasonCodeCounts, ExtractionReasonCode.class));
        this.outcomeCounts = Collections.unmodifiableMap(copyNonZeroEnumMap(
                outcomeCounts, DocumentationCoverageOutcome.class));
    }

    public static DocumentationExtractionStatistics empty() {
        return EMPTY;
    }

    public static Collector collector() {
        return new Collector();
    }

    /** Computes extraction statistics for a single test documentation result. */
    public static DocumentationExtractionStatistics from(TestDocumentationResult result) {
        if (result == null) {
            return EMPTY;
        }
        int cutFound = 0;
        int cutMissing = 0;
        if (result.cutClassJavadoc().isPresent()) {
            cutFound = 1;
        } else if (result.cutReasonCode().isPresent() || !result.targetClass().trim().isEmpty()) {
            cutMissing = 1;
        }
        int totalCalls = 0;
        int ctors = 0;
        int methods = 0;
        int classJavadoc = 0;
        int memberJavadoc = 0;
        int attachedComments = 0;
        int bodyComments = 0;
        int methodComments = 0;
        int memberDocs = 0;
        int anyDocs = 0;
        EnumMap<ExtractionReasonCode, Integer> reasons = new EnumMap<>(ExtractionReasonCode.class);

        for (StatementDocumentation entry : result.entries()) {
            totalCalls++;
            if (entry.memberKind() == MemberKind.CONSTRUCTOR) {
                ctors++;
            } else if (entry.memberKind() == MemberKind.METHOD) {
                methods++;
            }
            MemberDocumentation doc = entry.documentation();
            if (doc.hasClassJavadoc()) {
                classJavadoc++;
            }
            if (doc.hasMemberJavadoc()) {
                memberJavadoc++;
            }
            if (doc.hasAttachedComments()) {
                attachedComments++;
            }
            if (doc.hasBodyComments()) {
                bodyComments++;
            }
            if (doc.hasAnyMethodComments()) {
                methodComments++;
            }
            if (entry.hasMemberDocumentation()) {
                memberDocs++;
            }
            if (entry.hasDocumentation()) {
                anyDocs++;
            }
            if (entry.reasonCode() != null) {
                reasons.merge(entry.reasonCode(), 1, Integer::sum);
            }
        }

        EnumMap<DocumentationCoverageOutcome, Integer> outcomes = new EnumMap<>(DocumentationCoverageOutcome.class);
        if (result.coverageOutcome() != null) {
            outcomes.put(result.coverageOutcome(), 1);
        }

        return new DocumentationExtractionStatistics(
                1,
                cutFound,
                cutMissing,
                totalCalls,
                ctors,
                methods,
                classJavadoc,
                memberJavadoc,
                attachedComments,
                bodyComments,
                methodComments,
                memberDocs,
                anyDocs,
                reasons,
                outcomes);
    }

    /** Returns a new statistics snapshot summing this snapshot with another. */
    public DocumentationExtractionStatistics merge(DocumentationExtractionStatistics other) {
        if (other == null || other.totalTests == 0) {
            return this;
        }
        if (this.totalTests == 0) {
            return other;
        }
        EnumMap<ExtractionReasonCode, Integer> mergedReasons = copyNonZeroEnumMap(
                this.reasonCodeCounts, ExtractionReasonCode.class);
        for (Map.Entry<ExtractionReasonCode, Integer> entry : other.reasonCodeCounts.entrySet()) {
            mergedReasons.merge(entry.getKey(), entry.getValue(), Integer::sum);
        }
        EnumMap<DocumentationCoverageOutcome, Integer> mergedOutcomes = copyNonZeroEnumMap(
                this.outcomeCounts, DocumentationCoverageOutcome.class);
        for (Map.Entry<DocumentationCoverageOutcome, Integer> entry : other.outcomeCounts.entrySet()) {
            mergedOutcomes.merge(entry.getKey(), entry.getValue(), Integer::sum);
        }
        return new DocumentationExtractionStatistics(
                this.totalTests + other.totalTests,
                this.testsWithCutClassJavadoc + other.testsWithCutClassJavadoc,
                this.testsMissingCutClassJavadoc + other.testsMissingCutClassJavadoc,
                this.totalCallableStatements + other.totalCallableStatements,
                this.constructorStatements + other.constructorStatements,
                this.methodStatements + other.methodStatements,
                this.classJavadocFound + other.classJavadocFound,
                this.memberJavadocFound + other.memberJavadocFound,
                this.attachedCommentsFound + other.attachedCommentsFound,
                this.bodyCommentsFound + other.bodyCommentsFound,
                this.methodCommentsFound + other.methodCommentsFound,
                this.memberDocumentationFound + other.memberDocumentationFound,
                this.anyDocumentationFound + other.anyDocumentationFound,
                mergedReasons,
                mergedOutcomes);
    }

    public int totalTests() {
        return totalTests;
    }

    public int testsWithCutClassJavadoc() {
        return testsWithCutClassJavadoc;
    }

    public int testsMissingCutClassJavadoc() {
        return testsMissingCutClassJavadoc;
    }

    public int totalCallableStatements() {
        return totalCallableStatements;
    }

    public int constructorStatements() {
        return constructorStatements;
    }

    public int methodStatements() {
        return methodStatements;
    }

    public int classJavadocFound() {
        return classJavadocFound;
    }

    public int classJavadocMissing() {
        return totalCallableStatements - classJavadocFound;
    }

    public int memberJavadocFound() {
        return memberJavadocFound;
    }

    public int memberJavadocMissing() {
        return totalCallableStatements - memberJavadocFound;
    }

    public int attachedCommentsFound() {
        return attachedCommentsFound;
    }

    public int attachedCommentsMissing() {
        return totalCallableStatements - attachedCommentsFound;
    }

    public int bodyCommentsFound() {
        return bodyCommentsFound;
    }

    public int bodyCommentsMissing() {
        return totalCallableStatements - bodyCommentsFound;
    }

    public int methodCommentsFound() {
        return methodCommentsFound;
    }

    public int methodCommentsMissing() {
        return totalCallableStatements - methodCommentsFound;
    }

    public int memberDocumentationFound() {
        return memberDocumentationFound;
    }

    public int memberDocumentationMissing() {
        return totalCallableStatements - memberDocumentationFound;
    }

    public int anyDocumentationFound() {
        return anyDocumentationFound;
    }

    public int anyDocumentationMissing() {
        return totalCallableStatements - anyDocumentationFound;
    }

    public double classJavadocCoverageRate() {
        return rate(classJavadocFound, totalCallableStatements);
    }

    public double memberJavadocCoverageRate() {
        return rate(memberJavadocFound, totalCallableStatements);
    }

    public double attachedCommentsCoverageRate() {
        return rate(attachedCommentsFound, totalCallableStatements);
    }

    public double bodyCommentsCoverageRate() {
        return rate(bodyCommentsFound, totalCallableStatements);
    }

    public double methodCommentsCoverageRate() {
        return rate(methodCommentsFound, totalCallableStatements);
    }

    public double memberDocumentationCoverageRate() {
        return rate(memberDocumentationFound, totalCallableStatements);
    }

    public double anyDocumentationCoverageRate() {
        return rate(anyDocumentationFound, totalCallableStatements);
    }

    public int countFor(ExtractionReasonCode reasonCode) {
        return reasonCode == null ? 0 : reasonCodeCounts.getOrDefault(reasonCode, 0);
    }

    public Map<ExtractionReasonCode, Integer> reasonCodeCounts() {
        return reasonCodeCounts;
    }

    public int countFor(DocumentationCoverageOutcome outcome) {
        return outcome == null ? 0 : outcomeCounts.getOrDefault(outcome, 0);
    }

    public Map<DocumentationCoverageOutcome, Integer> outcomeCounts() {
        return outcomeCounts;
    }

    /** Returns a structured key-value representation suitable for JSON trace recording. */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalTests", totalTests);
        map.put("testsWithCutClassJavadoc", testsWithCutClassJavadoc);
        map.put("testsMissingCutClassJavadoc", testsMissingCutClassJavadoc);
        map.put("totalCallableStatements", totalCallableStatements);
        map.put("constructorStatements", constructorStatements);
        map.put("methodStatements", methodStatements);
        map.put("classJavadocFound", classJavadocFound);
        map.put("classJavadocMissing", classJavadocMissing());
        map.put("memberJavadocFound", memberJavadocFound);
        map.put("memberJavadocMissing", memberJavadocMissing());
        map.put("attachedCommentsFound", attachedCommentsFound);
        map.put("attachedCommentsMissing", attachedCommentsMissing());
        map.put("bodyCommentsFound", bodyCommentsFound);
        map.put("bodyCommentsMissing", bodyCommentsMissing());
        map.put("methodCommentsFound", methodCommentsFound);
        map.put("methodCommentsMissing", methodCommentsMissing());
        map.put("memberDocumentationFound", memberDocumentationFound);
        map.put("memberDocumentationMissing", memberDocumentationMissing());
        map.put("anyDocumentationFound", anyDocumentationFound);
        map.put("anyDocumentationMissing", anyDocumentationMissing());
        Map<String, Integer> outcomes = new LinkedHashMap<>();
        for (Map.Entry<DocumentationCoverageOutcome, Integer> entry : outcomeCounts.entrySet()) {
            outcomes.put(entry.getKey().name(), entry.getValue());
        }
        map.put("outcomes", outcomes);
        Map<String, Integer> reasons = new LinkedHashMap<>();
        for (Map.Entry<ExtractionReasonCode, Integer> entry : reasonCodeCounts.entrySet()) {
            reasons.put(entry.getKey().name(), entry.getValue());
        }
        map.put("reasonCodes", reasons);
        return Collections.unmodifiableMap(map);
    }

    /** Returns the fixed CSV column header line matching toCsvRow output. */
    public static String csvHeader() {
        List<String> columns = new ArrayList<>();
        columns.add("label");
        columns.add("total_tests");
        for (DocumentationCoverageOutcome outcome : DocumentationCoverageOutcome.values()) {
            columns.add("outcome_" + outcome.name().toLowerCase(Locale.ROOT));
        }
        columns.add("cut_class_javadoc_found");
        columns.add("cut_class_javadoc_missing");
        columns.add("total_callable_statements");
        columns.add("constructor_statements");
        columns.add("method_statements");
        columns.add("class_javadoc_found");
        columns.add("class_javadoc_missing");
        columns.add("class_javadoc_rate");
        columns.add("member_javadoc_found");
        columns.add("member_javadoc_missing");
        columns.add("member_javadoc_rate");
        columns.add("attached_comments_found");
        columns.add("attached_comments_missing");
        columns.add("attached_comments_rate");
        columns.add("body_comments_found");
        columns.add("body_comments_missing");
        columns.add("body_comments_rate");
        columns.add("method_comments_found");
        columns.add("method_comments_missing");
        columns.add("method_comments_rate");
        columns.add("member_docs_found");
        columns.add("member_docs_missing");
        columns.add("member_docs_rate");
        columns.add("any_docs_found");
        columns.add("any_docs_missing");
        columns.add("any_docs_rate");
        for (ExtractionReasonCode reason : ExtractionReasonCode.values()) {
            columns.add("reason_" + reason.name().toLowerCase(Locale.ROOT));
        }
        return String.join(",", columns);
    }

    /** Formats this statistics snapshot as an RFC-4180 CSV row with the given label. */
    public String toCsvRow(String label) {
        List<String> values = new ArrayList<>();
        values.add(escapeCsv(label == null ? "" : label));
        values.add(Integer.toString(totalTests));
        for (DocumentationCoverageOutcome outcome : DocumentationCoverageOutcome.values()) {
            values.add(Integer.toString(countFor(outcome)));
        }
        values.add(Integer.toString(testsWithCutClassJavadoc));
        values.add(Integer.toString(testsMissingCutClassJavadoc));
        values.add(Integer.toString(totalCallableStatements));
        values.add(Integer.toString(constructorStatements));
        values.add(Integer.toString(methodStatements));
        values.add(Integer.toString(classJavadocFound));
        values.add(Integer.toString(classJavadocMissing()));
        values.add(formatRate(classJavadocCoverageRate()));
        values.add(Integer.toString(memberJavadocFound));
        values.add(Integer.toString(memberJavadocMissing()));
        values.add(formatRate(memberJavadocCoverageRate()));
        values.add(Integer.toString(attachedCommentsFound));
        values.add(Integer.toString(attachedCommentsMissing()));
        values.add(formatRate(attachedCommentsCoverageRate()));
        values.add(Integer.toString(bodyCommentsFound));
        values.add(Integer.toString(bodyCommentsMissing()));
        values.add(formatRate(bodyCommentsCoverageRate()));
        values.add(Integer.toString(methodCommentsFound));
        values.add(Integer.toString(methodCommentsMissing()));
        values.add(formatRate(methodCommentsCoverageRate()));
        values.add(Integer.toString(memberDocumentationFound));
        values.add(Integer.toString(memberDocumentationMissing()));
        values.add(formatRate(memberDocumentationCoverageRate()));
        values.add(Integer.toString(anyDocumentationFound));
        values.add(Integer.toString(anyDocumentationMissing()));
        values.add(formatRate(anyDocumentationCoverageRate()));
        for (ExtractionReasonCode reason : ExtractionReasonCode.values()) {
            values.add(Integer.toString(countFor(reason)));
        }
        return String.join(",", values);
    }

    /** Formats a concise human-readable summary for logs and reports. */
    public String toSummaryString() {
        return String.format(
                Locale.ROOT,
                "tests=%d, calls=%d (ctors=%d, methods=%d), classJavadoc=%d/%d (%.1f%%), "
                        + "memberJavadoc=%d/%d (%.1f%%), attachedComments=%d/%d (%.1f%%), "
                        + "bodyComments=%d/%d (%.1f%%), methodComments=%d/%d (%.1f%%), "
                        + "memberDocs=%d/%d (%.1f%%), anyDocs=%d/%d (%.1f%%), reasons=%s",
                totalTests,
                totalCallableStatements,
                constructorStatements,
                methodStatements,
                classJavadocFound,
                totalCallableStatements,
                classJavadocCoverageRate() * 100.0,
                memberJavadocFound,
                totalCallableStatements,
                memberJavadocCoverageRate() * 100.0,
                attachedCommentsFound,
                totalCallableStatements,
                attachedCommentsCoverageRate() * 100.0,
                bodyCommentsFound,
                totalCallableStatements,
                bodyCommentsCoverageRate() * 100.0,
                methodCommentsFound,
                totalCallableStatements,
                methodCommentsCoverageRate() * 100.0,
                memberDocumentationFound,
                totalCallableStatements,
                memberDocumentationCoverageRate() * 100.0,
                anyDocumentationFound,
                totalCallableStatements,
                anyDocumentationCoverageRate() * 100.0,
                reasonCodeCounts);
    }

    private static double rate(int found, int total) {
        if (total <= 0) {
            return 0.0;
        }
        return (double) found / (double) total;
    }

    private static String formatRate(double rate) {
        return String.format(Locale.ROOT, "%.4f", rate);
    }

    private static String escapeCsv(String value) {
        if (value.indexOf(',') < 0
                && value.indexOf('"') < 0
                && value.indexOf('\n') < 0
                && value.indexOf('\r') < 0) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static <E extends Enum<E>> EnumMap<E, Integer> copyNonZeroEnumMap(Map<E, Integer> source,
                                                                               Class<E> enumType) {
        EnumMap<E, Integer> copy = new EnumMap<>(enumType);
        if (source != null) {
            for (Map.Entry<E, Integer> entry : source.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    copy.put(entry.getKey(), entry.getValue());
                }
            }
        }
        return copy;
    }

    public static final class Collector {
        private DocumentationExtractionStatistics accumulated = EMPTY;

        /** Records statistics from one extracted test result. */
        public void record(TestDocumentationResult result) {
            if (result != null) {
                accumulated = accumulated.merge(result.statistics());
            }
        }

        /** Records an existing statistics snapshot into this collector. */
        public void record(DocumentationExtractionStatistics statistics) {
            if (statistics != null) {
                accumulated = accumulated.merge(statistics);
            }
        }

        public DocumentationExtractionStatistics snapshot() {
            return accumulated;
        }

        public void reset() {
            accumulated = EMPTY;
        }
    }
}
