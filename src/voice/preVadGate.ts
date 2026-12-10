export interface PreVadStepResult {
  shouldFeedRecognizer: boolean;
  isSpeechActive: boolean;
  flushUtterance: boolean;
  continuousSpeechMs: number;
  rms: number;
  hasVoiceEnergy?: boolean;
}

export interface PreVadOptions {
  /** Normalized amplitude RMS threshold (PCM16-equivalent ~85 / 32768). */
  minThresholdRms?: number;
  /** Raised normalized RMS threshold when system performance is degraded. */
  constrainedMinThresholdRms?: number;
  /** Trailing silence window (ms) kept open before flushing utterance to recognizer. */
  hangoverMs?: number;
}

const DEFAULT_MIN_RMS = 85 / 32768;
const DEFAULT_CONSTRAINED_MIN_RMS = 130 / 32768;
const INITIAL_NOISE_FLOOR_RMS = 35 / 32768;
const MIN_NOISE_FLOOR_RMS = 20 / 32768;
const MAX_NOISE_FLOOR_RMS = 420 / 32768;
// First-order ~95 Hz RC high-pass coefficient at 16 kHz: 1 / (1 + tan(pi * 95 / 16000))
const HPF_ALPHA = 1 / (1 + Math.tan((Math.PI * 95) / 16_000));

/**
 * Ultra-fast (~0.02 ms) Pre-VAD gate that skips Vosk WASM inference completely during silence,
 * filters sub-vocal low-frequency rumble (~95 Hz HPF), adapts to ambient background noise without
 * letting peak speech poison the floor, and tracks continuous speech duration to reject video dialogue.
 */
export class PreVadGate {
  private readonly minThresholdRms: number;
  private readonly constrainedMinThresholdRms: number;
  private readonly hangoverMs: number;

  private noiseFloorRms = INITIAL_NOISE_FLOOR_RMS;
  private windowMinRms = INITIAL_NOISE_FLOOR_RMS;
  private hasWindowSample = false;
  private speechStartedElapsedMs = 0;
  private lastSpeechEnergyElapsedMs = 0;
  private wasActive = false;

  constructor(options?: PreVadOptions) {
    this.minThresholdRms = options?.minThresholdRms ?? DEFAULT_MIN_RMS;
    this.constrainedMinThresholdRms =
      options?.constrainedMinThresholdRms ?? DEFAULT_CONSTRAINED_MIN_RMS;
    this.hangoverMs = options?.hangoverMs ?? 520;
  }

  reset(): void {
    this.noiseFloorRms = INITIAL_NOISE_FLOOR_RMS;
    this.windowMinRms = INITIAL_NOISE_FLOOR_RMS;
    this.hasWindowSample = false;
    this.speechStartedElapsedMs = 0;
    this.lastSpeechEnergyElapsedMs = 0;
    this.wasActive = false;
  }

  recalibrateFloor(steadyRms: number): void {
    const safeFloorTarget = Math.min(
      MAX_NOISE_FLOOR_RMS,
      Math.max(
        30 / 32768,
        Math.min(Math.max(steadyRms, 30 / 32768), Math.max(this.windowMinRms, 30 / 32768)),
      ),
    );
    this.noiseFloorRms = Math.min(
      MAX_NOISE_FLOOR_RMS,
      Math.max(30 / 32768, this.noiseFloorRms * 0.65 + safeFloorTarget * 0.35),
    );
    this.wasActive = false;
    this.speechStartedElapsedMs = 0;
    this.lastSpeechEnergyElapsedMs = 0;
  }

