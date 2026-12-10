package com.aistudio.gestocam.vnxrkq.voice

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class InstalledAppCandidate(
  val packageName: String,
  val activityName: String,
  val displayLabel: String,
  val normalizedLabel: String,
  val spokenAliases: Set<String>,
  val isSystemApp: Boolean,
)

data class AppMatchResult(
  val candidate: InstalledAppCandidate,
  val score: Float,
)

object AppLaunchMatcher {
  private val commonPackageAliases: Map<String, Set<String>> =
    mapOf(
      "com.google.android.youtube" to setOf("youtube", "you tube", "yutub", "yu tub", "yo tuve", "youtobe", "yutu", "lliutub"),
      "com.whatsapp" to setOf("whatsapp", "wasap", "guasap", "guatsap", "watsap", "guasa", "wasa", "whats app"),
      "com.whatsapp.w4b" to setOf("whatsapp business", "wasap business", "guasap business"),
      "com.instagram.android" to setOf("instagram", "insta", "instagran", "insta gram"),
      "com.zhiliaoapp.musically" to setOf("tiktok", "tik tok", "tic toc", "tictoc", "tito"),
      "com.ss.android.ugc.trill" to setOf("tiktok", "tik tok", "tic toc", "tictoc", "tito"),
      "org.telegram.messenger" to setOf("telegram", "telegran", "telegra", "tele gram"),
      "org.telegram.messenger.web" to setOf("telegram", "telegran", "telegra"),
      "com.spotify.music" to setOf("spotify", "espotifai", "spotifai", "espotify", "spotifi", "spoty"),
      "com.netflix.mediaclient" to setOf("netflix", "neflis", "netflis"),
      "com.amazon.avod.thirdpartyclient" to setOf("prime video", "amazon prime", "prime"),
      "com.disney.disneyplus" to setOf("disney", "disney plus"),
      "com.android.chrome" to setOf("chrome", "crom", "crome", "google chrome", "navegador"),
      "com.sec.android.app.sbrowser" to setOf("navegador", "internet", "samsung internet"),
      "com.mi.globalbrowser" to setOf("navegador", "mi browser", "browser"),
      "org.mozilla.firefox" to setOf("firefox", "faierfox"),
      "com.opera.browser" to setOf("opera"),
      "com.brave.browser" to setOf("brave", "breiv"),
      "com.microsoft.emmx" to setOf("edge"),
      "com.google.android.gm" to setOf("gmail", "geimeil", "gemail", "yimeil", "correo"),
      "com.google.android.apps.maps" to setOf("maps", "mapas", "google maps"),
      "com.waze" to setOf("waze", "guais", "ueis"),
      "com.google.android.googlequicksearchbox" to setOf("google", "gugle", "gugel", "buscador"),
      "com.openai.chatgpt" to setOf("chatgpt", "chat gpt", "gpt"),
      "com.google.android.apps.bard" to setOf("gemini", "geminis"),
      "com.facebook.katana" to setOf("facebook", "feisbuk", "feisbu", "feis"),
      "com.facebook.lite" to setOf("facebook", "facebook lite", "feisbuk"),
      "com.facebook.orca" to setOf("messenger", "mesenger"),
      "com.twitter.android" to setOf("x", "equis", "twitter", "tuiter"),
      "com.discord" to setOf("discord", "discor"),
      "tv.twitch.android.app" to setOf("twitch", "tuich"),
      "com.android.vending" to setOf("play store", "tienda", "google play", "plei estor"),
      "com.android.settings" to setOf("configuracion", "ajustes", "opciones", "preferencias"),
      "com.google.android.deskclock" to setOf("reloj", "alarma", "alarmas"),
      "com.android.deskclock" to setOf("reloj", "alarma", "alarmas"),
      "com.sec.android.app.clockpackage" to setOf("reloj", "alarma"),
      "com.google.android.calculator" to setOf("calculadora"),
      "com.android.calculator2" to setOf("calculadora"),
      "com.sec.android.app.popupcalculator" to setOf("calculadora"),
      "com.miui.calculator" to setOf("calculadora"),
      "com.oneplus.calculator" to setOf("calculadora"),
      "com.coloros.calculator" to setOf("calculadora"),
      "com.google.android.calendar" to setOf("calendario", "agenda"),
      "com.samsung.android.calendar" to setOf("calendario", "agenda"),
      "com.android.camera" to setOf("camara"),
      "com.android.camera2" to setOf("camara"),
      "com.sec.android.app.camera" to setOf("camara"),
      "com.miui.camera" to setOf("camara"),
      "com.oplus.camera" to setOf("camara"),
      "com.huawei.camera" to setOf("camara"),
      "com.google.android.GoogleCamera" to setOf("camara"),
      "com.google.android.apps.photos" to setOf("fotos", "google fotos", "galeria"),
      "com.miui.gallery" to setOf("galeria", "fotos"),
      "com.sec.android.gallery3d" to setOf("galeria", "fotos"),
      "com.google.android.apps.messaging" to setOf("mensajes", "sms"),
      "com.samsung.android.messaging" to setOf("mensajes", "sms"),
      "com.google.android.dialer" to setOf("telefono", "llamadas"),
      "com.android.dialer" to setOf("telefono", "llamadas"),
      "com.samsung.android.dialer" to setOf("telefono", "llamadas"),
      "com.google.android.contacts" to setOf("contactos", "agenda"),
      "com.android.contacts" to setOf("contactos", "agenda"),
      "com.samsung.android.app.contacts" to setOf("contactos", "agenda"),
      "com.google.android.apps.nbu.files" to setOf("archivos", "files", "gestor de archivos"),
      "com.android.documentsui" to setOf("archivos", "files"),
      "com.mi.android.globalFileexplorer" to setOf("archivos", "gestor de archivos"),
      "com.sec.android.app.myfiles" to setOf("archivos", "mis archivos"),
      "com.google.android.keep" to setOf("notas", "keep"),
      "com.miui.notes" to setOf("notas"),
      "com.samsung.android.app.notes" to setOf("notas"),
      "com.google.android.apps.translate" to setOf("traductor", "translate"),
      "com.google.android.apps.docs" to setOf("drive", "google drive", "documentos"),
      "com.ubercab" to setOf("uber"),
      "com.mercadolibre" to setOf("mercado libre", "mercadolibre"),
      "com.amazon.mShop.android.shopping" to setOf("amazon", "amason"),
    )

