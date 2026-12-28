export type EvidenceMode = "fictional" | "scheduled" | "historical_replay";
export type Direction = "outbound" | "return";
export type ReceiptStatus = "complete" | "censored" | "unknown";

export type WrappedReceipt = {
  id: string;
  localDate: string;
  commuteLabel: string;
  direction: Direction;
  evidenceMode: EvidenceMode;
  status: ReceiptStatus;
  freeMinutes: number | null;
  cityName: string;
  corridor: string;
  departureTime: string;
  cliffPenaltySeconds: number | null;
  cliffDeparture: string | null;
  luckyDelaySavedSeconds: number | null;
  luckyDelayNote: string | null;
};

export type WrappedReceiptInput = Omit<WrappedReceipt, "id">;

export type WeekdayStat = {
  weekday: string;
  order: number;
  completeCount: number;
  modelledFreeMinutes: number;
  meanMinutes: number;
};

export type ModeSummary = {
  evidenceMode: EvidenceMode;
  totalReceipts: number;
  periodStart: string;
  periodEnd: string;
  completeCount: number;
  modelledFreeMinutes: number;
  censoredCount: number;
  censoredLowerBoundMinutes: number;
  unknownCount: number;
  costliestCliff: {
    localDate: string;
    corridor: string;
    departureTime: string;
    penaltySeconds: number;
  } | null;
  luckyDelay: {
    localDate: string;
    corridor: string;
    savedSeconds: number;
    note: string;
  } | null;
  weekdays: WeekdayStat[];
};

export type WrappedState = {
  optedIn: boolean;
  receipts: WrappedReceipt[];
};

export const WRAPPED_STORAGE_KEY = "ato5.wrapped.v1";

const WEEKDAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"] as const;

export function canonicalReceiptId(
  localDate: string,
  commuteLabel: string,
  direction: Direction,
  evidenceMode: EvidenceMode,
): string {
  const cleanLabel = commuteLabel.trim().toLowerCase().replace(/\s+/g, " ");
  return `${evidenceMode}|${localDate}|${cleanLabel}|${direction}`;
}

/** Deduplicate by (evidenceMode, localDate, normalized commuteLabel, direction). */
export function upsertReceipt(
  existing: readonly WrappedReceipt[],
  input: WrappedReceiptInput,
): WrappedReceipt[] {
  const commuteLabel = input.commuteLabel.trim() || "Commute";
  const status: ReceiptStatus = input.status;
  const freeMinutes =
    status === "unknown"
      ? null
      : input.freeMinutes != null && Number.isFinite(input.freeMinutes) && input.freeMinutes >= 0
        ? Math.floor(input.freeMinutes)
        : 0;
  const record: WrappedReceipt = {
    ...input,
    commuteLabel,
    status,
    freeMinutes,
    cliffPenaltySeconds:
      input.cliffPenaltySeconds != null && input.cliffPenaltySeconds > 0
        ? Math.floor(input.cliffPenaltySeconds)
        : null,
    luckyDelaySavedSeconds:
      input.luckyDelaySavedSeconds != null &&
      input.luckyDelaySavedSeconds > 0 &&
      input.luckyDelayNote?.trim()
        ? Math.floor(input.luckyDelaySavedSeconds)
        : null,
    luckyDelayNote:
      input.luckyDelaySavedSeconds != null &&
      input.luckyDelaySavedSeconds > 0 &&
      input.luckyDelayNote?.trim()
        ? input.luckyDelayNote.trim()
        : null,
    id: canonicalReceiptId(
      input.localDate,
      commuteLabel,
      input.direction,
      input.evidenceMode,
    ),
  };
  const next = existing.filter((item) => item.id !== record.id);
  next.push(record);
  next.sort((a, b) =>
    a.localDate === b.localDate
      ? a.id.localeCompare(b.id)
      : a.localDate.localeCompare(b.localDate),
  );
  return next;
}

export function removeReceipt(
  existing: readonly WrappedReceipt[],
  id: string,
): WrappedReceipt[] {
  return existing.filter((item) => item.id !== id);
}

