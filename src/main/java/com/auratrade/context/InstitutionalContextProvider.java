package com.auratrade.context;

/** Point-in-time FII/DII, bulk/block deal and promoter disclosure evidence. */
public interface InstitutionalContextProvider extends PointInTimeContextProvider {
  @Override
  default ContextType type() {
    return ContextType.INSTITUTIONAL;
  }
}
