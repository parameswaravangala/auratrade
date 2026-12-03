package com.auratrade.overview;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.overview.StrategyHealthRepository.JobRow;
import com.auratrade.overview.StrategyHealthRepository.PaperAccountRow;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.builtin.High52wMomentum;
import com.auratrade.strategy.builtin.MomentumBreakout;
import com.auratrade.strategy.builtin.Pullback20Ema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Synthetic gate results and paper rows only. */
class StrategyHealthServiceTest {

  static final String GATE =
      """
      {"strategy":"momentum-breakout@1.1.0","passed":false,"from":"2019-01-01",
       "oosStart":"2023-01-01","to":"2026-01-01",
       "checks":[{"name":"Trades","passed":true,"value":"300","threshold":">= 100"},
                 {"name":"Expectancy","passed":false,"value":"-10.5","threshold":"> 0"}],
       "outOfSample":{"trades":300,"winRate":0.4123,"expectancy":-10.456,"profitFactor":0.8765,
                      "totalNet":-3000},
       "settingsBeatingNifty":1,"settingCount":4,"defaultMaxDrawdown":-0.2349}
      """;

  static JobRow job(String name, String status, String json, String at) {
    Instant t = Instant.parse(at);
    return new JobRow(UUID.randomUUID(), name, status, t, t, json, null);
  }

  @Test
  void takesTheLatestCompletedRunAndTheLatestAttemptOfEachStrategy() {
    List<Strategy> strategies =
        List.of(new MomentumBreakout(), new Pullback20Ema(), new High52wMomentum());
    List<JobRow> jobs =
        List.of(
            job("Strategy validation · momentum-breakout", "FAILED", null, "2026-01-03T00:00:00Z"),
            job(
                "Strategy validation · momentum-breakout",
                "COMPLETED",
                GATE,
                "2026-01-02T00:00:00Z"),
            job("Strategy validation · pullback-20ema", "CANCELLED", null, "2026-01-01T00:00:00Z"));
    List<String> caveats = new ArrayList<>();

    var rows =
        StrategyHealthService.strategies(
            strategies, jobs, Map.of("pullback-20ema", "PAUSED"), caveats);

    var mb = rows.get(0);
    assertThat(mb.lastAttempt().status()).isEqualTo("FAILED");
    assertThat(mb.validation().ref()).isEqualTo("momentum-breakout@1.1.0");
    assertThat(mb.validation().checksPassed()).isEqualTo(1);
    assertThat(mb.validation().checksTotal()).isEqualTo(2);
    assertThat(mb.validation().oosWinRatePct()).isEqualByComparingTo("41.2");
    assertThat(mb.validation().oosProfitFactor()).isEqualByComparingTo("0.88");
    assertThat(mb.validation().maxDrawdownPct()).isEqualByComparingTo("-23.5");
    assertThat(mb.validation().oosStart()).isEqualTo(LocalDate.parse("2023-01-01"));
    assertThat(mb.lifecycle()).isNull();

    assertThat(rows.get(1).validation()).isNull();
    assertThat(rows.get(1).lastAttempt().status()).isEqualTo("CANCELLED");
    assertThat(rows.get(1).lifecycle()).isEqualTo("PAUSED");
    assertThat(rows.get(2).lastAttempt()).isNull();
    assertThat(caveats).hasSize(2).allMatch(c -> c.endsWith("no completed gate run"));
  }

  @Test
  void comparesAPaperAccountWithNiftyOverTheSameSessions() {
    var account =
        new PaperAccountRow(
            1,
            "synthetic-1",
            "relative-strength-leaders",
            true,
            LocalDate.parse("2026-01-05"),
            new BigDecimal("1000000"),
            LocalDate.parse("2026-01-09"),
            new BigDecimal("1025000"),
            8,
            3,
            2,
            null);
    List<LocalDate> asked = new ArrayList<>();
    List<String> caveats = new ArrayList<>();

    var rows =
        StrategyHealthService.paper(
            List.of(account),
            day -> {
              asked.add(day);
              return Optional.of(
                  day.equals(LocalDate.parse("2026-01-06"))
                      ? new BigDecimal("1000")
                      : new BigDecimal("1010"));
            },
            caveats);

    assertThat(rows.get(0).returnPct()).isEqualByComparingTo("2.50");
    assertThat(rows.get(0).niftyReturnPct()).isEqualByComparingTo("1.00");
    // From the start date's close (the account is flat that session) to the last equity session.
    assertThat(asked).containsExactly(LocalDate.parse("2026-01-06"), LocalDate.parse("2026-01-10"));
    assertThat(caveats).isEmpty();
  }

  @Test
  void anAccountWithoutEquityHasNoReturnAndSaysSo() {
    var account =
        new PaperAccountRow(
            2,
            "empty",
            "x",
            true,
            LocalDate.parse("2026-01-05"),
            new BigDecimal("1000000"),
            null,
            null,
            null,
            0,
            0,
            null);
    List<String> caveats = new ArrayList<>();

    var rows = StrategyHealthService.paper(List.of(account), day -> Optional.empty(), caveats);

    assertThat(rows.get(0).returnPct()).isNull();
    assertThat(caveats).containsExactly("empty: no equity recorded yet");
  }
}
