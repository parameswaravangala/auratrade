package com.auratrade.marketdata;

import com.auratrade.marketdata.NsePitSeries.AppliedFactor;
import com.auratrade.marketdata.NsePitSeries.Result;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Writes the immutable evidence of a point-in-time computation (OM-27 item 3, table V77).
 *
 * <p>The key is (instrument, cutoff, version, input hash). Recording the same key again is a no-op
 * when the output hash matches. A different output hash for the same inputs is refused, because the
 * computation is meant to be deterministic; that would be a defect, not a new version.
 */
@Component
public class NsePitEvidence {

  /** A stored evidence row. */
  public record Row(
      long instrumentId,
      LocalDate cutoff,
      String version,
      String inputSha256,
      String outputSha256,
      String outcome,
      String blockReasons,
      int barsUsed,
      int barsAfterCutoff,
      int actionsAfterCutoff,
      String factors) {}

  private final JdbcClient jdbc;

  public NsePitEvidence(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Returns true when a new row was written, false when the identical row already existed. */
  public boolean record(long instrumentId, Result result, Instant recordedAt) {
    String outputHash = NsePitSeries.outputHash(result);
    int inserted =
        jdbc.sql(
                """
                insert into nse_pit_evidence
                  (instrument_id, cutoff, version, input_sha256, output_sha256, outcome,
                   block_reasons, bars_used, bars_after_cutoff, actions_after_cutoff, factors,
                   recorded_at)
                values (:instrument, :cutoff, :version, :input, :output, :outcome, :reasons,
                        :bars, :barsAfter, :actionsAfter, :factors, :recordedAt)
                on conflict (instrument_id, cutoff, version, input_sha256) do nothing
                """)
            .param("instrument", instrumentId)
            .param("cutoff", result.cutoff())
            .param("version", result.version())
            .param("input", result.inputSha256())
            .param("output", outputHash)
            .param("outcome", result.outcome().name())
            .param("reasons", String.join("\n", result.blockReasons()))
            .param("bars", result.execution().size())
            .param("barsAfter", result.barsAfterCutoff())
            .param("actionsAfter", result.actionsAfterCutoff())
            .param("factors", factorsText(result.factors()))
            .param("recordedAt", Timestamp.from(recordedAt))
            .update();
    if (inserted == 1) {
      return true;
    }
    String stored =
        jdbc.sql(
                """
                select output_sha256 from nse_pit_evidence
                where instrument_id = :instrument and cutoff = :cutoff and version = :version
                  and input_sha256 = :input
                """)
            .param("instrument", instrumentId)
            .param("cutoff", result.cutoff())
            .param("version", result.version())
            .param("input", result.inputSha256())
            .query(String.class)
            .single();
    if (!stored.equals(outputHash)) {
      throw new IllegalStateException(
          "point-in-time output differs for identical inputs; evidence not recorded");
    }
    return false;
  }

  public Optional<Row> find(
      long instrumentId, LocalDate cutoff, String version, String inputSha256) {
    return jdbc.sql(
            """
            select instrument_id, cutoff, version, input_sha256, output_sha256, outcome,
                   block_reasons, bars_used, bars_after_cutoff, actions_after_cutoff, factors
            from nse_pit_evidence
            where instrument_id = :instrument and cutoff = :cutoff and version = :version
              and input_sha256 = :input
            """)
        .param("instrument", instrumentId)
        .param("cutoff", cutoff)
        .param("version", version)
        .param("input", inputSha256)
        .query((rs, row) ->
            new Row(
                rs.getLong("instrument_id"),
                rs.getObject("cutoff", LocalDate.class),
                rs.getString("version"),
                rs.getString("input_sha256"),
                rs.getString("output_sha256"),
                rs.getString("outcome"),
                rs.getString("block_reasons"),
                rs.getInt("bars_used"),
                rs.getInt("bars_after_cutoff"),
                rs.getInt("actions_after_cutoff"),
                rs.getString("factors")))
        .optional();
  }

  static String factorsText(List<AppliedFactor> factors) {
    StringBuilder sb = new StringBuilder();
    for (AppliedFactor f : factors) {
      if (sb.length() > 0) {
        sb.append('\n');
      }
      sb.append(f.exDate())
          .append('|')
          .append(f.kind())
          .append('|')
          .append(f.priceFactor().toPlainString())
          .append('|')
          .append(f.quantityFactor() == null ? "" : f.quantityFactor().toPlainString());
    }
    return sb.toString();
  }
}
