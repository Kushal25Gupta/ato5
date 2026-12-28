import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { ChevronDown, LocateFixed, Search, X } from "lucide-react";
import {
  coordinates,
  place,
  type End,
  type Place,
  type Places,
} from "./CommuteDraft";
import { SlippyMap, type MapPin } from "./SlippyMap";
import {
  duration,
  estimateWalkSeconds,
  haversineMeters,
  type City,
  type Station,
} from "./model";

type Hit = { display_name: string; lat: string; lon: string };
const metres = new Intl.NumberFormat(undefined, {
  style: "unit",
  unit: "meter",
  maximumFractionDigits: 0,
});
const cache = new Map<string, Hit[]>();
let lastLookup = 0;
function usePin({ lat, lon }: Place) {
  const [pin, setPin] = useState(() => coordinates({ label: "", lat, lon }));
  useEffect(() => {
    // Don't recenter or request a tile set on each digit of a coordinate.
    const timer = window.setTimeout(
      () => setPin(coordinates({ label: "", lat, lon })),
      300,
    );
    return () => clearTimeout(timer);
  }, [lat, lon]);
  return pin;
}
function near(city: City | undefined, pin: MapPin | null, target: End) {
  if (!city || !pin) return null;
  let best: { name: string; distance: number } | undefined;
  for (const stop of city.stops) {
    if (
      stop.lat == null ||
      stop.lon == null ||
      (stop.role !== "both" && stop.role !== target)
    )
      continue;
    const distance = haversineMeters(pin.lat, pin.lon, stop.lat, stop.lon);
    if (!best || best.distance > distance) best = { name: stop.name, distance };
  }
  return best;
}
export function PlaceEditor({
  places,
  city,
  onPlace,
  invalidEnd,
}: {
  places: Places;
  city?: City;
  onPlace: (end: End, p: Place) => void;
  invalidEnd: End | null;
}) {
  const [target, setTarget] = useState<End>("origin");
  const [showCoords, setShowCoords] = useState(
    () => !window.matchMedia("(max-width: 780px)").matches,
  );
  const [search, setSearch] = useState<End | null>(null);
  const [hits, setHits] = useState<Hit[]>([]);
  const [status, setStatus] = useState("");
  const [busy, setBusy] = useState(false);
  const active = useRef<AbortController | null>(null);
  const from = usePin(places.origin),
    to = usePin(places.destination);
  const current = places[target];
  const center = useMemo(
    () => ({ lat: city?.centerLat ?? 20.266, lon: city?.centerLon ?? 76.38 }),
    [city],
  );
  const nearest = useMemo(
    () => near(city, target === "origin" ? from : to, target),
    [city, from, to, target],
  );
  const distance =
    from && to ? haversineMeters(from.lat, from.lon, to.lat, to.lon) : null;
  useEffect(() => () => active.current?.abort(), []);
  useEffect(() => {
    if (invalidEnd) {
      setTarget(invalidEnd);
      setShowCoords(true);
    }
  }, [invalidEnd]);
  const clear = useCallback(() => {
    active.current?.abort();
    setSearch(null);
    setHits([]);
    setStatus("");
    setBusy(false);
  }, []);
  const drop = useCallback(
    (point: MapPin, station?: Station) => {
      clear();
      onPlace(
        target,
        place(
          station?.name ?? (target === "origin" ? "Home" : "Destination"),
          Number(point.lat.toFixed(6)),
          Number(point.lon.toFixed(6)),
        ),
      );
    },
    [clear, onPlace, target],
  );
  function start(end: End) {
    clear();
    setTarget(end);
    setSearch(end);
    setBusy(true);
    active.current = new AbortController();
    return active.current.signal;
  }
  async function find(end: End) {
    const text = places[end].label.trim();
    const signal = start(end);
    try {
      if (!text) {
        setStatus("Enter an address, city or landmark first.");
        return;
      }
      let matches = cache.get(text);
      if (!matches) {
        if (Date.now() - lastLookup < 1050) {
          setStatus("Please wait a moment before searching again.");
          return;
        }
        lastLookup = Date.now();
        const url = new URL("https://nominatim.openstreetmap.org/search");
        url.search = new URLSearchParams({
          q: text,
          format: "json",
          limit: "5",
        }).toString();
        const response = await fetch(url, { signal, credentials: "omit" });
        if (!response.ok) throw Error();
        matches = ((await response.json()) as Hit[]).filter(
          (h) =>
            h.display_name &&
            coordinates({ label: "", lat: h.lat, lon: h.lon }),
        );
        if (signal.aborted) return;
        if (cache.size >= 12) cache.clear();
        cache.set(text, matches);
      }
      setHits(matches);
      if (!matches.length)
        setStatus("No matches. Try a landmark or type coordinates.");
    } catch {
      if (!signal.aborted)
        setStatus("Address search is offline. Use coordinates or drop a pin.");
    } finally {
      if (!signal.aborted) setBusy(false);
    }
  }
  function gps() {
    const signal = start(target);
    const fail = () => {
      if (!signal.aborted) {
        setBusy(false);
        setStatus("Location unavailable. Allow access or enter coordinates.");
      }
    };
    if (!navigator.geolocation) {
      fail();
      return;
    }
    navigator.geolocation.getCurrentPosition(
      (p) => {
        if (signal.aborted) return;
        clear();
        onPlace(
          target,
          place(
            "Current location",
            Number(p.coords.latitude.toFixed(6)),
            Number(p.coords.longitude.toFixed(6)),
          ),
        );
      },
      fail,
      { enableHighAccuracy: false, timeout: 8000 },
    );
  }
  function address(end: End) {
    const home = end === "origin",
      field = places[end],
      heading = home ? "From" : "To";
    return (
      <div className="addressRow" data-active={target === end}>
        <button
          type="button"
          className="pinBadge"
          aria-label={home ? "Set start pin" : "Set destination pin"}
          aria-pressed={target === end}
          onClick={() => {
            clear();
            setTarget(end);
          }}
        >
          {home ? "A" : "B"}
        </button>
        <label>
          {heading}
          <input
            aria-label={home ? "From address or label" : "To address or label"}
            autoComplete={
              home
                ? "section-origin street-address"
                : "section-destination street-address"
            }
            placeholder={home ? "Home or pickup" : "Work or destination"}
            value={field.label}
            maxLength={180}
            onFocus={() => {
              if (end !== target) {
                clear();
                setTarget(end);
              }
            }}
            onChange={(e) => {
              clear();
              onPlace(end, place(e.target.value));
            }}
            onKeyDown={(e) => {
              if (e.key === "Enter") {
                e.preventDefault();
                void find(end);
              }
            }}
          />
        </label>
        <button
          type="button"
          className="lookup"
          aria-label={`Search ${home ? "start" : "destination"} address`}
          title="Search OpenStreetMap"
          onClick={() => void find(end)}
        >
          <Search />
        </button>
      </div>
    );
  }
  const title = target === "origin" ? "Origin" : "Destination";
  const invalid = invalidEnd === target;
  return (
    <div className="placeLayout">
      <div className="addressEditor">
        <div className="addressPair">
          {address("origin")}
          {address("destination")}
        </div>
        {search && (
          <div className="matches">
            <div className="spread">
              <strong>
                {busy
                  ? "Locating…"
                  : search === "origin"
                    ? "Starting point"
                    : "Destination"}
              </strong>
              <button
                type="button"
                className="roundClose"
                aria-label="Dismiss search results"
                onClick={clear}
              >
                <X />
              </button>
            </div>
            {hits.map((hit) => (
              <button
                type="button"
                key={`${hit.lat}:${hit.lon}:${hit.display_name}`}
                onClick={() => {
                  onPlace(
                    search,
                    place(hit.display_name, Number(hit.lat), Number(hit.lon)),
                  );
                  clear();
                }}
              >
                <bdi>{hit.display_name}</bdi>
              </button>
            ))}
            <p role="status">{status}</p>
          </div>
        )}
        <div className="spread coordTitle">
          <button
            type="button"
            className="coordinatesToggle"
            aria-expanded={showCoords}
            aria-controls="pin-fields"
            onClick={() => setShowCoords((v) => !v)}
          >
            {target === "origin" ? "A" : "B"} · Coordinates <ChevronDown />
          </button>
          <button className="gps" type="button" onClick={gps}>
            <LocateFixed />
            Use my location
          </button>
        </div>
        <div className="fieldPair" id="pin-fields" hidden={!showCoords}>
          {(["lat", "lon"] as const).map((key) => {
            const label = key === "lat" ? "Latitude" : "Longitude";
            return (
              <label key={key}>
                {label}
                <input
                  aria-label={`${title} ${label.toLowerCase()}`}
                  autoComplete="off"
                  placeholder={key === "lat" ? "−90 to 90" : "−180 to 180"}
                  aria-invalid={invalid}
                  aria-describedby={invalid ? "plan-error" : undefined}
                  value={current[key]}
                  maxLength={24}
                  onChange={(e) => {
                    clear();
                    const stale = city?.stops.some(
                      (st) => st.name === current.label,
                    );
                    const label =
                      stale || current.label === "Current location"
                        ? target === "origin"
                          ? "Home"
                          : "Destination"
                        : current.label;
                    onPlace(target, {
                      ...current,
                      label,
                      [key]: e.target.value,
                    });
                  }}
                />
              </label>
            );
          })}
        </div>
        {city && nearest && (
          <p className="nearby">
            {nearest.distance > 35000 ? (
              "No station within 35 km. Use a custom schedule."
            ) : (
              <>
                <bdi>{nearest.name}</bdi> · {metres.format(nearest.distance)} ·{" "}
                {nearest.distance > 3888
                  ? "Check walk time"
                  : `~${duration(estimateWalkSeconds(nearest.distance))} walk`}
              </>
            )}
          </p>
        )}
        {!city && distance != null && (
          <p className="nearby">
            {metres.format(distance)} straight line · Set walk times next
          </p>
        )}
        <p className="finePrint">
          OpenStreetMap provides search and tiles. Use a pin instead of
          searching for private addresses.
        </p>
      </div>
      <SlippyMap
        from={from}
        to={to}
        target={target}
        center={center}
        stations={city?.stops}
        onPick={drop}
      />
    </div>
  );
}
