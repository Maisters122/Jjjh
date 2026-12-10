import test from 'node:test';
import assert from 'node:assert/strict';
import {
  DeviceAction,
  VoiceProtectionMode,
  WandPointerMode,
} from '../model/gestureModels';
import {
  resolveWebVoiceLaunchTarget,
  VoiceCommandParser,
  VoiceGrammarBuilder,
  VoiceJsonDecoder,
  VoiceTextNormalizer,
} from './voiceCommandParser';

test('VoiceTextNormalizer strips diacritics, punctuation, and extra spaces', () => {
  assert.equal(VoiceTextNormalizer.normalize('¡Oye Quiero, abre Guía!'), 'oye quiero abre guia');
  assert.equal(VoiceTextNormalizer.normalize('  Ir   atrás... '), 'ir atras');
  assert.equal(VoiceTextNormalizer.normalize('   '), '');
});

test('VoiceGrammarBuilder includes wake-worded commands, launch phrases, and [unk]', () => {
  const phrases = VoiceGrammarBuilder.buildGrammarPhrases(['youtube', 'Controles']);
  assert.ok(phrases.includes('ir atras'));
  assert.ok(phrases.includes('quiero ir atras'));
  assert.ok(phrases.includes('oye quiero pausar video'));
  assert.ok(phrases.includes('abre youtube'));
  assert.ok(phrases.includes('quiero abre controles'));
  assert.ok(phrases.includes('[unk]'));

  const parsedJson = JSON.parse(VoiceGrammarBuilder.buildGrammarJson(['youtube'])) as string[];
  assert.ok(Array.isArray(parsedJson) && parsedJson.length > 10);
});

test('VoiceJsonDecoder decodes string JSON and Vosk object payloads defensively', () => {
  const fromStr = VoiceJsonDecoder.decodeResult(
    JSON.stringify({
      text: 'quiero ir atrás',
      result: [
        { word: 'quiero', conf: 0.94, start: 0.1, end: 0.4 },
        { word: 'ir', conf: 0.88, start: 0.4, end: 0.6 },
        { word: 'atrás', conf: 0.91, start: 0.6, end: 0.9 },
      ],
    }),
  );
  assert.equal(fromStr.text, 'quiero ir atrás');
  assert.equal(fromStr.words.length, 3);
  assert.equal(fromStr.words[0].confidence, 0.94);

  const fromObj = VoiceJsonDecoder.decodeResult({
    text: 'bajar pagina',
    result: [{ word: 'bajar', conf: 0.85 }],
  });
  assert.equal(fromObj.text, 'bajar pagina');
  assert.equal(fromObj.words[0].confidence, 0.85);

  assert.deepEqual(VoiceJsonDecoder.decodeResult('{broken'), { text: '', words: [] });
  assert.deepEqual(VoiceJsonDecoder.decodeResult(null), { text: '', words: [] });
});

