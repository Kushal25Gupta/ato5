import type {
  City,
  CustomCommuteRequest,
  Query,
  Receipt,
  Station,
} from "./model";
import type { MapPin } from "./SlippyMap";

export type Place = { label: string; lat: string; lon: string };
export type End = "origin" | "destination";
export type Places = Record<End, Place>;
export type CustomRun = { city: City; receipt: Receipt; draft: Draft };
export function coordinates(place: Place): MapPin | null {
  const lat = Number(place.lat),
    lon = Number(place.lon);
  return place.lat.trim() &&
    place.lon.trim() &&
    Number.isFinite(lat) &&
    Number.isFinite(lon) &&
    Math.abs(lat) <= 90 &&
    Math.abs(lon) <= 180
    ? { lat, lon }
    : null;
}
export function place(
  label: string,
  lat?: number | null,
  lon?: number | null,
): Place {
  return {
    label,
    lat: lat == null ? "" : String(lat),
    lon: lon == null ? "" : String(lon),
  };
}
export function transitPlaces(
  city: City,
  query: Query,
  receipt?: Receipt,
): Places {
  const resolved = receipt?.resolvedLocation;
  function station(end: End) {
    const s: Station | undefined = city.stops.find(
      (st) => st.id === query[end],
    );
    return place(s?.name ?? "", s?.lat, s?.lon);
  }
  return {
    origin:
      resolved?.originLat != null
        ? place(resolved.originLabel, resolved.originLat, resolved.originLon)
        : station("origin"),
    destination:
      resolved?.destinationLat != null
        ? place(
            resolved.destinationLabel,
            resolved.destinationLat,
            resolved.destinationLon,
          )
        : station("destination"),
  };
}
export function tomorrow(zone: string) {
  const dt = new Intl.DateTimeFormat("sv-SE", {
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    timeZone: zone,
  });
  const local = new Date(`${dt.format(new Date())}T00:00:00Z`);
  local.setUTCDate(local.getUTCDate() + 1);
  return local.toISOString().split("T")[0];
}
export const examples = [
  "Fairview Shuttle + Metro",
  "Bengaluru Bus + Metro",
  "London DLR",
];
export function blankDraft() {
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC";
  return {
    city: "",
    zone,
    date: tomorrow(zone),
    origin: place(""),
    destination: place(""),
    start: "07:00",
    minutes: "90",
    access: "6",
    egress: "4",
    service: "Cab / Shuttle",
    ride: "22",
    frequent: false,
    departures: "07:15, 07:40, 08:05, 08:30, 08:55",
    first: "07:05",
    last: "09:30",
    headway: "20",
    connection: false,
    hub: "",
    transfer: "4",
    second: "Metro",
    secondRide: "18",
    secondDepartures: "07:45, 08:10, 08:35, 09:00, 09:25",
  };
}
export type Draft = ReturnType<typeof blankDraft>;
export function example(which: string): Draft {
  const fresh = blankDraft();
  const zone = which === examples[2] ? "Europe/London" : "Asia/Kolkata";
  const base = { ...fresh, zone, date: tomorrow(zone) };
  switch (which) {
    case examples[0]:
      return {
        ...base,
        city: "Fairview",
        origin: place("Market Square", 20.266, 76.38),
        destination: place("City Library", 20.295, 76.389),
        service: "Town Shuttle",
        ride: "18",
        connection: true,
        hub: "Central Rapid",
        second: "Rapid Metro",
        secondDepartures: "07:38, 08:08, 08:38, 09:08",
        secondRide: "12",
      };
    case examples[1]:
      return {
        ...base,
        city: "Bengaluru",
        origin: place("Indiranagar", 12.9784, 77.6408),
        destination: place("Whitefield ITPL", 12.985, 77.7366),
        service: "BMTC Feeder",
        frequent: true,
        last: "09:35",
        headway: "18",
        ride: "16",
        connection: true,
        hub: "Baiyappanahalli",
        second: "Purple Line",
        secondDepartures: "07:30, 07:50, 08:10, 08:30, 08:50, 09:10",
        secondRide: "26",
      };
    case examples[2]:
      return {
        ...base,
        city: "London",
        origin: place("Stratford", 51.5416, -0.0042),
        destination: place("Canary Wharf", 51.5054, -0.0235),
        service: "DLR",
        frequent: true,
        first: "07:02",
        headway: "12",
        ride: "14",
      };
    default:
      return fresh;
  }
}
function splitTimes(s: string) {
  return s
    .split(/[,\n]+/)
    .map((t) => t.trim())
    .filter(Boolean);
}
export function scheduleInput(d: Draft): CustomCommuteRequest {
  const from = coordinates(d.origin),
    to = coordinates(d.destination);
  return {
    cityName: d.city.trim(),
    zone: d.zone.trim(),
    date: d.date,
    originLabel: d.origin.label.trim() || "Home",
    originLat: from?.lat,
    originLon: from?.lon,
    destinationLabel: d.destination.label.trim() || "Destination",
    destinationLat: to?.lat,
    destinationLon: to?.lon,
    startTime: d.start,
    minutes: Number(d.minutes),
    accessSeconds: Number(d.access) * 60,
    egressSeconds: Number(d.egress) * 60,
    transferSeconds: Number(d.transfer) * 60,
    serviceName: d.service.trim() || "Ride",
    rideMinutes: Number(d.ride),
    ...(d.frequent
      ? {
          firstDeparture: d.first,
          lastDeparture: d.last,
          headwayMinutes: Number(d.headway),
        }
      : { departures: splitTimes(d.departures) }),
    ...(d.connection
      ? {
          hubName: d.hub.trim() || "Interchange",
          leg2ServiceName: d.second.trim() || "Connection",
          leg2Departures: splitTimes(d.secondDepartures),
          leg2RideMinutes: Number(d.secondRide),
        }
      : {}),
  };
}
export function customRun(draft: Draft, receipt: Receipt): CustomRun {
  const spec = scheduleInput(draft);
  const city: City = {
    id: receipt.city,
    name: spec.cityName,
    date: spec.date,
    zone: receipt.zone,
    start: receipt.samples[0].departure,
    minutes: receipt.samples.length,
    accessSeconds: receipt.accessSeconds,
    egressSeconds: receipt.egressSeconds,
    transferSeconds: receipt.transferSeconds,
    stops: [
      {
        id: receipt.origin,
        name: spec.originLabel,
        role: "origin",
        lat: spec.originLat,
        lon: spec.originLon,
      },
      {
        id: receipt.destination,
        name: spec.destinationLabel,
        role: "destination",
        lat: spec.destinationLat,
        lon: spec.destinationLon,
      },
    ],
    note: `${spec.serviceName}${spec.leg2ServiceName ? " → " + spec.leg2ServiceName : ""} · ${receipt.zone} · Times you entered, not a live timetable.`,
  };
  return { city, receipt, draft };
}
