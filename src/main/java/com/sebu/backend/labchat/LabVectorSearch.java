package com.sebu.backend.labchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.net.Proxy;
import java.time.Duration;
import java.util.*;

@Component
@Profile("ai-local")
class LabVectorSearch {
    private final ObjectMapper json;
    private final OkHttpClient http=new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(1)).callTimeout(Duration.ofSeconds(24))
            .readTimeout(Duration.ofSeconds(24)).retryOnConnectionFailure(false).followRedirects(false).build();
    LabVectorSearch(ObjectMapper json) { this.json=json; }

    List<Long> rank(String query, List<LabCatalog.Lab> labs) {
        try {
            var payload=Map.of("title","","body",query,"candidates",labs.stream()
                    .map(l->Map.of("id",l.id(),"name",l.name()+" "+l.topic())).toList());
            var req=new Request.Builder().url("http://127.0.0.1:18081/rank-labs")
                    .post(RequestBody.create(json.writeValueAsBytes(payload),MediaType.get("application/json"))).build();
            try(var res=http.newCall(req).execute()) {
                if(!res.isSuccessful()||res.body()==null) throw new IOException("worker unavailable");
                var matches=json.readTree(res.body().byteStream().readNBytes(16384)).path("matches");
                if(!matches.isArray()) throw new IOException("invalid ranking");
                List<Long> ids=new ArrayList<>();
                for(var row:matches) if(row.path("id").canConvertToLong()) ids.add(row.get("id").longValue());
                return ids.stream().distinct().limit(20).toList();
            }
        } catch(IOException e) {
            return List.of();
        }
    }
}
