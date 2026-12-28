export type VoiceMode = "browser" | "live";
export type VoicePhase = "connecting" | "listening" | "finishing";

type Events = {
  phase: (phase: VoicePhase) => void;
  partial: (text: string) => void;
  final: (text: string) => void;
  error: (message: string) => void;
};

// Recognition is not standard in all browsers or in TypeScript's DOM library.
type Recognition = {
  lang: string;
  continuous: boolean;
  interimResults: boolean;
  onstart: () => void;
  onresult: (event: { results: SpeechRecognitionResultList }) => void;
  onerror: (event: { error: string }) => void;
  onend: () => void;
  start(): void;
  stop(): void;
  abort(): void;
};

function recognition() {
  const browser = window as Window & {
    SpeechRecognition?: new () => Recognition;
    webkitSpeechRecognition?: new () => Recognition;
  };
  return browser.SpeechRecognition ?? browser.webkitSpeechRecognition;
}

export function supportsVoice(mode: VoiceMode) {
  if (!window.isSecureContext) return false;
  return mode === "browser"
    ? !!recognition()
    : typeof navigator.mediaDevices?.getUserMedia === "function" &&
        typeof window.AudioContext === "function" &&
        typeof window.AudioWorkletNode === "function" &&
        typeof window.WebSocket === "function";
}

const rate = 16000;
const maxBytes = 30 * rate * 2;
const unavailable =
  "Voice input couldn’t connect. Try again or type your question.";
const denied =
  "Microphone access was blocked. Allow access or type your question.";
const noSpeech =
  "I didn’t catch that. Try speaking again or type your question.";

export function pcm16(samples: Float32Array) {
  const bytes = new ArrayBuffer(samples.length * 2);
  const view = new DataView(bytes);
  samples.forEach((sample, i) => {
    const level = Math.max(-1, Math.min(1, sample));
    view.setInt16(i * 2, Math.round(level * (level < 0 ? 32768 : 32767)), true);
  });
  return bytes;
}

/** One explicit mic gesture, one final transcript. Closing never submits partial text. */
export class VoiceTurn {
  private events: Events;
  private phase: VoicePhase = "connecting";
  private closed = false;
  private timer?: number;
  private browser?: Recognition;
  private socket?: WebSocket;
  private audio?: AudioContext;
  private mic?: MediaStream;
  private processor?: AudioWorkletNode;

  constructor(events: Events) {
    this.events = events;
  }

  async start(mode: VoiceMode) {
    this.events.phase("connecting");
    this.timer = window.setTimeout(() => this.fail(unavailable), 20000);
    try {
      if (!supportsVoice(mode)) return this.fail(unavailable);
      if (mode === "browser") this.startBrowser();
      else await this.startLive();
    } catch (err) {
      this.fail(
        err instanceof DOMException && err.name === "NotAllowedError"
          ? denied
          : unavailable,
      );
    }
  }

  private listen() {
    if (this.closed || this.phase !== "connecting") return;
    this.phase = "listening";
    this.events.phase(this.phase);
    window.clearTimeout(this.timer);
    this.timer = window.setTimeout(() => this.finish(), 30000);
  }

  finish() {
    if (this.closed || this.phase !== "listening") return;
    this.phase = "finishing";
    this.events.phase(this.phase);
    window.clearTimeout(this.timer);
    this.timer = window.setTimeout(() => this.fail(unavailable), 15000);
    this.browser?.stop();
    this.mic?.getTracks().forEach((track) => track.stop());
    this.processor?.port.postMessage("finish");
  }

  private releaseAudio() {
    this.mic?.getTracks().forEach((track) => track.stop());
    this.mic = undefined;
    this.processor?.port.close();
    this.processor?.disconnect();
    this.processor = undefined;
    void this.audio?.close();
    this.audio = undefined;
  }

  cancel() {
    if (this.closed) return;
    this.closed = true;
    window.clearTimeout(this.timer);
    this.releaseAudio();
    this.socket?.close();
    this.browser?.abort();
  }

  private fail(message: string) {
    if (this.closed) return;
    this.cancel();
    this.events.error(message);
  }

  private complete(text: string) {
    if (this.closed) return;
    if (!text.trim()) return this.fail(noSpeech);
    this.cancel();
    this.events.final(text.trim());
  }

  private startBrowser() {
    const Recognizer = recognition()!;
    const browser = (this.browser = new Recognizer());
    browser.lang = "en-US";
    browser.continuous = false;
    browser.interimResults = true;
    browser.onstart = () => this.listen();
    browser.onresult = ({ results }) => {
      if (this.closed || !results.length) return;
      const parts = Array.from(results);
      const text = parts.map((p) => p[0].transcript).join(" ");
      if (parts.every((p) => p.isFinal)) this.complete(text);
      else this.events.partial(text);
    };
    browser.onerror = ({ error }) =>
      this.fail(
        error === "not-allowed" || error === "service-not-allowed"
          ? denied
          : error === "no-speech"
            ? noSpeech
            : unavailable,
      );
    browser.onend = () => this.fail(noSpeech);
    browser.start();
  }

  private async startLive() {
    const context = (this.audio = new AudioContext({ sampleRate: rate }));
    if (context.sampleRate !== rate) return this.fail(unavailable);
    await Promise.all([
      context.resume(),
      context.audioWorklet.addModule("/voice-worklet.js"),
    ]);
    if (this.closed) return;
    const mic = await navigator.mediaDevices.getUserMedia({
      audio: { channelCount: 1 },
    });
    // The user can dismiss the sheet while the OS permission prompt is open.
    if (this.closed) return mic.getTracks().forEach((t) => t.stop());
    this.mic = mic;
    const source = context.createMediaStreamSource(mic);
    const processor = (this.processor = new AudioWorkletNode(
      context,
      "ato5-voice",
      {
        channelCount: 1,
        channelCountMode: "explicit",
      },
    ));
    processor.onprocessorerror = () => this.fail(unavailable);
    const url = new URL("/v1/ask/live", window.location.href);
    url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
    const socket = (this.socket = new WebSocket(url.href));
    socket.onclose = socket.onerror = () => this.fail(unavailable);
    socket.onmessage = ({ data }) => {
      if (this.closed) return;
      try {
        const message = JSON.parse(data);
        if (message.type === "error") {
          this.fail(
            typeof message.message === "string" ? message.message : unavailable,
          );
        } else if (message.type === "ready" && this.phase === "connecting") {
          source.connect(processor);
          processor.connect(context.destination);
          this.listen();
        } else if (
          this.phase !== "connecting" &&
          typeof message.text === "string"
        ) {
          if (message.type === "partial") this.events.partial(message.text);
          if (message.type === "transcript") this.complete(message.text);
        }
      } catch {
        this.fail(unavailable);
      }
    };
    let sent = 0;
    processor.port.onmessage = ({ data }) => {
      if (this.closed || this.phase === "connecting" || !this.processor) return;
      if (socket.readyState !== WebSocket.OPEN || socket.bufferedAmount > 64000)
        return this.fail(unavailable);
      if (data instanceof Float32Array) {
        const bytes = pcm16(data.subarray(0, (maxBytes - sent) / 2));
        if (bytes.byteLength > 8192) return this.fail(unavailable);
        socket.send(bytes);
        sent += bytes.byteLength;
      }
      if (data === "finished" || sent === maxBytes) {
        this.finish();
        this.releaseAudio();
        socket.send(JSON.stringify({ type: "finish" }));
      }
    };
  }
}