  private val labelAliases: Map<String, Set<String>> =
    mapOf(
      "youtube" to setOf("you tube", "yutub", "yu tub", "yo tuve", "yutu"),
      "whatsapp" to setOf("wasap", "guasap", "guatsap", "watsap", "guasa", "wasa", "whats app"),
      "instagram" to setOf("insta", "instagran", "insta gram"),
      "tiktok" to setOf("tik tok", "tic toc", "tictoc", "tito"),
      "spotify" to setOf("espotifai", "spotifai", "espotify", "spotifi", "spoty"),
      "netflix" to setOf("neflis", "netflis"),
      "telegram" to setOf("telegra", "telegran", "tele gram"),
      "chrome" to setOf("crom", "crome", "google chrome", "navegador"),
      "google chrome" to setOf("chrome", "crom", "navegador"),
      "gmail" to setOf("geimeil", "gemail", "yimeil", "correo"),
      "google" to setOf("gugle", "gugel", "buscador"),
      "chatgpt" to setOf("chat gpt", "gpt"),
      "gemini" to setOf("geminis"),
      "drive" to setOf("google drive", "documentos"),
      "facebook" to setOf("feisbuk", "feisbu"),
      "twitter" to setOf("tuiter", "x", "equis"),
      "x" to setOf("equis", "twitter", "tuiter"),
      "google play store" to setOf("play store", "tienda", "google play"),
      "play store" to setOf("tienda", "google play", "plei estor"),
      "settings" to setOf("configuracion", "ajustes", "opciones"),
      "ajustes" to setOf("configuracion", "opciones"),
      "configuracion" to setOf("ajustes", "opciones"),
      "camera" to setOf("camara"),
      "camara" to setOf("camera"),
      "photos" to setOf("fotos", "galeria"),
      "fotos" to setOf("galeria", "google fotos"),
      "galeria" to setOf("fotos"),
      "calculator" to setOf("calculadora"),
      "clock" to setOf("reloj", "alarma"),
      "reloj" to setOf("alarma"),
      "calendar" to setOf("calendario", "agenda"),
      "messages" to setOf("mensajes", "sms"),
      "phone" to setOf("telefono", "llamadas"),
      "files" to setOf("archivos"),
      "archivos" to setOf("files"),
      "maps" to setOf("mapas", "google maps"),
      "google maps" to setOf("maps", "mapas"),
      "mercado libre" to setOf("mercadolibre", "mercado"),
    )

  fun aliasesFor(packageName: String, normalizedLabel: String): Set<String> {
    val aliases = LinkedHashSet<String>()
    commonPackageAliases[packageName]?.let { aliases.addAll(it) }
    labelAliases[normalizedLabel]?.let { aliases.addAll(it) }
    val words = normalizedLabel.split(' ').filter { it.length >= 3 && it !in setOf("app", "para", "del", "las", "los", "con") }
    for (w in words) {
      labelAliases[w]?.let { aliases.addAll(it) }
    }
    if (normalizedLabel.contains(' ')) {
      aliases.add(normalizedLabel.replace(" ", ""))
    }
    return aliases
  }

