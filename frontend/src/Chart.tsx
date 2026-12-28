import { useState } from "react";
import {
  ChartNoAxesCombined,
  Table2,
  TriangleAlert,
  ChevronLeft,
  ChevronRight,
} from "lucide-react";
import { clock, duration, type Receipt } from "./model";

export type RoadBand = {
  pickupSeconds: number;
  fastSeconds: number;
  slowSeconds: number;
};

export function Chart({
  result,
  index,
  setIndex,
  roadBand,
}: {
  result: Receipt;
  index: number;
  setIndex: (i: number) => void;
  roadBand?: RoadBand | null;
}) {
  const [table, showTable] = useState(false);
  const { samples, cliff } = result;
  const n = samples.length,
    max = n - 1;
  const active = samples[index];
  const hasRoad = Boolean(roadBand && roadBand.fastSeconds > 0);
  const cabFastAt = (i: number) =>
    hasRoad
      ? Date.parse(samples[i].departure) +
        (roadBand!.pickupSeconds + roadBand!.fastSeconds) * 1000
      : null;
  const cabSlowAt = (i: number) =>
    hasRoad
      ? Date.parse(samples[i].departure) +
        (roadBand!.pickupSeconds + roadBand!.slowSeconds) * 1000
      : null;
  const times = samples.flatMap((p, i) => {
    const out: number[] = [];
    if (p.arrival) out.push(Date.parse(p.arrival));
    if (hasRoad) {
      out.push(cabFastAt(i)!, cabSlowAt(i)!);
    }
    return out;
  });
  const incomplete = samples.some(p => !p.arrival);
  const low = Math.min(...times),
    high = Math.max(...times);
  const scale = Math.max(high - low, 60000);
  const x = (i: number) => (i / Math.max(max, 1)) * 100;
  const yMs = (ms: number) => 94 - (88 * (ms - low)) / scale;
  const y = (time: string) => yMs(Date.parse(time));
  const roadBandPath =
    hasRoad && n > 1
      ? `M${x(0)},${yMs(cabFastAt(0)!)} L${x(max)},${yMs(cabFastAt(max)!)} L${x(max)},${yMs(cabSlowAt(max)!)} L${x(0)},${yMs(cabSlowAt(0)!)} Z`
      : "";
  const roadMidPath =
    hasRoad && n > 1
      ? `M${x(0)},${yMs((cabFastAt(0)! + cabSlowAt(0)!) / 2)} L${x(max)},${yMs((cabFastAt(max)! + cabSlowAt(max)!) / 2)}`
      : "";
  const yLabels: number[] = [];
  let path = "";
  let area = "";
  let segment = "";
  let first = 0;
  samples.forEach((p, i) => {
    if (!p.arrival) return;
    const yy = y(p.arrival);
    if (!segment) {
      segment = `M${x(i)},${yy}`;
      first = x(i);
    } else segment += ` H${x(i)} V${yy}`;
    if (!samples[i + 1]?.arrival) {
      path += segment;
      area += segment + ` V100 H${first} Z`;
      segment = "";
    }
    if (!yLabels.length || y(samples[yLabels.at(-1)!].arrival!) - yy > 16)
      yLabels.push(i);
  });
  const intervals = max < 20 ? 2 : 4;
  const stops = Array.from(
    new Set(
      Array.from({ length: intervals + 1 }, (_, i) =>
        Math.min(max, Math.round((n * i) / intervals)),
      ),
    ),
  );
  const select = (i: number) => setIndex(Math.max(0, Math.min(max, i)));
  return (
    <section
      className="card graph"
      aria-label={
        result.policy === "daily-nyc-v1" ||
        result.policy === "world-transitous-v1"
          ? "Departure timeline"
          : "Morning timeline"
      }
    >
      <div className="spread">
        <h2>
          {result.policy === "world-transitous-v1"
            ? hasRoad
              ? "Transit vs. cab arrival"
              : "Departures"
            : result.policy === "daily-nyc-v1"
              ? "Departures"
              : "Morning timeline"}
        </h2>
        <div className="tabs">
          <button aria-pressed={!table} onClick={() => showTable(false)}>
            <ChartNoAxesCombined />
            Chart
          </button>
          <button aria-pressed={table} onClick={() => showTable(true)}>
            <Table2 />
            Table
          </button>
        </div>
      </div>
      {hasRoad && !table && (
        <div className="chartLegend" aria-label="Chart legend">
          <span>
            <i className="swatch transit" aria-hidden="true" />
            Transit timetable (jumps at cliffs)
          </span>
          <span>
            <i className="swatch cab" aria-hidden="true" />
            Cab / auto range (smooth, no live traffic)
          </span>
        </div>
      )}
      {table ? (
        <div className="tableWrap">
          <table>
            <caption className="sr">
              Select a departure to see its journey
            </caption>
            <thead>
              <tr>
                <th>Depart</th>
                <th>Arrive</th>
                <th>+5 min cost</th>
              </tr>
            </thead>
            <tbody>
              {samples.map((p, i) => (
                <tr key={p.departure} className={index === i ? "selected" : ""}>
                  <td>
                    <button
                      aria-pressed={i === index}
                      onClick={() => select(i)}
                    >
                      {clock(p.departure)}
                    </button>
                  </td>
                  <td>{clock(p.arrival)}</td>
                  <td>{p.taxSeconds == null ? "—" : duration(p.taxSeconds)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : !times.length ? (
        <div className="empty">
          No journey by {clock(result.cutoff)}. Try a shorter walk.
        </div>
      ) : (
        <div className="chartBody">
          <div className="axis">Arrival time</div>
          <div
            className="plot"
            onPointerDown={(e) => {
              e.currentTarget.setPointerCapture(e.pointerId);
              const r = e.currentTarget.getBoundingClientRect();
              select(Math.round(((e.clientX - r.left) / r.width) * max));
            }}
            onPointerMove={(e) => {
              if (e.currentTarget.hasPointerCapture(e.pointerId)) {
                const r = e.currentTarget.getBoundingClientRect();
                select(Math.round(((e.clientX - r.left) / r.width) * max));
              }
            }}
          >
            {yLabels.map((i) => (
              <div
                key={i}
                className="gridline"
                style={{ top: y(samples[i].arrival!) + "%" }}
              >
                <span>{clock(samples[i].arrival, false)}</span>
              </div>
            ))}
            <svg
              className="stairs"
              viewBox="0 0 100 100"
              preserveAspectRatio="none"
              aria-hidden="true"
            >
              <defs>
                <linearGradient id="area" x2="0" y2="1">
                  <stop stopColor="#3479ee" stopOpacity=".19" />
                  <stop offset="1" stopColor="#3479ee" stopOpacity=".02" />
                </linearGradient>
              </defs>
              <path d={area} fill="url(#area)" />
              {hasRoad && (
                <>
                  <path d={roadBandPath} fill="rgba(232, 122, 36, 0.17)" />
                  <path
                    d={roadMidPath}
                    fill="none"
                    stroke="#e87a24"
                    strokeWidth="2.4"
                    strokeDasharray="6 4"
                    vectorEffect="non-scaling-stroke"
                  />
                </>
              )}
              <path
                d={path}
                fill="none"
                stroke="var(--curve,#316dd7)"
                strokeWidth="3"
                strokeLinejoin="round"
                vectorEffect="non-scaling-stroke"
              />
            </svg>
            {cliff && (
              <>
                <div
                  className="jump"
                  style={{
                    left: x(cliff.index) + "%",
                    top: y(samples[cliff.index].arrival!) + "%",
                    height:
                      y(samples[cliff.index - 1].arrival!) -
                      y(samples[cliff.index].arrival!) +
                      "%",
                  }}
                />
                <span
                  className={
                    "cliffTag " + (cliff.index > max * 0.62 ? "left" : "")
                  }
                  style={{
                    left: x(cliff.index) + "%",
                    top:
                      (y(samples[cliff.index].arrival!) +
                        y(samples[cliff.index - 1].arrival!)) /
                        2 +
                      "%",
                  }}
                >
                  +{duration(cliff.penaltySeconds)}
                </span>
              </>
            )}
            <div className="cursor" style={{ left: x(index) + "%" }}>
              {hasRoad && (
                <span
                  className="dot cabDot"
                  style={{
                    top:
                      yMs((cabFastAt(index)! + cabSlowAt(index)!) / 2) + "%",
                  }}
                />
              )}
              {active.arrival && (
                <span
                  className="dot"
                  style={{ top: y(active.arrival) + "%" }}
                />
              )}
            </div>
            {stops.map((i) => (
              <span key={i} className="xlabel" style={{ left: x(i) + "%" }}>
                {clock(samples[i].departure, false)}
              </span>
            ))}
          </div>
          <div className="axis bottom">Departure time</div>
        </div>
      )}
      <div className="sliderRow">
        <button
          className="nudge"
          aria-label="One minute earlier"
          onClick={() => select(index - 1)}
          disabled={!index}
        >
          <ChevronLeft />
        </button>
        <label htmlFor="departure">
          Leave at <strong>{clock(active.departure)}</strong>
        </label>
        <input
          id="departure"
          type="range"
          min={0}
          max={max}
          value={index}
          aria-valuetext={clock(active.departure)}
          style={{
            background: `linear-gradient(to right,var(--track,#244f9c) ${x(index)}%,var(--rail,#dce5ef) ${x(index)}%)`,
          }}
          onChange={(e) => select(Number(e.target.value))}
        />
        <button
          className="nudge"
          aria-label="One minute later"
          disabled={index === max}
          onClick={() => select(index + 1)}
        >
          <ChevronRight />
        </button>
      </div>
      {cliff ? (
        <button
          className="cliffAction"
          onClick={() => {
            showTable(false);
            select(cliff.index - 1);
          }}
        >
          <TriangleAlert />
          Biggest cliff at {clock(samples[cliff.index].departure)}
          <strong>+{duration(cliff.penaltySeconds)}</strong>
          <ChevronRight />
        </button>
      ) : (
        <p className="note">
          {incomplete
            ? "Incomplete service in this window."
            : "No arrival cliff in this window."}
        </p>
      )}
    </section>
  );
}
