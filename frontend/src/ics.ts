import type { City, Receipt } from "./model";

function formatLocalStamp(isoWithOffset: string): string {
  const core = isoWithOffset.slice(0, 19);
  return core.replace(/[-:]/g, "");
}

function formatUtcStamp(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return (
    date.getUTCFullYear() +
    pad(date.getUTCMonth() + 1) +
    pad(date.getUTCDate()) +
    "T" +
    pad(date.getUTCHours()) +
    pad(date.getUTCMinutes()) +
    pad(date.getUTCSeconds()) +
    "Z"
  );
}

function cleanText(raw: string): string {
  return raw.replace(/[\r\n\t]+/g, " ").trim().slice(0, 120);
}

/**
 * Generates a strict VCALENDAR 2.0 single-event .ics file accepted directly by
 * the Android app's PickupCalendar parser (Review .ics file).
 */
export function buildPickupIcs(
  city: City,
  receipt: Receipt,
  index: number,
  now = new Date(),
): { filename: string; content: string; departureTime: string } {
  const sample = receipt.samples[index];
  if (!sample) throw new Error("Select a departure minute first.");
  const loc = receipt.resolvedLocation;
  const originName =
    loc?.originLabel ||
    city.stops.find((s) => s.id === receipt.origin)?.name ||
    receipt.origin;
  const destName =
    loc?.destinationLabel ||
    city.stops.find((s) => s.id === receipt.destination)?.name ||
    receipt.destination;
  const localStamp = formatLocalStamp(sample.departure);
  const zone = receipt.zone || city.zone;
  const dtStart =
    zone === "UTC"
      ? `DTSTART:${localStamp}Z`
      : `DTSTART;TZID=${zone}:${localStamp}`;
  const slug = city.id.replace(/[^A-Za-z0-9._-]/g, "-");
  const uid = `ato5-${slug}-${localStamp}@ato5.local`;
  const summary = cleanText(`ato5 leave home · ${originName} to ${destName}`);
  const locationText =
    loc?.originLat != null && loc?.originLon != null
      ? cleanText(
          `${originName} (${loc.originLat.toFixed(4)}, ${loc.originLon.toFixed(4)})`,
        )
      : cleanText(`${city.name} · ${originName}`);
  const lines = [
    "BEGIN:VCALENDAR",
    "VERSION:2.0",
    "PRODID:-//Five More//ato5 Web Export//EN",
    "BEGIN:VEVENT",
    `UID:${uid}`,
    `DTSTAMP:${formatUtcStamp(now)}`,
    "SEQUENCE:1",
    "STATUS:CONFIRMED",
    dtStart,
    `SUMMARY:${summary}`,
    `LOCATION:${locationText}`,
    "END:VEVENT",
    "END:VCALENDAR",
  ];
  const hhmm = sample.departure.slice(11, 16).replace(":", "");
  return {
    filename: `ato5-pickup-${slug}-${hhmm}.ics`,
    content: lines.join("\r\n") + "\r\n",
    departureTime: sample.departure,
  };
}

export function downloadPickupIcs(
  city: City,
  receipt: Receipt,
  index: number,
): string {
  const { filename, content } = buildPickupIcs(city, receipt, index);
  const blob = new Blob([content], { type: "text/calendar;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
  return filename;
}
