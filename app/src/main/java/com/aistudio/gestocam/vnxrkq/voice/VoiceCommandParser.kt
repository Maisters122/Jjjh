package com.aistudio.gestocam.vnxrkq.voice

import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import java.text.Normalizer
import java.util.Locale

enum class VoiceTabTarget {
  CAMERA,
  CONTROLS,
  GUIDE,
  AUTH,
}

enum class VoiceDetectorCommand {
  PAUSE,
  RESUME,
  START,
  STOP,
  TOGGLE_PAUSE,
}

sealed interface VoiceActionTarget {
  data class SystemAction(val action: DeviceAction) : VoiceActionTarget

  data class SetWandMode(val mode: WandPointerMode) : VoiceActionTarget

  data class LaunchAppQuery(val appQuery: String) : VoiceActionTarget

  data class NavigateTab(val tab: VoiceTabTarget) : VoiceActionTarget

  data class ControlDetector(val command: VoiceDetectorCommand) : VoiceActionTarget
}

data class VoiceWordToken(
  val word: String,
  val confidence: Float,
  val startSec: Float,
  val endSec: Float,
)

data class VoiceRecognitionPayload(
  val text: String,
  val words: List<VoiceWordToken> = emptyList(),
)

data class VoiceCommandIntent(
  val target: VoiceActionTarget,
  val displayLabel: String,
  val confidence: Float,
  val usedWakeWord: Boolean,
  val rawText: String,
)

sealed interface VoiceParseDecision {
  data class Accepted(val intent: VoiceCommandIntent) : VoiceParseDecision

  data class Rejected(val reason: String) : VoiceParseDecision
}

object VoiceTextNormalizer {
  private val combiningMarks = Regex("\\p{InCombiningDiacriticalMarks}+")
  private val nonAlphaNum = Regex("[^a-z0-9 ]+")
  private val multiSpace = Regex("\\s+")

  fun normalize(raw: String): String {
    if (raw.isBlank()) return ""
    val decomposed = Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    val stripped = combiningMarks.replace(decomposed, "")
    return nonAlphaNum.replace(stripped, " ").replace(multiSpace, " ").trim()
  }
}

object VoiceGrammarBuilder {
  private val wakePrefixes = listOf("", "quiero ", "oye quiero ")

  private val baseCommandPhrases: List<String> =
    listOf(
      "atras",
      "ir atras",
      "para atras",
      "ve atras",
      "volver",
      "volver atras",
      "regresar",
      "retroceder",
      "inicio",
      "menu principal",
      "ir al inicio",
      "pantalla principal",
      "recientes",
      "apps abiertas",
      "aplicaciones abiertas",
      "apps recientes",
      "notificaciones",
      "ver notificaciones",
      "panel rapido",
      "accesos rapidos",
      "bajar",
      "bajar pagina",
      "siguiente video",
      "subir",
      "subir pagina",
      "video anterior",
      "pasar pagina",
      "deslizar derecha",
      "deslizar izquierda",
      "tocar centro",
      "hacer clic",
      "captura",
      "captura de pantalla",
      "hacer captura",
      "bloquear pantalla",
      "pausar video",
      "reanudar video",
      "reproducir",
      "siguiente cancion",
      "cancion anterior",
      "subir volumen",
      "bajar volumen",
      "silenciar",
      "quitar silencio",
      "pausar camara",
      "pausar detector",
      "reanudar camara",
      "reanudar detector",
      "iniciar camara",
      "empezar camara",
      "apagar camara",
      "detener camara",
      "controles",
      "abre controles",
      "guia",
      "abre guia",
      "ayuda",
      "autorizacion",
      "permisos",
      "abre permisos",
      "cerrar panel",
      "visor",
      "modo automatico",
      "activar varita",
      "solo puntero",
      "modo puntero",
      "solo gestos",
      "desactivar varita",
    )

