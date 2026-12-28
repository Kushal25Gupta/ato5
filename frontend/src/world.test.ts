import { describe, expect, it } from "vitest";
import {
  computePointRescue,
  expired,
  shiftWallClock,
  type RoadEstimate,
} from "./worldRescue";
import type { Receipt } from "./model";
import { resolveRoute, blankPins } from "./WorldPlaces";

const sampleReceipt: Receipt = {
  city: "world:potsdam-berlin",
  origin: "WORLD:ORIGIN",
  destination: "WORLD:DEST",
  mode: "scheduled",
  zone: "Europe/Berlin",
  cutoff: "2027-01-06T13:00:00+01:00",
  solver: "transitous-motis-v5",
  policy: "world-transitous-v1",
  sources: [],
  accessSeconds: 240,
  egressSeconds: 60,
  transferSeconds: 180,
  cliff: { index: 1, penaltySeconds: 1320, ties: 1 },
  fiveMinutes: { free: 0, comparable: 0 },
  samples: [
    {
      departure: "2027-01-06T07:06:00+01:00",
      arrival: "2027-01-06T07:43:00+01:00",
      status: "REACHABLE",
      freeMinutes: 0,
      lowerBound: false,
      taxSeconds: null,
      marginSeconds: null,
      legs: [],
    },
    {
      departure: "2027-01-06T07:07:00+01:00",
      arrival: "2027-01-06T08:05:00+01:00",
      status: "REACHABLE",
      freeMinutes: 13,
      lowerBound: true,
      taxSeconds: null,
      marginSeconds: null,
      legs: [],
    },
  ],
};

const sampleRoad: RoadEstimate = {
  source: "TRANSITOUS_CAR",
  distanceMeters: 35864,
  pickupSeconds: 180,
  fastSeconds: 1840,
  slowSeconds: 2852,
  note: "OpenStreetMap road route",
};

describe("worldRescue helpers", () => {
  it("uses real elapsed minutes over a clock change and marks day rollover", () => {
    expect(
      shiftWallClock("2027-03-28T01:45:00+01:00", 30 * 60, "Europe/Berlin"),
    ).toBe("3:15 AM");
    expect(
      shiftWallClock("2027-01-06T00:10:00+05:30", -25 * 60, "Asia/Kolkata"),
    ).toContain("Jan 5");
  });

  it("keeps typed text separate from matched places and coordinate input", () => {
    const stop = {
      lat: 52.39,
      lon: 13.06,
      label: "Potsdam",
      zone: "Europe/Berlin",
      subtitle: "Germany",
    };
    const route = { origin: stop, destination: "Winterthur" };
    expect(resolveRoute(route, null)).toBeNull();
    expect(resolveRoute(route, blankPins)).toBeNull();
    const pins = {
      originLat: "28.4593",
      originLon: "77.0725",
      destinationLat: "28.5708",
      destinationLon: "77.3261",
      zone: "Asia/Kolkata",
    };
    expect(resolveRoute(route, pins)).toMatchObject({
      originLat: 28.4593,
      originLabel: "Start pin",
      destinationLabel: "End pin",
      zone: "Asia/Kolkata",
    });
    for (const edit of [
      { zone: "" },
      { originLon: "" },
      { destinationLat: "91" },
      { originLat: "NaN" },
    ])
      expect(resolveRoute(route, { ...pins, ...edit })).toBeNull();
  });

  it("never extends the original fetch timestamp on a cached result", () => {
    const plan = { fetchedAt: "2027-01-06T07:00:00Z" };
    const now = Date.parse(plan.fetchedAt);
    expect(expired(plan, now + 59999, true)).toBe(false);
    expect(expired(plan, now + 60000, true)).toBe(true);
    expect(expired(plan, now + 60000, false)).toBe(false);
    expect(expired(plan, now + 3600000, false)).toBe(true);
    expect(expired({ fetchedAt: "bad" }, now, false)).toBe(true);
  });

  it("identifies when a cab beats transit right after a cliff", () => {
    const before = computePointRescue(sampleReceipt, sampleRoad, 0);
    expect(before.verdict).toBe("CAB_LIGHT_TRAFFIC");

    const afterCliff = computePointRescue(sampleReceipt, sampleRoad, 1);
    expect(afterCliff.verdict).toBe("CAB_BEATS_BOTH");
    expect(afterCliff.savesBusyMinutes).toBe(7);
    expect(afterCliff.savesFastMinutes).toBe(24);
    expect(afterCliff.cabFastClock).toBe("7:41 AM");
    expect(afterCliff.cabSlowClock).toBe("7:58 AM");
  });

  it("handles unavailable road estimates cleanly", () => {
    const none = computePointRescue(
      sampleReceipt,
      { ...sampleRoad, source: "UNAVAILABLE", fastSeconds: 0, slowSeconds: 0 },
      1,
    );
    expect(none.available).toBe(false);
    expect(none.verdict).toBe("UNAVAILABLE");
  });
});
