import { useEffect, useState } from "react";
import { clock, duration, labelDate, request, type Receipt } from "./model";

type SwissScores = {
  enabled: boolean;
  date: string | null;
  probabilities: number[];
};

/** A separate rail-only experiment. Never assign an HB estimate to the tram to Paradeplatz. */
export function SwissEstimate({
  receipt,
  index,
}: {
  receipt: Receipt;
  index: number;
}) {
  const [scores, setScores] = useState<SwissScores>();
  useEffect(() => {
    const controller = new AbortController();
    request<SwissScores>("swiss-40", controller.signal)
      .then((r) => {
        if (!controller.signal.aborted) setScores(r);
      })
      .catch(() => {});
    return () => controller.abort();
  }, []);
  if (
    !scores?.enabled ||
    !scores.date ||
    scores.date !== receipt.samples[0].departure.slice(0, 10) ||
    receipt.accessSeconds !== 600 ||
    receipt.egressSeconds !== 300 ||
    scores.probabilities?.length !== 115 ||
    index >= 115
  )
    return null;
  const probability = scores.probabilities[index];
  if (!Number.isFinite(probability) || probability < 0 || probability > 1)
    return null;
  return (
    <section className="card replay" aria-labelledby="swiss-experiment">
      <h2 id="swiss-experiment">Winterthur → Zürich HB · Direct rail only</h2>
      <p aria-live="polite">
        <strong>
          {new Intl.NumberFormat("en-US", {
            style: "percent",
            maximumFractionDigits: 1,
          }).format(probability)}
        </strong>{" "}
        estimated chance of reaching the destination within 45 minutes of your
        original {clock(receipt.samples[index].departure)} start, after a
        five-minute snooze.
      </p>
      <p>
        {labelDate(scores.date)} timetable · 10 min to rail and 5 min after
        arrival. Excludes the tram to Paradeplatz. This is a model estimate, not
        live travel advice.
      </p>
    </section>
  );
}

export type Replay = {
  date: string;
  mode: "EXPERIMENTAL" | "RECONSTRUCTED" | "UNAVAILABLE";
  counts: Record<string, number>;
  scheduleHash: string;
  evidenceHash: string;
  samples: {
    departure: string;
    scheduled: string | null;
    observed: string | null;
    trip: string | null;
  }[];
};

function penalty(a: string | null, b: string | null) {
  if (!a || !b) return "Unknown";
  const seconds = (t: string) =>
    t.split(":").reduce((s, n) => s * 60 + Number(n), 0);
  const diff = seconds(b) - seconds(a);
  return diff === 0 ? "Same arrival" : `+${duration(diff)}`;
}

export function ReplayResults({ data }: { data: Replay }) {
  const [index, setIndex] = useState(0);
  const sample = data.samples[index];
  const later = data.samples[index + 5];
  const paired = data.samples.slice(0, -5).flatMap((a, i) => {
    const b = data.samples[i + 5];
    if (!a.observed || !b.observed || !a.scheduled || !b.scheduled) return [];
    return [
      {
        i,
        free: a.scheduled === b.scheduled,
        stillFree: a.observed === b.observed,
      },
    ];
  });
  const changed = paired.filter((p) => p.free !== p.stillFree);
  const surprise = changed.find((p) => p.free) ?? changed[0];
  return (
    <>
      <p>
        <strong>{data.mode}</strong> · Optimistic estimate with hindsight: the
        earliest arrival among observed direct trains. Missing observations
        don’t mean no service. The fastest scheduled and observed trips may
        differ.
      </p>
      {sample && data.mode !== "UNAVAILABLE" ? (
        <div className="replayGrid">
          {surprise && (
            <div className="replayLead">
              <strong>
                {changed.length} of {paired.length} five-minute snoozes changed
                verdict.
              </strong>
              <span>
                {changed.filter((p) => p.free).length} looked free but cost
                time. {changed.filter((p) => !p.free).length} turned out free.
              </span>
              <button onClick={() => setIndex(surprise.i)}>
                Try {data.samples[surprise.i].departure.slice(0, 5)} →
              </button>
            </div>
          )}
          <label>
            Leave home
            <select
              value={index}
              onChange={(e) => setIndex(Number(e.target.value))}
            >
              {data.samples.map(({ departure }, i) => (
                <option key={departure} value={i}>
                  {departure.slice(0, 5)}
                </option>
              ))}
            </select>
          </label>
          <dl aria-live="polite" aria-atomic="true">
            <div>
              <dt>Scheduled arrival</dt>
              <dd>{sample.scheduled ?? "No schedule match"}</dd>
            </div>
            <div>
              <dt>Observed arrival</dt>
              <dd>{sample.observed ?? "Unknown"}</dd>
            </div>
            {later ? (
              <>
                <div>
                  <dt>+5 min · schedule</dt>
                  <dd>{penalty(sample.scheduled, later.scheduled)}</dd>
                </div>
                <div>
                  <dt>+5 min · replay</dt>
                  <dd>{penalty(sample.observed, later.observed)}</dd>
                </div>
              </>
            ) : (
              <div>Five-minute comparison outside the window.</div>
            )}
            {sample.trip && (
              <div>
                <dt>Observed trip</dt>
                <dd>{sample.trip}</dd>
              </div>
            )}
          </dl>
        </div>
      ) : (
        <p role="status">
          Historical replay unavailable. No comparable departures.
        </p>
      )}
      <h3>Archive evidence</h3>
      <p>
        SBB · opentransportdata.swiss · Only trains with recorded departures and
        arrivals enter the replay.
      </p>
      <dl className="evidence">
        {Object.entries(data.counts).map(([key, count]) => (
          <div key={key}>
            <dt>
              {key.replace(/([a-z])([A-Z])/g, "$1 $2").replaceAll("_", " ")}
            </dt>
            <dd>{count}</dd>
          </div>
        ))}
      </dl>
      <details className="data">
        <summary>Source fingerprints</summary>
        <p>Schedule · {data.scheduleHash}</p>
        <p>Evidence · {data.evidenceHash}</p>
      </details>
    </>
  );
}

export function HistoricalReplay() {
  const [open, setOpen] = useState(false);
  const [data, setData] = useState<Replay>();
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    if (!open || data) return;
    const controller = new AbortController();
    setFailed(false);
    request<Replay>("replay", controller.signal)
      .then((result) => {
        if (!controller.signal.aborted) setData(result);
      })
      .catch(() => {
        if (!controller.signal.aborted) setFailed(true);
      });
    return () => controller.abort();
  }, [open, data]);
  return (
    <details
      className="card replay"
      onToggle={(e) => setOpen(e.currentTarget.open)}
    >
      <summary>
        Historical replay · 23 Dec 2026{" "}
        <small>Winterthur → Zürich HB · Not live</small>
      </summary>
      <p>
        Direct trains only, no tram. This replay is separate from the January
        simulation. Walks are fixed at 10 min to the train and 5 min after
        arrival. Leave home 07:00–08:59 · Cutoff 13:00 Zürich time.
      </p>
      {data ? (
        <ReplayResults data={data} />
      ) : (
        <p role="status">
          {failed
            ? "Historical replay unavailable. Close and reopen to retry."
            : "Loading archive…"}
        </p>
      )}
    </details>
  );
}
