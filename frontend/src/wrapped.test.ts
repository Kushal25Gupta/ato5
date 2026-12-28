import { describe, expect, it } from "vitest";
import { buildPickupIcs } from "./ics";
import {
  estimateWalkSeconds,
  haversineMeters,
  isDestinationStop,
  isOriginStop,
} from "./model";
import {
  FICTIONAL_WRAPPED_SAMPLE,
  redactedPreview,
  removeReceipt,
  summarizeByMode,
  upsertReceipt,
  type WrappedReceipt,
  type WrappedReceiptInput,
} from "./wrapped";

function make(overrides: Partial<WrappedReceiptInput> = {}): WrappedReceiptInput {
  return {
    localDate: "2030-01-15",
    commuteLabel: "Morning commute",
    direction: "outbound",
    evidenceMode: "scheduled",
    status: "complete",
    freeMinutes: 5,
    cityName: "New York City",
    corridor: "Port Washington → Times Square",
    departureTime: "07:37",
    cliffPenaltySeconds: 2160,
    cliffDeparture: "08:57",
    luckyDelaySavedSeconds: null,
    luckyDelayNote: null,
    ...overrides,
  };
}

describe("F16 Commute Wrapped", () => {
  it("counts 13 modelled minutes across 2 complete mornings, deduplicates retries, and separates unknown and censored days", () => {
    let list: WrappedReceipt[] = [];
    // Two distinct eligible mornings: 5 min and 8 min
    list = upsertReceipt(list, make({ localDate: "2030-01-15", freeMinutes: 5 }));
    list = upsertReceipt(list, make({ localDate: "2030-01-16", freeMinutes: 8 }));
    // Duplicate retry of the first morning (case/whitespace variation too)
    list = upsertReceipt(
      list,
      make({
        localDate: "2030-01-15",
        commuteLabel: "  morning commute ",
        freeMinutes: 5,
      }),
    );
    // One unknown day and one right-censored day in the same mode
    list = upsertReceipt(
      list,
      make({
        localDate: "2030-01-17",
        status: "unknown",
        freeMinutes: null,
        cliffPenaltySeconds: null,
      }),
    );
    list = upsertReceipt(
      list,
      make({
        localDate: "2030-01-18",
        status: "censored",
        freeMinutes: 5,
        cliffPenaltySeconds: null,
      }),
    );

    const summaries = summarizeByMode(list);
    expect(summaries).toHaveLength(1);
    const s = summaries[0];
    expect(s.evidenceMode).toBe("scheduled");
    expect(s.totalReceipts).toBe(4);
    expect(s.completeCount).toBe(2);
    expect(s.modelledFreeMinutes).toBe(13);
    expect(s.unknownCount).toBe(1);
    expect(s.censoredCount).toBe(1);
    expect(s.censoredLowerBoundMinutes).toBe(5);
    expect(s.weekdays).toHaveLength(2);
    expect(s.luckyDelay).toBeNull();

    // Replaying the exact same receipts changes no total.
    const replayed = list.reduce<WrappedReceipt[]>(
      (acc, r) => upsertReceipt(acc, r),
      list,
    );
    expect(summarizeByMode(replayed)).toEqual(summaries);
  });

  it("keeps evidence modes strictly separate and omits unsupported weekday patterns", () => {
    let list: WrappedReceipt[] = [];
    list = upsertReceipt(
      list,
      make({ localDate: "2026-12-23", evidenceMode: "scheduled", freeMinutes: 6 }),
    );
    list = upsertReceipt(
      list,
      make({
        localDate: "2026-12-23",
        evidenceMode: "historical_replay",
        freeMinutes: 4,
        luckyDelaySavedSeconds: 585,
        luckyDelayNote: "07:01 observed arrived earlier than scheduled baseline",
      }),
    );
    const summaries = summarizeByMode(list);
    expect(summaries.map((s) => s.evidenceMode)).toEqual([
      "scheduled",
      "historical_replay",
    ]);
    // Single weekday each -> weekday patterns omitted instead of fabricated.
    expect(summaries[0].weekdays).toEqual([]);
    expect(summaries[1].weekdays).toEqual([]);
    expect(summaries[0].modelledFreeMinutes).toBe(6);
    expect(summaries[1].modelledFreeMinutes).toBe(4);
    expect(summaries[1].luckyDelay?.savedSeconds).toBe(585);
  });

  it("redacts station names, city names, commute labels, and exact days in share preview", () => {
    const [summary] = summarizeByMode([
      ...upsertReceipt(
        upsertReceipt([], make({ localDate: "2030-01-15", freeMinutes: 5 })),
        make({
          localDate: "2030-01-16",
          freeMinutes: 8,
          commuteLabel: "My Secret Home Office",
          cityName: "New York City",
          corridor: "Port Washington → Times Square",
        }),
      ),
    ]);
    const text = redactedPreview(summary);
    expect(text).toContain("13 min across 2 complete mornings");
    expect(text).toContain("not measured sleep");
    expect(text).not.toContain("Port Washington");
    expect(text).not.toContain("Times Square");
    expect(text).not.toContain("New York");
    expect(text).not.toContain("Secret Home Office");
    expect(text).not.toContain("2030-01-15");
  });

  it("ships a clearly labelled F16 fictional sample and supports single deletion", () => {
    const [sample] = summarizeByMode(FICTIONAL_WRAPPED_SAMPLE);
    expect(sample.evidenceMode).toBe("fictional");
    expect(sample.modelledFreeMinutes).toBe(13);
    expect(sample.completeCount).toBe(2);
    expect(sample.unknownCount).toBe(1);
    expect(sample.censoredCount).toBe(1);

    const smaller = removeReceipt(
      FICTIONAL_WRAPPED_SAMPLE,
      FICTIONAL_WRAPPED_SAMPLE[0].id,
    );
    expect(smaller).toHaveLength(FICTIONAL_WRAPPED_SAMPLE.length - 1);
  });

  it("exports Android PickupCalendar-compatible .ics files for selected departures", () => {
    const out = buildPickupIcs(
      {
        id: "nyc",
        name: "New York City",
        date: "2027-01-06",
        zone: "America/New_York",
        start: "2027-01-06T07:00:00-05:00",
        minutes: 120,
        accessSeconds: 600,
        egressSeconds: 300,
        transferSeconds: 180,
        note: "",
        stops: [
          { id: "LI:171", name: "Port Washington", role: "origin" },
          { id: "NYC:TimesSquare", name: "Times Square", role: "destination" },
        ],
      },
      {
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
        cliff: null,
        fiveMinutes: { free: 0, comparable: 0 },
        samples: [
          {
            departure: "2027-01-06T07:37:00-05:00",
            arrival: "2027-01-06T08:40:00-05:00",
            status: "REACHABLE",
            freeMinutes: 5,
            lowerBound: false,
            taxSeconds: 0,
            marginSeconds: null,
            legs: [],
          },
        ],
      },
      0,
      new Date("2026-12-25T12:00:00Z"),
    );
    expect(out.filename).toBe("ato5-pickup-nyc-0737.ics");
    expect(out.content).toContain("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n");
    expect(out.content).toContain("SEQUENCE:1\r\nSTATUS:CONFIRMED\r\n");
    expect(out.content).toContain("DTSTART;TZID=America/New_York:20270106T073700\r\n");
    expect(out.content).toContain("END:VEVENT\r\nEND:VCALENDAR\r\n");
  });

  it("computes walking distance/time and exports custom-city coordinates cleanly to .ics", () => {
    const meters = haversineMeters(20.266, 76.38, 20.269, 76.381);
    expect(meters).toBeGreaterThan(300);
    expect(meters).toBeLessThan(400);
    expect(estimateWalkSeconds(meters)).toBeGreaterThanOrEqual(280);
    expect(isOriginStop({ id: "X", name: "Hub", role: "both" })).toBe(true);
    expect(isDestinationStop({ id: "X", name: "Hub", role: "both" })).toBe(true);

    const out = buildPickupIcs(
      {
        id: "custom:fairview",
        name: "Fairview",
        date: "2027-01-06",
        zone: "Asia/Kolkata",
        start: "2027-01-06T07:00:00+05:30",
        minutes: 60,
        accessSeconds: 360,
        egressSeconds: 180,
        transferSeconds: 180,
        note: "",
        stops: [],
      },
      {
        city: "custom:fairview",
        origin: "CUSTOM:ORIGIN",
        destination: "CUSTOM:DEST",
        accessSeconds: 360,
        egressSeconds: 180,
        transferSeconds: 180,
        mode: "custom",
        zone: "Asia/Kolkata",
        cutoff: "2027-01-06T13:00:00+05:30",
        solver: "connection-scan-v1",
        policy: "custom-schedule-v1",
        sources: [],
        cliff: null,
        fiveMinutes: { free: 0, comparable: 0 },
        resolvedLocation: {
          originLabel: "Market Square",
          originLat: 20.266,
          originLon: 76.38,
          originStopId: "CUSTOM:ORIGIN",
          originStopName: "Market Square",
          originDistanceMeters: null,
          destinationLabel: "City Library",
          destinationLat: 20.295,
          destinationLon: 76.389,
          destinationStopId: "CUSTOM:DEST",
          destinationStopName: "City Library",
          destinationDistanceMeters: null,
        },
        samples: [
          {
            departure: "2027-01-06T07:09:00+05:30",
            arrival: "2027-01-06T07:45:00+05:30",
            status: "REACHABLE",
            freeMinutes: 0,
            lowerBound: false,
            taxSeconds: 1500,
            marginSeconds: null,
            legs: [],
          },
        ],
      },
      0,
      new Date("2026-12-25T12:00:00Z"),
    );
    expect(out.filename).toBe("ato5-pickup-custom-fairview-0709.ics");
    expect(out.content).toContain("UID:ato5-custom-fairview-20270106T070900@ato5.local\r\n");
    expect(out.content).toContain("LOCATION:Market Square (20.2660, 76.3800)\r\n");
    expect(out.content).not.toContain("GEO:");
  });
});
