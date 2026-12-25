package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * A lost network closes nothing: the socket stays open and silent. The feed must notice by itself.
 */
class UpstoxFeedReconnectTest {

  @Test
  @Timeout(20)
  void aSilentConnectionIsReplacedAndAnAnsweringOneIsKept() throws Exception {
    List<Socket> accepted = new CopyOnWriteArrayList<>();
    CountDownLatch second = new CountDownLatch(2);
    try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
      Thread.ofVirtual()
          .start(() -> {
            try {
              while (true) {
                Socket s = server.accept();
                handshake(s);
                accepted.add(s);
                second.countDown();
                if (accepted.size() == 2) Thread.ofVirtual().start(() -> answerPings(s));
              }
            } catch (Exception closed) {
              // the test is over
            }
          });
      var client =
          new UpstoxMarketDataFeedClient(
              "test",
              true,
              Clock.systemUTC(),
              event -> {},
              mock(MarketDataGapRegistry.class),
              new UpstoxMarketDataFeedClient.Timing(
                  Duration.ofMillis(50), Duration.ofMillis(100), Duration.ofMillis(600)),
              () -> URI.create("ws://127.0.0.1:" + server.getLocalPort() + "/"));
      client.start();
      try {
        assertThat(second.await(10, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(2_000); // three times the silence limit, with every ping answered
        assertThat(accepted).hasSize(2);
        assertThat(client.status().connected()).isTrue();
      } finally {
        client.stop();
        for (Socket s : accepted) s.close();
      }
    }
  }

  @Test
  @Timeout(20)
  void theOwnersSwitchDisconnectsAndConnectsAgainWithoutARestart() throws Exception {
    List<Socket> accepted = new CopyOnWriteArrayList<>();
    try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
      Thread.ofVirtual()
          .start(() -> {
            try {
              while (true) {
                Socket s = server.accept();
                handshake(s);
                accepted.add(s);
                Thread.ofVirtual().start(() -> answerPings(s));
              }
            } catch (Exception closed) {
              // the test is over
            }
          });
      var client =
          new UpstoxMarketDataFeedClient(
              "test",
              true,
              Clock.systemUTC(),
              event -> {},
              mock(MarketDataGapRegistry.class),
              new UpstoxMarketDataFeedClient.Timing(
                  Duration.ofMillis(50), Duration.ofMillis(100), Duration.ofMillis(600)),
              () -> URI.create("ws://127.0.0.1:" + server.getLocalPort() + "/"));
      client.switchTo(false);
      client.start();
      assertThat(client.status().state()).isEqualTo("SWITCHED_OFF");
      try {
        client.switchTo(true);
        until(() -> client.status().connected());
        client.switchTo(false);
        assertThat(client.status().state()).isEqualTo("SWITCHED_OFF");
        assertThat(client.status().connected()).isFalse();
        Thread.sleep(1_000); // longer than the reconnect delay and the silence limit
        assertThat(accepted).hasSize(1);
        client.switchTo(true);
        until(() -> client.status().connected());
        assertThat(accepted).hasSize(2);
      } finally {
        client.stop();
        for (Socket s : accepted) s.close();
      }
    }
  }

  private static void until(java.util.function.BooleanSupplier done) throws InterruptedException {
    while (!done.getAsBoolean()) Thread.sleep(20); // the test's own timeout ends it
  }

  private static void handshake(Socket s) throws Exception {
    StringBuilder head = new StringBuilder();
    while (!head.toString().endsWith("\r\n\r\n")) head.append((char) s.getInputStream().read());
    String key =
        head.toString()
            .lines()
            .filter(l -> l.toLowerCase(java.util.Locale.ROOT).startsWith("sec-websocket-key:"))
            .findFirst()
            .orElseThrow()
            .split(":", 2)[1]
            .trim();
    byte[] sha =
        MessageDigest.getInstance("SHA-1")
            .digest(
                (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII));
    String reply =
        "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            + "Sec-WebSocket-Accept: "
            + Base64.getEncoder().encodeToString(sha)
            + "\r\n\r\n";
    s.getOutputStream().write(reply.getBytes(StandardCharsets.US_ASCII));
    s.getOutputStream().flush();
  }

  /** The client's pings are empty masked frames: 0x89 0x80 and four mask bytes. */
  private static void answerPings(Socket s) {
    try {
      InputStream in = s.getInputStream();
      while (in.readNBytes(6).length == 6) {
        s.getOutputStream().write(new byte[] {(byte) 0x8A, 0});
        s.getOutputStream().flush();
      }
    } catch (Exception closed) {
      // the test is over
    }
  }
}