  private fun normalizeQuery(raw: String): String {
    var norm = VoiceTextNormalizer.normalize(raw)
    val stopPrefixes =
      listOf(
        "la app de ",
        "la aplicacion de ",
        "app de ",
        "aplicacion de ",
        "la app ",
        "la aplicacion ",
        "app ",
        "aplicacion ",
        "por favor ",
        "la ",
        "el ",
        "los ",
        "las ",
        "un ",
        "una ",
        "mi ",
        "del ",
        "de ",
      )
    var stripped = true
    while (stripped && norm.isNotEmpty()) {
      stripped = false
      for (p in stopPrefixes) {
        if (norm.startsWith(p)) {
          val rest = norm.removePrefix(p).trim()
          if (rest.isNotEmpty()) {
            norm = rest
            stripped = true
            break
          }
        }
      }
    }
    return norm.removeSuffix(" por favor").trim()
  }

  fun findBestMatch(
    query: String,
    candidates: List<InstalledAppCandidate>,
  ): AppMatchResult? {
    val normQuery = normalizeQuery(query)
    if (normQuery.isEmpty() || (normQuery.length < 2 && normQuery != "x") || candidates.isEmpty()) {
      return null
    }

    var best: AppMatchResult? = null
    for (candidate in candidates) {
      val score = scoreCandidate(normQuery, candidate)
      if (score >= 0.70f && (best == null || score > best.score)) {
        best = AppMatchResult(candidate = candidate, score = score)
      }
    }
    return best
  }

  private fun scoreCandidate(normQuery: String, candidate: InstalledAppCandidate): Float {
    val targets = buildList {
      add(candidate.normalizedLabel)
      addAll(candidate.spokenAliases)
    }
    val compactQuery = normQuery.replace(" ", "")
    val queryTokens = normQuery.split(' ').filter { it.length >= 2 }

    var bestScore = 0f
    for (target in targets) {
      if (target.isBlank()) continue
      if (target == normQuery) {
        return if (!candidate.isSystemApp) 1.0f else 0.99f
      }
      val compactTarget = target.replace(" ", "")
      if (compactTarget == compactQuery && compactQuery.length >= 3) {
        bestScore = maxOf(bestScore, if (!candidate.isSystemApp) 0.98f else 0.97f)
      }
      if (target.startsWith(normQuery) || normQuery.startsWith(target)) {
        val ratio =
          minOf(target.length, normQuery.length).toFloat() /
            maxOf(target.length, normQuery.length).coerceAtLeast(1)
        if (ratio >= 0.50f) {
          bestScore = maxOf(bestScore, 0.86f + ratio * 0.10f)
        }
      }
      // Match significant tokens inside multi-word app names (e.g. "google fotos" -> "fotos", "google chrome" -> "chrome")
      val targetTokens = target.split(' ').filter { it.length >= 3 }
      if (targetTokens.size >= 2 && queryTokens.isNotEmpty()) {
        for (tok in targetTokens) {
          if (tok == normQuery || (normQuery.length >= 3 && tok.startsWith(normQuery))) {
            bestScore = maxOf(bestScore, if (!candidate.isSystemApp) 0.90f else 0.88f)
          }
        }
      }
      val dist = levenshtein(normQuery, target)
      val maxLen = maxOf(normQuery.length, target.length)
      val maxAllowedDist = if (maxLen <= 5) 1 else 2
      if (dist <= maxAllowedDist) {
        val sim = 1f - (dist.toFloat() / maxLen.coerceAtLeast(1))
        bestScore = maxOf(bestScore, sim)
      }
      if (compactQuery.length >= 4 && compactTarget.length >= 4) {
        val compactDist = levenshtein(compactQuery, compactTarget)
        if (compactDist <= 1) {
          val compactMax = maxOf(compactQuery.length, compactTarget.length)
          val sim = 1f - (compactDist.toFloat() / compactMax.coerceAtLeast(1))
          bestScore = maxOf(bestScore, sim)
        }
      }
    }
    return bestScore
  }

