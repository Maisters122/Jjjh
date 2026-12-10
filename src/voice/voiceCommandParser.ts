import {
  DeviceAction,
  VoiceProtectionMode,
  WandPointerMode,
} from '../model/gestureModels';

export type VoiceTabId = 'camera' | 'controls' | 'guide' | 'auth';

export type VoiceActionTarget =
  | { kind: 'system_action'; action: DeviceAction }
  | { kind: 'set_wand_mode'; mode: WandPointerMode }
  | { kind: 'navigate_tab'; tab: VoiceTabId }
  | { kind: 'launch_app_query'; appQuery: string };

export interface VoiceWordToken {
  word: string;
  confidence: number;
  startSec: number;
  endSec: number;
}

export interface VoiceRecognitionPayload {
  text: string;
  words: VoiceWordToken[];
}

export interface VoiceCommandIntent {
  target: VoiceActionTarget;
  displayLabel: string;
  confidence: number;
  usedWakeWord: boolean;
  rawText: string;
}

export type VoiceParseDecision =
  | { status: 'accepted'; intent: VoiceCommandIntent }
  | { status: 'rejected'; reason: string };

export interface WebVoiceAppEntry {
  id: string;
  spokenAliases: readonly string[];
  displayLabel: string;
  kind: 'panel' | 'web_app';
  tab?: VoiceTabId;
  url?: string;
  androidPackages?: readonly string[];
}

export const WEB_VOICE_APP_CATALOG: readonly WebVoiceAppEntry[] = [
  {
    id: 'panel_camera',
    spokenAliases: ['camara', 'visor'],
    displayLabel: 'Cámara',
    kind: 'panel',
    tab: 'camera',
  },
  {
    id: 'panel_controls',
    spokenAliases: ['controles', 'control', 'ajustes', 'configuracion', 'opciones'],
    displayLabel: 'Controles',
    kind: 'panel',
    tab: 'controls',
  },
  {
    id: 'panel_guide',
    spokenAliases: ['guia', 'ayuda', 'comandos'],
    displayLabel: 'Guía',
    kind: 'panel',
    tab: 'guide',
  },
  {
    id: 'panel_auth',
    spokenAliases: ['autorizacion', 'permisos', 'accesibilidad'],
    displayLabel: 'Autorización',
    kind: 'panel',
    tab: 'auth',
  },
  {
    id: 'app_youtube',
    spokenAliases: ['youtube', 'yutub', 'yu tub', 'yo tuve', 'yutu', 'youtobe', 'lliutub'],
    displayLabel: 'YouTube',
    kind: 'web_app',
    url: 'https://www.youtube.com',
    androidPackages: ['com.google.android.youtube'],
  },
  {
    id: 'app_spotify',
    spokenAliases: ['spotify', 'espotifai', 'spotifai', 'espotify', 'spoty', 'musica'],
    displayLabel: 'Spotify',
    kind: 'web_app',
    url: 'https://open.spotify.com',
    androidPackages: ['com.spotify.music'],
  },
  {
    id: 'app_whatsapp',
    spokenAliases: ['whatsapp', 'wasap', 'guasap', 'guatsap', 'watsap', 'guasa', 'wasa', 'whats app'],
    displayLabel: 'WhatsApp',
    kind: 'web_app',
    url: 'https://web.whatsapp.com',
    androidPackages: ['com.whatsapp'],
  },
  {
    id: 'app_telegram',
    spokenAliases: ['telegram', 'telegran', 'telegra'],
    displayLabel: 'Telegram',
    kind: 'web_app',
    url: 'https://web.telegram.org',
    androidPackages: ['org.telegram.messenger'],
  },
  {
    id: 'app_instagram',
    spokenAliases: ['instagram', 'insta', 'instagran'],
    displayLabel: 'Instagram',
    kind: 'web_app',
    url: 'https://www.instagram.com',
    androidPackages: ['com.instagram.android'],
  },
  {
    id: 'app_tiktok',
    spokenAliases: ['tiktok', 'tik tok', 'tictoc', 'tito'],
    displayLabel: 'TikTok',
    kind: 'web_app',
    url: 'https://www.tiktok.com',
    androidPackages: ['com.zhiliaoapp.musically'],
  },
  {
    id: 'app_facebook',
    spokenAliases: ['facebook', 'feisbuk', 'feisbu', 'feis'],
    displayLabel: 'Facebook',
    kind: 'web_app',
    url: 'https://www.facebook.com',
    androidPackages: ['com.facebook.katana'],
  },
  {
    id: 'app_twitter',
    spokenAliases: ['x', 'equis', 'twitter', 'tuiter'],
    displayLabel: 'X / Twitter',
    kind: 'web_app',
    url: 'https://x.com',
    androidPackages: ['com.twitter.android'],
  },
  {
    id: 'app_netflix',
    spokenAliases: ['netflix', 'neflis', 'netflis'],
    displayLabel: 'Netflix',
    kind: 'web_app',
    url: 'https://www.netflix.com',
    androidPackages: ['com.netflix.mediaclient'],
  },
  {
    id: 'app_twitch',
    spokenAliases: ['twitch', 'tuich'],
    displayLabel: 'Twitch',
    kind: 'web_app',
    url: 'https://www.twitch.tv',
    androidPackages: ['tv.twitch.android.app'],
  },
  {
    id: 'app_discord',
    spokenAliases: ['discord', 'discor'],
    displayLabel: 'Discord',
    kind: 'web_app',
    url: 'https://discord.com/app',
    androidPackages: ['com.discord'],
  },
  {
    id: 'app_maps',
    spokenAliases: ['mapas', 'google maps', 'maps'],
    displayLabel: 'Google Maps',
    kind: 'web_app',
    url: 'https://maps.google.com',
    androidPackages: ['com.google.android.apps.maps'],
  },
  {
    id: 'app_gmail',
    spokenAliases: ['gmail', 'geimeil', 'gemail', 'yimeil', 'correo'],
    displayLabel: 'Gmail',
    kind: 'web_app',
    url: 'https://mail.google.com',
    androidPackages: ['com.google.android.gm'],
  },
  {
    id: 'app_google',
    spokenAliases: ['google', 'gugle', 'gugel', 'navegador', 'chrome', 'crom', 'crome', 'google chrome'],
    displayLabel: 'Google',
    kind: 'web_app',
    url: 'https://www.google.com',
    androidPackages: ['com.android.chrome'],
  },
];

