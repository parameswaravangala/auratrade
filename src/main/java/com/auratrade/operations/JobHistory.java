package com.auratrade.operations;

import com.auratrade.operations.JobsDashboard.RunView;
import java.time.LocalDate;
import java.util.List;

/**
 * The recorded runs of one job that started in a period (ADR 0080). Dates are IST and inclusive.
 * The summary and the days count every run of the period; {@code runs} is the newest part of those
 * with the asked-for outcome, and {@code matching} says how many there are in all.
 */
public record JobHistory(
    String job,
    LocalDate from,
    LocalDate to,
    Summary summary,
    List<Day> days,
    long matching,
    List<RunView> runs) {

  /** Seconds are null when no run of the period has finished. */
  public record Summary(
      long runs,
      long succeeded,
      long partial,
      long failed,
      long running,
      long itemsOk,
      long itemsFailed,
      Long typicalSeconds,
      Long longestSeconds) {}

  /** One IST day with at least one run. */
  public record Day(LocalDate day, long succeeded, long partial, long failed, long running) {}
}
