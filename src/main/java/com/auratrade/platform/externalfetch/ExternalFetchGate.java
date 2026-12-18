package com.auratrade.platform.externalfetch;

/**
 * Restricted-mode interlock on every fetch to an outside site or provider (OM-27, review #11036).
 *
 * <p>Off unless {@code auratrade.external-fetch.enabled} is true. A refused fetch never opens a
 * connection and never writes, so owner-only routes cannot reach the network by accident. The
 * refusal is checked first in each outbound method, before any client, ingestion or database call.
 */
public final class ExternalFetchGate {

  private final boolean enabled;

  public ExternalFetchGate(boolean enabled) {
    this.enabled = enabled;
  }

  public boolean enabled() {
    return enabled;
  }

  /** Throws unless external fetches are enabled. Call it before any outbound work. */
  public void require(String what) {
    if (!enabled) {
      throw new ExternalFetchDisabled(what);
    }
  }

  /** The refusal: mapped to 503 by the API advice. Nothing was fetched or written. */
  public static final class ExternalFetchDisabled extends RuntimeException {
    public ExternalFetchDisabled(String what) {
      super(
          what
              + " is refused: external fetches are disabled"
              + " (auratrade.external-fetch.enabled=false)");
    }
  }
}
