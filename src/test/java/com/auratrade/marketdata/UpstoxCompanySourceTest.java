package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.platform.externalfetch.ExternalFetchGate;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Against a local server with made-up answers in the provider's documented shape. */
class UpstoxCompanySourceTest {

  private static final String ISIN = "INE000A01011";
  private static final String CONTRACT = "/v2/option/contract?instrument_key=NSE_EQ%7C" + ISIN;
  private static final String CHAIN = "/v2/option/chain?instrument_key=NSE_EQ%7C" + ISIN;

  private final Map<String, String> answers = new ConcurrentHashMap<>();
  private final List<String> asked = new CopyOnWriteArrayList<>();
  private HttpServer server;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          String path = exchange.getRequestURI().toString();
          asked.add(path);
          String data = answers.get(path);
          byte[] body =
              (data == null ? "{}" : "{\"status\":\"success\",\"data\":" + data + "}")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(data == null ? 500 : 200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private UpstoxCompanySource source(boolean fetches) {
    return new UpstoxCompanySource(
        Clock.fixed(Instant.parse("2026-12-24T05:00:00Z"), ZoneOffset.UTC),
        "token",
        "http://127.0.0.1:" + server.getAddress().getPort(),
        new ExternalFetchGate(fetches));
  }

  @Test
  void aPartThatFailsIsNamedAndTheRestIsShown() {
    String base = "/v2/fundamentals/" + ISIN + "/";
    answers.put(
        base + "profile",
        "{\"company_profile\":\"Makes cookers\",\"sector\":\"Goods\","
            + "\"sector_market_cap_inr\":{\"value\":1228.48}}");
    answers.put(
        base + "key-ratios",
        "[{\"name\":\"P/E\",\"company_value\":\"25.89\",\"sector_value\":null}]");
    answers.put(
        base + "income-statement",
        "{\"type\":\"consolidated\",\"income_statement\":[{\"category\":\"revenue\","
            + "\"history\":[{\"value\":1066.42,\"period\":\"Mar 2026\"}]}]}");
    answers.put(base + "balance-sheet", "{\"history\":[]}");
    answers.put(base + "share-holdings", "[]");
    answers.put(base + "corporate-actions", "[]");
    UpstoxCompanySource source = source(true);

    UpstoxCompanySource.Company c = source.company(ISIN);

    assertThat(c.missing()).containsExactly("cash-flow");
    assertThat(c.marketCapCrore()).isEqualByComparingTo("1228.48");
    assertThat(c.ratios()).containsExactly(new UpstoxCompanySource.Ratio("P/E", "25.89", null));
    assertThat(c.income().get(0).points())
        .containsExactly(new UpstoxCompanySource.Point("Mar 2026", new BigDecimal("1066.42")));
    assertThat(c.balance()).isEmpty();
    int calls = asked.size();
    source.company(ISIN);
    assertThat(asked).hasSize(calls); // answers and the failure are both kept
  }

  @Test
  void aShareWithoutOptionsHasNoneAndOnlyRealExpiriesAreAsked() throws IOException {
    answers.put(CONTRACT, "[]");
    assertThat(source(true).options(ISIN, null, 5).expiry()).isNull();

    answers.put(
        CONTRACT,
        "[{\"expiry\":\"2027-01-26\",\"lot_size\":500},{\"expiry\":\"2026-12-29\",\"lot_size\":500},"
            + "{\"expiry\":\"2026-11-24\",\"lot_size\":400}]");
    answers.put(
        CHAIN + "&expiry_date=2026-12-29",
        "[" + strike(110, 30, 10) + "," + strike(90, 10, 20) + "," + strike(100, 20, 60) + "]");
    UpstoxCompanySource source = source(true);
    UpstoxCompanySource.Options o = source.options(ISIN, null, 2);

    assertThat(o.expiries())
        .containsExactly(LocalDate.parse("2026-12-29"), LocalDate.parse("2027-01-26"));
    assertThat(o.lotSize()).isEqualTo(500);
    assertThat(o.callOpenInterest()).isEqualByComparingTo("60"); // of every strike, not the shown
    assertThat(o.putOpenInterest()).isEqualByComparingTo("90");
    assertThat(o.strikes()).extracting(s -> s.strike().intValue()).containsExactly(90, 100);
    assertThat(o.strikes().get(1).call().change()).isEqualByComparingTo("5");
    assertThatThrownBy(() -> source.options(ISIN, LocalDate.parse("2026-11-24"), 2))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void nothingIsAskedWhenFetchesAreOffOrTheIsinIsNotOne() {
    assertThatThrownBy(() -> source(false).company(ISIN))
        .isInstanceOf(ExternalFetchGate.ExternalFetchDisabled.class);
    assertThatThrownBy(() -> source(true).company("../../v2/user"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(asked).isEmpty();
  }

  private static String strike(int strike, int calls, int puts) {
    String side = "{\"market_data\":{\"ltp\":2.5,\"oi\":%d,\"prev_oi\":%d}}";
    return "{\"strike_price\":%d,\"underlying_spot_price\":97,\"call_options\":%s,\"put_options\":%s}"
        .formatted(strike, side.formatted(calls, calls - 5), side.formatted(puts, puts));
  }
}