  /**
   * Analyzes float audio samples in [-1, 1] at 16 kHz.
   */
  analyzeFloatChunk(
    samples: Float32Array,
    nowElapsedMs: number,
    options?: {
      isSpeakerGuarded?: boolean;
      isConstrained?: boolean;
    },
  ): PreVadStepResult {
    const count = samples.length;
    if (count <= 0) {
      return {
        shouldFeedRecognizer: false,
        isSpeechActive: false,
        flushUtterance: false,
        continuousSpeechMs: 0,
        rms: 0,
        hasVoiceEnergy: false,
      };
    }

    let sum = 0;
    for (let i = 0; i < count; i++) {
      sum += samples[i];
    }
    const mean = sum / count;

    let sumSq = 0;
    let zeroCrossings = 0;
    let prevX = samples[0] - mean;
    let prevY = 0;
    let prevPositive = true;
    for (let i = 0; i < count; i++) {
      const x = samples[i] - mean;
      const y = HPF_ALPHA * (prevY + x - prevX);
      prevX = x;
      prevY = y;
      sumSq += y * y;
      const curPositive = y >= 0;
      if (i > 0 && curPositive !== prevPositive) {
        zeroCrossings++;
      }
      prevPositive = curPositive;
    }

    const rms = Math.sqrt(sumSq / count);
    const zcr = zeroCrossings / count;

    const isConstrained = options?.isConstrained ?? false;
    const isSpeakerGuarded = options?.isSpeakerGuarded ?? false;

    const baseFloor = isConstrained ? this.constrainedMinThresholdRms : this.minThresholdRms;
    const multiplier = isSpeakerGuarded ? 2.05 : isConstrained ? 1.8 : 1.6;
    const snrMargin = (isSpeakerGuarded ? 35 : isConstrained ? 28 : 22) / 32768;
    const energyThreshold = Math.max(baseFloor, this.noiseFloorRms * multiplier + snrMargin);
    const speechLikeZcr = zcr >= 0.004 && zcr <= 0.52;
    const hasVoiceEnergy = rms >= energyThreshold && speechLikeZcr;

    if (!this.hasWindowSample) {
      this.windowMinRms = Math.max(MIN_NOISE_FLOOR_RMS, rms);
      this.hasWindowSample = true;
    } else {
      // Decay minimum slightly downward (~0.8% per frame) so rising ambient noise tracks too
      const decayedMin = this.windowMinRms * 1.008;
      this.windowMinRms = Math.max(MIN_NOISE_FLOOR_RMS, Math.min(decayedMin, rms));
    }

    if (!this.wasActive && !hasVoiceEnergy) {
      if (rms < this.noiseFloorRms) {
        this.noiseFloorRms = Math.min(
          MAX_NOISE_FLOOR_RMS,
          Math.max(MIN_NOISE_FLOOR_RMS, this.noiseFloorRms * 0.84 + rms * 0.16),
        );
      } else if (rms <= energyThreshold * 0.88) {
        this.noiseFloorRms = Math.min(
          MAX_NOISE_FLOOR_RMS,
          Math.max(MIN_NOISE_FLOOR_RMS, this.noiseFloorRms * 0.985 + rms * 0.015),
        );
      }
    }

    if (hasVoiceEnergy) {
      if (!this.wasActive) {
        this.speechStartedElapsedMs = nowElapsedMs;
      }
      this.lastSpeechEnergyElapsedMs = nowElapsedMs;
      this.wasActive = true;
      return {
        shouldFeedRecognizer: true,
        isSpeechActive: true,
        flushUtterance: false,
        continuousSpeechMs: Math.max(0, nowElapsedMs - this.speechStartedElapsedMs),
        rms,
        hasVoiceEnergy: true,
      };
    }

    if (this.wasActive) {
      const silenceMs = nowElapsedMs - this.lastSpeechEnergyElapsedMs;
      if (silenceMs <= this.hangoverMs) {
        return {
          shouldFeedRecognizer: true,
          isSpeechActive: true,
          flushUtterance: false,
          continuousSpeechMs: Math.max(0, nowElapsedMs - this.speechStartedElapsedMs),
          rms,
          hasVoiceEnergy: false,
        };
      }
      const totalSpeechMs = Math.max(
        0,
        this.lastSpeechEnergyElapsedMs - this.speechStartedElapsedMs,
      );
      this.wasActive = false;
      this.speechStartedElapsedMs = 0;
      return {
        shouldFeedRecognizer: false,
        isSpeechActive: false,
        flushUtterance: true,
        continuousSpeechMs: totalSpeechMs,
        rms,
        hasVoiceEnergy: false,
      };
    }

    return {
      shouldFeedRecognizer: false,
      isSpeechActive: false,
      flushUtterance: false,
      continuousSpeechMs: 0,
      rms,
      hasVoiceEnergy: false,
    };
  }
}

/**
 * Downsamples or resamples mono Float32 PCM audio from browser AudioContext rate (e.g. 48 kHz / 44.1 kHz)
 * to 16,000 Hz required by Vosk acoustic models using boxcar averaging on downsampling.
 */
export function resampleTo16kHzMono(input: Float32Array, inputSampleRate: number): Float32Array {
  const targetRate = 16_000;
  if (input.length === 0 || !Number.isFinite(inputSampleRate) || inputSampleRate <= 0) {
    return new Float32Array(0);
  }
  if (Math.round(inputSampleRate) === targetRate) {
    return input;
  }

  const ratio = inputSampleRate / targetRate;
  const outputLength = Math.max(1, Math.floor(input.length / ratio));
  const output = new Float32Array(outputLength);

  if (ratio > 1) {
    let offsetResult = 0;
    let offsetBuffer = 0;
    while (offsetResult < outputLength) {
      const nextOffsetBuffer = Math.min(input.length, Math.round((offsetResult + 1) * ratio));
      let accum = 0;
      let count = 0;
      for (let i = offsetBuffer; i < nextOffsetBuffer; i++) {
        accum += input[i];
        count++;
      }
      output[offsetResult] = count > 0 ? accum / count : 0;
      offsetResult++;
      offsetBuffer = nextOffsetBuffer;
    }
    return output;
  }

  // Linear interpolation for upsampling (<16 kHz)
  for (let i = 0; i < outputLength; i++) {
    const srcPos = i * ratio;
    const idx = Math.floor(srcPos);
    const frac = srcPos - idx;
    const s0 = input[Math.min(idx, input.length - 1)];
    const s1 = input[Math.min(idx + 1, input.length - 1)];
    output[i] = s0 + (s1 - s0) * frac;
  }
  return output;
}

/**
 * Fixed-size 1600-sample (100 ms @ 16 kHz) ring accumulator for smooth Pre-VAD + Vosk chunks.
 */
export class AudioChunkFramer {
  private readonly targetSamples: number;
  private buffer: Float32Array;
  private filled = 0;

  constructor(targetSamples = 1600) {
    this.targetSamples = Math.max(256, targetSamples);
    this.buffer = new Float32Array(this.targetSamples);
  }

  reset(): void {
    this.filled = 0;
  }

  push(samples: Float32Array): Float32Array[] {
    const frames: Float32Array[] = [];
    let offset = 0;
    while (offset < samples.length) {
      const remainingSpace = this.targetSamples - this.filled;
      const toCopy = Math.min(remainingSpace, samples.length - offset);
      this.buffer.set(samples.subarray(offset, offset + toCopy), this.filled);
      this.filled += toCopy;
      offset += toCopy;
      if (this.filled === this.targetSamples) {
        frames.push(this.buffer);
        this.buffer = new Float32Array(this.targetSamples);
        this.filled = 0;
      }
    }
    return frames;
  }

  flush(): Float32Array | null {
    if (this.filled === 0) return null;
    const remainder = this.buffer.slice(0, this.filled);
    this.filled = 0;
    return remainder;
  }
}
