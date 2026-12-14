package com.auratrade.marketdata;

import com.auratrade.marketdata.NsePitSeries.AppliedFactor;
import com.auratrade.marketdata.NsePitSeries.Outcome;
import com.auratrade.marketdata.NsePitSeries.Result;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Writes the immutable evidence of a point-in-time computation (OM-27 item 3, table V77).
 *
 * <p>Identity is (instrument, cutoff, version, input hash). Recording the same identity again is a
 * no-op when the output hash matches, and keeps the first record's audit fields (recordedAt and the
 * after-cutoff counts). A different output hash for the same identity is refused, because the
 * computation is deterministic; that would be a defect, not a new version.
 *
 * <p>Every row is classified {@code STRUCTURAL_UNCERTIFIED}. Certification needs separate evidence
 * of the source, the action completeness and the calendar, and is not decided here. The caller
 * states the provenance of the inputs; {@code UNKNOWN} is recorded as unknown, never as
 * certifiable.
 */
@Component
public class NsePitEvidence {

  /** What the evidence row says about the inputs. */
  public enum Provenance {
    SYNTHETIC,
    ACTUAL,
    UNKNOWN
  }

  /** The only classification a row can have. Structural READY is never a scientific release. */
  public static final String STRUCTURAL_UNCERTIFIED = "STRUCTURAL_UNCERTIFIED";

  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  /** A stored evidence row. */
  public record Row(
      long instrumentId,
      LocalDate cutoff,
      String version,
      String inputSha256,
      String outputSha256,
      String outcome,
      String classification,
      String provenance,
      Optional<LocalDate> expectedStart,
      String blockReasons,
      int barsUsed,
      int barsAfterCutoff,
      int actionsAfterCutoff,
      String factors) {}

  private final JdbcClient jdbc;

  public NsePitEvidence(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Records one computation. Returns true when a new row was written, false when the identical
   * identity already existed with the same output.
   *
   * @param expectedStart the interval the caller required, or empty when none was stated
   */
  public boolean record(
      long instrumentId,
      Result result,
      Optional<LocalDate> expectedStart,
      Provenance provenance,
      Instant recordedAt) {
    requireConsistent(result, provenance);
    String outputHash = NsePitSeries.outputHash(result);
    int inserted =
        jdbc.sql(
                """
                insert into nse_pit_evidence
                  (instrument_id, cutoff, version, input_sha256, output_sha256, outcome,
                   classification, provenance, expected_start, block_reasons, bars_used,
                   bars_after_cutoff, actions_after_cutoff, factors, recorded_at)
                values (:instrument, :cutoff, :version, :input, :output, :outcome, :classification,
                        :provenance, :expectedStart, :reasons, :bars, :barsAfter, :actionsAfter,
                        :factors, :recordedAt)
                on conflict (instrument_id, cutoff, version, input_sha256) do nothing
                """)
            .param("instrument", instrumentId)
            .param("cutoff", result.cutoff())
            .param("version", result.version())
            .param("input", result.inputSha256())
            .param("output", outputHash)
            .param("outcome", result.outcome().name())
            .param("classification", STRUCTURAL_UNCERTIFIED)
            .param("provenance", provenance.name())
            .param("expectedStart", expectedStart.orElse(null))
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

  /**
   * Refuses a result whose metadata does not match its contents, so a forged or malformed record
   * cannot be stored as evidence.
   */
  static void requireConsistent(Result result, Provenance provenance) {
    if (result == null || provenance == null) {
      throw new IllegalArgumentException("result and provenance are required");
    }
    if (!NsePitSeries.VERSION.equals(result.version())) {
      throw new IllegalArgumentException("result version " + result.version() + " is not current");
    }
    if (result.cutoff() == null
        || result.inputSha256() == null
        || !SHA256.matcher(result.inputSha256()).matches()) {
      throw new IllegalArgumentException("result has no cutoff or a malformed input hash");
    }
    if (result.outcome() == Outcome.READY) {
      if (result.research().isEmpty()
          || result.totalReturn().isEmpty()
          || !result.blockReasons().isEmpty()) {
        throw new IllegalArgumentException("READY result must have series and no block reasons");
      }
    } else {
      if (result.research().isPresent()
          || result.totalReturn().isPresent()
          || result.blockReasons().isEmpty()) {
        throw new IllegalArgumentException(
            "BLOCKED result must have no adjusted series and at least one reason");
      }
    }
    for (String reason : result.blockReasons()) {
      if (reason == null || reason.isBlank() || reason.contains("\n")) {
        throw new IllegalArgumentException("block reasons must be non-blank single lines");
      }
    }
  }

  public Optional<Row> find(
      long instrumentId, LocalDate cutoff, String version, String inputSha256) {
    return jdbc.sql(
            """
            select instrument_id, cutoff, version, input_sha256, output_sha256, outcome,
                   classification, provenance, expected_start, block_reasons, bars_used,
                   bars_after_cutoff, actions_after_cutoff, factors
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
                rs.getString("classification"),
                rs.getString("provenance"),
                Optional.ofNullable(rs.getObject("expected_start", LocalDate.class)),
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
          .append(NsePitSeries.canonical(f.priceFactor()))
          .append('|')
          .append(f.quantityFactor() == null ? "" : NsePitSeries.canonical(f.quantityFactor()));
    }
    return sb.toString();
  }
}