  fun buildGrammarPhrases(appSpokenNames: List<String>): List<String> {
    val phrases = LinkedHashSet<String>()
    for (cmd in baseCommandPhrases) {
      for (prefix in wakePrefixes) {
        phrases.add((prefix + cmd).trim())
      }
    }
    val launchVerbs = listOf("abre", "abrir", "inicia", "iniciar", "pon", "lanza", "ejecuta")
    for (rawApp in appSpokenNames) {
      val cleanApp = VoiceTextNormalizer.normalize(rawApp)
      if (cleanApp.isEmpty()) continue
      for (verb in launchVerbs) {
        phrases.add("$verb $cleanApp")
        phrases.add("quiero $verb $cleanApp")
      }
    }
    phrases.add("[unk]")
    return phrases.toList()
  }

  fun buildGrammarJson(appSpokenNames: List<String>): String {
    val phrases = buildGrammarPhrases(appSpokenNames)
    val sb = StringBuilder(phrases.size * 22 + 8)
    sb.append('[')
    phrases.forEachIndexed { idx, phrase ->
      if (idx > 0) sb.append(',')
      sb.append('"')
      for (ch in phrase) {
        when (ch) {
          '"' -> sb.append("\\\"")
          '\\' -> sb.append("\\\\")
          '\n' -> sb.append(' ')
          '\r' -> sb.append(' ')
          else -> sb.append(ch)
        }
      }
      sb.append('"')
    }
    sb.append(']')
    return sb.toString()
  }
}

object VoiceJsonDecoder {
  private val textFieldRegex = Regex(""""text"\s*:\s*"((?:[^"\\]|\\.)*)"""")
  private val partialFieldRegex = Regex(""""partial"\s*:\s*"((?:[^"\\]|\\.)*)"""")
  private val wordObjectRegex =
    Regex("""\{[^{}]*?"conf"\s*:\s*([0-9.]+)[^{}]*?"end"\s*:\s*([0-9.]+)[^{}]*?"start"\s*:\s*([0-9.]+)[^{}]*?"word"\s*:\s*"((?:[^"\\]|\\.)*)"[^{}]*?\}""")
  private val wordObjectAltRegex =
    Regex("""\{[^{}]*?"word"\s*:\s*"((?:[^"\\]|\\.)*)"[^{}]*?"conf"\s*:\s*([0-9.]+)[^{}]*?\}""")

  fun decodeFinalResult(json: String?): VoiceRecognitionPayload {
    if (json.isNullOrBlank()) return VoiceRecognitionPayload("")
    val text =
      textFieldRegex.find(json)?.groupValues?.getOrNull(1)?.let(::unescapeJsonString).orEmpty()
    val tokens = mutableListOf<VoiceWordToken>()
    for (match in wordObjectRegex.findAll(json)) {
      val conf = match.groupValues[1].toFloatOrNull() ?: 1f
      val endSec = match.groupValues[2].toFloatOrNull() ?: 0f
      val startSec = match.groupValues[3].toFloatOrNull() ?: 0f
      val word = unescapeJsonString(match.groupValues[4])
      tokens.add(VoiceWordToken(word = word, confidence = conf, startSec = startSec, endSec = endSec))
    }
    if (tokens.isEmpty()) {
      for (match in wordObjectAltRegex.findAll(json)) {
        val word = unescapeJsonString(match.groupValues[1])
        val conf = match.groupValues[2].toFloatOrNull() ?: 1f
        tokens.add(VoiceWordToken(word = word, confidence = conf, startSec = 0f, endSec = 0f))
      }
    }
    return VoiceRecognitionPayload(text = text.trim(), words = tokens)
  }

  fun decodePartialText(json: String?): String {
    if (json.isNullOrBlank()) return ""
    return partialFieldRegex.find(json)?.groupValues?.getOrNull(1)?.let(::unescapeJsonString)?.trim().orEmpty()
  }

  private fun unescapeJsonString(raw: String): String {
    if (!raw.contains('\\')) return raw
    val sb = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
      val c = raw[i]
      if (c == '\\' && i + 1 < raw.length) {
        val next = raw[i + 1]
        when (next) {
          '"', '\\', '/' -> {
            sb.append(next)
            i += 2
          }
          'u' -> {
            if (i + 5 < raw.length) {
              val hex = raw.substring(i + 2, i + 6).toIntOrNull(16)
              if (hex != null) {
                sb.append(hex.toChar())
                i += 6
              } else {
                sb.append(c)
                i++
              }
            } else {
              sb.append(c)
              i++
            }
          }
          else -> {
            sb.append(next)
            i += 2
          }
        }
      } else {
        sb.append(c)
        i++
      }
    }
    return sb.toString()
  }
}

object VoiceCommandParser {
  private const val BASE_MIN_MEAN_CONF = 0.47f
  private const val BASE_MIN_WORD_CONF = 0.33f
  private const val NOISE_MULTIWORD_MIN_WORD_CONF = 0.24f
  private const val NOISE_MULTIWORD_MIN_MEAN_CONF = 0.60f
  private const val SPEAKER_GUARD_MIN_MEAN_CONF = 0.54f
  private const val SPEAKER_GUARD_MIN_WORD_CONF = 0.40f
  private const val MAX_DIRECT_CONTINUOUS_SPEECH_MS = 2_800L

