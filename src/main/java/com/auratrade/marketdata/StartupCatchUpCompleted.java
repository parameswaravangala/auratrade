package com.auratrade.marketdata;

/**
 * Published once after startup, when the market-data catch-up has run the instrument master, EOD
 * candles and price adjustments (successfully or not). Jobs that read their results, such as paper
 * trading, listen for it instead of guessing how long the catch-up takes.
 */
public record StartupCatchUpCompleted() {}
