package com.auratrade.omegabridge;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/**
 * Canonical JSON for the Omega handoff, byte-identical to Python's {@code json.dumps(body,
 * sort_keys=True, separators=(",", ":"), ensure_ascii=True)} for the values this contract allows:
 * strings, nested string maps, printable ASCII without quotes or backslashes. Anything else is
 * refused, so no escaping rule can differ between the two sides.
 */
final class OmegaCanonical {

  private OmegaCanonical() {}

  static String of(Map<String, ?> body) {
    StringBuilder out = new StringBuilder();
    write(out, body);
    return out.toString();
  }

  static byte[] bytes(Map<String, ?> body) {
    return of(body).getBytes(StandardCharsets.US_ASCII);
  }

  private static void write(StringBuilder out, Object value) {
    if (value instanceof Map<?, ?> map) {
      out.append('{');
      boolean first = true;
      for (Map.Entry<String, ?> entry : new TreeMap<>(castKeys(map)).entrySet()) {
        if (!first) {
          out.append(',');
        }
        first = false;
        string(out, entry.getKey());
        out.append(':');
        write(out, entry.getValue());
      }
      out.append('}');
    } else if (value instanceof String text) {
      string(out, text);
    } else {
      throw new IllegalArgumentException("canonical JSON allows strings and maps only");
    }
  }

  private static Map<String, Object> castKeys(Map<?, ?> map) {
    TreeMap<String, Object> out = new TreeMap<>();
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String key)) {
        throw new IllegalArgumentException("canonical JSON keys must be strings");
      }
      out.put(key, entry.getValue());
    }
    return out;
  }

  private static void string(StringBuilder out, String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c < 0x20 || c > 0x7e || c == '"' || c == '\\') {
        throw new IllegalArgumentException(
            "canonical JSON allows printable ASCII without quotes or backslashes");
      }
    }
    out.append('"').append(text).append('"');
  }
}
