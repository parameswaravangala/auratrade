package com.auratrade.paperbroker;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Paper trading tables (V9). Plain JDBC. */
public class PaperRepository {

  public record Account(
      long id,
      String name,
      String screen,
      BigDecimal initialCapital,
      BigDecimal cash,
      int maxPositions,
      BigDecimal riskPerTrade,
      BigDecimal maxPosition,
      BigDecimal atrMultiple,
      int maxHoldSessions,
      boolean regimeFilter,
      int slippageBps,
      String goLiveCriteria,
      LocalDate startedOn,
      boolean active,
      String status) {

    /** Only an ACTIVE account proposes new entries (ADR 0079). */
    public boolean acceptsEntries() {
      return "ACTIVE".equals(status);
    }
  }

  public record Order(
      long id,
      long accountId,
      long instrumentId,
      String symbol,
      String side,
      long quantity,
      String reason,
      LocalDate signalDate,
      LocalDate fillDate,
      BigDecimal stopPrice,
      BigDecimal score,
      String detail,
      String status,
      Instant decidedAt,
      String decidedBy,
      BigDecimal fillPrice,
      BigDecimal fillCosts,
      String statusNote,
      BigDecimal referencePrice,
      Long approvedQuantity,
      BigDecimal limitPrice,
      Instant decideBy,
      boolean sessionLimit,
      Instant filledAt,
      String fillBasis) {

    /** Shares to trade if approved: the approved quantity, or the proposed one. */
    public long quantityToTrade() {
      return approvedQuantity == null ? quantity : approvedQuantity;
    }
  }

  public record Position(
      long accountId,
      long instrumentId,
      String symbol,
      long quantity,
      BigDecimal entryPrice,
      LocalDate entryDate,
      BigDecimal entryCosts,
      BigDecimal stopPrice,
      int sessionsHeld) {}

  public record Trade(
      long id,
      String symbol,
      long quantity,
      LocalDate entryDate,
      BigDecimal entryPrice,
      LocalDate exitDate,
      BigDecimal exitPrice,
      String exitReason,
      int sessionsHeld,
      BigDecimal costs,
      BigDecimal netPnl) {}

  public record EquityPoint(LocalDate date, BigDecimal cash, BigDecimal equity, int positions) {}

  private final JdbcClient jdbc;

  private final String scopeIdentity;

  public PaperRepository(JdbcClient jdbc) {
    this(jdbc, PaperTestScope.OFF);
  }

  /** OM-27: the marker is checked against this scope's identity (null when the scope is off). */
  public PaperRepository(JdbcClient jdbc, PaperTestScope scope) {
    this.jdbc = jdbc;
    this.scopeIdentity = scope.identity().orElse(null);
  }

  /**
   * OM-27: the marker is in force when a grant (V87) exists and no revocation (V88) is newer than
   * the latest grant. A revocation is also the abort of the paper-test scope.
   */
  /**
   * OM-27: the provider key a share is traded under now, or empty when it has none, is not in the
   * live master, or its latest key is blank. The row lock ({@code for share}) holds until the
   * caller's transaction ends, so a mapping change cannot land between this check and a fill.
   */
  public Optional<String> currentProviderKey(long instrumentId, String provider) {
    if (!isLive(instrumentId)) {
      return Optional.empty();
    }
    List<String> keys =
        jdbc.sql(
                """
                select provider_key from instrument_provider_key
                where instrument_id = :i and provider = :p
                order by last_seen_on desc, provider_key
                for share
                """)
            .param("i", instrumentId)
            .param("p", provider)
            .query(String.class)
            .list();
    if (keys.isEmpty() || keys.get(0) == null || keys.get(0).isBlank()) {
      return Optional.empty();
    }
    return Optional.of(keys.get(0));
  }

  /** OM-27: the share has a current, non-blank provider key for this provider. */
  public boolean hasProviderMapping(long instrumentId, String provider) {
    return currentProviderKey(instrumentId, provider).isPresent();
  }

  public boolean paperTestEligible(long accountId) {
    if (scopeIdentity == null) {
      return false;
    }
    return jdbc.sql(
            """
            SELECT EXISTS (
              SELECT 1 FROM paper_test_eligibility g
               WHERE g.account_id = :id AND g.purpose = 'PAPER_TEST'
                 AND g.scope_identity = :scope
                 AND NOT EXISTS (
                   SELECT 1 FROM paper_test_eligibility_revocation r
                    WHERE r.account_id = g.account_id AND r.revoked_at >= g.granted_at))
            """)
        .param("id", accountId)
        .param("scope", scopeIdentity)
        .query(Boolean.class)
        .single();
  }

  /** OM-27: a grant for any scope is still in force (not revoked), for admission and revocation. */
  public boolean paperTestGrantInForceAnyScope(long accountId) {
    return jdbc.sql(
            """
            SELECT EXISTS (
              SELECT 1 FROM paper_test_eligibility g
               WHERE g.account_id = :id AND g.purpose = 'PAPER_TEST'
                 AND NOT EXISTS (
                   SELECT 1 FROM paper_test_eligibility_revocation r
                    WHERE r.account_id = g.account_id AND r.revoked_at >= g.granted_at))
            """)
        .param("id", accountId)
        .query(Boolean.class)
        .single();
  }

  /** OM-27: the owner grants the dedicated paper-test marker (append-only, V87). */
  public void grantPaperTest(long accountId, String by, String note) {
    if (scopeIdentity == null) {
      throw new IllegalStateException(
          "no paper-test scope is configured; nothing to bind the grant to");
    }
    jdbc.sql(
            "INSERT INTO paper_test_eligibility (account_id, purpose, granted_by, note, scope_identity) VALUES (:id, 'PAPER_TEST', :by, :note, :scope)")
        .param("id", accountId)
        .param("by", by)
        .param("note", note)
        .param("scope", scopeIdentity)
        .update();
  }

  /** OM-27: whether the marker was ever revoked for this account (a revoked scope is terminal). */
  public boolean paperTestRevoked(long accountId) {
    return jdbc.sql(
            "SELECT EXISTS (SELECT 1 FROM paper_test_eligibility_revocation WHERE account_id = :id)")
        .param("id", accountId)
        .query(Boolean.class)
        .single();
  }

  /** OM-27: orders still awaiting a decision or a fill, plus open positions (grant admission). */
  public long unsettledWork(long accountId) {
    return jdbc.sql(
            """
            SELECT (SELECT count(*) FROM paper_order
                     WHERE account_id = :id AND status IN ('PROPOSED', 'APPROVED'))
                 + (SELECT count(*) FROM paper_position WHERE account_id = :id)
            """)
        .param("id", accountId)
        .query(Long.class)
        .single();
  }

