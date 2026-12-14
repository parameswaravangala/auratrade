package com.auratrade.marketdata;

import com.auratrade.marketdata.NsePitSeries.AppliedFactor;
import com.auratrade.marketdata.NsePitSeries.Outcome;
import com.auratrade.marketdata.NsePitSeries.Result;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Writes the immutable evidence of a point-in-time computation (OM-27 item 3, table V77).
 *
 * <p>Identity is (instrument, cutoff, version, input hash, provenance). The input hash commits to
 * the expected start, so the interval is taken from the result, never passed separately. Recording
 * the same identity again is a no-op when the output hash matches, and keeps the first record's
 * audit fields (recordedAt and the after-cutoff counts). A different output hash for the same
 * identity is refused: the computation is deterministic, so that would be a defect.
 *
 * <p>The same inputs declared with another provenance are a separate observation, not a conflict.
 * Every row is {@code STRUCTURAL_UNCERTIFIED}; certification needs separate evidence and is not
 * decided here. The checks here are structural only: they do not authenticate the hashes or the
 * declared provenance, and they do not verify raw source or action completeness.
 */
@Component
public class NsePitEvidence {

  /** What the caller declared about the inputs. UNKNOWN is never certifiable. */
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
      LocalDate expectedStart,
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
   */
  public boolean record(
      long instrumentId, Result result, Provenance provenance, Instant recordedAt) {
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
                on conflict (instrument_id, cutoff, version, input_sha256, provenance) do nothing
                """)
            .param("instrument", instrumentId)
            .param("cutoff", result.cutoff())
            .param("version", result.version())
            .param("input", result.inputSha256())
            .param("output", outputHash)
            .param("outcome", result.outcome().name())
            .param("classification", STRUCTURAL_UNCERTIFIED)
            .param("provenance", provenance.name())
            .param("expectedStart", result.expectedStart())
            .param("reasons", encodeReasons(result.blockReasons()))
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
                  and input_sha256 = :input and provenance = :provenance
                """)
            .param("instrument", instrumentId)
            .param("cutoff", result.cutoff())
            .param("version", result.version())
            .param("input", result.inputSha256())
            .param("provenance", provenance.name())
            .query(String.class)
            .single();
    if (!stored.equals(outputHash)) {
      throw new IllegalStateException(
          "point-in-time output differs for identical inputs; evidence not recorded");
    }
    return false;
  }

  /**
   * Stored reasons, one per line. A backslash is written as {@code \\}, a newline as {@code \n},
   * and a carriage return as {@code \r}, so any reason text round-trips and no two lists encode
   * alike.
   */
  static String encodeReasons(List<String> reasons) {
    StringBuilder sb = new StringBuilder();
    boolean first = true;
    for (String reason : reasons) {
      if (!first) {
        sb.append('\n');
      }
      first = false;
      sb.append(reason.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r"));
    }
    return sb.toString();
  }

  private static final EnumSet<CorporateActionPurposeClassifier.Kind> SUPPORTED_FACTOR_KINDS =
      EnumSet.of(
          CorporateActionPurposeClassifier.Kind.BONUS,
          CorporateActionPurposeClassifier.Kind.SPLIT,
          CorporateActionPurposeClassifier.Kind.DIVIDEND);

  /**
   * Structural checks only: the metadata matches the contents, series are non-empty where a READY
   * needs them, ordered, inside the interval and aligned; applied factors are of a supported kind,
   * dated on or before the cutoff, with the share multiplier the builder would compute. BLOCKED
   * evidence is accepted as long as it is structurally sound, including repeated trading dates from
   * raw bars, because a blocked outcome must be recorded, not dropped.
   */
  static void requireConsistent(Result r, Provenance provenance) {
    if (r == null || provenance == null) {
      throw new IllegalArgumentException("result and provenance are required");
    }
    if (!NsePitSeries.VERSION.equals(r.version())) {
      throw new IllegalArgumentException("result version " + r.version() + " is not current");
    }
    if (r.outcome() == null || r.cutoff() == null || r.expectedStart() == null) {
      throw new IllegalArgumentException("result needs an outcome, a cutoff and an expected start");
    }
    if (r.expectedStart().isAfter(r.cutoff())) {
      throw new IllegalArgumentException("expected start is after the cutoff");
    }
    if (r.inputSha256() == null || !SHA256.matcher(r.inputSha256()).matches()) {
      throw new IllegalArgumentException("result has a malformed input hash");
    }
    if (r.barsAfterCutoff() < 0 || r.actionsAfterCutoff() < 0) {
      throw new IllegalArgumentException("result has negative audit counts");
    }
    if (r.blockReasons() == null
        || r.execution() == null
        || r.factors() == null
        || r.research() == null
        || r.totalReturn() == null) {
      throw new IllegalArgumentException("result has a missing list or optional");
    }
    for (String reason : r.blockReasons()) {
      if (reason == null || reason.isBlank()) {
        throw new IllegalArgumentException("block reasons must be non-blank");
      }
    }
    if (r.outcome() == Outcome.READY) {
      if (!r.blockReasons().isEmpty()) {
        throw new IllegalArgumentException("READY result must have no block reasons");
      }
      if (r.research().isEmpty() || r.totalReturn().isEmpty()) {
        throw new IllegalArgumentException("READY result must have adjusted series");
      }
      requireWithin(r.execution(), "execution", r, true);
      requireWithin(r.research().get(), "research", r, true);
      requireWithin(r.totalReturn().get(), "total return", r, true);
      requireAligned(r.execution(), r.research().get(), "research");
      requireAligned(r.execution(), r.totalReturn().get(), "total return");
      if (r.execution().isEmpty()
          || !r.execution().get(r.execution().size() - 1).tradingDate().equals(r.cutoff())) {
        throw new IllegalArgumentException("READY series must end on the cutoff");
      }
    } else if (r.outcome() == Outcome.BLOCKED) {
      if (r.blockReasons().isEmpty()) {
        throw new IllegalArgumentException("BLOCKED result must have at least one reason");
      }
      if (r.research().isPresent() || r.totalReturn().isPresent() || !r.factors().isEmpty()) {
        throw new IllegalArgumentException(
            "BLOCKED result must have no adjusted series or factors");
      }
      requireWithin(r.execution(), "execution", r, false);
    } else {
      throw new IllegalArgumentException("unknown outcome");
    }
    for (AppliedFactor f : r.factors()) {
      requireFactor(f, r.cutoff());
    }
  }

  /**
   * One applied factor, as the builder writes it: supported kind, dated by the cutoff, exact share
   * multiplier.
   */
  private static void requireFactor(AppliedFactor f, LocalDate cutoff) {
    if (f.exDate() == null || f.kind() == null || !SUPPORTED_FACTOR_KINDS.contains(f.kind())) {
      throw new IllegalArgumentException("applied factor has no supported kind");
    }
    if (f.exDate().isAfter(cutoff)) {
      throw new IllegalArgumentException("applied factor is dated after the cutoff");
    }
    if (f.priceFactor() == null
        || f.priceFactor().signum() <= 0
        || f.priceFactor().compareTo(BigDecimal.ONE) >= 0) {
      throw new IllegalArgumentException("applied factor has no valid price factor");
    }
    if (f.kind() == CorporateActionPurposeClassifier.Kind.DIVIDEND) {
      if (f.quantityFactor() != null) {
        throw new IllegalArgumentException("only dividends carry no quantity factor");
      }
      return;
    }
    BigDecimal expected = BigDecimal.ONE.divide(f.priceFactor(), 8, RoundingMode.HALF_UP);
    if (f.quantityFactor() == null || f.quantityFactor().compareTo(expected) != 0) {
      throw new IllegalArgumentException("share multiplier is not the builder's reciprocal");
    }
  }

  /**
   * Series are inside the interval and in time order. A READY series is strictly ordered by date; a
   * BLOCKED one may repeat a trading date (raw bars with two timestamps on one day), which is
   * evidence of the blocked outcome and is kept.
   */
  private static void requireWithin(
      List<Candle> series, String name, Result r, boolean strictDates) {
    LocalDate previous = null;
    for (Candle c : series) {
      LocalDate d = c.tradingDate();
      if (d == null || d.isAfter(r.cutoff()) || d.isBefore(r.expectedStart())) {
        throw new IllegalArgumentException(name + " series is outside the interval");
      }
      if (previous != null && (d.isBefore(previous) || (strictDates && d.equals(previous)))) {
        throw new IllegalArgumentException(name + " series is not in order");
      }
      previous = d;
    }
  }

  private static void requireAligned(List<Candle> execution, List<Candle> other, String name) {
    if (execution.size() != other.size()) {
      throw new IllegalArgumentException(name + " series length differs from execution");
    }
    for (int i = 0; i < execution.size(); i++) {
      if (!execution.get(i).tradingDate().equals(other.get(i).tradingDate())) {
        throw new IllegalArgumentException(name + " series is not aligned with execution");
      }
    }
  }

  public Optional<Row> find(
      long instrumentId,
      LocalDate cutoff,
      String version,
      String inputSha256,
      Provenance provenance) {
    return jdbc.sql(
            """
            select instrument_id, cutoff, version, input_sha256, output_sha256, outcome,
                   classification, provenance, expected_start, block_reasons, bars_used,
                   bars_after_cutoff, actions_after_cutoff, factors
            from nse_pit_evidence
            where instrument_id = :instrument and cutoff = :cutoff and version = :version
              and input_sha256 = :input and provenance = :provenance
            """)
        .param("instrument", instrumentId)
        .param("cutoff", cutoff)
        .param("version", version)
        .param("input", inputSha256)
        .param("provenance", provenance.name())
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
                rs.getObject("expected_start", LocalDate.class),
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
