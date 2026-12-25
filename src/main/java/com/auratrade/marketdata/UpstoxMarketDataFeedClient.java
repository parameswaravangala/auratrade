package com.auratrade.marketdata;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * Upstox Market Data Feed V3 adapter. It owns connection lifecycle and provider protocol only;
 * downstream consumers receive provider-neutral LiveMarketTick values.
 *
 * <p>Subscriptions are supplied as provider instrument key -> AuraTrade instrument id. The adapter
 * intentionally does not query the database or perform persistence in WebSocket callbacks.
 */
@Component
public final class UpstoxMarketDataFeedClient implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(UpstoxMarketDataFeedClient.class);
  private static final String AUTHORIZE =
      "https://api.upstox.com/v3/feed/market-data-feed/authorize";
  private static final int MAX_FULL_SUBSCRIPTIONS = 2_000;

  /**
   * Without a frame or a pong for {@code deadAfter} a connection is dead, however open it looks.
   */
  record Timing(Duration reconnectDelay, Duration pingEvery, Duration deadAfter) {}

  private static final Timing TIMING =
      new Timing(Duration.ofSeconds(3), Duration.ofSeconds(15), Duration.ofSeconds(45));

  private final String accessToken;
  private final boolean enabled;
  private final Clock clock;
  private final ApplicationEventPublisher events;
  private final MarketDataGapRegistry gaps;
  private final HttpClient http;
  private final RestClient rest;
  private final ScheduledExecutorService reconnect =
      Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "upstox-feed-reconnect");
        t.setDaemon(true);
        return t;
      });
  private final AtomicBoolean running = new AtomicBoolean();
  private final AtomicBoolean checking = new AtomicBoolean();
  private volatile boolean started;

  /**
   * The owner's switch ({@link LivePriceSwitch}). It can only stop what {@link #enabled} allows.
   */
  private volatile boolean switchedOn = true;

  private final AtomicBoolean connecting = new AtomicBoolean();
  private final AtomicLong receivedTicks = new AtomicLong();
  private final long[] tickBucketSeconds = new long[60];
  private final long[] tickBucketCounts = new long[60];
  private volatile Instant lastConnectedAt;
  private volatile Instant lastDisconnectedAt;
  private volatile Instant lastTickAt;
  private volatile Instant lastFrameAt;
  private volatile Instant lastReconnectAt;
  private volatile Instant lastHeardAt;
  private volatile String lastError;
  private final AtomicReference<WebSocket> socket = new AtomicReference<>();
  private final Map<String, Long> subscriptions = new ConcurrentHashMap<>();
  private volatile Set<String> sentSubscriptions = Set.of();

  private final Timing timing;
  private final Supplier<URI> address;

  @Autowired
  public UpstoxMarketDataFeedClient(
      @Value("${UPSTOX_ACCESS_TOKEN:}") String accessToken,
      @Value("${auratrade.marketdata.upstox.stream.enabled:false}") boolean enabled,
      Clock clock,
      ApplicationEventPublisher events,
      MarketDataGapRegistry gaps) {
    this(accessToken, enabled, clock, events, gaps, TIMING, null);
  }

  /** {@code address} replaces the provider's authorisation, for a local server in tests. */
  UpstoxMarketDataFeedClient(
      String accessToken,
      boolean enabled,
      Clock clock,
      ApplicationEventPublisher events,
      MarketDataGapRegistry gaps,
      Timing timing,
      Supplier<URI> address) {
    java.util.Arrays.fill(tickBucketSeconds, -1L);
    this.accessToken = accessToken == null ? "" : accessToken.trim();
    this.enabled = enabled;
    this.clock = clock;
    this.events = events;
    this.gaps = gaps;
    this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    this.timing = timing;
    this.address = address == null ? this::authorize : address;
    JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(http);
    requests.setReadTimeout(Duration.ofSeconds(15)); // a dead network must not hold the reconnect
    this.rest = RestClient.builder().requestFactory(requests).build();
  }

  /** Immutable, secret-free operational snapshot for the read-only feed monitor. */
  public FeedStatus status() {
    WebSocket current = socket.get();
    boolean connected = current != null && !current.isOutputClosed();
    String state;
    if (!enabled) state = "DISABLED";
    else if (accessToken.isBlank()) state = "MISCONFIGURED";
    else if (!switchedOn) state = "SWITCHED_OFF";
    else if (connected && subscriptions.isEmpty()) state = "CONNECTED_UNSUBSCRIBED";
    else if (connected && lastTickAt == null) state = "CONNECTED_IDLE";
    else if (connected
        && lastTickAt != null
        && Duration.between(lastTickAt, clock.instant()).compareTo(Duration.ofSeconds(30)) <= 0) {
      state = "STREAMING";
    } else if (connected) state = "CONNECTED_STALE";
    else if (connecting.get()) state = "CONNECTING";
    else if (running.get() && lastReconnectAt != null) state = "RECONNECTING";
    else if (lastError != null) state = "ERROR";
    else state = "DISCONNECTED";
    TickRate rate = tickRate();
    return new FeedStatus(
        enabled,
        !accessToken.isBlank(),
        running.get(),
        connecting.get(),
        connected,
        state,
        subscriptions.size(),
        receivedTicks.get(),
        rate.ticksLastMinute(),
        rate.averagePerSecond(),
        lastConnectedAt,
        lastDisconnectedAt,
        lastFrameAt,
        lastTickAt,
        lastReconnectAt,
        lastError,
        clock.instant());
  }

  public record FeedStatus(
      boolean enabled,
      boolean configured,
      boolean running,
      boolean connecting,
      boolean connected,
      String state,
      int activeSubscriptions,
      long receivedTicks,
      long ticksLastMinute,
      double averageTicksPerSecond,
      Instant lastConnectedAt,
      Instant lastDisconnectedAt,
      Instant lastFrameAt,
      Instant lastTickAt,
      Instant lastReconnectAt,
      String lastError,
      Instant observedAt) {}

  /** Returns the provider key currently mapped to an AuraTrade instrument. */
  public String providerKey(long instrumentId) {
    return subscriptions.entrySet().stream()
        .filter(entry -> entry.getValue() == instrumentId)
        .map(Map.Entry::getKey)
        .findFirst()
        .orElse(null);
  }

  /** The provider keys wanted now. */
  Set<String> desiredKeys() {
    return Set.copyOf(subscriptions.keySet());
  }

  /** Atomically replaces the desired subscription set. Keys are Upstox instrument keys. */
  public synchronized void replaceSubscriptions(Map<String, Long> instrumentIdsByProviderKey) {
    if (instrumentIdsByProviderKey.size() > MAX_FULL_SUBSCRIPTIONS) {
      throw new IllegalArgumentException(
          "Upstox FULL mode supports at most " + MAX_FULL_SUBSCRIPTIONS + " keys per connection");
    }
    subscriptions.clear();
    instrumentIdsByProviderKey.forEach((key, id) -> {
      if (key == null || key.isBlank() || id == null || id <= 0) {
        throw new IllegalArgumentException(
            "Subscription key and positive instrument id are required");
      }
      subscriptions.put(key, id);
    });
    gaps.markAll(subscriptions.values());
    WebSocket ws = socket.get();
    if (ws != null && !ws.isOutputClosed()) {
      sendSubscriptionDelta(ws);
    }
  }

  /**
   * Connects or disconnects while the server runs. Off means off: the socket is closed, nothing
   * reconnects, and prices keep the time of their last tick. Subscriptions are remembered.
   */
  public synchronized void switchTo(boolean on) {
    if (switchedOn == on) return;
    switchedOn = on;
    if (on) {
      if (started) start();
      return;
    }
    if (!running.getAndSet(false)) return;
    log.info("Upstox live feed turned off by the owner");
    WebSocket ws = socket.getAndSet(null);
    if (ws != null) {
      ws.sendClose(WebSocket.NORMAL_CLOSURE, "Turned off")
          .whenComplete((done, error) -> ws.abort());
      lastDisconnectedAt = clock.instant();
    }
    sentSubscriptions = Set.of();
    lastReconnectAt = null;
    lastError = null;
  }

  @Override
  public synchronized void start() {
    started = true;
    if (!enabled) {
      log.info("Upstox live feed is disabled (auratrade.marketdata.upstox.stream.enabled=false)");
      return;
    }
    if (accessToken.isBlank()) {
      log.warn(
          "Upstox live feed enabled but UPSTOX_ACCESS_TOKEN is not configured; feed remains stopped");
      return;
    }
    if (!switchedOn) {
      log.info("Upstox live feed is turned off by the owner");
      return;
    }
    if (running.compareAndSet(false, true)) {
      if (checking.compareAndSet(false, true)) {
        reconnect.scheduleWithFixedDelay(
            this::checkConnection,
            timing.pingEvery().toMillis(),
            timing.pingEvery().toMillis(),
            TimeUnit.MILLISECONDS);
      }
      reconnect.execute(this::connect); // authorisation can take seconds
    }
  }

  /**
   * A lost network leaves the socket open with no close and no error, and prices silently stop. A
   * ping is answered at any hour, so silence means a dead connection and never just a quiet market.
   */
  private void checkConnection() {
    WebSocket ws = socket.get();
    if (!running.get() || ws == null) return;
    Instant heard = lastHeardAt;
    if (heard == null
        || Duration.between(heard, clock.instant()).compareTo(timing.deadAfter()) <= 0) {
      if (!ws.isOutputClosed()) {
        ws.sendPing(ByteBuffer.allocate(0)).exceptionally(error -> null);
      }
      return;
    }
    if (!socket.compareAndSet(ws, null)) return; // the listener already handled it
    log.warn("Upstox feed silent since {}; reconnecting", heard);
    ws.abort();
    sentSubscriptions = Set.of();
    gaps.markAll(subscriptions.values());
    lastDisconnectedAt = clock.instant();
    lastError = "No answer from the feed; reconnecting";
    connecting.set(false);
    scheduleReconnect();
  }

  private void connect() {
    WebSocket current = socket.get();
    if (current != null && !current.isOutputClosed()) return;
    if (!running.get() || !connecting.compareAndSet(false, true)) return;
    sentSubscriptions = Set.of();
    try {
      URI uri = address.get();
      http.newWebSocketBuilder()
          .connectTimeout(Duration.ofSeconds(15))
          .buildAsync(uri, new FeedListener())
          .whenComplete((ws, error) -> {
            connecting.set(false);
            if (error != null) {
              lastError = safeError(error);
              log.warn("Upstox WebSocket connection failed: {}", error.toString());
              scheduleReconnect();
            } else if (!running.get()) {
              ws.abort(); // turned off while connecting
            } else {
              socket.set(ws);
              lastError = null;
              lastConnectedAt = clock.instant();
              log.info("Upstox Market Data Feed V3 connected");
            }
          });
    } catch (RuntimeException error) {
      connecting.set(false);
      lastError = safeError(error);
      log.warn("Unable to authorize Upstox market feed: {}", error.toString());
      scheduleReconnect();
    }
  }

  private URI authorize() {
    JsonNode response =
        rest.get()
            .uri(AUTHORIZE)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
            .header(HttpHeaders.ACCEPT, "application/json")
            .retrieve()
            .body(JsonNode.class);
    JsonNode uri = response == null ? null : response.path("data").path("authorized_redirect_uri");
    if (uri == null || !uri.isTextual() || !uri.asText().startsWith("wss://")) {
      throw new IllegalStateException(
          "Upstox authorization response did not contain a wss redirect URI");
    }
    return URI.create(uri.asText());
  }

  private synchronized void sendSubscriptionDelta(WebSocket ws) {
    Set<String> desired = Set.copyOf(subscriptions.keySet());
    List<String> removed = sentSubscriptions.stream().filter(k -> !desired.contains(k)).toList();
    List<String> added = desired.stream().filter(k -> !sentSubscriptions.contains(k)).toList();
    if (!removed.isEmpty()) sendRequest(ws, "unsub", removed);
    if (!added.isEmpty()) sendRequest(ws, "sub", added);
    sentSubscriptions = desired;
  }

  private static void sendRequest(WebSocket ws, String method, List<String> keys) {
    String json =
        "{\"guid\":\""
            + UUID.randomUUID()
            + "\",\"method\":\""
            + method
            + "\",\"data\":{\"mode\":\"full\",\"instrumentKeys\":["
            + keys.stream()
                .map(k -> "\"" + escapeJson(k) + "\"")
                .collect(java.util.stream.Collectors.joining(","))
            + "]}}";
    ws.sendBinary(ByteBuffer.wrap(json.getBytes(StandardCharsets.UTF_8)), true);
  }

  private static String escapeJson(String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private void scheduleReconnect() {
    if (running.get()) {
      lastReconnectAt = clock.instant();
      reconnect.schedule(this::connect, timing.reconnectDelay().toMillis(), TimeUnit.MILLISECONDS);
    }
  }

  @Override
  public void stop() {
    running.set(false);
    WebSocket ws = socket.getAndSet(null);
    if (ws != null) ws.sendClose(WebSocket.NORMAL_CLOSURE, "AuraTrade shutdown");
    sentSubscriptions = Set.of();
    reconnect.shutdownNow();
  }

  @Override
  public boolean isRunning() {
    return running.get();
  }

  @Override
  public boolean isAutoStartup() {
    return true;
  }

  @Override
  public int getPhase() {
    return Integer.MAX_VALUE;
  }

  @Override
  public void stop(Runnable callback) {
    stop();
    callback.run();
  }

  private final class FeedListener implements WebSocket.Listener {
    private final ByteArrayOutputStream fragments = new ByteArrayOutputStream();

    @Override
    public void onOpen(WebSocket webSocket) {
      if (!running.get()) {
        webSocket.abort();
        return;
      }
      lastHeardAt = clock.instant();
      socket.set(webSocket);
      connecting.set(false);
      lastConnectedAt = clock.instant();
      lastError = null;
      webSocket.request(1);
      sendSubscriptionDelta(webSocket);
      // Reconcile the current session after every process start or reconnect before relying on
      // newly streamed candles; the V3 intraday endpoint supplies authoritative 1m bars.
      gaps.markAll(subscriptions.values());
      log.info("Upstox feed socket opened; desired subscriptions={}", subscriptions.size());
    }

    @Override
    public CompletionStage<?> onPong(WebSocket webSocket, ByteBuffer message) {
      if (socket.get() == webSocket) lastHeardAt = clock.instant();
      webSocket.request(1);
      return null;
    }

    @Override
    public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
      if (!running.get()) return null; // turned off: no later price is taken
      if (socket.get() == webSocket) lastHeardAt = clock.instant();
      byte[] bytes = new byte[data.remaining()];
      data.get(bytes);
      synchronized (fragments) {
        fragments.writeBytes(bytes);
        if (last) {
          byte[] message = fragments.toByteArray();
          fragments.reset();
          try {
            lastFrameAt = clock.instant();
            decode(message);
          } catch (RuntimeException error) {
            log.warn("Discarding malformed Upstox protobuf frame: {}", error.toString());
          }
        }
      }
      webSocket.request(1);
      return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
      if (!socket.compareAndSet(webSocket, null)) {
        return CompletableFuture.completedFuture(null); // an abandoned connection
      }
      sentSubscriptions = Set.of();
      connecting.set(false);
      if (running.get()) {
        gaps.markAll(subscriptions.values());
        lastDisconnectedAt = clock.instant();
        lastError = "WebSocket closed (" + statusCode + "); close details omitted";
        log.warn("Upstox feed closed: status={}, reason={}", statusCode, reason);
        scheduleReconnect();
      }
      return CompletableFuture.completedFuture(null);
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
      if (!socket.compareAndSet(webSocket, null)) return; // an abandoned connection
      sentSubscriptions = Set.of();
      connecting.set(false);
      gaps.markAll(subscriptions.values());
      lastDisconnectedAt = clock.instant();
      lastError = safeError(error);
      log.warn("Upstox feed socket error: {}", error.toString());
      scheduleReconnect();
    }
  }

  private void decode(byte[] payload) {
    ProtoReader root = new ProtoReader(payload);
    long frameTime = clock.instant().toEpochMilli();
    while (root.hasRemaining()) {
      int tag = root.readVarint32();
      int field = tag >>> 3;
      int wire = tag & 7;
      if (field == 2 && wire == 2) {
        decodeFeedEntry(root.readBytes(), frameTime);
      } else {
        root.skip(wire);
      }
    }
  }

  private void decodeFeedEntry(byte[] entry, long frameTime) {
    ProtoReader map = new ProtoReader(entry);
    String providerKey = null;
    byte[] feed = null;
    while (map.hasRemaining()) {
      int tag = map.readVarint32();
      if ((tag >>> 3) == 1 && (tag & 7) == 2) {
        providerKey = new String(map.readBytes(), StandardCharsets.UTF_8);
      } else if ((tag >>> 3) == 2 && (tag & 7) == 2) {
        feed = map.readBytes();
      } else {
        map.skip(tag & 7);
      }
    }
    if (providerKey == null || feed == null) return;
    Long instrumentId = subscriptions.get(providerKey);
    if (instrumentId == null) return;
    TickFields fields = decodeFeed(feed);
    if (fields.price <= 0 || !Double.isFinite(fields.price)) return;
    Instant eventTime = Instant.ofEpochMilli(fields.timestamp > 0 ? fields.timestamp : frameTime);
    events.publishEvent(
        new LiveMarketTick(
            instrumentId,
            providerKey,
            eventTime,
            fields.timestamp > 0 ? eventTime : null,
            clock.instant(),
            fields.price,
            fields.cumulativeVolume));
    if (fields.previousClose > 0 && Double.isFinite(fields.previousClose)) {
      events.publishEvent(new PreviousClose(instrumentId, fields.previousClose));
    }
    receivedTicks.incrementAndGet();
    Instant receivedAt = clock.instant();
    lastTickAt = receivedAt;
    recordTick(receivedAt);
  }

  private TickFields decodeFeed(byte[] bytes) {
    ProtoReader feed = new ProtoReader(bytes);
    byte[] ltpc = null;
    long cumulativeVolume = -1;
    while (feed.hasRemaining()) {
      int tag = feed.readVarint32();
      int field = tag >>> 3;
      int wire = tag & 7;
      if ((field == 1 || field == 2) && wire == 2) {
        byte[] value = feed.readBytes();
        if (field == 1) ltpc = value;
        else {
          ProtoReader full = new ProtoReader(value);
          while (full.hasRemaining()) {
            int fullTag = full.readVarint32();
            int fullField = fullTag >>> 3;
            int fullWire = fullTag & 7;
            if ((fullField == 1 || fullField == 2) && fullWire == 2) {
              byte[] market = full.readBytes();
              if (fullField == 1) {
                ProtoReader marketFeed = new ProtoReader(market);
                while (marketFeed.hasRemaining()) {
                  int marketTag = marketFeed.readVarint32();
                  if ((marketTag >>> 3) == 1 && (marketTag & 7) == 2) ltpc = marketFeed.readBytes();
                  else if ((marketTag >>> 3) == 6 && (marketTag & 7) == 0) {
                    cumulativeVolume = marketFeed.readVarint64();
                  } else {
                    marketFeed.skip(marketTag & 7);
                  }
                }
              } else {
                ProtoReader indexFeed = new ProtoReader(market);
                while (indexFeed.hasRemaining()) {
                  int indexTag = indexFeed.readVarint32();
                  if ((indexTag >>> 3) == 1 && (indexTag & 7) == 2) ltpc = indexFeed.readBytes();
                  else indexFeed.skip(indexTag & 7);
                }
              }
            } else full.skip(fullWire);
          }
        }
      } else feed.skip(wire);
    }
    if (ltpc == null) return new TickFields(0, 0, null, 0);
    ProtoReader quote = new ProtoReader(ltpc);
    double price = 0;
    long timestamp = 0;
    double previousClose = 0;
    while (quote.hasRemaining()) {
      int tag = quote.readVarint32();
      int field = tag >>> 3;
      int wire = tag & 7;
      if (field == 1 && wire == 1) price = Double.longBitsToDouble(quote.readFixed64());
      else if (field == 2 && wire == 0) timestamp = quote.readVarint64();
      else if (field == 4 && wire == 1) {
        previousClose = Double.longBitsToDouble(quote.readFixed64());
      } else quote.skip(wire);
    }
    return new TickFields(
        price, timestamp, cumulativeVolume < 0 ? null : cumulativeVolume, previousClose);
  }

  private synchronized void recordTick(Instant at) {
    long second = at.getEpochSecond();
    int slot = Math.floorMod(second, tickBucketSeconds.length);
    if (tickBucketSeconds[slot] != second) {
      tickBucketSeconds[slot] = second;
      tickBucketCounts[slot] = 0;
    }
    tickBucketCounts[slot]++;
  }

  private synchronized TickRate tickRate() {
    long now = clock.instant().getEpochSecond();
    long count = 0;
    for (int i = 0; i < tickBucketSeconds.length; i++) {
      if (tickBucketSeconds[i] >= now - 59 && tickBucketSeconds[i] <= now) {
        count += tickBucketCounts[i];
      }
    }
    return new TickRate(count, count / 60.0);
  }

  private record TickRate(long ticksLastMinute, double averagePerSecond) {}

  private static String safeError(Throwable error) {
    if (error == null) return "Unknown connection error";
    return error.getClass().getSimpleName() + " (details omitted)";
  }

  private record TickFields(
      double price, long timestamp, Long cumulativeVolume, double previousClose) {}

  /** Minimal protobuf wire reader; unknown fields are skipped to remain forward compatible. */
  private static final class ProtoReader {
    private final byte[] bytes;
    private int position;

    ProtoReader(byte[] bytes) {
      this.bytes = bytes;
    }

    boolean hasRemaining() {
      return position < bytes.length;
    }

    int readVarint32() {
      return (int) readVarint64();
    }

    long readVarint64() {
      long value = 0;
      for (int shift = 0; shift < 64; shift += 7) {
        if (position >= bytes.length) {
          throw new IllegalArgumentException("Truncated protobuf varint");
        }
        int b = bytes[position++] & 0xff;
        value |= (long) (b & 0x7f) << shift;
        if ((b & 0x80) == 0) return value;
      }
      throw new IllegalArgumentException("Invalid protobuf varint");
    }

    long readFixed64() {
      if (position + 8 > bytes.length) {
        throw new IllegalArgumentException("Truncated protobuf fixed64");
      }
      long value = 0;
      for (int i = 0; i < 8; i++) value |= (long) (bytes[position++] & 0xff) << (8 * i);
      return value;
    }

    byte[] readBytes() {
      int length = readVarint32();
      if (length < 0 || position + length > bytes.length) {
        throw new IllegalArgumentException("Invalid protobuf length");
      }
      byte[] value = java.util.Arrays.copyOfRange(bytes, position, position + length);
      position += length;
      return value;
    }

    void skip(int wire) {
      switch (wire) {
        case 0 -> readVarint64();
        case 1 -> {
          if (position + 8 > bytes.length) {
            throw new IllegalArgumentException("Truncated fixed64");
          }
          position += 8;
        }
        case 2 -> {
          int length = readVarint32();
          if (length < 0 || position + length > bytes.length) {
            throw new IllegalArgumentException("Invalid length");
          }
          position += length;
        }
        case 5 -> {
          if (position + 4 > bytes.length) {
            throw new IllegalArgumentException("Truncated fixed32");
          }
          position += 4;
        }
        default -> throw new IllegalArgumentException("Unsupported protobuf wire type " + wire);
      }
    }
  }
}
