package com.auratrade.overview;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The measured history of each discovery tag from a recorded backtest (ADR 0071). It replaces the
 * "confidence" of the design: a hit rate that was measured, shown next to the all-share control, so
 * nobody reads it as a probability for today's signal.
 */
public record TagEvidence(Study study, Stat control, Map<String, Stat> tags) {

  /** Tag name used for the all-eligible-shares control row. */
  public static final String CONTROL = "all-eligible";

  public record Study(
      String name, String period, int horizonSessions, String measure, String reference) {}

  public record Stat(
      String tag,
      BigDecimal hitRatePct,
      BigDecimal meanExcessPct,
      BigDecimal medianExcessPct,
      long samples) {}

  public TagEvidence {
    tags = Collections.unmodifiableMap(new LinkedHashMap<>(tags));
  }

  public Optional<Stat> of(String tag) {
    return Optional.ofNullable(tags.get(tag));
  }

  /** Loads the classpath file; a missing or malformed file fails startup. */
  static TagEvidence load(String resource) {
    try (InputStream in = TagEvidence.class.getClassLoader().getResourceAsStream(resource)) {
      if (in == null) throw new IllegalStateException("missing resource " + resource);
      var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
      return parse(reader.lines().toList());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static TagEvidence parse(List<String> lines) {
    Map<String, String> meta = new LinkedHashMap<>();
    List<Stat> stats = new ArrayList<>();
    boolean header = false;
    for (String raw : lines) {
      String line = raw.strip();
      if (line.isEmpty()) continue;
      if (line.startsWith("#")) {
        int colon = line.indexOf(':');
        if (colon > 0) {
          meta.put(line.substring(1, colon).strip(), line.substring(colon + 1).strip());
        }
        continue;
      }
      if (!header) {
        if (!line.equals("tag,hitRatePct,meanExcessPct,medianExcessPct,samples")) {
          throw new IllegalStateException("unexpected tag evidence header: " + line);
        }
        header = true;
        continue;
      }
      String[] f = line.split(",", -1);
      if (f.length != 5) throw new IllegalStateException("bad tag evidence row: " + line);
      stats.add(
          new Stat(
              f[0].strip(),
              new BigDecimal(f[1].strip()),
              new BigDecimal(f[2].strip()),
              new BigDecimal(f[3].strip()),
              Long.parseLong(f[4].strip())));
    }
    Study study =
        new Study(
            required(meta, "study"),
            required(meta, "period"),
            Integer.parseInt(required(meta, "horizon-sessions")),
            required(meta, "measure"),
            required(meta, "reference"));
    Stat control =
        stats.stream()
            .filter(s -> s.tag().equals(CONTROL))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("tag evidence has no control row"));
    Map<String, Stat> tags = new LinkedHashMap<>();
    stats.stream().filter(s -> !s.tag().equals(CONTROL)).forEach(s -> tags.put(s.tag(), s));
    return new TagEvidence(study, control, tags);
  }

  private static String required(Map<String, String> meta, String key) {
    String v = meta.get(key);
    if (v == null || v.isBlank()) throw new IllegalStateException("tag evidence lacks " + key);
    return v;
  }
}
