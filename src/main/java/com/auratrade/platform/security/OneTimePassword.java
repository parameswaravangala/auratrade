package com.auratrade.platform.security;

import java.security.SecureRandom;

/** Random one-time passwords the owner hands over (ADR 0079): 16 letters and digits in 4 groups. */
public final class OneTimePassword {

  // No 0/o, 1/l/i: easy to read out or copy by hand.
  private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";
  private static final SecureRandom RANDOM = new SecureRandom();

  private OneTimePassword() {}

  public static String generate() {
    StringBuilder b = new StringBuilder(19);
    for (int i = 0; i < 16; i++) {
      if (i > 0 && i % 4 == 0) {
        b.append('-');
      }
      b.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
    }
    return b.toString();
  }
}
