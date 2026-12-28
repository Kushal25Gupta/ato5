import { useEffect, useMemo, useRef, useState } from "react";
import { Sparkles } from "lucide-react";
import {
  clock,
  duration,
  request,
  type ButterflyReceipt,
  type Query,
  type Receipt,
} from "./model";

type TripChoice = {
  tripId: string;
  label: string;
  departure: string;
};

function friendlyLegLabel(leg: {
  trip: string;
  from: string;
  to: string;
  departure: string;
}): string {
  const short = leg.trip.length <= 4 ? ` (${leg.trip})` : "";
  return `${clock(leg.departure)}${short} · ${leg.from} → ${leg.to}`;
}

function collectTrips(receipt: Receipt): TripChoice[] {
  const seen = new Map<string, TripChoice>();
  for (const sample of receipt.samples) {
    for (const leg of sample.legs) {
      if (!seen.has(leg.trip)) {
        seen.set(leg.trip, {
          tripId: leg.trip,
          departure: leg.departure,
          label: friendlyLegLabel(leg),
        });
      }
    }
  }
  return Array.from(seen.values());
}

function signedDuration(seconds: number): string {
  if (seconds === 0) return "0 min";
  const sign = seconds > 0 ? "+" : "−";
  return `${sign}${duration(Math.abs(seconds))}`;
}

