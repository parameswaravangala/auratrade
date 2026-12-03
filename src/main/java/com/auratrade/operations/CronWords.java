package com.auratrade.operations;

import java.util.ArrayList;
import java.util.List;

/**
 * Spring six-field cron expressions in plain words, for the shapes our jobs use (fixed second 0,
 * every day): "every 15 minutes", "daily at 07:00", "daily at :15 and :45 past each hour from 20:00
 * to 23:00". Anything else is returned as "cron &lt;expression&gt;" rather than guessed.
 */
final class CronWords {

  private CronWords() {}

  static String describe(String cron) {
    if (cron == null || cron.isBlank()) {
      return "no schedule";
    }
    String[] f = cron.trim().split("\\s+");
    if (f.length != 6 || !f[0].equals("0") || !any(f[3]) || !any(f[4]) || !any(f[5])) {
      return raw(cron);
    }
    String minute = f[1], hour = f[2];
    try {
      if (minute.startsWith("*/") && hour.equals("*")) {
        int n = Integer.parseInt(minute.substring(2));
        return n == 1 ? "every minute" : "every " + n + " minutes";
      }
      List<Integer> minutes = numbers(minute, 59);
      if (hour.equals("*")) {
        return "every hour at " + join(minutes.stream().map(m -> ":" + two(m)).toList());
      }
      List<Integer> hours = numbers(hour, 23);
      if (hours.size() * minutes.size() <= 4) {
        List<String> times = new ArrayList<>();
        for (int h : hours) {
          for (int m : minutes) {
            times.add(two(h) + ":" + two(m));
          }
        }
        return "daily at " + join(times);
      }
      return "daily at "
          + join(minutes.stream().map(m -> ":" + two(m)).toList())
          + " past each hour from "
          + two(hours.getFirst())
          + ":00 to "
          + two(hours.getLast())
          + ":00";
    } catch (IllegalArgumentException e) {
      return raw(cron);
    }
  }

  private static boolean any(String field) {
    return field.equals("*") || field.equals("?");
  }

  /** A number, a list "a,b" or a range "a-b"; anything else is not described. */
  private static List<Integer> numbers(String field, int max) {
    List<Integer> out = new ArrayList<>();
    for (String part : field.split(",")) {
      String[] range = part.split("-");
      if (range.length == 1) {
        out.add(bounded(range[0], max));
      } else if (range.length == 2) {
        int from = bounded(range[0], max), to = bounded(range[1], max);
        if (to < from) {
          throw new IllegalArgumentException("range");
        }
        for (int i = from; i <= to; i++) {
          out.add(i);
        }
      } else {
        throw new IllegalArgumentException("field");
      }
    }
    return out.stream().distinct().sorted().toList();
  }

  private static int bounded(String s, int max) {
    int n = Integer.parseInt(s); // NumberFormatException is an IllegalArgumentException
    if (n < 0 || n > max) {
      throw new IllegalArgumentException("out of range");
    }
    return n;
  }

  private static String two(int n) {
    return n < 10 ? "0" + n : String.valueOf(n);
  }

  private static String join(List<String> parts) {
    if (parts.size() == 1) {
      return parts.getFirst();
    }
    return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.getLast();
  }

  private static String raw(String cron) {
    return "cron " + cron.trim();
  }
}
