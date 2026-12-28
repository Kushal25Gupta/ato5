import { clock, type Point, type Receipt } from "./model";

/** Describe actual boardings, not a presumed miss or the last interchange. */
export function boardingStory(sample: Point): string {
  const first = sample.legs[0];
  const leave = clock(sample.departure);
  if (!first) return `${leave} → ${clock(sample.arrival)}.`;
  return `${leave} catches the ${clock(first.departure)} to ${first.to}.`;
}

export type RaceLeg = {
  from: string;
  to: string;
  depMs: number;
  arrMs: number;
};

export type RaceCommuter = {
  sampleIndex: number;
  departureIso: string;
  arrivalIso: string | null;
  departureMs: number;
  stationMs: number;
  arrivalMs: number | null;
  legs: RaceLeg[];
  /** Primary transfer hub assigned to this commuter's actual route, or null if direct / unreachable. */
  hub: string | null;
  /** Every intermediate transfer stop along this commuter's actual itinerary. */
  allHubs: string[];
  /** Index into RacePlan.hubs, or -1 for direct / no-transfer lane. */
  hubLane: number;
  isCliffBefore: boolean;
  isCliffAfter: boolean;
  jitter: number;
};

export type RacePlan = {
  offset: number;
  items: Point[];
  hubs: string[];
  hasDirect: boolean;
  commuters: RaceCommuter[];
  startMs: number;
  introStartMs: number;
  freezeMs: number;
  endMs: number;
};

export type RacePosition = {
  /** Normalized progress along corridor: 0=Home, 1=Origin, 2=Hub(mid), 3=ExitStation, 4=Destination */
  stage: number;
  /** Fraction [0..1] across the corridor (0=Home, 1=Destination) */
  t: number;
  /** Which branch lane this dot follows while between origin and exit station (-1 = center/direct, >=0 = hubs[i]) */
  branch: number;
  state: "home" | "walk" | "wait" | "ride" | "arrived";
};

function clamp01(v: number): number {
  return Math.max(0, Math.min(1, v));
}

function lerp(a: number, b: number, t: number): number {
  return a + (b - a) * clamp01(t);
}

/** Extract all intermediate transfer hubs from a journey's legs. */
export function hubsOfSample(sample: Point): string[] {
  if (sample.legs.length < 2) return [];
  const out: string[] = [];
  for (let i = 0; i < sample.legs.length - 1; i++) {
    const name = sample.legs[i].to;
    if (name && out[out.length - 1] !== name) out.push(name);
  }
  return out;
}

/** Primary transfer hub for a commuter: always derived from that commuter's own legs, never another commuter's. */
export function primaryHubOfSample(sample: Point): string | null {
  if (sample.legs.length < 2) return null;
  // For a 2-leg trip (e.g. LIRR -> Subway), legs[0].to is Penn Station or Grand Central.
  // For a 3-leg trip (e.g. Port Washington -> Woodside -> Penn Station -> Times Sq),
  // legs[legs.length - 2].to is the main interchange hub before the final leg.
  return sample.legs[sample.legs.length - 2].to;
}

