package com.auratrade.context;

/** Point-in-time financial statement, ratio and valuation evidence. */
public interface FundamentalContextProvider extends PointInTimeContextProvider {
  @Override
  default ContextType type() {
    return ContextType.FUNDAMENTAL;
  }
}
