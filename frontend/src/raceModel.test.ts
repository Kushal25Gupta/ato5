import { describe, expect, it } from "vitest";
import type { Point, Receipt } from "./model";
import {
  boardingStory,
  buildRacePlan,
  positionOf,
  primaryHubOfSample,
} from "./raceModel";

function makePoint(
  minute: number,
  arrivalMinute: number,
  legs: Point["legs"],
): Point {
  const fmt = (m: number) => {
    const hh = String(Math.floor(m / 60)).padStart(2, "0");
    const mm = String(m % 60).padStart(2, "0");
    return `2027-01-06T${hh}:${mm}:00-05:00`;
  };
  return {
    departure: fmt(minute),
    arrival: fmt(arrivalMinute),
    status: "REACHABLE",
    freeMinutes: 0,
    lowerBound: false,
    taxSeconds: 0,
    marginSeconds: null,
    legs,
  };
}

function makeReceipt(samples: Point[], cliffIndex: number | null): Receipt {
  return {
    city: "nyc",
    origin: "LI:171",
    destination: "NYC:TimesSquare",
    accessSeconds: 600,
    egressSeconds: 300,
    transferSeconds: 180,
    mode: "scheduled",
    zone: "America/New_York",
    cutoff: "2027-01-06T13:00:00-05:00",
    solver: "connection-scan-v1",
    policy: "fixed-v1",
    sources: [],
    cliff:
      cliffIndex == null
        ? null
        : { index: cliffIndex, penaltySeconds: 2160, ties: 1 },
    fiveMinutes: { free: 0, comparable: 0 },
    samples,
  };
}

