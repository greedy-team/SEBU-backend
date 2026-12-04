package com.sebu.backend.labchat;

import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;
import static com.sebu.backend.labchat.LabChatModels.*;

/** Offline paired test of the exact post-model filter. No model responses are generated here. */
public class ReplayFilter {
    public static void main(String[] args) throws Exception {
        var mapper=new ObjectMapper();
        Path input=Path.of(args[0]), output=Path.of(args[1]);
        Files.createDirectories(output);
        Map<Long,LabCatalog.Lab> labs=new HashMap<>();
        for(var node:mapper.readTree(input.resolve("catalog.json").toFile())){
            var r=mapper.treeToValue(node,LabCatalog.Lab.class); labs.put(r.id(),r);
        }
        for(int i=1;i<=30;i++){
            var file=String.format("live-%02d.json",i);
            var row=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(input.resolve(file).toFile());
            row.put("replay","archived response; final server filter only");
            if(row.path("C").path("status").asText().equals("ANSWERED")){
                var result=mapper.treeToValue(row.get("C"),LabChatEngine.Result.class);
                var plan=result.state().plan();
                var accepted=RequiredEvidence.directFieldMatches(result.matches(),plan.requiredCriteria(),labs);
                var ids=accepted.stream().map(Match::laboratoryId).toList();
                Set<String> refs=new HashSet<>(); accepted.forEach(m->refs.addAll(m.evidenceRefs()));
                var sources=result.sources().stream().filter(s->refs.contains(s.ref())).toList();
                var oldIds=new ArrayList<Long>();
                if(accepted.isEmpty()){
                    var question=mapper.readTree(input.resolve("questions.json").toFile()).get(i-1);
                    question.get("previous").forEach(n->oldIds.add(n.asLong()));
                }
                var state=new State(plan,accepted.isEmpty()?oldIds:ids);
                row.set("C",mapper.valueToTree(new LabChatEngine.Result(state,
                        accepted.isEmpty()?Status.INSUFFICIENT_EVIDENCE:Status.ANSWERED,accepted,sources,
                        accepted.isEmpty()?"모든 필수 조건을 함께 확인할 수 있는 연구실 자료가 없어요.":
                                accepted.size()==result.matches().size()?result.clarification():"")));
            }
            mapper.writerWithDefaultPrettyPrinter().writeValue(output.resolve(file).toFile(),row);
        }
    }
}
