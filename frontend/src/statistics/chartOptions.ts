import { type ChartOption } from "../components/Chart";
import { type SeriesTable } from "./api";
import { type CalendarDay } from "./calendar";
import { axisStyle, tooltipStyle } from "./chartState";
import { type ChartFormats } from "./format";
import { type MonthValue, type PairMatrix } from "./profiles";
import { countryName, type Total, valuesByPeriod } from "./series";
import {
  type CalendarView,
  type Labels,
  type MatrixView,
  type MonthsView,
  type RankingView,
  type TrendView,
} from "./views";

/** Heatmap colours from the quietest to the busiest day. */
const calendarColors = ["#eef1fd", "#9aa9f5", "#4263eb", "#1d2b8f"];

/** Average per day in each month, with the highest and the lowest month in their own colours. */
export function monthsOption(
  view: MonthsView,
  months: { values: MonthValue[]; most: MonthValue; least: MonthValue },
  { t, decimal, monthNames }: ChartFormats,
): ChartOption {
  return {
    grid: { left: 8, right: 8, top: 12, bottom: 8, containLabel: true },
    tooltip: {
      ...tooltipStyle,
      axisPointer: { type: "shadow" },
      valueFormatter: (amount: number) => decimal.format(amount),
    },
    xAxis: { type: "category", data: months.values.map((item) => monthNames[item.month - 1]), ...axisStyle },
    yAxis: { type: "value", ...axisStyle },
    series: [
      {
        type: "bar",
        name: t(view.measure),
        barMaxWidth: 28,
        itemStyle: { borderRadius: [4, 4, 0, 0] },
        data: months.values.map((item) => ({
          value: Math.round(item.value * 10) / 10,
          itemStyle: item === months.most ? { color: "#1d2b8f" } : item === months.least ? { color: "#9aa9f5" } : {},
        })),
      },
    ],
  };
}

/** Pairs as a heatmap with the numbers in its cells. */
export function matrixOption(
  view: MatrixView,
  matrix: PairMatrix,
  { t, value, axis, country }: ChartFormats,
): ChartOption {
  const counts = matrix.cells.map(([, , count]) => count).sort((a, b) => b - a);
  // The largest pair (both Cypriot) would wash out every other cell; the scale tops out at the second.
  const max = counts[1] ?? counts[0];
  return {
    grid: { left: 8, right: 8, top: 8, bottom: 40, containLabel: true },
    tooltip: {
      ...tooltipStyle,
      trigger: "item",
      formatter: ({ value: [column, row, count] }: { value: [number, number, number] }) =>
        t(view.rowsLabel) + ": " + country(matrix.rows[row]) + "<br/>" +
        t(view.columnsLabel) + ": " + country(matrix.columns[column]) + "<br/><b>" + value(count, "count") + "</b>",
    },
    xAxis: {
      type: "category",
      position: "top",
      data: matrix.columns.map(country),
      ...axisStyle,
      splitLine: { show: false },
      axisLabel: { ...axisStyle.axisLabel, rotate: 50, fontSize: 12, width: 70, overflow: "truncate", interval: 0 },
    },
    yAxis: {
      type: "category",
      data: matrix.rows.map(country),
      inverse: true,
      ...axisStyle,
      splitLine: { show: false },
      axisLabel: { ...axisStyle.axisLabel, fontSize: 12, width: 80, overflow: "truncate", interval: 0 },
    },
    visualMap: {
      min: 0,
      max,
      orient: "horizontal",
      left: "center",
      bottom: 0,
      itemWidth: 10,
      itemHeight: 140,
      calculable: false,
      text: [value(max, "count") + "+", "0"],
      textGap: 8,
      inRange: { color: calendarColors },
      outOfRange: { color: calendarColors[calendarColors.length - 1] },
      textStyle: { color: "#3d4250", fontSize: 12 },
    },
    series: [
      {
        type: "heatmap",
        // Counts on the darkest cells are drawn in white to stay readable.
        data: matrix.cells.map(([column, row, count]) => ({
          value: [column, row, count],
          label: { color: count >= max * 0.6 ? "#fff" : "#191c24" },
        })),
        label: {
          // Phone-width cells are too small for numbers; the tooltip shows them on tap.
          show: window.innerWidth >= 600,
          fontSize: 9,
          color: "#191c24",
          formatter: ({ value: [, , count] }: { value: [number, number, number] }) => (count > 0 ? axis(count, "count") : ""),
        },
        itemStyle: { borderColor: "#fff", borderWidth: 1, borderRadius: 2 },
        emphasis: { itemStyle: { borderColor: "#191c24", borderWidth: 1 } },
      },
    ],
  };
}

