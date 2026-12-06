package com.auratrade.llmgateway;

/** Provider response with its reported model version when available. */
record InvocationResult(String text, TokenUsage usage, String resolvedModel) {
  InvocationResult(String text, TokenUsage usage) {
    this(text, usage, null);
  }
}
