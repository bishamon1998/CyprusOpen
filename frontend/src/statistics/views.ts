import { type IllustrationKind } from "../components/Illustration";
import { type MessageKey } from "../locales";
import { type Unit } from "./format";

/** Category labels: message keys, localized country names for ISO codes, or the keys as they are ("<1", "10–14"). */
export type Labels = Record<string, MessageKey> | "countries" | "keys";

/** A trend over time: lines, bars, or bars stacked into a total. */
export type TrendView = {
  kind: "line" | "bar" | "stacked";
  label: MessageKey;
  dataset: string;
  unit: Unit;
  /** `color` overrides the shared palette, e.g. to keep a category recognisable across views. */
  series: { key: string; label: MessageKey; color?: string }[];
};

/** Categories compared for one year (and season, for monthly tables), largest first. */
export type RankingView = {
  kind: "ranking";
  label: MessageKey;
  dataset: string;
  unit: Unit;
  labels: Labels;
  top?: number;
  seasons?: boolean;
  /** Reads only series starting with this prefix (a table holding several measures: "day-DE", "trip-DE"). */
  prefix?: string;
  /** Fixed display order of keys (for ordered groups such as years of marriage); largest first when absent. */
  order?: string[];
  /** Summary for the total series; "Total: {value}" by default. */
  totalLabel?: MessageKey;
};

/** Counts by day of the year (series keys "MM-DD"), drawn as a month × day heatmap. */
export type CalendarView = {
  kind: "calendar";
  label: MessageKey;
  dataset: string;
  /** What one cell counts, e.g. "Births per day". */
  measure: MessageKey;
};

/** Average per day in each month of the year (series keys "01"–"12"), as bars. */
export type MonthsView = {
  kind: "months";
  label: MessageKey;
  dataset: string;
  measure: MessageKey;
};

/** Counts by pair (series keys "row|column", e.g. groom|bride nationality), as a heatmap. */
export type MatrixView = {
  kind: "matrix";
  label: MessageKey;
  dataset: string;
  rowsLabel: MessageKey;
  columnsLabel: MessageKey;
};

export type ChartView = TrendView | RankingView | CalendarView | MonthsView | MatrixView;

export type StatisticCardConfig = {
  id: string;
  title: MessageKey;
  description: MessageKey;
  illustration: IllustrationKind;
  views: ChartView[];
};
