import { useEffect, useMemo, useState } from "react";
import { Pause, Play, RotateCcw, Zap } from "lucide-react";
import { clock, duration, labelDate, type City, type Receipt } from "./model";
import {
  boardingStory,
  buildRacePlan,
  cubicPoint,
  formatClockMs,
  positionOf,
  type RaceCommuter,
  type RacePlan,
} from "./raceModel";
import "./race.css";

function useMedia(query: string): boolean {
  const [matches, setMatches] = useState(() =>
    typeof window !== "undefined" && typeof window.matchMedia === "function"
      ? window.matchMedia(query).matches
      : false,
  );
  useEffect(() => {
    if (
      typeof window === "undefined" ||
      typeof window.matchMedia !== "function"
    )
      return;
    const mq = window.matchMedia(query);
    const update = () => setMatches(mq.matches);
    update();
    mq.addEventListener("change", update);
    return () => mq.removeEventListener("change", update);
  }, [query]);
  return matches;
}

type Playback = { nowMs: number; targetMs: number; running: boolean };

function initialPlayback(
  plan: RacePlan,
  hasCliff: boolean,
  reduced: boolean,
): Playback {
  return {
    nowMs: reduced ? plan.freezeMs : plan.introStartMs,
    targetMs: hasCliff ? plan.freezeMs : plan.endMs,
    running: !reduced,
  };
}

function trimLabel(text: string, max: number): string {
  return text.length > max ? text.slice(0, max - 1) + "…" : text;
}

type Coord = [number, number];

type Layout = {
  width: number;
  height: number;
  home: Coord;
  origin: Coord;
  hubs: { name: string; pos: Coord; pathIn: string; pathOut: string }[];
  directPath: string | null;
  exit: Coord;
  dest: Coord;
  stemIn: string;
  stemOut: string;
  pointFor: (t: number, branch: number, jitter: number) => Coord;
};

function horizontalLayout(plan: RacePlan): Layout {
  const nHubs = plan.hubs.length;
  const width = 960;
  const height = nHubs <= 1 ? 204 : nHubs === 2 ? 248 : 292;
  const midY = nHubs <= 1 ? 102 : nHubs === 2 ? 124 : 146;

  const xHome = 64;
  const xOrigin = 236;
  const xHub = 544;
  const xExit = 736;
  const xDest = 884;

  const hubYs =
    nHubs === 0
      ? []
      : nHubs === 1
        ? [plan.hasDirect ? midY - 40 : midY]
        : nHubs === 2
          ? [68, 180]
          : [58, plan.hasDirect ? 118 : 146, 234];

  const hubs = plan.hubs.map((name, i) => {
    const y = hubYs[i];
    const c1In: Coord = [xOrigin + 92, midY];
    const c2In: Coord = [xHub - 92, y];
    const c1Out: Coord = [xHub + 82, y];
    const c2Out: Coord = [xExit - 82, midY];
    return {
      name,
      pos: [xHub, y] as Coord,
      pathIn: `M ${xOrigin} ${midY} C ${c1In[0]} ${c1In[1]}, ${c2In[0]} ${c2In[1]}, ${xHub} ${y}`,
      pathOut: `M ${xHub} ${y} C ${c1Out[0]} ${c1Out[1]}, ${c2Out[0]} ${c2Out[1]}, ${xExit} ${midY}`,
    };
  });

  const directPath =
    nHubs === 0 || plan.hasDirect
      ? `M ${xOrigin} ${midY} L ${xExit} ${midY}`
      : null;

  const pointFor = (t: number, branch: number, jitter: number): Coord => {
    const tOrigin = 0.22;
    const tHub = 0.56;
    const tExit = 0.83;

    if (t <= tOrigin) {
      const u = t / tOrigin;
      return [xHome + (xOrigin - xHome) * u, midY + jitter];
    }
    if (t >= tExit) {
      const u = (t - tExit) / (1 - tExit);
      return [xExit + (xDest - xExit) * u, midY + jitter];
    }
    if (branch >= 0 && branch < hubYs.length) {
      const y = hubYs[branch];
      if (t <= tHub) {
        const u = (t - tOrigin) / (tHub - tOrigin);
        const [x, py] = cubicPoint(
          u,
          [xOrigin, midY],
          [xOrigin + 92, midY],
          [xHub - 92, y],
          [xHub, y],
        );
        return [x, py + jitter];
      }
      const u = (t - tHub) / (tExit - tHub);
      const [x, py] = cubicPoint(
        u,
        [xHub, y],
        [xHub + 82, y],
        [xExit - 82, midY],
        [xExit, midY],
      );
      return [x, py + jitter];
    }
    const u = (t - tOrigin) / (tExit - tOrigin);
    return [xOrigin + (xExit - xOrigin) * u, midY + jitter];
  };

  return {
    width,
    height,
    home: [xHome, midY],
    origin: [xOrigin, midY],
    hubs,
    directPath,
    exit: [xExit, midY],
    dest: [xDest, midY],
    stemIn: `M ${xHome} ${midY} L ${xOrigin} ${midY}`,
    stemOut: `M ${xExit} ${midY} L ${xDest} ${midY}`,
    pointFor,
  };
}

