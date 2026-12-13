package com.auratrade.strategy;

import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Decoder for the immutable strategy evaluation plan shared across execution and research. */
public final class StoredTradePlan {
  private StoredTradePlan() {}

  /** Stored record JSON has structural subtypes and no class names or type tags. */
  public static TradePlan decode(ObjectMapper json, String payload) {
    JsonNode root = json.readTree(payload);
    JsonNode trailing = root.required("trailing");
    JsonNode invalidation = root.required("invalidation");
    if (!(trailing instanceof ObjectNode)
        || !(invalidation instanceof ObjectNode)
        || !root.required("stop").isNumber()
        || !root.required("stopReason").isString()
        || !root.required("maxHoldSessions").isIntegralNumber()) {
      throw new IllegalArgumentException("invalid stored paper strategy plan");
    }
    TradePlan.TrailingRule trail;
    if (trailing.isEmpty()) {
      trail = new TradePlan.TrailingRule.None();
    } else if (trailing.has("multiple")) {
      trail = json.treeToValue(trailing, TradePlan.TrailingRule.Atr.class);
    } else {
      trail = json.treeToValue(trailing, TradePlan.TrailingRule.Ema.class);
    }
    TradePlan.Invalidation invalidate =
        invalidation.isEmpty()
            ? new TradePlan.Invalidation.None()
            : json.treeToValue(invalidation, TradePlan.Invalidation.CloseBelow.class);
    List<TradePlan.Target> targets =
        List.of(json.treeToValue(root.required("targets"), TradePlan.Target[].class));
    return new TradePlan(
        json.treeToValue(root.required("entry"), TradePlan.Entry.class),
        root.required("stop").decimalValue(),
        root.required("stopReason").asString(),
        targets,
        trail,
        invalidate,
        root.required("maxHoldSessions").asInt());
  }
}
