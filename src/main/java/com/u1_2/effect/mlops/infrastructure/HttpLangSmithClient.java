package com.u1_2.effect.mlops.infrastructure;

import com.u1_2.effect.mlops.application.LangSmithClient;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** LangSmith REST API(/api/v1/feedback, /api/v1/datasets, /api/v1/examples) 호출 */
@Component
public class HttpLangSmithClient implements LangSmithClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final Map<String, String> datasetIds = new ConcurrentHashMap<>();
    private final JsonMapper jsonMapper;
    private final String apiKey;
    private final String endpoint;

    public HttpLangSmithClient(JsonMapper jsonMapper,
                               @Value("${app.mlops.langsmith.api-key:${LANGSMITH_API_KEY:}}") String apiKey,
                               @Value("${app.mlops.langsmith.endpoint:https://api.smith.langchain.com}") String endpoint) {
        this.jsonMapper = jsonMapper;
        this.apiKey = apiKey;
        this.endpoint = endpoint.replaceAll("/+$", "");
    }

    @Override
    public boolean configured() {
        return StringUtils.hasText(apiKey);
    }

    @Override
    public void upsertFeedback(UUID feedbackId, String runId, String key, int score, String comment) {
        ObjectNode body = jsonMapper.createObjectNode().put("id", feedbackId.toString()).put("run_id", runId)
                .put("key", key).put("score", score).put("comment", comment);
        var created = send("POST", "/api/v1/feedback", body);
        if (created.statusCode() == 409) {
            ObjectNode patch = jsonMapper.createObjectNode().put("score", score).put("comment", comment);
            check(send("PATCH", "/api/v1/feedback/" + feedbackId, patch));
            return;
        }
        check(created);
    }

    @Override
    public void addExample(String dataset, UUID exampleId, JsonNode inputs, JsonNode outputs, JsonNode metadata) {
        ObjectNode body = jsonMapper.createObjectNode().put("id", exampleId.toString())
                .put("dataset_id", datasetId(dataset));
        body.set("inputs", inputs);
        body.set("outputs", outputs);
        body.set("metadata", metadata);
        var response = send("POST", "/api/v1/examples", body);
        if (response.statusCode() != 409) {
            check(response);
        }
    }

    private String datasetId(String name) {
        return datasetIds.computeIfAbsent(name, n -> {
            var found = check(send("GET", "/api/v1/datasets?name=" + URLEncoder.encode(n, StandardCharsets.UTF_8), null));
            JsonNode list = jsonMapper.readTree(found.body());
            if (list.isArray() && !list.isEmpty()) {
                return list.get(0).path("id").asString();
            }
            ObjectNode create = jsonMapper.createObjectNode().put("name", n)
                    .put("description", "QA가 AI 1순위와 다른 원인을 채택한 사례 (RMA ID·분석 시점만, 원문 없음)");
            return jsonMapper.readTree(check(send("POST", "/api/v1/datasets", create)).body()).path("id").asString();
        });
    }

    private HttpResponse<String> send(String method, String path, JsonNode body) {
        var builder = HttpRequest.newBuilder(URI.create(endpoint + path)).timeout(TIMEOUT)
                .header("x-api-key", apiKey).header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body)));
        try {
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new LangSmithException("LangSmith 연결 실패: " + e.getMessage(), true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LangSmithException("LangSmith 호출이 중단됨", true);
        }
    }

    private static HttpResponse<String> check(HttpResponse<String> response) {
        int code = response.statusCode();
        if (code >= 200 && code < 300) {
            return response;
        }
        String body = response.body() == null ? "" : response.body();
        String detail = "LangSmith " + code + ": " + body.substring(0, Math.min(body.length(), 300));
        throw new LangSmithException(detail, code == 429 || code >= 500);
    }
}
