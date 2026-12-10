import test from 'node:test';
import assert from 'node:assert/strict';
import { AudioChunkFramer, PreVadGate, resampleTo16kHzMono } from './preVadGate';

function createSineWave(freqHz: number, sampleRate: number, length: number, amplitude: number): Float32Array {
  const out = new Float32Array(length);
  for (let i = 0; i < length; i++) {
    out[i] = amplitude * Math.sin((2 * Math.PI * freqHz * i) / sampleRate);
  }
  return out;
}

test('PreVadGate skips silence, activates on speech-like energy, holds hangover, and flushes utterance', () => {
  const vad = new PreVadGate({ hangoverMs: 700 });
  const silence = new Float32Array(1600);
  const speech = createSineWave(320, 16000, 1600, 0.08);

  const s1 = vad.analyzeFloatChunk(silence, 100);
  assert.equal(s1.shouldFeedRecognizer, false);
  assert.equal(s1.isSpeechActive, false);
  assert.equal(s1.flushUtterance, false);

  const v1 = vad.analyzeFloatChunk(speech, 200);
  assert.equal(v1.shouldFeedRecognizer, true);
  assert.equal(v1.isSpeechActive, true);
  assert.equal(v1.flushUtterance, false);

  const v2 = vad.analyzeFloatChunk(speech, 500);
  assert.equal(v2.continuousSpeechMs, 300);

  // Within hangover (<= 700ms after t=500ms) keeps feeding without flush
  const hang = vad.analyzeFloatChunk(silence, 950);
  assert.equal(hang.shouldFeedRecognizer, true);
  assert.equal(hang.isSpeechActive, true);
  assert.equal(hang.flushUtterance, false);

  // Past hangover (> 700ms after t=500ms) stops feeding and flushes final utterance
  const flushed = vad.analyzeFloatChunk(silence, 1260);
  assert.equal(flushed.shouldFeedRecognizer, false);
  assert.equal(flushed.isSpeechActive, false);
  assert.equal(flushed.flushUtterance, true);
});

test('PreVadGate rejects DC / low-ZCR rumble and ultra-high-ZCR hiss', () => {
  const vad = new PreVadGate();
  const dcRumble = new Float32Array(1600).fill(0.2);
  const r1 = vad.analyzeFloatChunk(dcRumble, 100);
  assert.equal(r1.shouldFeedRecognizer, false);

  // Alternating +0.1 / -0.1 gives ZCR ~ 1.0 (> 0.48 limit)
  const highHiss = new Float32Array(1600);
  for (let i = 0; i < highHiss.length; i++) {
    highHiss[i] = i % 2 === 0 ? 0.1 : -0.1;
  }
  const r2 = vad.analyzeFloatChunk(highHiss, 200);
  assert.equal(r2.shouldFeedRecognizer, false);
});

test('resampleTo16kHzMono downsamples 48kHz->16kHz, passes 16kHz through, and AudioChunkFramer emits 1600-sample frames', () => {
  const input48 = createSineWave(440, 48000, 4800, 0.25);
  const down = resampleTo16kHzMono(input48, 48000);
  assert.equal(down.length, 1600);

  const input16 = new Float32Array(1000).fill(0.1);
  assert.equal(resampleTo16kHzMono(input16, 16000), input16);

  const framer = new AudioChunkFramer(1600);
  assert.equal(framer.push(new Float32Array(700)).length, 0);
  assert.equal(framer.push(new Float32Array(1000)).length, 1);
  const twoMore = framer.push(new Float32Array(3200));
  assert.equal(twoMore.length, 2);
  assert.equal(twoMore[0].length, 1600);

  assert.equal(framer.push(new Float32Array(420)).length, 0);
  const remainder = framer.flush();
  assert.ok(remainder !== null && remainder.length === 520);
  assert.equal(framer.flush(), null);
});

test('PreVadGate detects soft speech vowel onsets without clipping low-pitch energy', () => {
  const vad = new PreVadGate();
  // ~130 Hz voiced vowel at ~220/32768 (~0.0067) peak * 0.707 ~ 0.009 amplitude
  const softVowel = createSineWave(130, 16000, 1600, 0.011);
  const step = vad.analyzeFloatChunk(softVowel, 150);
  assert.equal(step.shouldFeedRecognizer, true);
  assert.equal(step.isSpeechActive, true);
});

test('PreVadGate ignores microphone DC bias while detecting soft hands-free speech without floor poisoning', () => {
  const vad = new PreVadGate();
  const baseSpeech = createSineWave(360, 16000, 1600, 165 / 32768);
  const dcSpeech = new Float32Array(1600);
  const nearThresholdNoise = new Float32Array(1600);
  const baseNoise = createSineWave(360, 16000, 1600, 110 / 32768);
  for (let i = 0; i < 1600; i++) {
    dcSpeech[i] = 220 / 32768 + baseSpeech[i];
    nearThresholdNoise[i] = 220 / 32768 + baseNoise[i];
  }

  for (let i = 1; i <= 15; i++) {
    const idle = vad.analyzeFloatChunk(nearThresholdNoise, i * 100);
    assert.equal(idle.shouldFeedRecognizer, false);
  }

  const spoken = vad.analyzeFloatChunk(dcSpeech, 1700);
  assert.equal(spoken.shouldFeedRecognizer, true);
  assert.equal(spoken.isSpeechActive, true);
});

test('PreVadGate attenuates 55Hz low-frequency rumble and prevents recalibrateFloor poisoning by speech spikes', () => {
  const vad = new PreVadGate();
  // Establish quiet ambient baseline
  const ambient = createSineWave(300, 16000, 1600, 35 / 32768);
  vad.analyzeFloatChunk(ambient, 100);

  // 55 Hz low-frequency fan/desk rumble should be attenuated well below speech RMS by 95Hz HPF
  const rumble55Hz = createSineWave(55, 16000, 1600, 140 / 32768);
  const rumbleStep = vad.analyzeFloatChunk(rumble55Hz, 200);
  assert.equal(rumbleStep.shouldFeedRecognizer, false);
  assert.ok(rumbleStep.rms < 90 / 32768);

  // Calling recalibrateFloor with a huge transient speech RMS must NOT poison the floor above quiet soft speech
  vad.recalibrateFloor(0.5);
  const softSpeech = createSineWave(360, 16000, 1600, 180 / 32768);
  const afterRecalibrate = vad.analyzeFloatChunk(softSpeech, 400);
  assert.equal(afterRecalibrate.shouldFeedRecognizer, true);
  assert.equal(afterRecalibrate.isSpeechActive, true);
});
