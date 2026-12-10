package com.aistudio.gestocam.vnxrkq.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class VoiceGuardSnapshot(
  val isMediaPlaying: Boolean,
  val hasHeadphonesConnected: Boolean,
  val isSpeakerBleedRisk: Boolean,
)

/**
 * Monitors active media/game audio playback and wired/Bluetooth audio output routing
 * so speaker playback from YouTube/Reels/TikTok enforces wake-word gating automatically.
 */
class VoicePlaybackGuard(context: Context) {
  companion object {
    private const val MEDIA_STOP_HANGOVER_MS = 500L
  }

  private val appContext = context.applicationContext
  private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
  private val mainHandler = Handler(Looper.getMainLooper())

  private val started = AtomicBoolean(false)
  private val rawMediaActive = AtomicBoolean(false)
  private val headphonesConnected = AtomicBoolean(false)
  private val lastMediaSeenElapsedMs = AtomicLong(0L)

  private var playbackCallback: Any? = null
  private var deviceCallback: AudioDeviceCallback? = null

  fun start() {
    if (!started.compareAndSet(false, true)) return
    val am = audioManager ?: return

    refreshAudioOutputs(am)
    @Suppress("DEPRECATION")
    val musicActive = runCatching { am.isMusicActive }.getOrDefault(false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      startPlaybackMonitor(am, musicActive)
    } else {
      rawMediaActive.set(musicActive)
      if (musicActive) lastMediaSeenElapsedMs.set(SystemClock.elapsedRealtime())
    }

    val devCb =
      object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
          refreshAudioOutputs(am)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
          refreshAudioOutputs(am)
        }
      }
    deviceCallback = devCb
    runCatching { am.registerAudioDeviceCallback(devCb, mainHandler) }
  }

  fun stop() {
    if (!started.compareAndSet(true, false)) return
    val am = audioManager
    if (am != null) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        stopPlaybackMonitor(am)
      }
      deviceCallback?.let { cb -> runCatching { am.unregisterAudioDeviceCallback(cb) } }
    }
    playbackCallback = null
    deviceCallback = null
    rawMediaActive.set(false)
    headphonesConnected.set(false)
    lastMediaSeenElapsedMs.set(0L)
  }

  fun currentSnapshot(nowElapsedMs: Long = SystemClock.elapsedRealtime()): VoiceGuardSnapshot {
    val am = audioManager
    if (am != null) {
      @Suppress("DEPRECATION")
      val playing = runCatching { am.isMusicActive }.getOrDefault(false)
      rawMediaActive.set(playing)
      if (playing) {
        lastMediaSeenElapsedMs.set(nowElapsedMs)
      }
    }

    val mediaActive =
      rawMediaActive.get() ||
        (lastMediaSeenElapsedMs.get() > 0L &&
          nowElapsedMs - lastMediaSeenElapsedMs.get() <= MEDIA_STOP_HANGOVER_MS)
    val hasHeadphones = headphonesConnected.get()
    return VoiceGuardSnapshot(
      isMediaPlaying = mediaActive,
      hasHeadphonesConnected = hasHeadphones,
      isSpeakerBleedRisk = mediaActive && !hasHeadphones,
    )
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun startPlaybackMonitor(am: AudioManager, musicActive: Boolean) {
    refreshPlaybackConfigs(am.activePlaybackConfigurations)
    if (!musicActive) {
      rawMediaActive.set(false)
    }
    val cb =
      object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
          refreshPlaybackConfigs(configs.orEmpty())
        }
      }
    playbackCallback = cb
    runCatching { am.registerAudioPlaybackCallback(cb, mainHandler) }
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun stopPlaybackMonitor(am: AudioManager) {
    (playbackCallback as? AudioManager.AudioPlaybackCallback)?.let { cb ->
      runCatching { am.unregisterAudioPlaybackCallback(cb) }
    }
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private fun refreshPlaybackConfigs(configs: List<AudioPlaybackConfiguration>) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val hasMediaConfig =
      configs.any { cfg ->
        val usage = cfg.audioAttributes.usage
        usage == AudioAttributes.USAGE_MEDIA ||
          usage == AudioAttributes.USAGE_GAME
      }
    @Suppress("DEPRECATION")
    val musicActive = runCatching { audioManager?.isMusicActive }.getOrNull() ?: hasMediaConfig
    val mediaPlaying = hasMediaConfig && musicActive
    rawMediaActive.set(mediaPlaying)
    if (mediaPlaying) {
      lastMediaSeenElapsedMs.set(SystemClock.elapsedRealtime())
    }
  }

  private fun refreshAudioOutputs(am: AudioManager) {
    val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
    val externalConnected =
      outputs.any { info ->
        when (info.type) {
          AudioDeviceInfo.TYPE_WIRED_HEADSET,
          AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
          AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
          AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
          else ->
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
              info.type == AudioDeviceInfo.TYPE_USB_HEADSET) ||
              (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                info.type == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
              (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                info.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
        }
      }
    headphonesConnected.set(externalConnected)
  }
}
