import { useMemo, useState } from "react";
import { SegmentedControl } from "../components/SegmentedControl";
import { type ChartOption } from "../components/Chart";
import { useI18n } from "../i18n";
import { type MessageKey } from "../locales";
import { type SeriesTable, useSeriesTable } from "./api";
import { ChartCard } from "./ChartCard";
import { ALL_YEARS, calendarDays, extremes } from "./calendar";
import { monthProfile, pairMatrix, PROFILE_YEARS } from "./profiles";
import { calendarOption, matrixOption, monthsOption, rankingOption, trendOption } from "./chartOptions";
import { chartState } from "./chartState";
import { useChartFormats } from "./format";
import {
  defaultYear,
  isMonthly,
  seasonComplete,
  seasonPeriods,
  seasons,
  totals,
  valuesByPeriod,
  yearsOf,
  type Season,
} from "./series";
import { type ChartView, type StatisticCardConfig } from "./views";

const TOTAL = "total";

const seasonLabels: Record<Season, MessageKey> = {
  year: "wholeYear",
  winter: "winter",
  spring: "spring",
  summer: "summer",
  autumn: "autumn",
};

/**
 * One statistics card. Its views share the frame, source footer and summary; each view reads one
 * dataset and is drawn as a trend, a ranking, a month profile or a calendar or pair heatmap. New charts are configured in `cards.ts`.
 */