/** Days of the year as a month × day heatmap; `amount` formats what one cell counts. */
export function calendarOption(
  view: CalendarView,
  days: CalendarDay[],
  amount: (count: number) => string,
  { t, date, monthNames }: ChartFormats,
): ChartOption {
  const amounts = days.map((day) => day.value);
  return {
    grid: { left: 8, right: 8, top: 4, bottom: 44, containLabel: true },
    tooltip: {
      ...tooltipStyle,
      trigger: "item",
      formatter: ({ data: [day, month, count] }: { data: [number, number, number] }) =>
        date(month + 1, day + 1) + "<br/>" + t(view.measure) + ": <b>" + amount(count) + "</b>",
    },
    xAxis: {
      type: "category",
      data: Array.from({ length: 31 }, (_, day) => String(day + 1)),
      ...axisStyle,
      splitLine: { show: false },
      axisLabel: { ...axisStyle.axisLabel, interval: (index: number) => index === 0 || (index + 1) % 5 === 0 },
    },
    yAxis: { type: "category", data: monthNames, inverse: true, ...axisStyle, splitLine: { show: false } },
    visualMap: {
      min: Math.min(...amounts),
      max: Math.max(...amounts),
      text: [amount(Math.max(...amounts)), amount(Math.min(...amounts))],
      textGap: 8,
      orient: "horizontal",
      left: "center",
      bottom: 0,
      itemWidth: 10,
      itemHeight: 140,
      calculable: false,
      inRange: { color: calendarColors },
      textStyle: { color: "#3d4250", fontSize: 12 },
    },
    series: [
      {
        type: "heatmap",
        name: t(view.measure),
        data: days.map((day) => [day.day - 1, day.month - 1, Math.round(day.value * 10) / 10]),
        itemStyle: { borderColor: "#fff", borderWidth: 1, borderRadius: 2 },
        emphasis: { itemStyle: { borderColor: "#191c24", borderWidth: 1 } },
      },
    ],
  };
}

function categoryLabel(labels: Labels, key: string, { t, language }: ChartFormats) {
  if (labels === "countries") return countryName(key, language);
  return labels === "keys" ? key : t(labels[key] ?? "other");
}

/** Categories as horizontal bars, the first item at the top. */
export function rankingOption(view: RankingView, items: Total[], formats: ChartFormats): ChartOption {
  const { t, value } = formats;
  const rows = [...items].reverse();
  return {
    grid: { left: 8, right: 64, top: 8, bottom: 8, containLabel: true },
    tooltip: {
      ...tooltipStyle,
      axisPointer: { type: "shadow" },
      valueFormatter: (amount: number) => value(amount, view.unit),
    },
    xAxis: { type: "value", ...axisStyle, axisLabel: { show: false } },
    yAxis: {
      type: "category",
      data: rows.map((item) => categoryLabel(view.labels, item.key, formats) + (item.lowReliability ? " *" : "")),
      ...axisStyle,
      axisLabel: { ...axisStyle.axisLabel, color: "#191c24", fontSize: 12, width: 150, overflow: "truncate" },
    },
    series: [
      {
        type: "bar",
        name: t(view.label),
        data: rows.map((item) => item.value),
        barMaxWidth: 18,
        itemStyle: { borderRadius: [0, 4, 4, 0] },
        label: {
          show: true,
          position: "right",
          color: "#4a505e",
          fontSize: 12,
          formatter: ({ value: amount }: { value: number }) => value(amount, view.unit),
        },
      },
    ],
  };
}

/** Lines, bars or stacked bars over every period of the table. */
export function trendOption(view: TrendView, table: SeriesTable, { t, value, axis }: ChartFormats): ChartOption {
  const lines = view.series.map((item) => {
    const values = valuesByPeriod(table, item.key);
    return {
      name: t(item.label),
      type: view.kind === "line" ? "line" : "bar",
      ...(item.color ? { itemStyle: { color: item.color }, lineStyle: { color: item.color } } : {}),
      ...(view.kind === "stacked" ? { stack: "total" } : {}),
      // Years a table does not publish are null. Without connectNulls a value between two gaps has no
      // segment and, with symbols hidden, stays invisible until hovered; a lone value still needs its symbol.
      // Lines appear through an animated SVG clipPath; iOS Safari does not repaint when that clipPath grows,
      // so the line stayed hidden until a tap. Without the animation the clip is drawn at full width at once.
      ...(view.kind === "line"
        ? {
            animation: false,
            connectNulls: true,
            showSymbol: values.filter((amount) => amount !== null).length < 2,
          }
        : { barMaxWidth: 34 }),
      data: values,
    };
  });
  return {
    grid: { left: 8, right: 8, top: lines.length > 1 ? 36 : 12, bottom: 8, containLabel: true },
    legend: lines.length > 1
      ? { top: 0, left: 0, icon: "roundRect", itemWidth: 10, itemHeight: 10, textStyle: { fontSize: 12 } }
      : { show: false },
    tooltip: { ...tooltipStyle, valueFormatter: (amount: number | null) => value(amount, view.unit) },
    xAxis: { type: "category", data: table.periods, ...axisStyle },
    yAxis: {
      type: "value",
      scale: view.kind === "line",
      ...axisStyle,
      axisLabel: { ...axisStyle.axisLabel, formatter: (amount: number) => axis(amount, view.unit) },
    },
    series: lines,
  };
}
