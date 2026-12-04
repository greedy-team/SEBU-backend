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