/** Aggregate strictly within each evidence mode; never mix modes or add censored/unknown into complete totals. */
export function summarizeByMode(
  receipts: readonly WrappedReceipt[],
): ModeSummary[] {
  // Always deduplicate defensively in case stored data had stale duplicates.
  const deduped = receipts.reduce<WrappedReceipt[]>(
    (acc, r) => upsertReceipt(acc, r),
    [],
  );
  const modes: EvidenceMode[] = ["scheduled", "historical_replay", "fictional"];
  const summaries: ModeSummary[] = [];

  for (const mode of modes) {
    const items = deduped.filter((r) => r.evidenceMode === mode);
    if (items.length === 0) continue;

    let completeCount = 0;
    let modelledFreeMinutes = 0;
    let censoredCount = 0;
    let censoredLowerBoundMinutes = 0;
    let unknownCount = 0;
    let costliestCliff: ModeSummary["costliestCliff"] = null;
    let luckyDelay: ModeSummary["luckyDelay"] = null;
    const byDay = new Map<
      number,
      { weekday: string; count: number; total: number }
    >();

    for (const item of items) {
      if (item.status === "complete" && item.freeMinutes != null) {
        completeCount++;
        modelledFreeMinutes += item.freeMinutes;
        const dayIndex = new Date(`${item.localDate}T12:00:00Z`).getUTCDay();
        const cur = byDay.get(dayIndex) ?? {
          weekday: WEEKDAYS[dayIndex],
          count: 0,
          total: 0,
        };
        cur.count++;
        cur.total += item.freeMinutes;
        byDay.set(dayIndex, cur);
      } else if (item.status === "censored") {
        censoredCount++;
        censoredLowerBoundMinutes += item.freeMinutes ?? 0;
      } else {
        unknownCount++;
      }

      if (
        item.cliffPenaltySeconds != null &&
        item.cliffPenaltySeconds > 0 &&
        (!costliestCliff ||
          item.cliffPenaltySeconds > costliestCliff.penaltySeconds)
      ) {
        costliestCliff = {
          localDate: item.localDate,
          corridor: item.corridor,
          departureTime: item.cliffDeparture ?? item.departureTime,
          penaltySeconds: item.cliffPenaltySeconds,
        };
      }

      if (
        item.luckyDelaySavedSeconds != null &&
        item.luckyDelaySavedSeconds > 0 &&
        item.luckyDelayNote &&
        (!luckyDelay || item.luckyDelaySavedSeconds > luckyDelay.savedSeconds)
      ) {
        luckyDelay = {
          localDate: item.localDate,
          corridor: item.corridor,
          savedSeconds: item.luckyDelaySavedSeconds,
          note: item.luckyDelayNote,
        };
      }
    }

    const weekdays: WeekdayStat[] =
      byDay.size >= 2
        ? Array.from(byDay.entries())
            .sort(([a], [b]) => ((a + 6) % 7) - ((b + 6) % 7))
            .map(([order, stat]) => ({
              weekday: stat.weekday,
              order,
              completeCount: stat.count,
              modelledFreeMinutes: stat.total,
              meanMinutes: Math.round((stat.total / stat.count) * 10) / 10,
            }))
        : [];

    summaries.push({
      evidenceMode: mode,
      totalReceipts: items.length,
      periodStart: items[0].localDate,
      periodEnd: items[items.length - 1].localDate,
      completeCount,
      modelledFreeMinutes,
      censoredCount,
      censoredLowerBoundMinutes,
      unknownCount,
      costliestCliff,
      luckyDelay,
      weekdays,
    });
  }
  return summaries;
}

export function modeLabel(mode: EvidenceMode): string {
  switch (mode) {
    case "scheduled":
      return "Timetable estimates";
    case "historical_replay":
      return "Past-day replays";
    case "fictional":
      return "Example recap";
  }
}

function fmtPenalty(seconds: number): string {
  const m = Math.floor(seconds / 60);
  const s = seconds % 60;
  return s ? `${m} min ${s}s` : `${m} min`;
}

/**
 * Redacted plain-text summary for manual copy. Omits city names, stations,
 * personal commute labels and exact dates.
 */
