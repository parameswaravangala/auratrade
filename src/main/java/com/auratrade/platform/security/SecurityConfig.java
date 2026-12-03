package com.auratrade.platform.security;

import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;

/**
 * Sign-in for every profile (ADR 0079): form login at {@code POST /api/v1/auth/login}, a server
 * session cookie, CSRF with a readable {@code XSRF-TOKEN} cookie sent back as {@code X-XSRF-TOKEN},
 * logout at {@code POST /api/v1/auth/logout}. Every endpoint needs a session except health and the
 * sign-in endpoints; without one the answer is 401, never a redirect. {@code LocalRequestGuard}
 * still runs first as a second layer.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

  static final String SIGN_IN_FAILED =
      "Sign-in failed. Check the username and password. After 5 failed attempts in a row a"
          + " username is locked for 15 minutes.";

  @Bean
  AppUserRepository appUserRepository(JdbcClient jdbc) {
    return new AppUserRepository(jdbc);
  }

  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder(12);
  }

  @Bean
  UserDetailsService userDetailsService(AppUserRepository users, Clock clock) {
    return new AppUserDetailsService(users, clock);
  }

  @Bean
  SignInAttempts signInAttempts(AppUserRepository users, Clock clock) {
    return new SignInAttempts(users, clock);
  }

  @Bean
  UserAccounts userAccounts(AppUserRepository users, PasswordEncoder encoder, Clock clock) {
    return new UserAccounts(users, encoder, clock);
  }

  @Bean
  OwnerBootstrap ownerBootstrap(
      AppUserRepository users,
      Clock clock,
      @Value("${auratrade.security.owner.username:}") String username,
      @Value("${auratrade.security.owner.password-hash:}") String passwordHash) {
    return new OwnerBootstrap(users, clock, username, passwordHash);
  }

  /** The filter chain exists only in a servlet web application (not in non-web tests or tools). */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
  static class Web {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, AppUserRepository users)
        throws Exception {
      http.authorizeHttpRequests(a ->
              a.requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info")
                  .permitAll()
                  .requestMatchers(HttpMethod.GET, "/api/v1/auth/csrf")
                  .permitAll()
                  .requestMatchers("/error")
                  .permitAll()
                  .requestMatchers("/api/v1/owner/**")
                  .hasRole(Role.OWNER.name())
                  .anyRequest()
                  .authenticated())
          .formLogin(f ->
              f.loginPage("/sign-in")
                  .loginProcessingUrl("/api/v1/auth/login")
                  .successHandler((req, res, auth) -> res.setStatus(HttpStatus.NO_CONTENT.value()))
                  .failureHandler((req, res, ex) ->
                      ProblemResponses.write(
                          res, 401, "Unauthorized", SIGN_IN_FAILED, "SIGN_IN_FAILED"))
                  .permitAll())
          .logout(l ->
              l.logoutUrl("/api/v1/auth/logout")
                  .logoutSuccessHandler(
                      new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT))
                  .deleteCookies("JSESSIONID"))
          .csrf(c -> c.spa())
          .httpBasic(AbstractHttpConfigurer::disable)
          .requestCache(AbstractHttpConfigurer::disable)
          .exceptionHandling(e ->
              e.authenticationEntryPoint((req, res, ex) ->
                      ProblemResponses.write(
                          res, 401, "Unauthorized", "Sign in to continue.", "SIGN_IN_REQUIRED"))
                  .accessDeniedHandler((req, res, ex) ->
                      ProblemResponses.write(
                          res,
                          403,
                          "Forbidden",
                          "Not allowed, or the security token is missing or stale. Reload and try again.",
                          "FORBIDDEN")))
          .addFilterBefore(new ActiveUserFilter(users), AuthorizationFilter.class);
      return http.build();
    }
  }
}
