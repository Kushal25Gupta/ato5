import { useEffect, useRef, useState } from "react";
import {
  AlertTriangle,
  ArrowRight,
  Bus,
  CalendarDays,
  CarTaxiFront,
  Compass,
  Download,
  Footprints,
  Globe,
  Ship,
  SlidersHorizontal,
  TrainFront,
  TramFront,
  Upload,
} from "lucide-react";
import { Chart } from "./Chart";
import { downloadPickupIcs } from "./ics";
import { clock, duration, labelDate, request } from "./model";
import {
  computePointRescue,
  canExport,
  expired,
  type WorldPlan,
  type WorldStatus,
} from "./worldRescue";
import "./world.css";

import {
  WorldPlaces,
  blankPins,
  resolveRoute,
  type Pins,
  type Place as SelectedPlace,
  type SearchRoute,
} from "./WorldPlaces";

type PresetRoute = {
  name: string;
  origin: SelectedPlace;
  destination: SelectedPlace;
  deadline: string;
};

const QUICK_ROUTES: PresetRoute[] = [
  {
    name: "Potsdam → Berlin",
    origin: {
      label: "Potsdam Hbf",
      subtitle: "Potsdam, Brandenburg, Germany",
      lat: 52.3917,
      lon: 13.0668,
      zone: "Europe/Berlin",
    },
    destination: {
      label: "Berlin Alexanderplatz",
      subtitle: "Berlin, Germany",
      lat: 52.5215,
      lon: 13.4112,
      zone: "Europe/Berlin",
    },
    deadline: "08:30",
  },
  {
    name: "Winterthur → Zürich",
    origin: {
      label: "Winterthur",
      subtitle: "Zürich, Switzerland",
      lat: 47.5003,
      lon: 8.7239,
      zone: "Europe/Zurich",
    },
    destination: {
      label: "Zürich, Paradeplatz",
      subtitle: "Zürich, Switzerland",
      lat: 47.3698,
      lon: 8.5389,
      zone: "Europe/Zurich",
    },
    deadline: "08:30",
  },
];

function legIcon(trip: string) {
  if (trip === "Walk") return <Footprints aria-hidden="true" />;
  const lower = trip.toLowerCase();
  if (lower.startsWith("bus") || lower.startsWith("coach")) return <Bus />;
  if (lower.startsWith("tram")) return <TramFront />;
  if (lower.startsWith("ferry")) return <Ship />;
  return <TrainFront />;
}

type Draft = {
  route: SearchRoute;
  pins: Pins;
  showCoords: boolean;
  when: "now" | "tomorrow" | "date";
  travelDate: string;
  startTime: string;
  deadline: string;
  prep: number;
  buffer: number;
  cabOverride: string;
};

const initialDraft: Draft = {
  route: QUICK_ROUTES[0],
  pins: blankPins,
  showCoords: false,
  when: "tomorrow",
  travelDate: "",
  startTime: "07:00",
  deadline: QUICK_ROUTES[0].deadline,
  prep: 20,
  buffer: 5,
  cabOverride: "",
};

