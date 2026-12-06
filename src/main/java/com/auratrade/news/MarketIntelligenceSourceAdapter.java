package com.auratrade.news;

import com.auratrade.news.MarketIntelligenceIngestionService.EventInput;
import com.auratrade.news.MarketIntelligenceIngestionService.SourceDocument;
import java.util.Objects;

/** Maps a provider-specific payload to the stable Market Intelligence ingestion contract. */
@FunctionalInterface
public interface MarketIntelligenceSourceAdapter<T> {

  DeliveryV1 normalize(T payload);

  /**
   * Version 1 of an evidence delivery. A missing publication or availability timestamp stays
   * unknown. The source document retains the provider's original payload and stable item ID.
   */
  record DeliveryV1(SourceDocument source, EventInput event) {
    public DeliveryV1 {
      Objects.requireNonNull(source, "source");
      Objects.requireNonNull(event, "event");
    }
  }
}
