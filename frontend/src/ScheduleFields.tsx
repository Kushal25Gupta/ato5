import { CalendarDays, Footprints, Route, TrainFront } from "lucide-react";
import type { Draft } from "./CommuteDraft";

/** Keep the timetable choices out of the location editor. All numeric fields are whole minutes. */
export function ScheduleFields({
  draft: d,
  change,
}: {
  draft: Draft;
  change: (patch: Partial<Draft>) => void;
}) {
  function field(
    key: keyof Draft,
    label: string,
    type = "text",
    min = 1,
    max = 360,
  ) {
    return (
      <label>
        {label}
        <input
          type={type}
          value={String(d[key])}
          onChange={(e) => change({ [key]: e.target.value })}
          min={type === "number" ? min : undefined}
          max={type === "number" ? max : undefined}
          required
          aria-describedby={
            key === "departures" || key === "secondDepartures"
              ? "time-format"
              : undefined
          }
        />
      </label>
    );
  }
  return (
    <div className="scheduleLayout">
      <div className="scheduleColumn">
        <h3>
          <CalendarDays />
          Morning window
        </h3>
        {field("date", "Travel date", "date")}
        <div className="fieldPair">
          {field("start", "Start at", "time")}
          {field("minutes", "Window (min)", "number", 10, 180)}
        </div>
        <h3>
          <Footprints />
          Walking time
        </h3>
        <div className="fieldPair">
          {field("access", "To pickup (min)", "number", 0, 60)}
          {field("egress", "At the end (min)", "number", 0, 60)}
        </div>
        <p className="finePrint">
          Local time in <bdi>{d.zone}</bdi>. Walks are estimates.
        </p>
        <div className="routeRecap">
          <span>
            <b>A</b>
            <bdi>{d.origin.label || "Home"}</bdi>
          </span>
          {d.connection && (
            <span>
              <Route />
              <bdi>{d.hub || "Connection"}</bdi>
            </span>
          )}
          <span>
            <b>B</b>
            <bdi>{d.destination.label || "Destination"}</bdi>
          </span>
        </div>
      </div>
      <div className="scheduleColumn">
        <h3>
          <TrainFront />
          Pickup
        </h3>
        <div className="fieldPair">
          {field("service", "Service")}
          {field("ride", "Ride (min)", "number")}
        </div>
        <div className="switchRail" role="group" aria-label="Departure pattern">
          <button
            type="button"
            aria-pressed={!d.frequent}
            onClick={() => change({ frequent: false })}
          >
            Exact times
          </button>
          <button
            type="button"
            aria-pressed={d.frequent}
            onClick={() => change({ frequent: true })}
          >
            Every N minutes
          </button>
        </div>
        {d.frequent ? (
          <>
            <div className="fieldPair">
              {field("first", "First departure", "time")}
              {field("last", "Last departure", "time")}
            </div>
            {field("headway", "Every (min)", "number", 2, 180)}
          </>
        ) : (
          field("departures", "Departure times")
        )}
        {(!d.frequent || d.connection) && (
          <p id="time-format" className="finePrint">
            Use 24-hour times separated by commas, e.g. 07:15, 08:05.
          </p>
        )}
        <label className="transferSwitch">
          <Route />
          Add a connection
          <input
            type="checkbox"
            role="switch"
            checked={d.connection}
            onChange={(e) => change({ connection: e.target.checked })}
          />
        </label>
        {d.connection && (
          <>
            <div className="fieldPair">
              {field("hub", "Transfer at")}
              {field("transfer", "Change (min)", "number", 1, 30)}
            </div>
            <div className="fieldPair">
              {field("second", "Next service")}
              {field("secondRide", "Next ride (min)", "number")}
            </div>
            {field("secondDepartures", "Connecting departures")}
          </>
        )}
      </div>
    </div>
  );
}
