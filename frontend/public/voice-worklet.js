// The browser resamples the mono input to the AudioContext's 16 kHz.
// Batch render quanta into 80 ms messages; never echo the mic to the output.
class VoiceProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.block = new Float32Array(1280);
    this.used = 0;
    this.port.onmessage = ({ data }) => {
      if (data !== "finish") return;
      if (this.used) this.port.postMessage(this.block.slice(0, this.used));
      this.port.postMessage("finished");
      this.block = null;
    };
  }

  process(inputs) {
    if (!this.block) return false;
    const mono = inputs[0]?.[0];
    if (!mono) return true;
    for (const sample of mono) {
      this.block[this.used++] = sample;
      if (this.used === this.block.length) {
        this.port.postMessage(this.block, [this.block.buffer]);
        this.block = new Float32Array(1280);
        this.used = 0;
      }
    }
    return true;
  }
}

registerProcessor("ato5-voice", VoiceProcessor);
