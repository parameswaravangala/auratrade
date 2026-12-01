package com.auratrade.context;

/** Point-in-time sector membership, breadth, relative strength and rotation evidence. */
public interface SectorContextProvider extends PointInTimeContextProvider {
  @Override
  default ContextType type() {
    return ContextType.SECTOR;
  }
}
