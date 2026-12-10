package com.aistudio.gestocam.vnxrkq

import android.Manifest
import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.onNodeWithText
import com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor
import com.aistudio.gestocam.vnxrkq.data.GesturePreferencesRepository
import com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.service.DetectorCoordinator
import com.aistudio.gestocam.vnxrkq.ui.MainUiState
import com.aistudio.gestocam.vnxrkq.ui.screens.DetectorScreen
import com.aistudio.gestocam.vnxrkq.ui.theme.GestoCamTheme
import com.aistudio.gestocam.vnxrkq.vision.HandModelManager
import com.aistudio.gestocam.vnxrkq.vision.HandModelState
import com.aistudio.gestocam.vnxrkq.voice.AppLaunchMatcher
import com.aistudio.gestocam.vnxrkq.voice.InstalledAppCandidate
import com.aistudio.gestocam.vnxrkq.voice.PreVadGate
import com.aistudio.gestocam.vnxrkq.voice.VoiceActionTarget
import com.aistudio.gestocam.vnxrkq.voice.VoiceCommandParser
import com.aistudio.gestocam.vnxrkq.voice.VoiceDetectorCommand
import com.aistudio.gestocam.vnxrkq.voice.VoiceGrammarBuilder
import com.aistudio.gestocam.vnxrkq.voice.VoiceJsonDecoder
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelManager
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelState
import com.aistudio.gestocam.vnxrkq.voice.VoiceParseDecision
import com.aistudio.gestocam.vnxrkq.voice.VoicePlaybackGuard
import com.aistudio.gestocam.vnxrkq.voice.VoiceRecognitionPayload
import com.aistudio.gestocam.vnxrkq.voice.VoiceTabTarget
import com.aistudio.gestocam.vnxrkq.voice.VoiceTextNormalizer
import com.aistudio.gestocam.vnxrkq.voice.VoiceWordToken
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.ServerSocket
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceControlUnitTests {

  @get:Rule val composeTestRule = createComposeRule()

  @get:Rule
  val globalTimeout: org.junit.rules.Timeout =
    org.junit.rules.Timeout.builder()
      .withTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
      .withLookingForStuckThread(true)
      .build()

  @Test
  fun normalizerAndGrammarBuilderIncludeSystemAppCommandsAndUnk() {
    assertEquals("abre youtube", VoiceTextNormalizer.normalize(" ¡Ábre YouTube! "))
    assertEquals("menu principal", VoiceTextNormalizer.normalize("Menú  principal"))

    val grammar = VoiceGrammarBuilder.buildGrammarJson(listOf("YouTube", "WhatsApp", "Camara"))
    assertTrue(grammar.startsWith("["))
    assertTrue(grammar.endsWith("]"))
    assertTrue(grammar.contains("\"ir atras\""))
    assertTrue(grammar.contains("\"quiero ir atras\""))
    assertTrue(grammar.contains("\"abre youtube\""))
    assertTrue(grammar.contains("\"quiero abre whatsapp\""))
    assertTrue(grammar.contains("\"[unk]\""))
  }

  @Test
  fun jsonDecoderParsesWordsConfidencesAndPartial() {
    val json =
      """
      {
        "result": [
          {"conf": 0.94, "end": 0.45, "start": 0.12, "word": "abre"},
          {"conf": 0.89, "end": 0.98, "start": 0.48, "word": "youtube"}
        ],
        "text": "abre youtube"
      }
      """
        .trimIndent()

    val decoded = VoiceJsonDecoder.decodeFinalResult(json)
    assertEquals("abre youtube", decoded.text)
    assertEquals(2, decoded.words.size)
    assertEquals("abre", decoded.words[0].word)
    assertEquals(0.94f, decoded.words[0].confidence, 0.001f)
    assertEquals("youtube", decoded.words[1].word)
    assertEquals(0.89f, decoded.words[1].confidence, 0.001f)

    assertEquals("ir atras", VoiceJsonDecoder.decodePartialText("""{"partial":"ir atras"}"""))
    assertEquals("", VoiceJsonDecoder.decodeFinalResult(null).text)
  }

  @Test
  fun parserExecutesSystemNavigationAndAppLaunchAndProtectsSpeakerAudio() {
    val backPayload =
      VoiceRecognitionPayload(
        text = "ir atrás",
        words =
          listOf(
            VoiceWordToken("ir", 0.91f, 0.1f, 0.25f),
            VoiceWordToken("atrás", 0.93f, 0.25f, 0.55f),
          ),
      )

    // Quiet room: direct command succeeds under ADAPTIVE_SPEAKER_GUARD
    val quietDecision =
      VoiceCommandParser.evaluate(
        payload = backPayload,
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 650L,
      )
    assertTrue(quietDecision is VoiceParseDecision.Accepted)
    assertEquals(
      VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_BACK),
      (quietDecision as VoiceParseDecision.Accepted).intent.target,
    )

    // Speaker video/audio playing without headphones: direct command without "quiero" MUST be rejected
    val speakerDirectRejected =
      VoiceCommandParser.evaluate(
        payload = backPayload,
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = true,
        hasHeadphones = false,
        continuousSpeechMs = 650L,
      )
    assertTrue(speakerDirectRejected is VoiceParseDecision.Rejected)

    // Same speaker scenario WITH headphones: user wears headphones, direct command allowed!
    val headphoneDirectAccepted =
      VoiceCommandParser.evaluate(
        payload = backPayload,
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = true,
        hasHeadphones = true,
        continuousSpeechMs = 650L,
      )
    assertTrue(headphoneDirectAccepted is VoiceParseDecision.Accepted)

    // Speaker playing without headphones WITH wake word "quiero" + high confidence: ACCEPTED!
    val wakePayload =
      VoiceRecognitionPayload(
        text = "quiero abre youtube",
        words =
          listOf(
            VoiceWordToken("quiero", 0.92f, 0.1f, 0.4f),
            VoiceWordToken("abre", 0.95f, 0.4f, 0.7f),
            VoiceWordToken("youtube", 0.90f, 0.7f, 1.1f),
          ),
      )
    val speakerWakeAccepted =
      VoiceCommandParser.evaluate(
        payload = wakePayload,
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = true,
        hasHeadphones = false,
        continuousSpeechMs = 1100L,
      )
    assertTrue(speakerWakeAccepted is VoiceParseDecision.Accepted)
    val intent = (speakerWakeAccepted as VoiceParseDecision.Accepted).intent
    assertTrue(intent.usedWakeWord)
    assertEquals(VoiceActionTarget.LaunchAppQuery("youtube"), intent.target)
  }

  @Test
  fun parserRejectsUnkLowConfidenceSustainedMonologueAndMapsWandModes() {
    val unkDecision =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("abre [unk]"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 800L,
      )
    assertTrue(unkDecision is VoiceParseDecision.Rejected)

    val lowConfDecision =
      VoiceCommandParser.evaluate(
        payload =
          VoiceRecognitionPayload(
            text = "ir atrás",
            words = listOf(VoiceWordToken("ir", 0.42f, 0f, 0.2f), VoiceWordToken("atras", 0.50f, 0.2f, 0.4f)),
          ),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 500L,
      )
    assertTrue(lowConfDecision is VoiceParseDecision.Rejected)

    val monologueDecision =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("menú principal"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 3400L,
      )
    assertTrue(monologueDecision is VoiceParseDecision.Rejected)

    val wandDecision =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("solo puntero"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 700L,
      )
    assertTrue(wandDecision is VoiceParseDecision.Accepted)
    assertEquals(
      VoiceActionTarget.SetWandMode(WandPointerMode.ALWAYS_ON),
      (wandDecision as VoiceParseDecision.Accepted).intent.target,
    )

    val noisyBackDecision =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("[unk] para atrás [unk]"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 600L,
      )
    assertTrue(noisyBackDecision is VoiceParseDecision.Accepted)
    assertEquals(
      VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_BACK),
      (noisyBackDecision as VoiceParseDecision.Accepted).intent.target,
    )

    val naturalBackDecision =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("a tras"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 500L,
      )
    assertTrue(naturalBackDecision is VoiceParseDecision.Accepted)
    assertEquals(
      VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_BACK),
      (naturalBackDecision as VoiceParseDecision.Accepted).intent.target,
    )

    val openWaArticleDecision =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("abre el whatsapp"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 650L,
      )
    assertTrue(openWaArticleDecision is VoiceParseDecision.Accepted)
    assertEquals(
      VoiceActionTarget.LaunchAppQuery("whatsapp"),
      (openWaArticleDecision as VoiceParseDecision.Accepted).intent.target,
    )

    assertTrue(VoiceCommandParser.isPrefixOnly("quiero"))
    assertTrue(VoiceCommandParser.isPrefixOnly("quiero que"))
    assertTrue(VoiceCommandParser.isPrefixOnly("abre"))
    assertFalse(VoiceCommandParser.isPrefixOnly("quiero", allowWakeOnlyStitch = false))
    assertFalse(VoiceCommandParser.isPrefixOnly("abre", allowWakeOnlyStitch = false))
    assertFalse(VoiceCommandParser.isPrefixOnly("no quiero"))
    assertFalse(VoiceCommandParser.isPrefixOnly("ir atras"))
  }

  @Test
  fun appLaunchMatcherResolvesAliasesTyposAndIgnoresUnrelated() {
    val candidates =
      listOf(
        InstalledAppCandidate(
          packageName = "com.google.android.youtube",
          activityName = "com.google.android.youtube.HomeActivity",
          displayLabel = "YouTube",
          normalizedLabel = "youtube",
          spokenAliases = AppLaunchMatcher.aliasesFor("com.google.android.youtube", "youtube"),
          isSystemApp = false,
        ),
        InstalledAppCandidate(
          packageName = "com.whatsapp",
          activityName = "com.whatsapp.Main",
          displayLabel = "WhatsApp",
          normalizedLabel = "whatsapp",
          spokenAliases = AppLaunchMatcher.aliasesFor("com.whatsapp", "whatsapp"),
          isSystemApp = false,
        ),
        InstalledAppCandidate(
          packageName = "com.spotify.music",
          activityName = "com.spotify.music.MainActivity",
          displayLabel = "Spotify",
          normalizedLabel = "spotify",
          spokenAliases = AppLaunchMatcher.aliasesFor("com.spotify.music", "spotify"),
          isSystemApp = false,
        ),
        InstalledAppCandidate(
          packageName = "com.google.android.apps.photos",
          activityName = "com.google.android.apps.photos.HomeActivity",
          displayLabel = "Google Fotos",
          normalizedLabel = "google fotos",
          spokenAliases = AppLaunchMatcher.aliasesFor("com.google.android.apps.photos", "google fotos"),
          isSystemApp = true,
        ),
        InstalledAppCandidate(
          packageName = "com.twitter.android",
          activityName = "com.twitter.android.StartActivity",
          displayLabel = "X",
          normalizedLabel = "x",
          spokenAliases = AppLaunchMatcher.aliasesFor("com.twitter.android", "x"),
          isSystemApp = false,
        ),
      )

    assertEquals("com.google.android.youtube", AppLaunchMatcher.findBestMatch("yutub", candidates)?.candidate?.packageName)
    assertEquals("com.whatsapp", AppLaunchMatcher.findBestMatch("wasap", candidates)?.candidate?.packageName)
    assertEquals("com.whatsapp", AppLaunchMatcher.findBestMatch("el guasap", candidates)?.candidate?.packageName)
    assertEquals("com.spotify.music", AppLaunchMatcher.findBestMatch("espotifai", candidates)?.candidate?.packageName)
    assertEquals("com.google.android.youtube", AppLaunchMatcher.findBestMatch("youtbe", candidates)?.candidate?.packageName)
    assertEquals("com.google.android.apps.photos", AppLaunchMatcher.findBestMatch("fotos", candidates)?.candidate?.packageName)
    assertEquals("com.twitter.android", AppLaunchMatcher.findBestMatch("x", candidates)?.candidate?.packageName)
    assertNull(AppLaunchMatcher.findBestMatch("calculadira x", candidates))
  }

  @Test
  fun preVadGateSkipsSilenceFeedsSpeechAndFlushesAfterHangover() {
    val gate = PreVadGate(minThresholdRms = 260f, hangoverMs = 700L)
    val silence = ShortArray(1600) { 12 }
    // Generate speech-band ~450 Hz sine wave with RMS > 2000 (ZCR ~ 0.056)
    val speech =
      ShortArray(1600) { i ->
        (4500.0 * sin(2.0 * PI * 450.0 * i / 16000.0)).toInt().toShort()
      }

    val s1 = gate.analyzeChunk(silence, silence.size, nowElapsedMs = 1000L)
    assertFalse(s1.shouldFeedRecognizer)
    assertFalse(s1.flushUtterance)

    val v1 = gate.analyzeChunk(speech, speech.size, nowElapsedMs = 1100L)
    assertTrue(v1.shouldFeedRecognizer)
    assertTrue(v1.isSpeechActive)

    val h1 = gate.analyzeChunk(silence, silence.size, nowElapsedMs = 1500L)
    assertTrue(h1.shouldFeedRecognizer)
    assertFalse(h1.flushUtterance)

    val flush = gate.analyzeChunk(silence, silence.size, nowElapsedMs = 2000L)
    assertFalse(flush.shouldFeedRecognizer)
    assertTrue(flush.flushUtterance)
    assertFalse(flush.isSpeechActive)
  }

  @Test
  fun voiceModelManagerValidatesArchivesAndRejectsMaliciousOrHtml() {
    val tmpDir = java.nio.file.Files.createTempDirectory("vosk_test_").toFile()
    try {
      // 1. Valid archive with top-level folder wrapper
      val validZip = File(tmpDir, "valid.zip")
      ZipOutputStream(FileOutputStream(validZip)).use { zos ->
        listOf(
          "vosk-model-small-es-0.42/am/final.mdl" to ByteArray(256) { 7 },
          "vosk-model-small-es-0.42/conf/mfcc.conf" to "--use-energy=false\n".toByteArray(),
          "vosk-model-small-es-0.42/graph/HCLr.fst" to ByteArray(64) { 1 },
          "vosk-model-small-es-0.42/graph/Gr.fst" to ByteArray(64) { 2 },
        ).forEach { (name, data) ->
          zos.putNextEntry(ZipEntry(name))
          zos.write(data)
          zos.closeEntry()
        }
      }
      val destOk = File(tmpDir, "out_ok")
      val okResult = VoiceModelManager.extractAndValidateZip(validZip, destOk)
      assertTrue(okResult.errorReason ?: "valid expected", okResult.valid)
      assertTrue(File(destOk, "am/final.mdl").isFile)
      assertTrue(File(destOk, "graph/HCLr.fst").isFile)

      // 2. HTML captive portal masquerading as zip
      val htmlFile = File(tmpDir, "portal.zip")
      htmlFile.writeText("<html><body>Captive Portal Login</body></html>")
      val htmlRes = VoiceModelManager.extractAndValidateZip(htmlFile, File(tmpDir, "out_html"))
      assertFalse(htmlRes.valid)

      // 3. Zip-Slip path traversal
      val slipZip = File(tmpDir, "slip.zip")
      ZipOutputStream(FileOutputStream(slipZip)).use { zos ->
        zos.putNextEntry(ZipEntry("../../evil.sh"))
        zos.write("rm -rf".toByteArray())
        zos.closeEntry()
      }
      val slipRes = VoiceModelManager.extractAndValidateZip(slipZip, File(tmpDir, "out_slip"))
      assertFalse(slipRes.valid)

      // 4. Incomplete archive missing am/final.mdl
      val missingMdlZip = File(tmpDir, "incomplete.zip")
      ZipOutputStream(FileOutputStream(missingMdlZip)).use { zos ->
        zos.putNextEntry(ZipEntry("conf/mfcc.conf"))
        zos.write("--sample-frequency=16000\n".toByteArray())
        zos.closeEntry()
      }
      val incRes = VoiceModelManager.extractAndValidateZip(missingMdlZip, File(tmpDir, "out_inc"))
      assertFalse(incRes.valid)
    } finally {
      tmpDir.deleteRecursively()
    }
  }

  @Test
  fun preferencesRepositoryPersistsVoiceSettingsAndExecutorRecordsAppLaunch() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val repo = GesturePreferencesRepository(context)

    try {
      val t1 = repo.cacheVoiceControlEnabledFast(true)
      val t2 = repo.cacheVoiceProtectionModeFast(VoiceProtectionMode.ALWAYS_WAKE_WORD)
      assertTrue(repo.setVoiceControlEnabled(true, t1))
      assertTrue(repo.setVoiceProtectionMode(VoiceProtectionMode.ALWAYS_WAKE_WORD, t2))

      val snapshot = repo.readInitialSnapshot()
      assertTrue(snapshot.calibration.enableVoiceControl)
      assertEquals(VoiceProtectionMode.ALWAYS_WAKE_WORD, snapshot.calibration.voiceProtectionMode)

      DeviceActionExecutor.clearBufferedEventsForTest()
      val hapticBefore = DeviceActionExecutor.lastHapticExecutedElapsedMs()
      val intent = Intent(Intent.ACTION_MAIN).apply { setPackage("com.example.demo") }
      val event =
        DeviceActionExecutor.executeLaunchApp(
          context = context,
          appLabel = "DemoApp",
          launchIntent = intent,
          confidence = 0.93f,
          hapticEnabled = false,
        )
      assertEquals(DeviceAction.LAUNCH_APP, event.action)
      assertEquals(DetectionSource.VOSK_VOICE, event.source)
      assertNotNull(event.gestureLabel)
      assertTrue(event.gestureLabel.contains("DemoApp"))
      assertEquals(
        "Silent action without hapticEnabled must NOT bump lastHapticExecutedElapsedMs",
        hapticBefore,
        DeviceActionExecutor.lastHapticExecutedElapsedMs(),
      )
    } finally {
      repo.resetDefaults()
    }
  }

  @Test
  fun detectorCoordinatorAutoDownloadsVoiceModelOnFirstInitAlongsideHandModel() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    DetectorCoordinator.shutdown(context)
    VoiceModelManager.deleteLocalModel(context)

    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
      val largeMdl = ByteArray(520_000) { 7 }
      listOf(
        "vosk-model-small-es-0.42/am/final.mdl" to largeMdl,
        "vosk-model-small-es-0.42/conf/mfcc.conf" to "--use-energy=false\n".toByteArray(),
        "vosk-model-small-es-0.42/graph/HCLr.fst" to ByteArray(256) { 1 },
        "vosk-model-small-es-0.42/graph/Gr.fst" to ByteArray(256) { 2 },
      ).forEach { (name, data) ->
        zos.putNextEntry(ZipEntry(name))
        zos.write(data)
        zos.closeEntry()
      }
    }
    val zipBytes = baos.toByteArray()

    val server = ServerSocket(0).apply { soTimeout = 5000 }
    val serverThread =
      thread(start = true, isDaemon = true) {
        runCatching {
          server.accept().use { socket ->
            val reader = socket.getInputStream().bufferedReader()
            while (true) {
              val line = reader.readLine() ?: break
              if (line.isEmpty()) break
            }
            val headers =
              "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/zip\r\n" +
                "Content-Length: ${zipBytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().apply {
              write(headers.toByteArray(Charsets.US_ASCII))
              write(zipBytes)
              flush()
            }
          }
        }
      }

    try {
      VoiceModelManager.modelUrlsOverride =
        listOf("http://127.0.0.1:${server.localPort}/vosk-model-small-es-0.42.zip")
      HandModelManager.modelUrlsOverride = emptyList()

      DetectorCoordinator.ensureInitialized(context)

      val deadline = System.currentTimeMillis() + 5000L
      while (VoiceModelManager.state.value !is VoiceModelState.Ready &&
        System.currentTimeMillis() < deadline
      ) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(30L)
      }

      assertTrue(
        "DetectorCoordinator.ensureInitialized must auto-download Vosk voice model on first open; got=${VoiceModelManager.state.value}",
        VoiceModelManager.state.value is VoiceModelState.Ready,
      )
      assertTrue(VoiceModelManager.hasUsableModel(context))
    } finally {
      VoiceModelManager.modelUrlsOverride = null
      HandModelManager.modelUrlsOverride = null
      runCatching { server.close() }
      serverThread.join(1000L)
      DetectorCoordinator.shutdown(context)
      VoiceModelManager.deleteLocalModel(context)
    }
  }

  @Test
  fun detectorScreenExposesQuickVoiceToggleControlesCardAndAuthWifiPolicyForBothModels() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val app = context.applicationContext as Application
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    var voiceToggledTo: Boolean? = null
    composeTestRule.setContent {
      GestoCamTheme(darkTheme = true) {
        DetectorScreen(
          uiState =
            MainUiState(
              isStateHydrated = true,
              isDetectorActive = false,
              isAccessibilityEnabled = true,
              handModelState = HandModelState.Ready("Descargado", 7_800_000L),
              voiceModelState = VoiceModelState.Downloading(0.42f),
              voiceControlEnabled = false,
            ),
          isWideLayout = false,
          suppressAutoStart = true,
          onStartDetector = {},
          onStopDetector = {},
          onToggleSoftPause = {},
          onToggleBackground = {},
          onDownloadHandModel = {},
          onToggleVoiceControl = { voiceToggledTo = it },
        )
      }
    }
    composeTestRule.waitForIdle()

    // Quick voice button and HUD download mic indicator are visible directly on Camera screen
    composeTestRule.onNodeWithTag("hud_voice_mic_icon").assertIsDisplayed()
    composeTestRule.onNodeWithTag("quick_voice_toggle_button").assertIsDisplayed().performClick()
    assertEquals(true, voiceToggledTo)

    // Controles tab exposes VoiceControlCard + switch alongside wand & background
    composeTestRule.onNodeWithTag("nav_tab_controls").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("background_service_switch").assertIsDisplayed()
    composeTestRule.onNodeWithTag("wand_pointer_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("voice_control_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("voice_control_switch").performScrollTo().assertIsDisplayed()

    // Autorizacion tab exposes mic, voice model, AND keeps wifi_only_model_switch visible while voice downloads
    composeTestRule.onNodeWithTag("nav_tab_auth").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_microphone_row").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_voice_model_row").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("wifi_only_model_switch").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun parserMapsInAppNavigationDetectorControlAndPreservesCameraAppLaunch() {
    fun eval(phrase: String): VoiceActionTarget {
      val res =
        VoiceCommandParser.evaluate(
          payload = VoiceRecognitionPayload(phrase),
          protectionMode = VoiceProtectionMode.DIRECT,
          isSpeakerMediaPlaying = false,
          hasHeadphones = false,
          continuousSpeechMs = 650L,
        )
      assertTrue("Expected Accepted for '$phrase' but got $res", res is VoiceParseDecision.Accepted)
      return (res as VoiceParseDecision.Accepted).intent.target
    }

    assertEquals(VoiceActionTarget.NavigateTab(VoiceTabTarget.CONTROLS), eval("abre controles"))
    assertEquals(VoiceActionTarget.NavigateTab(VoiceTabTarget.CONTROLS), eval("controles"))
    assertEquals(VoiceActionTarget.NavigateTab(VoiceTabTarget.GUIDE), eval("abre guia"))
    assertEquals(VoiceActionTarget.NavigateTab(VoiceTabTarget.AUTH), eval("autorizacion"))
    assertEquals(VoiceActionTarget.NavigateTab(VoiceTabTarget.CAMERA), eval("cerrar panel"))

    assertEquals(VoiceActionTarget.ControlDetector(VoiceDetectorCommand.PAUSE), eval("pausar camara"))
    assertEquals(VoiceActionTarget.ControlDetector(VoiceDetectorCommand.RESUME), eval("reanudar camara"))
    assertEquals(VoiceActionTarget.ControlDetector(VoiceDetectorCommand.START), eval("iniciar camara"))
    assertEquals(VoiceActionTarget.ControlDetector(VoiceDetectorCommand.STOP), eval("apagar camara"))

    // Opening the phone Camera app still resolves to LaunchAppQuery("camara")
    assertEquals(VoiceActionTarget.LaunchAppQuery("camara"), eval("abre camara"))
    assertEquals(
      VoiceActionTarget.ControlDetector(VoiceDetectorCommand.PAUSE),
      eval("pausar detector"),
    )
  }

  @Test
  fun launchAppFromBackgroundWithoutAccessibilityRejectsHonestlyAndPlaybackGuardResets() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val intent = Intent(Intent.ACTION_MAIN).apply { setPackage("com.example.demo") }
    val bgRejected =
      DeviceActionExecutor.executeLaunchApp(
        context = context,
        appLabel = "DemoApp",
        launchIntent = intent,
        confidence = 0.91f,
        hapticEnabled = false,
        allowDirectStartFallback = false,
      )
    assertFalse(bgRejected.executedGlobally)
    assertEquals(ActionLifecycleState.REJECTED, bgRejected.lifecycleState)

    val guard = VoicePlaybackGuard(context)
    guard.start()
    guard.stop()
    val snap = guard.currentSnapshot()
    assertFalse(snap.isMediaPlaying)
    assertFalse(snap.hasHeadphonesConnected)
  }

  @Test
  fun detectorScreenShowsVoiceMicWithoutCameraAndDisplaysRuntimeVoiceError() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val app = context.applicationContext as Application
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    composeTestRule.setContent {
      GestoCamTheme(darkTheme = true) {
        DetectorScreen(
          uiState =
            MainUiState(
              isStateHydrated = true,
              isDetectorActive = false,
              isAccessibilityEnabled = true,
              handModelState = HandModelState.Ready("Descargado", 7_800_000L),
              voiceModelState = VoiceModelState.Ready("Listo", 39_000_000L),
              voiceControlEnabled = true,
              telemetry =
                DetectorTelemetry(
                  isVoiceEnabled = true,
                  isVoiceListening = true,
                  voiceErrorMessage = "Micrófono sin audio (bloqueado o silenciado)",
                ),
            ),
          isWideLayout = false,
          suppressAutoStart = true,
          onStartDetector = {},
          onStopDetector = {},
          onToggleSoftPause = {},
          onToggleBackground = {},
          onDownloadHandModel = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("hud_voice_mic_icon").assertIsDisplayed()
    composeTestRule.onNodeWithTag("hud_voice_error_pill").assertIsDisplayed()
    composeTestRule.onNodeWithText("Voz (revisar)").assertIsDisplayed()
    composeTestRule.onNodeWithTag("nav_tab_controls").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("voice_control_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Micrófono sin audio (bloqueado o silenciado)").assertIsDisplayed()
  }

  @Test
  fun detectorScreenShowsLiveHearingLabelWhenVoiceSpeechIsActive() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val app = context.applicationContext as Application
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    composeTestRule.setContent {
      GestoCamTheme(darkTheme = true) {
        DetectorScreen(
          uiState =
            MainUiState(
              isStateHydrated = true,
              isDetectorActive = true,
              isAccessibilityEnabled = true,
              handModelState = HandModelState.Ready("Descargado", 7_800_000L),
              voiceModelState = VoiceModelState.Ready("Listo", 39_000_000L),
              voiceControlEnabled = true,
              telemetry =
                DetectorTelemetry(
                  isVoiceEnabled = true,
                  isVoiceListening = true,
                  isVoiceSpeechActive = true,
                ),
            ),
          isWideLayout = false,
          suppressAutoStart = true,
          onStartDetector = {},
          onStopDetector = {},
          onToggleSoftPause = {},
          onToggleBackground = {},
          onDownloadHandModel = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("hud_voice_speech_label").assertIsDisplayed()
    composeTestRule.onNodeWithText("Oyendo…").assertIsDisplayed()
  }

  @Test
  fun preVadGateHandlesDcBiasAndSoftHandsFreeSpeechWithoutFloorPoisoning() {
    val gate = PreVadGate()
    // Simulate DC-biased (+220 units) soft hands-free speech (~110 RMS AC component)
    val dcBiasedSpeech =
      ShortArray(1600) { i ->
        (220.0 + 160.0 * sin(2.0 * PI * 360.0 * i / 16000.0)).toInt().toShort()
      }
    val nearThresholdNoise =
      ShortArray(1600) { i ->
        (220.0 + 110.0 * sin(2.0 * PI * 360.0 * i / 16000.0)).toInt().toShort()
      }

    // Sub-threshold DC-biased ambient frames must NOT poison the adaptive floor
    for (t in 1..15) {
      val idle = gate.analyzeChunk(nearThresholdNoise, nearThresholdNoise.size, nowElapsedMs = t * 100L)
      assertFalse(idle.shouldFeedRecognizer)
    }

    val spoken = gate.analyzeChunk(dcBiasedSpeech, dcBiasedSpeech.size, nowElapsedMs = 1700L)
    assertTrue("DC-biased soft speech must pass PreVadGate", spoken.shouldFeedRecognizer)
    assertTrue(spoken.isSpeechActive)
  }

  @Test
  fun parserAcceptsNaturalFillerAndArticleSpanishPhrasings() {
    val backWithFiller =
      VoiceCommandParser.evaluate(
        payload =
          VoiceRecognitionPayload(
            text = "y atras",
            words = listOf(VoiceWordToken("y", 0.31f, 0f, 0.1f), VoiceWordToken("atras", 0.52f, 0.1f, 0.4f)),
          ),
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 450L,
      )
    assertTrue(backWithFiller is VoiceParseDecision.Accepted)
    assertEquals(
      VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_BACK),
      (backWithFiller as VoiceParseDecision.Accepted).intent.target,
    )

    val naturalPhrases =
      listOf(
        "bajar la pagina" to VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SCROLL_DOWN),
        "ver apps abiertas" to VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_RECENTS),
        "subir el volumen" to VoiceActionTarget.SystemAction(DeviceAction.VOLUME_UP),
        "abre las notificaciones" to VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_NOTIFICATIONS),
        "quiero que vayas atras" to VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_BACK),
        "yo quiero hacer una captura" to VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_SCREENSHOT),
        "quiero ver youtube" to VoiceActionTarget.LaunchAppQuery("youtube"),
        "porfa baja la pagina vale" to VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SCROLL_DOWN),
      )
    for ((phrase, expectedTarget) in naturalPhrases) {
      val decision =
        VoiceCommandParser.evaluate(
          payload = VoiceRecognitionPayload(phrase),
          protectionMode = VoiceProtectionMode.DIRECT,
          isSpeakerMediaPlaying = false,
          hasHeadphones = false,
          continuousSpeechMs = 600L,
        )
      assertTrue("Expected Accepted for '$phrase'", decision is VoiceParseDecision.Accepted)
      assertEquals(expectedTarget, (decision as VoiceParseDecision.Accepted).intent.target)
    }

    // Negated "no quiero ..." / "ni quiero ..." MUST NOT trigger wake word
    for (negated in listOf("no quiero ir atras", "ni quiero abrir youtube", "tampoco quiero bajar")) {
      val negRes =
        VoiceCommandParser.evaluate(
          payload = VoiceRecognitionPayload(negated),
          protectionMode = VoiceProtectionMode.ALWAYS_WAKE_WORD,
          isSpeakerMediaPlaying = false,
          hasHeadphones = false,
          continuousSpeechMs = 600L,
        )
      assertTrue("Expected Rejected for '$negated'", negRes is VoiceParseDecision.Rejected)
    }

    // 3+ word noisy tolerance: one soft token (0.26f) accepted when mean >= 0.60f in quiet ambient
    val multiWordNoisy =
      VoiceCommandParser.evaluate(
        payload =
          VoiceRecognitionPayload(
            text = "quiero abrir youtube",
            words =
              listOf(
                VoiceWordToken("quiero", 0.88f, 0f, 0.2f),
                VoiceWordToken("abrir", 0.26f, 0.2f, 0.4f),
                VoiceWordToken("youtube", 0.84f, 0.4f, 0.8f),
              ),
          ),
        protectionMode = VoiceProtectionMode.ALWAYS_WAKE_WORD,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 900L,
      )
    assertTrue(multiWordNoisy is VoiceParseDecision.Accepted)
    assertEquals(
      VoiceActionTarget.LaunchAppQuery("youtube"),
      (multiWordNoisy as VoiceParseDecision.Accepted).intent.target,
    )
  }

  @Test
  fun preVadGateAttenuatesLowFrequencyRumbleAndPreventsFloorPoisoningOnRecalibrate() {
    val gate = PreVadGate()
    val quiet = ShortArray(1600) { i -> (35.0 * sin(2.0 * PI * 300.0 * i / 16000.0)).toInt().toShort() }
    gate.analyzeChunk(quiet, quiet.size, nowElapsedMs = 100L)

    // 55 Hz low-frequency rumble should be heavily attenuated by ~95 Hz HPF
    val rumble55Hz =
      ShortArray(1600) { i -> (140.0 * sin(2.0 * PI * 55.0 * i / 16000.0)).toInt().toShort() }
    val rumbleStep = gate.analyzeChunk(rumble55Hz, rumble55Hz.size, nowElapsedMs = 200L)
    assertFalse(rumbleStep.shouldFeedRecognizer)
    assertTrue("Expected HPF rumble attenuation < 90 RMS, got ${rumbleStep.rms}", rumbleStep.rms < 90f)

    // Recalibrating after loud speech peak must NOT poison floor above soft speech
    gate.recalibrateFloor(steadyRms = 12000f)
    val softSpeech =
      ShortArray(1600) { i -> (180.0 * sin(2.0 * PI * 360.0 * i / 16000.0)).toInt().toShort() }
    val after = gate.analyzeChunk(softSpeech, softSpeech.size, nowElapsedMs = 400L)
    assertTrue("Soft speech must still trigger after recalibrateFloor spike", after.shouldFeedRecognizer)
  }

  @Test
  fun parserRejectsBareCerrarAndEstoWakeWordUnderSpeakerGuard() {
    val guardedWithEsto =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("esto ir atras"),
        protectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
        isSpeakerMediaPlaying = true,
        hasHeadphones = false,
        continuousSpeechMs = 650L,
      )
    assertTrue("Expected Rejected for 'esto ir atras' under speaker guard", guardedWithEsto is VoiceParseDecision.Rejected)

    val bareCerrar =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("cerrar"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 650L,
      )
    assertTrue("Expected Rejected for bare 'cerrar'", bareCerrar is VoiceParseDecision.Rejected)

    val bareCierra =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("cierra"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 650L,
      )
    assertTrue("Expected Rejected for bare 'cierra'", bareCierra is VoiceParseDecision.Rejected)

    val explicitPanelClose =
      VoiceCommandParser.evaluate(
        payload = VoiceRecognitionPayload("cerrar panel"),
        protectionMode = VoiceProtectionMode.DIRECT,
        isSpeakerMediaPlaying = false,
        hasHeadphones = false,
        continuousSpeechMs = 650L,
      )
    assertTrue(explicitPanelClose is VoiceParseDecision.Accepted)
  }

  @Test
  fun coordinatorTryHandleInAppBackAndRuntimeVoiceErrorRecoveryWorkSafely() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    DetectorCoordinator.shutdown(context)
    HandModelManager.modelUrlsOverride = emptyList()
    VoiceModelManager.modelUrlsOverride = emptyList()
    DetectorCoordinator.ensureInitialized(context)

    val owner =
      object : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.STARTED }
        override val lifecycle: Lifecycle
          get() = registry
      }
    var backHandledCount = 0
    val token =
      DetectorCoordinator.registerVoiceUiHandlers(
        onNavigateTab = { true },
        onControlDetector = { true },
        onBackIfSheetOpen = {
          backHandledCount++
          true
        },
      )

    try {
      DetectorCoordinator.attachUiLifecycle(context, owner)
      DetectorCoordinator.setUiSheetOpen(false)
      assertFalse(DetectorCoordinator.tryHandleInAppBack())

      DetectorCoordinator.setUiSheetOpen(true)
      assertTrue(DetectorCoordinator.tryHandleInAppBack())
      assertEquals(1, backHandledCount)

      owner.registry.currentState = Lifecycle.State.CREATED
      assertFalse(DetectorCoordinator.tryHandleInAppBack())

      val bgMsg = "Voz pausada en segundo plano (abre GestoCam para reactivar)"
      DetectorCoordinator.reportVoiceRuntimeError(bgMsg)
      assertEquals(bgMsg, DetectorCoordinator.telemetry.value.voiceErrorMessage)

      owner.registry.currentState = Lifecycle.State.STARTED
      assertNull(DetectorCoordinator.telemetry.value.voiceErrorMessage)
    } finally {
      DetectorCoordinator.reportVoiceRuntimeError(null)
      DetectorCoordinator.setUiSheetOpen(false)
      DetectorCoordinator.unregisterVoiceUiHandlers(token)
      owner.registry.currentState = Lifecycle.State.DESTROYED
      DetectorCoordinator.shutdown(context)
      HandModelManager.modelUrlsOverride = null
      VoiceModelManager.modelUrlsOverride = null
      HandModelManager.deleteLocalModel(context)
      VoiceModelManager.deleteLocalModel(context)
    }
  }

  private fun buildSyntheticVoiceZipBytes(mdlSizeBytes: Int = 120_000): ByteArray {
    val mdlPayload = ByteArray(mdlSizeBytes) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
      val entries =
        listOf(
          "vosk-model-small-es-0.42/am/final.mdl" to mdlPayload,
          "vosk-model-small-es-0.42/conf/mfcc.conf" to "--use-energy=false\n".toByteArray(),
          "vosk-model-small-es-0.42/graph/HCLr.fst" to ByteArray(512) { 1 },
          "vosk-model-small-es-0.42/graph/Gr.fst" to ByteArray(512) { 2 },
        )
      entries.forEach { (name, data) ->
        zos.putNextEntry(ZipEntry(name))
        zos.write(data)
        zos.closeEntry()
      }
    }
    return baos.toByteArray()
  }

  @Test
  fun voiceModelManagerResumesAt78PercentViaRangeAndReportsProgressPast78Percent() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Application>()
    VoiceModelManager.deleteLocalModel(context)
    VoiceModelManager.setWifiOnlyPolicy(context, false)

    val zipBytes = buildSyntheticVoiceZipBytes(mdlSizeBytes = 140_000)
    val cutOffset = (zipBytes.size * 78) / 100
    val capturedRequests = java.util.Collections.synchronizedList(mutableListOf<String>())
    val observedProgress = java.util.Collections.synchronizedList(mutableListOf<Float>())

    val server = ServerSocket(0).apply { soTimeout = 5000 }
    val serverThread =
      thread(start = true, isDaemon = true) {
        repeat(2) { attempt ->
          runCatching {
            server.accept().use { socket ->
              val reader = socket.getInputStream().bufferedReader()
              val req = StringBuilder()
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                req.append(line).append('\n')
              }
              capturedRequests.add(req.toString())
              if (attempt == 0) {
                val headers =
                  "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/zip\r\n" +
                    "ETag: \"vosk-es-042\"\r\n" +
                    "Accept-Ranges: bytes\r\n" +
                    "Content-Length: ${zipBytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                socket.getOutputStream().apply {
                  write(headers.toByteArray(Charsets.US_ASCII))
                  write(zipBytes, 0, cutOffset)
                  flush()
                }
              } else {
                val remaining = zipBytes.size - cutOffset
                val headers =
                  "HTTP/1.1 206 Partial Content\r\n" +
                    "Content-Type: application/zip\r\n" +
                    "ETag: \"vosk-es-042\"\r\n" +
                    "Content-Range: bytes $cutOffset-${zipBytes.size - 1}/${zipBytes.size}\r\n" +
                    "Content-Length: $remaining\r\n" +
                    "Connection: close\r\n\r\n"
                socket.getOutputStream().apply {
                  write(headers.toByteArray(Charsets.US_ASCII))
                  write(zipBytes, cutOffset, remaining)
                  flush()
                }
              }
            }
          }
        }
      }

    val collectorJob =
      kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
        VoiceModelManager.state.collect { st ->
          if (st is VoiceModelState.Downloading) {
            observedProgress.add(st.progress)
          }
        }
      }

    try {
      VoiceModelManager.modelUrlsOverride =
        listOf("http://127.0.0.1:${server.localPort}/vosk-model-small-es-0.42.zip")
      VoiceModelManager.downloadOfficialModel(
        context = context,
        forceRestart = true,
        bypassWifiOnly = true,
      )

      assertTrue(
        "VoiceModelManager must auto-resume past 78% cut and finish Ready; got=${VoiceModelManager.state.value}",
        VoiceModelManager.state.value is VoiceModelState.Ready,
      )
      assertTrue(VoiceModelManager.hasUsableModel(context))
      assertEquals(2, capturedRequests.size)
      assertTrue(
        "Retry request must include Range header starting at $cutOffset; got=${capturedRequests[1]}",
        capturedRequests[1].contains("Range: bytes=$cutOffset-"),
      )
      assertTrue(
        "Retry request must include If-Range ETag; got=${capturedRequests[1]}",
        capturedRequests[1].contains("If-Range: \"vosk-es-042\""),
      )
      assertTrue(
        "Progress must smoothly exceed 0.78f; max=${observedProgress.maxOrNull()}",
        (observedProgress.maxOrNull() ?: 0f) > 0.78f,
      )
    } finally {
      collectorJob.cancel()
      VoiceModelManager.modelUrlsOverride = null
      VoiceModelManager.expectedSha256ByUrlOverride = null
      runCatching { server.close() }
      serverThread.join(1000L)
      VoiceModelManager.deleteLocalModel(context)
    }
  }

  @Test
  fun voiceModelManagerFallsBackAcrossFailedMirrorsAndBadSha256AndRetainsValidPartial() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Application>()
    VoiceModelManager.deleteLocalModel(context)
    VoiceModelManager.setWifiOnlyPolicy(context, false)

    val validZip = buildSyntheticVoiceZipBytes(mdlSizeBytes = 90_000)
    val tempShaFile = File(context.cacheDir, "expected_voice_sha_test.zip")
    val expectedSha =
      try {
        tempShaFile.writeBytes(validZip)
        com.aistudio.gestocam.vnxrkq.vision.TaskArchiveValidator.computeSha256Hex(tempShaFile)!!
      } finally {
        tempShaFile.delete()
      }

    val voiceBaseDir = File(context.applicationContext.filesDir, "voice_models").apply { mkdirs() }
    val validPart = File(voiceBaseDir, "${VoiceModelManager.MODEL_NAME}.zip.dl.part")
    val validPartMeta = File(voiceBaseDir, "${VoiceModelManager.MODEL_NAME}.zip.dl.part.meta")
    validPart.writeBytes(ByteArray(4096))
    validPartMeta.writeText("http://127.0.0.1:9999/voice.zip\n\"tag\"\n${validZip.size}\n")
    VoiceModelManager.refreshState(context)
    assertTrue("refreshState must keep valid .dl.part for resume", validPart.exists())
    assertTrue("refreshState must keep valid .dl.part.meta for resume", validPartMeta.exists())

    val server = ServerSocket(0).apply { soTimeout = 5000 }
    val serverThread =
      thread(start = true, isDaemon = true) {
        // 3 attempts on /err500 + 1 attempt on /badsha + 1 attempt on /good
        repeat(5) {
          runCatching {
            server.accept().use { socket ->
              val reader = socket.getInputStream().bufferedReader()
              val firstLine = reader.readLine().orEmpty()
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
              }
              val out = socket.getOutputStream()
              when {
                firstLine.contains("/err500") -> {
                  out.write(
                    ("HTTP/1.1 500 Internal Server Error\r\n" +
                      "Content-Length: 0\r\n" +
                      "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                  )
                  out.flush()
                }
                firstLine.contains("/badsha") -> {
                  val wrongZip = buildSyntheticVoiceZipBytes(mdlSizeBytes = 90_500)
                  out.write(
                    ("HTTP/1.1 200 OK\r\n" +
                      "Content-Type: application/zip\r\n" +
                      "Content-Length: ${wrongZip.size}\r\n" +
                      "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                  )
                  out.write(wrongZip)
                  out.flush()
                }
                else -> {
                  out.write(
                    ("HTTP/1.1 200 OK\r\n" +
                      "Content-Type: application/zip\r\n" +
                      "ETag: \"good-vosk\"\r\n" +
                      "Content-Length: ${validZip.size}\r\n" +
                      "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                  )
                  out.write(validZip)
                  out.flush()
                }
              }
            }
          }
        }
      }

    val urlErr = "http://127.0.0.1:${server.localPort}/err500"
    val urlBadSha = "http://127.0.0.1:${server.localPort}/badsha"
    val urlGood = "http://127.0.0.1:${server.localPort}/good"

    try {
      VoiceModelManager.modelUrlsOverride = listOf(urlErr, urlBadSha, urlGood)
      VoiceModelManager.expectedSha256ByUrlOverride =
        mapOf(
          urlBadSha to expectedSha,
          urlGood to expectedSha,
        )

      VoiceModelManager.downloadOfficialModel(
        context = context,
        forceRestart = true,
        bypassWifiOnly = true,
      )

      assertTrue(
        "VoiceModelManager must fail over from HTTP 500 & SHA-256 mismatch to healthy mirror; got=${VoiceModelManager.state.value}",
        VoiceModelManager.state.value is VoiceModelState.Ready,
      )
      assertTrue(VoiceModelManager.hasUsableModel(context))
    } finally {
      VoiceModelManager.modelUrlsOverride = null
      VoiceModelManager.expectedSha256ByUrlOverride = null
      runCatching { server.close() }
      serverThread.join(1000L)
      VoiceModelManager.deleteLocalModel(context)
    }
  }
}
