package com.sebu.backend.labchat;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import static com.sebu.backend.labchat.LabChatModels.*;

/** Accepts a candidate only when its own sources support every requested criterion. */
final class RequiredEvidence {
    private RequiredEvidence() {}

    static Map<Long,List<Source>> verify(ChatClaude claude, List<Criterion> criteria,
                                         Map<Long,List<Source>> candidates) {
        if(criteria.isEmpty()) return Map.of();
        var audit=claude.call("audit",Map.of("criteria",criteria,"candidates",candidates),EvidenceAudit.class);
        if(audit==null || audit.proofs()==null) throw ChatFailure.invalid();
        Map<Long,Map<Integer,Source>> supported=new LinkedHashMap<>();
        for(Proof proof:audit.proofs()) {
            if(proof==null || proof.criterionIndex()<0 || proof.criterionIndex()>=criteria.size()
                    || proof.quote()==null || proof.quote().isBlank()) continue;
            var sources=candidates.getOrDefault(proof.laboratoryId(),List.of());
            for(Source source:sources) {
                if(source.laboratoryId()==proof.laboratoryId() && source.ref().equals(proof.ref())
                        && eligible(criteria.get(proof.criterionIndex()).kind(),source.kind())
                        && source.excerpt().contains(proof.quote().strip())
                        && directlyNamesField(criteria.get(proof.criterionIndex()),source,proof.quote())) {
                    supported.computeIfAbsent(source.laboratoryId(),key->new TreeMap<>())
                            .putIfAbsent(proof.criterionIndex(),source);
                }
            }
        }
        Map<Long,List<Source>> verified=new LinkedHashMap<>();
        supported.forEach((id,byCriterion)->{
            if(byCriterion.size()==criteria.size()) verified.put(id,byCriterion.values().stream().distinct().toList());
        });
        return verified;
    }

    private static boolean directlyNamesField(Criterion criterion,Source source,String quote) {
        if(!source.kind().equals("RESEARCH_FIELD")) return true;
        // A comma-separated catalogue lists independent fields. Do not join fragments from different entries.
        var fields=Arrays.stream(quote.split("[,;，]")).map(LabTopicSearch::normalize).toList();
        return Stream.concat(Stream.of(criterion.condition()),criterion.equivalents().stream())
                .map(LabTopicSearch::normalize).filter(term->term.length()>1)
                .anyMatch(term->fields.stream().anyMatch(field->namesConcept(field,term)));
    }

    private static boolean namesConcept(String field,String term) {
        if(term.matches("[a-z0-9 -]+")) {
            return Pattern.compile("(?<![a-z0-9])"+Pattern.quote(term)+"(?![a-z0-9])").matcher(field).find();
        }
        return field.replaceAll("\\s+","").contains(term.replaceAll("\\s+",""));
    }

    private static boolean eligible(EvidenceKind kind,String source) {
        return switch(kind) {
            case RESEARCH -> source.equals("RESEARCH_FIELD") || source.equals("LAB_DESCRIPTION");
            case REVIEW -> source.equals("REVIEW_COUNTS") || source.equals("REVIEW_TEXT");
        };
    }
}