export function WorldPlanner({
  onManualFallback,
}: {
  onManualFallback?: (mode: "custom" | "gtfs") => void;
}) {
  const [status, setStatus] = useState<WorldStatus | null>(null);
  const [draft, setDraft] = useState(initialDraft);
  const {
    route,
    pins,
    showCoords,
    when,
    travelDate,
    startTime,
    deadline,
    prep,
    buffer,
    cabOverride,
  } = draft;
  const [cabFare, setCabFare] = useState("");
  const active = useRef<AbortController | null>(null);
  const locations = resolveRoute(route, showCoords ? pins : null);
  const [plan, setPlan] = useState<WorldPlan | null>(null);
  const [index, setIndex] = useState(0);
  const [pending, setPending] = useState(false);
  const [problem, setProblem] = useState("");
  const [icsNote, setIcsNote] = useState("");
  const [now, tick] = useState(Date.now);
  useEffect(() => {
    if (!plan) return;
    const update = () => tick(Date.now());
    const timer = window.setInterval(update, 5000);
    document.addEventListener("visibilitychange", update);
    return () => {
      window.clearInterval(timer);
      document.removeEventListener("visibilitychange", update);
    };
  }, [plan]);
  function select(index: number) {
    setIndex(index);
    setIcsNote("");
  }

  useEffect(() => {
    const controller = new AbortController();
    request<WorldStatus>("world/status", controller.signal)
      .then((s) => {
        if (!controller.signal.aborted) setStatus(s);
      })
      .catch(() => {
        if (!controller.signal.aborted)
          setProblem("Could not check timetable availability. Please reload.");
      });
    return () => {
      controller.abort();
      active.current?.abort();
    };
  }, []);

  function invalidate() {
    active.current?.abort();
    setPlan(null);
    setPending(false);
    setProblem("");
    setIcsNote("");
  }

  function edit(patch: Partial<Draft>) {
    invalidate();
    if (patch.route || patch.pins || patch.showCoords !== undefined) {
      setCabFare("");
      patch = { ...patch, cabOverride: "" };
    }
    setDraft({ ...draft, ...patch });
  }

  async function runSimulation(next: Draft) {
    invalidate();
    const places = resolveRoute(next.route, next.showCoords ? next.pins : null);
    if (!places || !status?.enabled) return;
    if (next.when === "date" && !next.travelDate) {
      setProblem("Choose your travel date.");
      return;
    }
    if (next.when !== "now" && !next.startTime) {
      setProblem("Choose a start time.");
      return;
    }
    const cab = next.cabOverride.trim() ? Number(next.cabOverride) : null;
    if (cab !== null && (!Number.isInteger(cab) || cab < 1 || cab > 360)) {
      setProblem(
        "Enter a whole cab time from 1 to 360 minutes, or leave it blank.",
      );
      return;
    }
    const controller = new AbortController();
    active.current = controller;
    setPending(true);
    try {
      const result = await request<WorldPlan>(
        "world/simulate",
        controller.signal,
        {
          ...places,
          when: next.when,
          date: next.when === "date" ? next.travelDate : null,
          startTime: next.when === "now" ? null : next.startTime,
          windowMinutes: 120,
          deadline: next.deadline || null,
          prepMinutes: next.prep,
          bufferMinutes: next.buffer,
          cabMinutesOverride: cab,
        },
      );
      if (controller.signal.aborted) return;
      tick(Date.now());
      setPlan(result);
      setIndex(
        result.wake.latestSafeIndex ??
          Math.max(0, (result.receipt.cliff?.index ?? 1) - 1),
      );
    } catch (e) {
      if (!controller.signal.aborted)
        setProblem(
          e instanceof Error
            ? e.message
            : "Could not load schedules. Try again.",
        );
    } finally {
      if (!controller.signal.aborted) setPending(false);
    }
  }

  function pickPreset(preset: PresetRoute) {
    const next = {
      ...initialDraft,
      route: preset,
      deadline: preset.deadline,
      prep,
      buffer,
    };
    setDraft(next);
    setCabFare("");
    void runSimulation(next);
  }

  const disabled = !status?.enabled;
  const activePoint = plan?.receipt.samples[index];
  const pointRescue =
    plan != null ? computePointRescue(plan.receipt, plan.road, index) : null;
  const stale = plan && expired(plan, now, when === "now");
  const target =
    plan &&
    plan.quality.verdict === "TIMETABLE" &&
    plan.wake.latestSafeIndex === index &&
    plan.wake.meetsDeadline;
  const wake =
    target &&
    !stale &&
    when !== "now" &&
    plan?.wake.wakeUp &&
    Date.parse(plan.wake.wakeUp) > now
      ? plan.wake.wakeUp
      : null;
  const exportable = !!plan && !!wake && canExport(plan, index, now);
  const fallback = onManualFallback && (
    <div className="qualityFallbacks">
      <button
        className="worldTextBtn"
        type="button"
        aria-haspopup="dialog"
        onClick={() => onManualFallback("custom")}
      >
        <SlidersHorizontal aria-hidden="true" /> Enter bus/train times manually
      </button>
      <button
        className="worldTextBtn"
        type="button"
        aria-haspopup="dialog"
        onClick={() => onManualFallback("gtfs")}
      >
        <Upload aria-hidden="true" /> Upload official GTFS .zip
      </button>
    </div>
  );
  const cliffIndex = plan?.receipt.cliff?.index ?? null;
  const roadBand =
    plan && plan.road.source !== "UNAVAILABLE" && plan.road.fastSeconds > 0
      ? {
          pickupSeconds: plan.road.pickupSeconds,
          fastSeconds: plan.road.fastSeconds,
          slowSeconds: plan.road.slowSeconds,
        }
      : null;

  return (
    <section className="daily" aria-label="Worldwide bus and train planner">
      <div className="card dayControls">
        <div className="spread">
          <div>
            <small>Any city or town · Open timetables via Transitous</small>
            <h2>When should I leave?</h2>
          </div>
          <div className="tabs">
            {(
              [
                ["now", "Now"],
                ["tomorrow", "Tomorrow"],
                ["date", "Pick date"],
              ] as const
            ).map(([k, lbl]) => (
              <button
                type="button"
                key={k}
                aria-pressed={when === k}
                onClick={() => {
                  if (k !== when)
                    edit({
                      when: k,
                      deadline: k === "now" ? "" : deadline || "08:30",
                    });
                }}
              >
                {lbl}
              </button>
            ))}
          </div>
        </div>
        <p className="dayIntro">
          Compare two hours of departure times where timetables are available.
          All times use the origin’s time zone. Transitous receives search text
          as you type and route coordinates when you run a trip. Use public
          stops, not private addresses.
        </p>

        <div className="worldQuickRow">
          <small>Try tomorrow:</small>
          {QUICK_ROUTES.map((q) => (
            <button
              type="button"
              key={q.name}
              className="worldChip"
              disabled={disabled}
              onClick={() => pickPreset(q)}
            >
              <Globe />
              {q.name}
            </button>
          ))}
        </div>

        <WorldPlaces
          route={route}
          pins={showCoords ? pins : null}
          disabled={disabled}
          changeRoute={(route) => edit({ route })}
          changePins={(pins) => edit({ pins })}
        />
        {!disabled && !locations && (
          <p role="status">
            {showCoords
              ? "Enter both pins and the origin’s IANA time zone. Latitude must be within ±90°, longitude within ±180°."
              : "Select both places from the suggestions, or use coordinates and a time zone."}
          </p>
        )}

        <div className="dayInputs">
          {when === "date" && (
            <label>
              Date
              <input
                type="date"
                value={travelDate}
                onChange={(e) => edit({ travelDate: e.target.value })}
              />
            </label>
          )}
          {when !== "now" && (
            <label>
              Window starts
              <input
                type="time"
                value={startTime}
                onChange={(e) => edit({ startTime: e.target.value })}
              />
            </label>
          )}
          <label>
            Arrive by
            <input
              type="time"
              value={deadline}
              onChange={(e) => edit({ deadline: e.target.value })}
            />
          </label>
          <label>
            Get ready
            <select
              value={prep}
              onChange={(e) => edit({ prep: Number(e.target.value) })}
            >
              {[5, 10, 15, 20, 25, 30, 40, 45, 60, 75, 90].map((m) => (
                <option key={m} value={m}>
                  {m} min
                </option>
              ))}
            </select>
          </label>
          <label>
            Safety buffer
            <select
              value={buffer}
              onChange={(e) => edit({ buffer: Number(e.target.value) })}
            >
              {[0, 3, 5, 10, 15, 20, 30].map((m) => (
                <option key={m} value={m}>
                  {m} min
                </option>
              ))}
            </select>
          </label>
          <label>
            Cab time (optional min)
            <input
              type="number"
              min={1}
              max={360}
              placeholder="Auto (OSM)"
              value={cabOverride}
              onChange={(e) => edit({ cabOverride: e.target.value })}
            />
          </label>
          <label>
            Your cab fare (optional)
            <input
              type="text"
              maxLength={24}
              placeholder="e.g. €28 or ₹350"
              value={cabFare}
              onChange={(e) => setCabFare(e.target.value)}
            />
          </label>
        </div>

        <div className="worldSubmitRow">
          <button
            type="button"
            className="worldRunBtn"
            disabled={pending || disabled || !locations}
            onClick={() => void runSimulation(draft)}
          >
            <Compass />
            {pending
              ? "Fetching bus & train timetables…"
              : "Simulate bus & train cliffs"}
          </button>
          <button
            type="button"
            className="worldTextBtn"
            aria-pressed={showCoords}
            onClick={() => edit({ showCoords: !showCoords })}
          >
            <SlidersHorizontal />
            {showCoords ? "Search by place" : "Coordinates & zone"}
          </button>
        </div>

        {status && disabled && (
          <p role="alert">
            Online Transitous lookups are disabled on this server. Start with{" "}
            <code>ATO5_TRANSITOUS_ENABLED=true</code>, or enter a manual
            schedule below.
          </p>
        )}
        {problem && <p role="alert">{problem}</p>}
        {((status && disabled) || problem) && fallback}
        <div role="status" className="sr">
          {pending
            ? "Checking transit options…"
            : plan
              ? `Results for ${plan.city.name}. ${plan.quality.warnings.join(" ")}`
              : ""}
        </div>
      </div>

      {plan && (
        <>
          <div
            className={`qualityBanner verdict-${plan.quality.verdict}`}
            role="region"
            aria-label="Feed coverage and data quality"
          >
            <div className="qualityHead">
              <span className="qualityBadge">
                {plan.quality.verdict !== "TIMETABLE" && (
                  <AlertTriangle aria-hidden="true" />
                )}
                {plan.quality.verdict === "TIMETABLE"
                  ? "Timetable estimate"
                  : plan.quality.verdict === "LIMITED"
                    ? "Limited coverage · comparison only"
                    : plan.quality.verdict === "POOR"
                      ? "Unreliable local coverage"
                      : "No usable journey returned"}
              </span>
              <span style={{ fontSize: 13, color: "var(--muted)" }}>
                <CalendarDays
                  style={{ verticalAlign: "middle", marginRight: 5 }}
                />
                {labelDate(plan.city.date)} · {plan.city.zone}
                {plan.cached ? " · cached" : ""}
                {plan.quality.liveTripsCount > 0
                  ? ` · ${plan.quality.liveTripsCount} options marked updated by the provider`
                  : " · schedule only"}
              </span>
            </div>
            {plan.quality.warnings.length > 0 && (
              <ul>
                {plan.quality.warnings.map((w, idx) => (
                  <li key={idx}>{w}</li>
                ))}
              </ul>
            )}
            <p className="rescueNote">
              Fetched{" "}
              {new Date(plan.fetchedAt).toLocaleString(undefined, {
                timeZone: plan.city.zone,
              })}{" "}
              · Journey options can be incomplete. Check the operator before
              travelling.
            </p>
            {plan.quality.verdict !== "TIMETABLE" && fallback}
            {stale && (
              <p role="alert">
                This estimate expired. Run the simulation again.
              </p>
            )}
          </div>

          {!stale &&
            plan.rescue &&
            (plan.quality.verdict === "TIMETABLE" ||
              plan.quality.verdict === "LIMITED") && (
              <div className="dayGrid">
                <section className="dailyResult card">
                  <h2>
                    {target
                      ? "Latest tested start for your deadline"
                      : "Selected departure"}
                  </h2>

                  {activePoint && activePoint.arrival ? (
                    <>
                      {wake && (
                        <div className="wakeHero">
                          <small>
                            Wake preview · {labelDate(wake.slice(0, 10))} ·{" "}
                            {plan.city.zone}
                          </small>
                          <strong>{clock(wake)}</strong>
                          <div
                            style={{
                              fontSize: 13,
                              color: "#cbdcf0",
                              marginTop: 4,
                            }}
                          >
                            {prep} min get ready + {buffer} min safety buffer
                            before {clock(activePoint.departure)} departure
                          </div>
                        </div>
                      )}

                      <div className="dayTimes">
                        <div>
                          <small>Leave home</small>
                          <strong>{clock(activePoint.departure)}</strong>
                        </div>
                        <ArrowRight />
                        <div>
                          <small>Arrive</small>
                          <strong>{clock(activePoint.arrival)}</strong>
                        </div>
                      </div>

                      {target && !wake && when !== "now" && (
                        <p>The wake-up time has passed. Choose a later trip.</p>
                      )}
                      {deadline &&
                        plan.wake.meetsDeadline &&
                        (activePoint.marginSeconds ?? 0) < 0 && (
                          <p>This departure misses your deadline.</p>
                        )}
                      {deadline &&
                        plan.quality.verdict === "TIMETABLE" &&
                        !plan.wake.meetsDeadline && (
                          <p>
                            <b>No tested transit arrival makes {deadline}.</b>{" "}
                            {plan.wake.cabCanRescueDeadline &&
                            plan.wake.cabRescueLeaveBy
                              ? `An estimated cab leaving by ${clock(plan.wake.cabRescueLeaveBy)} may still make it.`
                              : "Try an earlier departure window."}
                          </p>
                        )}

                      {activePoint.freeMinutes != null && (
                        <p>
                          {activePoint.freeMinutes === 0 &&
                          !activePoint.lowerBound
                            ? "Cliff edge: sleeping 1 more minute delays your arrival."
                            : `You have ${activePoint.freeMinutes}${activePoint.lowerBound ? "+" : ""} free minute${activePoint.freeMinutes === 1 ? "" : "s"} before this arrival jumps.`}
                        </p>
                      )}

                      <div className="dayTrips">
                        {activePoint.legs.map((leg, j) => (
                          <div key={j}>
                            {legIcon(leg.trip)}
                            <div>
                              <b>
                                <bdi>{leg.trip}</bdi>
                                {leg.trip === "Walk" &&
                                  ` · ${duration((Date.parse(leg.arrival) - Date.parse(leg.departure)) / 1000)}`}
                              </b>
                              <br />
                              <bdi>{leg.from}</bdi> → <bdi>{leg.to}</bdi> (
                              {clock(leg.departure)} – {clock(leg.arrival)})
                            </div>
                          </div>
                        ))}
                      </div>

                      {wake && buffer === 0 && (
                        <p>
                          Android needs at least one minute of safety buffer for
                          export.
                        </p>
                      )}
                      {exportable && (
                        <button
                          type="button"
                          className="snooze"
                          onClick={() => {
                            if (!canExport(plan, index, Date.now())) {
                              tick(Date.now());
                              return;
                            }
                            const file = downloadPickupIcs(
                              plan.city,
                              plan.receipt,
                              index,
                            );
                            setIcsNote(
                              `Exported ${file}. No alarm set. Import in the ato5 Android app, set extra walk to 0, and match your ${prep}m prep + ${buffer}m buffer.`,
                            );
                          }}
                        >
                          <Download />
                          Export departure for Android
                        </button>
                      )}
                      {icsNote && <p role="status">{icsNote}</p>}
                    </>
                  ) : (
                    <p>
                      No transit departure from{" "}
                      {clock(activePoint?.departure ?? null)} arrives before the
                      cutoff.
                      {pointRescue?.available && ` ${pointRescue.summary}`}
                    </p>
                  )}

                  {plan.wake.latestSafeIndex != null &&
                    plan.wake.latestSafeIndex !== index && (
                      <button
                        type="button"
                        className="dayReset"
                        onClick={() => select(plan.wake.latestSafeIndex!)}
                      >
                        Return to {deadline} deadline start (
                        {clock(plan.wake.leaveHome)})
                      </button>
                    )}
                </section>

                <div style={{ display: "grid", gap: 15, minWidth: 0 }}>
                  <Chart
                    result={plan.receipt}
                    index={index}
                    setIndex={select}
                    roadBand={roadBand}
                  />

                  <section
                    className={`card rescueCard ${
                      pointRescue?.verdict === "CAB_BEATS_BOTH" ? "cabWins" : ""
                    }`}
                    aria-label="Rescue me cab comparison"
                  >
                    <div className="rescueHead">
                      <h3>
                        <CarTaxiFront />
                        Rescue me · Overslept comparison
                      </h3>
                      {cliffIndex != null && (
                        <button
                          type="button"
                          className="worldChip"
                          onClick={() => select(cliffIndex)}
                        >
                          Test missed cliff (
                          {clock(plan.receipt.samples[cliffIndex].departure)})
                        </button>
                      )}
                    </div>

                    <p className="rescueHeadline">
                      {pointRescue?.available
                        ? pointRescue.summary
                        : plan.rescue.headline}
                    </p>

                    {plan.rescue.cliffIndex != null &&
                      index !== plan.rescue.cliffIndex && (
                        <p className="rescueNote">
                          <b>Worst cliff highlight:</b> {plan.rescue.headline}
                        </p>
                      )}

                    {plan.road.source !== "UNAVAILABLE" && (
                      <div className="rescueMetrics">
                        <div className="rescueStat">
                          <small>Cab / auto range</small>
                          <strong>
                            {plan.road.fastSeconds === plan.road.slowSeconds
                              ? duration(plan.road.fastSeconds)
                              : `${Math.round((plan.road.pickupSeconds + plan.road.fastSeconds) / 60)}–${Math.round((plan.road.pickupSeconds + plan.road.slowSeconds) / 60)} min`}
                          </strong>
                        </div>
                        <div className="rescueStat">
                          <small>Cab ahead in comparable starts</small>
                          <strong>
                            {plan.rescue.cabBeatsTransitBusyCount} busy ·{" "}
                            {plan.rescue.cabBeatsTransitFastCount} light /{" "}
                            {
                              plan.receipt.samples.filter((p) => p.arrival)
                                .length
                            }{" "}
                            starts
                          </strong>
                        </div>
                        {plan.road.distanceMeters != null && (
                          <div className="rescueStat">
                            <small>Road distance</small>
                            <strong>
                              {(plan.road.distanceMeters / 1000).toFixed(1)} km
                            </strong>
                          </div>
                        )}
                        {cabFare.trim() && (
                          <div className="rescueStat">
                            <small>Your entered fare</small>
                            <strong>{cabFare.trim()}</strong>
                          </div>
                        )}
                      </div>
                    )}

                    <p className="rescueNote">{plan.road.note}</p>
                  </section>
                </div>
              </div>
            )}

          <div className="worldAttribution">
            <span>{plan.quality.attribution}</span>
            <span>
              Timetable &amp; map sources:{" "}
              <a
                href={plan.quality.sourcesUrl}
                target="_blank"
                rel="noreferrer"
              >
                transitous.org/sources
              </a>{" "}
              ·{" "}
              <a
                href="https://www.openstreetmap.org/copyright"
                target="_blank"
                rel="noreferrer"
              >
                © OpenStreetMap contributors
              </a>
            </span>
          </div>
        </>
      )}
    </section>
  );
}