  private val wakeWords = listOf("oye quiero ", "hola quiero ", "ok quiero ", "quiero ")
  private val bareWakeWords = setOf("quiero", "oye quiero", "hola quiero", "ok quiero")
  private val negatedWakePrefixes = listOf("no quiero", "ni quiero", "tampoco quiero")
  private val leadingNoiseFillers =
    listOf("por favor ", "porfa ", "y ", "ey ", "eh ", "oye ", "yo ", "pues ", "bueno ", "a ver ", "vale ", "mira ", "ahora ")
  private val trailingNoiseFillers =
    listOf(" por favor", " porfa", " gracias", " ya", " ahora", " vale")
  private val openPrefixes =
    listOf(
      "abre ",
      "abreme ",
      "abras ",
      "habre ",
      "abrir ",
      "abrirme ",
      "quiero abrir ",
      "puedes abrir ",
      "inicia ",
      "iniciar ",
      "inicies ",
      "arranca ",
      "arrancar ",
      "ejecuta ",
      "ejecutar ",
      "ponme ",
      "pon ",
      "poner ",
      "ponerme ",
      "pongas ",
      "lanza ",
      "lanzar ",
      "lances ",
      "entra en ",
      "entra a ",
      "entres en ",
      "entres a ",
      "ir a ",
      "ir al ",
      "ve a ",
      "ve al ",
      "vete a ",
      "ver ",
      "usar ",
    )
  private val leadingArticles =
    listOf("la app de ", "la aplicacion de ", "la aplicacion ", "la app ", "el ", "la ", "los ", "las ", "un ", "una ", "mi ", "mis ", "al ", "a ")
  private val fillerConfTokens =
    setOf("el", "la", "los", "las", "un", "una", "de", "del", "a", "al", "en", "mi", "para", "hacia", "por", "favor", "porfa", "y", "o", "e", "me", "te", "se", "lo", "le", "que", "yo", "eh", "ey", "pues", "bueno")

  private fun stripNoiseTokens(rawText: String): String {
    if (rawText.isBlank()) return ""
    val withoutMarkers =
      rawText
        .replace("[unk]", " ", ignoreCase = true)
        .replace("<unk>", " ", ignoreCase = true)
    return VoiceTextNormalizer.normalize(withoutMarkers)
  }

  private fun stripLeadingFillers(input: String): String {
    var current = input.trim()
    var changed = true
    while (changed && current.isNotEmpty()) {
      changed = false
      for (prefix in leadingNoiseFillers) {
        if (current.startsWith(prefix)) {
          val rest = current.removePrefix(prefix).trim()
          if (rest.isNotEmpty()) {
            current = rest
            changed = true
            break
          }
        }
      }
    }
    return current
  }

  private fun stripTrailingFillers(input: String): String {
    var current = input.trim()
    var changed = true
    while (changed && current.isNotEmpty()) {
      changed = false
      for (suffix in trailingNoiseFillers) {
        if (current.endsWith(suffix)) {
          val rest = current.removeSuffix(suffix).trim()
          if (rest.isNotEmpty()) {
            current = rest
            changed = true
            break
          }
        }
      }
    }
    return current
  }

