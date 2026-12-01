package com.auratrade.context;

/** Point-in-time company news, exchange announcement and regulatory event evidence. */
public interface NewsEventContextProvider extends PointInTimeContextProvider {
  @Override
  default ContextType type() {
    return ContextType.NEWS_EVENT;
  }
}
