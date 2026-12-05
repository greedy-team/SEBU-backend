package com.sebu.backend.labchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.sebu.backend.global.ai.StructuredLlm;
import com.sebu.backend.mypage.recommendation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import static com.sebu.backend.labchat.LabChatModels.*;

// Runs the real engine against the local QA DB. Output omits credentials and review text.
public class TraceHoldout {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper();
        var env = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(args[0]))) { env.load(reader); }
        var ds = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:13306/sebu_ai_local?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=UTC",
                "sebu_ai_local",env.getProperty("V2_DB_PASSWORD"));
        var jdbc = new JdbcTemplate(ds);
        var catalog = new LabCatalog(JdbcClient.create(ds));
        var current = catalog.current();
        var snapshot = json.readTree(Path.of(args[1]).toFile());
        if (snapshot.size()!=current.size()) throw new IllegalStateException("Catalogue size changed");
        for (var row : snapshot) {
            var lab=json.treeToValue(row,LabCatalog.Lab.class);
            var actual=current.get(lab.id());
            if (actual==null || !lab.name().equals(actual.name()) || !lab.professor().equals(actual.professor())
                    || !lab.department().equals(actual.department()) || !lab.description().equals(actual.description())
                    || !new TreeSet<>(lab.fields()).equals(new TreeSet<>(actual.fields()))) throw new IllegalStateException("Catalogue drift");
        }
        // Instantiate the package-private recommendation repository with the same dependencies as the app.
        var ctor=ChatReviewEvidence.class.getConstructors()[0];
        var repo=ctor.getParameterTypes()[0].getDeclaredConstructors()[0];
        repo.setAccessible(true);
        var reviews=(ChatReviewEvidence)ctor.newInstance(repo.newInstance(jdbc,new NamedParameterJdbcTemplate(ds),json),
                new LaboratoryPreferenceService(null,jdbc,Clock.systemUTC()));
        var llm=new StructuredLlm(env.getProperty("SEBU_LLM_PROVIDER","openai"),
                env.getProperty("OPENAI_API_KEY",""),env.getProperty("OPENAI_MODEL","gpt-5.4-mini-2026-03-17"),
                env.getProperty("ANTHROPIC_API_KEY",""),env.getProperty("ANTHROPIC_MODEL",""));
        boolean replay = args.length == 5;
        Map<Integer,JsonNode> recorded = new HashMap<>();
        if (replay) {
            for (var row : json.readTree(Path.of(args[4]).toFile())) {
                if (!row.path("id").canConvertToInt() || recorded.put(row.get("id").intValue(), row) != null)
                    throw new IllegalArgumentException("Missing or duplicate replay question ID");
            }
        } else if (!llm.configured()) throw new IllegalArgumentException("Set the selected provider's API key and model in the local environment file");
        var results=new ArrayList<Map<String,Object>>();
        for (var q:json.readTree(Path.of(args[2]).toFile())) {
            var trace=new LinkedHashMap<String,Object>();
            trace.put("id",q.get("id").intValue());
            trace.put("provider",env.getProperty("SEBU_LLM_PROVIDER","openai"));
            trace.put("model",llm.model());
            if (replay) trace.put("replayed", true);
            var claude=new ChatClaude(json,llm) {
                @Override <T> T call(String stage,Object input,Class<T> type) {
                    trace.put("lastModelStage",stage);
                    T result;
                    if (replay) {
                        var row = recorded.get(q.get("id").intValue());
                        if (row == null || !row.hasNonNull(stage))
                            throw new IllegalArgumentException("Missing recorded " + stage + " for question " + q.get("id"));
                        result = json.convertValue(row.get(stage), type);
                    } else {
                        result = super.call(stage,input,type);
                    }
                    if (result instanceof Plan p) trace.put("plan",p);
                    if (result instanceof Decision d) {
                        trace.put("decision",d.status());
                        trace.put("proposed",d.choices().stream().map(Choice::laboratoryId).toList());
                    }
                    if (result instanceof EvidenceAudit audit) trace.put("proofReferences",audit.proofs().stream()
                            .map(v->List.of(v.laboratoryId(),v.criterionIndex(),v.ref())).toList());
                    if (result instanceof EvidenceAudit audit)
                        trace.put("blankMissingEntries", audit.uncoveredMandatoryConditions().stream()
                                .filter(Objects::nonNull).filter(String::isBlank).count());
                    return result;
                }
            };
            var search=new LabTopicSearch(new LabVectorSearch(json)) {
                @Override List<LabCatalog.Lab> search(Collection<LabCatalog.Lab> all,List<String> terms,LabCatalog.Lab anchor,String department) {
                    var pool=super.search(all,terms,anchor,department);
                    trace.put("pool",pool.stream().map(LabCatalog.Lab::id).toList());
                    return pool;
                }
            };
            var origin=new Origin(Entry.SEARCH,null,q.get("anchor").isNull()?null:q.get("anchor").longValue());
            var engine=new LabChatEngine(catalog,search,reviews,claude,false,false);
            if (!q.get("previous").isEmpty()) throw new IllegalArgumentException("This holdout uses fresh conversations only");
            try {
                var response=engine.ask(90010,origin,State.empty(),q.get("question").asText());
                engine.verify(origin,response);
                trace.put("status",response.status());
                trace.put("ids",response.matches().stream().map(Match::laboratoryId).toList());
            } catch (ChatFailure e) { trace.put("error",e.code); }
            results.add(trace);
            json.writerWithDefaultPrettyPrinter().writeValue(Path.of(args[3]).toFile(),results);
            if ("CHAT_UNAVAILABLE".equals(trace.get("error")) || "CHAT_LIMIT".equals(trace.get("error"))) break;
        }
    }
}
