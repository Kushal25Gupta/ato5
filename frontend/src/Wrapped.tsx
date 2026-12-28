import { useEffect, useMemo, useState } from "react";
import { Copy, Eye, ShieldCheck, Sparkles, Trash2 } from "lucide-react";
import { WeekStudy } from "./WeekStudy";
import {
  clock,
  duration,
  type ButterflyReceipt,
  type City,
  type Receipt,
} from "./model";
import {
  FICTIONAL_WRAPPED_SAMPLE,
  clearWrappedState,
  loadWrappedState,
  modeLabel,
  redactedPreview,
  removeReceipt,
  saveWrappedState,
  summarizeByMode,
  upsertReceipt,
  type Direction,
  type ModeSummary,
  type WrappedState,
} from "./wrapped";

function ModeCard({
  summary,
  isSample,
  onCopy,
  copiedMode,
}: {
  summary: ModeSummary;
  isSample: boolean;
  onCopy: (mode: string, text: string) => void;
  copiedMode: string;
}) {
  const [showPreview, setShowPreview] = useState(false);
  const preview = redactedPreview(summary);
  return (
    <section className="s9WrappedCard">
      <div className="spread">
        <h3>
          {modeLabel(summary.evidenceMode)}
          {isSample && <span className="s9Pill">Example data</span>}
        </h3>
        <small>
          {summary.periodStart} → {summary.periodEnd} · {summary.totalReceipts}{" "}
          saved morning{summary.totalReceipts === 1 ? "" : "s"}
        </small>
      </div>

      <div className="replayGrid s9Summary">
        <div className="replayLead">
          <strong>
            {summary.modelledFreeMinutes} free min across{" "}
            {summary.completeCount} complete morning
            {summary.completeCount === 1 ? "" : "s"}
          </strong>
          <span>
            Based on your saved timetable checks — not measured sleep or
            projected yearly totals.
          </span>
        </div>
        <dl className="evidence">
          <div>
            <dt>Complete</dt>
            <dd>{summary.completeCount}</dd>
          </div>
          <div>
            <dt>Hit window end</dt>
            <dd>{summary.censoredCount}</dd>
          </div>
          <div>
            <dt>No data</dt>
            <dd>{summary.unknownCount}</dd>
          </div>
          {summary.costliestCliff && (
            <div>
              <dt>Worst cliff</dt>
              <dd>+{duration(summary.costliestCliff.penaltySeconds)}</dd>
            </div>
          )}
          {summary.luckyDelay && (
            <div>
              <dt>Lucky delay</dt>
              <dd>{duration(summary.luckyDelay.savedSeconds)} earlier</dd>
            </div>
          )}
        </dl>
      </div>

      {summary.luckyDelay && (
        <p className="s9Note">
          <strong>Best delay twist:</strong> {summary.luckyDelay.note} (
          {summary.luckyDelay.localDate}).
        </p>
      )}

      {summary.weekdays.length >= 2 ? (
        <div className="s9Weekdays">
          <h4>Weekday pattern</h4>
          <dl className="evidence">
            {summary.weekdays.map((w) => (
              <div key={w.weekday}>
                <dt>
                  {w.weekday} ({w.completeCount} day
                  {w.completeCount === 1 ? "" : "s"})
                </dt>
                <dd>{w.meanMinutes} min avg</dd>
              </div>
            ))}
          </dl>
        </div>
      ) : (
        <p className="s9Note">
          Save mornings on at least two different weekdays to see your weekday
          pattern.
        </p>
      )}

      <div className="s9Actions">
        <button
          type="button"
          className="s9Secondary"
          aria-expanded={showPreview}
          onClick={() => setShowPreview(!showPreview)}
        >
          <ShieldCheck />
          {showPreview ? "Hide private share card" : "Private share preview"}
        </button>
      </div>

      {showPreview && (
        <div className="s9Redacted">
          <p>
            Stations, cities, personal labels, and exact dates are stripped out.
            Nothing leaves your browser unless you copy it yourself.
          </p>
          <pre>{preview}</pre>
          <button
            type="button"
            className="s9Action"
            onClick={() => onCopy(summary.evidenceMode, preview)}
          >
            <Copy />
            {copiedMode === summary.evidenceMode
              ? "Copied private summary"
              : "Copy private summary"}
          </button>
        </div>
      )}
    </section>
  );
}

