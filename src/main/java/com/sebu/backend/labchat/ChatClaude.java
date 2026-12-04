package com.sebu.backend.labchat;

import com.fasterxml.jackson.databind.*;
import okhttp3.*;
import com.sebu.backend.global.logging.OperationalLog;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

@Component
@Profile("ai-local")
class ChatClaude {
    private final ObjectMapper json;
    private final String key,model;
    private final OkHttpClient http=new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(35))
            .readTimeout(Duration.ofSeconds(35)).followRedirects(false).retryOnConnectionFailure(false).build();
    private final Map<String,Contract> contracts;
    private record Contract(String prompt,JsonNode schema) {}
    ChatClaude(ObjectMapper json,@Value("${app.news.anthropic-api-key:}") String key,
               @Value("${app.news.anthropic-model:}") String model) throws IOException {
        this.json=json;this.key=key;this.model=model;
        contracts=Map.of("plan",contract("plan"),"answer",contract("answer"),"audit",contract("audit"));
    }
    private Contract contract(String stage) throws IOException {
        String base="labchat/"+stage;
        return new Contract(new ClassPathResource(base+".txt").getContentAsString(StandardCharsets.UTF_8),
                json.readTree(new ClassPathResource(base+".json").getContentAsString(StandardCharsets.UTF_8)));
    }
    <T> T call(String stage,Object input,Class<T> type) {
        if(key.isBlank()||model.isBlank()) throw ChatFailure.unavailable();
        var contract=contracts.get(stage);
        var start=System.nanoTime();
        long inTokens=0, outTokens=0;
        String outcome="FAILURE";
        try {
            var body=Map.of("model",model,"max_tokens",stage.equals("plan")?700:1800,"system",contract.prompt,
                    "messages",List.of(Map.of("role","user","content",json.writeValueAsString(input))),
                    "output_config",Map.of("format",Map.of("type","json_schema","schema",contract.schema)));
            var request=new Request.Builder().url("https://api.anthropic.com/v1/messages")
                    .header("x-api-key",key).header("anthropic-version","2023-06-01")
                    .post(RequestBody.create(json.writeValueAsBytes(body),MediaType.get("application/json"))).build();
            try(var r=http.newCall(request).execute()) {
                if(r.code()==429) throw ChatFailure.limit();
                if(!r.isSuccessful()||r.body()==null) throw ChatFailure.unavailable();
                var response=json.readTree(r.body().byteStream().readNBytes(65536));
                var usage=response.path("usage");
                inTokens=usage.path("input_tokens").asLong();
                outTokens=usage.path("output_tokens").asLong();
                if(!"end_turn".equals(response.path("stop_reason").asText())||response.path("content").size()!=1)
                    throw ChatFailure.invalid();
                T parsed=json.readerFor(type).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readValue(response.path("content").get(0).path("text").asText());
                outcome="SUCCESS";
                return parsed;
            }
        } catch(com.fasterxml.jackson.core.JsonProcessingException ex){throw ChatFailure.invalid();}
        catch(IOException ex){throw ChatFailure.unavailable();}
        catch(ChatFailure ex){outcome=ex.code;throw ex;}
        finally { OperationalLog.labChatCall(stage.toUpperCase(Locale.ROOT),model,outcome,start,inTokens,outTokens); }
    }
}