export function ButterflyResults({
  data,
  onlyChanged,
  setOnlyChanged,
}: {
  data: ButterflyReceipt;
  onlyChanged: boolean;
  setOnlyChanged: (v: boolean) => void;
}) {
  const s = data.summary;
  const serviceName = data.tripLabel ?? data.tripId;
  const rows = onlyChanged
    ? data.samples.filter((r) => r.outcome !== "EQUAL")
    : data.samples;
  const headline =
    s.matchedFinite === 0
      ? "No matched finite pairs"
      : s.netSavedSeconds > 0
        ? `Delaying the ${serviceName} by ${duration(data.delaySeconds)} saves ${duration(s.netSavedSeconds)} overall`
        : s.netSavedSeconds < 0
          ? `Delaying the ${serviceName} by ${duration(data.delaySeconds)} costs ${duration(-s.netSavedSeconds)} overall`
          : `Delaying the ${serviceName} by ${duration(data.delaySeconds)} leaves net travel time unchanged`;
  const netBadge =
    s.matchedFinite === 0
      ? "No matched pairs"
      : s.netSavedSeconds > 0
        ? `${duration(s.netSavedSeconds)} saved net`
        : s.netSavedSeconds < 0
          ? `${duration(-s.netSavedSeconds)} lost net`
          : "0 min net change";

  return (
    <div className="s9Body" aria-live="polite">
      <div className="replayGrid s9Summary">
        <div className="replayLead">
          <strong>{headline}</strong>
          <span>
            {netBadge} across {s.matchedFinite} of {s.possible} matched finite
            departures (1 virtual traveller per minute). Gains: +
            {duration(s.gainedSeconds)} ({s.earlier} helped) · Losses: −
            {duration(s.lostSeconds)} ({s.later} harmed).
          </span>
        </div>
        <dl className="s9Stats">
          <div>
            <dt>Delayed service</dt>
            <dd>
              {serviceName} (+{duration(data.delaySeconds)})
            </dd>
          </div>
          <div>
            <dt>From stop</dt>
            <dd>{data.fromStopName}</dd>
          </div>
          <div>
            <dt>Cliff change</dt>
            <dd>
              {data.baselineCliff
                ? `+${duration(data.baselineCliff.penaltySeconds)}`
                : "None"}{" "}
              →{" "}
              {data.delayedCliff
                ? `+${duration(data.delayedCliff.penaltySeconds)}`
                : "None"}
            </dd>
          </div>
        </dl>
      </div>

      <dl className="evidence" aria-label="Outcome counts">
        <div>
          <dt>Helped (earlier)</dt>
          <dd>{s.earlier}</dd>
        </div>
        <div>
          <dt>Harmed (later)</dt>
          <dd>{s.later}</dd>
        </div>
        <div>
          <dt>Unchanged</dt>
          <dd>{s.equal}</dd>
        </div>
        <div>
          <dt>Gained service</dt>
          <dd>{s.gainedService}</dd>
        </div>
        <div>
          <dt>Lost service</dt>
          <dd>{s.lostService}</dd>
        </div>
        <div>
          <dt>Unknown</dt>
          <dd>{s.unknown}</dd>
        </div>
      </dl>

      <div className="spread s9Bar">
        <h3>Paired departures ({rows.length})</h3>
        <div className="tabs">
          <button
            type="button"
            aria-pressed={onlyChanged}
            onClick={() => setOnlyChanged(true)}
          >
            Changed only
          </button>
          <button
            type="button"
            aria-pressed={!onlyChanged}
            onClick={() => setOnlyChanged(false)}
          >
            All ({data.samples.length})
          </button>
        </div>
      </div>

      {rows.length > 0 ? (
        <div className="tableWrap s9Table">
          <table>
            <thead>
              <tr>
                <th>Leave</th>
                <th>Baseline</th>
                <th>Delayed</th>
                <th>Outcome</th>
                <th>Changed connection</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((row) => (
                <tr key={row.departure}>
                  <td>{clock(row.departure)}</td>
                  <td>{clock(row.baselineArrival)}</td>
                  <td>{clock(row.delayedArrival)}</td>
                  <td
                    className={
                      row.outcome === "EARLIER"
                        ? "s9Good"
                        : row.outcome === "LATER" ||
                            row.outcome === "LOST_SERVICE"
                          ? "s9Bad"
                          : ""
                    }
                  >
                    {row.outcome === "EARLIER" && row.changeSeconds != null
                      ? `Helped (${signedDuration(row.changeSeconds)})`
                      : row.outcome === "LATER" && row.changeSeconds != null
                        ? `Harmed (${signedDuration(row.changeSeconds)})`
                        : row.outcome === "EQUAL"
                          ? "Same arrival"
                          : row.outcome === "GAINED_SERVICE"
                            ? "Gained service"
                            : row.outcome === "LOST_SERVICE"
                              ? "Lost service"
                              : "Unknown"}
                  </td>
                  <td>
                    {row.changedTransfer
                      ? `${row.changedTransfer.baselineTripLabel ?? row.changedTransfer.baselineTrip} → ${row.changedTransfer.delayedTripLabel ?? row.changedTransfer.delayedTrip} at ${row.changedTransfer.atStopName}`
                      : row.outcome === "LATER"
                        ? `Stayed on ${serviceName}`
                        : "—"}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : (
        <p role="status">
          No departure changed arrival for this service and delay.
        </p>
      )}

      <p className="s9Caveat">{data.caveat}</p>
      <details className="data">
        <summary>Scenario key, raw service ID & shifted segments</summary>
        <p>
          Scenario key · <code>{data.scenarioKey}</code> · Service ID ·{" "}
          <code>{data.tripId}</code> · {data.mode} · {data.solver}
        </p>
        {data.shiftedSegments.map((seg, i) => (
          <p key={i}>
            {seg.from} → {seg.to}: {clock(seg.originalDeparture)} →{" "}
            {clock(seg.delayedDeparture)} (arrives {clock(seg.originalArrival)}{" "}
            → {clock(seg.delayedArrival)})
          </p>
        ))}
      </details>
    </div>
  );
}

export function ButterflyEffect({
  query,
  receipt,
  onResult,
  initialDelay,
}: {
  initialDelay?: {
    tripId: string;
    delaySeconds: number;
    fromStop: string | null;
  } | null;
  query: Query;
  receipt: Receipt;
  onResult?: (result: ButterflyReceipt | null) => void;
}) {
  const trips = useMemo(() => collectTrips(receipt), [receipt]);
  const [tripId, setTripId] = useState(trips[0]?.tripId ?? "");
  const [fromStop, setFromStop] = useState("");
  const [delayMinutes, setDelayMinutes] = useState(
    receipt.city === "demo" ? 7 : 5,
  );
  const [result, setResult] = useState<ButterflyReceipt | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [onlyChanged, setOnlyChanged] = useState(true);
  const abortRef = useRef<AbortController | null>(null);

  // Automatically surface the highest-saving delay headline for the active corridor.
  useEffect(() => {
    abortRef.current?.abort();
    if (!trips.length) {
      setResult(null);
      onResult?.(null);
      return;
    }
    if (initialDelay) {
      const delay = initialDelay.delaySeconds / 60;
      setTripId(initialDelay.tripId);
      setDelayMinutes(delay);
      runExperiment(initialDelay.tripId, delay, initialDelay.fromStop ?? "");
      return () => abortRef.current?.abort();
    }
    const controller = new AbortController();
    abortRef.current = controller;
    setLoading(true);
    setError("");
    request<ButterflyReceipt>("butterfly/discover", controller.signal, query)
      .then((res) => {
        if (!controller.signal.aborted) {
          setTripId(res.tripId);
          setFromStop(res.fromStop);
          setDelayMinutes(Math.round(res.delaySeconds / 60));
          setResult(res);
          setOnlyChanged(res.samples.length > 20);
          onResult?.(res);
        }
      })
      .catch((e: Error) => {
        if (!controller.signal.aborted) {
          setError(e.message || "Could not analyze delay scenarios.");
          setResult(null);
          onResult?.(null);
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [
    query.city,
    query.origin,
    query.destination,
    query.accessSeconds,
    query.egressSeconds,
    query.transferSeconds,
    initialDelay,
  ]);

  function runExperiment(
    chosenTrip = tripId,
    chosenDelayMin = delayMinutes,
    chosenStop = fromStop,
  ) {
    if (!chosenTrip) return;
    abortRef.current?.abort();
    const controller = new AbortController();
    abortRef.current = controller;
    setLoading(true);
    setError("");
    request<ButterflyReceipt>("butterfly", controller.signal, {
      ...query,
      tripId: chosenTrip,
      ...(chosenStop ? { fromStop: chosenStop } : {}),
      delaySeconds: chosenDelayMin * 60,
    })
      .then((res) => {
        if (!controller.signal.aborted) {
          setResult(res);
          setFromStop(res.fromStop);
          onResult?.(res);
        }
      })
      .catch((e: Error) => {
        if (!controller.signal.aborted) {
          setError(e.message || "Could not run delay scenario.");
          setResult(null);
          onResult?.(null);
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
  }

  return (
    <section className="card s9Panel butterfly" aria-label="Butterfly Effect">
      <div className="spread">
        <div>
          <h2>Butterfly Effect · Delay one train</h2>
          <p>
            What happens when one train runs late? Sometimes delaying a single
            service saves more time for stranded transfers than it costs the
            riders already on board.
          </p>
        </div>
        {receipt.city === "demo" && (
          <button
            type="button"
            className="s9Primary"
            onClick={() => {
              setTripId("G1");
              setFromStop("");
              setDelayMinutes(7);
              runExperiment("G1", 7, "");
            }}
          >
            <Sparkles />
            Try the 42-min paradox (G1 +7 min)
          </button>
        )}
      </div>

      {trips.length === 0 ? (
        <p role="status">No reachable trips in the current morning to delay.</p>
      ) : (
        <div className="s9Controls">
          <label>
            Service to delay
            <select
              aria-label="Service to delay"
              value={tripId}
              onChange={(e) => {
                setTripId(e.target.value);
                setFromStop("");
              }}
            >
              {trips.map((t) => (
                <option key={t.tripId} value={t.tripId}>
                  {t.label}
                </option>
              ))}
            </select>
          </label>

          {result &&
            result.tripId === tripId &&
            result.tripStops.length > 1 && (
              <label>
                Start delay at stop
                <select
                  aria-label="Start delay at stop"
                  value={fromStop}
                  onChange={(e) => setFromStop(e.target.value)}
                >
                  {result.tripStops.map((st) => (
                    <option key={st.id} value={st.id}>
                      {st.name} ({clock(st.departure)})
                    </option>
                  ))}
                </select>
              </label>
            )}

          <label>
            Delay (min)
            <select
              aria-label="Delay minutes"
              value={delayMinutes}
              onChange={(e) => setDelayMinutes(Number(e.target.value))}
            >
              {Array.from(
                new Set([
                  0,
                  1,
                  2,
                  3,
                  5,
                  7,
                  10,
                  12,
                  15,
                  20,
                  30,
                  45,
                  60,
                  delayMinutes,
                ]),
              )
                .sort((a, b) => a - b)
                .map((m) => (
                  <option key={m} value={m}>
                    +{m} min
                  </option>
                ))}
            </select>
          </label>

          <button
            type="button"
            className="s9Action"
            disabled={loading || !tripId}
            onClick={() => runExperiment()}
          >
            {loading ? "Simulating…" : "Delay train"}
          </button>
        </div>
      )}

      {error && (
        <p role="alert" className="s9Error">
          {error}
        </p>
      )}
      {loading && !result && (
        <p role="status">
          Finding the strongest delay effect on this corridor…
        </p>
      )}
      {result && (
        <ButterflyResults
          data={result}
          onlyChanged={onlyChanged}
          setOnlyChanged={setOnlyChanged}
        />
      )}
    </section>
  );
}
