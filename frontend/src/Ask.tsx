import { useEffect, useId, useRef, useState } from "react";
import { ArrowRight, Mic, Square, Volume2, X } from "lucide-react";
import {
  clock,
  duration,
  labelDate,
  request,
  type City,
  type Query,
  type Receipt,
} from "./model";
import {
  supportsVoice,
  VoiceTurn,
  type VoiceMode,
  type VoicePhase,
} from "./voice";
import { spokenQuestion } from "./voiceText";
import "./ask.css";

type Provider = "local" | "api-key" | "vertex-adc";
export type Answer = {
  answer: string;
  source: "local" | "gemini" | "engine-fallback";
  tool: "latest_departure" | "delay_train" | "biggest_cliff";
  route: Query;
  date: string;
  mode: "scheduled" | "fictional";
  zone: string;
  windowStart: string;
  windowEnd: string;
  from: string;
  to: string;
  index: number | null;
  departure: string | null;
  arrival: string | null;
  delay: {
    tripId: string;
    delaySeconds: number;
    fromStop: string | null;
  } | null;
};

const modes = {
  local: "Local rules",
  "api-key": "Gemini Developer API",
  "vertex-adc": "Gemini on Vertex AI",
};

const listening = {
  connecting: "Connecting to the microphone…",
  listening: "Listening · Up to 30 seconds",
  finishing: "Finishing transcription…",
};

function Spark() {
  const id = useId();
  return (
    <svg aria-hidden="true" className="askSpark" viewBox="0 0 40 40">
      <defs>
        <linearGradient id={id} x1="0" y1="1" x2="1" y2="0">
          <stop stopColor="#159eae" />
          <stop offset=".47" stopColor="#478bfa" />
          <stop offset="1" stopColor="#ffd997" />
        </linearGradient>
      </defs>
      <path
        fill={`url(#${id})`}
        d="M19 2C20 15 23 18 36 21C23 23 20 26 17 39C16 26 12 23 1 20C13 18 16 15 19 2Z"
      />
      <path fill="var(--accent)" d="M32 1q1 6 7 7-6 1-7 7-1-6-7-7 6-1 7-7Z" />
    </svg>
  );
}

// Prefer the right gutter. When there isn't one, make room for controls as
// they scroll underneath, including the race scrubber and the footer links.
function useLauncher() {
  const ref = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    const button = ref.current!;
    let frame = 0;
    function place() {
      frame = 0;
      if (document.querySelector("dialog[open]")) return;
      const box = button.getBoundingClientRect();
      const bottom = innerHeight - parseFloat(getComputedStyle(button).bottom);
      let top = bottom - box.height;
      const controls = document.querySelectorAll(
        "button, input, select, summary, a[href], [role='slider'], .raceFreezeBanner, .dayTimes, .daySource strong",
      );
      const obstacles: DOMRect[] = [];
      for (const control of controls) {
        if (control === button) continue;
        const rect = control.getBoundingClientRect();
        if (
          rect.right >= box.left - 6 &&
          rect.top < bottom &&
          rect.bottom > top - 200
        )
          obstacles.push(rect);
      }
      for (const rect of obstacles.sort((a, b) => b.top - a.top)) {
        if (rect.bottom > top - 6 && rect.top < top + box.height + 6)
          top = rect.top - box.height - 8;
      }
      button.style.translate = `0 ${Math.max(8, top) - (bottom - box.height)}px`;
    }
    const schedule = () => {
      if (!frame) frame = requestAnimationFrame(place);
    };
    const observer = new ResizeObserver(schedule);
    observer.observe(document.body);
    window.addEventListener("scroll", schedule, true);
    window.addEventListener("resize", schedule);
    return () => {
      observer.disconnect();
      cancelAnimationFrame(frame);
      window.removeEventListener("scroll", schedule, true);
      window.removeEventListener("resize", schedule);
    };
  }, []);
  return ref;
}

