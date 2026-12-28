import { HistoricalReplay, ReplayResults, type Replay } from "./Replay";
import { ButterflyResults } from "./Butterfly";
import { HowBuilt } from "./HowBuilt";
import { CommuteWrapped } from "./Wrapped";
import { describe, expect, it } from "vitest";
import { renderToStaticMarkup } from "react-dom/server";
import { Chart } from "./Chart";
import { CoverageList } from "./Coverage";
import { clock, duration, type ButterflyReceipt, type Receipt } from "./model";

describe("display", () => {
  it("describes unavailable and archived cities without offering journeys", () => {
    const html = renderToStaticMarkup(
      <CoverageList
        cities={[
          {
            id: "delhi",
            name: "Delhi NCR",
            status: "archive",
            note: "Historical schedule",
            replay: false,
          },
          {
            id: "zurich",
            name: "Zürich",
            status: "unavailable",
            note: "No local timetable",
            replay: false,
          },
        ]}
      />,
    );
    expect(html).toContain("archive · No replay");
    expect(html).toContain("unavailable · No replay");
    expect(html).toContain("No local timetable");
    expect(html).not.toContain("<option");
  });
  it("keeps axis labels within a short pilot window", () => {
    const receipt = {
      samples: Array.from({ length: 30 }, (_, i) => ({
        departure: `2027-01-06T07:${String(i).padStart(2, "0")}:00+09:00`,
        arrival: "2027-01-06T08:10:00+09:00",
      })),
      cliff: null,
    } as Receipt;
    expect(
      renderToStaticMarkup(
        <Chart result={receipt} index={0} setIndex={() => {}} />,
      ),
    ).toContain("7:29");
  });
  it("keeps city time and seconds on a different machine", () => {
    expect(clock("2027-01-06T07:57:30-05:00")).toBe("7:57:30 AM");
    expect(clock("2030-01-15T13:05:00Z")).toBe("1:05 PM");
    expect(duration(450)).toBe("7 min 30s");
    expect(clock(null)).toBe("No service");
  });
  it("shows no service instead of a fabricated arrival", () => {
    const receipt = {
      samples: [{ departure: "2030-01-15T08:00:00Z", arrival: null }],
      cliff: null,
      cutoff: "2030-01-15T12:12:00Z",
    } as Receipt;
    expect(
      renderToStaticMarkup(
        <Chart result={receipt} index={0} setIndex={() => {}} />,
      ),
    ).toContain("No journey by 12:12 PM");
  });
});

describe("historical replay", () => {
  const archive: Replay = {
    date: "2026-12-23",
    mode: "EXPERIMENTAL",
    counts: { matchedTrips: 3 },
    scheduleHash: "abc",
    evidenceHash: "def",
    samples: [
      {
        departure: "07:00:00",
        scheduled: "07:52:00",
        observed: null,
        trip: null,
      },
    ],
  };
  it("labels the fixed December scope separately from the simulation", () => {
    const panel = renderToStaticMarkup(<HistoricalReplay />);
    expect(panel).toContain("23 Dec 2026");
    expect(panel).toContain("Direct trains only, no tram");
    expect(panel).toContain("Not live");
  });
  it("distinguishes unknown observations from absent service", () => {
    const html = renderToStaticMarkup(<ReplayResults data={archive} />);
    expect(html).toContain("07:52:00");
    expect(html).toContain("Unknown");
    expect(html).toContain("matched Trips");
    expect(html).toContain(">3</dd>");
  });
  it("shows evidence but no minute selector when unavailable", () => {
    const html = renderToStaticMarkup(
      <ReplayResults data={{ ...archive, mode: "UNAVAILABLE", samples: [] }} />,
    );
    expect(html).toContain("Historical replay unavailable");
    expect(html).toContain("Evidence · def");
    expect(html).not.toContain("<select");
  });
});

describe("S9 Butterfly Effect and Commute Wrapped views", () => {
  it("renders F15 Butterfly Effect gains, losses, net savings, transfer diff, and caveat", () => {
    const sample: ButterflyReceipt = {
      scenarioKey: "bf-test123456",
      city: "demo",
      origin: "A",
      destination: "D",
      mode: "fictional",
      zone: "UTC",
      cutoff: "2030-01-15T12:12:00Z",
      solver: "connection-scan-v1",
      policy: "F01",
      sources: [],
      tripId: "G1",
      tripLabel: "8:25 AM (G1) to Harbor Point",
      fromStop: "X2",
      fromStopName: "Central Exchange",
      delaySeconds: 420,
      tripStops: [{ id: "X2", name: "Central Exchange", departure: "2030-01-15T08:25:00Z" }],
      shiftedSegments: [
        {
          from: "Central Exchange",
          to: "Harbor Point",
          originalDeparture: "2030-01-15T08:25:00Z",
          delayedDeparture: "2030-01-15T08:32:00Z",
          originalArrival: "2030-01-15T08:50:00Z",
          delayedArrival: "2030-01-15T08:57:00Z",
        },
      ],
      baselineCliff: { index: 6, penaltySeconds: 1260, ties: 1 },
      delayedCliff: null,
      summary: {
        possible: 12,
        matchedFinite: 12,
        earlier: 6,
        later: 6,
        equal: 0,
        gainedService: 0,
        lostService: 0,
        unknown: 0,
        gainedSeconds: 5040,
        lostSeconds: 2520,
        netSavedSeconds: 2520,
      },
      caveat: "Single-corridor counterfactual: not observed ridership.",
      samples: [
        {
          departure: "2030-01-15T08:06:00Z",
          outcome: "EARLIER",
          baselineArrival: "2030-01-15T09:13:00Z",
          delayedArrival: "2030-01-15T08:59:00Z",
          changeSeconds: -840,
          baselineLegs: [],
          delayedLegs: [],
          changedTransfer: {
            baselineTrip: "G2",
            delayedTrip: "G1",
            atStopId: "X2",
            atStopName: "Central Exchange",
          },
        },
      ],
    };
    const html = renderToStaticMarkup(
      <ButterflyResults data={sample} onlyChanged={false} setOnlyChanged={() => {}} />,
    );
    expect(html).toContain("saves 42 min overall");
    expect(html).toContain("42 min saved net");
    expect(html).toContain("8:25 AM (G1) to Harbor Point");
    expect(html).toContain("+84 min");
    expect(html).toContain("−42 min");
    expect(html).toContain("G2 → G1 at Central Exchange");
    expect(html).toContain("bf-test123456");
    expect(html).toContain("not observed ridership");
  });

  it("renders How it's built showcase with rounded metrics and no internal stage codes", () => {
    const html = renderToStaticMarkup(<HowBuilt />);
    expect(html).toContain("System architecture");
    expect(html).toContain("/ops.html");
    expect(html).toContain("/forecast.html");
    expect(html).toContain("819 ms");
    expect(html).toContain("159 ms");
    expect(html).toContain("Kept offline");
    expect(html).not.toContain("(S6)");
    expect(html).not.toContain("(S7)");
    expect(html).not.toContain("158.973258");
  });

  it("renders human-friendly Commute Wrapped without internal jargon", () => {
    const html = renderToStaticMarkup(
      <CommuteWrapped index={0} butterfly={null} />,
    );
    expect(html).toContain("Track your own mornings");
    expect(html).toContain("Start my personal log");
    expect(html).toContain("See multi-day example");
    expect(html).not.toContain("F16");
    expect(html).not.toContain("canonical receipt");
    expect(html).not.toContain("right-censored");
    expect(html).not.toContain("hours slept");
  });
});
