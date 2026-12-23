package com.auratrade.intelligence;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Instrument ids for symbols, so a screen that knows only a symbol can ask for its live price. */
@RestController
@ConditionalOnProperty(name = "auratrade.realtime.enabled", havingValue = "true")
class RealtimeSymbolController {
  private static final int MAX = 50;
  private final JdbcClient jdbc;

  RealtimeSymbolController(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record Named(String symbol, long instrumentId) {}

  /** Omega writes "&" and spaces as "_"; the answer repeats the symbol as it was asked. */
  @GetMapping("/api/v1/market/instruments")
  List<Named> instruments(@RequestParam List<String> symbols) {
    if (symbols.isEmpty() || symbols.size() > MAX) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ask for 1 to 50 symbols");
    }
    return jdbc.sql(
            """
            select distinct on (w.symbol) w.symbol, i.id
            from unnest(cast(:symbols as text[])) w(symbol)
            join instrument_live i
              on translate(i.trading_symbol, '& ', '__') = translate(w.symbol, '& ', '__')
            where i.exchange = 'NSE' and i.identity_scope = 'LIVE_MASTER'
              and (i.segment = 'INDEX'
                or i.segment = 'EQ' and i.series in ('EQ', 'BE', 'SM', 'ST', 'BZ'))
            order by w.symbol, i.last_seen_on desc, i.id desc
            """)
        .param("symbols", symbols.toArray(String[]::new))
        .query((rs, n) -> new Named(rs.getString(1), rs.getLong(2)))
        .list();
  }
}
