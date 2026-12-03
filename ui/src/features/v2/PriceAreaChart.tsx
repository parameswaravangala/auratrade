import { AreaSeries, createChart, HistogramSeries, type IChartApi } from "lightweight-charts";
import { useEffect, useRef } from "react";
import type { ChartBar } from "@/lib/candles";

/**
 * Close prices as a green area with volume bars underneath, styled for the V2 dark screens.
 * Lightweight Charts (Apache-2.0) requires attribution: the TradingView logo stays on (ADR 0019).
 */
export function PriceAreaChart({ bars }: { bars: ChartBar[] }) {
  const host = useRef<HTMLDivElement>(null);
  const chart = useRef<IChartApi | null>(null);
  const area = useRef<ReturnType<IChartApi["addSeries"]> | null>(null);
  const volume = useRef<ReturnType<IChartApi["addSeries"]> | null>(null);

  useEffect(() => {
    if (!host.current) return;
    const c = createChart(host.current, {
      autoSize: true,
      layout: {
        background: { color: "transparent" },
        textColor: "#8ca4c4",
        fontSize: 10,
        attributionLogo: true,
      },
      grid: { vertLines: { visible: false }, horzLines: { color: "rgba(40, 80, 120, 0.35)" } },
      rightPriceScale: { visible: false },
      leftPriceScale: { visible: true, borderVisible: false },
      timeScale: { borderVisible: false },
      handleScroll: false,
      handleScale: false,
    });
    area.current = c.addSeries(AreaSeries, {
      priceScaleId: "left",
      lineColor: "#19d27c",
      lineWidth: 2,
      topColor: "rgba(25, 210, 124, 0.35)",
      bottomColor: "rgba(25, 210, 124, 0.02)",
      priceLineVisible: false,
      lastValueVisible: false,
    });
    volume.current = c.addSeries(HistogramSeries, {
      priceScaleId: "",
      priceFormat: { type: "volume" },
      color: "rgba(25, 210, 124, 0.45)",
      lastValueVisible: false,
      priceLineVisible: false,
    });
    volume.current.priceScale().applyOptions({ scaleMargins: { top: 0.78, bottom: 0 } });
    chart.current = c;
    return () => {
      c.remove();
      chart.current = null;
    };
  }, []);

  useEffect(() => {
    area.current?.setData(bars.map((b) => ({ time: b.time, value: b.close })));
    volume.current?.setData(
      bars.map((b) => ({
        time: b.time,
        value: b.volume,
        color: b.close >= b.open ? "rgba(25, 210, 124, 0.45)" : "rgba(255, 91, 110, 0.4)",
      })),
    );
    chart.current?.timeScale().fitContent();
  }, [bars]);

  return <div ref={host} className="sd-area-chart" data-testid="price-area-chart" />;
}