export function redactedPreview(summary: ModeSummary): string {
  const lines = [
    `ato5 Commute Wrapped · ${modeLabel(summary.evidenceMode)} (Private share preview)`,
    `Saved mornings: ${summary.totalReceipts} (${summary.periodStart.slice(0, 7)} – ${summary.periodEnd.slice(0, 7)})`,
    `Free snooze time: ${summary.modelledFreeMinutes} min across ${summary.completeCount} complete morning${summary.completeCount === 1 ? "" : "s"}`,
    `Counted separately: ${summary.censoredCount} hit window end · ${summary.unknownCount} no data`,
  ];
  if (summary.costliestCliff) {
    lines.push(
      `Costliest cliff: +${fmtPenalty(summary.costliestCliff.penaltySeconds)} (stations & dates redacted)`,
    );
  }
  if (summary.luckyDelay) {
    lines.push(
      `Largest comparable delay gain: ${fmtPenalty(summary.luckyDelay.savedSeconds)} earlier vs baseline (details redacted)`,
    );
  }
  if (summary.weekdays.length >= 2) {
    lines.push(
      `Weekdays observed: ${summary.weekdays.map((w) => `${w.weekday} ${w.meanMinutes}m avg (n=${w.completeCount})`).join(" · ")}`,
    );
  }
  lines.push(
    "Modelled timetable windows only — not measured sleep or annualized totals. Manual local export.",
  );
  return lines.join("\n");
}

/** Clearly marked F16 fictional sample recap used only when the user has no saved history. */
export const FICTIONAL_WRAPPED_SAMPLE: readonly WrappedReceipt[] = [
  {
    localDate: "2030-01-15",
    commuteLabel: "Sample morning",
    direction: "outbound" as const,
    evidenceMode: "fictional" as const,
    status: "complete" as const,
    freeMinutes: 5,
    cityName: "Sample town",
    corridor: "Maple Street → Harbor Point",
    departureTime: "08:00",
    cliffPenaltySeconds: 1260,
    cliffDeparture: "08:06",
    luckyDelaySavedSeconds: 840,
    luckyDelayNote: "Delaying train G1 by 7 min saved 14 min for the 8:06 AM start",
  },
  {
    localDate: "2030-01-16",
    commuteLabel: "Sample morning",
    direction: "outbound" as const,
    evidenceMode: "fictional" as const,
    status: "complete" as const,
    freeMinutes: 8,
    cityName: "Sample town",
    corridor: "Maple Street → Harbor Point",
    departureTime: "07:57",
    cliffPenaltySeconds: 1260,
    cliffDeparture: "08:06",
    luckyDelaySavedSeconds: null,
    luckyDelayNote: null,
  },
  {
    localDate: "2030-01-17",
    commuteLabel: "Sample morning",
    direction: "outbound" as const,
    evidenceMode: "fictional" as const,
    status: "unknown" as const,
    freeMinutes: null,
    cityName: "Sample town",
    corridor: "Maple Street → Harbor Point",
    departureTime: "08:00",
    cliffPenaltySeconds: null,
    cliffDeparture: null,
    luckyDelaySavedSeconds: null,
    luckyDelayNote: null,
  },
  {
    localDate: "2030-01-18",
    commuteLabel: "Sample morning",
    direction: "outbound" as const,
    evidenceMode: "fictional" as const,
    status: "censored" as const,
    freeMinutes: 5,
    cityName: "Sample town",
    corridor: "Maple Street → Harbor Point",
    departureTime: "08:06",
    cliffPenaltySeconds: null,
    cliffDeparture: null,
    luckyDelaySavedSeconds: null,
    luckyDelayNote: null,
  },
].reduce<WrappedReceipt[]>((acc, item) => upsertReceipt(acc, item), []);

export function loadWrappedState(): WrappedState {
  try {
    const raw = window.localStorage.getItem(WRAPPED_STORAGE_KEY);
    if (!raw) return { optedIn: false, receipts: [] };
    const parsed = JSON.parse(raw) as Partial<WrappedState>;
    const optedIn = parsed.optedIn === true;
    const receipts =
      optedIn && Array.isArray(parsed.receipts)
        ? parsed.receipts.reduce<WrappedReceipt[]>(
            (acc, r) => upsertReceipt(acc, r),
            [],
          )
        : [];
    return { optedIn, receipts };
  } catch {
    return { optedIn: false, receipts: [] };
  }
}

export function saveWrappedState(state: WrappedState): void {
  try {
    if (!state.optedIn) {
      window.localStorage.removeItem(WRAPPED_STORAGE_KEY);
      return;
    }
    window.localStorage.setItem(WRAPPED_STORAGE_KEY, JSON.stringify(state));
  } catch {
    /* ignore quota/private-mode storage failure */
  }
}

export function clearWrappedState(): void {
  try {
    window.localStorage.removeItem(WRAPPED_STORAGE_KEY);
  } catch {
    /* ignore */
  }
}