describe("CommuterRace per-commuter route accuracy", () => {
  it("routes each commuter through their actual hub instead of copying the first traveller's hub", () => {
    const gcLegs = (
      depLirr: string,
      arrLirr: string,
      depSub: string,
      arrSub: string,
    ) => [
      {
        trip: "GC1",
        from: "Port Washington",
        to: "Grand Central",
        departure: depLirr,
        arrival: arrLirr,
      },
      {
        trip: "S7",
        from: "Grand Central-42 St",
        to: "Times Sq-42 St",
        departure: depSub,
        arrival: arrSub,
      },
    ];
    const pennLegs = (
      depLirr: string,
      arrLirr: string,
      depSub: string,
      arrSub: string,
    ) => [
      {
        trip: "P1",
        from: "Port Washington",
        to: "Penn Station",
        departure: depLirr,
        arrival: arrLirr,
      },
      {
        trip: "S1",
        from: "34 St-Penn Station",
        to: "Times Sq-42 St",
        departure: depSub,
        arrival: arrSub,
      },
    ];

    // Mirror real NYC slice: index 0 (08:00) goes via Grand Central,
    // index 1 (08:57, cliffBefore) goes via Penn Station,
    // index 2 (08:58, cliffAfter) misses the Penn train and goes via Grand Central.
    const samples: Point[] = [
      makePoint(
        8 * 60,
        9 * 60 + 16,
        gcLegs(
          "2027-01-06T08:12:00-05:00",
          "2027-01-06T08:58:00-05:00",
          "2027-01-06T09:09:00-05:00",
          "2027-01-06T09:11:00-05:00",
        ),
      ),
      makePoint(
        8 * 60 + 57,
        10 * 60 + 2,
        pennLegs(
          "2027-01-06T09:07:00-05:00",
          "2027-01-06T09:51:00-05:00",
          "2027-01-06T09:56:00-05:00",
          "2027-01-06T09:57:00-05:00",
        ),
      ),
      makePoint(
        8 * 60 + 58,
        10 * 60 + 38,
        gcLegs(
          "2027-01-06T09:32:00-05:00",
          "2027-01-06T10:20:00-05:00",
          "2027-01-06T10:32:00-05:00",
          "2027-01-06T10:33:00-05:00",
        ),
      ),
    ];

    const plan = buildRacePlan(makeReceipt(samples, 2));
    expect(plan.hubs).toContain("Penn Station");
    expect(plan.hubs).toContain("Grand Central");

    const c800 = plan.commuters[0];
    const c857 = plan.commuters[1];
    const c858 = plan.commuters[2];

    expect(c800.hub).toBe("Grand Central");
    expect(c857.hub).toBe("Penn Station");
    expect(c858.hub).toBe("Grand Central");
    expect(c857.hubLane).not.toBe(c858.hubLane);
    expect(plan.hubs[c857.hubLane]).toBe("Penn Station");
    expect(plan.hubs[c858.hubLane]).toBe("Grand Central");

    // At the freeze moment, 8:57 is riding on the Penn Station branch while 8:58 is stuck waiting at Port Washington.
    const pos857 = positionOf(c857, plan.freezeMs);
    const pos858 = positionOf(c858, plan.freezeMs);
    expect(pos857.state).toBe("ride");
    expect(pos857.branch).toBe(c857.hubLane);
    expect(plan.hubs[pos857.branch]).toBe("Penn Station");
    expect(pos858.state).toBe("wait");
    expect(pos858.t).toBeCloseTo(0.22, 2);
  });

  it("extracts Penn Station as primary hub for 3-leg Woodside -> Penn Station -> Times Square trips", () => {
    const threeLeg = makePoint(7 * 60 + 30, 8 * 60 + 40, [
      {
        trip: "L1",
        from: "Port Washington",
        to: "Woodside",
        departure: "2027-01-06T07:45:00-05:00",
        arrival: "2027-01-06T08:15:00-05:00",
      },
      {
        trip: "L2",
        from: "Woodside",
        to: "Penn Station",
        departure: "2027-01-06T08:20:00-05:00",
        arrival: "2027-01-06T08:30:00-05:00",
      },
      {
        trip: "S1",
        from: "34 St-Penn Station",
        to: "Times Sq-42 St",
        departure: "2027-01-06T08:35:00-05:00",
        arrival: "2027-01-06T08:36:00-05:00",
      },
    ]);
    expect(primaryHubOfSample(threeLeg)).toBe("Penn Station");
    const plan = buildRacePlan(makeReceipt([threeLeg], null));
    expect(plan.hubs).toEqual(["Penn Station"]);
    expect(plan.commuters[0].allHubs).toEqual(["Woodside", "Penn Station"]);
    expect(boardingStory(threeLeg)).toBe(
      "7:30 AM catches the 7:45 AM to Woodside.",
    );
    const interchange = positionOf(
      plan.commuters[0],
      Date.parse(threeLeg.legs[0].arrival),
    );
    expect(interchange.state).toBe("wait");
    expect(interchange.t).toBeCloseTo(0.39);
  });

  it("freezes within a short overlap, before the second rider boards", () => {
    const ride = {
      trip: "Local",
      from: "Home station",
      to: "Downtown",
      departure: "2027-01-06T07:10:00-05:00",
      arrival: "2027-01-06T07:12:00-05:00",
    };
    const early = makePoint(420, 437, [ride]);
    const late = makePoint(421, 473, [
      {
        ...ride,
        trip: "Next",
        departure: "2027-01-06T07:11:30-05:00",
        arrival: "2027-01-06T07:48:00-05:00",
      },
    ]);
    const plan = buildRacePlan(makeReceipt([early, late], 1));
    expect(positionOf(plan.commuters[0], plan.freezeMs).state).toBe("ride");
    expect(positionOf(plan.commuters[1], plan.freezeMs).state).toBe("wait");
    expect(boardingStory(late)).toBe(
      "7:01 AM catches the 7:11:30 AM to Downtown.",
    );
  });

  it("keeps direct-only routes hubless", () => {
    const direct = makePoint(7 * 60, 7 * 60 + 45, [
      {
        trip: "D1",
        from: "Port Washington",
        to: "Penn Station",
        departure: "2027-01-06T07:12:00-05:00",
        arrival: "2027-01-06T07:40:00-05:00",
      },
    ]);
    const plan = buildRacePlan(makeReceipt([direct], null));
    expect(plan.hubs).toEqual([]);
    expect(plan.hasDirect).toBe(true);
    const mid = positionOf(
      plan.commuters[0],
      Date.parse("2027-01-06T07:26:00-05:00"),
    );
    expect(mid.state).toBe("ride");
    expect(mid.branch).toBe(-1);
  });
});
