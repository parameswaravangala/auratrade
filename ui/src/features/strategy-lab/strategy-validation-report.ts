import { GateView } from "@/api/schemas";

/** Normalize direct and background-job gate payloads into the shared GateView contract. */
export function parseGateReport(value: unknown) {
  const pending: unknown[] = [value];
  const seen = new Set<object>();
  while (pending.length > 0) {
    const candidate = pending.shift();
    if (typeof candidate === "string") {
      try {
        pending.push(JSON.parse(candidate));
      } catch {
        // Try other known envelopes.
      }
      continue;
    }
    if (!candidate || typeof candidate !== "object" || seen.has(candidate)) {
      continue;
    }
    seen.add(candidate);
    const envelope = candidate as Record<string, unknown>;

    // Background gate jobs return metadata at the root and metrics under "report".
    // Normalize that documented job shape to the GateView contract used by the UI.
    if (envelope.report && typeof envelope.report === "object" && !Array.isArray(envelope.report)) {
      const nested = envelope.report as Record<string, unknown>;
      const normalized = {
        ...envelope,
        ...nested,
        strategy: nested.strategy ?? nested.strategyRef ?? envelope.strategy ?? envelope.strategyRef,
        chosenSetting:
          nested.chosenSetting ??
          nested.chosenSettingId ??
          envelope.chosenSetting ??
          envelope.chosenSettingId ??
          "",
        from: nested.from ?? envelope.from,
        oosStart: nested.oosStart ?? envelope.oosStart,
        to: nested.to ?? envelope.to,
        source: nested.source ?? envelope.source,
        benchmark: nested.benchmark ?? envelope.benchmark,
        settings: nested.settings ?? envelope.settings,
        candidateShares: nested.candidateShares ?? envelope.candidateShares,
        seconds: nested.seconds ?? envelope.seconds,
        caveats: nested.caveats ?? envelope.caveats,
      };
      const normalizedResult = GateView.safeParse(normalized);
      if (normalizedResult.success) return normalizedResult.data;
      pending.push(nested);
    }

    const parsed = GateView.safeParse(candidate);
    if (parsed.success) return parsed.data;
    for (const key of ["gate", "gateView", "validation", "result", "data", "payload", "summary"]) {
      if (envelope[key] !== undefined && envelope[key] !== candidate) pending.push(envelope[key]);
    }
  }
  return null;
}
