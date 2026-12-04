package com.sebu.backend.labchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.lang.reflect.Method;

/** Isolates retrieval on the frozen catalogue; never reads the expected IDs or status. */
public class HoldoutRetrieval {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper();
        var labs = new LinkedHashMap<Long, LabCatalog.Lab>();
        for (var record : json.readTree(Path.of(args[0]).toFile())) {
            var lab = json.treeToValue(record, LabCatalog.Lab.class);
            labs.put(lab.id(), lab);
        }
        var outputs = new ArrayList<Object>();
        Method projection = null;
        try {
            projection = LabTopicSearch.class.getDeclaredMethod("referenceForQuestion", LabCatalog.Lab.class, String.class);
        } catch (NoSuchMethodException baseline) {
            // The baseline sends the entire reference card.
        }
        for (var row : json.readTree(Path.of(args[1]).toFile())) {
            var question = row.get("question").asText();
            var terms = new LinkedHashSet<String>();
            for (var token : question.split("[^\\p{L}\\p{N}]+")) {
                String stem = token.replaceFirst("(으로|에서|처럼|까지|과|와|을|를|이|가|은|는|도|에|의)$","");
                if (stem.length() > 1) terms.add(stem);
            }
            var reference = labs.get(row.path("anchor").asLong());
            if (projection != null && reference != null) {
                reference = (LabCatalog.Lab) projection.invoke(null, reference, question);
            }
            var trace = new LinkedHashMap<String,Object>();
            trace.put("id",row.get("id").asInt());
            trace.put("referenceFields",reference == null ? List.of() : reference.fields());
            var vectors = new LabVectorSearch(json) {
                @Override List<Long> rank(String q, List<LabCatalog.Lab> candidates) {
                    var ranked = super.rank(q, candidates);
                    if (ranked.isEmpty()) throw new IllegalStateException("Local E5 worker returned no results");
                    trace.put("vectorIds",ranked);
                    return ranked;
                }
            };
            var pool = new LabTopicSearch(vectors).search(labs.values(),List.copyOf(terms),reference,"");
            trace.put("pool",pool.stream().map(LabCatalog.Lab::id).toList());
            outputs.add(trace);
        }
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of(args[2]).toFile(),outputs);
    }
}
