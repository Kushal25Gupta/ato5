import { clock, type City, type Receipt } from "./model";

export type PlaceHit = {
  id: string;
  name: string;
  subtitle: string;
  type: string;
  lat: number;
  lon: number;
  country: string;
  zone: string;
  modes: string[];
};

export type WorldQuality = {
  verdict: "TIMETABLE" | "LIMITED" | "POOR" | "NO_SERVICE";
  warnings: string[];
  agencies: string[];
  modes: string[];
  liveTripsCount: number;
  totalTripsCount: number;
  strippedLoops: number;
  attribution: string;
  sourcesUrl: string;
};

export type RoadEstimate = {
  source: "TRANSITOUS_CAR" | "OSRM" | "MANUAL" | "UNAVAILABLE";
  distanceMeters: number | null;
  pickupSeconds: number;
  fastSeconds: number;
  slowSeconds: number;
  note: string;
};

export type RescueSummary = {
  cliffIndex: number | null;
  cliffDeparture: string | null;
  missedService: string | null;
  beforeArrival: string | null;
  nextTransitArrival: string | null;
  cabFastArrival: string | null;
  cabSlowArrival: string | null;
  savesMinSeconds: number | null;
  savesMaxSeconds: number | null;
  cabBeatsTransitFastCount: number;
  cabBeatsTransitBusyCount: number;
  headline: string;
};

export type WakeSummary = {
  deadline: string | null;
  latestSafeIndex: number | null;
  leaveHome: string | null;
  arriveAt: string | null;
  wakeUp: string | null;
  prepMinutes: number;
  bufferMinutes: number;
  meetsDeadline: boolean;
  cabCanRescueDeadline: boolean;
  cabRescueLeaveBy: string | null;
};

export type WorldPlan = {
  city: City;
  receipt: Receipt;
  quality: WorldQuality;
  road: RoadEstimate;
  rescue: RescueSummary | null;
  wake: WakeSummary;
  fetchedAt: string;
  cached: boolean;
};

export type WorldStatus = {
  enabled: boolean;
  sourcesUrl: string;
  dailyRemainingBudget: number;
  hasOsrm: boolean;
};

export type PointRescue = {
  available: boolean;
  verdict:
    | "CAB_BEATS_BOTH"
    | "CAB_LIGHT_TRAFFIC"
    | "TRANSIT_FASTER"
    | "NO_TRANSIT"
    | "UNAVAILABLE";
  cabFastClock: string | null;
  cabSlowClock: string | null;
  savesBusyMinutes: number | null;
  savesFastMinutes: number | null;
  summary: string;
};

/** Shift the instant, not the printed wall time: the UTC offset can change overnight. */
export function shiftWallClock(
  iso: string,
  deltaSeconds: number,
  zone: string,
): string {
  const shifted =
    Math.round((Date.parse(iso) + deltaSeconds * 1000) / 60000) * 60000;
  const day = new Intl.DateTimeFormat("en-CA", {
    timeZone: zone,
    dateStyle: "short",
  });
  const differentDay = day.format(shifted) !== day.format(Date.parse(iso));
  return new Intl.DateTimeFormat("en-US", {
    timeZone: zone,
    hour: "numeric",
    minute: "2-digit",
    ...(differentDay ? ({ month: "short", day: "numeric" } as const) : {}),
  }).format(shifted);
}

export function expired(
  plan: Pick<WorldPlan, "fetchedAt">,
  now: number,
  immediate: boolean,
) {
  const age = now - Date.parse(plan.fetchedAt);
  return (
    !Number.isFinite(age) ||
    age < -60000 ||
    age >= (immediate ? 60 : 3600) * 1000
  );
}

