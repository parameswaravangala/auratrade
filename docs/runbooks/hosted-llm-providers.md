# Hosted LLM providers

Ollama is the default. A hosted route is selected explicitly by configuring an existing tier's model as `openai:<model>` or `anthropic:<model>`. The `LOCAL` tier should retain its Ollama model so it can serve as a local fallback where the agent policy allows it.

For an approved hosted tier, set its price per million fresh input, output, cache-read, and cache-write tokens to the rates for that deployment. The bundled example prices are for local testing. Set `OPENAI_API_KEY` or `ANTHROPIC_API_KEY` through the deployment secret store and never commit credentials. A missing key fails the provider attempt before an HTTP request. Hosted requests use fixed HTTPS endpoints and a 30-second request timeout.

Use only data approved for the selected provider. The gateway records billed tokens and the provider-reported model version. Invalid or truncated output is rejected after usage is recorded. JSON mode verifies that the result is a single object. Consumers still validate the task-specific schema, source citations and numerical claims. Temperature and seed options may be ignored for hosted models.

The gateway tests exercise synthetic provider responses without live requests or spend. Record live accuracy, latency, cost and data-handling validation under [SCRUM-20](https://parameswara-vangala.atlassian.net/browse/SCRUM-20) before relying on hosted output.
