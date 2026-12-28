import { describe, it, expect } from "vitest";
import {
  coordinates,
  place,
  scheduleInput,
  example,
  examples,
  transitPlaces,
} from "./CommuteDraft";
import { fit, project, unproject } from "./SlippyMap";
import { preset, type City } from "./model";

describe("place selection", () => {
  it("keeps missing values distinct from the equator and prime meridian", () => {
    expect(coordinates(place("A"))).toBeNull();
    expect(coordinates(place("B", 0, 0))).toEqual({ lat: 0, lon: 0 });
    expect(coordinates(place("A", 91, 1))).toBeNull();
    expect(coordinates(place("A", 45, 181))).toBeNull();
    expect(coordinates(place("A", 45))).toBeNull();
  });
  it("starts with the actual selected endpoints, not the first two locations", () => {
    const city = {
      stops: [
        { id: "A", role: "origin", name: "A" },
        { id: "B", role: "origin", name: "B" },
        { id: "C", role: "destination", name: "C", lat: 28, lon: 77 },
      ],
    } as City;
    expect(transitPlaces(city, preset(city)).destination).toEqual(
      place("C", 28, 77),
    );
  });
  it("round trips map pins and takes the short path across the date line", () => {
    const pin = { lat: 20.266, lon: 76.38 };
    expect(unproject(project(pin)).lat).toBeCloseTo(pin.lat, 6);
    expect(unproject(project(pin)).lon).toBeCloseTo(pin.lon, 6);
    const view = fit(
      project({ lat: 0, lon: 179.9 }),
      project({ lat: 0, lon: -179.9 }),
      420,
      300,
    );
    expect(Math.abs(unproject(view).lon)).toBeCloseTo(180);
    expect(view.zoom).toBeGreaterThan(8);
  });
  it("fits both endpoints within a small map without stretching tiles", () => {
    const a = project({ lat: 40.83, lon: -73.68 }),
      b = project({ lat: 40.75, lon: -73.98 });
    for (const [w, h] of [
      [276, 182],
      [426, 350],
    ]) {
      const view = fit(a, b, w, h),
        pixels = 256 * 2 ** view.zoom;
      for (const p of [a, b]) {
        expect(Math.abs(view.x - p.x) * pixels).toBeLessThan(w / 2 - 20);
        expect(Math.abs(view.y - p.y) * pixels).toBeLessThan(h / 2 - 40);
      }
    }
  });
  it("sends only currently selected schedule options and preserves zero minute walks", () => {
    const custom = example(examples[0]);
    const first = scheduleInput({ ...custom, access: "0" });
    expect(first.accessSeconds).toBe(0);
    expect(first.departures).toHaveLength(5);
    expect(first.leg2Departures).toHaveLength(4);
    const direct = scheduleInput({
      ...custom,
      connection: false,
      frequent: true,
    });
    expect(direct.leg2Departures).toBeUndefined();
    expect(direct.departures).toBeUndefined();
    expect(direct.headwayMinutes).toBe(20);
  });
});
