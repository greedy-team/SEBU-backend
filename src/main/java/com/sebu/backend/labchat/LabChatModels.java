package com.sebu.backend.labchat;

import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;

final class LabChatModels {
    private LabChatModels() {}

    enum Entry { SEARCH, NEWS, MYPAGE }
    enum Scope { TOPIC, SIMILAR, CURRENT, PREVIOUS, ENVIRONMENT, CLARIFY, UNAVAILABLE_FACT }
    enum Status { ANSWERED, CLARIFY, INSUFFICIENT_EVIDENCE }
    record Message(Entry entry, @Positive Long articleId, @Positive Long laboratoryId,
                   UUID sessionId, @Positive Integer expectedTurn, @NotNull UUID messageId,
                   @NotBlank @Size(max=500) String question) {}
    record Origin(Entry entry, Long articleId, Long laboratoryId) {}
    enum EvidenceKind { RESEARCH, REVIEW }
    record Criterion(EvidenceKind kind, String condition, List<String> equivalents) {}
    record Proof(long laboratoryId, int criterionIndex, String ref, String quote) {}
    record EvidenceAudit(List<Proof> proofs, List<String> uncoveredMandatoryConditions) {}
    record Plan(Scope scope, List<String> terms, String referenceName, int position,
                String department, String conditions, List<String> requiredRatings, boolean reviews,
                String clarification, List<Criterion> requiredCriteria) {}
    record Source(String ref, String kind, long laboratoryId, String excerpt) {}
    record Match(long laboratoryId, String name, String reason, List<String> evidenceRefs) {}
    record Response(UUID sessionId, int turn, Status status, String answer, List<Match> matches,
                    List<Source> sources, String clarification) {}
    record Choice(long laboratoryId, String reason, List<String> evidenceRefs) {}
    record Decision(Status status, List<Choice> choices, String clarification) {}
    record State(Plan plan, List<Long> lastIds) {
        static State empty() { return new State(null, List.of()); }
    }
}
