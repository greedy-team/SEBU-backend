package com.sebu.backend.news;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

final class NewsModels {
    record Source(String originalUrl, String title, String body, LocalDate publishedDate,
                  Instant publishedAt, String sourceName, List<String> authors, String licenseUrl, boolean preview) {}
    record Image(String url, String type) {}
    record Candidate(long id, String name) {}
    record FieldMatch(long id, String fieldName, String reason, int evidenceParagraph) {}
    record Analysis(List<String> summary, List<String> keywords, List<FieldMatch> fieldMatches, JsonNode illustration) {}
    record Result(Analysis analysis, String model, long elapsedMs, long inputTokens, long outputTokens) {}
    record RelatedField(long id, String name) {}
    record Department(long id, String name) {}
    record Professor(String name) {}
    record RelatedLab(long id, String name, Department department, Professor professor, List<String> researchFields) {}
    record RecommendationEvidence(long fieldId, String fieldName, String reason, Integer paragraphNumber, String excerpt) {}
    record Card(long id, String title, LocalDate publishedDate, String sourceName, Image image,
                String excerpt, List<RelatedField> researchFields, List<String> categoryCodes) {}
    record Detail(long id, String title, String originalTitle, LocalDate publishedDate, String sourceName,
                  String originalUrl, List<String> authors, String licenseUrl, Image image, List<String> summary,
                  List<String> keywords, String excerpt, List<RelatedField> researchFields,
                  List<RelatedLab> recommendedLaboratories, List<String> categoryCodes,
                  Map<Long, List<RecommendationEvidence>> recommendationEvidence) {}
}
