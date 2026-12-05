package com.sebu.backend.labchat;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import static com.sebu.backend.labchat.LabChatModels.*;

/** Accepts a candidate only when its own sources support every requested criterion. */
final class RequiredEvidence {
    private RequiredEvidence() {}

    private static final Pattern MRI = Pattern.compile(
            "(?<![a-z0-9])(?:mri|mr[ -]+imag(?:e|es|ing)|magnetic[ -]+resonance)(?![a-z0-9])|자기\\s*공명");
    private static final Pattern RECONSTRUCTION = Pattern.compile(
            "복원|재구성|재건|(?<![a-z])(?:reconstruct(?:ion|ions|ed|ing|s)?|restor(?:ation|e|ed|ing))(?![a-z])");
    private static final Pattern ALTERNATIVE = Pattern.compile("또는|혹은|이거나|하거나|중 하나|(?<![a-z])or(?![a-z])");

    // Only an affirmative registration clause naming an entire catalogue label is
    // resolved here. Other phrasing goes through the independent question audit.
    private static final Pattern REGISTERED_AND = Pattern.compile(
            "^(.+?)(?:을|를)\\s*(?:연구\\s*분야로\\s*)?등록(?:했고|하고|했으며|하였고|하였으며)\\s*[,，]?\\s*(?=\\S)");

    static String explicitRegisteredField(String question, Collection<LabCatalog.Lab> labs) {
        String text = LabTopicSearch.normalize(question);
        var clause = REGISTERED_AND.matcher(text);
        if (!clause.find() || text.contains("둘 중") || text.contains("하나만") || text.contains("중 하나")) return "";
        String field = clause.group(1).strip();
        return labs.stream().flatMap(lab -> lab.fields().stream())
                .anyMatch(label -> sameField(field, label)) ? field : "";
    }

    static boolean sameField(String field, String label) {
        return LabTopicSearch.normalize(label).replace(" ", "").equals(field.replace(" ", ""))
                || sameReviewedLabel(field, label);
    }

    static Map<Long,List<Source>> verify(ChatClaude claude, String question, Plan plan, String explicitField,
                                         Map<Long,List<Source>> candidates, Map<Long,List<String>> registeredFields,
                                         List<Choice> proposedChoices) {
        var criteria = plan.requiredCriteria();
        // Proposed retrieval synonyms can be broader than the student's requirement.
        var checks=criteria.stream().map(c->Map.of("kind",c.kind().name(),"condition",c.condition())).toList();
        var audit=claude.call("audit",Map.of("question",question,"criteria",checks,"candidates",candidates,
                "registeredFields",registeredFields,"requiredRatings",plan.requiredRatings(),
                "department",plan.department(),"explicitRegisteredField",explicitField,
                "proposedChoices",proposedChoices),EvidenceAudit.class);
        if(audit==null || audit.proofs()==null || audit.uncoveredMandatoryConditions()==null) throw ChatFailure.invalid();
        for (String missing : audit.uncoveredMandatoryConditions()) {
            if (missing == null) throw ChatFailure.invalid();
            if (!missing.isBlank()) return Map.of();
        }
        Map<Long,Map<Integer,Source>> supported=new LinkedHashMap<>();
        for(Proof proof:audit.proofs()) {
            if(proof==null || proof.criterionIndex()<0 || proof.criterionIndex()>=criteria.size()
                    || proof.quote()==null || proof.quote().isBlank()) continue;
            var sources=candidates.getOrDefault(proof.laboratoryId(),List.of());
            for(Source source:sources) {
                if(source.laboratoryId()==proof.laboratoryId() && source.ref().equals(proof.ref())
                        && eligible(criteria.get(proof.criterionIndex()).kind(),source.kind())
                        && source.excerpt().contains(proof.quote().strip())
                        && supportsResearchTask(criteria.get(proof.criterionIndex()), proof.quote())
                        && directlyNamesField(criteria.get(proof.criterionIndex()),source,proof.quote(),
                                registeredFields.getOrDefault(source.laboratoryId(),List.of()))) {
                    supported.computeIfAbsent(source.laboratoryId(),key->new TreeMap<>())
                            .putIfAbsent(proof.criterionIndex(),source);
                }
            }
        }
        Map<Long,List<Source>> verified=new LinkedHashMap<>();
        if(criteria.isEmpty()) candidates.keySet().forEach(id -> verified.put(id,List.of()));
        supported.forEach((id,byCriterion)->{
            if(byCriterion.size()==criteria.size()) verified.put(id,byCriterion.values().stream().distinct().toList());
        });
        return verified;
    }

    // An authentic quote about a neighbouring imaging task can still be a false proof.
    // Treat modality + task as necessary evidence, in addition to the semantic audit.
    private static boolean supportsResearchTask(Criterion criterion, String quote) {
        if (criterion.kind() != EvidenceKind.RESEARCH) return true;
        String condition = LabTopicSearch.normalize(criterion.condition());
        if (!mentionsMriReconstruction(condition) || ALTERNATIVE.matcher(condition).find()) return true;
        return Arrays.stream(LabTopicSearch.normalize(quote).split("[.!?;。\\n]+"))
                .anyMatch(RequiredEvidence::mentionsMriReconstruction);
    }

    private static boolean mentionsMriReconstruction(String text) {
        return MRI.matcher(text).find() && RECONSTRUCTION.matcher(text).find();
    }

    private static boolean directlyNamesField(Criterion criterion,Source source,String quote,List<String> fields) {
        if(!source.kind().equals("RESEARCH_FIELD")) return true;
        // A list citation only proves the criterion if one complete registered label proves it alone.
        if(fields.stream().noneMatch(field->field.contains(quote.strip()))) {
            var labels = Arrays.asList(quote.strip().split(", ", -1));
            return labels.size() > 1 && Collections.indexOfSubList(fields, labels) >= 0
                    && labels.stream().anyMatch(label -> sameField(LabTopicSearch.normalize(criterion.condition()), label));
        }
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

    private static boolean sameReviewedLabel(String condition, String field) {
        var labels = RegisteredFieldNames.equivalents(condition);
        return !labels.isEmpty() && labels.equals(RegisteredFieldNames.equivalents(field));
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
