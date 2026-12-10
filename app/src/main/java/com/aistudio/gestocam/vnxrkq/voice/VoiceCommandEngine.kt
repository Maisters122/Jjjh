package com.aistudio.gestocam.vnxrkq.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor
import com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState
import com.aistudio.gestocam.vnxrkq.model.AppProfile
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureEvent
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import kotlin.math.PI
import kotlin.math.tan
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer

data class VoiceEngineTelemetry(
  val isListening: Boolean = false,
  val isSpeechActive: Boolean = false,
  val isPlaybackGuarded: Boolean = false,
  val lastCommandLabel: String? = null,
  val lastCommandTimestamp: Long = 0L,
  val lastCommandElapsedMs: Long = 0L,
  val inferenceLatencyMs: Float = 0f,
  val errorMessage: String? = null,
)

internal data class PreVadStepResult(
  val shouldFeedRecognizer: Boolean,
  val isSpeechActive: Boolean,
  val flushUtterance: Boolean,
  val continuousSpeechMs: Long,
  val rms: Float,
  val hasVoiceEnergy: Boolean = isSpeechActive,
)

/**
 * Ultra-fast (~0.02 ms) Pre-VAD gate that skips Vosk JNI/Kaldi decoding completely during silence,
 * filters sub-vocal low-frequency rumble (~95 Hz HPF), adapts to ambient background noise without
 * letting peak speech poison the floor, and tracks continuous speech duration.
 */
internal class PreVadGate(
  private val minThresholdRms: Float = 85f,
  private val constrainedMinThresholdRms: Float = 130f,
  private val hangoverMs: Long = 520L,
) {
  companion object {
    private const val MIN_NOISE_FLOOR_RMS = 20f
    private const val MAX_NOISE_FLOOR_RMS = 420f
    // First-order ~95 Hz RC high-pass coefficient at 16 kHz: 1 / (1 + tan(pi * 95 / 16000))
    private val HPF_ALPHA: Double =
      1.0 / (1.0 + tan(PI * 95.0 / 16_000.0))
  }

  private var noiseFloorRms = 35f
  private var windowMinRms = 35f
  private var hasWindowSample = false
  private var speechStartedElapsedMs = 0L
  private var lastSpeechEnergyElapsedMs = 0L
  private var wasActive = false

  fun reset() {
    noiseFloorRms = 35f
    windowMinRms = 35f
    hasWindowSample = false
    speechStartedElapsedMs = 0L
    lastSpeechEnergyElapsedMs = 0L
    wasActive = false
  }

  fun recalibrateFloor(steadyRms: Float) {
    val safeFloorTarget =
      minOf(
        steadyRms.coerceAtLeast(30f),
        maxOf(windowMinRms, 30f),
      ).coerceIn(30f, MAX_NOISE_FLOOR_RMS)
    noiseFloorRms = (noiseFloorRms * 0.65f + safeFloorTarget * 0.35f).coerceIn(30f, MAX_NOISE_FLOOR_RMS)
    wasActive = false
    speechStartedElapsedMs = 0L
    lastSpeechEnergyElapsedMs = 0L
  }

  fun analyzeChunk(
    samples: ShortArray,
    count: Int,
    nowElapsedMs: Long,
    isSpeakerGuarded: Boolean = false,
    isConstrained: Boolean = false,
  ): PreVadStepResult {
    if (count <= 0) {
      return PreVadStepResult(
        shouldFeedRecognizer = false,
        isSpeechActive = false,
        flushUtterance = false,
        continuousSpeechMs = 0L,
        rms = 0f,
        hasVoiceEnergy = false,
      )
    }

    var sum = 0.0
    for (i in 0 until count) {
      sum += samples[i].toDouble()
    }
    val mean = sum / count.toDouble()

    var sumSq = 0.0
    var zeroCrossings = 0
    var prevX = samples[0].toDouble() - mean
    var prevY = 0.0
    var prevPositive = true
    for (i in 0 until count) {
      val x = samples[i].toDouble() - mean
      val y = HPF_ALPHA * (prevY + x - prevX)
      prevX = x
      prevY = y
      sumSq += y * y
      val curPositive = y >= 0.0
      if (i > 0 && curPositive != prevPositive) {
        zeroCrossings++
      }
      prevPositive = curPositive
    }

    val rms = sqrt(sumSq / count.toDouble()).toFloat()
    val zcr = zeroCrossings.toFloat() / count.toFloat()

    val baseFloor = if (isConstrained) constrainedMinThresholdRms else minThresholdRms
    val (multiplier, snrMargin) =
      when {
        isSpeakerGuarded -> 2.05f to 35f
        isConstrained -> 1.80f to 28f
        else -> 1.60f to 22f
      }
    val energyThreshold = maxOf(baseFloor, noiseFloorRms * multiplier + snrMargin)
    val speechLikeZcr = zcr in 0.004f..0.52f
    val hasVoiceEnergy = rms >= energyThreshold && speechLikeZcr

    if (!wasActive) {
      windowMinRms =
        if (!hasWindowSample) {
          hasWindowSample = true
          rms.coerceIn(MIN_NOISE_FLOOR_RMS, MAX_NOISE_FLOOR_RMS)
        } else {
          minOf(windowMinRms * 1.02f, rms).coerceIn(MIN_NOISE_FLOOR_RMS, MAX_NOISE_FLOOR_RMS)
        }
    }

    if (!wasActive && !hasVoiceEnergy) {
      // Asymmetric ambient floor adaptation: decays promptly in quiet rooms, ignores sub-threshold speech spikes
      noiseFloorRms =
        when {
          rms < noiseFloorRms ->
            (noiseFloorRms * 0.82f + rms * 0.18f).coerceIn(MIN_NOISE_FLOOR_RMS, MAX_NOISE_FLOOR_RMS)
          rms <= energyThreshold * 0.90f ->
            (noiseFloorRms * 0.96f + rms * 0.04f).coerceIn(MIN_NOISE_FLOOR_RMS, MAX_NOISE_FLOOR_RMS)
          else -> noiseFloorRms
        }
    }

    if (hasVoiceEnergy) {
      if (!wasActive) {
        speechStartedElapsedMs = nowElapsedMs
      }
      lastSpeechEnergyElapsedMs = nowElapsedMs
      wasActive = true
      val continuousMs = (nowElapsedMs - speechStartedElapsedMs).coerceAtLeast(0L)
      return PreVadStepResult(
        shouldFeedRecognizer = true,
        isSpeechActive = true,
        flushUtterance = false,
        continuousSpeechMs = continuousMs,
        rms = rms,
        hasVoiceEnergy = true,
      )
    }

    if (wasActive) {
      val silenceMs = nowElapsedMs - lastSpeechEnergyElapsedMs
      if (silenceMs <= hangoverMs) {
        val continuousMs = (nowElapsedMs - speechStartedElapsedMs).coerceAtLeast(0L)
        return PreVadStepResult(
          shouldFeedRecognizer = true,
          isSpeechActive = true,
          flushUtterance = false,
          continuousSpeechMs = continuousMs,
          rms = rms,
          hasVoiceEnergy = false,
        )
      }
      val totalSpeechMs = (lastSpeechEnergyElapsedMs - speechStartedElapsedMs).coerceAtLeast(0L)
      wasActive = false
      speechStartedElapsedMs = 0L
      return PreVadStepResult(
        shouldFeedRecognizer = false,
        isSpeechActive = false,
        flushUtterance = true,
        continuousSpeechMs = totalSpeechMs,
        rms = rms,
        hasVoiceEnergy = false,
      )
    }

    return PreVadStepResult(
      shouldFeedRecognizer = false,
      isSpeechActive = false,
      flushUtterance = false,
      continuousSpeechMs = 0L,
      rms = rms,
      hasVoiceEnergy = false,
    )
  }
}

