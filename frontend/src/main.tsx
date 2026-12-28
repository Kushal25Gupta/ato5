import { createRoot } from "react-dom/client";
import { useEffect, useRef, useState, type ReactNode } from "react";
import {
  AlarmClock,
  ArrowRight,
  CalendarDays,
  Minus,
  Plus,
  CircleHelp,
  Cpu,
  Download,
  Footprints,
  Globe,
  Link2,
  MapPin,
  Moon,
  RotateCcw,
  SlidersHorizontal,
  Sparkles,
  Sun,
  Ticket,
  TrainFront,
  X,
} from "lucide-react";
import "@fontsource-variable/dm-sans";
import "@fontsource-variable/space-grotesk";
import "./styles.css";
import { AdvancedMenu } from "./AdvancedMenu";
import { Appearance } from "./Appearance";
import { ButterflyEffect } from "./Butterfly";
import { Chart } from "./Chart";
import { CommuterRace } from "./CommuterRace";
import { Footer } from "./Footer";
import { HowBuilt } from "./HowBuilt";
import { StudyHighlight } from "./WeekStudy";
import { Ask, type Answer } from "./Ask";
import { SHOW_ASK, SHOW_WORLD } from "./features";
import { Daily } from "./Daily";
import { downloadPickupIcs } from "./ics";
import { LocationPanel, type PanelMode } from "./LocationPanel";
import { RoutePicker } from "./RoutePicker";
import type { CustomRun } from "./CommuteDraft";
import "./finish.css";
import "./planner.css";
import { HistoricalReplay, SwissEstimate } from "./Replay";
import { Skyline } from "./Skyline";
import { CommuteWrapped } from "./Wrapped";
import {
  clock,
  duration,
  isDestinationStop,
  isOriginStop,
  labelDate,
  preset,
  request,
  type ButterflyReceipt,
  type City,
  type Point,
  type Query,
  type Receipt,
} from "./model";

type ViewTab = "simulator" | "daily" | "butterfly" | "wrapped" | "built";

function readInitialTab(): ViewTab {
  if (typeof window === "undefined") return "simulator";
  const raw = new URLSearchParams(window.location.search).get("tab");
  if (
    raw === "simulator" ||
    raw === "daily" ||
    raw === "butterfly" ||
    raw === "wrapped" ||
    raw === "built"
  ) {
    return raw;
  }
  return "simulator";
}

