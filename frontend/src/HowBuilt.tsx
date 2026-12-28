import { useEffect, useState } from "react";
import { StudyHighlight } from "./WeekStudy";
import {
  Activity,
  Cpu,
  ExternalLink,
  FlaskConical,
  Smartphone,
} from "lucide-react";

type Benchmark = {
  label: string;
  observations: number;
  serialMs: number[];
  parallelMs: number[];
  brokerMs: number[];
  lagBefore: number;
  lagAfter: number;
  recoveryMs: number;
  errors: number;
  duplicates: number;
  peakMiB: number;
  verified: boolean;
};

type Evaluation = {
  study: string;
  offline: boolean;
  counts: { train: number; calibration: number; test: number };
  results: {
    "weekday-rate-v1": { brier: number; ece: number };
    "on-time-logit-v1": { brier: number; ece: number };
  };
  gates: Record<string, boolean>;
};

function median(values: number[]): number {
  const sorted = [...values].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
}

function formatMs(ms: number): string {
  return ms >= 10 ? `${Math.round(ms)} ms` : `${ms.toFixed(1)} ms`;
}

export function HowBuilt({ onWrapped }: { onWrapped?: () => void } = {}) {
  const [bench, setBench] = useState<Benchmark | null>(null);
  const [evalData, setEvalData] = useState<Evaluation | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    fetch("/benchmark.json", { signal: controller.signal })
      .then((r) => (r.ok ? r.json() : null))
      .then((d) => {
        if (!controller.signal.aborted && d) setBench(d);
      })
      .catch(() => {});
    fetch("/evaluation.json", { signal: controller.signal })
      .then((r) => (r.ok ? r.json() : null))
      .then((d) => {
        if (!controller.signal.aborted && d) setEvalData(d);
      })
      .catch(() => {});
    return () => controller.abort();
  }, []);

  const serialMed = bench ? median(bench.serialMs) : 159;
  const parallelMed = bench ? median(bench.parallelMs) : 83;
  const brokerMed = bench ? median(bench.brokerMs) : 819;
  const ratio = (brokerMed / serialMed).toFixed(1);
  // The diagram and metrics must use the same precision, including when the archive is offline.
  const ece = new Intl.NumberFormat("en-US", {
    style: "percent",
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  }).format(evalData?.results["on-time-logit-v1"].ece ?? 0.09446612411362028);

  return (
    <div className="builtGrid">
      <div className="builtWide">
        <StudyHighlight onWrapped={onWrapped} />
      </div>
      <section className="card builtCard builtWide">
        <div className="spread builtHead">
          <h2>
            <Cpu />
            System architecture
          </h2>
          <span className="s9Pill">Java 25 · Spring Boot 4 · React 19</span>
        </div>
        <p className="builtLead">
          Simulator, Daily and Butterfly use the same Java engine. A single
          morning runs in memory. For resumable jobs, PostgreSQL tracks each
          result and Kafka delivers work to the batch workers. The Swiss delay
          study runs separately and never changes an alarm.
        </p>

        <div
          className="archWrap"
          role="img"
          aria-label="Pinned timetables feed the Java engine and the separate offline study. Batch workers use the engine. Spring serves results to React, which exports calendar events to Android."
        >
          <svg
            viewBox="0 0 920 260"
            className="archSvg"
            xmlns="http://www.w3.org/2000/svg"
          >
            <defs>
              <marker
                id="arrow"
                viewBox="0 0 10 10"
                refX="8"
                refY="5"
                markerWidth="6"
                markerHeight="6"
                orient="auto-start-reverse"
              >
                <path d="M 0 1 L 10 5 L 0 9 z" fill="currentColor" />
              </marker>
            </defs>

            {/* Interactive synchronous lane */}
            <rect
              x="14"
              y="18"
              width="180"
              height="74"
              rx="14"
              className="archBox"
            />
            <text x="104" y="48" textAnchor="middle" className="archTitle">
              Pinned Feeds
            </text>
            <text x="104" y="68" textAnchor="middle" className="archSub">
              GTFS · SHA-256
            </text>

            <line
              x1="194"
              y1="55"
              x2="238"
              y2="55"
              className="archLine"
              markerEnd="url(#arrow)"
            />

            <rect
              x="242"
              y="18"
              width="206"
              height="74"
              rx="14"
              className="archBox archHi"
            />
            <text x="345" y="48" textAnchor="middle" className="archTitle">
              Connection Scan Engine
            </text>
            <text x="345" y="68" textAnchor="middle" className="archSub">
              Pure Java · DelayScenario
            </text>

            <line
              x1="448"
              y1="55"
              x2="492"
              y2="55"
              className="archLine"
              markerEnd="url(#arrow)"
            />

            <rect
              x="496"
              y="18"
              width="184"
              height="74"
              rx="14"
              className="archBox"
            />
            <text x="588" y="48" textAnchor="middle" className="archTitle">
              Spring Boot API
            </text>
            <text x="588" y="68" textAnchor="middle" className="archSub">
              /simulations · /butterfly
            </text>

            <line
              x1="680"
              y1="55"
              x2="720"
              y2="55"
              className="archLine"
              markerEnd="url(#arrow)"
            />

            <rect
              x="724"
              y="18"
              width="182"
              height="74"
              rx="14"
              className="archBox"
            />
            <text x="815" y="48" textAnchor="middle" className="archTitle">
              React Client
            </text>
            <text x="815" y="68" textAnchor="middle" className="archSub">
              Simulator · Daily
            </text>

            {/* Async / durability / offline / mobile lanes */}
            <line
              x1="104"
              y1="92"
              x2="157"
              y2="148"
              className="archLine archDash"
              markerEnd="url(#arrow)"
            />
            <line
              x1="345"
              y1="92"
              x2="461"
              y2="148"
              className="archLine archDash"
              markerEnd="url(#arrow)"
            />
            <line
              x1="815"
              y1="92"
              x2="764"
              y2="148"
              className="archLine archDash"
              markerEnd="url(#arrow)"
            />

            <rect
              x="14"
              y="152"
              width="286"
              height="84"
              rx="14"
              className="archBox"
            />
            <text x="157" y="182" textAnchor="middle" className="archTitle">
              Offline Delay Study
            </text>
            <text x="157" y="202" textAnchor="middle" className="archSub">
              Swiss timetable + recorded journeys
            </text>
            <text x="157" y="220" textAnchor="middle" className="archAccent">
              Kept offline · ECE {ece} &gt; 5% gate
            </text>

            <rect
              x="318"
              y="152"
              width="286"
              height="84"
              rx="14"
              className="archBox"
            />
            <text x="461" y="182" textAnchor="middle" className="archTitle">
              Durable Batch Workers
            </text>
            <text x="461" y="202" textAnchor="middle" className="archSub">
              PostgreSQL outbox → Kafka → workers
            </text>
            <text x="461" y="220" textAnchor="middle" className="archAccent">
              {formatMs(bench?.recoveryMs ?? 838)} crash recovery ·{" "}
              {bench?.duplicates ?? 0} duplicates
            </text>

            <rect
              x="622"
              y="152"
              width="284"
              height="84"
              rx="14"
              className="archBox"
            />
            <text x="764" y="182" textAnchor="middle" className="archTitle">
              Native Android Alarm
            </text>
            <text x="764" y="202" textAnchor="middle" className="archSub">
              .ics import · AlarmManager · Reboot
            </text>
            <text x="764" y="220" textAnchor="middle" className="archAccent">
              Pixel 9 Pro emulator verified · 0 crashes
            </text>
          </svg>
        </div>
      </section>

      <section className="card builtCard">
        <div className="spread builtHead">
          <h2>
            <Activity />
            Crash recovery &amp; Kafka trade-off
          </h2>
          <a className="s9Action builtLink" href="/ops.html">
            Full Ops report
            <ExternalLink />
          </a>
        </div>
        <p className="builtLead">
          <strong>Why Kafka + PostgreSQL is ~{ratio}× slower</strong> (
          {formatMs(brokerMed)} vs {formatMs(serialMed)} serial): in-memory
          scans only touch CPU and RAM. Broker mode writes every chunk to
          PostgreSQL, relays via Kafka across workers with fenced lease
          generations, and commits idempotently. That overhead buys crash
          recovery with <strong>0 duplicate results</strong> when a worker dies
          mid-batch.
        </p>
        <div className="tableWrap s9Table">
          <table className="builtTable">
            <thead>
              <tr>
                <th>Execution mode</th>
                <th>Median</th>
                <th>What it buys</th>
              </tr>
            </thead>
            <tbody>
              <tr>
                <td>Serial (in-memory)</td>
                <td className="builtNum">{formatMs(serialMed)}</td>
                <td>Simple baseline; zero infrastructure</td>
              </tr>
              <tr>
                <td>Parallel (2 threads)</td>
                <td className="builtNum">{formatMs(parallelMed)}</td>
                <td>1.9× speedup for single-host sweeps</td>
              </tr>
              <tr>
                <td>Kafka + PostgreSQL</td>
                <td className="builtNum">{formatMs(brokerMed)}</td>
                <td>Durable outbox, fenced leases, crash recovery</td>
              </tr>
            </tbody>
          </table>
        </div>
        <dl className="evidence builtMetrics">
          <div>
            <dt>Crash recovery</dt>
            <dd>{formatMs(bench?.recoveryMs ?? 838)}</dd>
          </div>
          <div>
            <dt>Lag drained</dt>
            <dd>
              {bench?.lagBefore ?? 10} → {bench?.lagAfter ?? 0}
            </dd>
          </div>
          <div>
            <dt>Duplicate commits</dt>
            <dd>{bench?.duplicates ?? 0}</dd>
          </div>
          <div>
            <dt>HTTP load p95</dt>
            <dd>25.4 ms (1,000/1,000)</dd>
          </div>
        </dl>
      </section>

      <section className="card builtCard">
        <div className="spread builtHead">
          <h2>
            <FlaskConical />
            Why the ML model stayed offline
          </h2>
          <a className="s9Action builtLink" href="/forecast.html">
            ML evaluation
            <ExternalLink />
          </a>
        </div>
        <p className="builtLead">
          Using 7 pinned December Swiss rail weekdays (283 train / 115
          calibration / 345 held-out departures), logistic regression beat the
          historical rate baseline on Brier score —{" "}
          <strong>and we still rejected shipping it</strong> because calibration
          error exceeded 5% and only 3 held-out dates were available (gate: 20).
          A forecast never silently delays an alarm.
        </p>
        <dl className="evidence builtMetrics">
          <div>
            <dt>Baseline Brier</dt>
            <dd>
              {evalData
                ? evalData.results["weekday-rate-v1"].brier.toFixed(3)
                : "0.245"}
            </dd>
          </div>
          <div>
            <dt>Logit Brier</dt>
            <dd>
              {evalData
                ? evalData.results["on-time-logit-v1"].brier.toFixed(3)
                : "0.124"}
            </dd>
          </div>
          <div>
            <dt>Calibration ECE</dt>
            <dd>{ece}</dd>
          </div>
          <div>
            <dt>Status</dt>
            <dd>Kept offline</dd>
          </div>
        </dl>
      </section>

      <section className="card builtCard builtWide">
        <div className="spread builtHead">
          <h2>
            <Smartphone />
            Android companion &amp; .ics bridge
          </h2>
          <span className="s9Pill">API 33–35 · Zero third-party deps</span>
        </div>
        <p className="builtLead">
          The native Android alarm client (<code>app.fivemore.alarm</code>)
          stays completely offline with zero server or calendar-database
          permissions. Export any commute departure from the{" "}
          <strong>Simulator</strong> tab as a strict single-event{" "}
          <code>.ics</code> file and open it in the Android app for explicit
          review, exact alarm confirmation, timezone invariance, and
          airplane-mode reboot recovery — verified on a Pixel 9 Pro (Android 15)
          emulator with 0 crashes and 0 accessibility errors.
        </p>
      </section>
    </div>
  );
}
