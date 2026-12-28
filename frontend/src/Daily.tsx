import { useEffect, useRef, useState } from "react";
import {
  ArrowRight,
  CalendarDays,
  Download,
  Footprints,
  Globe,
  MapPin,
  RotateCcw,
  TrainFront,
} from "lucide-react";
import { Ask, type Answer } from "./Ask";
import { Chart } from "./Chart";
import { SHOW_ASK, SHOW_WORLD } from "./features";
import { downloadPickupIcs } from "./ics";
import { RoutePicker } from "./RoutePicker";
import { WorldPlanner } from "./WorldPlanner";
import {
  clock,
  duration,
  isDestinationStop,
  isOriginStop,
  labelDate,
  request,
  type City,
  type Query,
  type Receipt,
} from "./model";
import "./daily.css";

export type DailyPlan = {
  city: City;
  receipt: Receipt;
  status: string;
  calculatedAt: string;
  feedTimestamp: string | null;
  scheduleFetchedAt: string | null;
  updatedTrips: number;
  cancelledTrips: number;
  ignoredUpdates: number;
  matchedStarts: number[];
};
type Day = "now" | "tomorrow";
const localTime = new Intl.DateTimeFormat("en-US", {
  timeZone: "America/New_York",
  hour: "numeric",
  minute: "2-digit",
  second: "2-digit",
});
const stamp = (value: string | number) => localTime.format(new Date(value));
const wakeTime = new Intl.DateTimeFormat("en-US", {
  timeZone: "America/New_York",
  hour: "numeric",
  minute: "2-digit",
});
const dayKey = new Intl.DateTimeFormat("en-CA", {
  timeZone: "America/New_York",
  dateStyle: "short",
});
const labels: Record<string, string> = {
  STALE: "Train updates are too old",
  FUTURE: "Invalid update time",
  NO_MATCH: "No matching train updates",
  UNAVAILABLE: "Updates unavailable",
  OFFLINE: "Offline timetable",
  NOT_TODAY: "Tomorrow’s timetable",
};
const defaultRoute: Query = {
  city: "nyc",
  origin: "LI:171",
  destination: "NYC:TimesSquare",
  accessSeconds: 600,
  egressSeconds: 300,
  transferSeconds: 180,
};
function startingRoute(initial?: Query): Query {
  if (
    !initial ||
    initial.origin === "LI:349" ||
    !["NYC:TimesSquare", "LI:237"].includes(initial.destination)
  )
    return defaultRoute;
  return initial;
}

export function lastStart(receipt: Receipt, deadline: string) {
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(deadline)) return -1;
  const cutoff = `${deadline}:00`;
  for (let i = receipt.samples.length - 1; i >= 0; i--) {
    const arrival = receipt.samples[i].arrival;
    if (arrival && arrival.slice(11, 19) <= cutoff) return i;
  }
  return -1;
}

function readInitialScope(): "nyc" | "world" {
  if (!SHOW_WORLD || typeof window === "undefined") return "nyc";
  return new URLSearchParams(window.location.search).get("scope") === "world"
    ? "world"
    : "nyc";
}