test('VoiceCommandParser enforces ADAPTIVE_SPEAKER_GUARD, ALWAYS_WAKE_WORD, DIRECT, and monologue rejection', () => {
  const highWords = [
    { word: 'ir', confidence: 0.92, startSec: 0, endSec: 0.2 },
    { word: 'atras', confidence: 0.9, startSec: 0.2, endSec: 0.5 },
  ];

  // Speaker playing without headphones -> rejects direct command
  const blockedSpeaker = VoiceCommandParser.evaluate({
    payload: { text: 'ir atrás', words: highWords },
    protectionMode: VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
    isSpeakerMediaPlaying: true,
    hasHeadphones: false,
    continuousSpeechMs: 600,
  });
  assert.equal(blockedSpeaker.status, 'rejected');

  // With headphones connected -> allows direct command even while media plays
  const allowedHeadphones = VoiceCommandParser.evaluate({
    payload: { text: 'ir atrás', words: highWords },
    protectionMode: VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
    isSpeakerMediaPlaying: true,
    hasHeadphones: true,
    continuousSpeechMs: 600,
  });
  assert.equal(allowedHeadphones.status, 'accepted');
  if (allowedHeadphones.status === 'accepted') {
    assert.deepEqual(allowedHeadphones.intent.target, {
      kind: 'system_action',
      action: DeviceAction.GLOBAL_BACK,
    });
  }

  // Wake word bypasses speaker guard safely
  const wakeAccepted = VoiceCommandParser.evaluate({
    payload: {
      text: 'quiero pausar vídeo',
      words: [
        { word: 'quiero', confidence: 0.95, startSec: 0, endSec: 0.3 },
        { word: 'pausar', confidence: 0.9, startSec: 0.3, endSec: 0.6 },
        { word: 'vídeo', confidence: 0.88, startSec: 0.6, endSec: 0.9 },
      ],
    },
    protectionMode: VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
    isSpeakerMediaPlaying: true,
    hasHeadphones: false,
    continuousSpeechMs: 1100,
  });
  assert.equal(wakeAccepted.status, 'accepted');
  if (wakeAccepted.status === 'accepted') {
    assert.equal(wakeAccepted.intent.usedWakeWord, true);
    assert.deepEqual(wakeAccepted.intent.target, {
      kind: 'system_action',
      action: DeviceAction.MEDIA_PLAY_PAUSE,
    });
  }

  // ALWAYS_WAKE_WORD rejects without wake word even in silence
  const alwaysWakeRejected = VoiceCommandParser.evaluate({
    payload: { text: 'ir atrás', words: highWords },
    protectionMode: VoiceProtectionMode.ALWAYS_WAKE_WORD,
    isSpeakerMediaPlaying: false,
    hasHeadphones: true,
    continuousSpeechMs: 500,
  });
  assert.equal(alwaysWakeRejected.status, 'rejected');

  // DIRECT allows direct commands even during speaker playback
  const directAccepted = VoiceCommandParser.evaluate({
    payload: { text: 'bajar página', words: highWords },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: true,
    hasHeadphones: false,
    continuousSpeechMs: 600,
  });
  assert.equal(directAccepted.status, 'accepted');

  // Long monologue (>2.8s) without wake word rejected
  const monologueRejected = VoiceCommandParser.evaluate({
    payload: { text: 'ir atrás', words: highWords },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 3400,
  });
  assert.equal(monologueRejected.status, 'rejected');

  // Low word confidence rejected
  const lowConfRejected = VoiceCommandParser.evaluate({
    payload: {
      text: 'ir atrás',
      words: [
        { word: 'ir', confidence: 0.95, startSec: 0, endSec: 0.2 },
        { word: 'atras', confidence: 0.32, startSec: 0.2, endSec: 0.5 },
      ],
    },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 500,
  });
  assert.equal(lowConfRejected.status, 'rejected');
});

test('VoiceCommandParser maps panel opens, wand modes, and external app queries accurately', () => {
  const openGuide = VoiceCommandParser.evaluate({
    payload: { text: 'oye quiero abre guía', words: [] },
    protectionMode: VoiceProtectionMode.ALWAYS_WAKE_WORD,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 800,
  });
  assert.equal(openGuide.status, 'accepted');
  if (openGuide.status === 'accepted') {
    assert.deepEqual(openGuide.intent.target, { kind: 'navigate_tab', tab: 'guide' });
  }

  const wandMode = VoiceCommandParser.evaluate({
    payload: { text: 'solo puntero', words: [] },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 500,
  });
  assert.equal(wandMode.status, 'accepted');
  if (wandMode.status === 'accepted') {
    assert.deepEqual(wandMode.intent.target, {
      kind: 'set_wand_mode',
      mode: WandPointerMode.ALWAYS_ON,
    });
  }

  const youtube = resolveWebVoiceLaunchTarget('YouTube');
  assert.equal(youtube?.id, 'app_youtube');
  assert.equal(youtube?.kind, 'web_app');

  const phonetics = [
    ['la camara', 'panel_camera'],
    ['el whatsapp', 'app_whatsapp'],
    ['guasap', 'app_whatsapp'],
    ['yo tuve', 'app_youtube'],
    ['espotifai', 'app_spotify'],
    ['telegra', 'app_telegram'],
    ['tictoc', 'app_tiktok'],
    ['crom', 'app_google'],
    ['equis', 'app_twitter'],
  ] as const;
  for (const [q, expectedId] of phonetics) {
    assert.equal(resolveWebVoiceLaunchTarget(q)?.id, expectedId, `Expected ${q} -> ${expectedId}`);
  }
});

