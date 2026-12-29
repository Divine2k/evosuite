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
import org.evosuite.llm.LlmMessage;
import org.evosuite.llm.prompt.PromptResult;
import org.evosuite.llm.prompt.SystemPromptProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class PostProcessingPromptRenderer {

    private static final Logger logger = LoggerFactory.getLogger(PostProcessingPromptRenderer.class);

    private PostProcessingPromptRenderer() {
        // Utility class.
    }

    static PromptResult build(OracleContext context,
                              boolean assertionsEnabled,
                              PostProcessingOptions options) {
        if (options == null) {
            throw new IllegalArgumentException("Production prompt rendering requires options");
        }
        List<LlmMessage> messages = new ArrayList<>();
        messages.add(LlmMessage.system(
                new SystemPromptProvider().getPostProcessingSystemPrompt(options.oracleMode())));
        messages.add(LlmMessage.user(userPrompt(context, assertionsEnabled, options)));
        return new PromptResult.Builder().messages(messages).build();
    }

    private static String userPrompt(OracleContext context,
                                     boolean assertionsEnabled,
                                     PostProcessingOptions options) {
        boolean testNames = options.features().testNames();
        boolean variableNames = options.features().variableNames();
        boolean comments = options.features().comments();
        boolean sectionBreaks = options.features().sectionBreaks();
        boolean includeRuntimeEvidence = options.evidencePolicy().includeRuntimeEvidence();
        boolean intendedMode = options.oracleMode() == Properties.OracleMode.INTENDED;
        boolean exceptionOracleEnabled = options.exceptionOracleEnabled();
        StringBuilder builder = new StringBuilder();
        builder.append("Prompt version: ").append(options.promptVersion()).append('\n');
        builder.append("Target class: ").append(nullToEmpty(options.targetClass())).append('\n');
        builder.append("Enabled fields:");
        appendEnabledField(builder, "testName", testNames);
        appendEnabledField(builder, "variableNames", variableNames);
        appendEnabledField(builder, "comments", comments);
        appendEnabledField(builder, "sectionBreaksAfter", sectionBreaks);
        appendEnabledField(builder, "assertions", assertionsEnabled);
        builder.append("\n\n");
        builder.append("Return this JSON shape with schemaVersion ")
                .append(options.responseSchemaVersion()).append(":\n");
        appendResponseShape(builder, assertionsEnabled, testNames, variableNames,
                comments, sectionBreaks, intendedMode, exceptionOracleEnabled);
        builder.append("\n\n");
        if (assertionsEnabled) {
            appendAssertionExamples(builder, context, options);
            builder.append("\n\n");
        }
        builder.append("Rules:\n");
        builder.append("- Use only the statement ids sN and variable ids vN shown below.\n");
        if (testNames || variableNames) {
            builder.append("- Variable and test names must be Java identifiers and not Java keywords.\n");
        }
        if (variableNames) {
            builder.append("- Propose names for every nameable vN whose current rendered name is generic, type-only, "
                    + "or numeric-suffixed.\n");
            if (includeRuntimeEvidence) {
                builder.append("- Variable names must describe the variable's role in this test, using constructor "
                        + "arguments, method-call receivers/arguments, observations, and later use sites.\n");
            } else {
                builder.append("- Variable names must describe the variable's role in this test, using constructor "
                        + "arguments, method-call receivers/arguments, and later use sites.\n");
            }
            builder.append("- The variableNames object should normally include every current rendered name ending in "
                    + "digits; leave one out only when renaming it would be misleading or unsafe.\n");
            builder.append("- Do not merely remove leading zeroes or keep type-only names such as object0, string1, "
                    + "actionEvent2, map3, list4, or variants with numeric suffixes.\n");
            builder.append("- If no precise domain role is clear, still prefer a suffix-free type/role fallback such "
                    + "as gui, event, source, value, result, input, output, collection, list, map, array, "
                    + "expectedValue, or actualValue over the current numeric EvoSuite name.\n");
            builder.append("- For multiple variables of the same type, choose distinct role names; keep a numeric "
                    + "suffix only as a last resort to avoid a real collision.\n");
        }
        if (comments) {
            builder.append("- Add comments only when they clarify test intent, logical phases, non-obvious setup, or "
                    + "why a strange generated value matters.\n");
            builder.append("- Do not comment obvious constructor calls, primitive assignments, or method calls by "
                    + "restating the code.\n");
            builder.append("- Prefer no comment over a redundant comment.\n");
            builder.append("- Use at most one comment per logical phase; use sectionBreaksAfter for visual grouping "
                    + "without prose.\n");
        }
        if (sectionBreaks) {
            builder.append("- Add sectionBreaksAfter only between logical phases such as setup, action, and "
                    + "verification.\n");
            builder.append("- Add a section break only when it would noticeably improve readability; if unsure, omit "
                    + "it.\n");
            builder.append("- Prefer section breaks over comments when visual grouping is enough.\n");
            builder.append("- Do not add section breaks after every statement or inside a short linear setup.\n");
            builder.append("- Do not add a trailing section break after the final meaningful statement.\n");
            builder.append("- Omit sectionBreaksAfter for very short tests unless there is a clear phase boundary.\n");
        }
        if (assertionsEnabled) {
            appendAssertionRules(builder, options);
        } else {
            builder.append("- Assertions are disabled for this test; omit the assertions field.\n");
        }
        builder.append("- Omit fields you do not want to change; empty arrays/objects are allowed.\n\n");
        builder.append("Generated test statements:\n");
        builder.append(annotatedText(context, options));
        if (includeRuntimeEvidence) {
            builder.append("\nExceptions:\n");
            builder.append(exceptionText(context));
            builder.append("\nEvoSuite-observed candidate facts:\n");
            builder.append(candidateFactText(context, true, options));
            builder.append("\nObservations:\n");
            builder.append(observationText(context, null, options));
        }
        if (intendedMode) {
            builder.append("\nDocumentation:\n");
            builder.append(documentationText(context, options));
        }
        builder.append("\nCallable members:\n");
        builder.append(callableMemberText(context, null, options));
        return builder.toString();
    }

    static String annotatedText(OracleContext context) {
        return annotatedText(context, true);
    }

    static String annotatedText(OracleContext context, PostProcessingOptions options) {
        boolean includeRuntimeType = options == null
                || options.evidencePolicy().includeRuntimeEvidence();
        return annotatedText(context, includeRuntimeType);
    }

    private static String annotatedText(OracleContext context, boolean includeRuntimeType) {
        StringBuilder builder = new StringBuilder();
        for (OracleContext.StatementContext statement : context.getStatements()) {
            builder.append(statement.getStatementId());
            if (statement.getVariableId() != null) {
                builder.append(" ").append(statement.getVariableId());
            }
            if (statement.getDeclaredType() != null) {
                builder.append(" : ").append(statement.getDeclaredType());
            }
            if (includeRuntimeType
                    && statement.getRuntimeType() != null
                    && !statement.getRuntimeType().equals(statement.getDeclaredType())) {
                builder.append(" runtime=").append(statement.getRuntimeType());
            }
            builder.append(" | ").append(statement.getCode());
            if (!statement.getCode().endsWith("\n")) {
                builder.append('\n');
            }
        }
        return builder.toString();
    }

    static String documentationText(OracleContext context, PostProcessingOptions options) {
        if (context == null || context.getDocumentation() == null) {
            return "none\n";
        }
        TestDocumentationExtractor.TestDocumentationResult documentation = context.getDocumentation();
        PostProcessingOptions.EvidencePolicy policy = options == null ? null : options.evidencePolicy();
        String full = renderFullDocumentation(documentation, policy);
        if (full.isEmpty()) {
            return "none\n";
        }
        int maxChars = options == null ? 0 : options.contextLimits().documentationChars();
        if (maxChars <= 0 || full.length() <= maxChars) {
            return full;
        }
        return renderCappedDocumentation(documentation, policy, full, maxChars);
    }

    private static String renderFullDocumentation(
            TestDocumentationExtractor.TestDocumentationResult documentation,
            PostProcessingOptions.EvidencePolicy policy) {
        boolean includeClassJavadoc = policy == null || policy.includeClassJavadoc();
        StringBuilder builder = new StringBuilder();
        Set<String> emittedClassDocs = new LinkedHashSet<>();

        if (includeClassJavadoc && documentation.cutClassJavadoc().isPresent()) {
            String targetClass = nullToEmpty(documentation.targetClass()).trim();
            if (!targetClass.isEmpty()) {
                builder.append("Class ").append(targetClass).append(":\n");
                emittedClassDocs.add(targetClass);
            } else {
                builder.append("Class:\n");
            }
            appendIndentedBlock(builder, "classJavadoc", documentation.cutClassJavadoc().get());
        }

        for (TestDocumentationExtractor.StatementDocumentation entry : documentation.entries()) {
            JavaSourceDocumentationExtractor.MemberDocumentation docs = policy == null
                    ? entry.documentation()
                    : entry.documentation().filtered(policy);
            builder.append(formatStatementHeader(entry));

            boolean emittedClassForEntry = false;
            if (docs.classJavadoc().isPresent()) {
                String classKey = entry.declaringClassName();
                if (classKey.isEmpty() || emittedClassDocs.add(classKey)) {
                    appendIndentedBlock(builder, "classJavadoc", docs.classJavadoc().get());
                    emittedClassForEntry = true;
                }
            }
            if (docs.memberJavadoc().isPresent()) {
                appendIndentedBlock(builder, "memberJavadoc", docs.memberJavadoc().get());
            }
            if (!docs.attachedComments().isEmpty()) {
                appendIndentedList(builder, "attachedComments", docs.attachedComments());
            }
            if (!docs.bodyComments().isEmpty()) {
                appendIndentedList(builder, "bodyComments", docs.bodyComments());
            }
            if (!docs.hasAnyDocumentation()) {
                builder.append(formatMissingDocumentationLine(entry.reasonCode()));
            } else if (!docs.hasMemberDocumentation() && !emittedClassForEntry) {
                builder.append(formatMemberDocNoneLine(entry.declaringClassName()));
            }
        }
        return builder.toString();
    }

    private static String renderCappedDocumentation(
            TestDocumentationExtractor.TestDocumentationResult documentation,
            PostProcessingOptions.EvidencePolicy policy,
            String full,
            int maxChars) {
        String markerLine = LlmPostProcessingProtocol.DOCUMENTATION_TRUNCATED_MARKER + "\n";
        if (maxChars < markerLine.length()) {
            String truncated = full.substring(0, maxChars);
            logger.debug("Truncated documentation section from {} to {} chars (limit={})",
                    full.length(), truncated.length(), maxChars);
            return truncated;
        }
        int remaining = maxChars - markerLine.length();
        boolean includeClassJavadoc = policy == null || policy.includeClassJavadoc();
        String targetClass = nullToEmpty(documentation.targetClass()).trim();
        String cutClassHeader = !targetClass.isEmpty() ? "Class " + targetClass + ":\n" : "Class:\n";
        String cutClassJavadoc = "";
        Set<String> dedupClassKeys = new LinkedHashSet<>();
        if (includeClassJavadoc && documentation.cutClassJavadoc().isPresent()) {
            cutClassJavadoc = normalizeBlockText(documentation.cutClassJavadoc().get());
            if (!cutClassJavadoc.isEmpty() && !targetClass.isEmpty()) {
                dedupClassKeys.add(targetClass);
            }
        }

        List<DocumentationSlot> slots = new ArrayList<>();
        List<DocumentationSlot> cutMemberSlots = new ArrayList<>();
        List<DocumentationSlot> otherMemberSlots = new ArrayList<>();
        int index = 0;
        for (TestDocumentationExtractor.StatementDocumentation entry : documentation.entries()) {
            JavaSourceDocumentationExtractor.MemberDocumentation docs = policy == null
                    ? entry.documentation()
                    : entry.documentation().filtered(policy);
            String entryClassJavadoc = "";
            if (docs.classJavadoc().isPresent()) {
                String classKey = entry.declaringClassName();
                if (classKey.isEmpty() || dedupClassKeys.add(classKey)) {
                    entryClassJavadoc = normalizeBlockText(docs.classJavadoc().get());
                }
            }
            String memberJavadoc = docs.memberJavadoc().isPresent()
                    ? normalizeBlockText(docs.memberJavadoc().get())
                    : "";
            List<String> attachedComments = normalizeCommentItems(docs.attachedComments());
            List<String> bodyComments = normalizeCommentItems(docs.bodyComments());
            boolean isCutMember = !targetClass.isEmpty() && targetClass.equals(entry.declaringClassName());
            DocumentationSlot slot = new DocumentationSlot(
                    index++,
                    formatStatementHeader(entry),
                    entry.declaringClassName(),
                    entry.reasonCode(),
                    isCutMember,
                    docs.hasAnyDocumentation(),
                    docs.hasMemberDocumentation(),
                    entryClassJavadoc,
                    memberJavadoc,
                    attachedComments,
                    bodyComments);
            slots.add(slot);
            if (!memberJavadoc.isEmpty()) {
                if (isCutMember) {
                    cutMemberSlots.add(slot);
                } else {
                    otherMemberSlots.add(slot);
                }
            }
        }

        remaining = allocateMemberJavadocs(cutMemberSlots, remaining);
        remaining = allocateMemberJavadocs(otherMemberSlots, remaining);

        String keptCutClassJavadoc = "";
        Set<String> emittedClassKeys = new LinkedHashSet<>();
        if (!cutClassJavadoc.isEmpty() && remaining > cutClassHeader.length()) {
            String fitted = fitIndentedBlock("classJavadoc", cutClassJavadoc, remaining - cutClassHeader.length());
            if (!fitted.isEmpty()) {
                keptCutClassJavadoc = fitted;
                remaining -= cutClassHeader.length() + fitted.length();
                if (!targetClass.isEmpty()) {
                    emittedClassKeys.add(targetClass);
                }
            }
        }
        for (DocumentationSlot slot : slots) {
            if (slot.entryClassJavadoc.isEmpty() || remaining <= 0) {
                continue;
            }
            int headerCost = slot.headerIncluded ? 0 : slot.headerLine.length();
            if (remaining <= headerCost) {
                continue;
            }
            String fitted = fitIndentedBlock("classJavadoc", slot.entryClassJavadoc, remaining - headerCost);
            if (!fitted.isEmpty()) {
                slot.headerIncluded = true;
                slot.keptClassJavadoc = fitted;
                remaining -= headerCost + fitted.length();
                if (!slot.declaringClassName.isEmpty()) {
                    emittedClassKeys.add(slot.declaringClassName);
                }
            }
        }

        for (DocumentationSlot slot : slots) {
            if (!slot.headerIncluded && slot.headerLine.length() <= remaining) {
                slot.headerIncluded = true;
                remaining -= slot.headerLine.length();
            }
        }

        remaining = allocateComments(slots, true, true, remaining);
        remaining = allocateComments(slots, false, true, remaining);
        remaining = allocateComments(slots, true, false, remaining);
        remaining = allocateComments(slots, false, false, remaining);

        for (DocumentationSlot slot : slots) {
            if (slot.headerIncluded && !slot.hasAnyDocumentation) {
                String noneLine = formatMissingDocumentationLine(slot.reasonCode);
                if (noneLine.length() <= remaining) {
                    slot.keptFallbackLine = noneLine;
                    remaining -= noneLine.length();
                }
            }
        }

        for (DocumentationSlot slot : slots) {
            if (slot.headerIncluded
                    && slot.hasAnyDocumentation
                    && !slot.hasMemberDocumentation
                    && slot.keptClassJavadoc.isEmpty()
                    && (slot.declaringClassName.isEmpty() || emittedClassKeys.contains(slot.declaringClassName))) {
                String refLine = formatMemberDocNoneLine(slot.declaringClassName);
                if (refLine.length() <= remaining) {
                    slot.keptFallbackLine = refLine;
                    remaining -= refLine.length();
                }
            }
        }

        StringBuilder builder = new StringBuilder(maxChars);
        if (!keptCutClassJavadoc.isEmpty()) {
            builder.append(cutClassHeader).append(keptCutClassJavadoc);
        }
        for (DocumentationSlot slot : slots) {
            if (!slot.headerIncluded) {
                continue;
            }
            builder.append(slot.headerLine);
            builder.append(slot.keptClassJavadoc);
            builder.append(slot.keptMemberJavadoc);
            builder.append(slot.keptAttachedComments);
            builder.append(slot.keptBodyComments);
            builder.append(slot.keptFallbackLine);
        }
        builder.append(markerLine);
        String result = builder.toString();
        logger.debug("Truncated documentation section from {} to {} chars (limit={})",
                full.length(), result.length(), maxChars);
        return result;
    }

    private static int allocateMemberJavadocs(List<DocumentationSlot> group, int remaining) {
        if (group.isEmpty() || remaining <= 0) {
            return remaining;
        }
        List<DocumentationSlot> active = new ArrayList<>(group);
        active.sort(Comparator
                .comparingInt((DocumentationSlot slot) -> slot.headerLine.length()
                        + formatIndentedBlock("memberJavadoc", slot.memberJavadoc).length())
                .thenComparingInt(slot -> slot.index));
        int index = 0;
        while (index < active.size() && remaining > 0) {
            DocumentationSlot slot = active.get(index);
            if (!canFitMemberJavadoc(slot, remaining)) {
                index++;
                continue;
            }
            int left = active.size() - index;
            int share = remaining / left;
            while (left > 1 && !canFitMemberJavadoc(slot, share)) {
                active.remove(active.size() - 1);
                left = active.size() - index;
                share = remaining / left;
            }
            String fullBlock = formatIndentedBlock("memberJavadoc", slot.memberJavadoc);
            int fullCost = slot.headerLine.length() + fullBlock.length();
            if (fullCost <= share) {
                slot.headerIncluded = true;
                slot.keptMemberJavadoc = fullBlock;
                remaining -= fullCost;
            } else {
                String fitted = fitIndentedBlock("memberJavadoc", slot.memberJavadoc,
                        share - slot.headerLine.length());
                if (!fitted.isEmpty()) {
                    slot.headerIncluded = true;
                    slot.keptMemberJavadoc = fitted;
                    remaining -= slot.headerLine.length() + fitted.length();
                }
            }
            index++;
        }
        return remaining;
    }

    private static boolean canFitMemberJavadoc(DocumentationSlot slot, int budget) {
        if (budget <= slot.headerLine.length()) {
            return false;
        }
        return !fitIndentedBlock("memberJavadoc", slot.memberJavadoc,
                budget - slot.headerLine.length()).isEmpty();
    }

    private static int allocateComments(List<DocumentationSlot> slots,
                                        boolean cutOnly,
                                        boolean attached,
                                        int remaining) {
        String label = attached ? "attachedComments" : "bodyComments";
        for (DocumentationSlot slot : slots) {
            if (remaining <= 0) {
                break;
            }
            if (slot.isCutMember != cutOnly) {
                continue;
            }
            List<String> comments = attached ? slot.attachedComments : slot.bodyComments;
            if (comments.isEmpty()) {
                continue;
            }
            int headerCost = slot.headerIncluded ? 0 : slot.headerLine.length();
            if (remaining <= headerCost) {
                continue;
            }
            String fitted = fitIndentedList(label, comments, remaining - headerCost);
            if (!fitted.isEmpty()) {
                slot.headerIncluded = true;
                if (attached) {
                    slot.keptAttachedComments = fitted;
                } else {
                    slot.keptBodyComments = fitted;
                }
                remaining -= headerCost + fitted.length();
            }
        }
        return remaining;
    }

    private static String formatStatementHeader(TestDocumentationExtractor.StatementDocumentation entry) {
        StringBuilder builder = new StringBuilder();
        builder.append(entry.statementId());
        if (!entry.declaringClassName().isEmpty()) {
            builder.append(" [").append(entry.declaringClassName()).append(']');
        }
        if (!entry.memberSignature().isEmpty()) {
            builder.append(' ').append(entry.memberSignature());
        }
        builder.append('\n');
        return builder.toString();
    }

    private static String formatMissingDocumentationLine(
            TestDocumentationExtractor.ExtractionReasonCode reasonCode) {
        StringBuilder builder = new StringBuilder("  documentation: none");
        if (reasonCode != null) {
            builder.append(" (reason=").append(reasonCode.name()).append(')');
        }
        builder.append('\n');
        return builder.toString();
    }

    private static String formatMemberDocNoneLine(String declaringClassName) {
        StringBuilder builder = new StringBuilder("  memberDocumentation: none");
        if (declaringClassName != null && !declaringClassName.isEmpty()) {
            builder.append(" (see classJavadoc for ").append(declaringClassName).append(')');
        }
        builder.append('\n');
        return builder.toString();
    }

    private static String normalizeBlockText(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\r\n", "\n").replace('\r', '\n').trim();
    }

    private static List<String> normalizeCommentItems(List<String> items) {
        List<String> normalizedItems = new ArrayList<>();
        if (items == null) {
            return normalizedItems;
        }
        for (String item : items) {
            String normalized = normalizeBlockText(item);
            if (!normalized.isEmpty()) {
                normalizedItems.add(normalized);
            }
        }
        return normalizedItems;
    }

    private static String formatIndentedBlock(String label, String text) {
        String normalized = normalizeBlockText(text);
        if (normalized.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        if (normalized.indexOf('\n') < 0) {
            builder.append("  ").append(label).append(": ").append(normalized).append('\n');
            return builder.toString();
        }
        builder.append("  ").append(label).append(":\n");
        String[] lines = normalized.split("\n", -1);
        for (String line : lines) {
            builder.append("    ").append(line).append('\n');
        }
        return builder.toString();
    }

    private static String fitIndentedBlock(String label, String normalizedText, int maxChars) {
        String full = formatIndentedBlock(label, normalizedText);
        if (full.isEmpty() || maxChars <= 0) {
            return "";
        }
        if (full.length() <= maxChars) {
            return full;
        }
        if (normalizedText.indexOf('\n') < 0) {
            String prefix = "  " + label + ": ";
            int available = maxChars - prefix.length() - 4;
            if (available < 1) {
                return "";
            }
            String clipped = clipText(normalizedText, available);
            if (clipped.isEmpty()) {
                return "";
            }
            return prefix + clipped + "...\n";
        }
        String header = "  " + label + ":\n";
        if (maxChars <= header.length() + 8) {
            return "";
        }
        StringBuilder out = new StringBuilder(header);
        int used = header.length();
        boolean addedAnyLine = false;
        String[] lines = normalizedText.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String renderedLine = "    " + line + "\n";
            boolean isLast = i == lines.length - 1;
            if (!isLast && used + renderedLine.length() + 8 <= maxChars) {
                out.append(renderedLine);
                used += renderedLine.length();
                addedAnyLine = true;
            } else {
                int available = maxChars - used - 8;
                if (available >= 1) {
                    String clipped = clipText(line, available);
                    if (!clipped.isEmpty()) {
                        out.append("    ").append(clipped).append("...\n");
                        return out.toString();
                    }
                }
                if (addedAnyLine) {
                    out.append("    ...\n");
                    return out.toString();
                }
                return "";
            }
        }
        return out.toString();
    }

    private static String formatIndentedList(String label, List<String> normalizedItems) {
        if (normalizedItems.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        builder.append("  ").append(label).append(":\n");
        for (String item : normalizedItems) {
            builder.append(formatListItem(item));
        }
        return builder.toString();
    }

    private static String formatListItem(String item) {
        StringBuilder builder = new StringBuilder();
        String[] lines = item.split("\n", -1);
        builder.append("    - ").append(lines[0]).append('\n');
        for (int i = 1; i < lines.length; i++) {
            builder.append("      ").append(lines[i]).append('\n');
        }
        return builder.toString();
    }

    private static String fitIndentedList(String label, List<String> normalizedItems, int maxChars) {
        String full = formatIndentedList(label, normalizedItems);
        if (full.isEmpty() || maxChars <= 0) {
            return "";
        }
        if (full.length() <= maxChars) {
            return full;
        }
        String header = "  " + label + ":\n";
        int used = header.length();
        if (used >= maxChars) {
            return "";
        }
        StringBuilder out = new StringBuilder(header);
        boolean addedAny = false;
        for (String item : normalizedItems) {
            String renderedItem = formatListItem(item);
            if (used + renderedItem.length() <= maxChars) {
                out.append(renderedItem);
                used += renderedItem.length();
                addedAny = true;
            } else {
                int available = maxChars - used - 10;
                if (available >= 1) {
                    int newline = item.indexOf('\n');
                    String firstLine = newline >= 0 ? item.substring(0, newline) : item;
                    String clipped = clipText(firstLine, available);
                    if (!clipped.isEmpty()) {
                        out.append("    - ").append(clipped).append("...\n");
                        addedAny = true;
                    }
                }
                break;
            }
        }
        return addedAny ? out.toString() : "";
    }

    private static String clipText(String text, int maxLen) {
        if (text == null || maxLen <= 0) {
            return "";
        }
        if (text.length() <= maxLen) {
            return trimRight(text);
        }
        String slice = text.substring(0, maxLen);
        int lastSpace = -1;
        for (int i = slice.length() - 1; i >= 0; i--) {
            if (Character.isWhitespace(slice.charAt(i))) {
                lastSpace = i;
                break;
            }
        }
        if (lastSpace >= maxLen / 2) {
            String wordBoundary = trimRight(slice.substring(0, lastSpace));
            if (!wordBoundary.isEmpty()) {
                return wordBoundary;
            }
        }
        return trimRight(slice);
    }

    private static String trimRight(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static void appendIndentedBlock(StringBuilder builder, String label, String text) {
        builder.append(formatIndentedBlock(label, text));
    }

    private static void appendIndentedList(StringBuilder builder, String label, List<String> items) {
        builder.append(formatIndentedList(label, normalizeCommentItems(items)));
    }

    private static final class DocumentationSlot {
        private final int index;
        private final String headerLine;
        private final String declaringClassName;
        private final TestDocumentationExtractor.ExtractionReasonCode reasonCode;
        private final boolean isCutMember;
        private final boolean hasAnyDocumentation;
        private final boolean hasMemberDocumentation;
        private final String entryClassJavadoc;
        private final String memberJavadoc;
        private final List<String> attachedComments;
        private final List<String> bodyComments;
        private boolean headerIncluded;
        private String keptClassJavadoc = "";
        private String keptMemberJavadoc = "";
        private String keptAttachedComments = "";
        private String keptBodyComments = "";
        private String keptFallbackLine = "";

        private DocumentationSlot(int index,
                                  String headerLine,
                                  String declaringClassName,
                                  TestDocumentationExtractor.ExtractionReasonCode reasonCode,
                                  boolean isCutMember,
                                  boolean hasAnyDocumentation,
                                  boolean hasMemberDocumentation,
                                  String entryClassJavadoc,
                                  String memberJavadoc,
                                  List<String> attachedComments,
                                  List<String> bodyComments) {
            this.index = index;
            this.headerLine = headerLine;
            this.declaringClassName = declaringClassName;
            this.reasonCode = reasonCode;
            this.isCutMember = isCutMember;
            this.hasAnyDocumentation = hasAnyDocumentation;
            this.hasMemberDocumentation = hasMemberDocumentation;
            this.entryClassJavadoc = entryClassJavadoc;
            this.memberJavadoc = memberJavadoc;
            this.attachedComments = attachedComments;
            this.bodyComments = bodyComments;
        }
    }

    static String observationText(OracleContext context,
                                  Set<String> relevantVariableIds,
                                  PostProcessingOptions options) {
        if (context.getObservations().isEmpty()) {
            return "none\n";
        }
        StringBuilder builder = new StringBuilder();
        int maxChars = options.contextLimits().observationChars();
        for (OracleContext.Observation observation : context.getObservations()) {
            if (relevantVariableIds != null
                    && (observation.getVariableId() == null
                    || !relevantVariableIds.contains(observation.getVariableId()))) {
                continue;
            }
            StringBuilder line = new StringBuilder();
            line.append(observation.getStatementId());
            if (observation.getVariableId() != null) {
                line.append(" ").append(observation.getVariableId());
            }
            line.append(" provenance=").append(observation.getProvenance());
            line.append(" complete=").append(observation.isComplete());
            line.append(" value=").append(observation.getValue());
            if (!observation.isComplete()) {
                line.append(" note=truncated");
            }
            line.append('\n');
            if (maxChars > 0 && builder.length() + line.length() > maxChars) {
                String truncationLine = LlmPostProcessingProtocol.OBSERVATIONS_TRUNCATED_MARKER + "\n";
                if (builder.length() + truncationLine.length() <= maxChars) {
                    builder.append(truncationLine);
                }
                break;
            }
            builder.append(line);
        }
        return builder.length() == 0 ? "none\n" : builder.toString();
    }

    static String exceptionText(OracleContext context) {
        if (context.getExceptions().isEmpty()) {
            return "none\n";
        }
        StringBuilder builder = new StringBuilder();
        for (OracleContext.ExceptionContext exception : context.getExceptions()) {
            builder.append(exception.getStatementId());
            builder.append(" type=").append(exception.getType());
            builder.append(" explicit=").append(exception.isExplicit());
            if (exception.getMessage() != null) {
                builder.append(" message=").append(exception.getMessage());
            }
            builder.append('\n');
        }
        return builder.toString();
    }

    static String candidateFactText(OracleContext context,
                                    boolean includeCandidateIds,
                                    PostProcessingOptions options) {
        if (context.getCandidateFacts().isEmpty()) {
            return "none\n";
        }
        StringBuilder builder = new StringBuilder();
        int maxChars = options.contextLimits().candidateChars();
        int emitted = 0;
        for (OracleContext.CandidateFact fact : context.getCandidateFacts()) {
            String line = candidateFactLine(fact, includeCandidateIds);
            if (maxChars > 0 && builder.length() + line.length() > maxChars) {
                appendCandidateTruncation(builder, context.getCandidateFacts().size() - emitted, maxChars);
                break;
            }
            builder.append(line);
            emitted++;
        }
        return builder.toString();
    }

    static String callableMemberText(OracleContext context,
                                     Set<String> relevantVariableIds,
                                     PostProcessingOptions options) {
        return renderCallableMembers(context, relevantVariableIds, options);
    }

    private static String renderCallableMembers(
            OracleContext context,
            Set<String> relevantVariableIds,
            PostProcessingOptions options) {
        if (context.getCallableMembers().isEmpty()) {
            return "none\n";
        }
        Map<String, LinkedHashSet<String>> membersByType = new LinkedHashMap<>();
        LinkedHashSet<String> receiverBindings = new LinkedHashSet<>();
        for (OracleContext.CallableMember member : context.getCallableMembers()) {
            if (relevantVariableIds != null
                    && (member.getReceiverId() == null
                    || !relevantVariableIds.contains(member.getReceiverId()))) {
                continue;
            }
            LinkedHashSet<String> typeMembers = membersByType.get(member.getOwnerType());
            if (typeMembers == null) {
                typeMembers = new LinkedHashSet<>();
                membersByType.put(member.getOwnerType(), typeMembers);
            }
            typeMembers.add(member.getSignature() + "->" + member.getReturnType());
            if (member.getReceiverId() != null) {
                receiverBindings.add(member.getReceiverId() + "->" + member.getOwnerType());
            }
        }
        int maxChars = options.contextLimits().callableChars();
        StringBuilder builder = new StringBuilder();
        if (!receiverBindings.isEmpty()) {
            appendCapped(builder, "receivers: " + String.join(", ", receiverBindings) + "\n", maxChars);
        }
        int truncatedTypes = 0;
        for (Map.Entry<String, LinkedHashSet<String>> entry : membersByType.entrySet()) {
            String line = "owner=" + entry.getKey() + " members=" + String.join(", ", entry.getValue()) + "\n";
            if (maxChars > 0 && builder.length() + line.length() > maxChars) {
                truncatedTypes++;
                continue;
            }
            builder.append(line);
        }
        if (truncatedTypes > 0) {
            appendCapped(builder,
                    LlmPostProcessingProtocol.CALLABLE_TYPES_TRUNCATED_MARKER + truncatedTypes + "\n", maxChars);
        }
        return builder.length() == 0 ? "none\n" : builder.toString();
    }

    private static String candidateFactLine(OracleContext.CandidateFact fact,
                                            boolean includeCandidateIds) {
        StringBuilder builder = new StringBuilder();
        boolean selectable = OracleContext.isCandidateSelectable(fact);
        if (includeCandidateIds && selectable) {
            builder.append("candidateId=").append(fact.getCandidateId()).append(' ');
        }
        builder.append(fact.getStatementId());
        if (fact.getSourceId() != null) {
            builder.append(" source=").append(fact.getSourceId());
        }
        if (!fact.getReferencedIds().isEmpty()) {
            builder.append(" refs=").append(String.join(",", fact.getReferencedIds()));
        }
        builder.append(" kind=").append(fact.getKind());
        if (fact.getObservedValue() != null) {
            builder.append(" observed=").append(fact.getObservedValue());
        }
        builder.append('\n');
        return builder.toString();
    }

    private static void appendCapped(StringBuilder builder, String line, int maxChars) {
        if (maxChars <= 0 || builder.length() + line.length() <= maxChars) {
            builder.append(line);
        }
    }

    private static void appendCandidateTruncation(StringBuilder builder, int truncatedCount, int maxChars) {
        String truncationLine =
                LlmPostProcessingProtocol.CANDIDATES_TRUNCATED_MARKER + Math.max(0, truncatedCount) + "\n";
        if (maxChars <= 0 || builder.length() + truncationLine.length() <= maxChars) {
            builder.append(truncationLine);
        }
    }

    private static void appendAssertionExamples(StringBuilder builder,
                                                OracleContext context,
                                                PostProcessingOptions options) {
        builder.append("Assertion object forms:\n");
        builder.append("- TRUE/FALSE/NULL/NOT_NULL: assertionId, kind, actual; never expected.\n");
        builder.append("- EQUALS/NOT_EQUALS/SAME/NOT_SAME and comparisons: assertionId, kind, expected, actual.\n");
        builder.append("- Floating EQUALS/NOT_EQUALS additionally accepts delta; scalar JSON values are normalized to "
                + "expression strings.\n");
        if (options.exceptionOracleEnabled()) {
            builder.append("- EXPECT_EXCEPTION: assertionId, kind, statementId, exceptionType, optional "
                    + "expectedMessage; never expected, actual, or delta.\n");
            builder.append("- Example EXPECT_EXCEPTION: {\"assertionId\":\"a0\",\"kind\":\"EXPECT_EXCEPTION\","
                    + "\"statementId\":\"s1\",\"exceptionType\":\"java.lang.IllegalArgumentException\","
                    + "\"intent\":\"INTENDED\",\"purpose\":\"null input is documented to throw\"}\n");
        }
        if (options.evidencePolicy().includeRuntimeEvidence()) {
            for (OracleContext.CandidateFact fact : context.getCandidateFacts()) {
                if (fact.getCandidateId() != null) {
                    builder.append("- Context-valid candidate selection: {\"assertionId\":\"a0\",\"candidateId\":\"")
                            .append(fact.getCandidateId()).append("\"}\n");
                    break;
                }
            }
        }
    }

    private static void appendAssertionRules(StringBuilder builder,
                                             PostProcessingOptions options) {
        int maximum = options.assertionPolicy().maxAssertions();
        int preferred = Math.min(3, maximum);
        boolean includeRuntimeEvidence = options.evidencePolicy().includeRuntimeEvidence();
        boolean intendedMode = options.oracleMode() == Properties.OracleMode.INTENDED;
        boolean exceptionOracleEnabled = options.exceptionOracleEnabled();
        builder.append("- Return up to ").append(maximum).append(" grounded assertions");
        if (preferred > 0) {
            builder.append("; prefer 1-").append(preferred)
                    .append(" high-value assertions over verbosity");
        }
        builder.append(".\n");
        if (!intendedMode && includeRuntimeEvidence) {
            builder.append("- When a stable non-input observation or selectable candidate supports a useful oracle, "
                    + "normally return at least one.\n");
        } else if (intendedMode && !includeRuntimeEvidence) {
            builder.append("- When the documentation, method signatures, and listed callable members support a useful "
                    + "intended-behavior oracle for the calls in this test, normally return at least one; do not "
                    + "assert trivially on setup literal inputs alone.\n");
        } else if (intendedMode) {
            builder.append("- When the documentation, method signatures, listed callable members, or supporting "
                    + "runtime evidence support a useful intended-behavior oracle, normally return at least one.\n");
        } else {
            builder.append("- When the test statements and listed callable members support a useful oracle, "
                    + "normally return at least one; do not assert trivially on setup literal inputs alone.\n");
        }
        if (includeRuntimeEvidence) {
            builder.append("- Observations with provenance INPUT are setup values; do not assert them directly.\n");
            builder.append("- Candidate facts with candidateId are validated EvoSuite assertions. Select one with "
                    + "{\"assertionId\":\"aN\",\"candidateId\":\"cN\"}; do not copy or reconstruct it.\n");
            builder.append("- You may select useful candidates and propose assertions that add semantic value.\n");
            builder.append("- Observations with complete=false are truncated; do not use them for exact equality, "
                    + "exact size, or exact content assertions.\n");
        }
        builder.append("- Call only callable members listed in the Callable members section. Those entries are the "
                + "purity allowlist; if it says none, do not call instance methods.\n");
        if (exceptionOracleEnabled) {
            builder.append("- Assertion kind must be one of EQUALS, NOT_EQUALS, TRUE, FALSE, NULL, NOT_NULL, SAME, "
                    + "NOT_SAME, CONTAINS, NOT_CONTAINS, SIZE_EQUALS, MAP_CONTAINS_KEY, IS_EMPTY, GREATER, LESS, "
                    + "GREATER_EQUALS, LESS_EQUALS, EXPECT_EXCEPTION.\n");
        } else {
            builder.append("- Assertion kind must be one of EQUALS, NOT_EQUALS, TRUE, FALSE, NULL, NOT_NULL, SAME, "
                    + "NOT_SAME, CONTAINS, NOT_CONTAINS, SIZE_EQUALS, MAP_CONTAINS_KEY, IS_EMPTY, GREATER, LESS, "
                    + "GREATER_EQUALS, LESS_EQUALS.\n");
        }
        if (!intendedMode && includeRuntimeEvidence) {
            builder.append("- Prefer the highest-value grounded oracles, whether selected candidates or novel "
                    + "assertions. Novel assertions are especially useful for relationships between two observed SUT "
                    + "results, constructed expected values via allowlisted immutable constructors or pure static "
                    + "factories, and meaningful object/collection state.\n");
        } else if (intendedMode && !includeRuntimeEvidence) {
            builder.append("- Prefer the highest-value specification-grounded assertions covering documented return "
                    + "values, meaningful post-call object/collection state, relationships between call results, and "
                    + "constructed expected values via allowlisted immutable constructors or pure static factories.\n");
        } else if (intendedMode) {
            builder.append("- Prefer the highest-value specification-grounded assertions, whether selected candidates "
                    + "that agree with the documentation or novel assertions for documented return values, "
                    + "relationships between SUT results, constructed expected values via allowlisted immutable "
                    + "constructors or pure static factories, and meaningful object/collection state.\n");
        } else {
            builder.append("- Prefer the highest-value grounded assertions covering return values, relationships "
                    + "between SUT results, constructed expected values via allowlisted immutable constructors or "
                    + "pure static factories, and meaningful object/collection state.\n");
        }
        builder.append("- GREATER/LESS/GREATER_EQUALS/LESS_EQUALS assert that actual compares to expected (GREATER "
                + "means actual > expected) and require numeric operands.\n");
        if (intendedMode) {
            builder.append("- Derive expected return values and post-call object/collection state from the "
                    + "Documentation section, method signatures, and Callable members using the stable sN and vN "
                    + "ids.\n");
            if (exceptionOracleEnabled) {
                builder.append("- Step 1 (expectedOutcome): Inspect each method or constructor call sN in order with "
                        + "its inputs and the Documentation section, and decide whether the test should finish "
                        + "normally (NORMAL) or throw an exception (THROWS). Set expectedOutcome to NORMAL or "
                        + "THROWS; use UNKNOWN only as a last resort when the context is genuinely insufficient to "
                        + "understand the intended behavior at all.\n");
                builder.append("- Step 2 (assertions): If expectedOutcome is THROWS, emit a single EXPECT_EXCEPTION "
                        + "assertion targeting the first call statementId sN that should throw, with its documented "
                        + "exceptionType (and optional expectedMessage only when the documentation explicitly "
                        + "requires a message substring). Do not emit value assertions, comments, or "
                        + "sectionBreaksAfter for statements after that throwing sN.\n");
                builder.append("- If expectedOutcome is NORMAL, emit value/state assertions at the end of the test "
                        + "covering documented return values and post-call state.\n");
                builder.append("- Represent expected exceptions ONLY with the EXPECT_EXCEPTION JSON object "
                        + "(statementId, exceptionType, optional expectedMessage); NEVER emit JUnit assertion code "
                        + "or Java exception handling syntax such as assertThrows, assertThrowsExactly, "
                        + "assertDoesNotThrow, try/catch, or @Test(expected=...) in any field. EvoSuite generates "
                        + "JUnit-version-independent try/fail/catch code automatically.\n");
                builder.append("- For EXPECT_EXCEPTION, statementId must refer to a method or constructor call sN "
                        + "from Generated test statements, and exceptionType must be a real, accessible "
                        + "java.lang.Throwable class name available on the Java 8 or project classpath (prefer "
                        + "fully qualified names such as java.lang.IllegalArgumentException or exact exception types "
                        + "named in the documentation or throws clause). Never invent exception classes, never use "
                        + "internal JDK types, and never use Java 9+ exception types unless explicitly declared by "
                        + "the project or documentation.\n");
                builder.append("- For EXPECT_EXCEPTION, omit expected, actual, and delta; expectedMessage is "
                        + "optional and must be a plain JSON string literal when used.\n");
                builder.append("- Keep all Java expressions in value assertions strictly Java 8 compatible (no var, "
                        + "no lambdas, no method references, and no Java 9+ factory methods unless explicitly listed "
                        + "in Callable members).\n");
            }
            if (includeRuntimeEvidence) {
                if (exceptionOracleEnabled) {
                    builder.append("- Treat the Documentation section as the source of truth for intended behavior; "
                            + "runtime observations, Exceptions, and candidate facts may reflect bugs in the current "
                            + "implementation (such as a missing, extra, or wrong exception) and must not override "
                            + "documented behavior.\n");
                } else {
                    builder.append("- Treat the Documentation section as the source of truth for intended behavior; "
                            + "runtime observations and candidate facts may reflect bugs in the current implementation "
                            + "and must not override documented behavior.\n");
                }
            }
            if (exceptionOracleEnabled) {
                builder.append("- If documentation for a called member is partial or missing, still infer the "
                        + "intended behavior from every available clue (class Javadoc, method/constructor names, "
                        + "parameter and return types, throws clauses, signatures, and callable members). Treat "
                        + "returning empty assertions ([] with assertionDecision NO_SAFE_ORACLE) strictly as a last "
                        + "resort, only when the available context is genuinely insufficient to produce any valid "
                        + "assertion (use expectedOutcome UNKNOWN only when normal vs. throwing cannot be determined "
                        + "at all).\n");
            } else {
                builder.append("- If documentation for a called member is partial or missing, rely on any available "
                        + "class Javadoc, signatures, and callable members; if no reliable expected behavior can be "
                        + "determined, return assertions as [] with assertionDecision NO_SAFE_ORACLE instead of "
                        + "guessing.\n");
            }
            builder.append("- Assertion intent is optional and defaults to INTENDED.\n");
        } else {
            builder.append("- Assertion intent is optional and currently must be REGRESSION; do not infer "
                    + "specification-expected behavior beyond the observed SUT behavior.\n");
        }
        if (exceptionOracleEnabled) {
            builder.append("- Value/state assertions are attached after the final test statement, while "
                    + "EXPECT_EXCEPTION wraps its target call statementId sN; do not emit placement or "
                    + "afterStatementId for assertions.\n");
        } else {
            builder.append("- Assertions are attached after the final test statement; do not emit placement or "
                    + "afterStatementId for assertions.\n");
        }
        builder.append("- Collection assertion aliases are allowed: CONTAINS/NOT_CONTAINS may use container+element, "
                + "SIZE_EQUALS may use target+size, MAP_CONTAINS_KEY may use map+key, and IS_EMPTY may use target.\n");
        if (includeRuntimeEvidence) {
            builder.append("- Assertion expressions must use only the canonical Java expression dialect accepted by "
                    + "the parser: literals, stable variable ids, listed callable members, simple field/array access, "
                    + "pure arithmetic/boolean/comparison operators, and observed-literal one-dimensional arrays.\n");
        } else {
            builder.append("- Assertion expressions must use only the canonical Java expression dialect accepted by "
                    + "the parser: literals, stable variable ids, listed callable members, simple field/array access, "
                    + "pure arithmetic/boolean/comparison operators, and literal one-dimensional arrays.\n");
        }
        builder.append("- Even when proposing variableNames, assertion expressions must use the stable vN ids, not the "
                + "proposed names.\n");
        builder.append("- Chained calls are allowed only when every call in the chain is listed for the receiver "
                + "variable or receiver type in Callable members.\n");
        builder.append("- Assertion expressions must be side-effect-free Java expressions and must not end with "
                + "semicolons.\n");
        builder.append("- expected and actual are Java expression strings: preserve Java quoting and escaping for "
                + "String and char literals (for example, use \"\\\"text\\\"\" as the JSON value for the Java "
                + "expression \"text\").\n");
        builder.append("- Use CONTAINS, SIZE_EQUALS, MAP_CONTAINS_KEY, or IS_EMPTY only when the corresponding "
                + "contains, size, containsKey, or isEmpty method is listed for that receiver/type.\n");
        builder.append("- Floating-point EQUALS assertions require a non-negative numeric delta; non-floating equality "
                + "must omit delta.\n");
        builder.append("- Array EQUALS assertions require compatible one-dimensional array operands; do not use "
                + "NOT_EQUALS on arrays.\n");
        builder.append("- If assertions is non-empty, set assertionDecision to PROPOSED and omit noAssertionReason.\n");
        if (intendedMode && exceptionOracleEnabled && includeRuntimeEvidence) {
            builder.append("- If assertions is empty (last resort only), keep expectedOutcome as NORMAL or THROWS "
                    + "when the outcome is known (use UNKNOWN only when it cannot be determined), set "
                    + "assertionDecision to NO_SAFE_ORACLE, and choose noAssertionReason from NO_STABLE_OBSERVATION, "
                    + "NO_LEGAL_CALLABLE, CANDIDATE_REDUNDANCY, ONLY_SETUP_VALUES, TRUNCATED_OBSERVATION, "
                    + "MISSING_DOCUMENTATION, OTHER.\n");
        } else if (intendedMode && exceptionOracleEnabled) {
            builder.append("- If assertions is empty (last resort only), keep expectedOutcome as NORMAL or THROWS "
                    + "when the outcome is known (use UNKNOWN only when it cannot be determined), set "
                    + "assertionDecision to NO_SAFE_ORACLE, and choose noAssertionReason from NO_LEGAL_CALLABLE, "
                    + "ONLY_SETUP_VALUES, MISSING_DOCUMENTATION, OTHER.\n");
        } else if (intendedMode && includeRuntimeEvidence) {
            builder.append("- If assertions is empty, set assertionDecision to NO_SAFE_ORACLE and choose "
                    + "noAssertionReason from NO_STABLE_OBSERVATION, NO_LEGAL_CALLABLE, THROWING_TEST, "
                    + "CANDIDATE_REDUNDANCY, ONLY_SETUP_VALUES, TRUNCATED_OBSERVATION, "
                    + "MISSING_DOCUMENTATION, OTHER.\n");
        } else if (intendedMode) {
            builder.append("- If assertions is empty, set assertionDecision to NO_SAFE_ORACLE and choose "
                    + "noAssertionReason from NO_LEGAL_CALLABLE, THROWING_TEST, ONLY_SETUP_VALUES, "
                    + "MISSING_DOCUMENTATION, OTHER.\n");
        } else if (includeRuntimeEvidence) {
            builder.append("- If assertions is empty, set assertionDecision to NO_SAFE_ORACLE and choose "
                    + "noAssertionReason from NO_STABLE_OBSERVATION, NO_LEGAL_CALLABLE, THROWING_TEST, "
                    + "CANDIDATE_REDUNDANCY, ONLY_SETUP_VALUES, TRUNCATED_OBSERVATION, OTHER.\n");
        } else {
            builder.append("- If assertions is empty, set assertionDecision to NO_SAFE_ORACLE and choose "
                    + "noAssertionReason from NO_LEGAL_CALLABLE, THROWING_TEST, ONLY_SETUP_VALUES, OTHER.\n");
        }
    }

    private static void appendEnabledField(StringBuilder builder, String field, boolean enabled) {
        if (enabled) {
            builder.append(' ').append(field);
        }
    }

    private static void appendResponseShape(StringBuilder builder, boolean assertionsEnabled,
                                            boolean testNames, boolean variableNames,
                                            boolean comments, boolean sectionBreaks,
                                            boolean intendedMode, boolean exceptionOracleEnabled) {
        builder.append("{\"schemaVersion\":")
                .append(LlmPostProcessingProtocol.RESPONSE_SCHEMA_VERSION);
        if (testNames) {
            builder.append(",\"testName\":\"optionalJavaIdentifier\"");
        }
        if (variableNames) {
            builder.append(",\"variableNames\":{\"v0\":\"optionalJavaIdentifier\"}");
        }
        if (comments) {
            builder.append(",\"comments\":[{\"afterStatementId\":\"s0\",\"text\":\"optional short comment\"}]");
        }
        if (sectionBreaks) {
            builder.append(",\"sectionBreaksAfter\":[\"s0\"]");
        }
        if (assertionsEnabled) {
            if (exceptionOracleEnabled) {
                builder.append(",\"expectedOutcome\":\"NORMAL_or_THROWS_or_UNKNOWN\"");
            }
            builder.append(",\"assertionDecision\":\"PROPOSED_or_NO_SAFE_ORACLE\"");
            builder.append(",\"noAssertionReason\":\"required only when assertions is empty\"");
            builder.append(",\"assertions\":[{\"assertionId\":\"a0\",\"kind\":\"TRUE\",");
            builder.append("\"actual\":\"optionalExpression\",");
            builder.append("\"intent\":\"")
                    .append(intendedMode ? "INTENDED" : "REGRESSION")
                    .append("\",");
            builder.append("\"purpose\":\"optional purpose\"}]");
        }
        builder.append("}");
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
