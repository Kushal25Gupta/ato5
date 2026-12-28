import { describe, expect, it } from "vitest";
import { pcm16 } from "./voice";
import { spokenQuestion } from "./voiceText";

describe("one-turn voice questions", () => {
  it.each([
    ["Arrive by nine thirty a.m.?", "Arrive by 9:30 am?"],
    ["Arrive by nine oh five?", "Arrive by 9:05?"],
    ["Can I arrive by 930?", "Can I arrive by 9:30?"],
    ["Can I arrive by nine?", "Can I arrive by 9:00?"],
    [
      "What if the eight thirty-two is seven minutes late?",
      "What if the 8:32 is 7 minutes late?",
    ],
    [
      "What if the 8:25 has a 7-minute delay?",
      "What if the 8:25 has a 7 minute delay?",
    ],
    [
      "What if the 8:25 is 7 minutes late?",
      "What if the 8:25 is 7 minutes late?",
    ],
    ["Set an alarm for tomorrow", "Set an alarm for tomorrow"],
    ["From Noida Sector 18 by 09:30", "From Noida Sector 18 by 09:30"],
  ])("normalizes %s", (spoken, expected) => {
    expect(spokenQuestion(spoken)).toBe(expected);
  });

  it("encodes signed mono samples in little endian and saturates outside ±1", () => {
    const samples = new Float32Array([-2, -1, -0.5, 0, 0.5, 1, 2]);
    expect(Array.from(new Uint8Array(pcm16(samples)))).toEqual([
      0, 128, 0, 128, 0, 192, 0, 0, 0, 64, 255, 127, 255, 127,
    ]);
    expect(pcm16(new Float32Array(1280)).byteLength).toBe(2560);
  });
});
