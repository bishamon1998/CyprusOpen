import { useState } from "react";
import { InfoPopover } from "../components/InfoPopover";
import { SegmentedControl } from "../components/SegmentedControl";
import { SourceLink } from "../components/SourceLink";
import { useI18n } from "../i18n";
import { bankHolidaysUrl } from "../sources";
import { cyprusToday, type Day, daysBetween, type Holiday, holidays, orthodoxEaster, weekday } from "./holidayDates";

type View = "list" | "calendar";

/** This year's and next year's bank and public service holidays, with the next one highlighted. */
export function Holidays() {
  const { t, language } = useI18n();
  const today = cyprusToday();
  const [year, setYear] = useState(today.year);
  const [view, setView] = useState<View>("list");
  const list = holidays(year);
  const next = holidays(today.year)
    .concat(holidays(today.year + 1))
    .find((holiday) => daysBetween(today, holiday.date) >= 0);
  const weekdaysOff = list.filter((holiday) => ![0, 6].includes(weekday(holiday.date))).length;

  const format = (date: Day, options: Intl.DateTimeFormatOptions) =>
    new Date(Date.UTC(date.year, date.month - 1, date.day)).toLocaleDateString(language, {
      ...options,
      timeZone: "UTC",
    });
  const until = (date: Day) => {
    const days = daysBetween(today, date);
    return new Intl.RelativeTimeFormat(language, { numeric: "auto" }).format(days, "day");
  };

  return (
    <article className="dataset-card tool-card" aria-labelledby="holidays-title">
      <div className="card-heading">
        <h3 id="holidays-title">{t("holidays")}</h3>
      </div>
      <p className="card-description">{t("holidaysDescription")}</p>
      {next && (
        <p className="holiday-next">
          <span>{t("nextHoliday")}</span>
          <strong>{t(next.name)}</strong>
          <span>
            {format(next.date, { weekday: "long", day: "numeric", month: "long" })}, {until(next.date)}
          </span>
        </p>
      )}
      <div className="chart-controls">
        <SegmentedControl
          label={t("holidayYear")}
          value={String(year)}
          options={[today.year, today.year + 1].map((item) => ({ value: String(item), label: String(item) }))}
          onChange={(value) => setYear(Number(value))}
        />
        <SegmentedControl<View>
          label={t("holidayView")}
          value={view}
          options={[
            { value: "list", label: t("holidayViewList") },
            { value: "calendar", label: t("holidayViewCalendar") },
          ]}
          onChange={setView}
        />
      </div>
      {view === "calendar" ? (
        <HolidayCalendar year={year} list={list} today={today} />
      ) : (
        <ol className="holiday-list" aria-label={t("holidaysOf", { year })}>
          {list.map((holiday) => {
            const weekend = [0, 6].includes(weekday(holiday.date));
            const past = year === today.year && daysBetween(today, holiday.date) < 0;
            return (
              <li key={holiday.name} className={(weekend ? "is-weekend" : "") + (past ? " is-past" : "")}>
                <time dateTime={`${holiday.date.year}-${pad(holiday.date.month)}-${pad(holiday.date.day)}`}>
                  <span>{format(holiday.date, { day: "numeric", month: "short" })}</span>
                  <small>{format(holiday.date, { weekday: "short" })}</small>
                </time>
                <span className="holiday-name">
                  {t(holiday.name)}
                  {weekend && <small>{t("onWeekend")}</small>}
                </span>
              </li>
            );
          })}
        </ol>
      )}
      <p className="tool-card-summary">
        {t("holidaysSummary", {
          count: weekdaysOff,
          easter: format(orthodoxEaster(year), { day: "numeric", month: "long" }),
        })}
      </p>
      <div className="info-bar">
        <InfoPopover>
          <p>{t("holidaysSourceNote")}</p>
          <p>{t("holidaysEmployerNote")}</p>
          <SourceLink href={bankHolidaysUrl}>{t("centralBank")}</SourceLink>
        </InfoPopover>
      </div>
    </article>
  );
}

/** Twelve month grids, weeks from Monday, with the holidays marked. */
function HolidayCalendar({ year, list, today }: { year: number; list: Holiday[]; today: Day }) {
  const { t, language } = useI18n();
  const byDate = new Map(list.map((holiday) => [key(holiday.date), holiday]));
  // 2024-01-01 was a Monday.
  const weekdayNames = Array.from({ length: 7 }, (_, index) =>
    new Date(Date.UTC(2024, 0, 1 + index)).toLocaleDateString(language, { weekday: "narrow", timeZone: "UTC" }),
  );

  return (
    <div className="holiday-calendar" role="group" aria-label={t("holidayCalendarOf", { year })}>
      {Array.from({ length: 12 }, (_, monthIndex) => {
        const month = monthIndex + 1;
        const length = new Date(Date.UTC(year, month, 0)).getUTCDate();
        const monthHolidays = list.filter((holiday) => holiday.date.month === month);
        const offset = (weekday({ year, month, day: 1 }) + 6) % 7;
        const title = new Date(Date.UTC(year, monthIndex, 1)).toLocaleDateString(language, {
          month: "long",
          timeZone: "UTC",
        });
        return (
          <section key={month} className="holiday-month" aria-label={title}>
            <h4>{title}</h4>
            <div className="holiday-month-grid">
              {weekdayNames.map((name, index) => (
                <span key={index} className="holiday-weekday" aria-hidden="true">
                  {name}
                </span>
              ))}
              {offset > 0 && <span style={{ gridColumn: `span ${offset}` }} aria-hidden="true" />}
              {Array.from({ length }, (_, dayIndex) => {
                const date = { year, month, day: dayIndex + 1 };
                const holiday = byDate.get(key(date));
                const weekend = [0, 6].includes(weekday(date));
                const className = [
                  "holiday-day",
                  holiday && "is-holiday",
                  weekend && "is-weekend",
                  daysBetween(today, date) === 0 && "is-today",
                  daysBetween(today, date) < 0 && "is-past",
                ]
                  .filter(Boolean)
                  .join(" ");
                return holiday ? (
                  <time key={date.day} className={className} dateTime={key(date)} title={t(holiday.name)}>
                    {date.day}
                    <span className="visually-hidden"> {t(holiday.name)}</span>
                  </time>
                ) : (
                  <span key={date.day} className={className} aria-hidden="true">
                    {date.day}
                  </span>
                );
              })}
            </div>
            {monthHolidays.length > 0 && (
              <ul className="holiday-month-names" aria-hidden="true">
                {monthHolidays.map((holiday) => (
                  <li key={holiday.name}>
                    <b>{holiday.date.day}</b> {t(holiday.name)}
                  </li>
                ))}
              </ul>
            )}
          </section>
        );
      })}
    </div>
  );
}

const key = (date: Day) => `${date.year}-${pad(date.month)}-${pad(date.day)}`;
const pad = (value: number) => String(value).padStart(2, "0");
