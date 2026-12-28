import {
  useCallback,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  type FormEvent,
} from "react";
import { ArrowLeft, ArrowRight, ChevronDown, X } from "lucide-react";
import {
  blankDraft,
  coordinates,
  customRun,
  example,
  examples,
  scheduleInput,
  transitPlaces,
  type CustomRun,
  type Draft,
  type End,
  type Place,
} from "./CommuteDraft";
import { ImportFields } from "./ImportFields";
import { PlaceEditor } from "./PlaceEditor";
import { ScheduleFields } from "./ScheduleFields";
import {
  request,
  uploadGtfs,
  type City,
  type Query,
  type Receipt,
} from "./model";

export type PanelMode = "coords" | "custom" | "gtfs";
const zones = Array.from(
  new Set([
    "UTC",
    "Asia/Kolkata",
    ...(Intl.supportedValuesOf?.("timeZone") ?? []),
  ]),
).sort();
type Props = {
  mode: PanelMode;
  city: City;
  query: Query;
  receipt?: Receipt;
  custom: CustomRun | null;
  onClose: () => void;
  onCoordinates: (receipt: Receipt) => void;
  onCustom: (run: CustomRun) => void;
  onImport: (city: City) => void;
};

/** One modal editor per task. The committed trip stays untouched until a request succeeds. */
export function LocationPanel({
  mode,
  city,
  query,
  receipt,
  custom,
  onClose,
  onCoordinates,
  onCustom,
  onImport,
}: Props) {
  const sheet = useRef<HTMLDialogElement>(null);
  const body = useRef<HTMLDivElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const controller = useRef(new AbortController());
  const id = useId();
  const manual = mode === "custom";
  const importing = mode === "gtfs";
  const [schedule, setSchedule] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [invalid, setInvalid] = useState<End | null>(null);
  const [file, setFile] = useState<File | null>(null);
  const [draft, setDraft] = useState<Draft>(() =>
    manual
      ? (custom?.draft ?? blankDraft())
      : { ...blankDraft(), ...transitPlaces(city, query, receipt) },
  );
  const change = useCallback((patch: Partial<Draft>) => {
    setError("");
    setInvalid(null);
    setDraft((old) => ({ ...old, ...patch }));
  }, []);
  const editPlace = useCallback(
    (end: End, p: Place) => change({ [end]: p }),
    [change],
  );
  useLayoutEffect(() => {
    const node = sheet.current!;
    const trigger = document.activeElement;
    const pending = (controller.current = new AbortController());
    node.showModal();
    return () => {
      pending.abort();
      node.close();
      if (trigger instanceof HTMLElement && trigger.isConnected)
        trigger.focus({ preventScroll: true });
      else
        document
          .querySelector<HTMLElement>(".controls button")
          ?.focus({ preventScroll: true });
    };
  }, []);
  useLayoutEffect(() => {
    body.current!.scrollTop = 0;
    heading.current?.focus({ preventScroll: true });
  }, [schedule]);
  function step(next: boolean) {
    setError("");
    setSchedule(next);
  }
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (busy) return;
    const signal = controller.current.signal;
    setError("");
    if (!importing && !schedule) {
      for (const end of ["origin", "destination"] as const) {
        const p = draft[end];
        if (!coordinates(p) && (!manual || p.lat.trim() || p.lon.trim())) {
          setInvalid(end);
          setError(
            `Check the ${end === "origin" ? "start" : "destination"} pin. Search a place, tap the map or enter latitude (−90 to 90) and longitude (−180 to 180).`,
          );
          return;
        }
      }
      if (manual) {
        if (!draft.city.trim()) {
          setError("Enter a city or town.");
          return;
        }
        try {
          new Intl.DateTimeFormat(undefined, { timeZone: draft.zone.trim() });
        } catch {
          setError("Choose a valid time zone, such as Asia/Kolkata.");
          return;
        }
        step(true);
        return;
      }
    }
    setBusy(true);
    try {
      if (importing) {
        if (
          !file ||
          !file.name.toLowerCase().endsWith(".zip") ||
          !file.size ||
          file.size > 50 * 1024 * 1024
        )
          throw Error("Choose a non-empty GTFS .zip up to 50 MB.");
        const form = new FormData(e.currentTarget);
        const imported = await uploadGtfs(
          file,
          String(form.get("name") ?? ""),
          String(form.get("date") ?? ""),
          signal,
        );
        if (!signal.aborted) onImport(imported);
      } else if (manual) {
        const spec = scheduleInput(draft);
        if (spec.departures?.length === 0 || spec.leg2Departures?.length === 0)
          throw Error("Enter at least one departure for each ride.");
        const result = await request<Receipt>("custom/simulate", signal, spec);
        if (!signal.aborted) onCustom(customRun(draft, result));
      } else {
        const result = await request<Receipt>("simulations", signal, {
          city: city.id,
          transferSeconds: city.transferSeconds,
          originLat: Number(draft.origin.lat),
          originLon: Number(draft.origin.lon),
          originLabel: draft.origin.label,
          destinationLat: Number(draft.destination.lat),
          destinationLon: Number(draft.destination.lon),
          destinationLabel: draft.destination.label,
        });
        if (!signal.aborted) onCoordinates(result);
      }
    } catch (e) {
      if (!signal.aborted)
        setError(e instanceof Error ? e.message : "Unable to load this route.");
    } finally {
      if (!signal.aborted) setBusy(false);
    }
  }
  const title = importing
    ? "Import timetable"
    : manual
      ? schedule
        ? "Set your times"
        : "Plan your commute"
      : "Choose your stops";
  return (
    <dialog
      className="tripSheet"
      data-mode={mode}
      aria-labelledby={id}
      ref={sheet}
      onCancel={(e) => {
        e.preventDefault();
        onClose();
      }}
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <form onSubmit={submit}>
        <div className="sheetTop">
          <div>
            <small>
              {importing
                ? "PUBLIC TRANSIT"
                : manual
                  ? schedule
                    ? "2 OF 2  ·  SCHEDULE"
                    : "1 OF 2  ·  ROUTE"
                  : city.name}
            </small>
            <h2 id={id} tabIndex={-1} ref={heading}>
              {title}
            </h2>
          </div>
          {manual && !schedule && (
            <label className="exampleButton">
              Examples
              <ChevronDown />
              <select
                value=""
                aria-label="Try an example"
                onChange={(e) => {
                  change(example(e.target.value));
                  body.current!.scrollTop = 0;
                }}
              >
                <option value="" disabled>
                  Sample schedules
                </option>
                {examples.map((label) => (
                  <option key={label}>{label}</option>
                ))}
              </select>
            </label>
          )}
          <button
            type="button"
            className="roundClose"
            aria-label="Close editor"
            onClick={onClose}
          >
            <X />
          </button>
        </div>
        <div
          className="sheetBody"
          ref={body}
          key={schedule ? "times" : "places"}
        >
          {importing ? (
            <ImportFields file={file} setFile={setFile} />
          ) : schedule ? (
            <ScheduleFields draft={draft} change={change} />
          ) : (
            <>
              {manual && (
                <div className="fieldPair cityPair">
                  <label>
                    City or town
                    <input
                      required
                      aria-label="City or town"
                      autoComplete="address-level2"
                      placeholder="Enter any town"
                      value={draft.city}
                      onChange={(e) => change({ city: e.target.value })}
                    />
                  </label>
                  <label>
                    Time zone
                    <input
                      required
                      list="zoneChoices"
                      autoComplete="off"
                      value={draft.zone}
                      onChange={(e) => change({ zone: e.target.value })}
                    />
                  </label>
                  <datalist id="zoneChoices">
                    {zones.map((zone) => (
                      <option key={zone} value={zone} />
                    ))}
                  </datalist>
                </div>
              )}
              <PlaceEditor
                places={draft}
                city={manual ? undefined : city}
                onPlace={editPlace}
                invalidEnd={invalid}
              />
            </>
          )}
        </div>
        {error && (
          <p id="plan-error" className="sheetError" role="alert">
            {error}
          </p>
        )}
        <div className="sheetBottom">
          {schedule ? (
            <button type="button" disabled={busy} onClick={() => step(false)}>
              <ArrowLeft />
              Route
            </button>
          ) : (
            <button type="button" onClick={onClose}>
              Cancel
            </button>
          )}
          <button
            className="planAction"
            type="submit"
            disabled={busy || (importing && !file)}
          >
            {busy
              ? "Working…"
              : importing
                ? "Import timetable"
                : manual && !schedule
                  ? "Continue"
                  : "Simulate commute"}
            <ArrowRight />
          </button>
        </div>
      </form>
    </dialog>
  );
}