test('VoiceCommandParser tolerates ambient [unk] around commands, handles natural back/article phrases, and detects prefix-only segments', () => {
  // Ambient [unk] breath before/after "atrás" must still trigger GLOBAL_BACK
  const noisyBack = VoiceCommandParser.evaluate({
    payload: {
      text: '[unk] para atrás [unk]',
      words: [
        { word: '[unk]', confidence: 0.1, startSec: 0, endSec: 0.1 },
        { word: 'para', confidence: 0.72, startSec: 0.1, endSec: 0.3 },
        { word: 'atrás', confidence: 0.65, startSec: 0.3, endSec: 0.6 },
      ],
    },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 650,
  });
  assert.equal(noisyBack.status, 'accepted');
  if (noisyBack.status === 'accepted') {
    assert.deepEqual(noisyBack.intent.target, {
      kind: 'system_action',
      action: DeviceAction.GLOBAL_BACK,
    });
  }

  // "abre [unk]" must STILL be rejected so random noise isn't treated as an app name
  const bareUnkApp = VoiceCommandParser.evaluate({
    payload: { text: 'abre [unk]', words: [] },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 500,
  });
  assert.equal(bareUnkApp.status, 'rejected');

  // Natural phrases: "a tras", "retroceder", "abre el whatsapp", "abre la cámara"
  for (const phrase of ['a tras', 've atras', 'retroceder', 'por favor ir atras']) {
    const res = VoiceCommandParser.evaluate({
      payload: { text: phrase, words: [] },
      protectionMode: VoiceProtectionMode.DIRECT,
      isSpeakerMediaPlaying: false,
      hasHeadphones: false,
      continuousSpeechMs: 500,
    });
    assert.equal(res.status, 'accepted', `Expected "${phrase}" to be accepted`);
    if (res.status === 'accepted') {
      assert.deepEqual(res.intent.target, { kind: 'system_action', action: DeviceAction.GLOBAL_BACK });
    }
  }

  const openWa = VoiceCommandParser.evaluate({
    payload: { text: 'abre el guasap', words: [] },
    protectionMode: VoiceProtectionMode.DIRECT,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 700,
  });
  assert.equal(openWa.status, 'accepted');
  if (openWa.status === 'accepted') {
    assert.deepEqual(openWa.intent.target, { kind: 'launch_app_query', appQuery: 'guasap' });
    assert.equal(openWa.intent.displayLabel, 'Abrir WhatsApp');
  }

  const openAppOf = VoiceCommandParser.evaluate({
    payload: { text: 'quiero abrir aplicacion de youtube', words: [] },
    protectionMode: VoiceProtectionMode.ALWAYS_WAKE_WORD,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 800,
  });
  assert.equal(openAppOf.status, 'accepted');
  if (openAppOf.status === 'accepted') {
    assert.equal(openAppOf.intent.usedWakeWord, true);
    assert.deepEqual(openAppOf.intent.target, { kind: 'launch_app_query', appQuery: 'youtube' });
    assert.equal(openAppOf.intent.displayLabel, 'Abrir YouTube');
  }

  assert.equal(VoiceCommandParser.isPrefixOnly('quiero'), true);
  assert.equal(VoiceCommandParser.isPrefixOnly('quiero que'), true);
  assert.equal(VoiceCommandParser.isPrefixOnly('oye quiero'), true);
  assert.equal(VoiceCommandParser.isPrefixOnly('abre'), true);
  assert.equal(VoiceCommandParser.isPrefixOnly('quiero abre'), true);
  assert.equal(VoiceCommandParser.isPrefixOnly('quiero', false), false);
  assert.equal(VoiceCommandParser.isPrefixOnly('abre', false), false);
  assert.equal(VoiceCommandParser.isPrefixOnly('no quiero'), false);
  assert.equal(VoiceCommandParser.isPrefixOnly('quiero atras'), false);
});

