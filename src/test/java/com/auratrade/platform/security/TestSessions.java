package com.auratrade.platform.security;

import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * Integration-test helper: creates users straight in {@code app_user} and signs in over real HTTP
 * with a cookie jar and the CSRF token, as the browser does.
 */
public final class TestSessions {

  private static final BCryptPasswordEncoder FAST = new BCryptPasswordEncoder(4);

  private TestSessions() {}

  /** Creates a user (no forced password change unless asked) and returns its id. */
  public static long createUser(
      AppUserRepository users, String username, String password, Role role, boolean mustChange) {
    return users.insert(
        username, username, FAST.encode(password), role, mustChange, Instant.now(), "test");
  }

  public static String hash(String password) {
    return FAST.encode(password);
  }

  /** One browser: a cookie jar against one server. */
  public static final class Browser {
    private final int port;
    private final CookieManager cookies = new CookieManager();
    private final HttpClient http;

    public Browser(int port) {
      this.port = port;
      this.http = HttpClient.newBuilder().cookieHandler(cookies).build();
    }

    public HttpResponse<String> get(String path) throws Exception {
      return http.send(
          HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    /** POST with JSON and a fresh CSRF token. */
    public HttpResponse<String> postJson(String path, String json) throws Exception {
      return post(path, "application/json", json, true);
    }

    public HttpResponse<String> delete(String path) throws Exception {
      get("/api/v1/auth/csrf");
      return http.send(
          HttpRequest.newBuilder(uri(path)).DELETE().header("X-XSRF-TOKEN", xsrf()).build(),
          HttpResponse.BodyHandlers.ofString());
    }

    /** POST with JSON but no CSRF token, to prove it is required. */
    public HttpResponse<String> postJsonWithoutCsrf(String path, String json) throws Exception {
      return post(path, "application/json", json, false);
    }

    public HttpResponse<String> signIn(String username, String password) throws Exception {
      String form =
          "username="
              + URLEncoder.encode(username, StandardCharsets.UTF_8)
              + "&password="
              + URLEncoder.encode(password, StandardCharsets.UTF_8);
      return post("/api/v1/auth/login", "application/x-www-form-urlencoded", form, true);
    }

    public HttpResponse<String> signOut() throws Exception {
      return post("/api/v1/auth/logout", "application/json", "", true);
    }

    private HttpResponse<String> post(String path, String type, String body, boolean csrf)
        throws Exception {
      var b =
          HttpRequest.newBuilder(uri(path))
              .header("Content-Type", type)
              .POST(HttpRequest.BodyPublishers.ofString(body));
      if (csrf) {
        get("/api/v1/auth/csrf");
        b.header("X-XSRF-TOKEN", xsrf());
      }
      return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String xsrf() {
      return cookies.getCookieStore().getCookies().stream()
          .filter(c -> c.getName().equals("XSRF-TOKEN"))
          .map(HttpCookie::getValue)
          .reduce((a, b) -> b)
          .orElseThrow(() -> new IllegalStateException("no XSRF-TOKEN cookie"));
    }

    private URI uri(String path) {
      return URI.create("http://localhost:" + port + path);
    }
  }
}
