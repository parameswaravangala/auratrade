package com.auratrade.marketdata;

import com.auratrade.platform.jobs.JobRunRepository.Trigger;

/** Synchronous handoff after market-data catch-up to the independent regime job module. */
public record RegimeSnapshotRequested(Trigger trigger) {}