/** Only the current, on-time, server-selected wake preview can be exported. */
export function canExport(plan: WorldPlan, index: number, now: number) {
  const { wake, quality, receipt } = plan;
  const point = receipt.samples[index];
  return (
    quality.verdict === "TIMETABLE" &&
    !expired(plan, now, false) &&
    wake.meetsDeadline &&
    wake.latestSafeIndex === index &&
    wake.wakeUp !== null &&
    Date.parse(wake.wakeUp) > now &&
    point?.departure === wake.leaveHome &&
    point.arrival !== null &&
    point.arrival === wake.arriveAt &&
    point.marginSeconds !== null &&
    point.marginSeconds >= 0 &&
    wake.bufferMinutes >= 1
  );
}

export function computePointRescue(
  receipt: Receipt,
  road: RoadEstimate,
  index: number,
): PointRescue {
  if (road.source === "UNAVAILABLE" || road.fastSeconds <= 0) {
    return {
      available: false,
      verdict: "UNAVAILABLE",
      cabFastClock: null,
      cabSlowClock: null,
      savesBusyMinutes: null,
      savesFastMinutes: null,
      summary: "Enter your own cab estimate to compare road recovery time.",
    };
  }
  const sample = receipt.samples[index];
  if (!sample) {
    return {
      available: false,
      verdict: "UNAVAILABLE",
      cabFastClock: null,
      cabSlowClock: null,
      savesBusyMinutes: null,
      savesFastMinutes: null,
      summary: "",
    };
  }
  const fastTotal = road.pickupSeconds + road.fastSeconds;
  const slowTotal = road.pickupSeconds + road.slowSeconds;
  const cabFastClock = shiftWallClock(
    sample.departure,
    fastTotal,
    receipt.zone,
  );
  const cabSlowClock = shiftWallClock(
    sample.departure,
    slowTotal,
    receipt.zone,
  );
  const range =
    cabFastClock === cabSlowClock
      ? cabFastClock
      : `${cabFastClock}–${cabSlowClock}`;

  if (!sample.arrival) {
    return {
      available: true,
      verdict: "NO_TRANSIT",
      cabFastClock,
      cabSlowClock,
      savesBusyMinutes: null,
      savesFastMinutes: null,
      summary: `No transit arrives before cutoff from ${clock(sample.departure)}. A cab reaches around ${range}.`,
    };
  }

  const depMs = Date.parse(sample.departure);
  const arrMs = Date.parse(sample.arrival);
  const cabFastMs = depMs + fastTotal * 1000;
  const cabSlowMs = depMs + slowTotal * 1000;
  const savesBusyMinutes = Math.round((arrMs - cabSlowMs) / 60000);
  const savesFastMinutes = Math.round((arrMs - cabFastMs) / 60000);

  if (savesBusyMinutes >= 2) {
    const gain =
      savesBusyMinutes === savesFastMinutes
        ? `${savesBusyMinutes} min faster`
        : `${savesBusyMinutes}–${savesFastMinutes} min faster`;
    return {
      available: true,
      verdict: "CAB_BEATS_BOTH",
      cabFastClock,
      cabSlowClock,
      savesBusyMinutes,
      savesFastMinutes,
      summary: `Leaving at ${clock(sample.departure)}, transit arrives ${clock(sample.arrival)}. A cab reaches around ${range} (${gain}).`,
    };
  }
  if (savesFastMinutes >= 2) {
    return {
      available: true,
      verdict: "CAB_LIGHT_TRAFFIC",
      cabFastClock,
      cabSlowClock,
      savesBusyMinutes,
      savesFastMinutes,
      summary: `Transit arrives ${clock(sample.arrival)}. A cab reaches around ${range} — up to ${savesFastMinutes} min faster in this scenario.`,
    };
  }
  return {
    available: true,
    verdict: "TRANSIT_FASTER",
    cabFastClock,
    cabSlowClock,
    savesBusyMinutes,
    savesFastMinutes,
    summary: `Leaving at ${clock(sample.departure)}, transit arrives ${clock(sample.arrival)} vs. estimated cab ${range}.`,
  };
}
