/**
 * Users and sign-in (ADR 0079): people stored in {@code app_user} with BCrypt hashes, form login
 * with a server session, CSRF, lockout after repeated failures, and the signed-in user as the actor
 * of every change. Shared kernel: feature modules ask {@link CurrentUser} who is acting.
 */
package com.auratrade.platform.security;
