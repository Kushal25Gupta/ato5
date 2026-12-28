export type Station = {
  id: string;
  name: string;
  role: "origin" | "destination" | "both";
  lat?: number | null;
  lon?: number | null;
};
export type City = {
  id: string;
  name: string;
  date: string;
  zone: string;
  start: string;
  minutes: number;
  accessSeconds: number;
  egressSeconds: number;
  transferSeconds: number;
  stops: Station[];
  note: string;
  centerLat?: number | null;
  centerLon?: number | null;
  supportsCoords?: boolean;
  imported?: boolean;
};
export type Coverage = {
  id: string;
  name: string;
  status: "scheduled" | "archive" | "unavailable";
  note: string;
  replay: boolean;
};
export type Query = Pick<
  City,
  "accessSeconds" | "egressSeconds" | "transferSeconds"
> & {
  city: string;
  origin: string;
  destination: string;
  originLat?: number;
  originLon?: number;
  destinationLat?: number;
  destinationLon?: number;
  originLabel?: string;
  destinationLabel?: string;
};
export type ResolvedLocation = {
  originLabel: string;
  originLat: number | null;
  originLon: number | null;
  originStopId: string;
  originStopName: string;
  originDistanceMeters: number | null;
  destinationLabel: string;
  destinationLat: number | null;
  destinationLon: number | null;
  destinationStopId: string;
  destinationStopName: string;
  destinationDistanceMeters: number | null;
};
export type NearbyStop = {
  id: string;
  name: string;
  lat: number;
  lon: number;
  distanceMeters: number;
  walkSeconds: number;
};
export type CustomCommuteRequest = {
  cityName: string;
  zone: string;
  date: string;
  originLabel: string;
  originLat?: number | null;
  originLon?: number | null;
  pickupLat?: number | null;
  pickupLon?: number | null;
  destinationLabel: string;
  destinationLat?: number | null;
  destinationLon?: number | null;
  dropoffLat?: number | null;
  dropoffLon?: number | null;
  startTime: string;
  minutes: number;
  accessSeconds?: number | null;
  egressSeconds?: number | null;
  transferSeconds: number;
  serviceName: string;
  departures?: string[] | null;
  firstDeparture?: string | null;
  lastDeparture?: string | null;
  headwayMinutes?: number | null;
  rideMinutes: number;
  hubName?: string | null;
  leg2ServiceName?: string | null;
  leg2Departures?: string[] | null;
  leg2FirstDeparture?: string | null;
  leg2LastDeparture?: string | null;
  leg2HeadwayMinutes?: number | null;
  leg2RideMinutes?: number | null;
};
export type Leg = {
  trip: string;
  from: string;
  to: string;
  departure: string;
  arrival: string;
};
export type Point = {
  departure: string;
  arrival: string | null;
  status: string;
  freeMinutes: number | null;
  lowerBound: boolean;
  taxSeconds: number | null;
  marginSeconds: number | null;
  legs: Leg[];
};
export type Receipt = Query & {
  mode: "fictional" | "scheduled" | "custom";
  zone: string;
  cutoff: string;
  solver: string;
  policy: string;
  sources: { name: string; version: string; digest: string }[];
  cliff: { index: number; penaltySeconds: number; ties: number } | null;
  fiveMinutes: { free: number; comparable: number };
  samples: Point[];
  resolvedLocation?: ResolvedLocation | null;
};
export function preset(c: City): Query {
  const origin =
    c.stops.find((s) => s.role === "origin" || s.role === "both")?.id ??
    c.stops[0].id;
  const destination =
    c.stops.find(
      (s) => (s.role === "destination" || s.role === "both") && s.id !== origin,
    )?.id ?? c.stops[c.stops.length - 1].id;
  return {
    city: c.id,
    origin,
    destination,
    accessSeconds: c.accessSeconds,
    egressSeconds: c.egressSeconds,
    transferSeconds: c.transferSeconds,
  };
}
export function isOriginStop(s: Station): boolean {
  return s.role === "origin" || s.role === "both";
}
export function isDestinationStop(s: Station): boolean {
  return s.role === "destination" || s.role === "both";
}
// Use the wall time carried by the server, never the viewer's browser timezone.
export function clock(stamp: string | null, suffix = true) {
  if (!stamp) return "No service";
  const [h, m, s] = stamp.slice(11, 19).split(":");
  return `${Number(h) % 12 || 12}:${m}${s && s !== "00" ? ":" + s : ""}${suffix ? (Number(h) < 12 ? " AM" : " PM") : ""}`;
}
export const duration = (seconds: number) =>
  `${Math.floor(seconds / 60)} min${seconds % 60 ? ` ${seconds % 60}s` : ""}`;