  /** OM-27: the owner revokes the marker, which also aborts the scope for this account (V88). */
  public void revokePaperTest(long accountId, String by, String note) {
    jdbc.sql(
            "INSERT INTO paper_test_eligibility_revocation (account_id, revoked_by, note) VALUES (:id, :by, :note)")
        .param("id", accountId)
        .param("by", by)
        .param("note", note)
        .update();
  }

  // ---- accounts

  long insertAccount(Account a, Instant now) {
    return jdbc.sql(
            """
            insert into paper_account (name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at)
            values (:name, :screen, :capital, :capital, :maxPositions, :risk, :maxPosition, :atr,
                :hold, :regime, :slip, :criteria, :started, :now)
            returning id
            """)
        .param("name", a.name())
        .param("screen", a.screen())
        .param("capital", a.initialCapital())
        .param("maxPositions", a.maxPositions())
        .param("risk", a.riskPerTrade())
        .param("maxPosition", a.maxPosition())
        .param("atr", a.atrMultiple())
        .param("hold", a.maxHoldSessions())
        .param("regime", a.regimeFilter())
        .param("slip", a.slippageBps())
        .param("criteria", a.goLiveCriteria())
        .param("started", a.startedOn())
        .param("now", Timestamp.from(now))
        .query(Long.class)
        .single();
  }

  private static final String ACCOUNT_COLUMNS =
      "id, name, screen, initial_capital, cash, max_positions, risk_per_trade, max_position,"
          + " atr_multiple, max_hold_sessions, regime_filter, slippage_bps, go_live_criteria,"
          + " started_on, active, status";

  private static Account account(ResultSet rs, int n) throws SQLException {
    return new Account(
        rs.getLong(1),
        rs.getString(2),
        rs.getString(3),
        rs.getBigDecimal(4),
        rs.getBigDecimal(5),
        rs.getInt(6),
        rs.getBigDecimal(7),
        rs.getBigDecimal(8),
        rs.getBigDecimal(9),
        rs.getInt(10),
        rs.getBoolean(11),
        rs.getInt(12),
        rs.getString(13),
        rs.getObject(14, LocalDate.class),
        rs.getBoolean(15),
        rs.getString(16));
  }

  public Optional<Account> account(long id) {
    return jdbc.sql("select " + ACCOUNT_COLUMNS + " from paper_account where id = :id")
        .param("id", id)
        .query(PaperRepository::account)
        .optional();
  }

  public List<Account> accounts() {
    return jdbc.sql("select " + ACCOUNT_COLUMNS + " from paper_account order by id")
        .query(PaperRepository::account)
        .list();
  }

  void updateCash(long accountId, BigDecimal cash) {
    jdbc.sql("update paper_account set cash = :cash where id = :id")
        .param("cash", cash)
        .param("id", accountId)
        .update();
  }

  // ---- orders