function Walk({
  label,
  seconds,
  update,
}: {
  label: string;
  seconds: number;
  update: (v: number) => void;
}) {
  return (
    <div className="walkAdjust">
      <label htmlFor={`walk-${label.replaceAll(" ", "-")}`}>{label}</label>
      <div>
        <button
          type="button"
          aria-label={`Decrease ${label}`}
          disabled={seconds <= 0}
          onClick={() => update(Math.max(0, seconds - 60))}
        >
          <Minus />
        </button>
        <select
          id={`walk-${label.replaceAll(" ", "-")}`}
          value={seconds}
          onChange={(e) => update(Number(e.target.value))}
        >
          {seconds % 60 !== 0 && (
            <option value={seconds}>{duration(seconds)}</option>
          )}
          {Array.from({ length: 61 }, (_, i) => (
            <option key={i} value={i * 60}>
              {i} min
            </option>
          ))}
        </select>
        <button
          type="button"
          aria-label={`Increase ${label}`}
          disabled={seconds >= 3600}
          onClick={() => update(Math.min(3600, seconds + 60))}
        >
          <Plus />
        </button>
      </div>
    </div>
  );
}
function Trip({ point, label }: { point: Point; label: string }) {
  return (
    <section className="trip">
      <h3>
        {label}{" "}
        <span>
          {clock(point.departure)} <ArrowRight /> {clock(point.arrival)}
        </span>
      </h3>
      {point.legs.map((l, i) => (
        <div className="leg" key={i}>
          <TrainFront />
          <div>
            <strong>
              {l.from} → {l.to}
            </strong>
            <p>
              {clock(l.departure)} – {clock(l.arrival)}
            </p>
          </div>
        </div>
      ))}
      {!point.arrival && <p>No journey by the cutoff.</p>}
    </section>
  );
}
export function Dashboard({
  result,
  index,
  setIndex,
}: {
  result: Receipt;
  index: number;
  setIndex: (i: number) => void;
}) {
  const [step, choose] = useState(() =>
    index === (result.cliff?.index ?? -1) - 1 ? 1 : 5,
  );
  const [initial, resetTo] = useState<number | null>(null);
  const p = result.samples[index],
    later = result.samples[index + step],
    nextOne = result.samples[index + 1],
    cliff = result.cliff;
  const delay =
    p.arrival && later?.arrival
      ? (Date.parse(later.arrival) - Date.parse(p.arrival)) / 1000
      : null;
  const nextOnePenalty =
    p.arrival && nextOne?.arrival
      ? (Date.parse(nextOne.arrival) - Date.parse(p.arrival)) / 1000
      : null;
  const onCliffEdge =
    p.freeMinutes === 0 &&
    !p.lowerBound &&
    nextOnePenalty != null &&
    nextOnePenalty > 0;
  const showOneMinCost =
    p.taxSeconds === null && nextOnePenalty != null && nextOnePenalty > 0;
  const canSnooze5 = Boolean(result.samples[index + 5]);
  const canStep1 = !canSnooze5 && Boolean(nextOne);

  const compare = (i: number) => {
    setIndex(i);
    choose(cliff && i === cliff.index - 1 ? 1 : 5);
    resetTo(null);
  };
  const previous = initial == null ? null : result.samples[initial];
  const changeInArrival =
    previous?.arrival && p.arrival
      ? (Date.parse(p.arrival) - Date.parse(previous.arrival)) / 1000
      : null;
  const title =
    p.freeMinutes == null
      ? "No service"
      : `${p.freeMinutes}${p.lowerBound ? "+" : ""}`;
  return (
    <>
      <div className="dashboard">
        <Chart result={result} index={index} setIndex={compare} />
        <aside className="card receipt" aria-label="Snooze receipt">
          <div className="spread">
            <h2>
              <Ticket />
              Snooze receipt
            </h2>
            <div className="bars" aria-hidden="true" />
          </div>
          <div aria-live="polite" aria-atomic="true">
            <div className="heroNumber">
              {title}
              {p.freeMinutes != null && <span>min</span>}
              <Moon className="moon" />
            </div>
            <p className={onCliffEdge ? "free cliffAlert" : "free"}>
              {p.freeMinutes == null
                ? "No arrival before the cutoff."
                : onCliffEdge
                  ? `1 more minute costs you +${duration(nextOnePenalty)}.`
                  : p.freeMinutes === 0 && !p.lowerBound
                    ? "Your next minute changes your arrival."
                    : p.lowerBound
                      ? "Free within the remaining window."
                      : "Extra time at home, same arrival."}
            </p>
          </div>
          {previous && (
            <p className="impact" role="status">
              {index - initial!} min later from home ·{" "}
              {changeInArrival === null
                ? "No comparison"
                : changeInArrival === 0
                  ? "Same arrival"
                  : `+${duration(changeInArrival)} at arrival`}
            </p>
          )}
          <div className="tear" />
          <dl>
            <div>
              <dt>Leave home</dt>
              <dd>{clock(p.departure)}</dd>
            </div>
            <div>
              <dt>Arrive at destination</dt>
              <dd>{clock(p.arrival)}</dd>
            </div>
            <div>
              <dt>
                {showOneMinCost
                  ? "Cost of 1 more min"
                  : previous
                    ? "Next 5 minutes"
                    : "Cost of 5 more min"}
              </dt>
              <dd
                className={
                  showOneMinCost ? "amber" : p.taxSeconds === 0 ? "green" : ""
                }
              >
                {showOneMinCost
                  ? `+${duration(nextOnePenalty)}`
                  : p.taxSeconds === null
                    ? "Unavailable"
                    : p.taxSeconds === 0
                      ? "No delay"
                      : `+${duration(p.taxSeconds)}`}
              </dd>
            </div>
          </dl>
          <button
            className="snooze"
            disabled={!canSnooze5 && !canStep1}
            onClick={() => {
              resetTo(initial ?? index);
              if (canSnooze5) {
                choose(5);
                setIndex(index + 5);
              } else if (canStep1) {
                choose(1);
                setIndex(index + 1);
              }
            }}
          >
            <AlarmClock />
            {canStep1 ? "Step +1 min" : "Snooze +5 min"}
            <ArrowRight />
          </button>
          <div className="undo">
            {initial != null ? (
              <button
                onClick={() => {
                  setIndex(initial);
                  resetTo(null);
                  choose(5);
                }}
              >
                <RotateCcw />
                Return to {clock(result.samples[initial].departure)}
              </button>
            ) : canStep1 && nextOnePenalty != null && nextOnePenalty > 0 ? (
              `1 minute past ${clock(p.departure)} jumps +${duration(nextOnePenalty)}`
            ) : !canSnooze5 ? (
              "Not enough minutes left to compare."
            ) : !result.fiveMinutes.comparable ? (
              "No complete five-minute comparisons"
            ) : (
              `${result.fiveMinutes.free} of ${result.fiveMinutes.comparable} five-minute snoozes were free`
            )}
          </div>
        </aside>
      </div>
      <section className="card comparison">
        <div className="spread">
          <h2>Compare journeys</h2>
          <div className="tabs">
            {[1, 5].map((v) => (
              <button
                key={v}
                aria-pressed={step === v}
                onClick={() => choose(v)}
              >
                +{v} min
              </button>
            ))}
          </div>
        </div>
        <p className="explain">
          {!later
            ? "Choose an earlier departure to compare both journeys."
            : delay === null
              ? "At least one departure has no journey by the cutoff."
              : delay === 0
                ? "Both departures get you there at the same time."
                : `Leaving ${step} minute${step === 1 ? "" : "s"} later costs ${duration(delay)} at arrival.`}{" "}
          {delay !== null &&
            delay > 0 &&
            p.legs.length > 0 &&
            `You miss the ${clock(p.legs[0].departure)} from ${p.legs[0].from}.`}
        </p>
        <div className="trips">
          <Trip point={p} label="Selected" />
          {later && <Trip point={later} label={`+${step} min`} />}
        </div>
      </section>
    </>
  );
}
function App() {
  const [tab, setTab] = useState<ViewTab>(readInitialTab);
  const [cities, setCities] = useState<City[]>([]);
  const [query, setQuery] = useState<Query>();
  const [data, setData] = useState<Receipt>();
  const [butterfly, setButterfly] = useState<ButterflyReceipt | null>(null);
  const [error, setError] = useState("");
  const [index, setIndex] = useState(0);
  const [settings, setSettings] = useState(false);
  const [reload, retry] = useState(0);
  const [copiedLink, setCopiedLink] = useState(false);
  const [askDelay, setAskDelay] = useState<Answer["delay"]>(null);
  const [raceSelection, setRaceSelection] = useState(0);
  const [icsNote, setIcsNote] = useState("");
  const [locOpen, setLocOpen] = useState<PanelMode | null>(null);
  const [dailyScope, setDailyScope] = useState<"nyc" | "world" | undefined>();
  const [customRun, setCustomRun] = useState<CustomRun | null>(null);
  const previousIndex = useRef(0);
  const pendingAt = useRef<number | null>(null);
  const focusAfterLoad = useRef<string | null>(null);
  const skipNextFetch = useRef(false);
  const dialog = useRef<HTMLDialogElement>(null);
  const city = cities.find((c) => c.id === query?.city);
  const activeCity = customRun?.city ?? city;
  const activeData = customRun?.receipt ?? data;

  useEffect(() => {
    if (skipNextFetch.current) {
      skipNextFetch.current = false;
      return;
    }
    const controller = new AbortController();
    const { signal } = controller;
    setError("");
    setData(undefined);
    if (!query)
      request<City[]>("cities", signal)
        .then((all) => {
          if (signal.aborted) return;
          setCities(all);
          const params = new URLSearchParams(window.location.search);
          const reqCity =
            all.find((c) => c.id === params.get("city")) ?? all[0];
          const base = preset(reqCity);
          const from = params.get("from");
          const to = params.get("to");
          const validFrom = reqCity.stops.some(
            (s) => s.id === from && isOriginStop(s),
          );
          const validTo = reqCity.stops.some(
            (s) => s.id === to && isDestinationStop(s),
          );
          const num = (key: string, fallback: number) => {
            const raw = params.get(key);
            if (raw == null || raw === "") return fallback;
            const n = Number(raw);
            return Number.isInteger(n) && n >= 0 && n <= 3600 ? n : fallback;
          };
          const atRaw = params.get("at");
          if (
            atRaw != null &&
            atRaw !== "" &&
            Number.isInteger(Number(atRaw))
          ) {
            pendingAt.current = Number(atRaw);
          }
          setQuery({
            ...base,
            origin: validFrom ? from! : base.origin,
            destination: validTo ? to! : base.destination,
            accessSeconds: num("in", base.accessSeconds),
            egressSeconds: num("out", base.egressSeconds),
            transferSeconds:
              reqCity.id === "demo"
                ? num("tx", base.transferSeconds)
                : base.transferSeconds,
          });
        })
        .catch((e) => {
          if (!signal.aborted) setError(e.message);
        });
    else
      request<Receipt>("simulations", signal, query)
        .then((r) => {
          if (signal.aborted) return;
          const requested = pendingAt.current;
          pendingAt.current = null;
          if (
            requested != null &&
            requested >= 0 &&
            requested < r.samples.length
          ) {
            setIndex(requested);
          } else {
            // Keep an explicitly shared minute, otherwise start at the last departure before the jump.
            setIndex(r.cliff ? r.cliff.index - 1 : 0);
          }
          setData(r);
        })
        .catch((e) => {
          if (!signal.aborted) setError(e.message);
        });
    return () => controller.abort();
  }, [query, reload]);

  useEffect(() => {
    if (!activeData || !focusAfterLoad.current) return;
    const target = document.querySelector<HTMLElement>(focusAfterLoad.current);
    if (target) {
      target.tabIndex = -1;
      target.focus({ preventScroll: true });
      target.scrollIntoView({ block: "center" });
      focusAfterLoad.current = null;
    }
  }, [tab, activeData]);

  // Keep the browser URL synchronized so every view and departure minute is shareable.
  useEffect(() => {
    if (!query || customRun || typeof window === "undefined") return;
    const params = new URLSearchParams();
    if (tab !== "simulator") params.set("tab", tab);
    params.set("city", query.city);
    params.set("from", query.origin);
    params.set("to", query.destination);
    params.set("at", String(index));
    if (city && query.accessSeconds !== city.accessSeconds)
      params.set("in", String(query.accessSeconds));
    if (city && query.egressSeconds !== city.egressSeconds)
      params.set("out", String(query.egressSeconds));
    if (city?.id === "demo" && query.transferSeconds !== city.transferSeconds)
      params.set("tx", String(query.transferSeconds));
    const next = `?${params.toString()}`;
    if (window.location.search !== next) {
      window.history.replaceState(null, "", next);
    }
  }, [tab, query, index, city, customRun]);

  function change(update: Partial<Query>) {
    setAskDelay(null);
    setCustomRun(null);
    setButterfly(null);
    setData(undefined);
    setIcsNote("");
    const next: Query = {
      city: update.city ?? query!.city,
      origin: update.origin ?? query!.origin,
      destination: update.destination ?? query!.destination,
      accessSeconds: update.accessSeconds ?? query!.accessSeconds,
      egressSeconds: update.egressSeconds ?? query!.egressSeconds,
      transferSeconds: update.transferSeconds ?? query!.transferSeconds,
    };
    setQuery(next);
  }

  function showAnswer(answer: Answer) {
    focusAfterLoad.current = answer.delay ? ".butterfly h2" : ".receipt h2";
    pendingAt.current = answer.index ?? null;
    change(answer.route);
    setAskDelay(answer.delay);
    if (answer.delay) setTab("butterfly");
  }

  function showWeek() {
    focusAfterLoad.current = ".weekStudy h2";
    setTab("wrapped");
  }

  function showEditor(mode: PanelMode) {
    setAskDelay(null);
    setSettings(false);
    setLocOpen(mode);
  }

  function handleCoordinates(r: Receipt) {
    skipNextFetch.current = true;
    setCustomRun(null);
    setButterfly(null);
    setIcsNote("");
    setError("");
    setQuery({
      city: r.city,
      origin: r.origin,
      destination: r.destination,
      accessSeconds: r.accessSeconds,
      egressSeconds: r.egressSeconds,
      transferSeconds: r.transferSeconds,
    });
    setData(r);
    setIndex(r.cliff ? Math.max(0, r.cliff.index - 1) : 0);
    setTab("simulator");
    setLocOpen(null);
  }

  function handleCustomReceipt(run: CustomRun) {
    if (!customRun) previousIndex.current = index;
    setError("");
    setButterfly(null);
    setIcsNote("");
    setCustomRun(run);
    setIndex(run.receipt.cliff ? Math.max(0, run.receipt.cliff.index - 1) : 0);
    setTab("simulator");
    setLocOpen(null);
  }

  function leaveCustom() {
    setCustomRun(null);
    setIcsNote("");
    setIndex(previousIndex.current);
    if (!data) retry(reload + 1);
  }

  function handleImportedCity(imported: City) {
    setIcsNote("");
    setCities((prev) => [
      ...prev.filter((c) => c.id !== imported.id),
      imported,
    ]);
    setCustomRun(null);
    setButterfly(null);
    setData(undefined);
    setQuery(preset(imported));
    setTab("simulator");
    setLocOpen(null);
  }

  function copyShareLink() {
    if (navigator.clipboard?.writeText) {
      navigator.clipboard.writeText(window.location.href).catch(() => {});
    }
    setCopiedLink(true);
    setTimeout(() => setCopiedLink(false), 2000);
  }

  function exportIcs() {
    if (!activeCity || !activeData) return;
    const filename = downloadPickupIcs(activeCity, activeData, index);
    setIcsNote(
      activeCity.id === "delhi"
        ? `Exported ${filename} (note: archived 2025 date — Android app schedules future dates only).`
        : `Exported ${filename} — open it in the ato5 Android app via Review .ics file.`,
    );
  }

  const navItems: { id: ViewTab; label: string; icon: ReactNode }[] = [
    { id: "simulator", label: "Simulator", icon: <AlarmClock /> },
    { id: "daily", label: "Daily", icon: <TrainFront /> },
    { id: "butterfly", label: "Butterfly", icon: <Sparkles /> },
    { id: "wrapped", label: "Wrapped", icon: <CalendarDays /> },
    { id: "built", label: "How it's built", icon: <Cpu /> },
  ];

  return (
    <>
      <header id="top">
        <div className="wrap head">
          <Skyline />
          <nav>
            <div className="brand">
              <img src="/clock.svg" alt="" />
              ato5<span>.</span>
            </div>
            <div className="navActions">
              <Appearance />
              <button
                aria-haspopup="dialog"
                aria-label="How it works"
                className="help"
                onClick={() => dialog.current?.showModal()}
              >
                <CircleHelp />
                <span>How it works</span>
              </button>
            </div>
          </nav>
          <div className="intro">
            <h1>
              Five more minutes<span>?</span>
            </h1>
            <p>
              Leave a minute later. Catch the same train, or miss the connection?
            </p>
          </div>
        </div>
      </header>
      <main className="wrap">
        <nav className="viewNav" aria-label="Main views">
          {navItems.map((item) => (
            <button
              key={item.id}
              type="button"
              aria-current={tab === item.id ? "page" : undefined}
              onClick={() => {
                if (item.id !== "butterfly") setAskDelay(null);
                if (item.id === "daily") setDailyScope(undefined);
                setTab(item.id);
              }}
            >
              {item.icon}
              <span>{item.label}</span>
            </button>
          ))}
        </nav>

        {tab === "built" ? (
          <HowBuilt onWrapped={showWeek} />
        ) : tab === "daily" ? (
          <Daily
            initial={city?.id === "nyc" && !customRun ? query : undefined}
            initialScope={dailyScope}
            onManualFallback={(mode) => {
              setDailyScope(undefined);
              setTab("simulator");
              setLocOpen(mode);
            }}
          />
        ) : (
          <>
            {tab === "simulator" && !error && activeData && activeCity && (
              <CommuterRace
                hero
                city={activeCity}
                receipt={activeData}
                selectedIndex={index}
                onSelect={(i) => {
                  setIndex(i);
                  setRaceSelection((n) => n + 1);
                }}
              />
            )}

            {SHOW_ASK &&
              tab === "simulator" &&
              query &&
              city &&
              activeData &&
              !customRun &&
              !city.imported && (
                <Ask
                  key={JSON.stringify(query)}
                  query={query}
                  city={city}
                  receipt={activeData}
                  onShow={showAnswer}
                />
              )}
            {tab === "simulator" && <StudyHighlight onWrapped={showWeek} />}
            {query && city && (
              <>
                {customRun ? (
                  <div
                    className="card customSummary resolvedBanner"
                    role="region"
                    aria-label="Current custom commute"
                  >
                    <span className="round">
                      <Globe />
                    </span>
                    <div>
                      <small>{customRun.city.name} · My schedule</small>
                      <strong>
                        <bdi>{customRun.city.stops[0].name}</bdi> <ArrowRight />{" "}
                        <bdi>{customRun.city.stops[1].name}</bdi>
                      </strong>
                    </div>
                    <button
                      className="options"
                      aria-haspopup="dialog"
                      onClick={() => showEditor("custom")}
                    >
                      <SlidersHorizontal />
                      Edit commute
                    </button>
                    <button className="backToCity" onClick={leaveCustom}>
                      Back to {city.name}
                    </button>
                  </div>
                ) : (
                  <div className="routeGroup">
                    <div className="card controls">
                      <RoutePicker
                        title="City"
                        icon={<Globe />}
                        items={cities}
                        value={city.id}
                        update={(id) => {
                          setSettings(false);
                          change(preset(cities.find((c) => c.id === id)!));
                        }}
                      />
                      <RoutePicker
                        title="From"
                        icon={<TrainFront />}
                        items={city.stops.filter(isOriginStop)}
                        value={query.origin}
                        exclude={query.destination}
                        update={(origin) => change({ origin })}
                      />
                      <RoutePicker
                        title="To"
                        icon={<MapPin />}
                        items={city.stops.filter(isDestinationStop)}
                        value={query.destination}
                        exclude={query.origin}
                        update={(destination) => change({ destination })}
                      />
                      <button
                        className="options"
                        aria-expanded={settings}
                        onClick={() => setSettings(!settings)}
                      >
                        <SlidersHorizontal />
                        Walk times
                      </button>
                      <AdvancedMenu
                        supportsCoords={Boolean(city.supportsCoords)}
                        onOpen={showEditor}
                        onWorld={
                          SHOW_WORLD
                            ? () => {
                                setDailyScope("world");
                                setTab("daily");
                              }
                            : undefined
                        }
                      />
                    </div>
                  </div>
                )}
                {locOpen && (
                  <LocationPanel
                    mode={locOpen}
                    city={city}
                    query={query}
                    receipt={data}
                    custom={customRun}
                    onCoordinates={handleCoordinates}
                    onCustom={handleCustomReceipt}
                    onImport={handleImportedCity}
                    onClose={() => setLocOpen(null)}
                  />
                )}
                {settings && !customRun && (
                  <section className="card walks">
                    <Footprints />
                    <Walk
                      label="To station"
                      seconds={query.accessSeconds}
                      update={(accessSeconds) => change({ accessSeconds })}
                    />
                    {city.id === "demo" ? (
                      <Walk
                        label="Transfer walk"
                        seconds={query.transferSeconds}
                        update={(transferSeconds) =>
                          change({ transferSeconds })
                        }
                      />
                    ) : (
                      <span>
                        Fixed transfer: {duration(city.transferSeconds)}
                        {city.id === "delhi" &&
                          " at Qutab Minar · 5 min at Rajiv Chowk"}
                        {city.id === "nyc" &&
                          " · Penn: 5 min · Grand Central: 10 min"}
                      </span>
                    )}
                    <Walk
                      label="From station"
                      seconds={query.egressSeconds}
                      update={(egressSeconds) => change({ egressSeconds })}
                    />
                    <button
                      onClick={() =>
                        change({
                          ...preset(city),
                          origin: query.origin,
                          destination: query.destination,
                        })
                      }
                    >
                      Reset walks
                    </button>
                  </section>
                )}
                <div className="meta">
                  <span>
                    <CalendarDays />
                    {labelDate((activeCity ?? city).date)}
                  </span>
                  <span>
                    <Sun />
                    {clock((activeCity ?? city).start)} ·{" "}
                    {(activeCity ?? city).minutes} departures
                  </span>
                  <div className="metaTools">
                    {!customRun && (
                      <button
                        type="button"
                        className="metaBtn"
                        onClick={copyShareLink}
                      >
                        <Link2 />
                        {copiedLink ? "Link copied" : "Copy link"}
                      </button>
                    )}
                    {activeData && (
                      <button
                        type="button"
                        className="metaBtn"
                        onClick={exportIcs}
                      >
                        <Download />
                        Export .ics
                      </button>
                    )}
                    <span className="badge">
                      {customRun
                        ? "Custom schedule · not live"
                        : city.id === "demo"
                          ? "Fictional sample"
                          : city.id === "delhi"
                            ? "Archived timetable · not live"
                            : city.imported
                              ? "Imported GTFS · not live"
                              : "Scheduled · not live"}
                    </span>
                  </div>
                </div>
                {icsNote && (
                  <p role="status" className="icsNote">
                    {icsNote}
                  </p>
                )}
                {!customRun && data?.resolvedLocation && (
                  <div className="resolvedBanner" role="status">
                    <Footprints />
                    <span>
                      <bdi>{data.resolvedLocation.originLabel}</bdi> →{" "}
                      <bdi>{data.resolvedLocation.originStopName}</bdi> ·{" "}
                      {duration(data.accessSeconds)} walk
                    </span>
                    <span>
                      <bdi>{data.resolvedLocation.destinationStopName}</bdi> →{" "}
                      <bdi>{data.resolvedLocation.destinationLabel}</bdi> ·{" "}
                      {duration(data.egressSeconds)} walk
                    </span>
                    <small>Estimated walks, capped at 60 min</small>
                  </div>
                )}
                {(activeCity ?? city).note && (
                  <p className="cityNote">{(activeCity ?? city).note}</p>
                )}
              </>
            )}

            {error ? (
              <div className="card empty" role="alert">
                {error}
                <button onClick={() => retry(reload + 1)}>Try again</button>
              </div>
            ) : activeData && activeCity && query ? (
              <>
                {tab === "simulator" && (
                  <>
                    <Dashboard
                      key={`${activeCity.id}:${activeData.samples.length}:${activeData.samples[0].departure}:${raceSelection}`}
                      result={activeData}
                      index={index}
                      setIndex={setIndex}
                    />
                    {!customRun && city?.id === "zurich" && (
                      <>
                        <SwissEstimate receipt={activeData} index={index} />
                        <HistoricalReplay />
                      </>
                    )}
                  </>
                )}
                {tab === "butterfly" &&
                  (customRun ? (
                    <section className="card s9Panel">
                      <h2>Butterfly Effect</h2>
                      <p>
                        Butterfly single-train delay replay runs on pinned or
                        imported GTFS timetables. Switch back to {city?.name} or
                        import a GTFS <code>.zip</code> to run delay scenarios.
                      </p>
                    </section>
                  ) : (
                    <ButterflyEffect
                      initialDelay={askDelay}
                      query={query}
                      receipt={activeData}
                      onResult={setButterfly}
                    />
                  ))}
                {tab === "wrapped" && (
                  <CommuteWrapped
                    city={activeCity}
                    receipt={activeData}
                    index={index}
                    butterfly={butterfly}
                  />
                )}
              </>
            ) : (
              <div role="status" className="card empty">
                Calculating your morning…
              </div>
            )}
          </>
        )}
      </main>
      <Footer result={tab === "daily" ? undefined : activeData} />
      <dialog ref={dialog} aria-labelledby="how">
        <div className="spread">
          <h2 id="how">How it works</h2>
          <button aria-label="Close" onClick={() => dialog.current?.close()}>
            <X />
          </button>
        </div>
        <p>
          We send one virtual commuter out every minute. Everyone follows the
          same timetable and walking rules. All times are local to the selected
          city.
        </p>
        <p>
          <b>Free minutes</b> are extra minutes at home with the same earliest
          arrival. A plus after the number means we ran out of comparable
          departures.
        </p>
        <p>
          <b>A cliff</b> is a jump in arrival time. Select the biggest cliff to
          see the departures just before and after it, or switch to{" "}
          <b>Butterfly</b> to see what happens when one train runs late.
        </p>
        <p>
          <b>Daily</b> checks New York schedules for now or tomorrow. Fresh
          train updates can change the estimate, not a saved alarm. Simulator
          and Butterfly use saved timetables.
        </p>
        <p>
          Choose Sample town to change the transfer walk, or export any
          departure as an <code>.ics</code> file for the ato5 Android alarm app.
        </p>
      </dialog>
    </>
  );
}
createRoot(document.getElementById("root")!).render(<App />);