export function CommuteWrapped({
  city,
  receipt,
  index,
  butterfly,
}: {
  city?: City;
  receipt?: Receipt;
  index: number;
  butterfly: ButterflyReceipt | null;
}) {
  const [state, setState] = useState<WrappedState>({
    optedIn: false,
    receipts: [],
  });
  const [label, setLabel] = useState("Morning commute");
  const [direction, setDirection] = useState<Direction>("outbound");
  const [localDate, setLocalDate] = useState(city?.date ?? "2027-01-06");
  const [notice, setNotice] = useState("");
  const [copiedMode, setCopiedMode] = useState("");
  const [confirmClear, setConfirmClear] = useState(false);
  const [showSample, setShowSample] = useState(false);

  useEffect(() => {
    setState(loadWrappedState());
  }, []);

  useEffect(() => {
    if (city?.date) setLocalDate(city.date);
  }, [city?.date]);

  function update(next: WrappedState) {
    setState(next);
    saveWrappedState(next);
  }

  function toggleOptIn() {
    if (state.optedIn) {
      clearWrappedState();
      setState({ optedIn: false, receipts: [] });
      setConfirmClear(false);
      setNotice("Turned off local log and cleared saved mornings.");
    } else {
      update({ optedIn: true, receipts: [] });
      setShowSample(false);
      setNotice("Personal log turned on (stored only in this browser).");
    }
  }

  function saveCurrent(asUnknown = false) {
    if (!state.optedIn || !city || !receipt) return;
    const selected = receipt.samples[index];
    if (!selected) return;
    const originName =
      city.stops.find((s) => s.id === receipt.origin)?.name ?? receipt.origin;
    const destName =
      city.stops.find((s) => s.id === receipt.destination)?.name ??
      receipt.destination;
    const status =
      asUnknown || selected.freeMinutes == null
        ? "unknown"
        : selected.lowerBound
          ? "censored"
          : "complete";

    const matchingButterfly =
      butterfly &&
      butterfly.city === receipt.city &&
      butterfly.origin === receipt.origin &&
      butterfly.destination === receipt.destination
        ? butterfly.samples[index]
        : null;
    const luckySaved =
      matchingButterfly &&
      matchingButterfly.outcome === "EARLIER" &&
      matchingButterfly.changeSeconds != null
        ? -matchingButterfly.changeSeconds
        : null;
    const luckyNote =
      luckySaved != null && butterfly
        ? `${butterfly.tripLabel ?? butterfly.tripId} +${duration(butterfly.delaySeconds)} arrived ${duration(luckySaved)} earlier`
        : null;

    const beforeCount = state.receipts.length;
    const nextReceipts = upsertReceipt(state.receipts, {
      localDate,
      commuteLabel: label,
      direction,
      evidenceMode: receipt.mode === "fictional" ? "fictional" : "scheduled",
      status,
      freeMinutes: status === "unknown" ? null : selected.freeMinutes,
      cityName: city.name,
      corridor: `${originName} → ${destName}`,
      departureTime: clock(selected.departure),
      cliffPenaltySeconds: receipt.cliff?.penaltySeconds ?? null,
      cliffDeparture: receipt.cliff
        ? clock(receipt.samples[receipt.cliff.index]?.departure ?? null)
        : null,
      luckyDelaySavedSeconds: luckySaved,
      luckyDelayNote: luckyNote,
    });
    update({ optedIn: true, receipts: nextReceipts });
    setNotice(
      nextReceipts.length === beforeCount
        ? `Updated ${localDate} (already saved — not counted twice).`
        : `Saved ${localDate} to your browser log.`,
    );
  }

  function copyText(mode: string, text: string) {
    if (navigator.clipboard?.writeText) {
      navigator.clipboard.writeText(text).catch(() => {});
    }
    setCopiedMode(mode);
    setTimeout(() => setCopiedMode(""), 2000);
  }

  // Live morning Wrapped highlights from the active route.
  const routeStory = useMemo(() => {
    if (!city || !receipt) return null;
    const originName =
      city.stops.find((s) => s.id === receipt.origin)?.name ?? receipt.origin;
    const destName =
      city.stops.find((s) => s.id === receipt.destination)?.name ??
      receipt.destination;
    const pctFree = receipt.fiveMinutes.comparable
      ? Math.round(
          (receipt.fiveMinutes.free / receipt.fiveMinutes.comparable) * 100,
        )
      : null;

    let bestCushion = { minutes: 0, departure: "", lowerBound: false };
    for (const s of receipt.samples) {
      if (s.freeMinutes != null && s.freeMinutes > bestCushion.minutes) {
        bestCushion = {
          minutes: s.freeMinutes,
          departure: clock(s.departure),
          lowerBound: s.lowerBound,
        };
      }
    }

    const cliffSample = receipt.cliff
      ? receipt.samples[receipt.cliff.index]
      : null;
    const beforeSample = receipt.cliff
      ? receipt.samples[receipt.cliff.index - 1]
      : null;

    return {
      corridor: `${originName} → ${destName}`,
      pctFree,
      freeCount: receipt.fiveMinutes.free,
      comparableCount: receipt.fiveMinutes.comparable,
      bestCushion,
      incomplete: receipt.samples.some((s) => s.arrival == null),
      totalStarts: receipt.samples.length,
      cliff: receipt.cliff,
      cliffTime: cliffSample ? clock(cliffSample.departure) : null,
      safeTime: beforeSample ? clock(beforeSample.departure) : null,
    };
  }, [city, receipt]);

  const personalSummaries = summarizeByMode(state.receipts);
  const sampleSummaries = useMemo(
    () => summarizeByMode(FICTIONAL_WRAPPED_SAMPLE),
    [],
  );

  return (
    <div className="wrappedFlow wrapped">
      {routeStory && city && (
        <section
          className="card wrappedHero"
          aria-label="Commute Wrapped highlights"
        >
          <div className="spread">
            <div>
              <p className="wrappedKicker">
                <Sparkles />
                {city.name} · {routeStory.corridor}
              </p>
              <h2>Your morning, wrapped</h2>
            </div>
            <span className="wrappedTag">
              {routeStory.totalStarts} departures checked
            </span>
          </div>

          <div className="wrappedCards">
            <article className="wrappedStat wrappedStatAccent">
              <small>Your danger minute</small>
              <strong>
                {routeStory.cliff
                  ? `+${duration(routeStory.cliff.penaltySeconds)}`
                  : routeStory.incomplete
                    ? "—"
                    : "0 min"}
              </strong>
              <p>
                {routeStory.cliff && routeStory.safeTime && routeStory.cliffTime
                  ? `Leave home at ${routeStory.cliffTime} instead of ${routeStory.safeTime}.${routeStory.cliff.ties > 1 ? ` ${routeStory.cliff.ties} pairs tie for this jump.` : ""}`
                  : routeStory.incomplete
                    ? "Some arrivals are unresolved. No full-window maximum is available."
                    : "Every minute in this window reaches the same wave."}
              </p>
            </article>

            <article className="wrappedStat">
              <small>Free 5-minute snoozes</small>
              <strong>
                {routeStory.pctFree != null ? `${routeStory.pctFree}%` : "—"}
              </strong>
              <p>
                {routeStory.comparableCount > 0
                  ? `${routeStory.freeCount} of ${routeStory.comparableCount} five-minute snoozes cost zero arrival time.`
                  : "Not enough consecutive departures to compare."}
              </p>
            </article>

            <article className="wrappedStat">
              <small>Longest free cushion</small>
              <strong>
                {routeStory.bestCushion.minutes > 0
                  ? `${routeStory.bestCushion.lowerBound ? "≥" : ""}${routeStory.bestCushion.minutes} min`
                  : routeStory.incomplete
                    ? "—"
                    : "0 min"}
              </strong>
              <p>
                {routeStory.bestCushion.minutes > 0
                  ? `From ${routeStory.bestCushion.departure}, leaving ${routeStory.bestCushion.minutes} min later keeps the same arrival.${routeStory.bestCushion.lowerBound ? " The next minute is outside the known window." : ""}`
                  : routeStory.incomplete
                    ? "No free minute confirmed among known arrivals."
                    : "Every departure moves you onto a different arrival."}
              </p>
            </article>
          </div>
        </section>
      )}

      <WeekStudy
        key={`${receipt?.city}:${receipt?.origin}:${receipt?.destination}`}
        receipt={receipt}
      />

      <section className="card s9Panel" aria-label="Personal commute log">
        <div className="spread">
          <div>
            <h2>Track your own mornings</h2>
            <p>
              Save commutes locally in this browser to build a multi-day recap
              and privacy-safe share card. Saving the same day twice updates it
              instead of counting it twice, and nothing is ever sent to a
              server.
            </p>
          </div>
          <span className="s9Pill">Private · Browser only</span>
        </div>

        <div className="s9Controls">
          <button
            type="button"
            className={state.optedIn ? "s9Secondary" : "s9Primary"}
            onClick={toggleOptIn}
          >
            {state.optedIn
              ? "Personal log on · Turn off & erase"
              : "Start my personal log"}
          </button>
          {!state.optedIn && (
            <button
              type="button"
              className="s9Secondary"
              aria-expanded={showSample}
              onClick={() => setShowSample(!showSample)}
            >
              <Eye />
              {showSample ? "Hide example recap" : "See multi-day example"}
            </button>
          )}
          {state.optedIn && state.receipts.length > 0 && !confirmClear && (
            <button
              type="button"
              className="s9Danger"
              onClick={() => setConfirmClear(true)}
            >
              <Trash2 />
              Delete saved mornings
            </button>
          )}
          {confirmClear && (
            <div className="s9Confirm">
              <span>Erase all {state.receipts.length} saved mornings?</span>
              <button
                type="button"
                className="s9Danger"
                onClick={() => {
                  update({ optedIn: true, receipts: [] });
                  setConfirmClear(false);
                  setNotice("All saved mornings deleted.");
                }}
              >
                Confirm delete
              </button>
              <button
                type="button"
                className="s9Secondary"
                onClick={() => setConfirmClear(false)}
              >
                Cancel
              </button>
            </div>
          )}
        </div>

        {state.optedIn && city && receipt && (
          <div className="s9SaveBar">
            <label>
              Date
              <input
                type="date"
                aria-label="Wrapped local date"
                value={localDate}
                onChange={(e) => setLocalDate(e.target.value)}
              />
            </label>
            <label>
              Commute name
              <input
                type="text"
                aria-label="Commute label"
                maxLength={40}
                value={label}
                onChange={(e) => setLabel(e.target.value)}
              />
            </label>
            <label>
              Direction
              <select
                aria-label="Direction"
                value={direction}
                onChange={(e) => setDirection(e.target.value as Direction)}
              >
                <option value="outbound">To work</option>
                <option value="return">Heading home</option>
              </select>
            </label>
            <button
              type="button"
              className="s9Action"
              onClick={() => saveCurrent(false)}
            >
              Save this morning
            </button>
            <button
              type="button"
              className="s9Secondary"
              onClick={() => saveCurrent(true)}
            >
              Log day with no data
            </button>
          </div>
        )}

        {notice && (
          <p role="status" className="s9Notice">
            {notice}
          </p>
        )}

        {state.optedIn && state.receipts.length === 0 && (
          <p className="s9Banner">
            No mornings saved yet. Pick a departure on the Simulator and click{" "}
            <strong>Save this morning</strong> to start building your recap.
          </p>
        )}

        {personalSummaries.map((summary) => (
          <ModeCard
            key={summary.evidenceMode}
            summary={summary}
            isSample={false}
            onCopy={copyText}
            copiedMode={copiedMode}
          />
        ))}

        {!state.optedIn && showSample && (
          <>
            <p className="s9Banner">
              <strong>Example multi-day recap:</strong> Sample data showing how
              complete mornings (13 free min across 2 days) stay separate from
              window-end and no-data days.
            </p>
            {sampleSummaries.map((summary) => (
              <ModeCard
                key={summary.evidenceMode}
                summary={summary}
                isSample={true}
                onCopy={copyText}
                copiedMode={copiedMode}
              />
            ))}
          </>
        )}

        {state.optedIn && state.receipts.length > 0 && (
          <details className="data">
            <summary>Saved mornings ({state.receipts.length})</summary>
            <div className="tableWrap s9Table">
              <table>
                <thead>
                  <tr>
                    <th>Date</th>
                    <th>Commute</th>
                    <th>Type</th>
                    <th>Status</th>
                    <th>Free time</th>
                    <th>Action</th>
                  </tr>
                </thead>
                <tbody>
                  {state.receipts.map((item) => (
                    <tr key={item.id}>
                      <td>{item.localDate}</td>
                      <td>
                        {item.commuteLabel} (
                        {item.direction === "outbound" ? "To work" : "Home"})
                      </td>
                      <td>{modeLabel(item.evidenceMode)}</td>
                      <td>
                        {item.status === "censored"
                          ? "Hit window end"
                          : item.status === "unknown"
                            ? "No data"
                            : "Complete"}
                      </td>
                      <td>
                        {item.status === "unknown"
                          ? "—"
                          : `${item.freeMinutes}${item.status === "censored" ? "+" : ""} min`}
                      </td>
                      <td>
                        <button
                          type="button"
                          onClick={() => {
                            const next = removeReceipt(state.receipts, item.id);
                            update({ optedIn: true, receipts: next });
                            setNotice(`Removed ${item.localDate}.`);
                          }}
                        >
                          Remove
                        </button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </details>
        )}
      </section>
    </div>
  );
}
