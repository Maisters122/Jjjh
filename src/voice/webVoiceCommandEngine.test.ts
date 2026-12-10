import test from 'node:test';
import assert from 'node:assert/strict';
import { VoiceProtectionMode, DeviceAction, GestureType } from '../model/gestureModels';
import {
  cleanupWebActionExecutor,
  executeBrowserAndBridgeEffects,
  getLastWebAudioFeedbackMs,
} from '../control/webActionExecutor';
import { WebVoiceCommandEngine, type WebVoiceTelemetrySnapshot } from './webVoiceCommandEngine';

test('WebVoiceCommandEngine ignores superseded start() failure without overwriting stop() state or leaking tracks', async () => {
  const prevWindow = globalThis.window;
  const prevNavDesc = Object.getOwnPropertyDescriptor(globalThis, 'navigator');

  let stopTrackCalls = 0;
  let triggerGetUserMediaReject!: (err: unknown) => void;
  const g = globalThis as unknown as Record<string, unknown>;

  try {
    g.window = {
      indexedDB: undefined,
      AudioContext: undefined,
    };
    Object.defineProperty(globalThis, 'navigator', {
      configurable: true,
      writable: true,
      value: {
        mediaDevices: {
          getUserMedia: () =>
            new Promise<MediaStream>((resolve, reject) => {
              triggerGetUserMediaReject = reject;
              void resolve;
            }),
        },
      },
    });

    const telemetryHistory: WebVoiceTelemetrySnapshot[] = [];
    const engine = new WebVoiceCommandEngine({
      onCommandAccepted: () => {},
      onTelemetryChanged: (snap) => telemetryHistory.push(snap),
    });

    // Simulate pre-loaded model so start() jumps directly to getUserMedia
    (engine as unknown as {
      model: {
        KaldiRecognizer: new () => {
          setWords: () => void;
          on: () => void;
          remove: () => void;
        };
        terminate: () => void;
      };
      loadedArchiveSize: number;
    }).model = {
      KaldiRecognizer: class {
        setWords() {}
        on() {}
        remove() {}
      },
      terminate: () => {},
    };
    (engine as unknown as { loadedArchiveSize: number }).loadedArchiveSize = 4;

    const firstStartPromise = engine.start(new Uint8Array([1, 2, 3, 4]));
    await new Promise((r) => setTimeout(r, 10));

    // Caller stops engine before getUserMedia settles
    engine.stop();
    const countAfterStop = telemetryHistory.length;

    // Now the stale getUserMedia attempt rejects -> must NOT emit stale error telemetry or call stop() again
    triggerGetUserMediaReject(new Error('Hardware unavailable'));
    const ok = await firstStartPromise;

    assert.equal(ok, false);
    assert.equal(telemetryHistory.length, countAfterStop);
    assert.equal(engine.isRunning(), false);

    // Verify stale resolved MediaStream stops tracks cleanly if start() was stopped mid-flight
    let resolveLateStream!: (s: MediaStream) => void;
    Object.defineProperty(globalThis, 'navigator', {
      configurable: true,
      writable: true,
      value: {
        mediaDevices: {
          getUserMedia: () =>
            new Promise<MediaStream>((resolve) => {
              resolveLateStream = resolve;
            }),
        },
      },
    });

    const secondStartPromise = engine.start(new Uint8Array([1, 2, 3, 4]));
    await new Promise((r) => setTimeout(r, 10));
    engine.stop();

    resolveLateStream({
      getTracks: () => [{ stop: () => { stopTrackCalls += 1; } }],
    } as unknown as MediaStream);
    const ok2 = await secondStartPromise;

    assert.equal(ok2, false);
    assert.equal(stopTrackCalls, 1);
    engine.destroy();
  } finally {
    g.window = prevWindow;
    if (prevNavDesc) {
      Object.defineProperty(globalThis, 'navigator', prevNavDesc);
    } else {
      delete (globalThis as unknown as Record<string, unknown>).navigator;
    }
  }
});