/**
 * Background low-CPU Vosk voice command engine with hardware AEC, AudioPlaybackCallback guard,
 * grammar-constrained decoding, and dynamic installed app launcher integration.
 */
class VoiceCommandEngine(
  context: Context,
  private val protectionModeProvider: () -> VoiceProtectionMode,
  private val hapticEnabledProvider: () -> Boolean,
  private val isSystemConstrainedProvider: () -> Boolean,
  private val onCommandExecuted: (VoiceCommandIntent, GestureEvent?) -> Unit,
  private val onSetWandMode: (WandPointerMode) -> Unit,
  private val onToggleDetectorPause: () -> Unit,
  private val onNavigateTab: (VoiceTabTarget) -> Boolean = { false },
  private val onControlDetector: (VoiceDetectorCommand) -> Boolean = { false },
  private val onInAppBackIfSheetOpen: () -> Boolean = { false },
  private val isUiInForegroundProvider: () -> Boolean = { false },
  private val onBeforeExecuteCommand: (VoiceActionTarget) -> Unit = {},
) {
  companion object {
    private const val TAG = "VoiceCommandEngine"
    private const val SAMPLE_RATE_HZ = 16_000
    private const val CHUNK_SAMPLES = 1_600 // 100 ms @ 16 kHz mono PCM16
    private const val COMMAND_COOLDOWN_MS = 900L
    private const val HAPTIC_BUZZ_SUPPRESS_MS = 95L
    private const val PREFIX_STITCH_WINDOW_MS = 3_500L
    private const val PRE_ROLL_FRAME_COUNT = 5
    private const val GUARD_HINT_COOLDOWN_MS = 2_600L
    private const val FEEDBACK_HINT_COOLDOWN_MS = 2_200L
    private const val SILENT_ZERO_CHUNK_THRESHOLD = 20
    private const val MAX_CONTINUOUS_VAD_FLUSH_MS = 4_500L
    private const val TARGET_SPEECH_RMS = 1_800f
    // First-order ~80 Hz RC high-pass for Vosk PCM input
    private val VOSK_HPF_ALPHA: Double =
      1.0 / (1.0 + tan(PI * 80.0 / 16_000.0))

    private val CANDIDATE_AUDIO_SOURCES =
      intArrayOf(
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.MIC,
        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
      )

    @Volatile private var voskLogInitialized = false

    private fun ensureVoskLogLevel() {
      if (!voskLogInitialized) {
        voskLogInitialized = true
        runCatching { LibVosk.setLogLevel(LogLevel.WARNINGS) }
      }
    }
  }

  private val appContext = context.applicationContext
  private val playbackGuard = VoicePlaybackGuard(appContext)
  private val appLaunchResolver = AppLaunchResolver(appContext)
  private val preVadGate = PreVadGate()

  private val lifecycleLock = Any()
  private val running = AtomicBoolean(false)
  private val sessionGen = AtomicLong(0L)
  private val workerThreadRef = AtomicReference<Thread?>(null)
  private val activeAudioRecordRef = AtomicReference<AudioRecord?>(null)

  private val _telemetry = MutableStateFlow(VoiceEngineTelemetry())
  val telemetry: StateFlow<VoiceEngineTelemetry> = _telemetry.asStateFlow()

  @Volatile private var lastCommandTriggerElapsedMs = -1L
  @Volatile private var lastGuardHintElapsedMs = -1L
  @Volatile private var lastFeedbackHintElapsedMs = -1L
  @Volatile private var pendingPrefixText: String? = null
  @Volatile private var pendingPrefixWords: List<VoiceWordToken> = emptyList()
  @Volatile private var pendingPrefixElapsedMs = 0L

  fun start(): Boolean {
    synchronized(lifecycleLock) {
      if (running.get()) return true
      val hasMicPermission =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
          PackageManager.PERMISSION_GRANTED
      if (!hasMicPermission) {
        _telemetry.value =
          VoiceEngineTelemetry(
            isListening = false,
            errorMessage = "Permiso de micrófono requerido",
          )
        return false
      }
      if (!VoiceModelManager.hasUsableModel(appContext)) {
        _telemetry.value =
          VoiceEngineTelemetry(
            isListening = false,
            errorMessage = "Descarga el modelo de voz en Autorización",
          )
        return false
      }

      // If a previous worker survived a short stop() join, finish draining it before opening AudioRecord.
      val staleThread = workerThreadRef.getAndSet(null)
      if (staleThread != null && staleThread !== Thread.currentThread() && staleThread.isAlive) {
        activeAudioRecordRef.getAndSet(null)?.let { rec ->
          runCatching {
            if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
              rec.stop()
            }
          }
        }
        staleThread.interrupt()
        runCatching { staleThread.join(1_200L) }
      }

      val myGen = sessionGen.incrementAndGet()
      running.set(true)
      preVadGate.reset()
      lastGuardHintElapsedMs = -1L
      lastFeedbackHintElapsedMs = -1L
      pendingPrefixText = null
      pendingPrefixWords = emptyList()
      pendingPrefixElapsedMs = 0L
      playbackGuard.start()
      appLaunchResolver.startWatching()

      val thread =
        Thread(
          {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            runCaptureLoop(myGen)
          },
          "GestoCam-Voice",
        ).apply { isDaemon = true }
      workerThreadRef.set(thread)
      thread.start()
      return true
    }
  }

  fun stop() {
    synchronized(lifecycleLock) {
      sessionGen.incrementAndGet()
      running.set(false)
      activeAudioRecordRef.getAndSet(null)?.let { record ->
        runCatching {
          if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            record.stop()
          }
        }
      }
      val thread = workerThreadRef.get()
      if (thread != null && thread !== Thread.currentThread()) {
        thread.interrupt()
        runCatching { thread.join(900L) }
        if (!thread.isAlive) {
          workerThreadRef.compareAndSet(thread, null)
        }
      } else {
        workerThreadRef.compareAndSet(thread, null)
      }
      playbackGuard.stop()
      appLaunchResolver.stopWatching()
      _telemetry.value =
        _telemetry.value.copy(
          isListening = false,
          isSpeechActive = false,
          isPlaybackGuarded = false,
        )
    }
  }

  private fun isCurrentSession(myGen: Long): Boolean =
    running.get() && sessionGen.get() == myGen

  private data class OpenedAudioInput(
    val record: AudioRecord,
    val sourceIndex: Int,
    val audioSource: Int,
  )

  private data class AttachedEffects(
    val aec: AcousticEchoCanceler?,
    val ns: NoiseSuppressor?,
    val agc: AutomaticGainControl?,
  ) {
    fun release() {
      runCatching { aec?.release() }
      runCatching { ns?.release() }
      runCatching { agc?.release() }
    }
  }

  private fun attachAudioEffects(sessionId: Int, audioSource: Int): AttachedEffects {
    // Only attach AEC/NS on VOICE_COMMUNICATION; many Android OEM HALs attenuate VOICE_RECOGNITION when forced into VoIP effects.
    val allowVoipEffects = audioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION
    val allowAgc = audioSource != MediaRecorder.AudioSource.VOICE_RECOGNITION
    val aec =
      if (allowVoipEffects && AcousticEchoCanceler.isAvailable()) {
        runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
      } else {
        null
      }
    val ns =
      if (allowVoipEffects && NoiseSuppressor.isAvailable()) {
        runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
      } else {
        null
      }
    val agc =
      if (allowAgc && AutomaticGainControl.isAvailable()) {
        runCatching { AutomaticGainControl.create(sessionId)?.apply { enabled = true } }.getOrNull()
      } else {
        null
      }
    return AttachedEffects(aec = aec, ns = ns, agc = agc)
  }

  private fun releaseAudioCapture(record: AudioRecord?, effects: AttachedEffects?) {
    activeAudioRecordRef.compareAndSet(record, null)
    effects?.release()
    runCatching {
      if (record?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
        record.stop()
      }
    }
    runCatching { record?.release() }
  }

  private fun runCaptureLoop(myGen: Long) {
    ensureVoskLogLevel()
    var model: Model? = null
    var recognizer: Recognizer? = null
    var loadedGeneration = -1
    var audioRecord: AudioRecord? = null
    var effects: AttachedEffects? = null
    var activeSourceIdx = 0

    val shortBuf = ShortArray(CHUNK_SAMPLES)
    val byteBuf = ByteArray(CHUNK_SAMPLES * 2)
    val preRollBytes = ArrayDeque<Pair<ByteArray, Int>>(PRE_ROLL_FRAME_COUNT + 1)
    val voskHpState = DoubleArray(2) // [0]=prevX, [1]=prevY
    var wasFeedingVad = false
    var lastTelemetryUiMs = 0L
    var consecutiveDeadChunks = 0
    var smoothedSpeechGain = 1.0f

    try {
      if (!isCurrentSession(myGen)) return
      val opened = openRecordingInput(startIndex = 0)
      if (!isCurrentSession(myGen)) {
        releaseAudioCapture(opened?.record, null)
        return
      }
      if (opened == null) {
        if (sessionGen.get() == myGen) {
          _telemetry.value =
            VoiceEngineTelemetry(
              isListening = false,
              errorMessage = "El micrófono está ocupado o no disponible",
            )
        }
        return
      }
      audioRecord = opened.record
      activeSourceIdx = opened.sourceIndex
      activeAudioRecordRef.set(audioRecord)
      effects = attachAudioEffects(audioRecord.audioSessionId, opened.audioSource)

      if (sessionGen.get() == myGen) {
        _telemetry.value = _telemetry.value.copy(isListening = true, errorMessage = null)
      }

      while (isCurrentSession(myGen)) {
        if (
          ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
          if (sessionGen.get() == myGen) {
            _telemetry.value =
              _telemetry.value.copy(
                isListening = false,
                errorMessage = "Permiso de micrófono revocado",
              )
          }
          break
        }

        val currentGen = VoiceModelManager.modelGeneration
        if (model == null || loadedGeneration != currentGen) {
          runCatching { recognizer?.close() }
          recognizer = null
          runCatching { model?.close() }
          model = null

          if (!VoiceModelManager.hasUsableModel(appContext)) {
            if (sessionGen.get() == myGen) {
              _telemetry.value =
                _telemetry.value.copy(
                  isListening = false,
                  errorMessage = "Modelo de voz no disponible",
                )
            }
            break
          }
          var modelLoadError: Throwable? = null
          model =
            runCatching { Model(VoiceModelManager.modelRootDir(appContext).absolutePath) }
              .onFailure {
                modelLoadError = it
                Log.e(TAG, "Failed to load Vosk model", it)
              }
              .getOrNull()
          if (model == null) {
            if (sessionGen.get() == myGen) {
              val detail = modelLoadError?.javaClass?.simpleName?.takeIf { it.isNotBlank() }
              _telemetry.value =
                _telemetry.value.copy(
                  isListening = false,
                  errorMessage =
                    if (detail != null) "Error cargando modelo de voz ($detail)"
                    else "Error cargando modelo de voz",
                )
            }
            break
          }
          loadedGeneration = currentGen
        }

        if (recognizer == null) {
          recognizer = createConfiguredRecognizer(model)
          if (recognizer == null) {
            if (sessionGen.get() == myGen) {
              _telemetry.value =
                _telemetry.value.copy(
                  isListening = false,
                  errorMessage = "No se pudo iniciar el reconocedor de voz",
                )
            }
            break
          }
        }

        val activeRecord = audioRecord ?: break
        val samplesRead = activeRecord.read(shortBuf, 0, shortBuf.size)
        if (!isCurrentSession(myGen)) break
        if (samplesRead <= 0) {
          if (samplesRead == AudioRecord.ERROR_INVALID_OPERATION || samplesRead == AudioRecord.ERROR_DEAD_OBJECT) {
            if (activeSourceIdx + 1 < CANDIDATE_AUDIO_SOURCES.size) {
              releaseAudioCapture(activeRecord, effects)
              audioRecord = null
              effects = null
              val fallback = openRecordingInput(startIndex = activeSourceIdx + 1)
              if (fallback != null && isCurrentSession(myGen)) {
                audioRecord = fallback.record
                activeSourceIdx = fallback.sourceIndex
                activeAudioRecordRef.set(audioRecord)
                effects = attachAudioEffects(fallback.record.audioSessionId, fallback.audioSource)
                consecutiveDeadChunks = 0
                preVadGate.reset()
                preRollBytes.clear()
                voskHpState[0] = 0.0
                voskHpState[1] = 0.0
                wasFeedingVad = false
                continue
              }
            }
            if (sessionGen.get() == myGen) {
              _telemetry.value =
                _telemetry.value.copy(
                  isListening = false,
                  errorMessage = "Captura de micrófono interrumpida",
                )
            }
            break
          }
          continue
        }

        var maxAbs = 0
        var sum = 0.0
        for (i in 0 until samplesRead) {
          val v = shortBuf[i].toInt()
          sum += v.toDouble()
          val av = abs(v)
          if (av > maxAbs) maxAbs = av
        }
        val chunkMean = sum / samplesRead.toDouble()
        if (maxAbs > 2) {
          consecutiveDeadChunks = 0
        } else {
          consecutiveDeadChunks++
        }

        if (
          consecutiveDeadChunks >= SILENT_ZERO_CHUNK_THRESHOLD &&
            activeSourceIdx + 1 < CANDIDATE_AUDIO_SOURCES.size
        ) {
          Log.w(
            TAG,
            "AudioSource ${CANDIDATE_AUDIO_SOURCES[activeSourceIdx]} yielded silent frames; switching source",
          )
          releaseAudioCapture(activeRecord, effects)
          audioRecord = null
          effects = null
          val fallback = openRecordingInput(startIndex = activeSourceIdx + 1)
          if (fallback != null && isCurrentSession(myGen)) {
            audioRecord = fallback.record
            activeSourceIdx = fallback.sourceIndex
            activeAudioRecordRef.set(audioRecord)
            effects = attachAudioEffects(fallback.record.audioSessionId, fallback.audioSource)
            consecutiveDeadChunks = 0
            preVadGate.reset()
            preRollBytes.clear()
            voskHpState[0] = 0.0
            voskHpState[1] = 0.0
            wasFeedingVad = false
            continue
          }
        }
        val isZeroAudioBlocked = consecutiveDeadChunks >= SILENT_ZERO_CHUNK_THRESHOLD

        val nowElapsed = SystemClock.elapsedRealtime()
        val guardSnap = playbackGuard.currentSnapshot(nowElapsed)
        val isConstrained = isSystemConstrainedProvider()
        val protectionMode = protectionModeProvider()
        val vad =
          preVadGate.analyzeChunk(
            samples = shortBuf,
            count = samplesRead,
            nowElapsedMs = nowElapsed,
            isSpeakerGuarded = guardSnap.isSpeakerBleedRisk,
            isConstrained = isConstrained,
          )

        if (vad.hasVoiceEnergy && vad.rms >= 40f) {
          val targetGain = (TARGET_SPEECH_RMS / vad.rms).coerceIn(1.0f, 5.5f)
          smoothedSpeechGain = smoothedSpeechGain * 0.7f + targetGain * 0.3f
        } else if (!vad.isSpeechActive) {
          smoothedSpeechGain = smoothedSpeechGain * 0.9f + 1.0f * 0.1f
        }

        val lastHapticElapsed = DeviceActionExecutor.lastHapticExecutedElapsedMs()
        val insideHapticWindow =
          lastHapticElapsed > 0L && nowElapsed - lastHapticElapsed < HAPTIC_BUZZ_SUPPRESS_MS
        // Never chop active speech mid-utterance; only guard against a fresh onset spike from physical haptic buzz
        val suppressHapticOnset = insideHapticWindow && !wasFeedingVad

        var inferenceMs = 0f
        if (recognizer != null) {
          val forceContinuousFlush =
            vad.shouldFeedRecognizer &&
              wasFeedingVad &&
              vad.continuousSpeechMs >= MAX_CONTINUOUS_VAD_FLUSH_MS
          if (vad.flushUtterance || forceContinuousFlush) {
            wasFeedingVad = false
            preRollBytes.clear()
            val t0 = SystemClock.elapsedRealtimeNanos()
            val rawJson = recognizer.finalResult
            inferenceMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            handleRecognizedJson(
              rawJson = rawJson,
              continuousSpeechMs = vad.continuousSpeechMs,
              guardSnap = guardSnap,
              protectionMode = protectionMode,
              nowElapsedMs = nowElapsed,
              inferenceMs = inferenceMs,
            )
            runCatching { recognizer.reset() }
            if (forceContinuousFlush) {
              preVadGate.recalibrateFloor(vad.rms)
            }
          } else if (vad.shouldFeedRecognizer && !suppressHapticOnset) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            if (!wasFeedingVad) {
              while (preRollBytes.isNotEmpty()) {
                val (rollBytes, rollCount) = preRollBytes.removeFirst()
                recognizer.acceptWaveForm(rollBytes, rollCount)
              }
            }
            wasFeedingVad = true
            shortsToNormalizedLittleEndianBytes(
              samples = shortBuf,
              count = samplesRead,
              mean = chunkMean,
              gain = smoothedSpeechGain,
              outBytes = byteBuf,
              hpState = voskHpState,
            )
            val accepted = recognizer.acceptWaveForm(byteBuf, samplesRead * 2)
            inferenceMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            if (accepted) {
              val rawJson = recognizer.result
              handleRecognizedJson(
                rawJson = rawJson,
                continuousSpeechMs = vad.continuousSpeechMs,
                guardSnap = guardSnap,
                protectionMode = protectionMode,
                nowElapsedMs = nowElapsed,
                inferenceMs = inferenceMs,
              )
            }
          } else if (!vad.shouldFeedRecognizer) {
            wasFeedingVad = false
            if (!insideHapticWindow) {
              val frameCopy = ByteArray(samplesRead * 2)
              shortsToNormalizedLittleEndianBytes(
                samples = shortBuf,
                count = samplesRead,
                mean = chunkMean,
                gain = smoothedSpeechGain.coerceAtLeast(1.5f),
                outBytes = frameCopy,
                hpState = voskHpState,
              )
              if (preRollBytes.size >= PRE_ROLL_FRAME_COUNT) {
                preRollBytes.removeFirst()
              }
              preRollBytes.addLast(frameCopy to (samplesRead * 2))
            }
          }
        } else if (!vad.isSpeechActive) {
          wasFeedingVad = false
        }

        val desiredListening = !isZeroAudioBlocked
        val desiredError =
          if (isZeroAudioBlocked) "Micrófono sin audio (bloqueado o silenciado)" else null
        val curState = _telemetry.value
        val stateChanged =
          curState.isSpeechActive != vad.isSpeechActive ||
            curState.isPlaybackGuarded != guardSnap.isSpeakerBleedRisk ||
            curState.isListening != desiredListening ||
            curState.errorMessage != desiredError
        if (
          (stateChanged || (vad.isSpeechActive && nowElapsed - lastTelemetryUiMs >= 250L)) &&
            isCurrentSession(myGen)
        ) {
          lastTelemetryUiMs = nowElapsed
          _telemetry.value =
            curState.copy(
              isListening = desiredListening,
              isSpeechActive = vad.isSpeechActive && desiredListening,
              isPlaybackGuarded = guardSnap.isSpeakerBleedRisk,
              inferenceLatencyMs =
                if (inferenceMs > 0f) inferenceMs else curState.inferenceLatencyMs,
              errorMessage = desiredError,
            )
        }
      }
    } catch (_: InterruptedException) {
      // Expected on clean stop()
    } catch (t: Throwable) {
      if (sessionGen.get() == myGen) {
        Log.e(TAG, "Unexpected voice capture error", t)
        _telemetry.value =
          _telemetry.value.copy(
            isListening = false,
            isSpeechActive = false,
            errorMessage = "Error en motor de voz",
          )
      }
    } finally {
      workerThreadRef.compareAndSet(Thread.currentThread(), null)
      releaseAudioCapture(audioRecord, effects)
      runCatching { recognizer?.close() }
      runCatching { model?.close() }
      if (sessionGen.get() == myGen) {
        running.set(false)
        playbackGuard.stop()
        appLaunchResolver.stopWatching()
        _telemetry.value =
          _telemetry.value.copy(
            isListening = false,
            isSpeechActive = false,
            isPlaybackGuarded = false,
          )
      }
    }
  }

  private fun createConfiguredRecognizer(model: Model): Recognizer? {
    // Use unconstrained small Spanish LM behind Pre-VAD so brand/English apps & natural phrasing
    // (WhatsApp/YouTube/Spotify/etc. + beyond 55 installed apps) never get pruned by closed-FST OOV rules.
    return runCatching {
      Recognizer(model, SAMPLE_RATE_HZ.toFloat()).apply {
        setWords(true)
        setPartialWords(false)
      }
    }.getOrNull()
  }

  private fun handleRecognizedJson(
    rawJson: String?,
    continuousSpeechMs: Long,
    guardSnap: VoiceGuardSnapshot,
    protectionMode: VoiceProtectionMode,
    nowElapsedMs: Long,
    inferenceMs: Float,
  ) {
    val decoded = VoiceJsonDecoder.decodeFinalResult(rawJson)
    if (decoded.text.isBlank()) return

    val stitchedPayload =
      pendingPrefixText?.let { prefix ->
        if (nowElapsedMs - pendingPrefixElapsedMs <= PREFIX_STITCH_WINDOW_MS) {
          pendingPrefixText = null
          val mergedWords =
            if (pendingPrefixWords.isNotEmpty() && decoded.words.isNotEmpty()) {
              pendingPrefixWords + decoded.words
            } else {
              emptyList()
            }
          pendingPrefixWords = emptyList()
          VoiceRecognitionPayload(text = "$prefix ${decoded.text}", words = mergedWords)
        } else {
          pendingPrefixText = null
          pendingPrefixWords = emptyList()
          decoded
        }
      } ?: decoded

    if (
      VoiceCommandParser.isPrefixOnly(
        rawText = stitchedPayload.text,
        allowWakeOnlyStitch = !guardSnap.isSpeakerBleedRisk,
      )
    ) {
      pendingPrefixText = stitchedPayload.text
      pendingPrefixWords = stitchedPayload.words
      pendingPrefixElapsedMs = nowElapsedMs
      return
    }

    if (
      lastCommandTriggerElapsedMs >= 0L &&
        nowElapsedMs - lastCommandTriggerElapsedMs < COMMAND_COOLDOWN_MS
    ) return

    when (
      val decision =
        VoiceCommandParser.evaluate(
          payload = stitchedPayload,
          protectionMode = protectionMode,
          isSpeakerMediaPlaying = guardSnap.isMediaPlaying,
          hasHeadphones = guardSnap.hasHeadphonesConnected,
          continuousSpeechMs = continuousSpeechMs,
        )
    ) {
      is VoiceParseDecision.Rejected -> {
        if (
          decision.reason.contains("quiero", ignoreCase = true) &&
            (lastGuardHintElapsedMs < 0L ||
              nowElapsedMs - lastGuardHintElapsedMs >= GUARD_HINT_COOLDOWN_MS)
        ) {
          lastGuardHintElapsedMs = nowElapsedMs
          _telemetry.value =
            _telemetry.value.copy(
              lastCommandLabel = "Di «quiero» antes del comando",
              lastCommandTimestamp = System.currentTimeMillis(),
              lastCommandElapsedMs = nowElapsedMs,
              inferenceLatencyMs = inferenceMs,
            )
        } else if (
          !guardSnap.isSpeakerBleedRisk &&
            continuousSpeechMs in 120L..2_500L &&
            (lastFeedbackHintElapsedMs < 0L ||
              nowElapsedMs - lastFeedbackHintElapsedMs >= FEEDBACK_HINT_COOLDOWN_MS)
        ) {
          val hintLabel =
            when {
              decision.reason.startsWith("Confianza insuficiente") -> "Voz poco clara (acércate más)"
              decision.reason.startsWith("Comando no reconocido:") -> {
                val snippet = decision.reason.substringAfter(":").trim().take(24)
                if (snippet.isNotEmpty()) "Sin comando: «$snippet»" else null
              }
              else -> null
            }
          if (hintLabel != null) {
            lastFeedbackHintElapsedMs = nowElapsedMs
            _telemetry.value =
              _telemetry.value.copy(
                lastCommandLabel = hintLabel,
                lastCommandTimestamp = System.currentTimeMillis(),
                lastCommandElapsedMs = nowElapsedMs,
                inferenceLatencyMs = inferenceMs,
              )
          }
        }
      }
      is VoiceParseDecision.Accepted -> {
        lastCommandTriggerElapsedMs = nowElapsedMs
        onBeforeExecuteCommand(decision.intent.target)
        val event = dispatchIntent(decision.intent)
        val isTerminalFailure =
          event != null &&
            (event.lifecycleState == ActionLifecycleState.REJECTED ||
              event.lifecycleState == ActionLifecycleState.CANCELLED ||
              (event.lifecycleState == null && !event.executedGlobally))
        val bannerLabel =
          if (isTerminalFailure) {
            event?.statusMessage?.takeIf { it.isNotBlank() } ?: decision.intent.displayLabel
          } else {
            event?.gestureLabel?.takeIf { it.isNotBlank() } ?: decision.intent.displayLabel
          }
        val nowWall = System.currentTimeMillis()
        _telemetry.value =
          _telemetry.value.copy(
            lastCommandLabel = bannerLabel,
            lastCommandTimestamp = nowWall,
            lastCommandElapsedMs = nowElapsedMs,
            inferenceLatencyMs = inferenceMs,
          )
        onCommandExecuted(decision.intent, event)
      }
    }
  }

  private fun localVoiceEvent(
    action: DeviceAction,
    gestureLabel: String,
    confidence: Float,
    executedGlobally: Boolean,
    statusMessage: String,
  ): GestureEvent =
    GestureEvent(
      id = -SystemClock.elapsedRealtimeNanos(),
      gestureLabel = gestureLabel,
      gestureType = null,
      action = action,
      source = DetectionSource.VOSK_VOICE,
      confidence = confidence,
      timestampMs = System.currentTimeMillis(),
      executedGlobally = executedGlobally,
      statusMessage = statusMessage,
      activeProfile = AppProfile.GENERAL,
      countsTowardSandboxNav = false,
      lifecycleState =
        if (executedGlobally) ActionLifecycleState.COMPLETED else ActionLifecycleState.REJECTED,
    )

  private fun dispatchIntent(intent: VoiceCommandIntent): GestureEvent? {
    val haptic = hapticEnabledProvider()
    return when (val target = intent.target) {
      is VoiceActionTarget.SystemAction -> {
        if (
          target.action == DeviceAction.GLOBAL_BACK &&
            isUiInForegroundProvider() &&
            onInAppBackIfSheetOpen()
        ) {
          DeviceActionExecutor.triggerFeedbackHaptic(appContext, haptic)
          return localVoiceEvent(
            action = DeviceAction.GLOBAL_BACK,
            gestureLabel = intent.displayLabel,
            confidence = intent.confidence,
            executedGlobally = true,
            statusMessage = intent.displayLabel,
          )
        }
        if (target.action == DeviceAction.TOGGLE_DETECTOR_PAUSE) {
          onToggleDetectorPause()
        }
        DeviceActionExecutor.execute(
          context = appContext,
          gesture = null,
          gestureLabel = intent.displayLabel,
          action = target.action,
          source = DetectionSource.VOSK_VOICE,
          confidence = intent.confidence,
          hapticEnabled = haptic,
        )
      }

      is VoiceActionTarget.SetWandMode -> {
        onSetWandMode(target.mode)
        DeviceActionExecutor.triggerFeedbackHaptic(appContext, haptic)
        localVoiceEvent(
          action = DeviceAction.NONE,
          gestureLabel = intent.displayLabel,
          confidence = intent.confidence,
          executedGlobally = true,
          statusMessage = intent.displayLabel,
        )
      }

      is VoiceActionTarget.NavigateTab -> {
        val handled = onNavigateTab(target.tab)
        if (handled) {
          DeviceActionExecutor.triggerFeedbackHaptic(appContext, haptic)
        }
        localVoiceEvent(
          action = DeviceAction.NONE,
          gestureLabel = intent.displayLabel,
          confidence = intent.confidence,
          executedGlobally = handled,
          statusMessage =
            if (handled) intent.displayLabel else "Abre GestoCam para cambiar de pestaña",
        )
      }

      is VoiceActionTarget.ControlDetector -> {
        val handled = onControlDetector(target.command)
        if (handled) {
          DeviceActionExecutor.triggerFeedbackHaptic(appContext, haptic)
        }
        localVoiceEvent(
          action = DeviceAction.NONE,
          gestureLabel = intent.displayLabel,
          confidence = intent.confidence,
          executedGlobally = handled,
          statusMessage =
            if (handled) intent.displayLabel else "No disponible en este momento",
        )
      }

      is VoiceActionTarget.LaunchAppQuery -> {
        val resolved = appLaunchResolver.resolveLaunchIntent(target.appQuery)
        if (resolved == null) {
          localVoiceEvent(
            action = DeviceAction.LAUNCH_APP,
            gestureLabel = intent.displayLabel,
            confidence = intent.confidence,
            executedGlobally = false,
            statusMessage = "No encuentro la app «${target.appQuery}»",
          )
        } else {
          val (appCandidate, launchIntent) = resolved
          DeviceActionExecutor.executeLaunchApp(
            context = appContext,
            appLabel = appCandidate.displayLabel,
            launchIntent = launchIntent,
            confidence = intent.confidence,
            hapticEnabled = haptic,
            gestureLabel = "Abrir ${appCandidate.displayLabel}",
            allowDirectStartFallback = isUiInForegroundProvider(),
          )
        }
      }
    }
  }

  @SuppressLint("MissingPermission")
  private fun openRecordingInput(startIndex: Int): OpenedAudioInput? {
    val minBuf =
      AudioRecord.getMinBufferSize(
        SAMPLE_RATE_HZ,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
    if (minBuf <= 0) return null
    val bufBytes = maxOf(minBuf * 2, CHUNK_SAMPLES * 4)
    for (idx in startIndex until CANDIDATE_AUDIO_SOURCES.size) {
      val src = CANDIDATE_AUDIO_SOURCES[idx]
      val record =
        runCatching {
            AudioRecord(
              src,
              SAMPLE_RATE_HZ,
              AudioFormat.CHANNEL_IN_MONO,
              AudioFormat.ENCODING_PCM_16BIT,
              bufBytes,
            )
          }
          .getOrNull()
      if (record != null && record.state == AudioRecord.STATE_INITIALIZED) {
        val started =
          runCatching {
              record.startRecording()
              record.recordingState == AudioRecord.RECORDSTATE_RECORDING
            }
            .getOrDefault(false)
        if (started) {
          return OpenedAudioInput(record = record, sourceIndex = idx, audioSource = src)
        }
      }
      runCatching { record?.release() }
    }
    return null
  }

  @VisibleForTesting
  internal fun analyzePreVadForTest(
    samples: ShortArray,
    nowElapsedMs: Long,
    isSpeakerGuarded: Boolean = false,
  ): PreVadStepResult =
    preVadGate.analyzeChunk(
      samples = samples,
      count = samples.size,
      nowElapsedMs = nowElapsedMs,
      isSpeakerGuarded = isSpeakerGuarded,
      isConstrained = false,
    )

  private fun shortsToNormalizedLittleEndianBytes(
    samples: ShortArray,
    count: Int,
    mean: Double,
    gain: Float,
    outBytes: ByteArray,
    hpState: DoubleArray,
  ) {
    var bi = 0
    val gainD = gain.toDouble()
    var prevX = hpState[0]
    var prevY = hpState[1]
    for (i in 0 until count) {
      val x = samples[i].toDouble() - mean
      val y = VOSK_HPF_ALPHA * (prevY + x - prevX)
      prevX = x
      prevY = y
      val scaled = (y * gainD).roundToInt()
      val v = scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
      outBytes[bi++] = (v and 0xFF).toByte()
      outBytes[bi++] = ((v ushr 8) and 0xFF).toByte()
    }
    hpState[0] = prevX
    hpState[1] = prevY
  }
}
