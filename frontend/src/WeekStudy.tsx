import { useState } from "react";
import { ArrowRight, CalendarDays, ChevronDown } from "lucide-react";
import study from "./longIsland.json";
import { duration, type Receipt } from "./model";
import "./week.css";

type Stats = (typeof study.days)[number]["total"];
const names = new Map(
  study.days.flatMap((day) => day.stations.map((s) => [s.id, s.name] as const)),
);
const origins = [...names].sort((a, b) => a[1].localeCompare(b[1], "en-US"));
const number = (n: number) => n.toLocaleString("en-US");
const rate = (free: number, comparable: number) =>
  comparable ? `${((100 * free) / comparable).toFixed(1)}%` : "—";
const pairs = (free: number, comparable: number) =>
  comparable
    ? `${number(free)} of ${number(comparable)} pairs`
    : "No comparable pairs";
const dayFormat = new Intl.DateTimeFormat("en-US", {
  weekday: "short",
  timeZone: "UTC",
});

function scope(origin: string) {
  const days = study.days.map((d) => ({
    date: d.date,
    stations: d.stations.length,
    stats: origin ? d.stations.find((s) => s.id === origin)?.stats : d.total,
  }));
  const included = days.flatMap((d) => (d.stats ? [d.stats] : []));
  const sum = (key: Exclude<keyof Stats, "worst">) =>
    included.reduce((n, stats) => n + stats[key], 0);
  return {
    days,
    starts: sum("solved") + sum("unresolved"),
    unresolved: sum("unresolved"),
    free1: sum("free1"),
    comparable1: sum("comparable1"),
    free5: sum("free5"),
    comparable5: sum("comparable5"),
  };
}
const network = scope("");
const maxSeconds = Math.max(
  ...study.days.flatMap((day) => day.total.worst.map((c) => c.penaltySeconds)),
);
const maxDelay = `${Math.floor(maxSeconds / 3600)} h ${Math.floor((maxSeconds % 3600) / 60)} min ${maxSeconds % 60} s`;

export function StudyHighlight({ onWrapped }: { onWrapped?: () => void }) {
  return (
    <div className="studyHighlight">
      <CalendarDays aria-hidden="true" />
      <span>
        <strong>{number(network.starts)}</strong> simulated LIRR morning starts
        to Times Square. Leaving one minute later cost up to{" "}
        <strong>{maxDelay}</strong> on the schedule.
      </span>
      {onWrapped && (
        <button type="button" onClick={onWrapped}>
          See the week <ArrowRight aria-hidden="true" />
        </button>
      )}
    </div>
  );
}

function Breakdown({ stats }: { stats: Stats }) {
  return (
    <div className="weekBreakdown">
      <p>
        {number(stats.solved)} arrived by 13:00 · {number(stats.unresolved)}{" "}
        unresolved. Free +1 min: {pairs(stats.free1, stats.comparable1)} · Free
        +5 min: {pairs(stats.free5, stats.comparable5)}.
      </p>
      {stats.worst.length ? (
        <>
          <p>
            <strong>Largest observed jump</strong>
            {stats.worst.length > 1 && ` · ${stats.worst.length} tied pairs`}
          </p>
          <ul>
            {stats.worst.map((c) => (
              <li key={`${c.station}:${c.homeAfter}`}>
                <strong>{names.get(c.station)}</strong>
                <span>
                  Leave home {c.homeBefore} → {c.homeAfter}
                </span>
                <span>
                  Arrive {c.arriveBefore} → {c.arriveAfter}
                </span>
              </li>
            ))}
          </ul>
        </>
      ) : stats.comparable1 ? (
        <p>Same arrival for every comparable one-minute pair.</p>
      ) : (
        <p>No one-minute pairs with two known arrivals.</p>
      )}
    </div>
  );
}

export function WeekStudy({ receipt }: { receipt?: Receipt }) {
  const selected =
    receipt?.mode === "scheduled" &&
    receipt.city === "nyc" &&
    receipt.destination === "NYC:TimesSquare" &&
    names.has(receipt.origin)
      ? receipt.origin
      : "";
  const [origin, setOrigin] = useState("");
  const week = origin ? scope(origin) : network;
  return (
    <section className="card weekStudy" aria-label="Long Island schedule study">
      <div className="weekHead">
        <div>
          <p className="weekKicker">MTA schedules · Jan 4–10, 2027</p>
          <h2>Seven mornings to Times Square</h2>
        </div>
        <div className="weekPicker">
          {selected && selected !== origin && (
            <button type="button" onClick={() => setOrigin(selected)}>
              Show {names.get(selected)}
            </button>
          )}
          <select
            aria-label="Study origin"
            value={origin}
            onChange={(event) => setOrigin(event.target.value)}
          >
            <option value="">All {names.size} origins</option>
            {origins.map(([id, name]) => (
              <option key={id} value={id}>
                {name}
              </option>
            ))}
          </select>
        </div>
      </div>
      <p className="weekNote">
        A timetable study, not personal history. Active LIRR stations outside
        Manhattan, leaving home 07:00–08:59 New York time. Fixed walks: 10 min
        to rail and 5 min at the end, regardless of simulator settings.
      </p>
      <div className="weekTotals" aria-live="polite">
        <div>
          <strong>{number(week.starts)}</strong> departures
          <small>{number(week.unresolved)} unresolved by 13:00</small>
        </div>
        <div>
          <strong>{rate(week.free1, week.comparable1)}</strong> free +1 min
          <small>{pairs(week.free1, week.comparable1)}</small>
        </div>
        <div>
          <strong>{rate(week.free5, week.comparable5)}</strong> free +5 min
          <small>{pairs(week.free5, week.comparable5)}</small>
        </div>
      </div>
      <p className="weekNote">
        Free means the same arrival. Rates and largest jumps use only pairs
        where both arrivals are known by 13:00. Open a day for exact times and
        ties.
      </p>
      <div className="weekLabels weekColumns" aria-hidden="true">
        <span>Day</span>
        <span>+1 free</span>
        <span>+5 free</span>
        <span>Biggest +1</span>
      </div>
      {week.days.map(({ date, stations, stats }) => {
        const jump = stats?.worst[0];
        return (
          <details className="weekDay" key={`${origin}:${date}`}>
            <summary className="weekColumns">
              <time dateTime={date}>
                {dayFormat.format(new Date(date))} {Number(date.slice(-2))}
              </time>
              {stats ? (
                <>
                  <span>
                    <span className="weekReader">Free one-minute pairs: </span>
                    {rate(stats.free1, stats.comparable1)}
                  </span>
                  <span>
                    <span className="weekReader">Free five-minute pairs: </span>
                    {rate(stats.free5, stats.comparable5)}
                  </span>
                  <strong>
                    <span className="weekReader">
                      Largest known one-minute jump:{" "}
                    </span>
                    {jump
                      ? `+${duration(jump.penaltySeconds)}`
                      : stats.comparable1
                        ? "0 min"
                        : "—"}
                  </strong>
                </>
              ) : (
                <span className="weekAbsent">Not active</span>
              )}
              <ChevronDown aria-hidden="true" />
            </summary>
            {!origin && <p>{stations} active origins</p>}
            {stats ? (
              <Breakdown stats={stats} />
            ) : (
              <p>Not in this day’s timetable. No departures tested.</p>
            )}
          </details>
        );
      })}
    </section>
  );
}