export function StatisticCard({ card }: { card: StatisticCardConfig }) {
  const { t } = useI18n();
  const formats = useChartFormats();
  const { value, decimal, date, monthNames, country } = formats;
  const [viewIndex, setViewIndex] = useState(0);
  const [chosenYear, setYear] = useState<string | null>(null);
  const [season, setSeason] = useState<Season>("year");
  const view = card.views[viewIndex];
  const query = useSeriesTable(view.dataset);
  const table = query.data;

  const ranking = useMemo(() => {
    if (view.kind !== "ranking" || !table || table.series.length === 0) return null;
    const years = yearsOf(table);
    const year = chosenYear && years.includes(chosenYear) ? chosenYear : defaultYear(table);
    const period = view.seasons ? season : "year";
    const prefix = view.prefix ?? "";
    const all = totals(table, seasonPeriods(table, year, period))
      .filter((item) => item.key.startsWith(prefix))
      .map((item) => ({ ...item, key: item.key.slice(prefix.length) }));
    const order = view.order ?? null;
    // A measure's own total ("day-total") or, for tables with one total, the plain "total" series.
    const total = all.find((item) => item.key === TOTAL) ??
      totals(table, seasonPeriods(table, year, period)).find((item) => item.key === TOTAL);
    return {
      years,
      year,
      complete: seasonComplete(table, year, period),
      total: total?.value ?? null,
      items: all
        .filter((item) => item.key !== TOTAL && (order ? order.includes(item.key) : typeof view.labels === "string" || item.key in view.labels))
        .sort((a, b) => (order ? order.indexOf(a.key) - order.indexOf(b.key) : b.value - a.value))
        .slice(0, view.top ?? 12),
    };
  }, [view, table, chosenYear, season]);

  /** Views that can show one year or every year together ("all"): which years exist and which is chosen. */
  const span = useMemo(() => {
    if ((view.kind !== "calendar" && view.kind !== "months" && view.kind !== "matrix") || !table) return null;
    if (table.series.length === 0) return null;
    const years = yearsOf(table);
    const year = chosenYear === ALL_YEARS || (chosenYear && years.includes(chosenYear)) ? chosenYear : ALL_YEARS;
    const covered = view.kind === "months" ? years.slice(0, PROFILE_YEARS) : years;
    const allLabel = t(view.kind === "matrix" ? "allYearsTotal" : "allYearsAverage", {
      from: covered[covered.length - 1],
      to: covered[0],
    });
    return { years, year, allLabel };
  }, [view, table, chosenYear, t]);

  const calendar = useMemo(() => {
    if (view.kind !== "calendar" || !table || !span) return null;
    const days = calendarDays(table, span.year);
    return { year: span.year, days, extremes: extremes(days) };
  }, [view, table, span]);

  /** An average over the years has decimals, the count of one year has none. */
  const calendarAmount = (count: number) =>
    calendar?.year === ALL_YEARS ? decimal.format(count) : value(count, "count");

  const months = useMemo(() => {
    if (view.kind !== "months" || !table || !span) return null;
    const values = monthProfile(table, span.year);
    const sorted = [...values].sort((a, b) => b.value - a.value);
    return { values, most: sorted[0], least: sorted[sorted.length - 1] };
  }, [view, table, span]);

  const matrix = useMemo(() => {
    if (view.kind !== "matrix" || !table || !span) return null;
    return pairMatrix(table, span.year);
  }, [view, table, span]);

  /** The chart of the chosen view; null when the table has nothing to draw. */
  const chart = (view: ChartView, data: SeriesTable): { height: number; option: ChartOption } | null => {
    switch (view.kind) {
      case "months":
        if (!months || months.values.length === 0) return null;
        return { height: 300, option: monthsOption(view, months, formats) };
      case "matrix":
        if (!matrix || matrix.cells.length === 0) return null;
        return { height: 120 + matrix.rows.length * 26, option: matrixOption(view, matrix, formats) };
      case "calendar":
        if (!calendar || calendar.days.length === 0) return null;
        return { height: 380, option: calendarOption(view, calendar.days, calendarAmount, formats) };
      case "ranking":
        if (!ranking || ranking.items.length === 0) return null;
        return { height: 64 + ranking.items.length * 30, option: rankingOption(view, ranking.items, formats) };
      default:
        return { height: 320, option: trendOption(view, data, formats) };
    }
  };
  const state = chartState([query], ([data]) => {
    const drawn = chart(view, data);
    return drawn
      ? { status: "ready", label: t(card.title) + ": " + t(view.label), ...drawn }
      : { status: "empty" };
  });

  const summary = () => {
    if (!table) return undefined;
    if (view.kind === "months") {
      if (!months?.most || !months.least) return undefined;
      return t("monthsExtremes", {
        most: monthNames[months.most.month - 1],
        mostValue: decimal.format(months.most.value),
        least: monthNames[months.least.month - 1],
        leastValue: decimal.format(months.least.value),
      });
    }
    if (view.kind === "matrix") {
      if (!matrix?.topMixed) return undefined;
      return t("topMixedPair", {
        rows: t(view.rowsLabel),
        row: country(matrix.topMixed.row),
        columns: t(view.columnsLabel),
        column: country(matrix.topMixed.column),
        value: value(matrix.topMixed.value, "count"),
      });
    }
    if (view.kind === "calendar") {
      if (!calendar?.extremes) return undefined;
      const { most, least } = calendar.extremes;
      return t("calendarExtremes", {
        most: date(most.month, most.day),
        mostValue: calendarAmount(most.value),
        least: date(least.month, least.day),
        leastValue: calendarAmount(least.value),
      });
    }
    if (view.kind === "ranking") {
      if (!ranking) return undefined;
      const notes = [
        ranking.total !== null && t(view.totalLabel ?? "totalValue", { value: value(ranking.total, view.unit) }),
        !ranking.complete && t("partialPeriod"),
        ranking.items.some((item) => item.lowReliability) && t("lowReliability"),
      ].filter(Boolean);
      return notes.length ? notes.join(". ") : undefined;
    }
    if (view.kind === "stacked") {
      const parts = view.series.map((item) => valuesByPeriod(table, item.key));
      let last = table.periods.length - 1;
      while (last >= 0 && parts.every((values) => values[last] === null)) last--;
      if (last < 0) return undefined;
      const sum = parts.reduce((total, values) => total + (values[last] ?? 0), 0);
      return t("latestTotal", { period: table.periods[last], value: value(sum, view.unit) });
    }
    const first = view.series[0];
    const values = valuesByPeriod(table, first.key);
    let last = values.length - 1;
    while (last >= 0 && values[last] === null) last--;
    if (last < 0) return undefined;
    return t("latestValue", {
      period: table.periods[last],
      series: t(first.label),
      value: value(values[last], view.unit),
    });
  };

  const controls = (
    <>
      {card.views.length > 1 && (
        <SegmentedControl
          label={t("view")}
          value={String(viewIndex)}
          onChange={(index) => setViewIndex(Number(index))}
          options={card.views.map((item, index) => ({ value: String(index), label: t(item.label) }))}
        />
      )}
      {ranking && ranking.years.length > 1 && (
        <select
          className="chart-select"
          aria-label={t("year")}
          value={ranking.year}
          onChange={(event) => setYear(event.target.value)}
        >
          {ranking.years.map((option) => (
            <option key={option} value={option}>
              {option}
            </option>
          ))}
        </select>
      )}
      {span && (
        <select
          className="chart-select"
          aria-label={t("year")}
          value={span.year}
          onChange={(event) => setYear(event.target.value)}
        >
          <option value={ALL_YEARS}>{span.allLabel}</option>
          {span.years.map((option) => (
            <option key={option} value={option}>
              {option}
            </option>
          ))}
        </select>
      )}
      {ranking && view.kind === "ranking" && view.seasons && table && isMonthly(table) && (
        <SegmentedControl
          label={t("season")}
          value={season}
          onChange={setSeason}
          options={seasons.map((option) => ({ value: option, label: t(seasonLabels[option]) }))}
        />
      )}
    </>
  );

  return (
    <ChartCard
      title={t(card.title)}
      description={t(card.description)}
      illustration={card.illustration}
      state={state}
      source={table?.source}
      controls={controls}
      summary={summary()}
    />
  );
}
