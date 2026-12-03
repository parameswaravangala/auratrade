package com.auratrade.platform.security;

import java.util.Collection;
import java.util.List;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * The principal in the session. Holds the hash only during authentication; Spring Security erases
 * it afterwards ({@link CredentialsContainer}), so the session never stores it.
 */
public final class SignedInUser implements UserDetails, CredentialsContainer {

  private final long id;
  private final String username;
  private final Role role;
  private final boolean enabled;
  private final boolean nonLocked;
  private String passwordHash;

  SignedInUser(
      long id, String username, Role role, boolean enabled, boolean nonLocked, String hash) {
    this.id = id;
    this.username = username;
    this.role = role;
    this.enabled = enabled;
    this.nonLocked = nonLocked;
    this.passwordHash = hash;
  }

  /** A signed-in user without credentials, for sessions built in code (tests, tools). */
  public static SignedInUser of(long id, String username, Role role) {
    return new SignedInUser(id, username, role, true, true, null);
  }

  public long id() {
    return id;
  }

  public Role role() {
    return role;
  }

  @Override
  public Collection<? extends GrantedAuthority> getAuthorities() {
    return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
  }

  @Override
  public String getPassword() {
    return passwordHash;
  }

  @Override
  public String getUsername() {
    return username;
  }

  @Override
  public boolean isAccountNonLocked() {
    return nonLocked;
  }

  @Override
  public boolean isEnabled() {
    return enabled;
  }

  @Override
  public void eraseCredentials() {
    passwordHash = null;
  }

  @Override
  public String toString() {
    return "SignedInUser[" + username + ", " + role + "]";
  }
}
