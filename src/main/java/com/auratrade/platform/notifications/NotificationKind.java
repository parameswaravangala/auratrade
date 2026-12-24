package com.auratrade.platform.notifications;

/** What a notification is about (ADR 0079). */
public enum NotificationKind {
  /** The owner turned the platform autonomy switch off; account switches were turned off. */
  PLATFORM_AUTONOMY_OFF,
  /** The owner turned the platform autonomy switch on; holders may turn their accounts on. */
  PLATFORM_AUTONOMY_ON,
  /** An account was assigned to this user. */
  ACCOUNT_ASSIGNED,
  /** An account this user held was given to someone else or back to the platform. */
  ACCOUNT_UNASSIGNED,
  /** The owner paused an account. */
  ACCOUNT_PAUSED,
  /** The owner closed or started closing an account. */
  ACCOUNT_CLOSED,
  /** The owner reset an account this user holds (ADR 0085). */
  ACCOUNT_RESET,
  /** A held paper share traded at or below its stop. */
  HOLDING_BELOW_STOP,
  /** Bad news or a sharp fall on a held paper share; a suggestion, never an order. */
  HOLDING_AT_RISK,
  /** A new strategy version is available for an account. */
  STRATEGY_VERSION_AVAILABLE,
  /** A committed research recommendation revision, not an execution instruction. */
  RECOMMENDATION_REVISED,
  /** A sampled quote is approaching a research entry; no trigger is confirmed. */
  RECOMMENDATION_ENTRY_NEAR,
  /** Negative observed market reaction associated with material news; research only. */
  RECOMMENDATION_NEWS_RISK,
  /** The recorded EOD regime differs from the setup's pinned regime. */
  RECOMMENDATION_REGIME_CHANGED
}