  private fun stripLeadingArticles(query: String): String {
    var current = query.trim()
    var changed = true
    while (changed && current.isNotEmpty()) {
      changed = false
      for (prefix in leadingArticles) {
        if (current.startsWith(prefix)) {
          val rest = current.removePrefix(prefix).trim()
          if (rest.isNotEmpty()) {
            current = rest
            changed = true
            break
          }
        }
      }
    }
    return current
  }

  fun isPrefixOnly(rawText: String, allowWakeOnlyStitch: Boolean = true): Boolean {
    val cleaned = stripNoiseTokens(rawText)
    if (cleaned.isBlank()) return false
    if (negatedWakePrefixes.any { cleaned == it || cleaned.startsWith("$it ") }) {
      return false
    }
    if (cleaned in bareWakeWords) {
      return allowWakeOnlyStitch
    }
    val candidate = stripLeadingFillers(cleaned)
    if (candidate in bareWakeWords) {
      return allowWakeOnlyStitch
    }
    val matchedWake = wakeWords.firstOrNull { candidate.startsWith(it) }
    if (!allowWakeOnlyStitch && matchedWake == null) {
      // During speaker playback, never buffer bare launch verbs ("abre", "pon", etc.) without wake word
      return false
    }
    val withoutWake =
      matchedWake?.let { candidate.removePrefix(it).trim() } ?: candidate
    val withoutWakeQue =
      when {
        matchedWake != null && withoutWake == "que" -> ""
        matchedWake != null && withoutWake.startsWith("que ") -> withoutWake.removePrefix("que ").trim()
        else -> withoutWake
      }
    if (withoutWakeQue.isEmpty() && matchedWake != null) {
      return allowWakeOnlyStitch
    }
    return openPrefixes.any { it.trim() == withoutWakeQue }
  }