export const VoiceTextNormalizer = {
  normalize(raw: string): string {
    if (!raw || !raw.trim()) return '';
    return raw
      .toLowerCase()
      .normalize('NFD')
      .replace(/[\u0300-\u036f]+/g, '')
      .replace(/[^a-z0-9 ]+/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  },
};

const WAKE_PREFIXES_FOR_GRAMMAR = ['', 'quiero ', 'oye quiero '] as const;

const BASE_COMMAND_PHRASES: readonly string[] = [
  'atras',
  'ir atras',
  'volver',
  'volver atras',
  'regresar',
  'inicio',
  'menu principal',
  'ir al inicio',
  'pantalla principal',
  'recientes',
  'apps abiertas',
  'aplicaciones abiertas',
  'apps recientes',
  'notificaciones',
  'ver notificaciones',
  'bajar notificaciones',
  'panel rapido',
  'ajustes rapidos',
  'accesos rapidos',
  'bajar',
  'bajar pagina',
  'siguiente video',
  'subir',
  'subir pagina',
  'video anterior',
  'pasar pagina',
  'deslizar derecha',
  'deslizar izquierda',
  'tocar centro',
  'hacer clic',
  'captura',
  'captura de pantalla',
  'hacer captura',
  'bloquear pantalla',
  'pausar video',
  'reanudar video',
  'reproducir',
  'siguiente cancion',
  'cancion anterior',
  'subir volumen',
  'bajar volumen',
  'silenciar',
  'quitar silencio',
  'pausar camara',
  'pausar detector',
  'reanudar camara',
  'reanudar detector',
  'modo automatico',
  'activar varita',
  'solo puntero',
  'modo puntero',
  'solo gestos',
  'desactivar varita',
];

export const VoiceGrammarBuilder = {
  getDefaultAppSpokenNames(): string[] {
    const names = new Set<string>();
    for (const entry of WEB_VOICE_APP_CATALOG) {
      for (const alias of entry.spokenAliases) {
        const normalized = VoiceTextNormalizer.normalize(alias);
        if (normalized.length >= 2) {
          names.add(normalized);
        }
      }
    }
    return Array.from(names);
  },

  buildGrammarPhrases(
    appSpokenNames: readonly string[] = VoiceGrammarBuilder.getDefaultAppSpokenNames(),
  ): string[] {
    const phrases = new Set<string>();
    for (const cmd of BASE_COMMAND_PHRASES) {
      for (const prefix of WAKE_PREFIXES_FOR_GRAMMAR) {
        phrases.add(`${prefix}${cmd}`.trim());
      }
    }
    const launchVerbs = ['abre', 'abrir', 'inicia', 'iniciar', 'pon', 'lanza', 'ejecuta'] as const;
    for (const rawApp of appSpokenNames) {
      const cleanApp = VoiceTextNormalizer.normalize(rawApp);
      if (cleanApp.length < 2) continue;
      for (const verb of launchVerbs) {
        phrases.add(`${verb} ${cleanApp}`);
        phrases.add(`quiero ${verb} ${cleanApp}`);
      }
    }
    phrases.add('[unk]');
    return Array.from(phrases);
  },

  buildGrammarJson(
    appSpokenNames: readonly string[] = VoiceGrammarBuilder.getDefaultAppSpokenNames(),
  ): string {
    return JSON.stringify(VoiceGrammarBuilder.buildGrammarPhrases(appSpokenNames));
  },
};

export interface VoskRawWordItem {
  word?: unknown;
  conf?: unknown;
  start?: unknown;
  end?: unknown;
}

export interface VoskRawResultObject {
  text?: unknown;
  result?: unknown;
}

export const VoiceJsonDecoder = {
  decodeResult(input: string | VoskRawResultObject | null | undefined): VoiceRecognitionPayload {
    if (!input) return { text: '', words: [] };
    let parsed: VoskRawResultObject | null = null;
    if (typeof input === 'string') {
      if (!input.trim()) return { text: '', words: [] };
      try {
        parsed = JSON.parse(input) as VoskRawResultObject;
      } catch {
        return { text: '', words: [] };
      }
    } else if (typeof input === 'object') {
      parsed = input;
    }

    if (!parsed) return { text: '', words: [] };
    const text = typeof parsed.text === 'string' ? parsed.text.trim() : '';
    const words: VoiceWordToken[] = [];
    if (Array.isArray(parsed.result)) {
      for (const item of parsed.result) {
        if (!item || typeof item !== 'object') continue;
        const wObj = item as VoskRawWordItem;
        const word = typeof wObj.word === 'string' ? wObj.word : '';
        const confidence =
          typeof wObj.conf === 'number' && Number.isFinite(wObj.conf) ? wObj.conf : 1;
        const startSec =
          typeof wObj.start === 'number' && Number.isFinite(wObj.start) ? wObj.start : 0;
        const endSec =
          typeof wObj.end === 'number' && Number.isFinite(wObj.end) ? wObj.end : 0;
        words.push({ word, confidence, startSec, endSec });
      }
    }
    return { text, words };
  },
};

const BASE_MIN_MEAN_CONF = 0.47;
const BASE_MIN_WORD_CONF = 0.33;
const NOISE_MULTIWORD_MIN_WORD_CONF = 0.24;
const NOISE_MULTIWORD_MIN_MEAN_CONF = 0.60;
const SPEAKER_GUARD_MIN_MEAN_CONF = 0.54;
const SPEAKER_GUARD_MIN_WORD_CONF = 0.40;
const MAX_DIRECT_CONTINUOUS_SPEECH_MS = 2_800;

const WAKE_WORDS = ['oye quiero ', 'hola quiero ', 'ok quiero ', 'quiero '] as const;
const BARE_WAKE_WORDS = new Set(['quiero', 'oye quiero', 'hola quiero', 'ok quiero']);
const NEGATED_WAKE_PREFIXES = ['no quiero', 'ni quiero', 'tampoco quiero'] as const;
const LEADING_NOISE_FILLERS = [
  'por favor ',
  'porfa ',
  'y ',
  'ey ',
  'eh ',
  'oye ',
  'yo ',
  'pues ',
  'bueno ',
  'a ver ',
  'vale ',
  'mira ',
  'ahora ',
] as const;
const TRAILING_NOISE_FILLERS = [
  ' por favor',
  ' porfa',
  ' gracias',
  ' ya',
  ' ahora',
  ' vale',
] as const;
const OPEN_PREFIXES = [
  'abre ',
  'abreme ',
  'abras ',
  'habre ',
  'abrir ',
  'abrirme ',
  'quiero abrir ',
  'puedes abrir ',
  'inicia ',
  'iniciar ',
  'inicies ',
  'arranca ',
  'arrancar ',
  'ejecuta ',
  'ejecutar ',
  'ponme ',
  'pon ',
  'poner ',
  'ponerme ',
  'pongas ',
  'lanza ',
  'lanzar ',
  'lances ',
  'entra en ',
  'entra a ',
  'entres en ',
  'entres a ',
  'ir a ',
  'ir al ',
  've a ',
  've al ',
  'vete a ',
  'ver ',
  'usar ',
] as const;
const LEADING_ARTICLES = [
  'la app de ',
  'la aplicacion de ',
  'app de ',
  'aplicacion de ',
  'la aplicacion ',
  'la app ',
  'aplicacion ',
  'app ',
  'por favor ',
  'el ',
  'la ',
  'los ',
  'las ',
  'un ',
  'una ',
  'mi ',
  'mis ',
  'del ',
  'de ',
  'al ',
  'a ',
] as const;
const FILLER_CONF_TOKENS = new Set([
  'el',
  'la',
  'los',
  'las',
  'un',
  'una',
  'de',
  'del',
  'a',
  'al',
  'en',
  'mi',
  'para',
  'hacia',
  'por',
  'favor',
  'porfa',
  'y',
  'o',
  'e',
  'me',
  'te',
  'se',
  'lo',
  'le',
  'que',
  'yo',
  'eh',
  'ey',
  'pues',
  'bueno',
]);

function stripNoiseTokens(rawText: string): string {
  if (!rawText) return '';
  const withoutMarkers = rawText.replace(/\[unk\]|<unk>/gi, ' ');
  return VoiceTextNormalizer.normalize(withoutMarkers);
}

function stripLeadingFillers(input: string): string {
  let current = input.trim();
  let changed = true;
  while (changed && current.length > 0) {
    changed = false;
    for (const prefix of LEADING_NOISE_FILLERS) {
      if (current.startsWith(prefix)) {
        const rest = current.slice(prefix.length).trim();
        if (rest.length > 0) {
          current = rest;
          changed = true;
          break;
        }
      }
    }
  }
  return current;
}

function stripTrailingFillers(input: string): string {
  let current = input.trim();
  let changed = true;
  while (changed && current.length > 0) {
    changed = false;
    for (const suffix of TRAILING_NOISE_FILLERS) {
      if (current.endsWith(suffix)) {
        const rest = current.slice(0, current.length - suffix.length).trim();
        if (rest.length > 0) {
          current = rest;
          changed = true;
          break;
        }
      }
    }
  }
  return current;
}

function stripLeadingArticles(query: string): string {
  let current = query.trim();
  let changed = true;
  while (changed && current.length > 0) {
    changed = false;
    for (const prefix of LEADING_ARTICLES) {
      if (current.startsWith(prefix)) {
        const rest = current.slice(prefix.length).trim();
        if (rest.length > 0) {
          current = rest;
          changed = true;
          break;
        }
      }
    }
  }
  return current.replace(/\s+por favor$/, '').trim();
}

export function resolveWebVoiceLaunchTarget(query: string): WebVoiceAppEntry | null {
  const normalizedQuery = stripLeadingArticles(VoiceTextNormalizer.normalize(query));
  if (!normalizedQuery || (normalizedQuery.length < 2 && normalizedQuery !== 'x')) return null;

  for (const entry of WEB_VOICE_APP_CATALOG) {
    for (const alias of entry.spokenAliases) {
      if (VoiceTextNormalizer.normalize(alias) === normalizedQuery) {
        return entry;
      }
    }
  }
  if (normalizedQuery.length >= 3) {
    for (const entry of WEB_VOICE_APP_CATALOG) {
      for (const alias of entry.spokenAliases) {
        const cleanAlias = VoiceTextNormalizer.normalize(alias);
        if (cleanAlias.length < 3) continue;
        if (normalizedQuery.includes(cleanAlias) || cleanAlias.includes(normalizedQuery)) {
          return entry;
        }
      }
    }
  }
  return null;
}

function mapCommandToTarget(
  commandText: string,
): { target: VoiceActionTarget; displayLabel: string } | null {
  const trimmed = stripTrailingFillers(stripLeadingFillers(commandText));
  const canonical = trimmed
    .replace(/\ba tras\b/g, 'atras')
    .replace(/\batrasar\b/g, 'atras')
    .trim();

  switch (canonical) {
    case 'atras':
    case 'ir atras':
    case 'ir a atras':
    case 'ir para atras':
    case 'ir hacia atras':
    case 'para atras':
    case 'hacia atras':
    case 've atras':
    case 've para atras':
    case 'vete atras':
    case 'vete para atras':
    case 'vayas atras':
    case 'vayas para atras':
    case 'dale atras':
    case 'tira atras':
    case 'tira para atras':
    case 'echa para atras':
    case 'volver':
    case 'vuelve':
    case 'vuelvas':
    case 'volver atras':
    case 'volver hacia atras':
    case 'vuelve atras':
    case 'vuelvas atras':
    case 'devolver':
    case 'regresar':
    case 'regresa':
    case 'regreses':
    case 'retroceder':
    case 'retrocede':
    case 'retrocedas':
    case 'pagina atras':
    case 'pantalla atras':
    case 'pagina anterior':
    case 'volver pagina':
    case 'ir a la pagina anterior':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_BACK },
        displayLabel: 'Voz: Ir atrás',
      };
    case 'inicio':
    case 'menu':
    case 'menu principal':
    case 'ir al inicio':
    case 'ir a casa':
    case 'vayas al inicio':
    case 'vayas a inicio':
    case 'ir al menu':
    case 'ir al menu principal':
    case 'vayas al menu':
    case 'volver al inicio':
    case 'vuelvas al inicio':
    case 'volver al menu':
    case 'vuelvas al menu':
    case 'vete al inicio':
    case 'salir al inicio':
    case 'salir al menu':
    case 'pantalla principal':
    case 'pantalla de inicio':
    case 'ir a inicio':
    case 'escritorio':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_HOME },
        displayLabel: 'Voz: Menú principal',
      };
    case 'recientes':
    case 'ver recientes':
    case 'abre recientes':
    case 'abrir recientes':
    case 'apps abiertas':
    case 'ver apps abiertas':
    case 'ver las apps abiertas':
    case 'mostrar apps abiertas':
    case 'aplicaciones abiertas':
    case 'ver aplicaciones abiertas':
    case 'ver las aplicaciones abiertas':
    case 'apps recientes':
    case 'ver apps recientes':
    case 'aplicaciones recientes':
    case 'ver aplicaciones recientes':
    case 'multitarea':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_RECENTS },
        displayLabel: 'Voz: Apps abiertas',
      };
    case 'notificaciones':
    case 'ver notificaciones':
    case 'ver las notificaciones':
    case 'mostrar notificaciones':
    case 'abre notificaciones':
    case 'abre las notificaciones':
    case 'abras notificaciones':
    case 'abras las notificaciones':
    case 'abrir notificaciones':
    case 'abrir las notificaciones':
    case 'bajar notificaciones':
    case 'bajar las notificaciones':
    case 'bajes notificaciones':
    case 'bajes las notificaciones':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_NOTIFICATIONS },
        displayLabel: 'Voz: Notificaciones',
      };
    case 'panel rapido':
    case 'ver panel rapido':
    case 'ajustes rapidos':
    case 'ver ajustes rapidos':
    case 'accesos rapidos':
    case 'abre panel rapido':
    case 'abras panel rapido':
    case 'abrir panel rapido':
    case 'bajar panel rapido':
    case 'bajar ajustes rapidos':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_QUICK_SETTINGS },
        displayLabel: 'Voz: Panel rápido',
      };
    case 'bajar':
    case 'baja':
    case 'bajes':
    case 'bajar pagina':
    case 'bajar la pagina':
    case 'bajes pagina':
    case 'bajes la pagina':
    case 'baja pagina':
    case 'baja la pagina':
    case 'bajar pantalla':
    case 'bajar un poco':
    case 'ir abajo':
    case 'mas abajo':
    case 'deslizar abajo':
    case 'siguiente video':
    case 'video siguiente':
    case 'pasa video':
    case 'otro video':
    case 'abajo':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_SCROLL_DOWN },
        displayLabel: 'Voz: Bajar página',
      };
    case 'subir':
    case 'sube':
    case 'subas':
    case 'subir pagina':
    case 'subir la pagina':
    case 'subas pagina':
    case 'subas la pagina':
    case 'sube pagina':
    case 'sube la pagina':
    case 'subir pantalla':
    case 'subir un poco':
    case 'ir arriba':
    case 'mas arriba':
    case 'deslizar arriba':
    case 'video anterior':
    case 'arriba':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_SCROLL_UP },
        displayLabel: 'Voz: Subir página',
      };
    case 'pasar pagina':
    case 'pasar la pagina':
    case 'pases pagina':
    case 'pases la pagina':
    case 'pasa pagina':
    case 'pasa la pagina':
    case 'siguiente pagina':
    case 'deslizar izquierda':
    case 'deslizar hacia la izquierda':
    case 'desliza izquierda':
    case 'deslices izquierda':
    case 'deslizar a la izquierda':
    case 'desliza a la izquierda':
    case 'deslices a la izquierda':
    case 'deslices hacia la izquierda':
    case 'pasa a la izquierda':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_SWIPE_LEFT },
        displayLabel: 'Voz: Pasar página',
      };
    case 'deslizar derecha':
    case 'deslizar hacia la derecha':
    case 'desliza derecha':
    case 'deslices derecha':
    case 'deslizar a la derecha':
    case 'desliza a la derecha':
    case 'deslices a la derecha':
    case 'deslices hacia la derecha':
    case 'pasa a la derecha':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_SWIPE_RIGHT },
        displayLabel: 'Voz: Deslizar derecha',
      };
    case 'tocar centro':
    case 'toca centro':
    case 'toques centro':
    case 'toca en el centro':
    case 'tocar en el centro':
    case 'toques en el centro':
    case 'hacer clic':
    case 'hacer click':
    case 'hagas clic':
    case 'hagas click':
    case 'clic':
    case 'pulsa centro':
    case 'pulses centro':
    case 'pulsa en el centro':
    case 'pulses en el centro':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_CENTER_TAP },
        displayLabel: 'Voz: Tocar centro',
      };
    case 'captura':
    case 'una captura':
    case 'captura de pantalla':
    case 'una captura de pantalla':
    case 'hacer captura':
    case 'hacer una captura':
    case 'hagas captura':
    case 'hagas una captura':
    case 'hacer captura de pantalla':
    case 'tomar captura':
    case 'tomar una captura':
    case 'sacar captura':
    case 'sacar una captura':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_SCREENSHOT },
        displayLabel: 'Voz: Captura',
      };
    case 'bloquear pantalla':
    case 'bloquear la pantalla':
    case 'bloquea pantalla':
    case 'bloquea la pantalla':
    case 'bloquees pantalla':
    case 'bloquees la pantalla':
    case 'apagar pantalla':
    case 'apagar la pantalla':
    case 'apagues pantalla':
    case 'apagues la pantalla':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_LOCK_SCREEN },
        displayLabel: 'Voz: Bloquear pantalla',
      };
    case 'pausar':
    case 'pauses':
    case 'pausar video':
    case 'pausar el video':
    case 'pausar musica':
    case 'pausar la musica':
    case 'pausa video':
    case 'pausa el video':
    case 'pauses video':
    case 'pauses el video':
    case 'para el video':
    case 'parar video':
    case 'parar el video':
    case 'parar la musica':
    case 'pares el video':
    case 'reanudar':
    case 'reanudes':
    case 'reanudar video':
    case 'reanudar el video':
    case 'reanudar la musica':
    case 'reanuda video':
    case 'reanudes video':
    case 'reanudes el video':
    case 'continua video':
    case 'continuar video':
    case 'seguir reproduciendo':
    case 'reproducir':
    case 'dale al play':
    case 'darle al play':
    case 'pausa':
    case 'play':
      return {
        target: { kind: 'system_action', action: DeviceAction.MEDIA_PLAY_PAUSE },
        displayLabel: 'Voz: Pausar / Reanudar',
      };
    case 'siguiente cancion':
    case 'pasa cancion':
    case 'pases cancion':
    case 'siguiente tema':
    case 'siguiente pista':
    case 'proxima cancion':
    case 'cambia cancion':
    case 'cambiar cancion':
    case 'otra cancion':
      return {
        target: { kind: 'system_action', action: DeviceAction.MEDIA_NEXT },
        displayLabel: 'Voz: Siguiente',
      };
    case 'cancion anterior':
    case 'anterior cancion':
    case 'pista anterior':
    case 'tema anterior':
      return {
        target: { kind: 'system_action', action: DeviceAction.MEDIA_PREVIOUS },
        displayLabel: 'Voz: Anterior',
      };
    case 'subir volumen':
    case 'sube volumen':
    case 'subas volumen':
    case 'sube el volumen':
    case 'subir el volumen':
    case 'subas el volumen':
    case 'sube un poco':
    case 'sube el sonido':
    case 'subir sonido':
    case 'subas el sonido':
    case 'mas volumen':
    case 'mas sonido':
    case 'mas alto':
      return {
        target: { kind: 'system_action', action: DeviceAction.VOLUME_UP },
        displayLabel: 'Voz: Subir volumen',
      };
    case 'bajar volumen':
    case 'baja volumen':
    case 'bajes volumen':
    case 'baja el volumen':
    case 'bajar el volumen':
    case 'bajes el volumen':
    case 'baja un poco':
    case 'bajar un poco el volumen':
    case 'baja el sonido':
    case 'bajar sonido':
    case 'bajes el sonido':
    case 'menos volumen':
    case 'menos sonido':
    case 'mas bajo':
      return {
        target: { kind: 'system_action', action: DeviceAction.VOLUME_DOWN },
        displayLabel: 'Voz: Bajar volumen',
      };
    case 'silenciar':
    case 'silencia':
    case 'silencies':
    case 'silencio':
    case 'poner silencio':
    case 'pon silencio':
    case 'quitar silencio':
    case 'quita silencio':
    case 'quites silencio':
    case 'quitar el silencio':
    case 'quites el silencio':
    case 'quitar sonido':
    case 'quita sonido':
    case 'sin sonido':
    case 'activa sonido':
    case 'activar sonido':
    case 'pon sonido':
    case 'devuelve sonido':
      return {
        target: { kind: 'system_action', action: DeviceAction.VOLUME_MUTE },
        displayLabel: 'Voz: Silencio',
      };
    case 'pausar camara':
    case 'pausar la camara':
    case 'pausa camara':
    case 'pausa la camara':
    case 'pauses camara':
    case 'pauses la camara':
    case 'pausar detector':
    case 'pausar el detector':
    case 'pausa detector':
    case 'reanudar camara':
    case 'reanudar la camara':
    case 'reanuda camara':
    case 'reanuda la camara':
    case 'reanudes camara':
    case 'reanudes la camara':
    case 'reanudar detector':
    case 'reanudar el detector':
    case 'reanuda detector':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOGGLE_DETECTOR_PAUSE },
        displayLabel: 'Voz: Pausa / Reanudar cámara',
      };
    case 'modo automatico':
    case 'activar varita':
    case 'activar la varita':
    case 'activa varita':
    case 'actives varita':
    case 'actives la varita':
      return {
        target: { kind: 'set_wand_mode', mode: WandPointerMode.AUTO_WAND },
        displayLabel: 'Voz: Modo Automático',
      };
    case 'solo puntero':
    case 'usar solo puntero':
    case 'usar puntero':
    case 'modo puntero':
      return {
        target: { kind: 'set_wand_mode', mode: WandPointerMode.ALWAYS_ON },
        displayLabel: 'Voz: Solo puntero',
      };
    case 'solo gestos':
    case 'usar solo gestos':
    case 'desactivar varita':
    case 'desactivar la varita':
    case 'desactiva varita':
    case 'desactives varita':
    case 'desactives la varita':
      return {
        target: { kind: 'set_wand_mode', mode: WandPointerMode.OFF },
        displayLabel: 'Voz: Solo gestos',
      };
    case 'controles':
    case 'ver controles':
    case 'ver los controles':
    case 'abre controles':
    case 'abreme controles':
    case 'abrir controles':
    case 'abre los controles':
    case 'abrir los controles':
    case 'panel controles':
    case 'panel de controles':
    case 'ir a controles':
    case 'ir a los controles':
    case 've a controles':
      return {
        target: { kind: 'navigate_tab', tab: 'controls' },
        displayLabel: 'Abrir Controles',
      };
    case 'guia':
    case 'ver guia':
    case 'ver la guia':
    case 'abre guia':
    case 'abreme guia':
    case 'abrir guia':
    case 'abre la guia':
    case 'abrir la guia':
    case 'ir a guia':
    case 'ir a la guia':
    case 've a guia':
    case 'ayuda':
    case 'abre ayuda':
    case 'abrir ayuda':
    case 'ver ayuda':
    case 'ver la ayuda':
    case 'comandos':
    case 'ver comandos':
      return {
        target: { kind: 'navigate_tab', tab: 'guide' },
        displayLabel: 'Abrir Guía',
      };
    case 'autorizacion':
    case 'ver autorizacion':
    case 'ver la autorizacion':
    case 'abre autorizacion':
    case 'abrir autorizacion':
    case 'ir a autorizacion':
    case 'permisos':
    case 'ver permisos':
    case 'ver los permisos':
    case 'abre permisos':
    case 'abreme permisos':
    case 'abrir permisos':
    case 'abre los permisos':
    case 'ir a permisos':
    case 've a permisos':
      return {
        target: { kind: 'navigate_tab', tab: 'auth' },
        displayLabel: 'Abrir Autorización',
      };
    case 'camara':
    case 'ver camara':
    case 'ver la camara':
    case 'visor':
    case 'ir a camara':
    case 'volver a camara':
    case 'cerrar panel':
    case 'cierra panel':
    case 'cerrar ventana':
    case 'cierra ventana':
    case 'salir del panel':
      return {
        target: { kind: 'navigate_tab', tab: 'camera' },
        displayLabel: 'Abrir Cámara',
      };
  }

  for (const prefix of OPEN_PREFIXES) {
    if (trimmed.startsWith(prefix)) {
      const rawQuery = trimmed.slice(prefix.length).trim();
      const query = stripLeadingArticles(rawQuery);
      if (query.length >= 2 || query === 'x') {
        const resolved = resolveWebVoiceLaunchTarget(query);
        if (resolved?.kind === 'panel' && resolved.tab) {
          return {
            target: { kind: 'navigate_tab', tab: resolved.tab },
            displayLabel: `Abrir ${resolved.displayLabel}`,
          };
        }
        return {
          target: { kind: 'launch_app_query', appQuery: query },
          displayLabel: resolved ? `Abrir ${resolved.displayLabel}` : `Abrir ${query}`,
        };
      }
    }
  }

  return null;
}