function verticalLayout(plan: RacePlan): Layout {
  const nHubs = plan.hubs.length;
  const width = 340;
  const height = 294;
  const midX = nHubs === 2 ? 151 : 114;
  const yHome = 24;
  const yOrigin = 75;
  const yHub = 155;
  const yExit = 227;
  const yDest = 270;

  // Keep space beside the tracks for labels, never on the moving dots.
  const hubXs =
    nHubs === 3
      ? [20, 136, 242]
      : nHubs === 2
        ? [124, 216]
        : [plan.hasDirect ? 158 : midX];

  const hubs = plan.hubs.map((name, i) => {
    const x = hubXs[i];
    const c1In: Coord = [midX, yOrigin + 42];
    const c2In: Coord = [x, yHub - 42];
    const c1Out: Coord = [x, yHub + 42];
    const c2Out: Coord = [midX, yExit - 42];
    return {
      name,
      pos: [x, yHub] as Coord,
      pathIn: `M ${midX} ${yOrigin} C ${c1In[0]} ${c1In[1]}, ${c2In[0]} ${c2In[1]}, ${x} ${yHub}`,
      pathOut: `M ${x} ${yHub} C ${c1Out[0]} ${c1Out[1]}, ${c2Out[0]} ${c2Out[1]}, ${midX} ${yExit}`,
    };
  });

  const directPath =
    nHubs === 0 || plan.hasDirect
      ? `M ${midX} ${yOrigin} L ${midX} ${yExit}`
      : null;

  const pointFor = (t: number, branch: number, jitter: number): Coord => {
    const tOrigin = 0.22;
    const tHub = 0.56;
    const tExit = 0.83;
    const jx = jitter * 0.7;

    if (t <= tOrigin) {
      const u = t / tOrigin;
      return [midX + jx, yHome + (yOrigin - yHome) * u];
    }
    if (t >= tExit) {
      const u = (t - tExit) / (1 - tExit);
      return [midX + jx, yExit + (yDest - yExit) * u];
    }
    if (branch >= 0 && branch < hubXs.length) {
      const x = hubXs[branch];
      if (t <= tHub) {
        const u = (t - tOrigin) / (tHub - tOrigin);
        const [px, py] = cubicPoint(
          u,
          [midX, yOrigin],
          [midX, yOrigin + 42],
          [x, yHub - 42],
          [x, yHub],
        );
        return [px + jx, py];
      }
      const u = (t - tHub) / (tExit - tHub);
      const [px, py] = cubicPoint(
        u,
        [x, yHub],
        [x, yHub + 42],
        [midX, yExit - 42],
        [midX, yExit],
      );
      return [px + jx, py];
    }
    const u = (t - tOrigin) / (tExit - tOrigin);
    return [midX + jx, yOrigin + (yExit - yOrigin) * u];
  };

  return {
    width,
    height,
    home: [midX, yHome],
    origin: [midX, yOrigin],
    hubs,
    directPath,
    exit: [midX, yExit],
    dest: [midX, yDest],
    stemIn: `M ${midX} ${yHome} L ${midX} ${yOrigin}`,
    stemOut: `M ${midX} ${yExit} L ${midX} ${yDest}`,
    pointFor,
  };
}