  fun selectGrammarAppNames(
    candidates: List<InstalledAppCandidate>,
    maxApps: Int = 55,
  ): List<String> {
    if (candidates.isEmpty()) return emptyList()
    val prioritized =
      candidates.sortedWith(
        compareBy<InstalledAppCandidate>(
          { if (commonPackageAliases.containsKey(it.packageName)) 0 else 1 },
          { if (!it.isSystemApp) 0 else 1 },
          { it.normalizedLabel.length },
          { it.normalizedLabel },
        )
      )
    val names = LinkedHashSet<String>()
    for (app in prioritized) {
      if (names.size >= maxApps * 2) break
      if (app.normalizedLabel.length in 2..28) {
        names.add(app.normalizedLabel)
      }
      // Include key Spanish phonetic aliases for popular apps
      if (commonPackageAliases.containsKey(app.packageName)) {
        for (alias in app.spokenAliases) {
          if (alias.length in 2..28) {
            names.add(alias)
          }
        }
      }
    }
    return names.toList()
  }

  internal fun levenshtein(a: String, b: String): Int {
    if (a == b) return 0
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    var prev = IntArray(b.length + 1) { it }
    var curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
      curr[0] = i
      val ca = a[i - 1]
      for (j in 1..b.length) {
        val cost = if (ca == b[j - 1]) 0 else 1
        curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
      }
      val tmp = prev
      prev = curr
      curr = tmp
    }
    return prev[b.length]
  }
}

class AppLaunchResolver(
  context: Context,
  private val onAppsUpdated: (() -> Unit)? = null,
) {
  companion object {
    private const val TAG = "AppLaunchResolver"
  }

  private val appContext = context.applicationContext
  private val cachedApps = AtomicReference<List<InstalledAppCandidate>>(emptyList())
  private val receiverRegistered = AtomicBoolean(false)

  private val packageReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(ctx: Context?, intent: Intent?) {
        refreshInstalledApps()
        onAppsUpdated?.invoke()
      }
    }

  fun startWatching() {
    refreshInstalledApps()
    if (!receiverRegistered.compareAndSet(false, true)) return
    val filter =
      IntentFilter().apply {
        addAction(Intent.ACTION_PACKAGE_ADDED)
        addAction(Intent.ACTION_PACKAGE_REMOVED)
        addAction(Intent.ACTION_PACKAGE_CHANGED)
        addDataScheme("package")
      }
    runCatching {
        ContextCompat.registerReceiver(
          appContext,
          packageReceiver,
          filter,
          ContextCompat.RECEIVER_EXPORTED,
        )
      }
      .onFailure { err ->
        receiverRegistered.set(false)
        Log.w(TAG, "Failed to register package change receiver", err)
      }
  }

  fun stopWatching() {
    if (!receiverRegistered.compareAndSet(true, false)) return
    runCatching { appContext.unregisterReceiver(packageReceiver) }
  }

  fun refreshInstalledApps(): List<InstalledAppCandidate> {
    val pm = appContext.packageManager
    val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolveInfos: List<ResolveInfo> =
      runCatching {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(
              queryIntent,
              PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
            )
          } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(queryIntent, 0)
          }
        }
        .getOrDefault(emptyList())

    val ownPkg = appContext.packageName
    val byPkg = LinkedHashMap<String, InstalledAppCandidate>(resolveInfos.size)
    for (info in resolveInfos) {
      val activityInfo = info.activityInfo ?: continue
      val pkg = activityInfo.packageName ?: continue
      if (pkg == ownPkg) continue
      if (byPkg.containsKey(pkg)) continue
      val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
      val normalized = VoiceTextNormalizer.normalize(label)
      if (normalized.isEmpty() || (normalized.length < 2 && normalized != "x")) continue
      val isSystem =
        (activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
          (activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
      byPkg[pkg] =
        InstalledAppCandidate(
          packageName = pkg,
          activityName = activityInfo.name,
          displayLabel = label,
          normalizedLabel = normalized,
          spokenAliases = AppLaunchMatcher.aliasesFor(pkg, normalized),
          isSystemApp = isSystem,
        )
    }

    val result = byPkg.values.toList()
    cachedApps.set(result)
    return result
  }

  fun grammarAppNames(): List<String> {
    val current = cachedApps.get().ifEmpty { refreshInstalledApps() }
    return AppLaunchMatcher.selectGrammarAppNames(current)
  }

  fun resolveLaunchIntent(query: String): Pair<InstalledAppCandidate, Intent>? {
    val current = cachedApps.get().ifEmpty { refreshInstalledApps() }
    val match =
      AppLaunchMatcher.findBestMatch(query, current)
        ?: AppLaunchMatcher.findBestMatch(query, refreshInstalledApps())
        ?: return null
    val pm = appContext.packageManager
    val launchIntent =
      pm.getLaunchIntentForPackage(match.candidate.packageName)
        ?: Intent(Intent.ACTION_MAIN).apply {
          addCategory(Intent.CATEGORY_LAUNCHER)
          component = ComponentName(match.candidate.packageName, match.candidate.activityName)
        }
    return match.candidate to launchIntent
  }
}
