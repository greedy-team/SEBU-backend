package com.sebu.backend.labchat;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import static com.sebu.backend.labchat.LabChatModels.*;

/** Accepts a candidate only when its own sources support every requested criterion. */
final class RequiredEvidence {
    private RequiredEvidence() {}

    static Map<Long,List<Source>> verify(ChatClaude claude, String question, List<Criterion> criteria,
                                         Map<Long,List<Source>> candidates, Map<Long,List<String>> registeredFields) {
        if(criteria.isEmpty()) return Map.of();
        // Proposed retrieval synonyms can be broader than the student's requirement.
        var checks=criteria.stream().map(c->Map.of("kind",c.kind().name(),"condition",c.condition())).toList();
        var audit=claude.call("audit",Map.of("question",question,"criteria",checks,"candidates",candidates,
                "registeredFields",registeredFields),EvidenceAudit.class);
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
                        && directlyNamesField(criteria.get(proof.criterionIndex()),source,proof.quote(),
                                registeredFields.getOrDefault(source.laboratoryId(),List.of()))) {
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

    private static boolean directlyNamesField(Criterion criterion,Source source,String quote,List<String> fields) {
        if(!source.kind().equals("RESEARCH_FIELD")) return true;
        // A verified full label can express the concept in terminology absent from the generated query.
        // In either path, the entire quote must come from one stored field.
        if(fields.stream().noneMatch(field->field.contains(quote.strip()))) return false;
        if(fields.contains(quote.strip())) return true;
        var excerpt=LabTopicSearch.normalize(quote);
        return Stream.concat(Stream.of(criterion.condition()),criterion.equivalents().stream())
                .map(LabTopicSearch::normalize).filter(term->term.length()>1)
                .anyMatch(term->namesConcept(excerpt,term));
    }

    private static boolean namesConcept(String field,String term) {
        field=LabTopicSearch.normalize(field);
        term=LabTopicSearch.normalize(term);
        if(term.matches("[a-z0-9 -]+")) {
            return Pattern.compile("(?<![a-z0-9])"+Pattern.quote(term)+"(?![a-z0-9])").matcher(field).find();
        }
        return field.replaceAll("\\s+","").contains(term.replaceAll("\\s+",""));
    }

    // Reviewed translations for labels registered separately in the catalogue.
    // Require whole labels on both sides: "분산학습" and "FL" are not safe substitutes.
    private static final Set<String> FEDERATED_LEARNING_LABELS = Set.of("연합학습", "federated learning");
    private static boolean sameReviewedLabel(String condition, String field) {
        return FEDERATED_LEARNING_LABELS.contains(LabTopicSearch.normalize(condition).replace("연합 학습","연합학습"))
                && FEDERATED_LEARNING_LABELS.contains(LabTopicSearch.normalize(field).replace("연합 학습","연합학습"));
    }

    static List<Match> directFieldMatches(List<Match> matches,List<Criterion> criteria,
                                         Map<Long,LabCatalog.Lab> labs) {
        var retained=new ArrayList<>(matches);
        for(Criterion criterion:criteria) {
            if(criterion.kind()!=EvidenceKind.RESEARCH) continue;
            var named=matches.stream().flatMap(m->labs.get(m.laboratoryId()).fields().stream())
                    .filter(f->namesConcept(f,criterion.condition()) || sameReviewedLabel(criterion.condition(),f)).toList();
            if(named.isEmpty()) continue;
            var terms=new ArrayList<String>();
            terms.add(criterion.condition());
            criterion.equivalents().stream().filter(t->named.stream().anyMatch(f->namesConcept(f,t))).forEach(terms::add);
            retained.removeIf(m->!m.evidenceRefs().contains(m.laboratoryId()+"-d")
                    && labs.get(m.laboratoryId()).fields().stream().noneMatch(f->sameReviewedLabel(criterion.condition(),f)
                            || terms.stream().anyMatch(t->namesConcept(f,t))));
        }
        return List.copyOf(retained);
    }

    private static boolean eligible(EvidenceKind kind,String source) {
        return switch(kind) {
            case RESEARCH -> source.equals("RESEARCH_FIELD") || source.equals("LAB_DESCRIPTION");
            case REVIEW -> source.equals("REVIEW_COUNTS") || source.equals("REVIEW_TEXT");
        };
    }
}
