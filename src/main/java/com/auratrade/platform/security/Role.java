package com.auratrade.platform.security;

/** What a signed-in person may do (ADR 0079). There is no read-only viewer role. */
public enum Role {
  /** The platform owner: every account and every platform action. */
  OWNER,
  /** Holds accounts and acts only on the accounts they hold. */
  ACCOUNT_USER
}
