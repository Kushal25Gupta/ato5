import { useEffect, useRef, useState } from "react";
import { ArrowLeftRight, MapPin, Search, TrainFront, X } from "lucide-react";
import { request } from "./model";
import type { PlaceHit } from "./worldRescue";

export type Place = Pick<PlaceHit, "lat" | "lon" | "subtitle" | "zone"> & {
  label: string;
};
// A string is a search in progress. It deliberately carries no previous selection.
export type SearchRoute = {
  origin: Place | string;
  destination: Place | string;
};
export type Pins = {
  originLat: string;
  originLon: string;
  destinationLat: string;
  destinationLon: string;
  zone: string;
};
export const blankPins: Pins = {
  originLat: "",
  originLon: "",
  destinationLat: "",
  destinationLon: "",
  zone: "",
};

export function resolveRoute(route: SearchRoute, pins: Pins | null) {
  if (pins) {
    const { originLat, originLon, destinationLat, destinationLon, zone } = pins;
    if (
      !zone.trim() ||
      ![originLat, originLon, destinationLat, destinationLon].every(
        (v) => v.trim() && Number.isFinite(Number(v)),
      )
    )
      return null;
    const a = Number(originLat),
      b = Number(originLon),
      c = Number(destinationLat),
      d = Number(destinationLon);
    if (
      Math.abs(a) > 90 ||
      Math.abs(c) > 90 ||
      Math.abs(b) > 180 ||
      Math.abs(d) > 180
    )
      return null;
    return {
      originLat: a,
      originLon: b,
      destinationLat: c,
      destinationLon: d,
      zone: zone.trim(),
      originLabel: "Start pin",
      destinationLabel: "End pin",
    };
  }
  const { origin, destination } = route;
  if (
    typeof origin === "string" ||
    typeof destination === "string" ||
    !origin.zone
  )
    return null;
  return {
    originLat: origin.lat,
    originLon: origin.lon,
    originLabel: origin.label,
    destinationLat: destination.lat,
    destinationLon: destination.lon,
    destinationLabel: destination.label,
    zone: origin.zone,
  };
}

