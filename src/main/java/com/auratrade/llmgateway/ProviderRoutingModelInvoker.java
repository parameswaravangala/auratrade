package com.auratrade.llmgateway;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Routes explicitly prefixed tier models to hosted providers. Existing models stay on Ollama. */
final class ProviderRoutingModelInvoker implements ModelInvoker {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final URI OPENAI = URI.create("https://api.openai.com/v1/responses");
  private static final URI CLAUDE = URI.create("https://api.anthropic.com/v1/messages");
  private static final int MAX_OUTPUT_TOKENS = 2048;

  private final ModelInvoker local;
  private final String openAiKey;
  private final String anthropicKey;
  private final Function<HttpRequest, String> send;

  ProviderRoutingModelInvoker(ModelInvoker local, String openAiKey, String anthropicKey) {
    this(local, openAiKey, anthropicKey, hostedTransport());
  }

  ProviderRoutingModelInvoker(
      ModelInvoker local,
      String openAiKey,
      String anthropicKey,
      Function<HttpRequest, String> send) {
    this.local = local;
    this.openAiKey = openAiKey;
    this.anthropicKey = anthropicKey;
    this.send = send;
  }

  @Override
  public InvocationResult invoke(String model, String system, String user) {
    return invoke(model, system, user, CallOptions.DEFAULT);
  }

  @Override
  public InvocationResult invoke(String model, String system, String user, CallOptions options) {
    if (model.startsWith("openai:")) {
      return invokeOpenAi(model.substring("openai:".length()), system, user, options.jsonOutput());
    }
    if (model.startsWith("anthropic:")) {
      return invokeClaude(
          model.substring("anthropic:".length()), system, user, options.jsonOutput());
    }
    return local.invoke(model, system, user, options);
  }

  private InvocationResult invokeOpenAi(String model, String system, String user, boolean json) {
    var payload = new LinkedHashMap<String, Object>();
    payload.put("model", requireModel(model));
    payload.put("instructions", json ? jsonInstructions(system) : system);
    payload.put("input", user);
    payload.put("max_output_tokens", MAX_OUTPUT_TOKENS);
    payload.put("store", false);
    if (json) {
      payload.put("text", Map.of("format", Map.of("type", "json_object")));
    }
    JsonNode response =
        exchange(
            request(OPENAI, payload)
                .header("Authorization", "Bearer " + requireKey(openAiKey, "OpenAI"))
                .build());
    JsonNode usage = response.path("usage");
    long cached = usage.path("input_tokens_details").path("cached_tokens").asLong(0);
    long totalInput = usage.path("input_tokens").asLong(0);
    var counts =
        new TokenUsage(
            Math.max(0, totalInput - cached), usage.path("output_tokens").asLong(0), cached, 0);
    StringBuilder text = new StringBuilder();
    if ("completed".equals(response.path("status").asString())) {
      for (JsonNode output : response.path("output")) {
        if ("message".equals(output.path("type").asString())) {
          for (JsonNode part : output.path("content")) {
            appendText(text, part, "output_text");
          }
        }
      }
    }
    return new InvocationResult(text.toString(), counts, modelIdentity("openai:", model, response));
  }

  private InvocationResult invokeClaude(String model, String system, String user, boolean json) {
    var payload =
        Map.of(
            "model",
            requireModel(model),
            "system",
            json ? jsonInstructions(system) : system,
            "messages",
            List.of(Map.of("role", "user", "content", user)),
            "max_tokens",
            MAX_OUTPUT_TOKENS);
    JsonNode response =
        exchange(
            request(CLAUDE, payload)
                .header("x-api-key", requireKey(anthropicKey, "Anthropic"))
                .header("anthropic-version", "2023-06-01")
                .build());
    JsonNode usage = response.path("usage");
    var counts =
        new TokenUsage(
            usage.path("input_tokens").asLong(0),
            usage.path("output_tokens").asLong(0),
            usage.path("cache_read_input_tokens").asLong(0),
            usage.path("cache_creation_input_tokens").asLong(0));
    StringBuilder text = new StringBuilder();
    if ("end_turn".equals(response.path("stop_reason").asString())) {
      for (JsonNode part : response.path("content")) {
        appendText(text, part, "text");
      }
    }
    return new InvocationResult(
        text.toString(), counts, modelIdentity("anthropic:", model, response));
  }

  private static void appendText(StringBuilder text, JsonNode part, String type) {
    if (type.equals(part.path("type").asString())) {
      text.append(part.path("text").asString(""));
    }
  }

  private static String modelIdentity(String prefix, String requested, JsonNode response) {
    String reported = response.path("model").asString("");
    return prefix + (reported.matches("[A-Za-z0-9._:/-]{1,150}") ? reported : requested);
  }

  private static HttpRequest.Builder request(URI uri, Map<String, ?> payload) {
    return HttpRequest.newBuilder(uri)
        .timeout(Duration.ofSeconds(30))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload)));
  }

  private JsonNode exchange(HttpRequest request) {
    try {
      JsonNode body = JSON.readTree(send.apply(request));
      if (!body.isObject()) {
        throw new IllegalStateException("Expected a hosted model response object");
      }
      return body;
    } catch (RuntimeException error) {
      // Provider and JSON parser errors can include request or response data.
      throw new IllegalStateException("Hosted model request or response failed");
    }
  }

  private static String jsonInstructions(String system) {
    return system + "\nReturn a single JSON object without Markdown.";
  }

  private static String requireKey(String key, String provider) {
    if (key == null || key.isBlank()) {
      throw new IllegalStateException(provider + " is not configured");
    }
    return key;
  }

  private static String requireModel(String model) {
    if (!model.matches("[A-Za-z0-9._:/-]{1,150}")) {
      throw new IllegalArgumentException("Invalid hosted model identifier");
    }
    return model;
  }

  private static Function<HttpRequest, String> hostedTransport() {
    HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    return request -> {
      try {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
          throw new IllegalStateException("Hosted provider HTTP " + response.statusCode());
        }
        return response.body();
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Hosted provider request interrupted");
      } catch (IOException error) {
        throw new IllegalStateException("Hosted provider transport failure");
      }
    };
  }
}
