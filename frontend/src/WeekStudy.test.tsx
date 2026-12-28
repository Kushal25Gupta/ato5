import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { StudyHighlight, WeekStudy } from "./WeekStudy";
import study from "./longIsland.json";
import type { Receipt } from "./model";

describe("frozen Long Island morning study", () => {
  it("reconciles all seven network rows with active origins and exact arrivals", () => {
    const { days } = study;
    expect(days).toHaveLength(7);
    const origins = days.flatMap((d) => d.stations);
    expect(origins).toHaveLength(864);
    expect(new Set(origins.map((s) => s.id)).size).toBe(124);
    const unresolved = origins.filter((s) => s.stats.unresolved > 0);
    expect(new Set(unresolved.map((s) => s.id)).size).toBe(19);
    days.forEach(({ date, stations, total }, i) => {
      expect(date).toBe(`2027-01-${String(4 + i).padStart(2, "0")}`);
      expect(stations.length).toBe(i < 5 ? 124 : 122);
      expect(new Set(stations.map((s) => s.id)).size).toBe(stations.length);
      expect(total.solved + total.unresolved).toBe(stations.length * 120);
      for (const key of [
        "solved",
        "unresolved",
        "free1",
        "comparable1",
        "free5",
        "comparable5",
      ] as const) {
        expect(total[key]).toBe(stations.reduce((n, s) => n + s.stats[key], 0));
      }
      const jumps = stations.flatMap((s) => s.stats.worst);
      const max = Math.max(...jumps.map((c) => c.penaltySeconds));
      expect(max).toBe([5940, 5940, 5940, 5940, 5940, 8070, 7980][i]);
      expect(total.worst).toHaveLength(i < 5 ? 10 : 9);
      expect(jumps.filter((c) => c.penaltySeconds === max)).toEqual(
        expect.arrayContaining(total.worst),
      );
      for (const c of jumps) {
        const seconds = (clock: string) =>
          Date.parse(`${date}T${clock}Z`) / 1000;
        expect(seconds(c.homeAfter) - seconds(c.homeBefore)).toBe(60);
        expect(seconds(c.arriveAfter) - seconds(c.arriveBefore)).toBe(
          c.penaltySeconds,
        );
      }
    });
    expect(study.minutes.reduce((n, m) => n + m.comparable, 0)).toBe(92722);
    expect(study.minutes.find((m) => m.homeAfter === "08:22")).toMatchObject({
      jumps: 59,
      penaltySeconds: 123570,
    });
  });

  it("keeps inactive, unresolved and zero-cost days distinct", () => {
    const [mon, , , , , sat, sun] = study.days;
    const get = (day: typeof mon, name: string) =>
      day.stations.find((s) => s.name === name)?.stats;
    expect(get(sat, "Long Island City")).toBeUndefined();
    expect(get(sat, "Greenport")).toMatchObject({
      unresolved: 120,
      comparable5: 0,
      worst: [],
    });
    expect(get(mon, "Greenport")).toMatchObject({
      unresolved: 0,
      comparable5: 115,
      free5: 115,
      worst: [],
    });
    expect(get(mon, "Mastic-Shirley")).toMatchObject({
      unresolved: 99,
      comparable1: 20,
      worst: [{ penaltySeconds: 2790 }],
    });
    expect(get(sat, "Port Washington")?.worst[0].penaltySeconds).toBe(1830);
    expect(get(sun, "Port Washington")?.worst[0].penaltySeconds).toBe(1800);
  });

  it("shows a scheduled study, independent of the simulator's custom walks or log", () => {
    const receipt = {
      city: "nyc",
      mode: "scheduled",
      origin: "LI:171",
      destination: "NYC:TimesSquare",
      accessSeconds: 1,
      egressSeconds: 2,
    } as Receipt;
    const html = renderToStaticMarkup(<WeekStudy receipt={receipt} />);
    expect(html).toContain("Show Port Washington");
    expect(html).toContain("Fixed walks: 10 min");
    expect(html).toContain("not personal history");
    expect(html).toContain("103,680");
    expect(html).toContain("10,150");
    expect(html).toContain("88,855 of 92,722");
    expect(html).toContain("71,120 of 89,490");
    expect(html).toContain("08:03 → 08:04");
    expect(html).toContain("10:21:30 → 12:36:00");
    expect(html).toContain("+134 min 30s");
    expect(html).toContain("10:25:00 → 12:38:00");
    expect(html).toContain("+133 min");
    expect(html.match(/class="weekDay"/g)).toHaveLength(7);
    expect(renderToStaticMarkup(<WeekStudy />)).not.toContain(
      "Show Port Washington",
    );
    expect(html).toContain("79.5%");
    const highlight = renderToStaticMarkup(<StudyHighlight />);
    expect(highlight).toContain("103,680");
    expect(highlight).toContain("2 h 14 min 30 s");
    expect(highlight).not.toContain("<button");
  });
});
