package com.auratrade.api;

import com.auratrade.marketdata.LivePriceSwitch;
import com.auratrade.news.FeedMonitoring;
import com.auratrade.news.GlobalCollector;
import com.auratrade.news.OfficialRssAdapter.Publisher;
import com.auratrade.platform.audit.AuditLog;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@RestController
@Profile({"dev", "restricted"})
@RequestMapping("/api/v1/operations/configuration")
class WorkspaceConfiguration {
  record Change(
      String scope,
      Long expectedRevision,
      String reason,
      Map<String, Object> settings,
      Long restoreRevision) {}

  record Revision(
      String scope,
      long revision,
      Instant changedAt,
      String actor,
      String reason,
      Long restoredFrom,
      Map<String, Object> settings) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};
  private static final String MONITOR = "monitoring";
  private final JdbcClient db;
  private final AuditLog audit;
  private final FeedMonitoring feeds;
  private final LivePriceSwitch prices;
  private final TransactionTemplate tx;

  WorkspaceConfiguration(
      JdbcClient db,
      AuditLog audit,
      FeedMonitoring feeds,
      LivePriceSwitch prices,
      PlatformTransactionManager manager) {
    this.db = db;
    this.audit = audit;
    this.feeds = feeds;
    this.prices = prices;
    this.tx = new TransactionTemplate(manager);
  }

  private static ResponseStatusException invalid() {
    return new ResponseStatusException(
        HttpStatus.BAD_REQUEST, "Check the scope, revision, reason and setting ranges.");
  }

  private static ResponseStatusException conflict() {
    return new ResponseStatusException(
        HttpStatus.CONFLICT, "Settings changed. Reload the current version before saving.");
  }

  private static String publisher(String scope) {
    if (scope == null) throw invalid();
    if (Set.of(MONITOR, "discovery", "backtests", "learning", LivePriceSwitch.SCOPE)
        .contains(scope)) return null;
    if (FeedMonitoring.isGlobal(scope)) return scope;
    try {
      return Publisher.valueOf(scope).name();
    } catch (IllegalArgumentException e) {
      throw invalid();
    }
  }

  private static int number(Map<String, Object> values, String key, int min, int max) {
    if (!(values.get(key) instanceof Integer n) || n < min || n > max) throw invalid();
    return n;
  }

  private static void validate(Map<String, Object> values, String scope) {
    if (values == null) throw invalid();
    if ("discovery".equals(scope)) {
      if (values.size() != 4) throw invalid();
      try {
        GlobalCollector.Economy.valueOf(String.valueOf(values.get("economy")));
        GlobalCollector.Topic.valueOf(String.valueOf(values.get("topic")));
      } catch (IllegalArgumentException ex) {
        throw invalid();
      }
      number(values, "lookbackHours", 1, 72);
      number(values, "articleLimit", 1, 50);
      return;
    }
    if ("backtests".equals(scope)) {
      if (values.size() != 9
          || !(values.get("costs") instanceof Boolean)
          || !(values.get("regime") instanceof Boolean)) throw invalid();
      number(values, "initialCapital", 1, 1000000000);
      number(values, "maxPositionPct", 1, 100);
      number(values, "slippageBps", 0, 1000);
      number(values, "atrTenths", 1, 100);
      number(values, "riskBps", 1, 500);
      number(values, "maxHold", 1, 252);
      number(values, "maxPositions", 1, 100);
      return;
    }
    if ("learning".equals(scope)) {
      if (values.size() != 6 || !(values.get("autoTrain") instanceof Boolean)) throw invalid();
      number(values, "cadenceDays", 1, 7);
      number(values, "lookbackDays", 60, 730);
      number(values, "minimumInstruments", 1, 5000);
      number(values, "minimumSamples", 30, 365);
      number(values, "holdoutPct", 15, 40);
      if ((Integer) values.get("minimumSamples") >= (Integer) values.get("lookbackDays"))
        throw invalid();
      return;
    }
    if (LivePriceSwitch.SCOPE.equals(scope)) {
      if (values.size() != 1 || !(values.get("enabled") instanceof Boolean)) throw invalid();
      return;
    }
    if (!MONITOR.equals(scope)) {
      if (!values.keySet().equals(Set.of("enabled", "intervalMinutes"))
          || !(values.get("enabled") instanceof Boolean)) throw invalid();
      number(values, "intervalMinutes", 15, 1440);
      return;
    }
    if (values.size() != 9 || !(values.get("attentionFirst") instanceof Boolean)) throw invalid();
    number(values, "deviations", 1, 6);
    if (number(values, "minimumRuns", 10, 500) > number(values, "historyRuns", 10, 1000))
      throw invalid();
    number(values, "feedHours", 1, 8760);
    number(values, "quarantine", 1, 1000000);
    number(values, "pipelineMinutes", 1, 1440);
    number(values, "minimumTrades", 0, 1000000);
    number(values, "longRunMinutes", 1, 10080);
  }

  private List<Revision> read(String scope, long before, int limit) {
    return db.sql(
            """
            select scope,revision,changed_at,actor,reason,restored_from,settings::text as settings
            from workspace_config_revision where scope=:scope and revision<:before
            order by revision desc limit :limit
            """)
        .param("scope", scope)
        .param("before", before)
        .param("limit", limit)
        .query((r, i) ->
            new Revision(
                r.getString("scope"),
                r.getLong("revision"),
                r.getTimestamp("changed_at").toInstant(),
                r.getString("actor"),
                r.getString("reason"),
                r.getObject("restored_from", Long.class),
                JSON.readValue(r.getString("settings"), OBJECT)))
        .list();
  }

  @GetMapping
  List<Revision> history(
      @RequestParam(defaultValue = "monitoring") String scope,
      @RequestParam(required = false) Long before) {
    publisher(scope);
    return read(scope, before == null ? Long.MAX_VALUE : before, 20);
  }

  @PostMapping
  Revision publish(@RequestBody Change change, Principal actor) {
    String source = publisher(change.scope());
    String reason = change.reason() == null ? "" : change.reason().strip();
    if (change.expectedRevision() == null
        || change.expectedRevision() < 1
        || reason.length() < 3
        || reason.length() > 240
        || reason.chars().anyMatch(Character::isISOControl)
        || (change.restoreRevision() == null) == (change.settings() == null)) throw invalid();
    String scope = change.scope();
    Revision published =
        tx.execute(status -> {
          if (source == null) {
            db.sql(
                    "select revision from workspace_config_revision where scope=:scope and revision=1 for update")
                .param("scope", scope)
                .query(Long.class)
                .single();
          } else {
            db.sql("select feed_id from intelligence_feed_monitor where feed_id=:scope for update")
                .param("scope", scope)
                .query(String.class)
                .single();
          }
          Revision head = read(scope, Long.MAX_VALUE, 1).getFirst();
          if (head.revision() != change.expectedRevision()) throw conflict();
          Long restore = change.restoreRevision();
          Map<String, Object> values = change.settings();
          if (restore != null) {
            if (restore < 1 || restore >= head.revision()) throw invalid();
            values =
                read(scope, restore + 1, 1).stream()
                    .filter(r -> r.revision() == restore)
                    .findFirst()
                    .orElseThrow(WorkspaceConfiguration::invalid)
                    .settings();
          }
          validate(values, scope);
          if (values.equals(head.settings()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No settings changed.");
          if (LivePriceSwitch.SCOPE.equals(scope)
              && Boolean.TRUE.equals(values.get("enabled"))
              && !prices.available())
            throw new ResponseStatusException(
                HttpStatus.CONFLICT, "Live prices are off in this server's own settings.");
          long next = head.revision() + 1;
          if (source == null) {
            db.sql(
                    """
                    insert into workspace_config_revision(scope,revision,actor,reason,settings,restored_from)
                    values(:scope,:revision,:actor,:reason,cast(:settings as jsonb),:restore)
                    """)
                .param("scope", scope)
                .param("revision", next)
                .param("actor", actor.getName())
                .param("reason", reason)
                .param("settings", JSON.writeValueAsString(values))
                .param("restore", restore)
                .update();
          } else {
            db.sql(
                    "select set_config('auratrade.config_reason',:reason,true),set_config('auratrade.config_restore',:restore,true)")
                .param("reason", reason)
                .param("restore", restore == null ? "" : restore.toString())
                .query((r, i) -> r.getString(1))
                .single();
            try {
              feeds.configureSource(
                  source,
                  (Boolean) values.get("enabled"),
                  (Integer) values.get("intervalMinutes"),
                  actor.getName());
            } catch (IllegalStateException e) {
              throw new ResponseStatusException(
                  HttpStatus.CONFLICT, "The source is not enabled for scheduling on this server.");
            }
          }
          Revision saved = read(scope, Long.MAX_VALUE, 1).getFirst();
          if (saved.revision() != next || !values.equals(saved.settings())) throw conflict();
          audit.record(
              actor.getName(),
              restore == null ? "CONFIG_PUBLISHED" : "CONFIG_ROLLED_BACK",
              "CONFIGURATION",
              scope,
              null,
              AuditLog.details(
                  "revision",
                  next,
                  "reason",
                  reason,
                  "restoredFrom",
                  restore,
                  "before",
                  head.settings(),
                  "after",
                  values));
          return saved;
        });
    if (LivePriceSwitch.SCOPE.equals(scope)) prices.apply();
    return published;
  }
}
