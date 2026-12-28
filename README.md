# ato5 · Five More Minutes

**Can I sleep five more minutes and still arrive at the same time?**

In the included demo, leaving at **08:00** or **08:05** gets you to Harbor Point at **08:52**. Leave at **08:06** and you arrive at **09:13**. The first five minutes cost nothing. The sixth costs 21 minutes.

![Sample town departure race showing how a missed connection changes arrival time](docs/demo.png)

ato5 simulates one departure per minute, including the walks and transfers in between. Move the slider to see which train you miss, then change the transfer walk and watch the answer change.

[Quick start](#quick-start) · [Try the demo](#try-the-demo) · [How it works](#how-it-works) · [Results](#results) · [Tests](#tests) · [Optional features](#optional-features)

## Quick start

The sample runs locally with **no account, API key, database or transit download**. The first build needs internet access to download dependencies. Use a POSIX shell on Linux, macOS or WSL, with **JDK 25 or later**, **Maven 3.9**, **Node.js 24** and **pnpm 12** on `PATH`. Check `javac -version` and `mvn -v`. If you set `JAVA_HOME`, point it at a full JDK, not a JRE.

```sh
git clone https://github.com/Kushal25Gupta/ato5.git
cd ato5
./run.sh
```

If you downloaded a source ZIP, extract it, open the folder containing this README, and run `sh run.sh` instead.

Open **[http://127.0.0.1:8080](http://127.0.0.1:8080)** once Spring Boot starts. Stop with `Ctrl+C`. If the port is busy, run `PORT=8090 ./run.sh` and open port 8090 instead.

The launcher builds React, packages it with the Java API, and runs one local process. To restart without rebuilding:

```sh
java -Xmx768m -jar backend/service/target/ato5-service-0.1.0-SNAPSHOT.jar
```

## Try the demo

1. **Simulator** → choose **Sample town**. It is the default on a fresh checkout. Use the slider or table to compare 08:05 and 08:06.
2. **Walk times** → increase **Transfer walk** from 3 to 4 minutes. The first costly departure moves from 08:06 to 08:01. You now need the earlier feeder train.
3. Restore the 3-minute transfer walk. In **Butterfly**, delay the 08:25 connection by 7 minutes. Six simulated starts lose 7 minutes each; six gain 14 each by catching the delayed train. Net effect: **42 minutes saved across the 12 scenarios**, not a prediction of passenger impact.
4. **Wrapped** → explore a week of New York schedule results. **How it's built** explains the routing, recovery experiment and offline forecast.

For your own timetable, open **Advanced → Any city · Custom schedule**. Use an example, enter departures, or set a frequency. The sample is fictional; no private location is needed.

### Try the API

With the server running, ask for the same trip without the UI:

```sh
curl -fsS http://127.0.0.1:8080/v1/simulations \
  -H 'Content-Type: application/json' \
  -d '{"city":"demo","origin":"A","destination":"D","transferSeconds":180}'
```

The response contains 12 `samples`. The first costly change is `cliff.index = 6` (zero-based), `cliff.penaltySeconds = 1260`. `GET /health/ready` reports readiness; `GET /v1/cities` lists available networks. See the [OpenAPI contract](contracts/openapi.yaml).

## How it works

```mermaid
flowchart LR
  A[Sample or GTFS] --> B[Timetable index]
  B --> C[Java connection scan]
  C --> D[Minute-by-minute arrivals]
  D --> E[Spring Boot API]
  E --> F[React simulator]
  F --> G[Calendar export]
  G --> H[Optional Android alarm]
```

- **Routing:** [ConnectionScanRouter](backend/engine/src/main/java/app/fivemore/engine/ConnectionScanRouter.java) scans time-ordered connections while tracking transfers and through rides. A [separate reference router](backend/engine/src/main/java/app/fivemore/engine/ReferenceRouter.java) checks small networks.
- **Comparison:** [DepartureProfile](backend/engine/src/main/java/app/fivemore/engine/DepartureProfile.java) varies the departure minute while holding the timetable, transfer rules and cutoff fixed. A later arrival is the cost of waiting. An unresolved arrival is **unknown**, not a free minute.
- **Recovery:** The optional [Kafka workers](backend/service/src/main/java/app/fivemore/service/BatchBroker.java) process batches through a [PostgreSQL outbox and leased jobs](backend/service/src/main/java/app/fivemore/service/BatchStore.java). The interactive demo does not require a broker.

## Results

**A week of simulated starts.** For January 4–10, 2027, the New York study tested 120 morning starts per active Long Island Rail Road station-day. Of **103,680 simulated departures**, 93,530 resolved by 13:00. Among 92,722 comparable one-minute pairs, **95.8%** had identical arrival times. At Speonk on Saturday, leaving at 08:04 instead of 08:03 moved the scheduled arrival from 10:21:30 to 12:36:00. Those are timetable calculations, not observed trips or user counts. [Study code](backend/service/src/main/java/app/fivemore/service/LongIslandStudy.java) · [Aggregate results](frontend/src/longIsland.json)

**Why not use Kafka for every request?** In a separate single-host benchmark of 2,400 starts, five measured warm runs gave the following medians:

| Execution path | Median | What it buys |
| --- | ---: | --- |
| Serial | 159 ms | Baseline |
| Two local threads | 83 ms | 1.92× speedup, no durable state |
| Two Kafka consumers + PostgreSQL | 819 ms | Recovery after interrupted work |

In the [failure test](backend/service/src/test/java/app/fivemore/service/BatchTest.java), a consumer stopped after storing a result but before committing its offset. A replacement drained the backlog, leaving all ten distinct chunks committed once. That is **not** an exactly-once message-delivery guarantee. [Benchmark snapshot](backend/service/src/main/resources/static/benchmark.json)

Separately, five concurrent HTTP clients replayed 1,000 local simulation requests. Increasing the admission limit from four to five eliminated 279 rejections in that run; p95 was 25.4 ms. This measures one machine and workload, not a production capacity guarantee. [Load harness](scripts/load.py)

## Tests

After the first build, run these commands from the repository root:

```sh
mvn -B -f backend/pom.xml test
(cd frontend && pnpm test)
# Optional browser checks against the packaged JAR:
(cd frontend && pnpm exec playwright install chromium && pnpm run e2e)
# Optional Android logic checks (no emulator needed):
sh android/test.sh
```

`./check.sh` builds and tests the web stack, including Chromium once installed. Some integration and snapshot checks require optional fixtures or containers and are skipped by default. Set `CHROMIUM_BIN` to an existing compatible executable if needed. Do not mistake a skipped test for a pass.

For the Docker runtime, **build the JAR first** using `./run.sh`, then stop it and run:

```sh
docker build -t ato5:local .
docker run --rm -p 127.0.0.1:8080:8080 ato5:local
```

`./smoke.sh` checks the container on an ephemeral loopback port. Docker is optional. This is a single-user development app; do not expose it directly to the public internet.

## Optional features

| Feature | How to enable | Limits |
| --- | --- | --- |
| Daily · New York | `ATO5_DAILY_ONLINE=true ./run.sh` | Fetches MTA schedules on demand. Only matching fresh LIRR updates are used for **Now**; subway and tomorrow are schedule-only. |
| GTFS import | **Advanced → Import GTFS** | Trusted, compatible scheduled ZIPs only, up to 50 MB. Not all feeds work; repeated minute-level times can be rejected. Imports are shared in server memory. |
| Android | `bash android/build.sh` with `ANDROID_HOME`, Android SDK platform 35, build tools 35.0.0, OpenSSL and zip | Experimental Android 13+ test build. Import a future calendar departure, review the wake time and confirm on-device. The web export does **not** set an alarm. Keep a backup. |
| Ask ato5 | `VITE_SHOW_ASK=true ./run.sh` | Experimental UI, off by default. Local rules work without a model. Cloud modes are opt-in; never put credentials in frontend variables or source control. |
| Wider routing | `VITE_SHOW_WORLD=true` at build time, plus a compatible MOTIS provider configured server-side | Experimental, off by default. Check provider terms, attribution and contact requirements. Cab scenarios are estimates, not live traffic. |

### Data and privacy

Raw agency downloads, personal trip logs, credentials and signing keys are not included. The repository includes **computed study summaries**, not a copy of each underlying feed. For the exact New York experiment, obtain the matching authorized LIRR and subway snapshots, check their SHA-256 values against the [study manifest](backend/service/src/main/java/app/fivemore/service/LongIslandStudy.java), and place them at `.local-data/lirr.zip` and `.local-data/subway.zip`. From the root, `java -jar backend/service/target/ato5-service-0.1.0-SNAPSHOT.jar batch long-island` emits the study JSON. Current downloads may no longer match the frozen experiment.

- [MTA developer resources](https://www.mta.info/developers) · [Data terms](https://www.mta.info/developers/terms-and-conditions). Data obtained from MTA and served by ato5 may lag or change. Not an official MTA product; no endorsement implied.
- The offline Swiss experiment uses SBB / [Open Data Platform Mobility Switzerland](https://opentransportdata.swiss/) data. See [source references](forecast/sources.json) and the [evaluation protocol](forecast/PROTOCOL.md). The model missed its calibration target and does not control alarms.
- Optional map searches or tiles can contact OpenStreetMap services. [© OpenStreetMap contributors](https://www.openstreetmap.org/copyright). Optional routing uses [Transitous sources](https://transitous.org/sources/). Use public landmarks for experiments; do not share calendar exports containing private locations.
- The personal recap is opt-in and stored in the browser. The Android test app stores its alarm locally. Agency material and third-party dependencies retain their own terms.

## License

The original software and documentation are available under the [MIT License](LICENSE). Third-party libraries, maps and transit data remain subject to their respective licenses and terms.

## Contributing

Start with the fictional route, include a small reproducible case for any routing change, and run the relevant tests. For timetable bugs, share synthetic stops and times rather than home addresses, private schedules or credentials. Development used AI assistance; benchmark figures are from recorded experiments, not estimates generated by a model.