test('WebVoiceCommandEngine uses unconstrained small LM, feeds pre-roll at VAD onset, stitches split prefixes, and emits guard hint', async () => {
  const accepted: string[] = [];
  const hints: string[] = [];
  const fedSampleCounts: number[] = [];
  let retrieveFinalCalls = 0;

  const engine = new WebVoiceCommandEngine({
    onCommandAccepted: (intent) => {
      accepted.push(`${intent.displayLabel}|${intent.rawText}`);
    },
    onTelemetryChanged: (snap) => {
      if (snap.lastCommandLabel) {
        hints.push(snap.lastCommandLabel);
      }
    },
  });

  const internal = engine as unknown as {
    running: boolean;
    recognizer: {
      acceptWaveformFloat: (data: Float32Array, sr: number) => void;
      retrieveFinalResult: () => void;
      remove: () => void;
    };
    processAudioSamples: (raw: Float32Array, sr: number) => void;
    handleDecodedVoskResult: (raw: { text?: unknown; result?: unknown }) => void;
  };
  internal.running = true;
  internal.recognizer = {
    acceptWaveformFloat: (data) => {
      fedSampleCounts.push(data.length);
    },
    retrieveFinalResult: () => {
      retrieveFinalCalls += 1;
    },
    remove: () => {},
  };

  // 1. Two quiet pre-roll chunks followed by speech chunk must feed pre-roll frames BEFORE current chunk
  const quiet = new Float32Array(1600);
  const speech = new Float32Array(1600);
  for (let i = 0; i < speech.length; i++) {
    speech[i] = 0.08 * Math.sin((2 * Math.PI * 300 * i) / 16000);
  }
  internal.processAudioSamples(quiet, 16000);
  internal.processAudioSamples(quiet, 16000);
  assert.equal(fedSampleCounts.length, 0);
  internal.processAudioSamples(speech, 16000);
  // 2 buffered pre-roll frames + 1 speech frame = 3 frames fed to Kaldi on onset
  assert.equal(fedSampleCounts.length, 3);
  assert.equal(retrieveFinalCalls, 0);

  // 2. Split prefix segments ("quiero" then "ir atrás") stitch together cleanly under ALWAYS_WAKE_WORD
  engine.setProtectionMode(VoiceProtectionMode.ALWAYS_WAKE_WORD);
  internal.handleDecodedVoskResult({ text: 'quiero', result: [] });
  assert.equal(accepted.length, 0);
  internal.handleDecodedVoskResult({ text: 'ir atrás', result: [] });
  assert.equal(accepted.length, 1);
  assert.ok(accepted[0].startsWith('Voz: Ir atrás|'));

  // 3. Direct command blocked by ALWAYS_WAKE_WORD emits visible guard hint in telemetry
  internal.handleDecodedVoskResult({ text: 'ir atrás', result: [] });
  assert.ok(hints.some((h) => h.includes('quiero')));

  // 4. Unrecognized speech in quiet ADAPTIVE_SPEAKER_GUARD emits concise feedback hint
  engine.setProtectionMode(VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD);
  (internal as unknown as { continuousSpeechMs: number }).continuousSpeechMs = 450;
  internal.handleDecodedVoskResult({ text: 'hola prueba', result: [] });
  assert.ok(hints.some((h) => h.includes('Sin comando: «hola prueba»')));

  // 5. Mid-speech VAD is NEVER cut off by silent actions or recent audio/haptic feedback
  const prevFeedbackCalls = fedSampleCounts.length;
  executeBrowserAndBridgeEffects({
    action: DeviceAction.TOUCH_SWIPE_LEFT,
    gesture: GestureType.SWIPE_RIGHT,
    hapticFeedback: false,
    skipFeedbackSound: true,
  });
  assert.equal(getLastWebAudioFeedbackMs(), 0);
  internal.processAudioSamples(speech, 16000);
  assert.equal(fedSampleCounts.length, prevFeedbackCalls + 1);

  cleanupWebActionExecutor();
  engine.destroy();
});