function commuterTooltip(c: RaceCommuter, receipt: Receipt): string {
  const s = receipt.samples[c.sampleIndex];
  if (!s.arrival) return `Leave ${clock(s.departure)} → No arrival by cutoff`;
  const via = c.allHubs.length ? ` via ${c.allHubs.join(" → ")}` : " (direct)";
  return `Leave ${clock(s.departure)} → Arrive ${clock(s.arrival)}${via}`;
}

export function CommuterRace({
  city,
  receipt,
  selectedIndex,
  onSelect,
  hero = false,
}: {
  city: City;
  receipt: Receipt;
  selectedIndex: number;
  onSelect: (index: number) => void;
  hero?: boolean;
}) {
  const narrow = useMedia("(max-width: 670px)");
  const plan = useMemo(() => buildRacePlan(receipt), [receipt]);
  const layout = useMemo(
    () => (narrow ? verticalLayout(plan) : horizontalLayout(plan)),
    [narrow, plan],
  );

  const { samples, cliff } = receipt;
  const originName =
    city.stops.find((s) => s.id === receipt.origin)?.name ?? receipt.origin;
  const destName =
    city.stops.find((s) => s.id === receipt.destination)?.name ??
    receipt.destination;

  const reduced = useMedia("(prefers-reduced-motion: reduce)");
  const [playback, setPlayback] = useState(() =>
    initialPlayback(plan, !!cliff, reduced),
  );
  const [speed, setSpeed] = useState(2);
  const { nowMs, targetMs, running } = playback;
  const playing = running && nowMs < targetMs;
  const frozenAtCliff = !!cliff && !playing && nowMs === plan.freezeMs;

  useEffect(() => {
    setPlayback(initialPlayback(plan, !!cliff, reduced));
  }, [plan, cliff, reduced]);

  // Stop exactly at the target, even when a frame crosses it. The updater
  // stays pure and autoplay never changes the user's selected departure.
  useEffect(() => {
    if (!playing) return;
    let last = performance.now();
    const rate =
      targetMs === plan.freezeMs
        ? ((plan.freezeMs - plan.introStartMs) / 5200) * (speed / 2)
        : 180 * speed;
    const tick = (t: number) => {
      const dt = Math.max(0, Math.min(100, t - last));
      last = t;
      setPlayback((prev) =>
        prev.running
          ? {
              ...prev,
              nowMs: Math.min(prev.nowMs + dt * rate, prev.targetMs),
            }
          : prev,
      );
      frame = requestAnimationFrame(tick);
    };
    let frame = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(frame);
  }, [playing, speed, plan, targetMs]);

  const counts = useMemo(() => {
    let home = 0,
      moving = 0,
      waiting = 0,
      arrived = 0;
    for (const c of plan.commuters) {
      const { state } = positionOf(c, nowMs);
      if (state === "home") home++;
      else if (state === "arrived") arrived++;
      else if (state === "wait") waiting++;
      else moving++;
    }
    return { home, moving, waiting, arrived };
  }, [plan.commuters, nowMs]);

  const refIso = samples[0]?.departure ?? city.start;
  const cliffBefore = plan.commuters.find((c) => c.isCliffBefore);
  const before = cliff && samples[cliff.index - 1];
  const after = cliff && samples[cliff.index];
  const selectedDot =
    selectedIndex >= plan.offset &&
    selectedIndex < plan.offset + plan.items.length
      ? selectedIndex
      : plan.offset;

  function startReplay() {
    if (cliff) onSelect(cliff.index - 1);
    setPlayback(initialPlayback(plan, !!cliff, false));
  }

  function togglePlay() {
    if (playing) {
      setPlayback({ ...playback, running: false });
    } else {
      setPlayback({
        nowMs: nowMs >= plan.endMs ? plan.startMs : nowMs,
        targetMs: nowMs >= targetMs ? plan.endMs : targetMs,
        running: true,
      });
    }
  }

  // Render non-highlighted dots first so cliff/selected commuters sit cleanly on top.
  const orderedCommuters = useMemo(
    () =>
      [...plan.commuters].sort((a, b) => {
        const rank = (c: RaceCommuter) =>
          c.isCliffAfter
            ? 3
            : c.isCliffBefore
              ? 2
              : c.sampleIndex === selectedIndex
                ? 1
                : 0;
        return rank(a) - rank(b);
      }),
    [plan.commuters, selectedIndex],
  );

  return (
    <section
      className={hero ? "card raceCard raceHero" : "card raceCard"}
      aria-label="Animated virtual commuters"
    >
      <div className="raceHead">
        <p className="raceCorridor">
          <span>
            {city.name} · {labelDate(city.date)} ·{" "}
            {receipt.mode === "scheduled" ? "Not live" : receipt.mode}
          </span>
          <strong>
            {originName} → {destName}
          </strong>
        </p>
        <h2>
          {plan.commuters.length} versions of you leave home, 1 minute apart
        </h2>
        <p className="raceSub">
          {clock(plan.items[0]?.departure ?? null)}–
          {clock(plan.items.at(-1)?.departure ?? null)}
          {!narrow && " · One dot per departure"}
        </p>
      </div>

      <div className={frozenAtCliff ? "raceStage isFrozen" : "raceStage"}>
        {cliff && before && after && (
          <div className="raceFreezeBanner" role="status">
            <div className="raceFreezeMetric">
              <strong>
                {frozenAtCliff ? `+${duration(cliff.penaltySeconds)}` : "1 min"}
              </strong>
              <span>
                {frozenAtCliff
                  ? "arrival delay for a 1-min snooze"
                  : "between these departures"}
              </span>
            </div>
            <div className="raceFreezeStory">
              {[before, after].map((sample) => (
                <p key={sample.departure}>
                  <span>
                    {boardingStory(sample)}
                    {sample.arrival && sample.legs.length > 0 && (
                      <>
                        {" "}
                        <strong>Arrives {clock(sample.arrival)}.</strong>
                      </>
                    )}
                  </span>
                </p>
              ))}
            </div>
          </div>
        )}
        <svg
          viewBox={`0 0 ${layout.width} ${layout.height}`}
          className={narrow ? "raceSvg raceSvgVertical" : "raceSvg"}
          role="group"
          aria-label={`Corridor animation from ${originName} to ${destName}${plan.hubs.length ? ` via ${plan.hubs.join(" and ")}` : ""}`}
        >
          {/* Base stems & branch tracks */}
          <path d={layout.stemIn} className="raceTrack" fill="none" />
          <path d={layout.stemOut} className="raceTrack" fill="none" />
          {layout.directPath && (
            <path d={layout.directPath} className="raceTrack" fill="none" />
          )}
          {layout.hubs.map((hub, i) => {
            const isCliffTrack = cliffBefore?.hubLane === i;
            return (
              <g key={hub.name}>
                <path
                  d={hub.pathIn}
                  className={
                    isCliffTrack && frozenAtCliff
                      ? "raceTrack raceTrackActive"
                      : "raceTrack"
                  }
                  fill="none"
                />
                <path
                  d={hub.pathOut}
                  className={
                    isCliffTrack && frozenAtCliff
                      ? "raceTrack raceTrackActive"
                      : "raceTrack"
                  }
                  fill="none"
                />
              </g>
            );
          })}

          {/* Station nodes & labels */}
          {!narrow ? (
            <>
              {[
                { pos: layout.home, label: "Home" },
                { pos: layout.origin, label: trimLabel(originName, 18) },
                { pos: layout.exit, label: "Exit walk" },
                { pos: layout.dest, label: trimLabel(destName, 15) },
              ].map((st) => (
                <g
                  key={st.pos.join(",")}
                  transform={`translate(${st.pos[0]}, ${st.pos[1]})`}
                >
                  <circle r="7" className="raceStationDot" />
                  <text
                    y={layout.height - st.pos[1] - 12}
                    x={
                      st.pos === layout.dest ? layout.width - st.pos[0] - 12 : 0
                    }
                    textAnchor={st.pos === layout.dest ? "end" : "middle"}
                    className="raceStationLabel"
                  >
                    {st.label}
                  </text>
                </g>
              ))}
              {layout.hubs.map((hub, i) => {
                const labelAbove =
                  i === 0 || (layout.hubs.length === 3 && i === 1);
                return (
                  <g
                    key={hub.name}
                    transform={`translate(${hub.pos[0]}, ${hub.pos[1]})`}
                  >
                    <circle r="7.5" className="raceStationDot raceHubDot" />
                    <text
                      y={labelAbove ? -30 : 38}
                      textAnchor="middle"
                      className="raceStationLabel raceHubLabel"
                    >
                      {trimLabel(hub.name, 22)}
                    </text>
                  </g>
                );
              })}
            </>
          ) : (
            <>
              {/* Labels stay beside the track, never between the dots. */}
              {[
                { pos: layout.home, label: "Home" },
                {
                  pos: layout.origin,
                  label: trimLabel(originName, 17),
                },
                { pos: layout.exit, label: "Exit walk" },
                {
                  pos: layout.dest,
                  label: trimLabel(destName, 17),
                },
              ].map((st) => (
                <g
                  key={st.pos.join(",")}
                  transform={`translate(${st.pos[0]}, ${st.pos[1]})`}
                >
                  <circle r="6.5" className="raceStationDot" />
                  <text
                    x={19}
                    y={5}
                    textAnchor="start"
                    className="raceStationLabel raceMobileLabel"
                  >
                    {st.label}
                  </text>
                </g>
              ))}
              {layout.hubs.map((hub, i) => {
                const single = layout.hubs.length === 1;
                const left = layout.hubs.length === 2 && i === 0;
                const limit = single
                  ? plan.hasDirect
                    ? 16
                    : 21
                  : layout.hubs.length === 2
                    ? 11
                    : 8;
                const split = hub.name.lastIndexOf(" ", limit);
                const lines =
                  hub.name.length <= limit || split <= 0
                    ? [trimLabel(hub.name, limit)]
                    : [
                        hub.name.slice(0, split),
                        trimLabel(hub.name.slice(split + 1), limit),
                      ];
                return (
                  <g
                    key={hub.name}
                    transform={`translate(${hub.pos[0]}, ${hub.pos[1]})`}
                  >
                    <circle r="7" className="raceStationDot raceHubDot" />
                    <text
                      textAnchor={left ? "end" : "start"}
                      className="raceStationLabel raceHubLabel raceMobileLabel"
                    >
                      {lines.map((line, j) => (
                        <tspan
                          key={j}
                          x={left ? -20 : 20}
                          y={lines.length === 1 ? 5 : j * 17 - 4}
                        >
                          {line}
                        </tspan>
                      ))}
                    </text>
                  </g>
                );
              })}
            </>
          )}

          {/* Virtual commuter dots */}
          {orderedCommuters.map((c) => {
            const pos = positionOf(c, nowMs);
            const [cx, cy] = layout.pointFor(
              pos.t,
              pos.branch,
              c.isCliffAfter || c.isCliffBefore ? 0 : c.jitter,
            );
            const isSelected = c.sampleIndex === selectedIndex;
            const highlight = c.isCliffAfter || c.isCliffBefore;
            const r = highlight ? (narrow ? 7.5 : 8) : isSelected ? 6.5 : 4.5;
            const cls = c.isCliffAfter
              ? "raceDot raceDotCliff"
              : c.isCliffBefore
                ? "raceDot raceDotSafe"
                : isSelected
                  ? "raceDot raceDotSelected"
                  : pos.state === "arrived"
                    ? "raceDot raceDotDone"
                    : "raceDot";

            const tooltip = commuterTooltip(c, receipt);
            return (
              <g
                key={c.sampleIndex}
                className={
                  frozenAtCliff && !highlight && !isSelected
                    ? "raceDotGroup raceDotDim"
                    : "raceDotGroup"
                }
                role="button"
                aria-label={tooltip}
                aria-pressed={isSelected}
                tabIndex={c.sampleIndex === selectedDot ? 0 : -1}
                data-departure={c.sampleIndex}
                onClick={() => onSelect(c.sampleIndex)}
                onKeyDown={(e) => {
                  const step =
                    e.key === "ArrowRight" || e.key === "ArrowDown"
                      ? 1
                      : e.key === "ArrowLeft" || e.key === "ArrowUp"
                        ? -1
                        : e.key === "Enter" || e.key === " "
                          ? 0
                          : null;
                  if (step === null) return;
                  e.preventDefault();
                  const index = c.sampleIndex + step;
                  const dot =
                    e.currentTarget.ownerSVGElement?.querySelector<SVGGElement>(
                      `[data-departure="${index}"]`,
                    );
                  if (dot) {
                    dot.focus();
                    onSelect(index);
                  }
                }}
              >
                <title>{tooltip}</title>
                {highlight && (
                  <circle
                    cx={cx}
                    cy={cy}
                    r={narrow ? 13 : 15}
                    className={
                      c.isCliffAfter ? "raceHaloCliff" : "raceHaloSafe"
                    }
                  />
                )}
                <circle cx={cx} cy={cy} r={r} className={cls} />
              </g>
            );
          })}
        </svg>
      </div>

      <div className="raceBar">
        <div className="raceButtons">
          <button type="button" className="s9Primary" onClick={togglePlay}>
            {playing ? (
              <Pause aria-hidden="true" />
            ) : (
              <Play aria-hidden="true" />
            )}
            {playing ? "Pause" : "Play"}
          </button>
          <button type="button" className="s9Secondary" onClick={startReplay}>
            <RotateCcw aria-hidden="true" /> Replay
          </button>
          {cliff && (
            <button
              type="button"
              className="s9Secondary"
              onClick={() => {
                setPlayback({
                  nowMs: plan.freezeMs,
                  targetMs: plan.endMs,
                  running: false,
                });
                onSelect(cliff.index - 1);
              }}
            >
              <Zap aria-hidden="true" /> Cliff moment
            </button>
          )}
        </div>
        <div className="raceClock" aria-live="off">
          <small>{frozenAtCliff ? "Frozen at cliff" : "Simulated clock"}</small>
          <strong>{formatClockMs(nowMs, refIso)}</strong>
        </div>
        <div className="tabs" role="group" aria-label="Playback speed">
          {[1, 2, 4].map((v) => (
            <button
              key={v}
              type="button"
              aria-pressed={speed === v}
              onClick={() => setSpeed(v)}
            >
              {v}×
            </button>
          ))}
        </div>
        <input
          type="range"
          className="raceScrub"
          aria-label="Simulation clock"
          aria-valuetext={formatClockMs(nowMs, refIso)}
          min={plan.startMs}
          max={plan.endMs}
          step={15_000}
          value={nowMs}
          onChange={(e) => {
            setPlayback({
              nowMs: Number(e.target.value),
              targetMs: plan.endMs,
              running: false,
            });
          }}
        />
        <div className="raceCounts">
          <span>
            Home: <strong>{counts.home}</strong>
          </span>
          <span>
            Waiting: <strong>{counts.waiting}</strong>
          </span>
          <span>
            In transit: <strong>{counts.moving}</strong>
          </span>
          <span>
            Arrived: <strong>{counts.arrived}</strong>
          </span>
        </div>
      </div>
    </section>
  );
}
