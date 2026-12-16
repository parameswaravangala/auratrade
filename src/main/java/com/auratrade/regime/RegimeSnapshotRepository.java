package com.auratrade.regime;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Append-only regime snapshot storage and exact-session reads. */
public class RegimeSnapshotRepository {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  public record Snapshot(
      long id,
      String methodology,
      String version,
      String granularity,
      long instrumentId,
      String symbol,
      String candleSource,
      String adjustment,
      LocalDate session,
      String state,
      String unknownReason,
      boolean complete,
      int barsUsed,
      LocalDate dataAsOf,
      List<LocalDate> missingSessions,
      long readSeq,
      Instant maxBarIngestedAt,
      String inputHash,
      String hashSchema,
      Long supersedesId,
      java.util.UUID fillPreviewId,
      Instant computedAt,
      Map<String, Object> features,
      long supersededCount) {
    public Snapshot {
      missingSessions = List.copyOf(missingSessions);
      features = Map.copyOf(features);
    }
  }

  public record Insert(
      String methodology,
      String version,
      long instrumentId,
      String symbol,
      String candleSource,
      String adjustment,
      LocalDate session,
      RegimeReading reading,
      long readSeq,
      Instant maxBarIngestedAt,
      String inputHash,
      Long supersedesId,
      java.util.UUID fillPreviewId,
      Instant computedAt) {}

  public record Preview(
      java.util.UUID id,
      LocalDate from,
      LocalDate to,
      Map<String, Object> methodologies,
      Map<String, Object> counts,
      String previewHash,
      String createdBy,
      Instant createdAt,
      Instant expiresAt) {}

  private final JdbcClient jdbc;

  public RegimeSnapshotRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Long currentId(Insert row) {
    return jdbc.sql(
            """
            select id from regime_snapshot_current where methodology_id=:methodology
              and methodology_version=:version and index_instrument_id=:instrument
              and candle_source=:source and adjustment=:adjustment and session_date=:session
            """)
        .param("methodology", row.methodology())
        .param("version", row.version())
        .param("instrument", row.instrumentId())
        .param("source", row.candleSource())
        .param("adjustment", row.adjustment())
        .param("session", row.session())
        .query(Long.class)
        .optional()
        .orElse(null);
  }

  public String currentHash(Insert row) {
    return jdbc.sql(
            """
            select input_hash from regime_snapshot_current where methodology_id=:methodology
              and methodology_version=:version and index_instrument_id=:instrument
              and candle_source=:source and adjustment=:adjustment and session_date=:session
            """)
        .param("methodology", row.methodology())
        .param("version", row.version())
        .param("instrument", row.instrumentId())
        .param("source", row.candleSource())
        .param("adjustment", row.adjustment())
        .param("session", row.session())
        .query(String.class)
        .optional()
        .orElse(null);
  }

  public long insert(Insert r) {
    return jdbc.sql(
            """
            insert into regime_snapshot(methodology_id, methodology_version, granularity,
              index_instrument_id, candle_source, adjustment, session_date, state, unknown_reason,
              complete, confidence, calibration, features, bars_used, data_as_of, missing_sessions,
              read_seq, max_bar_ingested_at, input_hash, hash_schema, supersedes_id, fill_preview_id,
              computed_at)
            values (:methodology, :version, 'EOD', :instrument, :source, :adjustment, :session,
              :state, :reason, :complete, null, 'UNCALIBRATED', cast(:features as jsonb), :bars,
              :dataAsOf, cast(:missing as date[]), :readSeq, :ingested, :hash, :schema,
              :supersedes, :preview, :computed)
            returning id
            """)
        .param("methodology", r.methodology())
        .param("version", r.version())
        .param("instrument", r.instrumentId())
        .param("source", r.candleSource())
        .param("adjustment", r.adjustment())
        .param("session", r.session())
        .param("state", r.reading().state())
        .param("reason", r.reading().unknownReason())
        .param("complete", r.reading().complete())
        .param("features", JSON.writeValueAsString(r.reading().features()))
        .param("bars", r.reading().barsUsed())
        .param("dataAsOf", r.reading().dataAsOf())
        .param("missing", sqlArray(r.reading().missingSessions()))
        .param("readSeq", r.readSeq())
        .param(
            "ingested", r.maxBarIngestedAt() == null ? null : Timestamp.from(r.maxBarIngestedAt()))
        .param("hash", r.inputHash())
        .param("schema", RegimeInputHash.SCHEMA)
        .param("supersedes", r.supersedesId())
        .param("preview", r.fillPreviewId())
        .param("computed", Timestamp.from(r.computedAt()))
        .query(Long.class)
        .single();
  }

  public java.util.Optional<Snapshot> current(
      String method, String version, LocalDate session, String source) {
    return jdbc.sql(
            """
            select s.id,s.methodology_id,s.methodology_version,s.granularity,s.index_instrument_id,
              i.trading_symbol,s.candle_source,s.adjustment,s.session_date,s.state,s.unknown_reason,
              s.complete,s.bars_used,s.data_as_of,s.missing_sessions,s.read_seq,s.max_bar_ingested_at,
              s.input_hash,s.hash_schema,s.supersedes_id,s.fill_preview_id,s.computed_at,s.features::text,
              (select count(*) from regime_snapshot x where x.methodology_id=s.methodology_id
                and x.methodology_version=s.methodology_version and x.index_instrument_id=s.index_instrument_id
                and x.candle_source=s.candle_source and x.adjustment=s.adjustment
                and x.session_date=s.session_date)-1
            from regime_snapshot_current s join instrument_live i on i.id=s.index_instrument_id
            where s.methodology_id=:method and s.methodology_version=:version
              and s.session_date=:session and s.candle_source=:source
            """)
        .param("method", method)
        .param("version", version)
        .param("session", session)
        .param("source", source)
        .query(this::map)
        .optional();
  }

