package com.sebu.backend.labchat;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import java.text.Normalizer;
import java.util.*;
import static com.sebu.backend.labchat.LabCatalog.Lab;

@Service
@Profile("ai-local")
class LabTopicSearch {
    private final LabVectorSearch vectors;
    LabTopicSearch(LabVectorSearch vectors) { this.vectors=vectors; }

    static String normalize(String text) {
        return Normalizer.normalize(text,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).strip();
    }

    // For a comparison about one named field, unrelated fields from the open card
    // would otherwise enter both the planner prompt and the semantic search query.
    static Lab referenceForQuestion(Lab reference, String question) {
        if (reference == null || reference.fields().size() < 2) return reference;
        String text = normalize(question);
        if (!text.matches("(?s).*(같|공통|겹|비슷|처럼|다른).*")
                || text.matches("(?s).*(말고|빼|제외|아닌|아니|필요 없|필요없|않|대신|전체|모든|전부|나머지|다른 분야).*")) return reference;
        var mentioned = reference.fields().stream().filter(field -> {
            String label = normalize(field).replaceFirst("\\s*\\([^()]+\\)$", "").strip();
            if (label.length() < 2) return false;
            String phrase = java.util.regex.Pattern.quote(label);
            return java.util.regex.Pattern.compile("(?<![\\p{L}\\p{N}])" + phrase
                    + "(?:이랑|이|가|을|를|은|는|과|와|만|도|으로|로|에서)?(?![\\p{L}\\p{N}])")
                    .matcher(text).find();
        }).toList();
        if (mentioned.size() != 1) return reference;
        return new Lab(reference.id(), reference.name(), reference.professor(), reference.department(), "", mentioned);
    }

    List<Lab> search(Collection<Lab> all, List<String> terms, Lab reference, String department) {
        List<Lab> eligible=all.stream().filter(l->reference==null || l.id()!=reference.id())
                .filter(l->department.isBlank() || normalize(l.department()).contains(normalize(department)))
                .filter(l->!l.topic().isBlank()).toList();
        Set<String> words=new LinkedHashSet<>();
        for (String term:terms) {
            words.add(normalize(term));
            words.addAll(Arrays.asList(normalize(term).split("[^\\p{L}\\p{N}]+")));
        }
        if(reference!=null) {
            reference.fields().forEach(field->words.add(normalize(field)));
            words.addAll(Arrays.asList(normalize(reference.description()).split("[^\\p{L}\\p{N}]+")));
        }
        words.removeIf(w->w.length()<2);
        var requestedLabels = RegisteredFieldNames.requested(terms);
        words.addAll(requestedLabels);
        Map<Long,Integer> lexical=new HashMap<>();
        for (Lab lab:eligible) {
            String document=normalize(lab.searchText());
            int hits=words.stream().filter(document::contains).mapToInt(w->Math.min(12,w.length())).sum();
            if(hits>0) lexical.put(lab.id(),hits);
        }
        List<Long> ids=lexical.keySet().stream().sorted(Comparator.<Long>comparingInt(lexical::get)
                .reversed().thenComparingLong(Long::longValue)).limit(20).toList();
        String query=reference==null?String.join(" ",terms):reference.topic()+" "+String.join(" ",terms);
        Map<Long,Double> rank=new HashMap<>();
        merge(rank,ids);
        List<Long> semantic=eligible.isEmpty()||query.isBlank()?List.of():vectors.rank(query,eligible);
        merge(rank,semantic);
        if (!requestedLabels.isEmpty()) {
            for (Lab lab : eligible) {
                if (lab.fields().stream().anyMatch(f -> requestedLabels.equals(RegisteredFieldNames.equivalents(f))))
                    rank.merge(lab.id(), 1.0/61, Double::sum);
            }
        }
        com.sebu.backend.global.logging.OperationalLog.labChatSearch(!semantic.isEmpty(),ids.size(),semantic.size());
        return eligible.stream().filter(l->rank.containsKey(l.id()))
                .sorted(Comparator.<Lab>comparingDouble(l->rank.get(l.id())).reversed().thenComparingLong(Lab::id))
                .limit(10).toList();
    }
    private static void merge(Map<Long,Double> rank,List<Long> ordered) {
        int i=0;
        for(long id:ordered) rank.merge(id,1.0/(61+i++),Double::sum);
    }
}
