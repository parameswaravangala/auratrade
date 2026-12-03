package com.auratrade.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PasswordPolicyTest {

  @Test
  void acceptsALongPassPhrase() {
    assertThat(PasswordPolicy.problem("asha", "four words of my own")).isEmpty();
  }

  @Test
  void refusesShortBlankOrUsernameBearingPasswords() {
    assertThat(PasswordPolicy.problem("asha", "short"))
        .hasValueSatisfying(p -> assertThat(p).contains("at least 12"));
    assertThat(PasswordPolicy.problem("asha", " ".repeat(12))).isPresent();
    assertThat(PasswordPolicy.problem("asha", "my name is ASHA ok"))
        .hasValueSatisfying(p -> assertThat(p).contains("username"));
    assertThat(PasswordPolicy.problem("asha", "x".repeat(73))).isPresent();
  }

  @Test
  void usernamesAreLowerCaseAndMatchTheDatabaseRule() {
    assertThat(PasswordPolicy.normaliseUsername("  Asha.R ")).isEqualTo("asha.r");
    assertThat(PasswordPolicy.usernameProblem("asha.r")).isEmpty();
    assertThat(PasswordPolicy.usernameProblem("1asha")).isPresent();
    assertThat(PasswordPolicy.usernameProblem("as")).isPresent();
    assertThat(PasswordPolicy.usernameProblem("a b c")).isPresent();
  }
}
