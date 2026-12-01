package com.auratrade.marketdata;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Connects normalized WebSocket ticks to the shared candle engine. Listeners downstream subscribe
 * to LiveCandleUpdate events; this bridge deliberately contains no persistence or strategy logic.
 */
@Component
final class LiveMarketTickIngestion {
  private final IntradayCandleAggregator candles;
  private final ApplicationEventPublisher events;

  LiveMarketTickIngestion(
      IntradayCandleAggregator candles, ApplicationEventPublisher events) {
    this.candles = candles;
    this.events = events;
  }

  @EventListener
  void onTick(LiveMarketTick tick) {
    candles.onTick(tick).forEach(events::publishEvent);
  }
}
