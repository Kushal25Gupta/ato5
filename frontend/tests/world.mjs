import assert from "node:assert/strict";
import { createServer } from "node:http";
import { once } from "node:events";

// Local, invented MOTIS responses. Exercise the real browser, dispatcher and Java planner
// without sending test traffic to a volunteer service or relying on a particular service date.
export async function worldFixture() {
  const server = createServer((req, res) => {
    const url = new URL(req.url, "http://localhost");
    res.setHeader("Content-Type", "application/json");
    if (url.pathname === "/api/v1/geocode") {
      res.end(
        JSON.stringify(
          ["East", "West"].map((name, i) => ({
            type: "STOP",
            name: `Example ${name}`,
            country: "DE",
            lat: 52.394 + i * 0.001,
            lon: 13.067,
            tz: "Europe/Berlin",
            modes: ["BUS"],
            id: String(i),
          })),
        ),
      );
      return;
    }
    if (url.pathname !== "/api/v5/plan") {
      res.writeHead(404).end();
      return;
    }
    const start = Date.parse(url.searchParams.get("time"));
    const stamp = (m) => new Date(start + m * 60000).toISOString();
    const from = url.searchParams.get("fromPlace");
    const mode = from.startsWith("28.")
      ? "COACH"
      : from.startsWith("52.395")
        ? "BUS"
        : "REGIONAL_RAIL";
    const itineraries = [
      [6, 43],
      [20, 65],
      [28, 66],
      [46, 82],
      [66, 103],
      [80, 125],
      [88, 126],
      [106, 142],
      [126, 163],
    ].map(([a, b]) => ({
      startTime: stamp(a),
      endTime: stamp(b),
      legs: [
        {
          startTime: stamp(a),
          endTime: stamp(b - 11),
          mode,
          from: { name: "Origin" },
          to: { name: "Example Station" },
          routeShortName: "T1",
          agencyName: "Example Transport",
          tripId: `trip-${a}`,
        },
        {
          mode: "WALK",
          startTime: stamp(b - 11),
          endTime: stamp(b),
          from: { name: "Example Station" },
          to: { name: "END" },
        },
      ],
    }));
    res.end(
      JSON.stringify({
        itineraries,
        direct: [{ duration: 1840, legs: [{ mode: "CAR", distance: 35864 }] }],
      }),
    );
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  return server;
}

export async function checkWorld(page, url, shot) {
  const button = (name) => page.getByRole("button", { name, exact: true });
  await page.goto(url + "/?tab=daily&scope=world");
  await page.getByRole("heading", { name: "When should I leave?" }).waitFor();
  const simulate = page.locator(".worldRunBtn"),
    wake = page.locator(".wakeHero strong");
  const download = button("Export departure for Android");
  const origin = page.locator("#world-origin");
  const response = () =>
    page.waitForResponse((r) => r.url().endsWith("/v1/world/simulate"));
  await button("Pick date").click();
  await page.getByLabel("Window starts").fill("15:00");
  const [first] = await Promise.all([
    response(),
    button("Potsdam → Berlin").click(),
  ]);
  assert.equal(first.status(), 200);
  assert.equal(first.request().postDataJSON().when, "tomorrow");
  assert.equal(first.request().postDataJSON().startTime, "07:00");
  assert.equal(await wake.innerText(), "7:21 AM");
  assert.equal(await download.count(), 1);
  const lastLeg = page.locator(".dayTrips > div").last();
  assert.match(await lastLeg.innerText(), /Walk · 11 min/);
  assert.match(
    await lastLeg.innerText(),
    /Example Station → Berlin Alexanderplatz/,
  );
  for (const width of [320, 390, 1440]) {
    await page.setViewportSize({ width, height: 844 });
    assert(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
      `planner overflow ${width}`,
    );
    if (width === 390) await shot("world-test-mobile");
  }
  await page.getByRole("button", { name: /Test missed cliff/ }).click();
  assert.equal(await wake.count(), 0);
  assert.equal(await download.count(), 0);
  await page.locator(".dayReset").click();
  await download.waitFor();
  await page.getByLabel("Arrive by").fill("07:05");
  assert.equal(await download.count(), 0);
  await simulate.click();
  await page.getByText("No tested transit arrival makes 07:05.").waitFor();
  assert.equal(await wake.count(), 0);
  await origin.fill("Example");
  assert(await simulate.isDisabled());
  assert.equal(await page.locator(".qualityBanner").count(), 0);
  await page.getByRole("option", { name: /Example West/ }).waitFor();
  await origin.press("ArrowDown");
  await origin.press("Enter");
  assert.equal(await origin.inputValue(), "Example West");
  await page.getByLabel("Arrive by").fill("08:30");
  await simulate.click();
  await page.locator(".verdict-LIMITED").waitFor();
  assert.equal(await wake.count(), 0);
  assert.equal(await download.count(), 0);
  await button("Coordinates & zone").click();
  assert.equal(await origin.count(), 0);
  for (const [label, value] of [
    ["Origin lat", "28.4593"],
    ["Origin lon", "77.0725"],
    ["Destination lat", "28.5708"],
    ["Destination lon", "77.3261"],
  ])
    await page.getByLabel(label, { exact: true }).fill(value);
  assert(await simulate.isDisabled());
  const zone = page.getByLabel("Origin time zone (IANA)");
  await zone.fill("Asia/Kolkata");
  const [poor] = await Promise.all([response(), simulate.click()]);
  const pins = poor.request().postDataJSON();
  assert.equal(pins.originLabel, "Start pin");
  assert.equal(pins.destinationLabel, "End pin");
  assert.equal(pins.zone, "Asia/Kolkata");
  await page.locator(".verdict-POOR").waitFor();
  assert.equal(
    await page.locator(".dailyResult, .rescueCard, .wakeHero").count(),
    0,
  );
  await button("Enter bus/train times manually").waitFor();
  await shot("world-test-coverage");
  await zone.fill("No/SuchZone");
  const [invalid] = await Promise.all([response(), simulate.click()]);
  assert.equal(invalid.status(), 422);
  await page
    .getByRole("alert")
    .filter({ hasText: /IANA time zone/ })
    .waitFor();
  // Hold the response until a newer preset has completed. An obsolete result must never reappear.
  let release, started, finished;
  const held = new Promise((resolve) => {
    release = resolve;
  });
  const seen = new Promise((resolve) => {
    started = resolve;
  });
  const done = new Promise((resolve) => {
    finished = resolve;
  });
  await page.route(
    "**/v1/world/simulate",
    async (route) => {
      const old = await route.fetch();
      started();
      await held;
      try {
        await route.fulfill({ response: old });
      } finally {
        finished();
      }
    },
    { times: 1 },
  );
  await zone.fill("Asia/Kolkata");
  await simulate.click();
  await seen;
  await button("Winterthur → Zürich").click();
  await wake.waitFor();
  release();
  await done;
  assert.equal(await origin.inputValue(), "Winterthur");
  assert.match(
    await page.locator(".qualityHead").innerText(),
    /Europe\/Zurich/,
  );
  assert.equal(await page.locator(".verdict-POOR").count(), 0);
  await button("Clear From (city, town, or stop)").click();
  assert(await simulate.isDisabled());
  assert.equal(await download.count(), 0);
  console.log(
    "World planner: offline provider, selection, deadlines, export, coverage, stale replies and 320–1440px passed.",
  );
}
