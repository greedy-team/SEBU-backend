package com.sebu.backend.global.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import okio.Buffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class StructuredLlmTest {
    private final ObjectMapper json = new ObjectMapper();
    private final StructuredLlm openAi = new StructuredLlm("openai", "openai-test", "example", "unused", "unused");

    @ParameterizedTest
    @ValueSource(strings = {"/news/claude-output-schema.json", "/news/claude-illustration-schema.json",
            "/mypage/lab-recommendation-schema.json", "/labchat/plan.json", "/labchat/answer.json", "/labchat/audit.json"})
    void sendsEachContractWithItsSchemaAndWithoutStorage(String resource) throws Exception {
        var schema = json.readTree(getClass().getResource(resource));
        var request = openAi.request(json, "instructions", Map.of("title", "sample"), schema, 1200);
        var buffer = new Buffer();
        request.body().writeTo(buffer);
        var body = json.readTree(buffer.readUtf8());
        assertThat(request.url().toString()).isEqualTo("https://api.openai.com/v1/responses");
        assertThat(request.header("Authorization")).isEqualTo("Bearer openai-test");
        assertThat(request.header("x-api-key")).isNull();
        assertThat(body.required("store").booleanValue()).isFalse();
        assertThat(body.at("/text/format/strict").booleanValue()).isTrue();
        assertThat(body.at("/text/format/schema")).isEqualTo(schema);
        assertThat(json.readTree(body.path("input").textValue()).path("title").textValue()).isEqualTo("sample");
    }

    @Test
    void onlyAcceptsCompletedAssistantText() throws Exception {
        var r = json.readTree("""
                {"status":"completed","output":[{"type":"reasoning"},{"type":"message","role":"assistant",
                 "status":"completed","content":[{"type":"output_text","text":"{}"}]}]}
                """);
        assertThat(openAi.completedText(r)).isEqualTo("{}");
        var response = (com.fasterxml.jackson.databind.node.ObjectNode) r;
        response.put("status","incomplete");
        assertThat(openAi.completedText(response)).isNull();
        response.put("status","completed");
        ((com.fasterxml.jackson.databind.node.ObjectNode) response.at("/output/1/content/0")).put("type","refusal");
        assertThat(openAi.completedText(response)).isNull();
    }

    @Test
    void selectingOpenAiRequiresItsOwnKey() {
        assertThat(new StructuredLlm("openai", "", "model", "anthropic-test", "model").configured()).isFalse();
    }

    @Test
    void anthropicUsesItsOwnEndpointAndResponseFormat() throws Exception {
        var llm = new StructuredLlm("anthropic", "unused", "unused", "claude-test", "model");
        var req = llm.request(json, "instructions", Map.of(), json.createObjectNode(), 200);
        assertThat(req.url().host()).isEqualTo("api.anthropic.com");
        assertThat(req.header("Authorization")).isNull();
        assertThat(req.header("x-api-key")).isEqualTo("claude-test");
        assertThat(llm.completedText(json.readTree("""
                {"stop_reason":"end_turn","content":[{"type":"text","text":"{}"}]}"""))).isEqualTo("{}");
    }
}