export function buildRacePlan(receipt: Receipt): RacePlan {
  const { samples, cliff } = receipt;
  const count = Math.min(60, samples.length);
  let offset = 0;
  let items = samples;
  if (samples.length > count) {
    const anchor = cliff ? cliff.index : Math.floor(samples.length / 2);
    offset = Math.max(
      0,
      Math.min(samples.length - count, anchor - Math.floor(count * 0.72)),
    );
    items = samples.slice(offset, offset + count);
  }

  // Count distinct real hubs used across this slice (never assume one hub for everyone).
  const hubCounts = new Map<string, number>();
  let hasDirect = false;
  let cliffBeforeHub: string | null = null;
  for (let i = 0; i < items.length; i++) {
    const s = items[i];
    const idx = offset + i;
    if (s.legs.length === 1) hasDirect = true;
    const h = primaryHubOfSample(s);
    if (h) {
      hubCounts.set(h, (hubCounts.get(h) ?? 0) + 1);
      if (cliff && idx === cliff.index - 1) cliffBeforeHub = h;
    }
  }

  // Sort hubs by usage count descending; keep cliffBeforeHub first on ties.
  const sortedHubs = Array.from(hubCounts.entries())
    .sort((a, b) => {
      if (b[1] !== a[1]) return b[1] - a[1];
      if (a[0] === cliffBeforeHub) return -1;
      if (b[0] === cliffBeforeHub) return 1;
      return a[0].localeCompare(b[0]);
    })
    .map(([name]) => name);

  // Show up to 3 named parallel branches; group rare 4th+ hubs under "Other transfer".
  const maxNamed = 3;
  const hubs =
    sortedHubs.length <= maxNamed
      ? sortedHubs
      : [...sortedHubs.slice(0, maxNamed - 1), "Other transfer"];

  const hubIndex = (hub: string | null): number => {
    if (!hub) return -1;
    const exact = hubs.indexOf(hub);
    if (exact >= 0) return exact;
    return hubs.length - 1;
  };

  const commuters: RaceCommuter[] = items.map((s, i) => {
    const idx = offset + i;
    const depMs = Date.parse(s.departure);
    const stationMs = depMs + receipt.accessSeconds * 1000;
    const legs: RaceLeg[] = s.legs.map((l) => ({
      from: l.from,
      to: l.to,
      depMs: Date.parse(l.departure),
      arrMs: Date.parse(l.arrival),
    }));
    const hub = primaryHubOfSample(s);
    const allHubs = hubsOfSample(s);
    return {
      sampleIndex: idx,
      departureIso: s.departure,
      arrivalIso: s.arrival,
      departureMs: depMs,
      stationMs,
      arrivalMs: s.arrival ? Date.parse(s.arrival) : null,
      legs,
      hub,
      allHubs,
      hubLane: hubIndex(hub),
      isCliffBefore: cliff != null && idx === cliff.index - 1,
      isCliffAfter: cliff != null && idx === cliff.index,
      jitter: ((i % 5) - 2) * 3.8,
    };
  });

  const startMs = commuters[0]?.departureMs ?? 0;
  const arrivals = commuters.flatMap((c) => (c.arrivalMs ? [c.arrivalMs] : []));
  const endMs = arrivals.length
    ? Math.max(...arrivals) + 120_000
    : startMs + 3_600_000;

  const cliffBefore = commuters.find((c) => c.isCliffBefore);
  const cliffAfter = commuters.find((c) => c.isCliffAfter);

  // Prefer a moment when the earlier commuter is riding and the later one
  // is waiting. Some journeys have no such overlap, e.g. shared boardings.
  let freezeMs = startMs + (endMs - startMs) * 0.48;
  const first = cliffBefore?.legs[0];
  const next = cliffAfter?.legs[0];
  if (first && cliffAfter && next) {
    const from = Math.max(first.depMs, cliffAfter.stationMs);
    const until = Math.min(first.arrMs, next.depMs);
    freezeMs =
      from < until
        ? from + (until - from) / 2
        : first.depMs + (first.arrMs - first.depMs) / 2;
  }

  // Autoplay begins at startMs so the viewer sees the full wave leave home before the freeze.
  const introStartMs = startMs;

  return {
    offset,
    items,
    hubs,
    hasDirect,
    commuters,
    startMs,
    introStartMs,
    freezeMs,
    endMs,
  };
}

/**
 * Compute normalized corridor position for one commuter at timestamp `nowMs`.
 * Milestones along `t`:
 *   0.00 = Home
 *   0.22 = Origin station
 *   0.56 = Transfer hub (for multi-leg journeys)
 *   0.83 = Destination station (exit walk starts)
 *   1.00 = Destination
 */
