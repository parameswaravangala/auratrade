import { createChart, LineSeries, LineStyle, type IChartApi, type ISeriesApi } from "lightweight-charts";
import { useEffect, useRef } from "react";

export type IndexPoint = { date: string; account: number; nifty: number | null };

/**
 * The paper account and Nifty 50, both rebased to 100 on the start date (computed in Java).
 * Lightweight Charts (Apache-2.0) keeps its TradingView attribution logo on (ADR 0019).
 */
export function EquityVsNiftyChart({ points }: { points: IndexPoint[] }) {
  const host = useRef<HTMLDivElement>(null);
  const chart = useRef<IChartApi | null>(null);
  const account = useRef<ISeriesApi<"Line"> | null>(null);
  const nifty = useRef<ISeriesApi<"Line"> | null>(null);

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
      rightPriceScale: { borderVisible: false },
      timeScale: { borderVisible: false },
      handleScroll: false,
      handleScale: false,
    });
    nifty.current = c.addSeries(LineSeries, {
      color: "#8095c8",
      lineWidth: 1,
      lineStyle: LineStyle.Dashed,
      priceLineVisible: false,
      lastValueVisible: true,
    });
    account.current = c.addSeries(LineSeries, { color: "#19d27c", lineWidth: 2, priceLineVisible: false });
    chart.current = c;
    return () => {
      c.remove();
      chart.current = null;
    };
  }, []);

  useEffect(() => {
    account.current?.setData(points.map((p) => ({ time: p.date, value: p.account })));
    nifty.current?.setData(
      points.flatMap((p) => (p.nifty === null ? [] : [{ time: p.date, value: p.nifty }])),
    );
    chart.current?.timeScale().fitContent();
  }, [points]);

  return <div ref={host} className="pt-chart" data-testid="equity-vs-nifty" />;
}