test('VoiceCommandParser accepts filler tokens and expanded Spanish phrasing variants', () => {
  const backWithFiller = VoiceCommandParser.evaluate({
    payload: {
      text: 'y atrás',
      words: [
        { word: 'y', confidence: 0.30, startSec: 0, endSec: 0.1 },
        { word: 'atrás', confidence: 0.68, startSec: 0.1, endSec: 0.4 },
      ],
    },
    protectionMode: VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 450,
  });
  assert.equal(backWithFiller.status, 'accepted');
  if (backWithFiller.status === 'accepted') {
    assert.deepEqual(backWithFiller.intent.target, {
      kind: 'system_action',
      action: DeviceAction.GLOBAL_BACK,
    });
  }

  for (const [phrase, action] of [
    ['bajar la pagina', DeviceAction.TOUCH_SCROLL_DOWN],
    ['ver apps abiertas', DeviceAction.GLOBAL_RECENTS],
    ['subir el volumen', DeviceAction.VOLUME_UP],
    ['abre las notificaciones', DeviceAction.GLOBAL_NOTIFICATIONS],
    ['quiero que vayas atrás', DeviceAction.GLOBAL_BACK],
    ['yo quiero hacer una captura', DeviceAction.GLOBAL_SCREENSHOT],
    ['porfa baja la pagina vale', DeviceAction.TOUCH_SCROLL_DOWN],
  ] as const) {
    const res = VoiceCommandParser.evaluate({
      payload: { text: phrase, words: [] },
      protectionMode: VoiceProtectionMode.DIRECT,
      isSpeakerMediaPlaying: false,
      hasHeadphones: false,
      continuousSpeechMs: 600,
    });
    assert.equal(res.status, 'accepted', `Expected "${phrase}" to be accepted`);
    if (res.status === 'accepted') {
      assert.deepEqual(res.intent.target, { kind: 'system_action', action });
    }
  }
});

test('VoiceCommandParser rejects negations and tolerates one soft word inside 3+ word noisy commands', () => {
  for (const negated of ['no quiero ir atras', 'ni quiero abrir youtube', 'tampoco quiero bajar']) {
    const res = VoiceCommandParser.evaluate({
      payload: { text: negated, words: [] },
      protectionMode: VoiceProtectionMode.ALWAYS_WAKE_WORD,
      isSpeakerMediaPlaying: false,
      hasHeadphones: false,
      continuousSpeechMs: 600,
    });
    assert.equal(res.status, 'rejected', `Expected negated "${negated}" to be rejected`);
  }

  // 3+ words with high average (>= 0.60) and one weak token (0.26) in quiet ambient noise -> accepted
  const multiWordNoise = VoiceCommandParser.evaluate({
    payload: {
      text: 'quiero abrir youtube',
      words: [
        { word: 'quiero', confidence: 0.88, startSec: 0, endSec: 0.2 },
        { word: 'abrir', confidence: 0.26, startSec: 0.2, endSec: 0.4 },
        { word: 'youtube', confidence: 0.84, startSec: 0.4, endSec: 0.8 },
      ],
    },
    protectionMode: VoiceProtectionMode.ALWAYS_WAKE_WORD,
    isSpeakerMediaPlaying: false,
    hasHeadphones: false,
    continuousSpeechMs: 900,
  });
  assert.equal(multiWordNoise.status, 'accepted');
  if (multiWordNoise.status === 'accepted') {
    assert.deepEqual(multiWordNoise.intent.target, {
      kind: 'launch_app_query',
      appQuery: 'youtube',
    });
  }
});