  public List<Snapshot> history(
      String method,
      String version,
      LocalDate from,
      LocalDate to,
      String source,
      LocalDate after,
      int limit) {
    return jdbc.sql(
            """
            select s.id,s.methodology_id,s.methodology_version,s.granularity,s.index_instrument_id,
              i.trading_symbol,s.candle_source,s.adjustment,s.session_date,s.state,s.unknown_reason,
              s.complete,s.bars_used,s.data_as_of,s.missing_sessions,s.read_seq,s.max_bar_ingested_at,
              s.input_hash,s.hash_schema,s.supersedes_id,s.fill_preview_id,s.computed_at,s.features::text,
              (select count(*) from regime_snapshot x where x.methodology_id=s.methodology_id
                and x.methodology_version=s.methodology_version and x.index_instrument_id=s.index_instrument_id
                and x.candle_source=s.candle_source and x.adjustment=s.adjustment
                and x.session_date=s.session_date)-1
            from regime_snapshot_current s join instrument_live i on i.id=s.index_instrument_id
            where s.methodology_id=:method and s.methodology_version=:version
              and s.candle_source=:source and s.session_date between :from and :to
              and (:after is null or s.session_date>:after)
            order by s.session_date limit :limit
            """)
        .param("method", method)
        .param("version", version)
        .param("source", source)
        .param("from", from)
        .param("to", to)
        .param("after", after)
        .param("limit", limit)
        .query(this::map)
        .list();
  }

  public List<Snapshot> revisions(long id) {
    return jdbc.sql(
            """
            select s.id,s.methodology_id,s.methodology_version,s.granularity,s.index_instrument_id,
              i.trading_symbol,s.candle_source,s.adjustment,s.session_date,s.state,s.unknown_reason,
              s.complete,s.bars_used,s.data_as_of,s.missing_sessions,s.read_seq,s.max_bar_ingested_at,
              s.input_hash,s.hash_schema,s.supersedes_id,s.fill_preview_id,s.computed_at,s.features::text,
              0::bigint
            from regime_snapshot s join instrument_live i on i.id=s.index_instrument_id
            where (s.methodology_id,s.methodology_version,s.index_instrument_id,s.candle_source,
              s.adjustment,s.session_date)=(select methodology_id,methodology_version,index_instrument_id,
              candle_source,adjustment,session_date from regime_snapshot where id=:id)
            order by s.read_seq desc
            """)
        .param("id", id)
        .query(this::map)
        .list();
  }

  public void insertPreview(Preview p) {
    jdbc.sql(
            """
            insert into regime_fill_preview(id,window_from,window_to,methodologies,counts,preview_hash,
              created_by,created_at,expires_at)
            values(:id,:from,:to,cast(:methodologies as jsonb),cast(:counts as jsonb),:hash,:actor,:created,:expires)
            """)
        .param("id", p.id())
        .param("from", p.from())
        .param("to", p.to())
        .param("methodologies", JSON.writeValueAsString(p.methodologies()))
        .param("counts", JSON.writeValueAsString(p.counts()))
        .param("hash", p.previewHash())
        .param("actor", p.createdBy())
        .param("created", Timestamp.from(p.createdAt()))
        .param("expires", Timestamp.from(p.expiresAt()))
        .update();
  }

  public Preview preview(java.util.UUID id) {
    return jdbc.sql(
            """
            select id,window_from,window_to,methodologies::text,counts::text,preview_hash,created_by,
              created_at,expires_at from regime_fill_preview where id=:id
            """)
        .param("id", id)
        .query((rs, n) ->
            new Preview(
                rs.getObject(1, java.util.UUID.class),
                rs.getObject(2, LocalDate.class),
                rs.getObject(3, LocalDate.class),
                JSON.readValue(rs.getString(4), MAP),
                JSON.readValue(rs.getString(5), MAP),
                rs.getString(6),
                rs.getString(7),
                rs.getTimestamp(8).toInstant(),
                rs.getTimestamp(9).toInstant()))
        .optional()
        .orElse(null);
  }

  private Snapshot map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
    java.sql.Array array = rs.getArray(15);
    List<LocalDate> missing = new ArrayList<>();
    if (array != null) {
      Object[] values = (Object[]) array.getArray();
      for (Object value : values)
        missing.add(value instanceof LocalDate d ? d : LocalDate.parse(value.toString()));
    }
    Timestamp ingested = rs.getTimestamp(17);
    return new Snapshot(
        rs.getLong(1),
        rs.getString(2),
        rs.getString(3),
        rs.getString(4),
        rs.getLong(5),
        rs.getString(6),
        rs.getString(7),
        rs.getString(8),
        rs.getObject(9, LocalDate.class),
        rs.getString(10),
        rs.getString(11),
        rs.getBoolean(12),
        rs.getInt(13),
        rs.getObject(14, LocalDate.class),
        missing,
        rs.getLong(16),
        ingested == null ? null : ingested.toInstant(),
        rs.getString(18),
        rs.getString(19),
        rs.getObject(20, Long.class),
        rs.getObject(21, java.util.UUID.class),
        rs.getTimestamp(22).toInstant(),
        JSON.readValue(rs.getString(23), MAP),
        rs.getLong(24));
  }

  private static String sqlArray(List<LocalDate> dates) {
    return "{"
        + dates.stream().map(LocalDate::toString).collect(java.util.stream.Collectors.joining(","))
        + "}";
  }
}