  fun evaluate(
    payload: VoiceRecognitionPayload,
    protectionMode: VoiceProtectionMode,
    isSpeakerMediaPlaying: Boolean,
    hasHeadphones: Boolean,
    continuousSpeechMs: Long,
  ): VoiceParseDecision {
    val cleanNormalized = stripNoiseTokens(payload.text)
    if (cleanNormalized.isBlank() || cleanNormalized == "unk") {
      return VoiceParseDecision.Rejected("Silencio o texto vacío")
    }

    val speakerBleedRisk = isSpeakerMediaPlaying && !hasHeadphones
    val minMeanConf = if (speakerBleedRisk) SPEAKER_GUARD_MIN_MEAN_CONF else BASE_MIN_MEAN_CONF
    val minWordConf = if (speakerBleedRisk) SPEAKER_GUARD_MIN_WORD_CONF else BASE_MIN_WORD_CONF

    val validWords =
      payload.words.filter {
        val norm = VoiceTextNormalizer.normalize(it.word)
        norm.isNotBlank() && norm != "unk" && !it.word.equals("[unk]", ignoreCase = true)
      }
    val meanConf =
      if (validWords.isNotEmpty()) {
        val substantiveWords =
          validWords.filter { VoiceTextNormalizer.normalize(it.word) !in fillerConfTokens }
        val checkedWords = substantiveWords.ifEmpty { validWords }
        val avg = checkedWords.map { it.confidence }.average().toFloat()
        val worst = checkedWords.minOf { it.confidence }
        val effectiveMinWordConf =
          if (!speakerBleedRisk && checkedWords.size >= 3 && avg >= NOISE_MULTIWORD_MIN_MEAN_CONF) {
            NOISE_MULTIWORD_MIN_WORD_CONF
          } else {
            minWordConf
          }
        if (avg < minMeanConf || worst < effectiveMinWordConf) {
          return VoiceParseDecision.Rejected(
            "Confianza insuficiente (${"%.2f".format(Locale.US, avg)} / ${"%.2f".format(Locale.US, worst)})"
          )
        }
        avg
      } else {
        0.82f
      }

    // Never treat "no quiero ..." / "ni quiero ..." / "tampoco quiero ..." as wake word
    val isNegatedQuiero =
      negatedWakePrefixes.any { cleanNormalized == it || cleanNormalized.startsWith("$it ") }

    var usedWakeWord = false
    var commandText = cleanNormalized
    if (!isNegatedQuiero) {
      for (prefix in wakeWords) {
        if (commandText.startsWith(prefix)) {
          usedWakeWord = true
          commandText = commandText.removePrefix(prefix).trim()
          break
        }
      }
      if (!usedWakeWord) {
        val withoutFillers = stripLeadingFillers(commandText)
        val negatedAfterFillers =
          negatedWakePrefixes.any { withoutFillers == it || withoutFillers.startsWith("$it ") }
        if (!negatedAfterFillers) {
          for (prefix in wakeWords) {
            if (withoutFillers.startsWith(prefix)) {
              usedWakeWord = true
              commandText = withoutFillers.removePrefix(prefix).trim()
              break
            }
          }
        }
      }
      if (usedWakeWord && commandText.startsWith("que ")) {
        val rest = commandText.removePrefix("que ").trim()
        if (rest.isNotEmpty()) {
          commandText = rest
        }
      }
    }

    val requiresWakeWord =
      when (protectionMode) {
        VoiceProtectionMode.ALWAYS_WAKE_WORD -> true
        VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD -> speakerBleedRisk
        VoiceProtectionMode.DIRECT -> false
      }

    val mapped =
      mapCommandToTarget(commandText)
        ?: return VoiceParseDecision.Rejected("Comando no reconocido: $commandText")

    if (requiresWakeWord && !usedWakeWord) {
      return VoiceParseDecision.Rejected("Palabra clave «quiero» requerida")
    }

    // Reject sustained monologue (e.g. a person speaking inside a video without silence gaps)
    if (!usedWakeWord && continuousSpeechMs > MAX_DIRECT_CONTINUOUS_SPEECH_MS) {
      return VoiceParseDecision.Rejected("Discurso continuo prolongado descartado")
    }

    return VoiceParseDecision.Accepted(
      VoiceCommandIntent(
        target = mapped.first,
        displayLabel = mapped.second,
        confidence = meanConf,
        usedWakeWord = usedWakeWord,
        rawText = payload.text,
      )
    )
  }

  private fun mapCommandToTarget(commandText: String): Pair<VoiceActionTarget, String>? {
    val trimmed = stripTrailingFillers(stripLeadingFillers(commandText))
    val canonical =
      trimmed
        .replace("a tras", "atras")
        .replace("atrasar", "atras")
        .trim()

    when (canonical) {
      "atras",
      "ir atras",
      "ir a atras",
      "ir para atras",
      "ir hacia atras",
      "para atras",
      "hacia atras",
      "ve atras",
      "ve para atras",
      "vete atras",
      "vete para atras",
      "vayas atras",
      "vayas para atras",
      "dale atras",
      "tira atras",
      "tira para atras",
      "echa para atras",
      "volver",
      "vuelve",
      "vuelvas",
      "volver atras",
      "volver hacia atras",
      "vuelve atras",
      "vuelvas atras",
      "devolver",
      "regresar",
      "regresa",
      "regreses",
      "retroceder",
      "retrocede",
      "retrocedas",
      "pagina atras",
      "pantalla atras",
      "pagina anterior",
      "volver pagina",
      "ir a la pagina anterior" ->
        return VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_BACK) to "Voz: Ir atrás"

      "inicio",
      "menu",
      "menu principal",
      "ir al inicio",
      "ir a inicio",
      "ir a casa",
      "vayas al inicio",
      "vayas a inicio",
      "ir al menu",
      "ir al menu principal",
      "vayas al menu",
      "volver al inicio",
      "vuelvas al inicio",
      "volver al menu",
      "vuelvas al menu",
      "vete al inicio",
      "salir al inicio",
      "salir al menu",
      "pantalla principal",
      "pantalla de inicio",
      "escritorio" ->
        return VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_HOME) to "Voz: Menú principal"