function PlaceField({
  id,
  title,
  disabled,
  value,
  change,
}: {
  id: string;
  title: string;
  disabled: boolean;
  value: Place | string;
  change: (place: Place | string) => void;
}) {
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const [result, setResult] = useState<{
    query: string;
    hits: PlaceHit[];
    error?: string;
  }>();
  const input = useRef<HTMLInputElement>(null);
  const text = typeof value === "string" ? value : value.label;
  const query =
    open && !disabled && typeof value === "string" ? text.trim() : "";
  const ready = query.length >= 2 && result?.query === query;
  const hits = ready ? result.hits : [];
  const expanded = hits.length > 0;
  const activeId = expanded ? `${id}-option-${active}` : undefined;
  useEffect(() => {
    if (query.length < 2) return;
    const controller = new AbortController();
    const timer = window.setTimeout(async () => {
      try {
        const items = await request<PlaceHit[]>(
          `world/places?q=${encodeURIComponent(query)}&lang=en`,
          controller.signal,
        );
        if (!controller.signal.aborted) {
          setResult({ query, hits: items });
          setActive(0);
        }
      } catch {
        if (!controller.signal.aborted)
          setResult({
            query,
            hits: [],
            error: "Search unavailable. Try coordinates instead.",
          });
      }
    }, 350);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [query]);
  useEffect(() => {
    if (activeId)
      document.getElementById(activeId)?.scrollIntoView({ block: "nearest" });
  }, [activeId]);
  function edit(next: string) {
    setOpen(true);
    setResult(undefined);
    setActive(0);
    change(next);
  }
  function pick(hit: PlaceHit) {
    setOpen(false);
    change({
      label: hit.name,
      subtitle: hit.subtitle || hit.country,
      lat: hit.lat,
      lon: hit.lon,
      zone: hit.zone,
    });
  }
  return (
    <div className="placeBox">
      <label id={`${id}-label`} htmlFor={id}>
        <Search aria-hidden="true" />
        {title}
      </label>
      <div className="placeInputWrap">
        <input
          ref={input}
          id={id}
          role="combobox"
          aria-expanded={expanded}
          aria-autocomplete="list"
          aria-controls={expanded ? `${id}-list` : undefined}
          aria-activedescendant={activeId}
          aria-describedby={`${id}-hint`}
          disabled={disabled}
          value={text}
          autoComplete="off"
          maxLength={140}
          onFocus={() => setOpen(true)}
          onBlur={() => setOpen(false)}
          onChange={(e) => edit(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Escape") {
              setOpen(false);
              return;
            }
            if (e.key === "ArrowDown" || e.key === "ArrowUp") {
              e.preventDefault();
              setOpen(true);
              if (expanded)
                setActive((i) =>
                  Math.max(
                    0,
                    Math.min(
                      hits.length - 1,
                      i + (e.key === "ArrowDown" ? 1 : -1),
                    ),
                  ),
                );
            } else if (
              e.key === "Enter" &&
              hits[active] &&
              !e.nativeEvent.isComposing
            ) {
              e.preventDefault();
              pick(hits[active]);
            }
          }}
        />
        {text && !disabled && (
          <button
            className="placeClear"
            type="button"
            aria-label={`Clear ${title}`}
            onClick={() => {
              edit("");
              input.current?.focus();
            }}
          >
            <X aria-hidden="true" />
          </button>
        )}
      </div>
      <div className="placeSelectedMeta" id={`${id}-hint`} role="status">
        {typeof value !== "string" ? (
          <>
            <bdi>{value.subtitle}</bdi> ·{" "}
            {value.zone || "Time zone unavailable"}
          </>
        ) : query.length < 2 ? (
          "Choose a place from the suggestions."
        ) : !ready ? (
          "Searching…"
        ) : (
          result.error ||
          (expanded
            ? "Choose a matching place."
            : "No matches. Try a nearby stop.")
        )}
      </div>
      {expanded && (
        <div
          id={`${id}-list`}
          className="placeList"
          role="listbox"
          aria-labelledby={`${id}-label`}
        >
          {hits.map((h, i) => (
            <button
              type="button"
              role="option"
              tabIndex={-1}
              key={`${h.id}-${i}`}
              id={`${id}-option-${i}`}
              aria-selected={i === active}
              onMouseDown={(e) => e.preventDefault()}
              onClick={() => pick(h)}
            >
              <strong>
                {h.type === "STOP" ? (
                  <TrainFront aria-hidden="true" />
                ) : (
                  <MapPin aria-hidden="true" />
                )}
                <bdi>{h.name}</bdi>
              </strong>
              <span>
                <bdi>{h.subtitle || h.country}</bdi> {h.zone}
              </span>
              <span className="placeModes">
                {h.modes.slice(0, 4).map((mode) => (
                  <em key={mode}>{mode.replaceAll("_", " ").toLowerCase()}</em>
                ))}
              </span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

export function WorldPlaces({
  route,
  pins,
  disabled,
  changeRoute,
  changePins,
}: {
  route: SearchRoute;
  pins: Pins | null;
  disabled: boolean;
  changeRoute: (route: SearchRoute) => void;
  changePins: (pins: Pins) => void;
}) {
  if (pins)
    return (
      <div className="worldCoordsPanel">
        {(
          [
            ["originLat", "Origin lat", 90],
            ["originLon", "Origin lon", 180],
            ["destinationLat", "Destination lat", 90],
            ["destinationLon", "Destination lon", 180],
          ] as const
        ).map(([key, label, limit]) => (
          <label key={key}>
            {label}
            <input
              type="number"
              step="any"
              min={-limit}
              max={limit}
              required
              value={pins[key]}
              onChange={(e) => changePins({ ...pins, [key]: e.target.value })}
            />
          </label>
        ))}
        <label>
          Origin time zone (IANA)
          <input
            type="text"
            required
            value={pins.zone}
            list="world-zones"
            placeholder="Asia/Kolkata"
            onChange={(e) => changePins({ ...pins, zone: e.target.value })}
          />
        </label>
        <datalist id="world-zones">
          {[
            "UTC",
            "Asia/Kolkata",
            ...(Intl.supportedValuesOf?.("timeZone") ?? []),
          ].map((zone) => (
            <option key={zone} value={zone} />
          ))}
        </datalist>
      </div>
    );
  return (
    <div className="worldPlacesGrid">
      <PlaceField
        id="world-origin"
        title="From (city, town, or stop)"
        value={route.origin}
        disabled={disabled}
        change={(origin) => changeRoute({ ...route, origin })}
      />
      <button
        type="button"
        className="worldSwap"
        aria-label="Swap origin and destination"
        onClick={() =>
          changeRoute({ origin: route.destination, destination: route.origin })
        }
      >
        <ArrowLeftRight aria-hidden="true" />
      </button>
      <PlaceField
        id="world-destination"
        title="To (work, station, or address)"
        value={route.destination}
        disabled={disabled}
        change={(destination) => changeRoute({ ...route, destination })}
      />
    </div>
  );
}
