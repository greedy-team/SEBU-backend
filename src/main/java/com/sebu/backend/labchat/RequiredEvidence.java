package com.sebu.backend.labchat;

import java.util.*;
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
                        && source.excerpt().contains(proof.quote().strip())) {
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

    private static boolean eligible(EvidenceKind kind,String source) {
        return switch(kind) {
            case RESEARCH -> source.equals("RESEARCH_FIELD") || source.equals("LAB_DESCRIPTION");
            case REVIEW -> source.equals("REVIEW_COUNTS") || source.equals("REVIEW_TEXT");
        };
    }
}