export const VoiceCommandParser = {
  isPrefixOnly(rawText: string, allowWakeOnlyStitch = true): boolean {
    const cleaned = stripNoiseTokens(rawText);
    if (!cleaned) return false;
    if (
      NEGATED_WAKE_PREFIXES.some((neg) => cleaned === neg || cleaned.startsWith(`${neg} `))
    ) {
      return false;
    }
    if (BARE_WAKE_WORDS.has(cleaned)) {
      return allowWakeOnlyStitch;
    }
    const candidate = stripLeadingFillers(cleaned);
    if (BARE_WAKE_WORDS.has(candidate)) {
      return allowWakeOnlyStitch;
    }
    const matchedWake = WAKE_WORDS.find((prefix) => candidate.startsWith(prefix)) ?? null;
    if (!allowWakeOnlyStitch && matchedWake === null) {
      return false;
    }
    const withoutWake = matchedWake ? candidate.slice(matchedWake.length).trim() : candidate;
    const withoutWakeQue =
      matchedWake && withoutWake === 'que'
        ? ''
        : matchedWake && withoutWake.startsWith('que ')
          ? withoutWake.slice('que '.length).trim()
          : withoutWake;
    if (!withoutWakeQue && matchedWake) {
      return allowWakeOnlyStitch;
    }
    return OPEN_PREFIXES.some((p) => p.trim() === withoutWakeQue);
  },

  evaluate(params: {
    payload: VoiceRecognitionPayload;
    protectionMode: VoiceProtectionMode;
    isSpeakerMediaPlaying: boolean;
    hasHeadphones: boolean;
    continuousSpeechMs: number;
  }): VoiceParseDecision {
    const {
      payload,
      protectionMode,
      isSpeakerMediaPlaying,
      hasHeadphones,
      continuousSpeechMs,
    } = params;

    const cleanNormalized = stripNoiseTokens(payload.text);
    if (!cleanNormalized || cleanNormalized === 'unk') {
      return { status: 'rejected', reason: 'Silencio o texto vacío' };
    }

    const speakerBleedRisk = isSpeakerMediaPlaying && !hasHeadphones;
    const minMeanConf = speakerBleedRisk ? SPEAKER_GUARD_MIN_MEAN_CONF : BASE_MIN_MEAN_CONF;
    const minWordConf = speakerBleedRisk ? SPEAKER_GUARD_MIN_WORD_CONF : BASE_MIN_WORD_CONF;

    const validWords = payload.words.filter((w) => {
      const norm = VoiceTextNormalizer.normalize(w.word);
      return norm !== '' && norm !== 'unk' && w.word.trim().toLowerCase() !== '[unk]';
    });
    let meanConf = 0.82;
    if (validWords.length > 0) {
      let sum = 0;
      for (const w of validWords) {
        sum += w.confidence;
      }
      const avg = sum / validWords.length;
      const substantive = validWords.filter(
        (w) => !FILLER_CONF_TOKENS.has(VoiceTextNormalizer.normalize(w.word)),
      );
      const checked = substantive.length > 0 ? substantive : validWords;
      let worst = Infinity;
      for (const w of checked) {
        if (w.confidence < worst) worst = w.confidence;
      }
      const effectiveMinWordConf =
        !speakerBleedRisk && checked.length >= 3 && avg >= NOISE_MULTIWORD_MIN_MEAN_CONF
          ? NOISE_MULTIWORD_MIN_WORD_CONF
          : minWordConf;
      if (avg < minMeanConf || worst < effectiveMinWordConf) {
        return {
          status: 'rejected',
          reason: `Confianza insuficiente (${avg.toFixed(2)} / ${worst.toFixed(2)})`,
        };
      }
      meanConf = avg;
    }

    const isNegatedQuiero = NEGATED_WAKE_PREFIXES.some(
      (neg) => cleanNormalized === neg || cleanNormalized.startsWith(`${neg} `),
    );

    let usedWakeWord = false;
    let commandText = cleanNormalized;
    if (!isNegatedQuiero) {
      for (const prefix of WAKE_WORDS) {
        if (commandText.startsWith(prefix)) {
          usedWakeWord = true;
          commandText = commandText.slice(prefix.length).trim();
          break;
        }
      }
      if (!usedWakeWord) {
        const withoutFillers = stripLeadingFillers(commandText);
        const negatedAfterFillers = NEGATED_WAKE_PREFIXES.some(
          (neg) => withoutFillers === neg || withoutFillers.startsWith(`${neg} `),
        );
        if (!negatedAfterFillers) {
          for (const prefix of WAKE_WORDS) {
            if (withoutFillers.startsWith(prefix)) {
              usedWakeWord = true;
              commandText = withoutFillers.slice(prefix.length).trim();
              break;
            }
          }
        }
      }
      if (usedWakeWord && commandText.startsWith('que ')) {
        const rest = commandText.slice('que '.length).trim();
        if (rest.length > 0) {
          commandText = rest;
        }
      }
    }

    const requiresWakeWord =
      protectionMode === VoiceProtectionMode.ALWAYS_WAKE_WORD
        ? true
        : protectionMode === VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD
          ? speakerBleedRisk
          : false;

    const mapped = mapCommandToTarget(commandText);
    if (!mapped) {
      return { status: 'rejected', reason: `Comando no reconocido: ${commandText}` };
    }

    if (requiresWakeWord && !usedWakeWord) {
      return { status: 'rejected', reason: 'Palabra clave «quiero» requerida' };
    }

    if (!usedWakeWord && continuousSpeechMs > MAX_DIRECT_CONTINUOUS_SPEECH_MS) {
      return { status: 'rejected', reason: 'Discurso continuo prolongado descartado' };
    }

    return {
      status: 'accepted',
      intent: {
        target: mapped.target,
        displayLabel: mapped.displayLabel,
        confidence: meanConf,
        usedWakeWord,
        rawText: payload.text,
      },
    };
  },
};