export function positionOf(c: RaceCommuter, nowMs: number): RacePosition {
  const tHome = 0;
  const tOrigin = 0.22;
  const tHub = 0.56;
  const tExit = 0.83;
  const tDest = 1;

  if (nowMs < c.departureMs) {
    return { stage: 0, t: tHome, branch: -1, state: "home" };
  }

  const firstLeg = c.legs[0];
  const lastLeg = c.legs[c.legs.length - 1];

  if (c.arrivalMs == null || !firstLeg || !lastLeg) {
    if (nowMs < c.stationMs) {
      const f =
        c.stationMs > c.departureMs
          ? (nowMs - c.departureMs) / (c.stationMs - c.departureMs)
          : 1;
      return {
        stage: 0.5,
        t: lerp(tHome, tOrigin, f),
        branch: -1,
        state: "walk",
      };
    }
    return { stage: 1, t: tOrigin, branch: -1, state: "wait" };
  }

  if (nowMs >= c.arrivalMs) {
    return { stage: 4, t: tDest, branch: -1, state: "arrived" };
  }

  if (nowMs < c.stationMs) {
    const f =
      c.stationMs > c.departureMs
        ? (nowMs - c.departureMs) / (c.stationMs - c.departureMs)
        : 1;
    return {
      stage: 0.5,
      t: lerp(tHome, tOrigin, f),
      branch: -1,
      state: "walk",
    };
  }

  if (nowMs < firstLeg.depMs) {
    return { stage: 1, t: tOrigin, branch: -1, state: "wait" };
  }

  // Multi-leg route: interpolate accurately through this commuter's actual transfer hub.
  if (c.legs.length >= 2 && c.hubLane >= 0) {
    const preLegs = c.legs.slice(0, -1); // legs leading up to the primary hub
    const hubArrivalMs = preLegs[preLegs.length - 1].arrMs;

    if (nowMs < hubArrivalMs) {
      // Spread 1 or more pre-hub legs evenly across [tOrigin, tHub]
      const nPre = preLegs.length;
      for (let i = 0; i < nPre; i++) {
        const leg = preLegs[i];
        const segStart = lerp(tOrigin, tHub, i / nPre);
        const segEnd = lerp(tOrigin, tHub, (i + 1) / nPre);
        if (nowMs < leg.depMs) {
          return { stage: 1.5, t: segStart, branch: c.hubLane, state: "wait" };
        }
        if (nowMs < leg.arrMs) {
          const f =
            leg.arrMs > leg.depMs
              ? (nowMs - leg.depMs) / (leg.arrMs - leg.depMs)
              : 1;
          return {
            stage: 1.5,
            t: lerp(segStart, segEnd, f),
            branch: c.hubLane,
            state: "ride",
          };
        }
      }
      return { stage: 2, t: tHub, branch: c.hubLane, state: "wait" };
    }

    if (nowMs < lastLeg.depMs) {
      return { stage: 2, t: tHub, branch: c.hubLane, state: "wait" };
    }

    if (nowMs < lastLeg.arrMs) {
      const f =
        lastLeg.arrMs > lastLeg.depMs
          ? (nowMs - lastLeg.depMs) / (lastLeg.arrMs - lastLeg.depMs)
          : 1;
      return {
        stage: 2.5,
        t: lerp(tHub, tExit, f),
        branch: c.hubLane,
        state: "ride",
      };
    }
  } else if (nowMs < lastLeg.arrMs) {
    const f =
      lastLeg.arrMs > firstLeg.depMs
        ? (nowMs - firstLeg.depMs) / (lastLeg.arrMs - firstLeg.depMs)
        : 1;
    return { stage: 2, t: lerp(tOrigin, tExit, f), branch: -1, state: "ride" };
  }

  // Final egress walk from destination station to destination.
  const f =
    c.arrivalMs > lastLeg.arrMs
      ? (nowMs - lastLeg.arrMs) / (c.arrivalMs - lastLeg.arrMs)
      : 1;
  return { stage: 3.5, t: lerp(tExit, tDest, f), branch: -1, state: "walk" };
}

/** Evaluate a cubic Bezier curve at parameter u in [0, 1]. */
export function cubicPoint(
  u: number,
  p0: [number, number],
  p1: [number, number],
  p2: [number, number],
  p3: [number, number],
): [number, number] {
  const t = clamp01(u);
  const m = 1 - t;
  const x =
    m * m * m * p0[0] +
    3 * m * m * t * p1[0] +
    3 * m * t * t * p2[0] +
    t * t * t * p3[0];
  const y =
    m * m * m * p0[1] +
    3 * m * m * t * p1[1] +
    3 * m * t * t * p2[1] +
    t * t * t * p3[1];
  return [x, y];
}

export function formatClockMs(ms: number, referenceIso: string): string {
  const refMs = Date.parse(referenceIso);
  if (!Number.isFinite(refMs) || !Number.isFinite(ms)) return "";
  const offsetMatch = referenceIso.match(/([+-]\d{2}):(\d{2})$/);
  const offsetMinutes = offsetMatch
    ? (offsetMatch[1].startsWith("-") ? -1 : 1) *
      (Math.abs(Number(offsetMatch[1])) * 60 + Number(offsetMatch[2]))
    : 0;
  const shifted = new Date(ms + offsetMinutes * 60_000);
  const h = shifted.getUTCHours();
  const m = String(shifted.getUTCMinutes()).padStart(2, "0");
  return `${h % 12 || 12}:${m} ${h < 12 ? "AM" : "PM"}`;
}