      "recientes",
      "ver recientes",
      "abre recientes",
      "abrir recientes",
      "apps abiertas",
      "ver apps abiertas",
      "ver las apps abiertas",
      "mostrar apps abiertas",
      "aplicaciones abiertas",
      "ver aplicaciones abiertas",
      "ver las aplicaciones abiertas",
      "apps recientes",
      "ver apps recientes",
      "aplicaciones recientes",
      "ver aplicaciones recientes",
      "multitarea" ->
        return VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_RECENTS) to "Voz: Apps abiertas"

      "notificaciones",
      "ver notificaciones",
      "ver las notificaciones",
      "mostrar notificaciones",
      "abre notificaciones",
      "abre las notificaciones",
      "abras notificaciones",
      "abras las notificaciones",
      "abrir notificaciones",
      "abrir las notificaciones",
      "bajar notificaciones",
      "bajar las notificaciones",
      "bajes notificaciones",
      "bajes las notificaciones" ->
        return VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_NOTIFICATIONS) to "Voz: Notificaciones"

      "panel rapido",
      "ver panel rapido",
      "ajustes rapidos",
      "ver ajustes rapidos",
      "accesos rapidos",
      "abre panel rapido",
      "abras panel rapido",
      "abrir panel rapido",
      "bajar panel rapido",
      "bajar ajustes rapidos" ->
        return VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_QUICK_SETTINGS) to "Voz: Panel rápido"

      "bajar",
      "baja",
      "bajes",
      "bajar pagina",
      "bajar la pagina",
      "bajes pagina",
      "bajes la pagina",
      "baja pagina",
      "baja la pagina",
      "bajar pantalla",
      "bajar un poco",
      "ir abajo",
      "mas abajo",
      "deslizar abajo",
      "siguiente video",
      "video siguiente",
      "pasa video",
      "otro video",
      "abajo" ->
        return VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SCROLL_DOWN) to "Voz: Bajar página"

      "subir",
      "sube",
      "subas",
      "subir pagina",
      "subir la pagina",
      "subas pagina",
      "subas la pagina",
      "sube pagina",
      "sube la pagina",
      "subir pantalla",
      "subir un poco",
      "ir arriba",
      "mas arriba",
      "deslizar arriba",
      "video anterior",
      "arriba" ->
        return VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SCROLL_UP) to "Voz: Subir página"

      "pasar pagina",
      "pasar la pagina",
      "pases pagina",
      "pases la pagina",
      "pasa pagina",
      "pasa la pagina",
      "siguiente pagina",
      "deslizar izquierda",
      "deslizar hacia la izquierda",
      "desliza izquierda",
      "deslices izquierda",
      "deslizar a la izquierda",
      "desliza a la izquierda",
      "deslices a la izquierda",
      "deslices hacia la izquierda",
      "pasa a la izquierda" ->
        return VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SWIPE_LEFT) to "Voz: Pasar página"

      "deslizar derecha",
      "deslizar hacia la derecha",
      "desliza derecha",
      "deslices derecha",
      "deslizar a la derecha",
      "desliza a la derecha",
      "deslices a la derecha",
      "deslices hacia la derecha",
      "pasa a la derecha" ->
        return VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SWIPE_RIGHT) to "Voz: Deslizar derecha"

      "tocar centro",
      "toca centro",
      "toques centro",
      "toca en el centro",
      "tocar en el centro",
      "toques en el centro",
      "hacer clic",
      "hacer click",
      "hagas clic",
      "hagas click",
      "clic",
      "pulsa centro",
      "pulses centro",
      "pulsa en el centro",
      "pulses en el centro" ->
        return VoiceActionTarget.SystemAction(DeviceAction.TOUCH_CENTER_TAP) to "Voz: Tocar centro"

      "captura",
      "una captura",
      "captura de pantalla",
      "una captura de pantalla",
      "hacer captura",
      "hacer una captura",
      "hagas captura",
      "hagas una captura",
      "hacer captura de pantalla",
      "tomar captura",
      "tomar una captura",
      "sacar captura",
      "sacar una captura" ->
        return VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_SCREENSHOT) to "Voz: Captura"

      "bloquear pantalla",
      "bloquear la pantalla",
      "bloquea pantalla",
      "bloquea la pantalla",
      "bloquees pantalla",
      "bloquees la pantalla",
      "apagar pantalla",
      "apagar la pantalla",
      "apagues pantalla",
      "apagues la pantalla" ->
        return VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_LOCK_SCREEN) to "Voz: Bloquear pantalla"

      "pausar",
      "pauses",
      "pausar video",
      "pausar el video",
      "pausar musica",
      "pausar la musica",
      "pausa video",
      "pausa el video",
      "pauses video",
      "pauses el video",
      "para el video",
      "parar video",
      "parar el video",
      "parar la musica",
      "pares el video",
      "reanudar",
      "reanudes",
      "reanudar video",
      "reanudar el video",
      "reanudar la musica",
      "reanuda video",
      "reanudes video",
      "reanudes el video",
      "continua video",
      "continuar video",
      "seguir reproduciendo",
      "reproducir",
      "dale al play",
      "darle al play",
      "pausa",
      "play" ->
        return VoiceActionTarget.SystemAction(DeviceAction.MEDIA_PLAY_PAUSE) to "Voz: Pausar / Reanudar"

      "siguiente cancion",
      "pasa cancion",
      "pases cancion",
      "siguiente tema",
      "siguiente pista",
      "proxima cancion",
      "cambia cancion",
      "cambiar cancion",
      "otra cancion" ->
        return VoiceActionTarget.SystemAction(DeviceAction.MEDIA_NEXT) to "Voz: Siguiente"

      "cancion anterior",
      "anterior cancion",
      "pista anterior",
      "tema anterior" ->
        return VoiceActionTarget.SystemAction(DeviceAction.MEDIA_PREVIOUS) to "Voz: Anterior"

      "subir volumen",
      "sube volumen",
      "subas volumen",
      "sube el volumen",
      "subir el volumen",
      "subas el volumen",
      "sube un poco",
      "sube el sonido",
      "subir sonido",
      "subas el sonido",
      "mas volumen",
      "mas sonido",
      "mas alto" ->
        return VoiceActionTarget.SystemAction(DeviceAction.VOLUME_UP) to "Voz: Subir volumen"

      "bajar volumen",
      "baja volumen",
      "bajes volumen",
      "baja el volumen",
      "bajar el volumen",
      "bajes el volumen",
      "baja un poco",
      "bajar un poco el volumen",
      "baja el sonido",
      "bajar sonido",
      "bajes el sonido",
      "menos volumen",
      "menos sonido",
      "mas bajo" ->
        return VoiceActionTarget.SystemAction(DeviceAction.VOLUME_DOWN) to "Voz: Bajar volumen"

      "silenciar",
      "silencia",
      "silencies",
      "silencio",
      "poner silencio",
      "pon silencio",
      "quitar silencio",
      "quita silencio",
      "quites silencio",
      "quitar el silencio",
      "quites el silencio",
      "quitar sonido",
      "quita sonido",
      "sin sonido",
      "activa sonido",
      "activar sonido",
      "pon sonido",
      "devuelve sonido" ->
        return VoiceActionTarget.SystemAction(DeviceAction.VOLUME_MUTE) to "Voz: Silencio"

      "controles",
      "ver controles",
      "ver los controles",
      "abre controles",
      "abreme controles",
      "abrir controles",
      "abre los controles",
      "abrir los controles",
      "panel controles",
      "panel de controles",
      "ir a controles",
      "ir a los controles",
      "ve a controles" ->
        return VoiceActionTarget.NavigateTab(VoiceTabTarget.CONTROLS) to "Voz: Controles"

      "guia",
      "ver guia",
      "ver la guia",
      "abre guia",
      "abreme guia",
      "abrir guia",
      "abre la guia",
      "abrir la guia",
      "ir a guia",
      "ir a la guia",
      "ve a guia",
      "ayuda",
      "abre ayuda",
      "abrir ayuda",
      "ver ayuda",
      "ver la ayuda",
      "comandos",
      "ver comandos" ->
        return VoiceActionTarget.NavigateTab(VoiceTabTarget.GUIDE) to "Voz: Guía"

      "autorizacion",
      "ver autorizacion",
      "ver la autorizacion",
      "abre autorizacion",
      "abrir autorizacion",
      "ir a autorizacion",
      "permisos",
      "ver permisos",
      "ver los permisos",
      "abre permisos",
      "abreme permisos",
      "abrir permisos",
      "abre los permisos",
      "ir a permisos",
      "ve a permisos" ->
        return VoiceActionTarget.NavigateTab(VoiceTabTarget.AUTH) to "Voz: Autorización"

      "camara",
      "ver camara",
      "ver la camara",
      "visor",
      "ir a camara",
      "volver a camara",
      "cerrar panel",
      "cierra panel",
      "cerrar ventana",
      "cierra ventana",
      "cierra esto",
      "cerrar esto",
      "salir del panel" ->
        return VoiceActionTarget.NavigateTab(VoiceTabTarget.CAMERA) to "Voz: Cámara"

      "pausar camara",
      "pausar la camara",
      "pausa camara",
      "pausa la camara",
      "pauses camara",
      "pauses la camara",
      "pausar detector",
      "pausar el detector",
      "pausa detector" ->
        return VoiceActionTarget.ControlDetector(VoiceDetectorCommand.PAUSE) to "Voz: Cámara en pausa"

      "reanudar camara",
      "reanudar la camara",
      "reanuda camara",
      "reanuda la camara",
      "reanudes camara",
      "reanudes la camara",
      "reanudar detector",
      "reanudar el detector",
      "reanuda detector" ->
        return VoiceActionTarget.ControlDetector(VoiceDetectorCommand.RESUME) to "Voz: Cámara reanudada"

      "iniciar camara",
      "inicia camara",
      "inicies camara",
      "iniciar la camara",
      "empezar camara",
      "empieces camara",
      "empezar",
      "activar camara",
      "activa camara",
      "activar la camara",
      "encender camara",
      "enciende camara",
      "encender la camara" ->
        return VoiceActionTarget.ControlDetector(VoiceDetectorCommand.START) to "Voz: Iniciar cámara"

      "apagar camara",
      "apaga camara",
      "apagues camara",
      "apagar la camara",
      "detener camara",
      "deten camara",
      "detengas camara",
      "detener la camara",
      "parar camara",
      "para camara",
      "parar la camara" ->
        return VoiceActionTarget.ControlDetector(VoiceDetectorCommand.STOP) to "Voz: Apagar cámara"

      "modo automatico",
      "activar varita",
      "activar la varita",
      "activa varita",
      "actives varita",
      "actives la varita" ->
        return VoiceActionTarget.SetWandMode(WandPointerMode.AUTO_WAND) to "Voz: Modo Automático"

      "solo puntero",
      "usar solo puntero",
      "usar puntero",
      "modo puntero" ->
        return VoiceActionTarget.SetWandMode(WandPointerMode.ALWAYS_ON) to "Voz: Solo puntero"

      "solo gestos",
      "usar solo gestos",
      "desactivar varita",
      "desactivar la varita",
      "desactiva varita",
      "desactives varita",
      "desactives la varita" ->
        return VoiceActionTarget.SetWandMode(WandPointerMode.OFF) to "Voz: Solo gestos"
    }

    for (prefix in openPrefixes) {
      if (trimmed.startsWith(prefix)) {
        val rawQuery = trimmed.removePrefix(prefix).trim()
        val cleanedQuery = stripLeadingArticles(rawQuery)
        if (cleanedQuery.length >= 2 || cleanedQuery == "x") {
          return VoiceActionTarget.LaunchAppQuery(cleanedQuery) to "Abrir $cleanedQuery"
        }
      }
    }

    return null
  }
}
