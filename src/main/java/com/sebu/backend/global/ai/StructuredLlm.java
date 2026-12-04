package com.sebu.backend.global.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** Wire protocol for the provider selected by the local AI profile. */
@Component
@Profile("ai-local")
public class StructuredLlm {
    private final boolean openAi;
    private final String model;
    private final String key;

    public StructuredLlm(@Value("${app.local-llm.provider:openai}") String provider,
                         @Value("${OPENAI_API_KEY:}") String openAiKey,
                         @Value("${OPENAI_MODEL:gpt-5.4-mini-2026-03-17}") String openAiModel,
                         @Value("${ANTHROPIC_API_KEY:}") String anthropicKey,
                         @Value("${ANTHROPIC_MODEL:}") String anthropicModel) {
        openAi = switch (provider) {
            case "openai" -> true;
            case "anthropic" -> false;
            default -> throw new IllegalArgumentException("Unsupported local LLM provider");
        };
        key = openAi ? openAiKey : anthropicKey;
        model = openAi ? openAiModel : anthropicModel;
    }

    public String model() { return model; }

    public boolean configured() {
        return key != null && !key.isBlank() && model != null && !model.isBlank();
    }

    public Request request(ObjectMapper json, String instructions, Object input, JsonNode schema,
                           int maxTokens) throws JsonProcessingException {
        String content = json.writeValueAsString(input);
        Request.Builder request = new Request.Builder();
        Map<String, ?> body;
        if (openAi) {
            request.url("https://api.openai.com/v1/responses").header("Authorization", "Bearer " + key);
            body = Map.of("model", model, "store", false, "instructions", instructions, "input", content,
                    "max_output_tokens", maxTokens, "text", Map.of("format", Map.of(
                            "type", "json_schema", "name", "sebu_result", "strict", true, "schema", schema)));
        } else {
            request.url("https://api.anthropic.com/v1/messages").header("x-api-key", key)
                    .header("anthropic-version", "2023-06-01");
            body = Map.of("model", model, "system", instructions, "max_tokens", maxTokens,
                    "messages", List.of(Map.of("role", "user", "content", content)),
                    "output_config", Map.of("format", Map.of("type", "json_schema", "schema", schema)));
        }
        return request.post(RequestBody.create(json.writeValueAsBytes(body), MediaType.get("application/json"))).build();
    }

    /** Reject refusals, incomplete or ambiguous completions before domain validation. */
    public String completedText(JsonNode response) {
        if (response == null) return null;
        JsonNode parts;
        String expectedType;
        if (openAi) {
            if (!"completed".equals(response.path("status").asText()) || !response.path("output").isArray()) return null;
            JsonNode message = null;
            for (JsonNode item : response.path("output")) {
                if ("reasoning".equals(item.path("type").asText())) continue;
                if (message != null || !"message".equals(item.path("type").asText())
                        || !"assistant".equals(item.path("role").asText())
                        || !"completed".equals(item.path("status").asText())) return null;
                message = item;
            }
            if (message == null) return null;
            parts = message.path("content");
            expectedType = "output_text";
        } else {
            if (!"end_turn".equals(response.path("stop_reason").asText())) return null;
            parts = response.path("content");
            expectedType = "text";
        }
        if (!parts.isArray() || parts.size() != 1) return null;
        var part = parts.get(0);
        return expectedType.equals(part.path("type").asText()) ? part.path("text").textValue() : null;
    }
}

