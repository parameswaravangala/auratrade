package com.auratrade.platform.security;

import java.time.Clock;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/** Loads a user for form login: disabled users and locked usernames cannot sign in. */
class AppUserDetailsService implements UserDetailsService {

  private final AppUserRepository users;
  private final Clock clock;

  AppUserDetailsService(AppUserRepository users, Clock clock) {
    this.users = users;
    this.clock = clock;
  }

  @Override
  public UserDetails loadUserByUsername(String username) {
    AppUser u = users.find(username).orElseThrow(() -> new UsernameNotFoundException("unknown"));
    String hash = users.passwordHash(u.username()).orElseThrow();
    return new SignedInUser(
        u.id(), u.username(), u.role(), u.active(), !u.lockedAt(clock.instant()), hash);
  }
}
