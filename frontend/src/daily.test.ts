import { describe, expect, it } from "vitest";
import { lastStart } from "./Daily";
import type { Receipt } from "./model";

describe("daily deadline", () => {
  it("requires a known arrival, counts seconds and includes equality", () => {
    const receipt = {
      samples: ["09:20:00", "09:30:00", "09:30:30", null].map((time) => ({
        arrival: time ? `2026-12-27T${time}-05:00` : null,
      })),
    } as Receipt;
    expect(lastStart(receipt, "09:30")).toBe(1);
    expect(lastStart(receipt, "09:31")).toBe(2);
    expect(lastStart(receipt, "09:19")).toBe(-1);
    expect(lastStart(receipt, "")).toBe(-1);
  });
});
