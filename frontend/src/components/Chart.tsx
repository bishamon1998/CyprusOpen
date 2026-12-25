import { useEffect, useRef, useState } from "react";
import { BarChart, HeatmapChart, LineChart } from "echarts/charts";
import {
  GridComponent,
  LegendComponent,
  TooltipComponent,
  VisualMapComponent,
} from "echarts/components";
import * as echarts from "echarts/core";
import { SVGRenderer } from "echarts/renderers";

echarts.use([
  BarChart,
  HeatmapChart,
  LineChart,
  GridComponent,
  LegendComponent,
  TooltipComponent,
  VisualMapComponent,
  SVGRenderer,
]);

export type ChartOption = echarts.EChartsCoreOption;

/** Brand palette shared by every chart: blue accent first, then graphite tones. */
export const chartColors = ["#4263eb", "#9aa9f5", "#191c24", "#8a909d", "#c9cedb"];

const baseOption: ChartOption = {
  color: chartColors,
  textStyle: { fontFamily: "'Manrope Variable', ui-sans-serif, system-ui, sans-serif", color: "#191c24" },
  animationDuration: 700,
  animationEasing: "cubicOut",
};

/** About a phone screen: a chart is ready before it is scrolled into view. */
const DRAW_AHEAD = "600px";

/**
 * Responsive ECharts canvas. The caller supplies the option; this component owns
 * initialization, resizing and disposal. `label` is the accessible description.
 * A chart is drawn when it comes near the screen: the statistics page has over twenty, and
 * drawing them all at once keeps a phone busy for more than a second.
 */
export default function Chart({
  option,
  height,
  label,
}: {
  option: ChartOption;
  height: number;
  label: string;
}) {
  const element = useRef<HTMLDivElement>(null);
  const chart = useRef<echarts.ECharts | null>(null);
  const [near, setNear] = useState(false);

  useEffect(() => {
    if (near || !element.current) return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries.some((entry) => entry.isIntersecting)) setNear(true);
      },
      { rootMargin: `${DRAW_AHEAD} 0px` },
    );
    observer.observe(element.current);
    return () => observer.disconnect();
  }, [near]);

  useEffect(() => {
    if (!near || !element.current) return;
    const instance = echarts.init(element.current, null, { renderer: "svg" });
    chart.current = instance;
    const observer = new ResizeObserver(() => instance.resize());
    observer.observe(element.current);
    return () => {
      observer.disconnect();
      instance.dispose();
      chart.current = null;
    };
  }, [near]);

  useEffect(() => {
    chart.current?.setOption({ ...baseOption, ...option }, true);
  }, [near, option]);

  return (
    <div
      ref={element}
      className="chart"
      style={{ height }}
      role="img"
      aria-label={label}
    />
  );
}
