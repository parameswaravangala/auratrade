package com.auratrade.llmgateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ProviderRoutingModelInvokerTest {

  private static final ModelInvoker LOCAL =
      (model, system, user) -> new InvocationResult(model, new TokenUsage(3, 4, 0, 0));

  @Test
  void sendsOnlyExplicitRoutesAndPreservesTheLocalModelName() {
    AtomicInteger calls = new AtomicInteger();
    var invoker =
        new ProviderRoutingModelInvoker(
            LOCAL,
            "",
            "",
            request -> {
              calls.incrementAndGet();
              throw new AssertionError("Hosted transport must not be called");
            });
    assertThat(invoker.invoke("llama3.2:3b", "system", "synthetic").text())
        .isEqualTo("llama3.2:3b");
    assertThatThrownBy(() -> invoker.invoke("openai:fixture-model", "system", "synthetic"))
        .hasMessageContaining("OpenAI is not configured");
    assertThat(calls).hasValue(0);
  }

  @Test
  void mapsResponsesOutputModelAndSeparatelyBilledCachedTokens() {
    var invoker =
        new ProviderRoutingModelInvoker(
            LOCAL,
            "fixture-openai",
            "",
            request -> {
              assertThat(request.uri())
                  .isEqualTo(URI.create("https://api.openai.com/v1/responses"));
              assertThat(request.headers().firstValue("Authorization"))
                  .contains("Bearer fixture-openai");
              assertThat(request.timeout()).contains(Duration.ofSeconds(30));
              return """
              {"status":"completed","model":"fixture-model-2026-01-01",
               "output":[{"type":"message","content":[{"type":"output_text","text":"{}"}]}],
               "usage":{"input_tokens":20,"output_tokens":4,"input_tokens_details":{"cached_tokens":7}}}
              """;
            });
    var result =
        invoker.invoke("openai:fixture-model", "system", "synthetic", CallOptions.structuredJson());
    assertThat(result.text()).isEqualTo("{}");
    assertThat(result.usage()).isEqualTo(new TokenUsage(13, 4, 7, 0));
    assertThat(result.resolvedModel()).isEqualTo("openai:fixture-model-2026-01-01");
  }

  @Test
  void mapsClaudeUsageAndDiscardsTruncatedTextWithoutDroppingBilledTokens() {
    var invoker =
        new ProviderRoutingModelInvoker(
            LOCAL,
            "",
            "fixture-claude",
            request -> {
              assertThat(request.uri())
                  .isEqualTo(URI.create("https://api.anthropic.com/v1/messages"));
              assertThat(request.headers().firstValue("x-api-key")).contains("fixture-claude");
              assertThat(request.headers().firstValue("anthropic-version")).contains("2023-06-01");
              return """
              {"model":"fixture-claude","stop_reason":"max_tokens","content":[{"type":"text","text":"partial"}],
               "usage":{"input_tokens":21,"output_tokens":5,"cache_read_input_tokens":3,"cache_creation_input_tokens":2}}
              """;
            });
    var result = invoker.invoke("anthropic:fixture-claude", "system", "synthetic");
    assertThat(result.text()).isEmpty();
    assertThat(result.usage()).isEqualTo(new TokenUsage(21, 5, 3, 2));
    assertThat(result.resolvedModel()).isEqualTo("anthropic:fixture-claude");
  }

  @Test
  void neverCopiesProviderErrorBodiesIntoGatewayErrors() {
    var invoker =
        new ProviderRoutingModelInvoker(
            LOCAL,
            "fixture-openai",
            "",
            request -> {
              throw new IllegalStateException("Untrusted response body with sensitive details");
            });
    assertThatThrownBy(() -> invoker.invoke("openai:fixture-model", "system", "synthetic"))
        .hasMessage("Hosted model request or response failed")
        .hasNoCause();
  }
}
