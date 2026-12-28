import assert from "node:assert/strict";
import { chromium } from "playwright";
import { readFileSync, existsSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { spawn } from "node:child_process";
import { createInterface } from "node:readline";
import { once } from "node:events";
import { checkWorld, worldFixture } from "./world.mjs";
// Set these to match the VITE_SHOW_* flags the tested build was made with.
const showAsk = process.env.VITE_SHOW_ASK === "true";
const showWorld = process.env.VITE_SHOW_WORLD === "true";
const fixture = await worldFixture();
const root = fileURLToPath(new URL("../../", import.meta.url));
const checkNyc =
  existsSync(root + ".local-data/arrivals.csv") &&
  existsSync(root + ".local-data/subway.zip");
const jar = "backend/service/target/ato5-service-0.1.0-SNAPSHOT.jar";
const app = spawn(
  process.env.JAVA_BIN || "java",
  [
    "-Xmx512m",
    "-jar",
    jar,
    "--server.port=0",
    "--ato5.ask.provider=local",
    "--ato5.forecast.directory=",
    "--ato5.daily.online=false",
    "--ato5.transitous.enabled=true",
    `--ato5.transitous.base-url=http://127.0.0.1:${fixture.address().port}`,
    "--ato5.osrm.url=",
    "--ato5.transitous.daily-limit=20",
    "--ato5.ask.live.enabled=false",
  ],
  { cwd: root, stdio: ["ignore", "pipe", "inherit"] },
);
const timer = setTimeout(() => app.kill(), 150000);
let browser;
try {
  const lines = createInterface({ input: app.stdout });
  let port;
  for await (const l of lines) {
    const m = l.match(/Tomcat started on port (\d+)/);
    if (m) {
      port = m[1];
      break;
    }
    if (/ERROR|Exception/.test(l)) console.log(l);
  }
  assert(port, "Application did not start");
  const url = `http://127.0.0.1:${port}`;
  browser = await chromium.launch({ executablePath: process.env.CHROMIUM_BIN });
  const page = await browser.newPage({
    viewport: { width: 1440, height: 1000 },
  });
  page.setDefaultTimeout(10000);
  const errors = [];
  // Exercise the voice UI without using a real microphone or a cloud service.
  await page.addInitScript(() => {
    window.testVoice = { started: 0, spoken: [] };
    window.SpeechRecognition = class {
      start() {
        window.testVoice.started++;
        window.testVoice.recognition = this;
        this.onstart();
      }
      stop() {
        this.onend();
      }
      abort() {
        this.onend();
      }
    };
    Object.defineProperty(window, "speechSynthesis", {
      value: {
        speak(u) {
          window.testVoice.spoken.push(u.text);
        },
        cancel() {},
      },
    });
    window.SpeechSynthesisUtterance = class {
      constructor(text) {
        this.text = text;
      }
    };
  });
  await page.route("https://tile.openstreetmap.org/**", (route) =>
    route.abort(),
  );
  page.on("pageerror", (e) => errors.push(e.message));
  await page.emulateMedia({ colorScheme: "light", reducedMotion: "reduce" });
  // The preview proxy may reject a second, credential-free data request.
  const snapshotRequests = [];
  await page.route(/\/(evaluation|benchmark)\.json(?:\?.*)?$/, (route) => {
    snapshotRequests.push(route.request().url());
    return route.abort();
  });
  await page.goto(url + "/forecast.html");
  await page.locator("#report").waitFor();
  assert.equal(await page.locator("#charts svg").count(), 2);
  assert.equal(await page.locator("#dates tbody tr").count(), 3);
  const forecast = await (
    await page.request.get(url + "/evaluation.json")
  ).json();
  assert.deepEqual(
    JSON.parse(await page.locator("#snapshot-data").textContent()),
    forecast,
  );
  assert.equal(forecast.offline, true);
  assert.equal(forecast.gates["At least 20 test dates"], false);
  assert.deepEqual(
    await page.locator(".score").allTextContents(),
    ["weekday-rate-v1", "on-time-logit-v1"].map((k) =>
      forecast.results[k].brier.toFixed(4),
    ),
  );
  for (const width of [1440, 390, 320]) {
    await page.setViewportSize({ width, height: 900 });
    await page.emulateMedia({ colorScheme: width === 390 ? "dark" : "light" });
    assert(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
      `forecast overflow at ${width}`,
    );
    if (process.env.SHOTS && width !== 320)
      await page.screenshot({
        path: `${process.env.SHOTS}/forecast-${width}.png`,
        fullPage: true,
      });
  }
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.goto(url + "/ops.html");
  await page.locator("#snapshot").waitFor();
  assert.deepEqual(snapshotRequests, []);
  assert.deepEqual(
    JSON.parse(await page.locator("#snapshot-data").textContent()),
    await (await page.request.get(url + "/benchmark.json")).json(),
  );
  console.log(
    "Both reports match their archives with all browser JSON requests blocked.",
  );
  assert.equal(await page.locator("#timings tr").count(), 3);
  assert.equal(await page.locator("#verification").innerText(), "Verified");
  if (process.env.SHOTS)
    await page.screenshot({
      path: `${process.env.SHOTS}/ato5-operations.png`,
      fullPage: true,
    });
  await page.setViewportSize({ width: 390, height: 844 });
  assert(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  );
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.goto(url);
  await page.locator(".receipt").waitFor();
  const shot = async (name) => {
    if (process.env.SHOTS)
      await page.screenshot({
        path: `${process.env.SHOTS}/${name}.png`,
        fullPage: !(await page.locator("dialog[open]").count()),
      });
  };
  const openAdvanced = async (labelPattern) => {
    await page.getByRole("button", { name: "Advanced", exact: true }).click();
    const menu = page.getByRole("dialog", { name: "Advanced" });
    await menu.waitFor();
    await menu.getByRole("button", { name: labelPattern }).click();
  };
  const picker = (name) => page.locator(`button[data-picker="${name}"]`);
  const select = async (name, value) => {
    const searchable = ["City", "From", "To"].includes(name);
    if (searchable) await picker(name).click();
    const [response] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith("/v1/simulations")),
      searchable
        ? page.locator(`.routeMenu [data-value="${value}"]`).click()
        : page.getByRole("combobox", { name, exact: true }).selectOption(value),
    ]);
    assert.equal(response.status(), 200);
    await page.locator(".receipt").waitFor();
    return response.json();
  };
  await page.evaluate(() => document.fonts.ready);
  await shot("ato5-wide");
  const initial = await page.locator(".receipt").innerText();
  await page.emulateMedia({ colorScheme: "dark" });
  await page.waitForSelector('html[data-theme="dark"]');
  await page.emulateMedia({ colorScheme: "light" });
  await page.waitForSelector('html[data-theme="light"]');
  await page.getByRole("button", { name: "Dark mode" }).click();
  assert.equal(await page.locator(".receipt").innerText(), initial);
  await page.reload();
  await page.locator(".receipt").waitFor();
  assert.equal(await page.locator("html").getAttribute("data-theme"), "dark");
  await shot("ato5-night");
  if (checkNyc) {
    assert.equal(await page.locator("#departure").inputValue(), "117");
    assert.match(initial, /8:57 AM/);
    assert.match(initial, /\+36 min/);
    assert.match(
      await page.locator(".studyHighlight").innerText(),
      /103,680.*2 h 14 min 30 s/,
    );
    await page.getByRole("button", { name: "See the week" }).click();
    assert.equal(await page.locator(".weekDay").count(), 7);
    await page.locator(".weekDay summary").nth(5).click();
    assert.match(
      await page.locator(".weekStudy").innerText(),
      /10:21:30 → 12:36:00/,
    );
    await page.getByLabel("Study origin").selectOption("LI:171");
    assert.match(
      await page.locator(".weekDay").nth(5).innerText(),
      /30 min 30s/,
    );
    await shot("ato5-study");
    await page
      .locator(".viewNav")
      .getByRole("button", { name: "Simulator" })
      .click();
    if (!showAsk) assert.equal(await page.locator(".askLauncher").count(), 0);
    if (showAsk) {
      await page.getByRole("button", { name: "Ask ato5", exact: true }).click();
      assert(
        await page
          .locator("#question")
          .evaluate((el) => el === document.activeElement),
      );
      assert.equal(await page.evaluate(() => window.testVoice.started), 0);
      await page.keyboard.press("Escape");
      assert(
        await page
          .locator(".askLauncher")
          .evaluate((el) => el === document.activeElement),
      );
      await page.locator(".askLauncher").click();
      await shot("ask-panel");
      await page.getByRole("button", { name: "Start voice input" }).click();
      await page.getByRole("button", { name: "Cancel voice input" }).click();
      assert.equal(await page.locator(".askResult").count(), 0);
      await page.getByRole("button", { name: "Start voice input" }).click();
      await page.evaluate(() =>
        window.testVoice.recognition.onresult({
          results: [
            Object.assign(
              [{ transcript: "When should I leave to arrive by nine thirty?" }],
              { isFinal: true },
            ),
          ],
        }),
      );
      await page.locator(".askResult").waitFor();
      assert.match(
        await page.evaluate(() => window.testVoice.spoken[0]),
        /8:17 AM/,
      );
      await page.getByRole("button", { name: "Stop speaking" }).click();
      await shot("ask-voice");
      await page.locator("#question").fill("From Atlantis to Paris by 09:30");
      await page.locator("#question").press("Enter");
      await page
        .locator("#ask-error")
        .filter({ hasText: /listed stations/ })
        .waitFor();
      await page.getByRole("button", { name: "Use the route form" }).click();
      assert(
        await picker("City").evaluate((el) => el === document.activeElement),
      );
      const ask = async (q) => {
        await page.locator(".askLauncher").click();
        await page.locator("#question").fill(q);
        await page.getByRole("button", { name: "Ask", exact: true }).click();
        await page.locator(".askResult").waitFor();
        return page.locator(".askResult").innerText();
      };
      assert.match(
        await ask(
          "I live near Port Washington and need to reach Times Square by 9:30. How late can I sleep?",
        ),
        /8:17 AM.*9:19:30 AM/,
      );
      await shot("ato5-ask");
      await page.getByRole("button", { name: "See departure receipt" }).click();
      await page.waitForFunction(
        () => document.querySelector("#departure")?.value === "77",
      );
      assert.match(
        await ask("What if the 8:32 is 7 minutes late?"),
        /93 min 30 s/,
      );
      await page.getByRole("button", { name: "See in Butterfly" }).click();
      await page.locator(".butterfly .s9Summary").waitFor();
      assert.match(
        await page.locator(".butterfly .s9Summary").innerText(),
        /93 min 30s/,
      );
    }
    await page.emulateMedia({ reducedMotion: "no-preference" });
    await page.setViewportSize({ width: 320, height: 568 });
    await page.goto(url + "/?city=nyc&at=37");
    await page.locator(".receipt").waitFor();
    assert.equal(await page.locator("#departure").inputValue(), "37");
    await page.goto(url);
    await page.locator(".raceStage:not(.isFrozen)").waitFor();
    await page.locator(".raceStage.isFrozen").waitFor({ timeout: 18000 });
    for (const [width, height] of [
      [320, 568],
      [390, 844],
      [768, 900],
      [1440, 1000],
    ]) {
      await page.setViewportSize({ width, height });
      await page.evaluate(() => document.fonts.ready);
      const metric = page.locator(".raceFreezeMetric strong");
      assert.equal(await metric.innerText(), "+36 min");
      const box = await metric.boundingBox();
      assert(
        box && box.y >= 0 && box.y + box.height <= height,
        `offscreen penalty at ${width}`,
      );
      assert(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= innerWidth,
        ),
      );
      assert.equal(await page.locator("#departure").inputValue(), "117");
      if (process.env.SHOTS)
        await page.screenshot({
          path: `${process.env.SHOTS}/race-${width}.png`,
        });
    }
    await page.emulateMedia({ reducedMotion: "reduce" });
    await page.setViewportSize({ width: 390, height: 844 });
    if (showAsk) {
      await page.locator(".askLauncher").click();
      await shot("ask-phone");
      await page.keyboard.press("Escape");
    }
    await page.setViewportSize({ width: 1440, height: 1000 });
    const city = picker("City");
    await city.click();
    await page.getByRole("dialog", { name: "Choose a city" }).waitFor();
    await shot("ato5-menu");
    await page.keyboard.press("Escape");
    assert.equal(await city.getAttribute("data-value"), "nyc");
    assert(await city.evaluate((node) => node === document.activeElement));
  }
  await page.getByRole("button", { name: "Light mode" }).click();
  if (checkNyc) {
    const from = picker("From");
    await from.click();
    await page.getByLabel("Search stations").fill("jamaic");
    assert.equal(await page.getByRole("option").count(), 1);
    await page.keyboard.press("ArrowDown");
    await shot("ato5-light-menu");
    await page.keyboard.press("Escape");
    const reference = readFileSync(root + ".local-data/arrivals.csv", "utf8")
      .trim()
      .split("\n")
      .slice(1)
      .map((line) => line.split(","));
    let n = 0;
    for (const origin of ["LI:171", "LI:102"])
      for (const destination of ["NYC:TimesSquare", "LI:237"]) {
        const res = await page.request.post(url + "/v1/simulations", {
          data: { city: "nyc", origin, destination },
        });
        assert.equal(res.status(), 200);
        const data = await res.json();
        const rows = reference.filter(
          (r) => r[0] === origin && r[1] === destination,
        );
        assert.equal(data.samples.length, 120);
        assert.deepEqual(
          data.samples.map((r) => [
            r.departure.slice(11, 19),
            r.arrival.slice(11, 19),
          ]),
          rows.map((r) => r.slice(2)),
        );
        n += rows.length;
      }
    assert.equal(n, 480);
    console.log("S2 parity: 480/480 API departure and arrival pairs");
    const [daily] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith("/v1/daily")),
      page
        .locator(".viewNav")
        .getByRole("button", { name: "Daily", exact: true })
        .click(),
    ]);
    if (daily.ok()) {
      await page.locator(".dailyResult").waitFor();
      assert.match(
        await page.locator(".daySource").innerText(),
        /Offline timetable/,
      );
      await shot("daily-now");
      const [tomorrow] = await Promise.all([
        page.waitForResponse((r) => r.url().endsWith("/v1/daily")),
        page.getByRole("button", { name: "Tomorrow", exact: true }).click(),
      ]);
      if (tomorrow.ok()) {
        await page.locator(".dailyResult").waitFor();
        await shot("daily-tomorrow");
        assert.match(await page.locator(".daySource").innerText(), /Tomorrow/);
        assert.equal(
          await page.locator(".dailyResult .snooze:enabled").count(),
          0,
        );
        for (const width of [390, 320, 1440]) {
          await page.setViewportSize({ width, height: 844 });
          assert(
            await page.evaluate(
              () => document.documentElement.scrollWidth <= innerWidth,
            ),
            `daily overflow at ${width}`,
          );
          if (width === 390) await shot("daily-phone");
        }
      }
    } else {
      assert([422, 503].includes(daily.status()));
      await page.locator(".daily [role=alert]").waitFor();
    }
    if (!showWorld)
      assert.equal(await page.locator(".worldScopeBar").count(), 0);
    if (showWorld) {
      const [worldStatus] = await Promise.all([
        page.waitForResponse((r) => r.url().endsWith("/v1/world/status")),
        page.getByRole("button", { name: /Any city · Bus & train/ }).click(),
      ]);
      assert.equal(worldStatus.status(), 200);
      await page
        .getByRole("heading", { name: "When should I leave?" })
        .waitFor();
      for (const width of [320, 390, 1440]) {
        await page.setViewportSize({ width, height: 844 });
        assert(
          await page.evaluate(
            () => document.documentElement.scrollWidth <= innerWidth,
          ),
          `world planner overflow at ${width}`,
        );
      }
    }
    await page
      .locator(".viewNav")
      .getByRole("button", { name: "Simulator" })
      .click();
    await page.locator(".raceHero").waitFor();
    await page.setViewportSize({ width: 1440, height: 1000 });
    // Verify race opens ABOVE controls, shows both Penn Station & Grand Central, and freezes on +36 min for 8:57 -> Penn Station.
    const raceBox = await page.locator(".raceHero").boundingBox();
    const ctrlBox = await page.locator(".routeGroup").boundingBox();
    assert(
      raceBox && ctrlBox && raceBox.y < ctrlBox.y,
      "Race hero must open above route controls",
    );
    const nycRaceText = await page.locator(".raceHero").innerText();
    assert(
      nycRaceText.includes("Penn Station"),
      "NYC race must show Penn Station hub",
    );
    assert(
      nycRaceText.includes("Grand Central"),
      "NYC race must show Grand Central hub",
    );
    assert.match(nycRaceText, /\+36 min/);
    assert.match(nycRaceText, /8:57 AM catches.*Penn Station/);
    // Capture first-fold viewport shot to inspect hero race + skyline clearance directly.
    if (process.env.SHOTS)
      await page.screenshot({
        path: `${process.env.SHOTS}/ato5-hero-fold.png`,
        fullPage: false,
      });
    // Verify phone vertical race layout (390px) keeps labels legible 1:1
    await page.setViewportSize({ width: 390, height: 844 });
    await page.locator(".raceSvgVertical").waitFor();
    if (process.env.SHOTS)
      await page.screenshot({
        path: `${process.env.SHOTS}/ato5-mobile-race.png`,
        fullPage: false,
      });
    await page.setViewportSize({ width: 1440, height: 1000 });
    await page.getByRole("button", { name: /Biggest cliff/ }).click();
    await page.getByText("8:57 AM", { exact: true }).first().waitFor();
    assert.match(await page.locator(".explain").innerText(), /36 min/);
    assert.match(
      await page.locator(".receipt").innerText(),
      /1 more minute costs you \+36 min/,
    );
    assert.match(await page.locator(".receipt").innerText(), /Step \+1 min/);
    await page.waitForFunction(
      () =>
        location.search.includes("city=nyc") &&
        location.search.includes("at=117"),
    );
    // Verify NYC Butterfly auto-discovery shows human labels (never raw GTFS IDs)
    const [nycBf] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith("/v1/butterfly/discover")),
      page
        .locator(".viewNav")
        .getByRole("button", { name: "Butterfly" })
        .click(),
    ]);
    assert.equal(nycBf.status(), 200);
    await page.locator(".butterfly .s9Summary").waitFor();
    const nycBfText = await page.locator(".butterfly").innerText();
    assert(!nycBfText.includes("LI:2027-01-06:"));
    assert.match(nycBfText, /saves \d+ min(?: \d+s)? overall/);
    await shot("ato5-nyc-butterfly");
    await page
      .locator(".viewNav")
      .getByRole("button", { name: "Simulator" })
      .click();
    await page.locator(".receipt").waitFor();
    await picker("From").click();
    await page.getByLabel("Search stations").fill("Jamaica");
    await page.keyboard.press("ArrowDown");
    const [keyboardChoice] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith("/v1/simulations")),
      page.keyboard.press("Enter"),
    ]);
    assert.equal(keyboardChoice.status(), 200);
    assert.equal(await picker("From").getAttribute("data-value"), "LI:102");
    await page.locator(".routeMenu").waitFor({ state: "detached" });
    await page.getByText("+7 min 30s", { exact: true }).first().waitFor();
    await select("To", "LI:237");
    await page.getByText("+7 min", { exact: true }).first().waitFor();
    // Verify all active NYC LIRR stations are unlocked and coordinate snapping works
    await picker("From").click();
    const nycFromCount = await page.getByRole("option").count();
    assert(
      nycFromCount > 100,
      `expected >100 NYC stations, got ${nycFromCount}`,
    );
    await page.keyboard.press("Escape");
    // Make local/offline tests independent of public maps and address providers.

    await page.route("https://nominatim.openstreetmap.org/**", (route) =>
      route.fulfill({
        json: [
          {
            display_name: "Hicksville, New York",
            lat: "40.7667",
            lon: "-73.5285",
          },
        ],
      }),
    );
    await page.getByRole("button", { name: "Advanced", exact: true }).click();
    await page.getByRole("dialog", { name: "Advanced" }).waitFor();
    await shot("ato5-advanced-menu");
    await page
      .getByRole("dialog", { name: "Advanced" })
      .getByRole("button", { name: /Map & address/ })
      .click();
    const map = page.locator(".mapCanvas");
    await map.waitFor();
    const bounds = await map.boundingBox();
    assert(bounds.width < 510 && bounds.height >= 280);
    await page.getByLabel("From address or label").fill("Hicksville");
    await page.getByRole("button", { name: "Search start address" }).click();
    await page.getByRole("button", { name: "Hicksville, New York" }).click();
    await page.getByLabel("Origin latitude").fill("94");
    await page.getByRole("button", { name: "Simulate commute" }).click();
    await page
      .getByRole("alert")
      .filter({ hasText: /Check the start pin/ })
      .waitFor();
    await page.getByLabel("Origin latitude").fill("40.7667");
    await page.getByLabel("Origin longitude").fill("-73.5285");
    await page.getByRole("button", { name: "Set destination pin" }).click();
    await page.getByLabel("Destination latitude").fill("40.7559");
    assert.notEqual(
      await page.getByLabel("To address or label").inputValue(),
      "Penn Station",
    );
    await page.getByLabel("Destination longitude").fill("-73.9871");
    await page.getByLabel("To address or label").focus();
    await page
      .locator(".nearby")
      .filter({ hasText: /Times Square/ })
      .waitFor();
    await page.getByRole("button", { name: "Zoom in" }).click();
    await page.getByRole("button", { name: "Fit route" }).click();
    await page.getByRole("button", { name: "Set start pin" }).click();
    await page
      .locator(".nearby")
      .filter({ hasText: /Hicksville/ })
      .waitFor();
    await shot("ato5-map-coords");
    await page.getByRole("button", { name: "Simulate commute" }).click();
    await page.locator(".resolvedBanner").waitFor();
    assert.match(
      await page.locator(".resolvedBanner").innerText(),
      /Hicksville/,
    );
    await select("City", "demo");
  }
  const button = (name) => page.getByRole("button", { name, exact: true });
  await picker("City").click();
  const options = await page
    .getByRole("option")
    .evaluateAll((items) => items.map((item) => item.dataset.value));
  await page.keyboard.press("Escape");
  const coverage = await (await page.request.get(url + "/v1/coverage")).json();
  await button("City coverage & limitations").click();
  await shot("ato5-coverage");
  for (const item of coverage) {
    const row = page.locator(".coverage > div").filter({ hasText: item.name });
    assert((await row.innerText()).includes(item.status));
    assert.notEqual(
      await row.locator("dd").evaluate((e) => getComputedStyle(e).color),
      "rgb(255, 255, 255)",
    );
    assert(
      (await row.innerText()).includes(
        item.replay ? "Replay available" : "No replay",
      ),
    );
    if (item.replay) assert.equal(item.id, "zurich");
    if (item.status === "unavailable") assert(!options.includes(item.id));
  }
  await page.keyboard.press("Escape");
  await button("Schedule sources & assumptions").click();
  await page
    .getByRole("dialog")
    .getByText(/Walk in/)
    .waitFor();
  await button("Close").click();
  await page.getByRole("link", { name: "Back to top" }).click();
  await page.waitForFunction(() => scrollY === 0);
  for (const id of ["delhi", "tokyo", "zurich"]) {
    const path = `${root}.local-data/${id}.expected`;
    if (existsSync(path)) assert(options.includes(id), `${id} failed to load`);
    if (!options.includes(id)) continue;
    const receipt = await select("City", id);
    assert.equal(receipt.city, id);
    const replay = page.locator(".replay");
    assert.equal(await replay.count(), id === "zurich" ? 1 : 0);
    if (id === "zurich") {
      const score = await page.request.get(url + "/v1/swiss-40");
      assert.equal(score.status(), 200);
      assert.deepEqual(await score.json(), {
        enabled: false,
        date: null,
        probabilities: [],
      });
      assert.equal(await page.locator("#swiss-experiment").count(), 0);
      const before = await page.locator(".receipt").innerText();
      const [response] = await Promise.all([
        page.waitForResponse((r) => r.url().endsWith("/v1/replay")),
        replay.locator(":scope > summary").click(),
      ]);
      assert([200, 404].includes(response.status()));
      const archivePath = root + ".local-data/swiss-replay.json";
      if (existsSync(archivePath)) assert.equal(response.status(), 200);
      const samples = response.ok() ? (await response.json()).samples : [];
      assert.equal(
        coverage.find((item) => item.id === id).replay,
        samples.length > 0,
      );
      if (samples.length) {
        const minute = replay.getByRole("combobox", { name: "Leave home" });
        await minute.selectOption(String(samples.length - 1));
        const last = samples.at(-1);
        assert.equal(
          await minute.locator("option:checked").innerText(),
          "08:59",
        );
        assert.deepEqual(
          (await replay.locator(".replayGrid dd").allTextContents()).slice(
            0,
            2,
          ),
          [last.scheduled ?? "No schedule match", last.observed ?? "Unknown"],
        );
        if (
          existsSync(archivePath) &&
          JSON.parse(readFileSync(archivePath, "utf8")).evidenceHash ===
            "be4f41df35f150166c88e9326cc79d0f5e40f95de4dac4e4c0608b92e1da12f5"
        ) {
          await replay.getByRole("button", { name: /Try 07:01/ }).click();
          await replay.getByText("+9 min 45s", { exact: true }).waitFor();
          assert.match(await replay.innerText(), /28 of 115/);
          await page.setViewportSize({ width: 390, height: 844 });
          assert(
            await page.evaluate(
              () => document.documentElement.scrollWidth <= innerWidth,
            ),
          );
          await page.setViewportSize({ width: 1440, height: 1000 });
        }
        await shot("ato5-replay");
      } else await replay.getByText(/Historical replay unavailable/).waitFor();
      assert.equal(await page.locator(".receipt").innerText(), before);
      await replay.locator(":scope > summary").click();
    }
    await shot(`ato5-${id}`);
    assert.match(
      await page.locator(".badge").innerText(),
      id === "delhi" ? /Archived/ : /Scheduled/,
    );
    assert((await page.locator(".cityNote").innerText()).trim());
    await button("Walk times").click();
    assert.equal(await page.getByLabel("Transfer walk").count(), 0);
    assert.match(await page.locator(".walks").innerText(), /Fixed transfer/);
    if (existsSync(path)) {
      const expected = readFileSync(path, "utf8").trim().split(/\r?\n/);
      assert.equal(expected.length, 120);
      assert.deepEqual(
        receipt.samples.map((sample) => sample.arrival.slice(11, 19)),
        expected,
      );
      console.log(`${id}: 120/120 scheduled arrivals`);
    }
  }
  if ((await picker("City").getAttribute("data-value")) !== "demo")
    await select("City", "demo");
  assert.equal(await page.locator(".replay").count(), 0);
  assert.equal(await page.locator("#departure").inputValue(), "5");
  await page.locator("#departure").press("Home");
  await page
    .locator(".heroNumber")
    .filter({ hasText: "5 min" })
    .or(page.locator(".heroNumber").filter({ hasText: "5min" }))
    .first()
    .waitFor();
  await button("Snooze +5 min").click();
  assert.equal(await page.locator("#departure").inputValue(), "5");
  assert.match(await page.locator(".impact").innerText(), /Same arrival/);
  await button("Return to 8:00 AM").click();
  assert.equal(await page.locator("#departure").inputValue(), "0");
  await button("Snooze +5 min").click();
  await page.locator("#departure").press("ArrowRight");
  assert.match(await page.locator(".receipt").innerText(), /9:13 AM/);
  await button("Table").click();
  assert.equal(await page.locator("tbody tr").count(), 12);
  await button("8:00 AM").click();
  await button("Chart").click();
  await button("Walk times").click();
  await select("Transfer walk", "240");
  await page.getByText(/Biggest cliff at 8:01/).waitFor();
  await select("To station", "3600");
  await page
    .getByText(/No journey by 12:12/)
    .first()
    .waitFor();
  await page.reload();
  await page.locator(".receipt").waitFor();
  assert(page.url().includes("in=3600"));
  await page.goto(url + "/?city=demo&at=0");
  await page.locator(".receipt").waitFor();
  await button("How it works").click();
  await page.locator("dialog[open]").waitFor();
  await page.keyboard.press("Escape");

  // S9 + Polish: Animated 60-yous race, Top Nav, Butterfly auto-discovery, Wrapped, How it's built
  if ((await picker("City").getAttribute("data-value")) !== "demo")
    await select("City", "demo");
  await page.locator(".raceCard").waitFor();
  assert.match(
    await page.locator(".raceCard").innerText(),
    /12 versions of you leave home/,
  );
  await page.getByRole("button", { name: "Export .ics" }).waitFor();

  const nav = page.locator(".viewNav");
  const [bfAuto] = await Promise.all([
    page.waitForResponse((r) => r.url().endsWith("/v1/butterfly/discover")),
    nav.getByRole("button", { name: "Butterfly" }).click(),
  ]);
  assert.equal(bfAuto.status(), 200);
  const bfJson = await bfAuto.json();
  assert.equal(bfJson.summary.netSavedSeconds, 2520);
  assert.equal(bfJson.summary.gainedSeconds, 5040);
  assert.equal(bfJson.summary.lostSeconds, 2520);
  const bf = page.locator(".butterfly");
  await bf.getByText(/saves 42 min overall/).waitFor();
  assert.match(await bf.innerText(), /8:25 AM \(G1\) to Harbor Point/);
  assert(page.url().includes("tab=butterfly"));
  await shot("ato5-butterfly");

  await nav.getByRole("button", { name: "Wrapped" }).click();
  const wrapped = page.locator(".wrapped");
  await wrapped.getByText(/Your morning, wrapped/).waitFor();
  const wrappedInitial = await wrapped.innerText();
  assert(
    !/F16|canonical receipt|right-censored/i.test(wrappedInitial),
    "Wrapped must not expose internal jargon",
  );
  await wrapped.getByRole("button", { name: "See multi-day example" }).click();
  await wrapped.getByText(/13 free min across 2 complete mornings/).waitFor();
  await wrapped.getByRole("button", { name: "Private share preview" }).click();
  const redactedText = await wrapped.locator(".s9Redacted pre").innerText();
  assert(!redactedText.includes("Maple Street"));
  assert(!redactedText.includes("Harbor Point"));
  await wrapped.getByRole("button", { name: "Start my personal log" }).click();
  await wrapped.getByRole("button", { name: "Save this morning" }).click();
  await wrapped.getByText(/5 free min across 1 complete morning/).waitFor();
  // Replay the exact same receipt -> deduplicated, still 5 min across 1 morning
  await wrapped.getByRole("button", { name: "Save this morning" }).click();
  await wrapped.getByText(/not counted twice/i).waitFor();
  assert.match(
    await wrapped.innerText(),
    /5 free min across 1 complete morning/,
  );
  // Log an unknown day on a second date -> reported separately
  await wrapped.getByLabel("Wrapped local date").fill("2030-01-17");
  await wrapped.getByRole("button", { name: "Log day with no data" }).click();
  assert.match(
    await wrapped.innerText(),
    /5 free min across 1 complete morning/,
  );
  await shot("ato5-wrapped");
  // Clean up local Wrapped opt-in & data
  await wrapped.getByRole("button", { name: "Delete saved mornings" }).click();
  await wrapped.getByRole("button", { name: "Confirm delete" }).click();
  await wrapped.getByRole("button", { name: /Personal log on/ }).click();

  await nav.getByRole("button", { name: "How it's built" }).click();
  await page.locator(".builtGrid").waitFor();
  const builtText = await page.locator(".builtGrid").innerText();
  assert.match(builtText, /103,680/);
  const ece = `${(100 * forecast.results["on-time-logit-v1"].ece).toFixed(2)}%`;
  assert.equal(
    (await page.locator(".builtMetrics dd").allTextContents()).includes(ece),
    true,
  );
  assert((await page.locator(".archSvg").textContent()).includes(ece));
  assert.deepEqual(
    await page
      .locator(".archDash")
      .evaluateAll((lines) =>
        lines.map((line) => Number(line.getAttribute("x2"))),
      ),
    [157, 461, 764],
  );
  assert.match(builtText, /Why Kafka \+ PostgreSQL is/);
  assert(
    !/158\.973258|\(S[678]\)/.test(builtText),
    "How it's built must not show unrounded ms or S6/S7/S8 labels",
  );
  assert.equal(await page.locator('a[href="/ops.html"]').count(), 1);
  assert.equal(await page.locator('a[href="/forecast.html"]').count(), 1);
  await shot("ato5-how-built");

  await nav.getByRole("button", { name: "Simulator" }).click();
  await page.locator(".receipt").waitFor();

  // A custom route must not show the prior city or lose its draft on edit.
  await openAdvanced(/Import GTFS/);
  await page
    .getByRole("dialog")
    .getByLabel("GTFS .zip archive")
    .setInputFiles({
      name: "blank.zip",
      mimeType: "application/zip",
      buffer: Buffer.alloc(0),
    });
  await button("Import timetable").click();
  await page
    .getByRole("dialog")
    .getByRole("alert")
    .filter({ hasText: /non-empty GTFS/ })
    .waitFor();
  await shot("ato5-import");
  await page.keyboard.press("Escape");
  await page.setViewportSize({ width: 390, height: 844 });
  await openAdvanced(/Any city/);
  const showCoordinates = page.getByRole("button", { name: /A · Coordinates/ });
  await showCoordinates.click();
  await page.getByLabel("Origin latitude").waitFor();
  await showCoordinates.click();
  await page
    .getByLabel("Try an example")
    .selectOption({ label: "Fairview Shuttle + Metro" });
  await page.locator(".markerB").waitFor();
  await shot("ato5-route-mobile");
  await button("Cancel").click();
  await page.setViewportSize({ width: 1440, height: 1000 });
  await openAdvanced(/Any city/);
  await page
    .getByLabel("Try an example")
    .selectOption({ label: "Fairview Shuttle + Metro" });
  await page.locator(".markerB").waitFor();
  await shot("ato5-route");
  const checkSheet = async (width) => {
    await page.setViewportSize({ width, height: 844 });
    await page.waitForFunction(
      () =>
        document.querySelector(".sheetBody").scrollWidth <=
        document.querySelector(".sheetBody").clientWidth,
    );
    assert(
      await page
        .locator(".tripSheet")
        .evaluate(
          (el) =>
            el.getBoundingClientRect().width <= innerWidth &&
            el.getBoundingClientRect().height <= innerHeight,
        ),
    );
  };
  for (const width of [320, 390, 768, 1024, 1440]) {
    await checkSheet(width);
  }
  const panLayer = page.locator(".mapPick");
  await panLayer.focus();
  await page.keyboard.press("ArrowLeft");
  await button("Fit route").click();
  await button("Continue").click();
  await page.getByRole("heading", { name: "Set your times" }).waitFor();
  await shot("ato5-schedule");
  await checkSheet(320);
  await button("Every N minutes").click();
  await page.getByLabel("First departure").waitFor();
  await button("Exact times").click();
  await checkSheet(1440);
  await button("Simulate commute").click();
  await page.locator(".customSummary").waitFor();
  assert.match(await page.locator(".customSummary").innerText(), /Fairview/);
  assert.equal(await picker("City").count(), 0);
  assert.equal(await button("Copy link").count(), 0);
  await shot("ato5-custom-fairview");
  await button("Edit commute").click();
  assert.equal(await page.getByLabel("City or town").inputValue(), "Fairview");
  await button("Cancel").click();
  await page.getByRole("button", { name: /Back to Sample town/ }).click();
  await page.locator(".receipt").waitFor();
  assert.equal(await page.locator("#departure").inputValue(), "0");

  console.log(
    "S9 Butterfly Effect (F15), Commute Wrapped (F16), 60-yous race, How it's built, Map/Coords, and Custom city checks passed",
  );

  for (const width of [1024, 768, 390, 320]) {
    await page.setViewportSize({ width, height: 844 });
    assert(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
      `overflow at ${width}`,
    );
    if (width === 390) {
      await shot("ato5-mobile");
      await button("Dark mode").click();
      await shot("ato5-night-mobile");
      await button("Light mode").click();
    }
  }
  await page.route(
    "**/v1/simulations",
    (route) =>
      route.fulfill({
        status: 503,
        json: { message: "No schedule for this request" },
      }),
    { times: 1 },
  );
  await button("Walk times").click();
  await page
    .getByRole("combobox", { name: "To station", exact: true })
    .selectOption("60");
  await page
    .getByRole("alert")
    .filter({ hasText: /No schedule for this request/ })
    .waitFor();
  await button("Try again").click();
  await page.locator(".receipt").waitFor();
  if (showWorld) await checkWorld(page, url, shot);
  assert.deepEqual(errors, []);
  console.log("Browser interactions and responsive checks passed");
} finally {
  clearTimeout(timer);
  fixture.close();
  await browser?.close();
  if (app.exitCode == null && app.signalCode == null) {
    const stopped = once(app, "exit");
    app.kill();
    await stopped;
  }
}