export const labelDate = (date: string) =>
  new Date(date + "T12:00:00Z").toLocaleDateString("en-US", {
    month: "short",
    day: "numeric",
    year: "numeric",
    timeZone: "UTC",
  });
export function haversineMeters(
  lat1: number,
  lon1: number,
  lat2: number,
  lon2: number,
): number {
  const R = 6371000;
  const toRad = (d: number) => (d * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
}
export function estimateWalkSeconds(meters: number): number {
  if (!Number.isFinite(meters) || meters <= 0) return 60;
  return Math.max(60, Math.min(3600, Math.round((meters * 1.25) / 1.35)));
}
export type ButterflyRequest = Query & {
  tripId: string;
  fromStop?: string;
  delaySeconds: number;
};
export type ButterflySummary = {
  possible: number;
  matchedFinite: number;
  earlier: number;
  later: number;
  equal: number;
  gainedService: number;
  lostService: number;
  unknown: number;
  gainedSeconds: number;
  lostSeconds: number;
  netSavedSeconds: number;
};
export type ButterflySample = {
  departure: string;
  outcome:
    | "EARLIER"
    | "LATER"
    | "EQUAL"
    | "GAINED_SERVICE"
    | "LOST_SERVICE"
    | "UNKNOWN";
  baselineArrival: string | null;
  delayedArrival: string | null;
  changeSeconds: number | null;
  baselineLegs: Leg[];
  delayedLegs: Leg[];
  changedTransfer: {
    baselineTrip: string;
    baselineTripLabel?: string;
    delayedTrip: string;
    delayedTripLabel?: string;
    atStopId: string;
    atStopName: string;
  } | null;
};
export type ButterflyReceipt = {
  scenarioKey: string;
  city: string;
  origin: string;
  destination: string;
  mode: "fictional" | "scheduled" | "custom";
  zone: string;
  cutoff: string;
  solver: string;
  policy: string;
  sources: { name: string; version: string; digest: string }[];
  tripId: string;
  tripLabel?: string;
  fromStop: string;
  fromStopName: string;
  delaySeconds: number;
  tripStops: { id: string; name: string; departure: string }[];
  shiftedSegments: {
    from: string;
    to: string;
    originalDeparture: string;
    delayedDeparture: string;
    originalArrival: string;
    delayedArrival: string;
  }[];
  baselineCliff: { index: number; penaltySeconds: number; ties: number } | null;
  delayedCliff: { index: number; penaltySeconds: number; ties: number } | null;
  summary: ButterflySummary;
  caveat: string;
  samples: ButterflySample[];
};
export async function request<T>(
  path: string,
  signal: AbortSignal,
  input?: Record<string, unknown>,
): Promise<T> {
  const response = await fetch("/v1/" + path, {
    signal,
    ...(input
      ? {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(input),
        }
      : {}),
  });
  const data = await response.json();
  if (!response.ok)
    throw Error(data.message ?? "Could not load this timetable.");
  return data;
}
export async function uploadGtfs(
  file: File,
  name?: string,
  date?: string,
  signal?: AbortSignal,
): Promise<City> {
  const form = new FormData();
  form.append("file", file);
  if (name?.trim()) form.append("name", name.trim());
  if (date?.trim()) form.append("date", date.trim());
  const response = await fetch("/v1/cities/import", {
    method: "POST",
    body: form,
    signal,
  });
  const data = await response.json().catch(() => null);
  if (!response.ok || !data)
    throw Error(data?.message ?? "Could not import GTFS .zip.");
  return data;
}