export function Daily({
  initial,
  initialScope,
  onManualFallback,
}: {
  initial?: Query;
  initialScope?: "nyc" | "world";
  onManualFallback?: (mode: "custom" | "gtfs") => void;
}) {
  const [scope, setScope] = useState<"nyc" | "world">(
    () => initialScope ?? readInitialScope(),
  );
  const [route, setRoute] = useState(() => startingRoute(initial));
  const [when, setWhen] = useState<Day>("now");
  const [plan, setPlan] = useState<DailyPlan>();
  const [pending, setPending] = useState(false);
  const [reload, refresh] = useState(0);
  const [problem, setProblem] = useState("");
  const [chosen, choose] = useState<string>();
  const [deadline, setDeadline] = useState("09:30");
  const [prep, setPrep] = useState(20),
    [buffer, setBuffer] = useState(5);
  const [message, note] = useState("");
  const [now, tick] = useState(Date.now());
  const result = useRef<HTMLHeadingElement>(null);
  function change(next: Query, day = when) {
    setPlan(undefined);
    choose(undefined);
    setProblem("");
    note("");
    setRoute(next);
    setWhen(day);
  }
  useEffect(() => {
    if (scope !== "nyc") return;
    const controller = new AbortController();
    setPending(true);
    request<DailyPlan>("daily", controller.signal, { route, when })
      .then((p) => {
        if (controller.signal.aborted) return;
        setPlan(p);
        tick(Date.now());
        setProblem("");
      })
      .catch((e) => {
        if (controller.signal.aborted) return;
        setPlan(undefined);
        setProblem(
          e instanceof SyntaxError || e instanceof TypeError
            ? "Could not reach the planner. Check the operator directly."
            : e.message,
        );
      })
      .finally(() => {
        if (!controller.signal.aborted) setPending(false);
      });
    return () => controller.abort();
  }, [route, when, reload, scope]);
  useEffect(() => {
    if (scope !== "nyc") return;
    function check() {
      if (!document.hidden && !document.querySelector("dialog[open]"))
        refresh((n) => n + 1);
    }
    const timer = window.setInterval(check, when === "now" ? 45000 : 900000);
    const ticker = window.setInterval(() => tick(Date.now()), 5000);
    document.addEventListener("visibilitychange", check);
    return () => {
      clearInterval(timer);
      clearInterval(ticker);
      document.removeEventListener("visibilitychange", check);
    };
  }, [when, scope]);
  const tomorrow = when === "tomorrow";
  const receipt = plan?.receipt;
  const pick = receipt?.samples.findIndex((p) => p.departure === chosen) ?? -1;
  const latest = receipt && tomorrow ? lastStart(receipt, deadline) : -1;
  const i = pick >= 0 ? pick : Math.max(0, latest);
  const point = receipt?.samples[i];
  const dated = plan && Date.parse(plan.calculatedAt);
  const expired =
    dated != null &&
    (now - dated > (tomorrow ? 16 * 60 : 65) * 1000 ||
      now - dated < -60000 ||
      dayKey.format(now) !== dayKey.format(dated));
  const stale =
    plan?.feedTimestamp && now - Date.parse(plan.feedTimestamp) > 60000;
  const partial = plan?.status === "PARTIAL" && !expired && !stale;
  const match = partial && plan.matchedStarts.includes(i);
  const wake = point
    ? Date.parse(point.departure) - (prep + buffer) * 60000
    : 0;
  const passed = !tomorrow && point && Date.parse(point.departure) <= now;
  const valid = point?.arrival && (!tomorrow || pick >= 0 || latest >= 0);
  const canExport =
    valid &&
    tomorrow &&
    plan?.scheduleFetchedAt &&
    !expired &&
    wake > now &&
    !pending;
  function show(a: Answer) {
    const current = receipt?.samples.find((p) => p.departure === a.departure);
    if (!current || current.arrival !== a.arrival) {
      note("The timetable changed. Refresh and ask again.");
      return;
    }
    choose(current.departure);
    note("");
    result.current?.focus();
  }
  return (
    <section className="daily" aria-label="Daily commute planner">
      {SHOW_WORLD && (
      <div className="worldScopeBar">
        <div className="worldScopeTabs" role="group" aria-label="Daily data source">
          <button
            type="button"
            aria-pressed={scope === "nyc"}
            onClick={() => setScope("nyc")}
          >
            <TrainFront />
            New York · MTA Live
          </button>
          <button
            type="button"
            aria-pressed={scope === "world"}
            onClick={() => setScope("world")}
          >
            <Globe />
            Any city · Bus &amp; train
          </button>
        </div>
        <span className="scopeMeta">
          {scope === "world"
            ? "Open timetables · Coverage varies by route"
            : "LIRR updates when available · Subway schedule only"}
        </span>
      </div>
      )}
      {scope === "world" ? (
        <WorldPlanner onManualFallback={onManualFallback} />
      ) : (
        <>
          <div className="card dayControls">
        <div className="spread">
          <div>
            <small>New York · LIRR</small>
            <h2>Plan your departure</h2>
          </div>
          <div className="tabs">
            {(["now", "tomorrow"] as const).map((day) => (
              <button
                type="button"
                key={day}
                aria-pressed={when === day}
                onClick={() => {
                  if (day !== when) change(route, day);
                }}
              >
                {day === "now" ? "Now" : "Tomorrow"}
              </button>
            ))}
          </div>
        </div>
        <p className="dayIntro">
          {tomorrow
            ? "Test 7:00–8:59 AM home departures using tomorrow’s schedule. Live delays can’t predict tomorrow’s wake-up."
            : "Compare upcoming starts with the latest available rail updates. The subway leg follows the timetable."}
        </p>
        {plan && (
          <div className="controls dailyFields">
            <RoutePicker
              title="From"
              icon={<TrainFront />}
              items={plan.city.stops.filter(isOriginStop)}
              value={route.origin}
              update={(origin) => change({ ...route, origin })}
            />
            <RoutePicker
              title="To"
              icon={<MapPin />}
              items={plan.city.stops.filter(isDestinationStop)}
              value={route.destination}
              update={(destination) => change({ ...route, destination })}
            />
          </div>
        )}
        <div className="dayInputs">
          {tomorrow && (
            <label>
              Arrive by
              <input
                type="time"
                value={deadline}
                onChange={(e) => {
                  setDeadline(e.target.value);
                  choose(undefined);
                  note("");
                }}
              />
            </label>
          )}
          {(["accessSeconds", "egressSeconds"] as const).map((k) => (
            <label key={k}>
              {k === "accessSeconds" ? "Walk in" : "Walk out"}
              <select
                value={route[k]}
                onChange={(e) =>
                  change({ ...route, [k]: Number(e.target.value) })
                }
              >
                {[
                  ...new Set([
                    route[k],
                    ...Array.from({ length: 61 }, (_, j) => j * 60),
                  ]),
                ]
                  .sort((a, b) => a - b)
                  .map((s) => (
                    <option value={s} key={s}>
                      {duration(s)}
                    </option>
                  ))}
              </select>
            </label>
          ))}
          {tomorrow &&
            (
              [
                ["Get ready", prep, setPrep],
                ["Safety buffer", buffer, setBuffer],
              ] as const
            ).map(([title, value, update]) => (
              <label key={title}>
                {title}
                <select
                  value={value}
                  onChange={(e) => {
                    update(Number(e.target.value));
                    note("");
                  }}
                >
                  {Array.from({ length: 120 }, (_, j) => (
                    <option key={j} value={j + 1}>
                      {j + 1} min
                    </option>
                  ))}
                </select>
              </label>
            ))}
          <button
            type="button"
            className="s9Secondary"
            disabled={pending}
            onClick={() => refresh((n) => n + 1)}
          >
            <RotateCcw />
            {pending ? "Checking…" : "Refresh"}
          </button>
        </div>
        {problem && (
          <p role="alert">
            {problem}{" "}
            <button
              type="button"
              onClick={() => {
                change({ ...defaultRoute });
                refresh((n) => n + 1);
              }}
            >
              Reset route
            </button>
          </p>
        )}
        {pending && !plan && (
          <p role="status">Checking MTA schedules and service dates…</p>
        )}
      </div>
      {plan && receipt && point && (
        <>
          <div className="daySource">
            <span>
              <CalendarDays /> {labelDate(plan.city.date)} · New York time
            </span>
            <strong>
              {expired || (stale && plan.status === "PARTIAL")
                ? "Old estimate · refresh before relying on it"
                : partial
                  ? "Partial LIRR updates"
                  : `${labels[plan.status] ?? "No updates"} · Schedule only`}
            </strong>
          </div>
          <div className="dayGrid">
            <section className="dailyResult card">
              <h2 ref={result} tabIndex={-1}>
                {!valid
                  ? "No matching arrival"
                  : tomorrow && pick < 0
                    ? "Latest tested start"
                    : passed
                      ? "Start time has passed"
                      : "Selected start"}
              </h2>
              {valid ? (
                <>
                  <div className="dayTimes">
                    <div>
                      <small>Leave home</small>
                      <strong>{clock(point.departure)}</strong>
                    </div>
                    <ArrowRight />
                    <div>
                      <small>Arrive</small>
                      <strong>{clock(point.arrival)}</strong>
                    </div>
                  </div>
                  {tomorrow && (
                    <p>
                      <b>Wake preview: {wakeTime.format(wake)}</b> · {prep} min
                      to get ready + {buffer} min buffer.{" "}
                      {latest !== i && "This is a manually selected departure."}
                    </p>
                  )}
                  {tomorrow &&
                    point.arrival &&
                    point.arrival.slice(11, 19) > deadline + ":00" && (
                      <p>This start misses your deadline.</p>
                    )}
                  {!tomorrow && (
                    <p>
                      {match
                        ? "A train in this journey has an update. Not every stop is confirmed."
                        : "No fresh timing confirmed for this journey. Treat it as an estimate."}
                    </p>
                  )}
                  <div className="dayTrips">
                    {point.legs.map((leg, j) => (
                      <div key={j}>
                        <TrainFront />
                        <div>
                          <b>
                            {leg.from} → {leg.to}
                          </b>
                          <br />
                          {clock(leg.departure)} – {clock(leg.arrival)}
                        </div>
                      </div>
                    ))}
                  </div>
                  <p>
                    <Footprints /> {duration(route.accessSeconds)} to rail ·{" "}
                    {duration(route.egressSeconds)} after arrival
                  </p>
                  {tomorrow && (
                    <>
                      <button
                        type="button"
                        className="snooze"
                        disabled={
                          !canExport ||
                          !deadline ||
                          !point.arrival ||
                          point.arrival.slice(11, 19) > deadline + ":00"
                        }
                        onClick={() => {
                          if (
                            !canExport ||
                            wake <= Date.now() ||
                            dayKey.format(Date.now()) !==
                              dayKey.format(Date.parse(plan.calculatedAt))
                          )
                            return;
                          downloadPickupIcs(plan.city, receipt, i);
                          note(
                            "Departure exported, not an alarm. In Android import this event, set walk to zero and match the prep and buffer before confirming.",
                          );
                        }}
                      >
                        <Download />
                        Export departure for Android
                      </button>
                      <p>
                        {!plan.scheduleFetchedAt
                          ? "Export needs a freshly fetched timetable. "
                          : ""}
                        No alarm has been set. Confirm on your phone and keep a
                        backup.
                      </p>
                    </>
                  )}
                </>
              ) : (
                <p>
                  {tomorrow
                    ? "No tested departure meets this deadline. Try a different time or check the operator."
                    : "No journey found before the cutoff. This doesn’t prove there is no service."}
                </p>
              )}
              {pick >= 0 && (
                <button
                  className="dayReset"
                  onClick={() => {
                    choose(undefined);
                    note("");
                  }}
                >
                  Return to {tomorrow ? "deadline result" : "next departure"}
                </button>
              )}
              <div role="status">{message}</div>
            </section>
            <Chart
              index={i}
              result={receipt}
              setIndex={(index) => {
                choose(receipt.samples[index].departure);
                note("");
              }}
            />
          </div>
          <div className="dayFacts">
            <p>
              Calculated {stamp(plan.calculatedAt)} ·{" "}
              {plan.scheduleFetchedAt
                ? `Schedule fetched ${new Date(plan.scheduleFetchedAt).toLocaleString("en-US", { timeZone: receipt.zone })}`
                : "Saved schedule; not refreshed online"}
              .{" "}
              {plan.feedTimestamp && `Rail feed: ${stamp(plan.feedTimestamp)}.`}{" "}
              Data obtained from MTA and served by ato5; may lag or change.
            </p>
            <details>
              <summary>What’s verified?</summary>
              <p>
                {tomorrow
                  ? "No real-time overlay for tomorrow."
                  : `Across the rail network: ${plan.updatedTrips} trains updated, ${plan.cancelledTrips} cancellations applied, ${plan.ignoredUpdates} updates not used. Updates over 60 seconds old are excluded at calculation time. Refreshes about every 45 seconds while visible.`}{" "}
                Missing updates do not mean on time.
              </p>
              <p>
                Ten-minute Grand Central and five-minute Penn subway
                connections, three-minute rail changes. Cutoff{" "}
                {clock(receipt.cutoff)}. Only selected subway links. Check{" "}
                <a
                  href="https://www.mta.info/"
                  target="_blank"
                  rel="noreferrer"
                >
                  MTA service information
                </a>{" "}
                before leaving.
              </p>
              {receipt.sources.map((s) => (
                <p key={s.name}>
                  {s.name === "LI" ? "LIRR" : "Subway"} · {s.version}
                </p>
              ))}
            </details>
          </div>
          {SHOW_ASK && (
          <Ask
            key={`${plan.city.date}:${when}:${JSON.stringify(route)}`}
            query={route}
            city={plan.city}
            receipt={receipt}
            daily={{
              when,
              deadline: tomorrow
                ? deadline
                : receipt.samples.at(-1)!.departure.slice(11, 16),
            }}
            onShow={show}
          />
          )}
        </>
      )}
        </>
      )}
    </section>
  );
}
