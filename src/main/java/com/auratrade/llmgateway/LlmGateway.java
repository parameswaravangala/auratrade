package com.auratrade.llmgateway;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The only door to LLMs. Resolves the tier from budget state, calls the provider, falls back one
 * tier on provider errors (never for critical agents, which retry once and then fail closed),
 * prices the run and records usage.
 */
@Service
public class LlmGateway {

  private static final Logger log = LoggerFactory.getLogger(LlmGateway.class);
  private static final int CRITICAL_ATTEMPTS = 2;
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

  private final TierResolver tiers;
  private final ModelInvoker invoker;
  private final UsageRecorder usage;
  private final GatewayProperties properties;
  private final Clock clock;

  LlmGateway(
      TierResolver tiers,
      ModelInvoker invoker,
      UsageRecorder usage,
      GatewayProperties properties,
      Clock clock) {
    this.tiers = tiers;
    this.invoker = invoker;
    this.usage = usage;
    this.properties = properties;
    this.clock = clock;
  }

  /** Same as the four-argument call with provider defaults. */
  public LlmResult call(AgentType agent, String system, String user) {
    return call(agent, system, user, CallOptions.DEFAULT);
  }

  /** Throws BudgetExceededException (do not run) or LlmCallFailedException (provider failed). */
  public LlmResult call(AgentType agent, String system, String user, CallOptions options) {
    AgentPolicy policy = properties.policy(agent);
    Tier tier = tiers.resolveTier(agent);
    String runId = UUID.randomUUID().toString();
    int attemptsOnTier = 0;

    while (true) {
      TierConfig config = properties.tier(tier);
      attemptsOnTier++;
      InvocationResult result;
      try {
        result = invoker.invoke(config.model(), system, user, options);
      } catch (BudgetExceededException e) {
        throw e;
      } catch (RuntimeException e) {
        if (policy.critical()) {
          if (attemptsOnTier >= CRITICAL_ATTEMPTS) {
            throw new LlmCallFailedException(agent, tier, e);
          }
          log.warn(
              "{} on {} failed, retrying same tier: {}", agent, tier, e.getClass().getSimpleName());
          continue;
        }
        Tier next = tier.oneDown(policy.floor());
        if (next == tier) {
          throw new LlmCallFailedException(agent, tier, e);
        }
        log.warn(
            "{} on {} failed, falling back to {}: {}",
            agent,
            tier,
            next,
            e.getClass().getSimpleName());
        tier = next;
        attemptsOnTier = 0;
        continue;
      }

      String model = result.resolvedModel() == null ? config.model() : result.resolvedModel();
      BigDecimal cost = CostCalculator.cost(config.price(), result.usage());
      usage.record(
          new UsageEntry(clock.instant(), agent, tier, model, result.usage(), cost, runId));
      if (result.text() == null
          || result.text().isBlank()
          || (options.jsonOutput() && !isObject(result.text()))) {
        throw new LlmCallFailedException(
            agent, tier, new IllegalStateException("Invalid model output"));
      }
      return new LlmResult(result.text(), tier, model, result.usage(), cost, runId);
    }
  }

  private static boolean isObject(String text) {
    try {
      return JSON.readTree(text).isObject();
    } catch (RuntimeException invalidOutput) {
      return false;
    }
  }
}