  long insertOrder(
      long accountId,
      long instrumentId,
      String symbol,
      String side,
      long quantity,
      String reason,
      LocalDate signalDate,
      LocalDate fillDate,
      BigDecimal stop,
      BigDecimal score,
      String detail,
      BigDecimal referencePrice,
      Instant now) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
                signal_date, fill_date, stop_price, score, detail, status, created_at,
                reference_price)
            values (:account, :instrument, :symbol, :side, :qty, :reason, :signal, :fill, :stop,
                :score, :detail, 'PROPOSED', :now, :reference)
            returning id
            """)
        .param("account", accountId)
        .param("instrument", instrumentId)
        .param("symbol", symbol)
        .param("side", side)
        .param("qty", quantity)
        .param("reason", reason)
        .param("signal", signalDate)
        .param("fill", fillDate)
        .param("stop", stop)
        .param("score", score)
        .param("detail", detail)
        .param("reference", referencePrice)
        .param("now", Timestamp.from(now))
        .query(Long.class)
        .single();
  }

  /** Stores immutable point-in-time evidence for a proposed paper BUY. */
  void insertSignalSnapshot(
      long orderId,
      long accountId,
      long instrumentId,
      LocalDate signalDate,
      LocalDate fillDate,
      com.auratrade.backtest.SignalFeatures f,
      Instant capturedAt) {
    jdbc.sql(
            """
            insert into paper_signal_snapshot
                (paper_order_id, account_id, instrument_id, signal_date, fill_date,
                 captured_at, schema_version, payload)
            values (:orderId, :account, :instrument, :signalDate, :fillDate,
                    :capturedAt, :version,
              jsonb_build_object(
                'signalScore', cast(:score as numeric), 'return20', cast(:return20 as numeric), 'return60', cast(:return60 as numeric),
                'rsi14', cast(:rsi14 as numeric), 'volumeRatio20', cast(:volumeRatio20 as numeric), 'atrPct14', cast(:atrPct14 as numeric),
                'distanceFrom52wHigh', cast(:distanceFrom52wHigh as numeric), 'priceVsSma20', cast(:priceVsSma20 as numeric),
                'priceVsSma50', cast(:priceVsSma50 as numeric), 'benchmarkReturn20', cast(:benchmarkReturn20 as numeric),
                'relativeStrength20', cast(:relativeStrength20 as numeric), 'marketRegime', cast(:marketRegime as text)))
            """)
        .param("orderId", orderId)
        .param("account", accountId)
        .param("instrument", instrumentId)
        .param("signalDate", signalDate)
        .param("fillDate", fillDate)
        .param("capturedAt", Timestamp.from(capturedAt))
        .param("version", f.version())
        .param("score", f.signalScore())
        .param("return20", f.return20())
        .param("return60", f.return60())
        .param("rsi14", f.rsi14())
        .param("volumeRatio20", f.volumeRatio20())
        .param("atrPct14", f.atrPct14())
        .param("distanceFrom52wHigh", f.distanceFrom52wHigh())
        .param("priceVsSma20", f.priceVsSma20())
        .param("priceVsSma50", f.priceVsSma50())
        .param("benchmarkReturn20", f.benchmarkReturn20())
        .param("relativeStrength20", f.relativeStrength20())
        .param("marketRegime", f.marketRegime())
        .update();
  }

  /** Links the immutable entry snapshot to the closed round-trip. */
  private void linkSignalSnapshot(
      long accountId, long instrumentId, LocalDate entryDate, long tradeId, Instant linkedAt) {
    jdbc.sql(
            """
            update paper_signal_snapshot
               set paper_trade_id = :tradeId, linked_at = :linkedAt
             where paper_order_id = (
               select paper_order_id from paper_signal_snapshot
                where account_id = :account and instrument_id = :instrument
                  and fill_date = :entryDate
                order by paper_order_id desc limit 1)
            """)
        .param("tradeId", tradeId)
        .param("linkedAt", Timestamp.from(linkedAt))
        .param("account", accountId)
        .param("instrument", instrumentId)
        .param("entryDate", entryDate)
        .update();
  }

  private static final String ORDER_COLUMNS =
      "id, account_id, instrument_id, symbol, side, quantity, reason, signal_date, fill_date,"
          + " stop_price, score, detail, status, decided_at, decided_by, fill_price, fill_costs,"
          + " status_note, reference_price, approved_quantity, limit_price,"
          + " session_limit, filled_at, fill_basis";

  private static Order order(ResultSet rs, int n) throws SQLException {
    Timestamp decided = rs.getTimestamp(14);
    Timestamp filled = rs.getTimestamp("filled_at");
    return new Order(
        rs.getLong(1),
        rs.getLong(2),
        rs.getLong(3),
        rs.getString(4),
        rs.getString(5),
        rs.getLong(6),
        rs.getString(7),
        rs.getObject(8, LocalDate.class),
        rs.getObject(9, LocalDate.class),
        rs.getBigDecimal(10),
        rs.getBigDecimal(11),
        rs.getString(12),
        rs.getString(13),
        decided == null ? null : decided.toInstant(),
        rs.getString(15),
        rs.getBigDecimal(16),
        rs.getBigDecimal(17),
        rs.getString(18),
        rs.getBigDecimal(19),
        rs.getObject(20, Long.class),
        rs.getBigDecimal(21),
        decideBy(rs.getObject(9, LocalDate.class)),
        rs.getBoolean("session_limit"),
        filled == null ? null : filled.toInstant(),
        rs.getString("fill_basis"));
  }

  /** Decisions are accepted until 09:15 IST on the fill date (ADR 0024). */
  static final java.time.LocalTime DECISION_DEADLINE = java.time.LocalTime.of(9, 15);

  static Instant decideBy(LocalDate fillDate) {
    return fillDate
        .atTime(DECISION_DEADLINE)
        .atZone(com.auratrade.platform.time.MarketZones.IST)
        .toInstant();
  }

  public Optional<Order> order(long id) {
    return jdbc.sql("select " + ORDER_COLUMNS + " from paper_order where id = :id")
        .param("id", id)
        .query(PaperRepository::order)
        .optional();
  }

  /** Orders of an account, newest first, optionally filtered by status. */
  public List<Order> orders(long accountId, String status, int limit) {
    return jdbc.sql(
            "select "
                + ORDER_COLUMNS
                + " from paper_order where account_id = :account"
                + " and (cast(:status as text) is null or status = cast(:status as text))"
                + " order by id desc limit :limit")
        .param("account", accountId)
        .param("status", status)
        .param("limit", limit)
        .query(PaperRepository::order)
        .list();
  }

  public List<Order> activityOrders(long accountId, LocalDate fillDate) {
    return jdbc.sql(
            "select "
                + ORDER_COLUMNS
                + " from paper_order where account_id = :account and (fill_date = :fill"
                + " or (status = 'APPROVED' and exists (select 1 from paper_strategy_authorization p"
                + " where p.entry_order_id = paper_order.id and :fill between p.first_session and p.last_session)))"
                + " order by id")
        .param("account", accountId)
        .param("fill", fillDate)
        .query(PaperRepository::order)
        .list();
  }

  public List<Order> linkedActivityOrders(long accountId, LocalDate session, List<Long> orderIds) {
    if (orderIds.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            "select "
                + ORDER_COLUMNS
                + " from paper_order"
                + " where account_id = :account and id in (:ids) and fill_date <= :session"
                + " order by id")
        .param("account", accountId)
        .param("session", session)
        .param("ids", orderIds)
        .query(PaperRepository::order)
        .list();
  }

  /** Automatic processing (expiry, fills, exits) only acts on live-master instruments. */
  boolean isLive(long instrumentId) {
    return jdbc.sql("select exists (select 1 from instrument_live where id = :id)")
        .param("id", instrumentId)
        .query(Boolean.class)
        .single();
  }

  List<Order> ordersToFill(long accountId, LocalDate fillDate, String status) {
    return jdbc.sql(
            "select "
                + ORDER_COLUMNS
                + " from paper_order where account_id = :account and status = :status"
                + " and (fill_date = :fill or (status = 'APPROVED' and exists"
                + " (select 1 from paper_strategy_authorization plan"
                + " where plan.entry_order_id = paper_order.id and plan.last_session <= :fill)))"
                + " order by side desc, id")
        .param("account", accountId)
        .param("fill", fillDate)
        .param("status", status)
        .query(PaperRepository::order)
        .list();
  }

  record SessionOrder(
      long id,
      long instrumentId,
      String providerKey,
      boolean buy,
      BigDecimal limit,
      Instant approvedAt,
      int slippageBps,
      boolean strategyManaged,
      BigDecimal buyTrigger,
      long accountId,
      String decidedBy) {}

  List<SessionOrder> sessionOrders(LocalDate date, String provider) {
    return jdbc.sql(
            """
            select o.id, o.instrument_id, k.provider_key, o.side,
                   case when plan.entry_order_id is not null
                        then (evaluation.trade_plan #>> '{entry,maxPrice}')::numeric
                        when o.session_limit then o.limit_price end as live_limit,
                   o.decided_at, coalesce(settings.slippage_bps, a.slippage_bps),
                   plan.entry_order_id is not null,
                   case when evaluation.trade_plan #>> '{entry,type}' = 'BUY_STOP'
                        then (evaluation.trade_plan #>> '{entry,trigger}')::numeric end,
                   o.account_id, o.decided_by
            from paper_order o
            join paper_account a on a.id = o.account_id
            left join paper_strategy_authorization plan on plan.entry_order_id = o.id
            left join strategy_evaluation evaluation on evaluation.run_id = plan.run_id
              and evaluation.instrument_id = plan.instrument_id
            join lateral (
              select provider_key from instrument_provider_key
              where instrument_id = o.instrument_id and provider = :provider
                and exists (select 1 from instrument_live il where il.id = o.instrument_id)
              order by last_seen_on desc, provider_key limit 1
            ) k on true
            left join lateral (
              select slippage_bps from paper_account_settings
              where account_id = a.id and effective_from <= :date
              order by version desc limit 1
            ) settings on true
            where o.status = 'APPROVED' and o.decided_at is not null
              and ((plan.entry_order_id is null and o.fill_date = :date)
                or :date between plan.first_session and plan.last_session)
              and a.active and a.reset_hold is null and (a.status = 'ACTIVE' or (a.status = 'CLOSING' and o.side = 'SELL'))
            order by o.side desc, o.id
            """)
        .param("date", date)
        .param("provider", provider)
        .query((rs, row) ->
            new SessionOrder(
                rs.getLong(1),
                rs.getLong(2),
                rs.getString(3),
                "BUY".equals(rs.getString(4)),
                rs.getBigDecimal(5),
                rs.getTimestamp(6).toInstant(),
                rs.getInt(7),
                rs.getBoolean(8),
                rs.getBigDecimal(9),
                rs.getLong(10),
                rs.getString(11)))
        .list();
  }

  void recordStrategyEntry(long id, LocalDate date, BigDecimal stop) {
    jdbc.sql("update paper_order set fill_date = :date, stop_price = :stop where id = :id")
        .param("date", date)
        .param("stop", stop)
        .param("id", id)
        .update();
  }

  void armSessionLimit(long id) {
    jdbc.sql("update paper_order set session_limit = true where id = :id").param("id", id).update();
  }

  void recordLiveFill(long id, Instant filledAt, Instant observedAt, String basis) {
    jdbc.sql(
            """
            update paper_order set filled_at = :filled, fill_observed_at = :observed,
                                   fill_basis = :basis where id = :id
            """)
        .param("filled", Timestamp.from(filledAt))
        .param("observed", Timestamp.from(observedAt))
        .param("basis", basis)
        .param("id", id)
        .update();
  }

  /** Changes status only if the order is still in {@code expected}; returns whether it did. */
  boolean decide(long id, String expected, String status, Instant at, String by, String note) {
    return decide(id, expected, status, at, by, note, null, null);
  }

  /** As above, also recording an approved quantity and a limit price (either may be null). */
  boolean decide(
      long id,
      String expected,
      String status,
      Instant at,
      String by,
      String note,
      Long approvedQuantity,
      BigDecimal limitPrice) {
    return jdbc.sql(
                """
                update paper_order set status = :status, decided_at = :at, decided_by = :by,
                    status_note = :note, approved_quantity = :qty, limit_price = :limit
                where id = :id and status = :expected
                """)
            .param("qty", approvedQuantity)
            .param("limit", limitPrice)
            .param("status", status)
            .param("at", at == null ? null : Timestamp.from(at))
            .param("by", by)
            .param("note", note)
            .param("id", id)
            .param("expected", expected)
            .update()
        == 1;
  }

  void markFilled(long id, BigDecimal price, BigDecimal costs) {
    jdbc.sql(
            "update paper_order set status = 'FILLED', fill_price = :price, fill_costs = :costs"
                + " where id = :id")
        .param("price", price)
        .param("costs", costs)
        .param("id", id)
        .update();
  }

  void markUnfilled(long id, String note) {
    jdbc.sql("update paper_order set status = 'UNFILLED', status_note = :note where id = :id")
        .param("note", note)
        .param("id", id)
        .update();
  }

  boolean hasOpenOrder(long accountId, long instrumentId, LocalDate fillDate) {
    return jdbc.sql(
                """
                select count(*) from paper_order
                where account_id = :account and instrument_id = :instrument
                  and status in ('PROPOSED', 'APPROVED')
                  and (fill_date = :fill or (status = 'APPROVED' and exists (
                    select 1 from paper_strategy_authorization p
                    where p.entry_order_id = paper_order.id and :fill between p.first_session and p.last_session
                  )))
                """)
            .param("account", accountId)
            .param("instrument", instrumentId)
            .param("fill", fillDate)
            .query(Long.class)
            .single()
        > 0;
  }

  // ---- positions, trades, equity

  /**
   * An open position or live order on an instrument outside the live master (PR 248 review). The
   * paper job does not manage such exposure: it gets no protective exit and no approved sell. This
   * is read-only, for the alert in {@link PaperTradingService}.
   */
  public record HistoricalExposure(
      String kind, long accountId, long instrumentId, String symbol, Long orderId) {}

  public List<HistoricalExposure> historicalExposure(long accountId) {
    return jdbc.sql(
            """
            select 'POSITION' as kind, p.account_id, p.instrument_id, p.symbol,
                   p.strategy_entry_order_id as order_id
            from paper_position p
            where p.account_id = :account
              and not exists (select 1 from instrument_live il where il.id = p.instrument_id)
            union all
            select 'ORDER', o.account_id, o.instrument_id, o.symbol, o.id
            from paper_order o
            where o.account_id = :account and o.status in ('PROPOSED', 'APPROVED')
              and not exists (select 1 from instrument_live il where il.id = o.instrument_id)
            order by kind, instrument_id, order_id
            """)
        .param("account", accountId)
        .query((rs, row) ->
            new HistoricalExposure(
                rs.getString(1),
                rs.getLong(2),
                rs.getLong(3),
                rs.getString(4),
                rs.getObject(5) == null ? null : rs.getLong(5)))
        .list();
  }

  public List<Position> positions(long accountId) {
    return jdbc.sql(
            """
            select account_id, instrument_id, symbol, quantity, entry_price, entry_date,
                   entry_costs, stop_price, sessions_held
            from paper_position where account_id = :account order by symbol
            """)
        .param("account", accountId)
        .query((rs, n) ->
            new Position(
                rs.getLong(1),
                rs.getLong(2),
                rs.getString(3),
                rs.getLong(4),
                rs.getBigDecimal(5),
                rs.getObject(6, LocalDate.class),
                rs.getBigDecimal(7),
                rs.getBigDecimal(8),
                rs.getInt(9)))
        .list();
  }

  void insertPosition(Position p) {
    jdbc.sql(
            """
            insert into paper_position (account_id, instrument_id, symbol, quantity, entry_price,
                entry_date, entry_costs, stop_price, sessions_held)
            values (:account, :instrument, :symbol, :qty, :price, :date, :costs, :stop, 0)
            """)
        .param("account", p.accountId())
        .param("instrument", p.instrumentId())
        .param("symbol", p.symbol())
        .param("qty", p.quantity())
        .param("price", p.entryPrice())
        .param("date", p.entryDate())
        .param("costs", p.entryCosts())
        .param("stop", p.stopPrice())
        .update();
  }

  void setSessionsHeld(long accountId, long instrumentId, int sessions) {
    jdbc.sql(
            "update paper_position set sessions_held = :s where account_id = :a and instrument_id = :i")
        .param("s", sessions)
        .param("a", accountId)
        .param("i", instrumentId)
        .update();
  }

  void reducePosition(long accountId, long instrumentId, long quantity, BigDecimal remainingCosts) {
    jdbc.sql(
            """
            update paper_position set quantity = :qty, entry_costs = :costs
            where account_id = :account and instrument_id = :instrument
            """)
        .param("qty", quantity)
        .param("costs", remainingCosts)
        .param("account", accountId)
        .param("instrument", instrumentId)
        .update();
  }

  void raisePositionStop(long accountId, long instrumentId, BigDecimal stop) {
    jdbc.sql(
            """
            update paper_position set stop_price = :stop
            where account_id = :account and instrument_id = :instrument and stop_price < :stop
            """)
        .param("stop", stop)
        .param("account", accountId)
        .param("instrument", instrumentId)
        .update();
  }

  void deletePosition(long accountId, long instrumentId) {
    jdbc.sql("delete from paper_position where account_id = :a and instrument_id = :i")
        .param("a", accountId)
        .param("i", instrumentId)
        .update();
  }

  long insertTrade(long accountId, long instrumentId, Trade t, Instant linkedAt) {
    return insertTrade(accountId, instrumentId, t, linkedAt, true);
  }

  long insertTrade(
      long accountId, long instrumentId, Trade t, Instant linkedAt, boolean linkSnapshot) {
    Long tradeId =
        jdbc.sql(
                """
                insert into paper_trade (account_id, instrument_id, symbol, quantity, entry_date,
                    entry_price, exit_date, exit_price, exit_reason, sessions_held, costs, net_pnl)
                values (:account, :instrument, :symbol, :qty, :entryDate, :entryPrice, :exitDate,
                    :exitPrice, :reason, :sessions, :costs, :pnl)
                returning id
                """)
            .param("account", accountId)
            .param("instrument", instrumentId)
            .param("symbol", t.symbol())
            .param("qty", t.quantity())
            .param("entryDate", t.entryDate())
            .param("entryPrice", t.entryPrice())
            .param("exitDate", t.exitDate())
            .param("exitPrice", t.exitPrice())
            .param("reason", t.exitReason())
            .param("sessions", t.sessionsHeld())
            .param("costs", t.costs())
            .param("pnl", t.netPnl())
            .query(Long.class)
            .single();
    if (linkSnapshot) {
      linkSignalSnapshot(accountId, instrumentId, t.entryDate(), tradeId, linkedAt);
    }
    return tradeId;
  }

  /** Immutable entry-time signal evidence for an account, newest first. */
  public record SignalSnapshot(
      long orderId,
      long instrumentId,
      LocalDate signalDate,
      LocalDate fillDate,
      Instant capturedAt,
      String schemaVersion,
      String payload,
      Long tradeId,
      Instant linkedAt) {}

  public List<SignalSnapshot> signalSnapshots(long accountId) {
    return jdbc.sql(
            """
            select paper_order_id, instrument_id, signal_date, fill_date, captured_at,
                   schema_version, payload::text, paper_trade_id, linked_at
              from paper_signal_snapshot
             where account_id = :account
             order by signal_date desc, paper_order_id desc
            """)
        .param("account", accountId)
        .query((rs, n) -> {
          Timestamp captured = rs.getTimestamp(5);
          Timestamp linked = rs.getTimestamp(9);
          return new SignalSnapshot(
              rs.getLong(1),
              rs.getLong(2),
              rs.getObject(3, LocalDate.class),
              rs.getObject(4, LocalDate.class),
              captured == null ? null : captured.toInstant(),
              rs.getString(6),
              rs.getString(7),
              rs.getObject(8, Long.class),
              linked == null ? null : linked.toInstant());
        })
        .list();
  }

  record PositionPlan(
      long instrumentId,
      BigDecimal entryReference,
      BigDecimal entryLimit,
      Instant entryFilledAt,
      BigDecimal exitReference,
      BigDecimal exitLimit,
      String exitStatus,
      BigDecimal strategyTarget) {}

  List<PositionPlan> positionPlans(long accountId) {
    return jdbc.sql(
            """
            select p.instrument_id,
                   coalesce((e.trade_plan #>> '{entry,trigger}')::numeric, buy.reference_price),
                   coalesce((e.trade_plan #>> '{entry,maxPrice}')::numeric, buy.limit_price),
                   buy.filled_at, sell.reference_price, sell.limit_price, sell.status, target.price
            from paper_position p
            left join paper_strategy_authorization plan on plan.entry_order_id = p.strategy_entry_order_id
            left join strategy_evaluation e on e.run_id = plan.run_id and e.instrument_id = plan.instrument_id
            left join paper_strategy_next_target target on target.entry_order_id = p.strategy_entry_order_id
            left join lateral (
              select reference_price, limit_price, filled_at
              from paper_order
              where account_id = p.account_id and instrument_id = p.instrument_id
                and side = 'BUY' and status = 'FILLED' and fill_date = p.entry_date
              order by id desc limit 1
            ) buy on true
            left join lateral (
              select reference_price, limit_price, status
              from paper_order
              where account_id = p.account_id and instrument_id = p.instrument_id
                and side = 'SELL' and status in ('PROPOSED', 'APPROVED') and fill_date >= p.entry_date
              order by fill_date, id limit 1
            ) sell on true
            where p.account_id = :account
            """)
        .param("account", accountId)
        .query((rs, row) -> {
          Timestamp fill = rs.getTimestamp(4);
          return new PositionPlan(
              rs.getLong(1),
              rs.getBigDecimal(2),
              rs.getBigDecimal(3),
              fill == null ? null : fill.toInstant(),
              rs.getBigDecimal(5),
              rs.getBigDecimal(6),
              rs.getString(7),
              rs.getBigDecimal(8));
        })
        .list();
  }

  record ClosedTradeEvidence(
      long tradeId,
      BigDecimal entryReference,
      BigDecimal entryLimit,
      BigDecimal entryStop,
      BigDecimal entryCosts,
      Instant entryFilledAt,
      BigDecimal exitReference,
      BigDecimal exitLimit,
      BigDecimal exitCosts,
      Instant exitFilledAt,
      LocalDate lastCloseSession,
      BigDecimal lastClose) {}

  List<ClosedTradeEvidence> closedTradeEvidence(long accountId, String source) {
    return jdbc.sql(
            """
            select t.id, coalesce((e.trade_plan #>> '{entry,trigger}')::numeric, bought.reference_price),
                   coalesce((e.trade_plan #>> '{entry,maxPrice}')::numeric, bought.limit_price),
                   coalesce((e.trade_plan ->> 'stop')::numeric, bought.stop_price),
                   case when managed.paper_trade_id is null then bought.fill_costs
                     else t.costs - managed_sell.fill_costs end,
                   coalesce(managed_buy.filled_at, bought.filled_at),
                   coalesce(managed.condition_price, sold.reference_price),
                   coalesce(managed_sell.limit_price, sold.limit_price),
                   coalesce(managed_sell.fill_costs, sold.fill_costs),
                   coalesce(managed_sell.filled_at, sold.filled_at),
                   (prior.ts at time zone 'Asia/Kolkata')::date, prior.close
            from paper_trade t
            left join paper_strategy_exit managed on managed.paper_trade_id = t.id
            left join paper_strategy_authorization plan on plan.entry_order_id = managed.entry_order_id
            left join strategy_evaluation e on e.run_id = plan.run_id and e.instrument_id = plan.instrument_id
            left join paper_order managed_buy on managed_buy.id = managed.entry_order_id
            left join paper_order managed_sell on managed_sell.id = managed.exit_order_id
            left join lateral (
              select c.reference_price, c.limit_price, c.stop_price, c.fill_costs, c.filled_at
              from (
                select o.reference_price, o.limit_price, o.stop_price, o.fill_costs, o.filled_at,
                       (s.paper_trade_id is not null) linked,
                       count(*) over (partition by (s.paper_trade_id is not null)) matches
                from paper_order o
                left join paper_signal_snapshot s on s.paper_order_id = o.id and s.paper_trade_id = t.id
                where o.account_id = t.account_id and o.instrument_id = t.instrument_id
                  and o.side = 'BUY' and o.status = 'FILLED' and o.fill_date = t.entry_date
                  and (s.paper_trade_id is not null or o.fill_price = t.entry_price)
              ) c where c.matches = 1
              order by c.linked desc limit 1
            ) bought on true
            left join lateral (
              select candidate.reference_price, candidate.limit_price, candidate.fill_costs,
                     candidate.filled_at
              from (
                select o.reference_price, o.limit_price, o.fill_costs, o.filled_at, count(*) over () n
                from paper_order o
                where o.account_id = t.account_id and o.instrument_id = t.instrument_id
                  and o.side = 'SELL' and o.status = 'FILLED' and o.fill_date = t.exit_date
                  and o.fill_price = t.exit_price and o.reason = t.exit_reason
              ) candidate where candidate.n = 1
            ) sold on true
            left join lateral (
              select c.ts, c.close from candle c
              where c.instrument_id = t.instrument_id and c.bar_interval = 'DAY' and c.source = :source
                and c.ts < (cast(t.exit_date as timestamp) at time zone 'Asia/Kolkata')
              order by c.ts desc limit 1
            ) prior on true
            where t.account_id = :account
            """)
        .param("account", accountId)
        .param("source", source)
        .query((rs, row) -> {
          Timestamp entry = rs.getTimestamp(6);
          Timestamp exit = rs.getTimestamp(10);
          return new ClosedTradeEvidence(
              rs.getLong(1),
              rs.getBigDecimal(2),
              rs.getBigDecimal(3),
              rs.getBigDecimal(4),
              rs.getBigDecimal(5),
              entry == null ? null : entry.toInstant(),
              rs.getBigDecimal(7),
              rs.getBigDecimal(8),
              rs.getBigDecimal(9),
              exit == null ? null : exit.toInstant(),
              rs.getObject(11, LocalDate.class),
              rs.getBigDecimal(12));
        })
        .list();
  }

  Optional<BigDecimal> equityAt(long accountId, LocalDate session) {
    return jdbc.sql(
            "select equity from paper_equity where account_id = :account and session_date = :session")
        .param("account", accountId)
        .param("session", session)
        .query(BigDecimal.class)
        .optional();
  }

  public List<Trade> trades(long accountId) {
    return jdbc.sql(
            """
            select id, symbol, quantity, entry_date, entry_price, exit_date, exit_price,
                   exit_reason, sessions_held, costs, net_pnl
            from paper_trade where account_id = :account order by exit_date desc, id desc
            """)
        .param("account", accountId)
        .query((rs, n) ->
            new Trade(
                rs.getLong(1),
                rs.getString(2),
                rs.getLong(3),
                rs.getObject(4, LocalDate.class),
                rs.getBigDecimal(5),
                rs.getObject(6, LocalDate.class),
                rs.getBigDecimal(7),
                rs.getString(8),
                rs.getInt(9),
                rs.getBigDecimal(10),
                rs.getBigDecimal(11)))
        .list();
  }

  void upsertEquity(long accountId, EquityPoint p) {
    jdbc.sql(
            """
            insert into paper_equity (account_id, session_date, cash, equity, positions)
            values (:account, :date, :cash, :equity, :positions)
            on conflict (account_id, session_date) do update set
              cash = excluded.cash, equity = excluded.equity, positions = excluded.positions
            """)
        .param("account", accountId)
        .param("date", p.date())
        .param("cash", p.cash())
        .param("equity", p.equity())
        .param("positions", p.positions())
        .update();
  }

  public List<EquityPoint> equity(long accountId) {
    return jdbc.sql(
            """
            select session_date, cash, equity, positions from paper_equity
            where account_id = :account order by session_date
            """)
        .param("account", accountId)
        .query((rs, n) ->
            new EquityPoint(
                rs.getObject(1, LocalDate.class),
                rs.getBigDecimal(2),
                rs.getBigDecimal(3),
                rs.getInt(4)))
        .list();
  }

  Optional<LocalDate> lastProcessed(long accountId) {
    return jdbc.sql("select max(session_date) from paper_equity where account_id = :account")
        .param("account", accountId)
        .query(LocalDate.class)
        .optional();
  }

  // ---- reviews (ADR 0024 amendment: possible corporate actions)

  public record Review(
      long id,
      long accountId,
      long instrumentId,
      String symbol,
      String kind,
      LocalDate sessionDate,
      BigDecimal previousClose,
      BigDecimal openPrice,
      BigDecimal gap,
      String nearestRatio,
      String detail,
      String status,
      String resolution,
      BigDecimal factor,
      Instant resolvedAt,
      String resolvedBy,
      String resolutionNote,
      Instant createdAt) {}

  private static final String REVIEW_COLUMNS =
      "id, account_id, instrument_id, symbol, kind, session_date, previous_close, open_price, gap,"
          + " nearest_ratio, detail, status, resolution, factor, resolved_at, resolved_by,"
          + " resolution_note, created_at";

  private static Review review(ResultSet rs, int n) throws SQLException {
    Timestamp resolved = rs.getTimestamp(15);
    return new Review(
        rs.getLong(1),
        rs.getLong(2),
        rs.getLong(3),
        rs.getString(4),
        rs.getString(5),
        rs.getObject(6, LocalDate.class),
        rs.getBigDecimal(7),
        rs.getBigDecimal(8),
        rs.getBigDecimal(9),
        rs.getString(10),
        rs.getString(11),
        rs.getString(12),
        rs.getString(13),
        rs.getBigDecimal(14),
        resolved == null ? null : resolved.toInstant(),
        rs.getString(16),
        rs.getString(17),
        rs.getTimestamp(18).toInstant());
  }

  long insertReview(
      long accountId,
      long instrumentId,
      String symbol,
      LocalDate session,
      BigDecimal previousClose,
      BigDecimal open,
      BigDecimal gap,
      String nearestRatio,
      String detail,
      Instant now) {
    return jdbc.sql(
            """
            insert into paper_review (account_id, instrument_id, symbol, kind, session_date,
                previous_close, open_price, gap, nearest_ratio, detail, status, created_at)
            values (:account, :instrument, :symbol, 'POSSIBLE_CORPORATE_ACTION', :session,
                :prev, :open, :gap, :ratio, :detail, 'OPEN', :now)
            returning id
            """)
        .param("account", accountId)
        .param("instrument", instrumentId)
        .param("symbol", symbol)
        .param("session", session)
        .param("prev", previousClose)
        .param("open", open)
        .param("gap", gap)
        .param("ratio", nearestRatio)
        .param("detail", detail)
        .param("now", Timestamp.from(now))
        .query(Long.class)
        .single();
  }

  public Optional<Review> review(long id) {
    return jdbc.sql("select " + REVIEW_COLUMNS + " from paper_review where id = :id")
        .param("id", id)
        .query(PaperRepository::review)
        .optional();
  }

  /** The open review of a position, if any. */
  Optional<Review> openReview(long accountId, long instrumentId) {
    return jdbc.sql(
            "select "
                + REVIEW_COLUMNS
                + " from paper_review where account_id = :a and instrument_id = :i"
                + " and status = 'OPEN'")
        .param("a", accountId)
        .param("i", instrumentId)
        .query(PaperRepository::review)
        .optional();
  }

  /** Reviews of an account, newest first, optionally filtered by status. */
  public List<Review> reviews(long accountId, String status) {
    return jdbc.sql(
            "select "
                + REVIEW_COLUMNS
                + " from paper_review where account_id = :account"
                + " and (cast(:status as text) is null or status = cast(:status as text))"
                + " order by id desc")
        .param("account", accountId)
        .param("status", status)
        .query(PaperRepository::review)
        .list();
  }

  /** Resolves an OPEN review; returns whether it was still open. */
  boolean resolveReview(
      long id, String resolution, BigDecimal factor, Instant at, String by, String note) {
    return jdbc.sql(
                """
                update paper_review set status = 'RESOLVED', resolution = :resolution,
                    factor = :factor, resolved_at = :at, resolved_by = :by, resolution_note = :note
                where id = :id and status = 'OPEN'
                """)
            .param("resolution", resolution)
            .param("factor", factor)
            .param("at", Timestamp.from(at))
            .param("by", by)
            .param("note", note)
            .param("id", id)
            .update()
        == 1;
  }

  /** Rewrites a held position after a split or bonus: new quantity, entry and stop. */
  void adjustPosition(
      long accountId, long instrumentId, long quantity, BigDecimal entry, BigDecimal stop) {
    jdbc.sql(
            """
            update paper_position set quantity = :q, entry_price = :e, stop_price = :s
            where account_id = :a and instrument_id = :i
            """)
        .param("q", quantity)
        .param("e", entry)
        .param("s", stop)
        .param("a", accountId)
        .param("i", instrumentId)
        .update();
  }

  // ---- lifecycle (ADR 0079 slice 4)

  /** One transition of an account's status. */
  public record StatusEvent(
      long id,
      long accountId,
      String fromStatus,
      String toStatus,
      String changedBy,
      Instant changedAt,
      String note) {}

  /** Refused because a reset operation holds the account (ADR 0090); maps to 409. */
  public static final class AccountHeldException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    AccountHeldException(long accountId) {
      super(
          "Account "
              + accountId
              + " is held by a reset operation. Resume or release it in Operations Center first.");
    }
  }

  /** Accounts held by a reset operation (ADR 0090): nothing is processed, decided or filled. */
  public java.util.Set<Long> heldAccounts() {
    return new java.util.HashSet<>(
        jdbc.sql("select id from paper_account where reset_hold is not null")
            .query(Long.class)
            .list());
  }

  /** When the account was last reset, if ever (ADR 0090). */
  public Optional<Instant> lastResetAt(long accountId) {
    return jdbc.sql(
            "select last_reset_at from paper_account where id = :id and last_reset_at is not null")
        .param("id", accountId)
        .query((rs, n) -> rs.getTimestamp(1).toInstant())
        .optional();
  }

  /**
   * The status, locked for the rest of the transaction. Every paper write starts here, so this is
   * where a held account is refused.
   *
   * @throws AccountHeldException while a reset operation holds the account
   */
  Optional<String> lockStatus(long accountId) {
    Optional<String> status = lockStatusEvenIfHeld(accountId);
    if (status.isPresent() && heldAccounts().contains(accountId)) {
      throw new AccountHeldException(accountId);
    }
    return status;
  }

  /** For the reset itself, and for actions that only stop things (revoking a paper-test marker). */
  Optional<String> lockStatusEvenIfHeld(long accountId) {
    return jdbc.sql("select status from paper_account where id = :id for update")
        .param("id", accountId)
        .query(String.class)
        .optional();
  }

  void setStatus(long accountId, String from, String to, String by, String note, Instant at) {
    jdbc.sql("update paper_account set status = :to where id = :id and status = :from")
        .param("id", accountId)
        .param("from", from)
        .param("to", to)
        .update();
    jdbc.sql(
            """
            insert into paper_account_event (account_id, from_status, to_status, changed_by,
                changed_at, note)
            values (:id, :from, :to, :by, :at, :note)
            """)
        .param("id", accountId)
        .param("from", from)
        .param("to", to)
        .param("by", by)
        .param("at", Timestamp.from(at))
        .param("note", note)
        .update();
  }

  /** Newest first. */
  public List<StatusEvent> statusEvents(long accountId) {
    return jdbc.sql(
            """
            select id, account_id, from_status, to_status, changed_by, changed_at, note
            from paper_account_event where account_id = :id order by changed_at desc, id desc
            """)
        .param("id", accountId)
        .query((rs, n) ->
            new StatusEvent(
                rs.getLong(1),
                rs.getLong(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getTimestamp(6).toInstant(),
                rs.getString(7)))
        .list();
  }

  /** Unfilled BUY orders (proposed or approved) expire with the note; returns how many. */
  int withdrawOpenBuys(long accountId, String note) {
    return jdbc.sql(
            """
            update paper_order set status = 'EXPIRED', status_note = :note
            where account_id = :id and side = 'BUY' and status in ('PROPOSED', 'APPROVED')
            """)
        .param("id", accountId)
        .param("note", note)
        .update();
  }

  /** Orders not yet filled, expired or decided against. */
  int openOrders(long accountId) {
    return jdbc.sql(
            """
            select count(*) from paper_order
            where account_id = :id and status in ('PROPOSED', 'APPROVED')
            """)
        .param("id", accountId)
        .query(Integer.class)
        .single();
  }

  // ---- settings versions (ADR 0079 slice 5)

  private static final String SETTINGS_COLUMNS =
      "account_id, version, screen, max_positions, risk_per_trade, max_position, atr_multiple,"
          + " max_hold_sessions, regime_filter, slippage_bps, effective_from, reason, created_by,"
          + " created_at";

  private static AccountSettings.Version settingsVersion(ResultSet rs, int n) throws SQLException {
    return new AccountSettings.Version(
        rs.getLong(1),
        rs.getInt(2),
        new AccountSettings(
            rs.getString(3),
            rs.getInt(4),
            rs.getBigDecimal(5),
            rs.getBigDecimal(6),
            rs.getBigDecimal(7),
            rs.getInt(8),
            rs.getBoolean(9),
            rs.getInt(10)),
        rs.getObject(11, LocalDate.class),
        rs.getString(12),
        rs.getString(13),
        rs.getTimestamp(14).toInstant());
  }

  /** Oldest first. */
  public List<AccountSettings.Version> settingsVersions(long accountId) {
    return jdbc.sql(
            "select "
                + SETTINGS_COLUMNS
                + " from paper_account_settings where account_id = :id"
                + " order by version")
        .param("id", accountId)
        .query(PaperRepository::settingsVersion)
        .list();
  }

  /** The latest version effective on {@code session}. */
  public Optional<AccountSettings.Version> settingsFor(long accountId, LocalDate session) {
    return jdbc.sql(
            "select "
                + SETTINGS_COLUMNS
                + " from paper_account_settings where account_id = :id"
                + " and effective_from <= :d order by version desc limit 1")
        .param("id", accountId)
        .param("d", session)
        .query(PaperRepository::settingsVersion)
        .optional();
  }

  /** Stores the next version and makes it the account's current settings; returns its number. */
  int insertSettingsVersion(
      long accountId,
      AccountSettings s,
      LocalDate effectiveFrom,
      String reason,
      String by,
      Instant at) {
    int version =
        jdbc.sql(
                "select coalesce(max(version), 0) + 1 from paper_account_settings"
                    + " where account_id = :id")
            .param("id", accountId)
            .query(Integer.class)
            .single();
    jdbc.sql(
            """
            insert into paper_account_settings (account_id, version, screen, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, effective_from, reason, created_by, created_at)
            values (:id, :v, :screen, :maxPositions, :risk, :maxPosition, :atr, :hold, :regime,
                :slip, :from, :reason, :by, :at)
            """)
        .param("id", accountId)
        .param("v", version)
        .param("screen", s.screen())
        .param("maxPositions", s.maxPositions())
        .param("risk", s.riskPerTrade())
        .param("maxPosition", s.maxPosition())
        .param("atr", s.atrMultiple())
        .param("hold", s.maxHoldSessions())
        .param("regime", s.regimeFilter())
        .param("slip", s.slippageBps())
        .param("from", effectiveFrom)
        .param("reason", reason)
        .param("by", by)
        .param("at", Timestamp.from(at))
        .update();
    jdbc.sql(
            """
            update paper_account set screen = :screen, max_positions = :maxPositions,
                risk_per_trade = :risk, max_position = :maxPosition, atr_multiple = :atr,
                max_hold_sessions = :hold, regime_filter = :regime, slippage_bps = :slip,
                settings_version = :v
            where id = :id
            """)
        .param("id", accountId)
        .param("v", version)
        .param("screen", s.screen())
        .param("maxPositions", s.maxPositions())
        .param("risk", s.riskPerTrade())
        .param("maxPosition", s.maxPosition())
        .param("atr", s.atrMultiple())
        .param("hold", s.maxHoldSessions())
        .param("regime", s.regimeFilter())
        .param("slip", s.slippageBps())
        .update();
    return version;
  }

  /** The holding limit each position was bought under, where recorded. */
  java.util.Map<Long, Integer> positionHoldLimits(long accountId) {
    java.util.Map<Long, Integer> out = new java.util.HashMap<>();
    jdbc.sql(
            "select instrument_id, max_hold_sessions from paper_position where account_id = :id"
                + " and max_hold_sessions is not null")
        .param("id", accountId)
        .query(rs -> {
          out.put(rs.getLong(1), rs.getInt(2));
        });
    return out;
  }

  void setPositionHoldLimit(long accountId, long instrumentId, int sessions) {
    jdbc.sql(
            "update paper_position set max_hold_sessions = :s where account_id = :a"
                + " and instrument_id = :i")
        .param("s", sessions)
        .param("a", accountId)
        .param("i", instrumentId)
        .update();
  }

  /** Account id to the account it was cloned from (ADR 0079 slice 6). */
  public java.util.Map<Long, Long> clonedFrom() {
    java.util.Map<Long, Long> out = new java.util.HashMap<>();
    jdbc.sql("select id, cloned_from from paper_account where cloned_from is not null")
        .query(rs -> {
          out.put(rs.getLong(1), rs.getLong(2));
        });
    return out;
  }
}
