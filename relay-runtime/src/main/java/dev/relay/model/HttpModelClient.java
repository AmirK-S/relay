package dev.relay.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** OpenAI-compatible chat completions client. The bearer key is read from the environment, never logged. */
public final class HttpModelClient implements ModelClient {
    public static final String DEFAULT_ENDPOINT = "https://api.prod.adaptionlabs.ai/api/v1/chat/completions";
    private static final int TRANSPORT_RETRIES = 8;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ObjectMapper mapper = new ObjectMapper();
    private final URI endpoint;
    private final String apiKey;
    private final Duration requestTimeout;
    private final int transportRetries;
    private final long maxBackoffMs;

    public HttpModelClient(URI endpoint, String apiKey, Duration requestTimeout) {
        this(endpoint, apiKey, requestTimeout, TRANSPORT_RETRIES, 30_000L);
    }

    /** With an explicit retry budget for 429 and 5xx answers; the v1 constructor keeps 8 retries capped at 30 s. */
    public HttpModelClient(URI endpoint, String apiKey, Duration requestTimeout, int transportRetries, long maxBackoffMs) {
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.requestTimeout = requestTimeout;
        this.transportRetries = transportRetries;
        this.maxBackoffMs = maxBackoffMs;
    }

    public static HttpModelClient fromEnvironment(Duration requestTimeout) {
        return fromEnvironment(requestTimeout, TRANSPORT_RETRIES, 30_000L);
    }

    public static HttpModelClient fromEnvironment(Duration requestTimeout, int transportRetries, long maxBackoffMs) {
        String key = System.getenv("ADAPTION_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("ADAPTION_API_KEY is not set");
        }
        String endpoint = System.getenv().getOrDefault("RELAY_ENDPOINT", DEFAULT_ENDPOINT);
        return new HttpModelClient(URI.create(endpoint), key, requestTimeout, transportRetries, maxBackoffMs);
    }

    @Override
    public CompletableFuture<ModelResponse> complete(ModelRequest request) {
        return CompletableFuture.supplyAsync(() -> send(request), executor);
    }

    private ModelResponse send(ModelRequest request) {
        try {
            String body = mapper.writeValueAsString(toPayload(request));
            HttpRequest httpRequest = HttpRequest.newBuilder(endpoint)
                    .timeout(requestTimeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            IOException last = null;
            for (int i = 0; i <= transportRetries; i++) {
                try {
                    HttpResponse<String> response = http.send(httpRequest, HttpResponse.BodyHandlers.ofString());
                    int status = response.statusCode();
                    if (status == 200) {
                        return parse(response.body(), i + 1);
                    }
                    if (status != 429 && status < 500) {
                        throw new IllegalStateException("HTTP " + status + ": " + abbreviate(response.body()));
                    }
                    last = new IOException("HTTP " + status);
                } catch (IOException e) {
                    last = e;
                }
                if (i < transportRetries) {
                    long backoff = Math.min(4000L * (i + 1), maxBackoffMs);
                    Thread.sleep(backoff + java.util.concurrent.ThreadLocalRandom.current().nextLong(backoff / 4 + 1));
                }
            }
            throw new IllegalStateException("transport failed after retries: " + last.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private ObjectNode toPayload(ModelRequest request) {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("model", request.model());
        payload.put("temperature", request.temperature());
        payload.put("seed", request.seed());
        payload.put("max_tokens", request.maxTokens());
        ArrayNode messages = payload.putArray("messages");
        for (Message m : request.messages()) {
            messages.addObject().put("role", m.role()).put("content", m.content());
        }
        return payload;
    }

    private ModelResponse parse(String body, int attempts) throws IOException {
        JsonNode root = mapper.readTree(body);
        JsonNode choice = root.path("choices").path(0);
        String content = choice.path("message").path("content").asText("");
        String finish = choice.path("finish_reason").asText("");
        JsonNode usage = root.path("usage");
        return new ModelResponse(
                content,
                finish,
                usage.path("prompt_tokens").asInt(),
                usage.path("completion_tokens").asInt(),
                root.path("model").asText(""),
                usage.path("completion_tokens_details").path("reasoning_tokens").asInt(0),
                attempts);
    }

    private static String abbreviate(String s) {
        return s.length() <= 300 ? s : s.substring(0, 300);
    }
}
