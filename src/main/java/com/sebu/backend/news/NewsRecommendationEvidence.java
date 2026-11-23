package com.sebu.backend.news;

import com.sebu.backend.news.NewsModels.FieldMatch;
import com.sebu.backend.news.NewsModels.RecommendationEvidence;

import java.util.List;
import java.util.regex.Pattern;

final class NewsRecommendationEvidence {
    private static final String REFERENCE_PREFIX = " [원문 문단: ";
    private static final Pattern SAVED_REFERENCE = Pattern.compile(Pattern.quote(REFERENCE_PREFIX) + "([1-9][0-9]{0,8})]$");
    private static final int EXCERPT_LENGTH = 240;

    private NewsRecommendationEvidence() {}

    // Keep the same format used by previously analyzed articles.
    static String store(FieldMatch match) {
        return match.evidenceParagraph() == 0 ? match.reason()
                : match.reason() + REFERENCE_PREFIX + match.evidenceParagraph() + "]";
    }

    static RecommendationEvidence read(long fieldId, String fieldName, String savedReason, List<String> paragraphs) {
        var reference = SAVED_REFERENCE.matcher(savedReason);
        if (!reference.find()) return new RecommendationEvidence(fieldId, fieldName, savedReason, null, null);
        var reason = savedReason.substring(0, reference.start());
        int paragraphNumber = Integer.parseInt(reference.group(1));
        if (paragraphNumber > paragraphs.size()) return new RecommendationEvidence(fieldId, fieldName, reason, null, null);
        return new RecommendationEvidence(fieldId, fieldName, reason, paragraphNumber,
                excerpt(paragraphs.get(paragraphNumber - 1)));
    }

    private static String excerpt(String paragraph) {
        if (paragraph.codePointCount(0, paragraph.length()) <= EXCERPT_LENGTH) return paragraph;
        int end = paragraph.offsetByCodePoints(0, EXCERPT_LENGTH);
        int lastSpace = paragraph.lastIndexOf(' ', end);
        return paragraph.substring(0, lastSpace >= end / 2 ? lastSpace : end).stripTrailing() + "…";
    }
}