export function Ask({
  query,
  city,
  receipt,
  daily,
  onShow,
}: {
  query: Query;
  city: City;
  receipt: Receipt;
  daily?: { when: "now" | "tomorrow"; deadline: string };
  onShow: (result: Answer) => void;
}) {
  const launcher = useLauncher();
  const panel = useRef<HTMLDialogElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const pending = useRef<AbortController | null>(null);
  const capture = useRef<VoiceTurn | null>(null);
  const speech = useRef<SpeechSynthesisUtterance | null>(null);
  const [provider, setProvider] = useState<Provider>();
  const [voice, setVoice] = useState<VoiceMode>();
  const [question, setQuestion] = useState("");
  const [answer, setAnswer] = useState<Answer>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [phase, setPhase] = useState<VoicePhase>();
  const [partial, setPartial] = useState("");
  const [speaking, setSpeaking] = useState(false);
  const [audioError, setAudioError] = useState("");
  const deadline = daily?.deadline ?? (city.id === "demo" ? "9:00" : "9:30");
  const time =
    city.id === "demo"
      ? "8:25"
      : query.city === "nyc" &&
          query.origin === "LI:171" &&
          query.destination === "NYC:TimesSquare"
        ? "8:32"
        : receipt.samples
            .find((s) => s.legs.length)
            ?.legs[0].departure.slice(11, 16);
  const examples = [
    `When should I leave to arrive by ${deadline}?`,
    ...(!daily && time ? [`What if the ${time} is 7 minutes late?`] : []),
    "Where’s the biggest cliff?",
  ];
  const canSpeak =
    typeof window !== "undefined" &&
    !!window.speechSynthesis &&
    typeof window.SpeechSynthesisUtterance === "function";

  function stopSpeaking() {
    if (!speech.current) return;
    speech.current = null;
    window.speechSynthesis.cancel();
    setSpeaking(false);
  }

  function play(verified: Answer) {
    if (!canSpeak || document.hidden || !panel.current?.open) return;
    stopSpeaking();
    setAudioError("");
    // No interim text, provider audio or arbitrary model wording is spoken.
    const utterance = new SpeechSynthesisUtterance(verified.answer);
    utterance.lang = "en-US";
    speech.current = utterance;
    const end = (failed: boolean) => {
      if (speech.current !== utterance) return;
      speech.current = null;
      setSpeaking(false);
      if (failed) setAudioError("Your browser couldn’t play this answer.");
    };
    utterance.onend = () => end(false);
    utterance.onerror = () => end(true);
    setSpeaking(true);
    try {
      window.speechSynthesis.speak(utterance);
    } catch {
      end(true);
    }
  }

  function stopInput() {
    capture.current?.cancel();
    capture.current = null;
    setPhase(undefined);
    setPartial("");
  }

  function halt() {
    stopInput();
    stopSpeaking();
    pending.current?.abort();
    pending.current = null;
    setBusy(false);
  }

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    request<{ provider: Provider }>("ask", signal)
      .then(async (status) => {
        if (signal.aborted || !Object.hasOwn(modes, status.provider)) return;
        setProvider(status.provider);
        if (status.provider === "local") {
          if (supportsVoice("browser")) setVoice("browser");
          return;
        }
        const live = await request<{ enabled: boolean; mode: Provider }>(
          "ask/live",
          signal,
        );
        if (
          !signal.aborted &&
          live.enabled &&
          live.mode === status.provider &&
          supportsVoice("live")
        )
          setVoice("live");
      })
      .catch(() => {});
    const visibility = () => {
      if (document.hidden) halt();
    };
    window.addEventListener("pagehide", halt);
    document.addEventListener("visibilitychange", visibility);
    return () => {
      controller.abort();
      window.removeEventListener("pagehide", halt);
      document.removeEventListener("visibilitychange", visibility);
      halt();
    };
  }, []);

  function dismiss() {
    halt();
    panel.current?.close();
    launcher.current?.focus({ preventScroll: true });
  }

  function edit(next: string) {
    stopSpeaking();
    setAudioError("");
    setError("");
    setAnswer(undefined);
    setQuestion(next);
  }

  async function submit(text: string, spoken = false) {
    if (!provider || pending.current || capture.current || !text.trim()) return;
    if (text.length > 320)
      return setError("Ask a shorter question (320 characters maximum).");
    edit(text);
    const controller = new AbortController();
    pending.current = controller;
    setBusy(true);
    const timer = window.setTimeout(() => controller.abort(), 35000);
    try {
      // Do not attach coordinates, labels, personal logs, feeds or credentials.
      const {
        city,
        origin,
        destination,
        accessSeconds,
        egressSeconds,
        transferSeconds,
      } = query;
      const result = await request<Answer>(
        daily ? "daily/ask" : "ask",
        controller.signal,
        {
          question: text.trim(),
          route: {
            city,
            origin,
            destination,
            accessSeconds,
            egressSeconds,
            transferSeconds,
          },
          ...(daily && { when: daily.when }),
        },
      );
      if (!controller.signal.aborted) {
        setAnswer(result);
        if (spoken) play(result);
      }
    } catch (err) {
      if (pending.current === controller)
        setError(
          err instanceof Error &&
            !controller.signal.aborted &&
            !(err instanceof SyntaxError || err instanceof TypeError)
            ? err.message
            : "Ask ato5 couldn’t connect. You can still use the route form.",
        );
    } finally {
      window.clearTimeout(timer);
      if (pending.current === controller) {
        pending.current = null;
        setBusy(false);
      }
    }
  }

  function listen() {
    if (!voice || capture.current || pending.current) return;
    edit(question);
    const turn = new VoiceTurn({
      phase: setPhase,
      partial: setPartial,
      error: (message) => {
        stopInput();
        setError(message);
      },
      final: (text) => {
        stopInput();
        void submit(spokenQuestion(text), true);
      },
    });
    capture.current = turn;
    void turn.start(voice);
  }

  return (
    <>
      <button
        ref={launcher}
        className="askLauncher"
        type="button"
        aria-haspopup="dialog"
        aria-label="Ask ato5"
        title="Ask ato5"
        onClick={() => {
          panel.current?.showModal();
          input.current?.focus({ preventScroll: true });
        }}
      >
        <Spark />
        <span>Ask ato5</span>
      </button>
      <dialog
        className="ask"
        ref={panel}
        aria-labelledby="ask-heading"
        aria-describedby="ask-context"
        onCancel={(e) => {
          e.preventDefault();
          dismiss();
        }}
        onClick={(e) => {
          if (e.target === e.currentTarget) dismiss();
        }}
      >
        <div className="askBody">
          <div className="spread">
            <h2 id="ask-heading">
              <Spark />
              Ask ato5
            </h2>
            <button type="button" className="askClose" onClick={dismiss}>
              <X aria-hidden="true" />
              Close
            </button>
          </div>
          <p id="ask-context">
            <b>
              {city.stops.find((s) => s.id === query.origin)?.name} →{" "}
              {city.stops.find((s) => s.id === query.destination)?.name}
            </b>
            {daily
              ? `${daily.when === "now" ? "Now" : "Tomorrow"} · ${labelDate(city.date)} · Timetable estimate`
              : `Study date · ${labelDate(city.date)} · ${city.id === "demo" ? "Fictional · " : ""}Not live transit`}
          </p>
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void submit(question);
            }}
          >
            <label htmlFor="question">
              {daily
                ? "Selected route only · verify before leaving"
                : "Ask about this route or name both stations in order."}
            </label>
            {!answer && !phase && !busy && (
              <div className="askExamples">
                {examples.map((text) => (
                  <button
                    type="button"
                    key={text}
                    onClick={() => {
                      edit(text);
                      input.current?.focus();
                    }}
                  >
                    {text}
                  </button>
                ))}
              </div>
            )}
            <div className="askCompose">
              <input
                ref={input}
                id="question"
                type="text"
                autoComplete="off"
                maxLength={320}
                required
                aria-invalid={!!error}
                aria-describedby="ask-privacy ask-error"
                value={phase ? partial : question}
                placeholder={phase ? listening[phase] : "Type your question…"}
                readOnly={busy || !!phase}
                onChange={(e) => edit(e.target.value)}
              />
              <div className="askControls">
                {phase ? (
                  <>
                    <button type="button" onClick={stopInput}>
                      Cancel voice input
                    </button>
                    {phase === "listening" && (
                      <button
                        type="button"
                        className="askSend"
                        onClick={() => capture.current?.finish()}
                      >
                        <Square aria-hidden="true" />
                        Finish speaking
                      </button>
                    )}
                  </>
                ) : (
                  <>
                    <button
                      type="button"
                      disabled={!voice || busy}
                      onClick={listen}
                      aria-describedby="ask-privacy"
                    >
                      <Mic aria-hidden="true" />
                      Start voice input
                    </button>
                    <button
                      type="submit"
                      className="askSend"
                      disabled={!provider || !question.trim() || busy}
                    >
                      Ask <ArrowRight aria-hidden="true" />
                    </button>
                  </>
                )}
              </div>
            </div>
            <p id="ask-privacy">
              {!provider
                ? "Use the route form while Ask is unavailable."
                : provider === "local"
                  ? "Local rules. "
                  : `Your question and route go to ${modes[provider]}. Use public stops only. `}
              {provider &&
                (voice === "browser"
                  ? "Your browser may send audio to its speech service."
                  : voice === "live"
                    ? "Voice sends audio to Gemini Live for transcription."
                    : typeof window !== "undefined" && !window.isSecureContext
                      ? "Voice needs HTTPS or localhost."
                      : "Voice input unavailable.")}
              {voice &&
                (canSpeak
                  ? " Voice submits once and reads the answer aloud."
                  : " Voice submits once.")}
            </p>
          </form>
          <p role="alert" id="ask-error">
            {error}
          </p>
          <div role="status" aria-atomic="true">
            {phase && listening[phase]}
            {busy && "Checking the timetable…"}
            {answer && (
              <div className="askResult">
                <small>
                  {answer.from} → {answer.to} · {labelDate(answer.date)} ·{" "}
                  {daily
                    ? "Timetable estimate"
                    : answer.mode === "fictional"
                      ? "Fictional timetable"
                      : "Scheduled, not live"}
                </small>
                <strong>{answer.answer}</strong>
                <small>
                  {clock(answer.windowStart)} – {clock(answer.windowEnd)} ·{" "}
                  {answer.zone} · Walks {duration(answer.route.accessSeconds)}{" "}
                  in, {duration(answer.route.egressSeconds)} out
                </small>
                {answer.delay && (
                  <small>
                    One simulated commuter per start. The whole service is
                    delayed, not just your trip.
                  </small>
                )}
                {answer.source === "engine-fallback" && (
                  <small>
                    Showing the engine’s answer because the AI wording couldn’t
                    be verified.
                  </small>
                )}
                {audioError && <small>{audioError}</small>}
              </div>
            )}
          </div>
          {answer && (
            <div className="askControls">
              {canSpeak && (
                <button
                  type="button"
                  onClick={() => (speaking ? stopSpeaking() : play(answer))}
                >
                  {speaking ? (
                    <>
                      <Square aria-hidden="true" />
                      Stop speaking
                    </>
                  ) : (
                    <>
                      <Volume2 aria-hidden="true" />
                      Play answer
                    </>
                  )}
                </button>
              )}
              {(answer.index != null || answer.delay) && (
                <button
                  className="askShow"
                  type="button"
                  onClick={() => {
                    dismiss();
                    onShow(answer);
                  }}
                >
                  {answer.delay ? "See in Butterfly" : "See departure receipt"}
                  <ArrowRight aria-hidden="true" />
                </button>
              )}
            </div>
          )}
          {(error || !provider) && (
            <button
              className="askShow"
              type="button"
              onClick={() => {
                dismiss();
                document
                  .querySelector<HTMLButtonElement>(
                    daily ? '[data-picker="From"]' : '[data-picker="City"]',
                  )
                  ?.focus();
              }}
            >
              Use the route form
            </button>
          )}
        </div>
      </dialog>
    </>
  );
}
