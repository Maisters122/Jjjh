package com.aistudio.gestocam.vnxrkq.data

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aistudio.gestocam.vnxrkq.model.AnalysisFpsMode
import com.aistudio.gestocam.vnxrkq.model.CalibrationSettings
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureMappingConfig
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val DATASTORE_FILE_NAME = "gestocam_preferences"
private const val FAST_MIRROR_PREFS_NAME = "gestocam_prefs_fast_cache"

private class StoreHolder(dsFile: File) {
  val dataStore: DataStore<Preferences> =
    PreferenceDataStoreFactory.create(
      corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
      scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
      produceFile = {
        dsFile.parentFile?.mkdirs()
        dsFile
      },
    )
  val dataStoreWriteMutex = Mutex()
  val mirrorLock = Any()
  var mirrorGeneration = 0L
  var resetFloorGen = 0L
  var calibFastGen = 0L
  var wandModeFastGen = 0L
  var wifiOnlyFastGen = 0L
  var voiceEnabledFastGen = 0L
  var voiceModeFastGen = 0L
  var userStoppedFastGen = 0L
  var bgDesiredFastGen = 0L

  var calibAppliedGen = 0L
  var wandModeAppliedGen = 0L
  var wifiOnlyAppliedGen = 0L
  var voiceEnabledAppliedGen = 0L
  var voiceModeAppliedGen = 0L
  var userStoppedAppliedGen = 0L
  var bgDesiredAppliedGen = 0L
}

data class PersistedAppStateSnapshot(
  val calibration: CalibrationSettings = CalibrationSettings.minimalistDefaults(),
  val userStoppedDetector: Boolean = false,
  val backgroundServiceDesired: Boolean = false,
)

class GesturePreferencesRepository(private val context: Context) {

  private object Keys {
    val SCHEMA_VERSION = intPreferencesKey("prefs_schema_version")
    val SENSITIVITY = floatPreferencesKey("sensitivity")
    val COOLDOWN_MS = intPreferencesKey("cooldown_ms")
    val HOLD_DURATION_MS = intPreferencesKey("hold_duration_ms")
    val MIRROR_HORIZONTAL = booleanPreferencesKey("mirror_horizontal")
    val HAPTIC_FEEDBACK = booleanPreferencesKey("haptic_feedback")
    val FPS_MODE = stringPreferencesKey("fps_mode")
    val ENABLE_KALMAN_ROI = booleanPreferencesKey("enable_kalman_roi")
    val IMU_COMPENSATION = booleanPreferencesKey("imu_compensation")
    val WAND_POINTER_MODE = stringPreferencesKey("wand_pointer_mode")
    val ADAPTIVE_LOW_LIGHT = booleanPreferencesKey("adaptive_low_light")
    val ENABLE_BIMANUAL_GESTURES = booleanPreferencesKey("enable_bimanual_gestures")
    val WIFI_ONLY_MODEL_DOWNLOAD = booleanPreferencesKey("wifi_only_model_download")
    val ENABLE_VOICE_CONTROL = booleanPreferencesKey("enable_voice_control")
    val VOICE_PROTECTION_MODE = stringPreferencesKey("voice_protection_mode")
    val USER_STOPPED_DETECTOR = booleanPreferencesKey("user_stopped_detector")
    val BACKGROUND_SERVICE_DESIRED = booleanPreferencesKey("background_service_desired")
  }

  private object MirrorKeys {
    const val SEEDED = "mirror_seeded"
    const val SCHEMA_VERSION = "prefs_schema_version"
    const val SENSITIVITY = "sensitivity"
    const val COOLDOWN_MS = "cooldown_ms"
    const val HOLD_DURATION_MS = "hold_duration_ms"
    const val MIRROR_HORIZONTAL = "mirror_horizontal"
    const val HAPTIC_FEEDBACK = "haptic_feedback"
    const val FPS_MODE = "fps_mode"
    const val ENABLE_KALMAN_ROI = "enable_kalman_roi"
    const val IMU_COMPENSATION = "imu_compensation"
    const val WAND_POINTER_MODE = "wand_pointer_mode"
    const val ADAPTIVE_LOW_LIGHT = "adaptive_low_light"
    const val ENABLE_BIMANUAL_GESTURES = "enable_bimanual_gestures"
    const val WIFI_ONLY_MODEL_DOWNLOAD = "wifi_only_model_download"
    const val ENABLE_VOICE_CONTROL = "enable_voice_control"
    const val VOICE_PROTECTION_MODE = "voice_protection_mode"
    const val USER_STOPPED_DETECTOR = "user_stopped_detector"
    const val BACKGROUND_SERVICE_DESIRED = "background_service_desired"
  }

  companion object {
    const val CURRENT_SCHEMA_VERSION = 2
    private val storeHolders = ConcurrentHashMap<String, StoreHolder>()

    private fun resolveDataStoreFile(appContext: Context): File =
      File(appContext.filesDir, "datastore/$DATASTORE_FILE_NAME.preferences_pb")

    private fun getOrCreateStoreHolder(dsFile: File): StoreHolder {
      val key = runCatching { dsFile.canonicalPath }.getOrElse { dsFile.absolutePath }
      return storeHolders.computeIfAbsent(key) { StoreHolder(dsFile) }
    }

    fun defaultActionFor(gesture: GestureType): DeviceAction =
      when (gesture) {
        GestureType.SWIPE_RIGHT -> DeviceAction.TOUCH_SWIPE_LEFT
        GestureType.SWIPE_LEFT -> DeviceAction.GLOBAL_BACK
        GestureType.PEACE_V -> DeviceAction.GLOBAL_HOME
        GestureType.THREE_FINGERS -> DeviceAction.GLOBAL_RECENTS
        GestureType.FIST_GRAB -> DeviceAction.MEDIA_PLAY_PAUSE
        else -> DeviceAction.NONE
      }

    fun defaultEnabledFor(gesture: GestureType): Boolean =
      gesture in GestureType.MINIMALIST_ACTIVE

    fun minimalistMappings(): List<GestureMappingConfig> =
      GestureType.MINIMALIST_ACTIVE.map { gesture ->
        GestureMappingConfig(
          gesture = gesture,
          action = defaultActionFor(gesture),
          enabled = true,
        )
      }
  }

  private val appContext: Context = context.applicationContext ?: context
  private val dsFile: File = resolveDataStoreFile(appContext)
  private val holder: StoreHolder = getOrCreateStoreHolder(dsFile)

  private val fastMirror: SharedPreferences
    get() = appContext.getSharedPreferences(FAST_MIRROR_PREFS_NAME, Context.MODE_PRIVATE)

  val calibrationFlow: Flow<CalibrationSettings> =
    holder.dataStore.data
      .catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
      }
      .map { prefs -> readCalibration(prefs) }

  val userStoppedDetectorFlow: Flow<Boolean> =
    holder.dataStore.data
      .catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
      }
      .map { prefs -> prefs[Keys.USER_STOPPED_DETECTOR] ?: false }

  val backgroundServiceDesiredFlow: Flow<Boolean> =
    holder.dataStore.data
      .catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
      }
      .map { prefs -> prefs[Keys.BACKGROUND_SERVICE_DESIRED] ?: false }

  val mappingsFlow: Flow<List<GestureMappingConfig>> = flowOf(minimalistMappings())

  fun nextWriteTicket(): Long = synchronized(holder.mirrorLock) { ++holder.mirrorGeneration }

  /**
   * Reads synchronously available startup flags when either the fast mirror is populated or no
   * DataStore `.preferences_pb` file exists on disk yet (fresh install). Returns null only during a
   * one-time upgrade when `.preferences_pb` exists on disk before the fast mirror was ever written.
   */
  fun readSyncStartupSnapshotOrNull(): PersistedAppStateSnapshot? {
    val defaults = CalibrationSettings.minimalistDefaults()
    synchronized(holder.mirrorLock) {
      val mirror = fastMirror
      val isVersionMatchedSeed =
        mirror.getBoolean(MirrorKeys.SEEDED, false) &&
          mirror.getInt(MirrorKeys.SCHEMA_VERSION, 0) == CURRENT_SCHEMA_VERSION
      if (isVersionMatchedSeed) {
        val fpsMode =
          mirror.getString(MirrorKeys.FPS_MODE, defaults.fpsMode.name)?.let {
            runCatching { AnalysisFpsMode.valueOf(it) }.getOrNull()
          } ?: defaults.fpsMode
        val wandMode =
          mirror.getString(MirrorKeys.WAND_POINTER_MODE, defaults.wandPointerMode.name)?.let {
            runCatching { WandPointerMode.valueOf(it) }.getOrNull()
          } ?: defaults.wandPointerMode
        val voiceMode =
          mirror.getString(MirrorKeys.VOICE_PROTECTION_MODE, defaults.voiceProtectionMode.name)?.let {
            runCatching { VoiceProtectionMode.valueOf(it) }.getOrNull()
          } ?: defaults.voiceProtectionMode
        val calibration =
          sanitizeCalibration(
            defaults.copy(
              sensitivity = mirror.getFloat(MirrorKeys.SENSITIVITY, defaults.sensitivity),
              cooldownMs = mirror.getInt(MirrorKeys.COOLDOWN_MS, defaults.cooldownMs),
              holdDurationMs = mirror.getInt(MirrorKeys.HOLD_DURATION_MS, defaults.holdDurationMs),
              mirrorHorizontal = mirror.getBoolean(MirrorKeys.MIRROR_HORIZONTAL, defaults.mirrorHorizontal),
              hapticFeedback = mirror.getBoolean(MirrorKeys.HAPTIC_FEEDBACK, defaults.hapticFeedback),
              fpsMode = fpsMode,
              enableKalmanRoi = mirror.getBoolean(MirrorKeys.ENABLE_KALMAN_ROI, defaults.enableKalmanRoi),
              imuCompensationEnabled = mirror.getBoolean(MirrorKeys.IMU_COMPENSATION, defaults.imuCompensationEnabled),
              wandPointerMode = wandMode,
              adaptiveLowLightEnabled = mirror.getBoolean(MirrorKeys.ADAPTIVE_LOW_LIGHT, defaults.adaptiveLowLightEnabled),
              enableBimanualGestures = mirror.getBoolean(MirrorKeys.ENABLE_BIMANUAL_GESTURES, defaults.enableBimanualGestures),
              wifiOnlyModelDownload = mirror.getBoolean(MirrorKeys.WIFI_ONLY_MODEL_DOWNLOAD, defaults.wifiOnlyModelDownload),
              enableVoiceControl = mirror.getBoolean(MirrorKeys.ENABLE_VOICE_CONTROL, defaults.enableVoiceControl),
              voiceProtectionMode = voiceMode,
            )
          )
        val userStopped = mirror.getBoolean(MirrorKeys.USER_STOPPED_DETECTOR, false)
        val bgDesired = mirror.getBoolean(MirrorKeys.BACKGROUND_SERVICE_DESIRED, false)
        return PersistedAppStateSnapshot(
          calibration = calibration,
          userStoppedDetector = userStopped,
          backgroundServiceDesired = bgDesired,
        )
      }

      if (!dsFile.exists()) {
        val wandMode =
          mirror.getString(MirrorKeys.WAND_POINTER_MODE, defaults.wandPointerMode.name)?.let {
            runCatching { WandPointerMode.valueOf(it) }.getOrNull()
          } ?: defaults.wandPointerMode
        val wifiOnly = mirror.getBoolean(MirrorKeys.WIFI_ONLY_MODEL_DOWNLOAD, defaults.wifiOnlyModelDownload)
        val voiceEnabled = mirror.getBoolean(MirrorKeys.ENABLE_VOICE_CONTROL, defaults.enableVoiceControl)
        val voiceMode =
          mirror.getString(MirrorKeys.VOICE_PROTECTION_MODE, defaults.voiceProtectionMode.name)?.let {
            runCatching { VoiceProtectionMode.valueOf(it) }.getOrNull()
          } ?: defaults.voiceProtectionMode
        return PersistedAppStateSnapshot(
          calibration =
            defaults.copy(
              wandPointerMode = wandMode,
              wifiOnlyModelDownload = wifiOnly,
              enableVoiceControl = voiceEnabled,
              voiceProtectionMode = voiceMode,
            ),
          userStoppedDetector = mirror.getBoolean(MirrorKeys.USER_STOPPED_DETECTOR, false),
          backgroundServiceDesired = mirror.getBoolean(MirrorKeys.BACKGROUND_SERVICE_DESIRED, false),
        )
      }
      return null
    }
  }

  private fun buildSnapshotFromPrefs(prefs: Preferences): PersistedAppStateSnapshot =
    PersistedAppStateSnapshot(
      calibration = readCalibration(prefs),
      userStoppedDetector = prefs[Keys.USER_STOPPED_DETECTOR] ?: false,
      backgroundServiceDesired = prefs[Keys.BACKGROUND_SERVICE_DESIRED] ?: false,
    )

  suspend fun migrateIfNeeded() {
    withContext(Dispatchers.IO) {
      holder.dataStoreWriteMutex.withLock {
        val opGen = synchronized(holder.mirrorLock) { holder.mirrorGeneration }
        val updatedPrefs =
          holder.dataStore.edit { prefs ->
            val storedVersion = prefs[Keys.SCHEMA_VERSION] ?: 0
            if (storedVersion < CURRENT_SCHEMA_VERSION) {
              val sanitized = readCalibration(prefs)
              writeCalibrationToMutable(prefs, sanitized)
              prefs[Keys.SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            }
          }
        syncFastMirror(buildSnapshotFromPrefs(updatedPrefs), expectedGen = opGen)
      }
    }
  }

  suspend fun readInitialSnapshot(): PersistedAppStateSnapshot =
    withContext(Dispatchers.IO) {
      migrateIfNeeded()
      holder.dataStoreWriteMutex.withLock {
        val opGen = synchronized(holder.mirrorLock) { holder.mirrorGeneration }
        val prefs =
          holder.dataStore.data
            .catch { e ->
              if (e is IOException) emit(emptyPreferences()) else throw e
            }
            .first()
        val snapshot = buildSnapshotFromPrefs(prefs)
        syncFastMirror(snapshot, expectedGen = opGen)
        snapshot
      }
    }

  fun syncFastMirror(
    snapshot: PersistedAppStateSnapshot,
    expectedGen: Long = synchronized(holder.mirrorLock) { holder.mirrorGeneration },
  ) {
    val cal = sanitizeCalibration(snapshot.calibration)
    synchronized(holder.mirrorLock) {
      val editor =
        fastMirror
          .edit()
          .putBoolean(MirrorKeys.SEEDED, true)
          .putInt(MirrorKeys.SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)

      if (holder.calibFastGen <= expectedGen) {
        editor
          .putFloat(MirrorKeys.SENSITIVITY, cal.sensitivity)
          .putInt(MirrorKeys.COOLDOWN_MS, cal.cooldownMs)
          .putInt(MirrorKeys.HOLD_DURATION_MS, cal.holdDurationMs)
          .putBoolean(MirrorKeys.MIRROR_HORIZONTAL, cal.mirrorHorizontal)
          .putBoolean(MirrorKeys.HAPTIC_FEEDBACK, cal.hapticFeedback)
          .putString(MirrorKeys.FPS_MODE, cal.fpsMode.name)
          .putBoolean(MirrorKeys.ENABLE_KALMAN_ROI, cal.enableKalmanRoi)
          .putBoolean(MirrorKeys.IMU_COMPENSATION, cal.imuCompensationEnabled)
          .putBoolean(MirrorKeys.ADAPTIVE_LOW_LIGHT, cal.adaptiveLowLightEnabled)
          .putBoolean(MirrorKeys.ENABLE_BIMANUAL_GESTURES, cal.enableBimanualGestures)
      }
      if (holder.wandModeFastGen <= expectedGen) {
        editor.putString(MirrorKeys.WAND_POINTER_MODE, cal.wandPointerMode.name)
      }
      if (holder.wifiOnlyFastGen <= expectedGen) {
        editor.putBoolean(MirrorKeys.WIFI_ONLY_MODEL_DOWNLOAD, cal.wifiOnlyModelDownload)
      }
      if (holder.voiceEnabledFastGen <= expectedGen) {
        editor.putBoolean(MirrorKeys.ENABLE_VOICE_CONTROL, cal.enableVoiceControl)
      }
      if (holder.voiceModeFastGen <= expectedGen) {
        editor.putString(MirrorKeys.VOICE_PROTECTION_MODE, cal.voiceProtectionMode.name)
      }
      if (holder.userStoppedFastGen <= expectedGen) {
        editor.putBoolean(MirrorKeys.USER_STOPPED_DETECTOR, snapshot.userStoppedDetector)
      }
      if (holder.bgDesiredFastGen <= expectedGen) {
        editor.putBoolean(MirrorKeys.BACKGROUND_SERVICE_DESIRED, snapshot.backgroundServiceDesired)
      }
      editor.apply()
    }
  }

  fun cacheWandPointerModeFast(mode: WandPointerMode): Long =
    synchronized(holder.mirrorLock) {
      val nextGen = ++holder.mirrorGeneration
      holder.wandModeFastGen = nextGen
      fastMirror
        .edit()
        .putString(MirrorKeys.WAND_POINTER_MODE, mode.name)
        .apply()
      nextGen
    }

  fun cacheWifiOnlyModelDownloadFast(enabled: Boolean): Long =
    synchronized(holder.mirrorLock) {
      val nextGen = ++holder.mirrorGeneration
      holder.wifiOnlyFastGen = nextGen
      fastMirror
        .edit()
        .putBoolean(MirrorKeys.WIFI_ONLY_MODEL_DOWNLOAD, enabled)
        .apply()
      nextGen
    }

  fun cacheVoiceControlEnabledFast(enabled: Boolean): Long =
    synchronized(holder.mirrorLock) {
      val nextGen = ++holder.mirrorGeneration
      holder.voiceEnabledFastGen = nextGen
      fastMirror
        .edit()
        .putBoolean(MirrorKeys.ENABLE_VOICE_CONTROL, enabled)
        .apply()
      nextGen
    }

  fun cacheVoiceProtectionModeFast(mode: VoiceProtectionMode): Long =
    synchronized(holder.mirrorLock) {
      val nextGen = ++holder.mirrorGeneration
      holder.voiceModeFastGen = nextGen
      fastMirror
        .edit()
        .putString(MirrorKeys.VOICE_PROTECTION_MODE, mode.name)
        .apply()
      nextGen
    }

  fun cacheUserStoppedDetectorFast(stopped: Boolean): Long =
    synchronized(holder.mirrorLock) {
      val nextGen = ++holder.mirrorGeneration
      holder.userStoppedFastGen = nextGen
      fastMirror
        .edit()
        .putBoolean(MirrorKeys.USER_STOPPED_DETECTOR, stopped)
        .apply()
      nextGen
    }

  fun cacheBackgroundServiceDesiredFast(desired: Boolean): Long =
    synchronized(holder.mirrorLock) {
      val nextGen = ++holder.mirrorGeneration
      holder.bgDesiredFastGen = nextGen
      fastMirror
        .edit()
        .putBoolean(MirrorKeys.BACKGROUND_SERVICE_DESIRED, desired)
        .apply()
      nextGen
    }

  @VisibleForTesting
  internal fun currentMirrorGenerationForTest(): Long =
    synchronized(holder.mirrorLock) { holder.mirrorGeneration }

  @VisibleForTesting
  internal fun syncFastMirrorIfUnchangedForTest(
    snapshot: PersistedAppStateSnapshot,
    expectedGen: Long,
  ) {
    syncFastMirror(snapshot, expectedGen)
  }

  @VisibleForTesting
  internal fun setMirrorSchemaVersionForTest(version: Int) {
    synchronized(holder.mirrorLock) {
      fastMirror.edit().putInt(MirrorKeys.SCHEMA_VERSION, version).apply()
    }
  }

  suspend fun updateCalibration(
    ticket: Long = nextWriteTicket(),
    transform: (CalibrationSettings) -> CalibrationSettings,
  ): Boolean {
    return withContext(Dispatchers.IO) {
      holder.dataStoreWriteMutex.withLock {
        val accepted =
          synchronized(holder.mirrorLock) {
            if (
              ticket < holder.calibAppliedGen ||
                ticket < holder.calibFastGen ||
                ticket < holder.resetFloorGen
            ) {
              false
            } else {
              holder.calibAppliedGen = ticket
              holder.calibFastGen = maxOf(holder.calibFastGen, ticket)
              true
            }
          }
        if (!accepted) return@withLock false
        val opGen = synchronized(holder.mirrorLock) { holder.mirrorGeneration }
        val updatedPrefs =
          holder.dataStore.edit { prefs ->
            val current = readCalibration(prefs)
            val next = sanitizeCalibration(transform(current))
            prefs[Keys.SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            writeCalibrationToMutable(prefs, next)
          }
        syncFastMirror(buildSnapshotFromPrefs(updatedPrefs), expectedGen = opGen)
        true
      }
    }
  }

  suspend fun setWandPointerMode(
    mode: WandPointerMode,
    ticket: Long = nextWriteTicket(),
  ): Boolean {
    return withContext(Dispatchers.IO) {
      holder.dataStoreWriteMutex.withLock {
        val accepted =
          synchronized(holder.mirrorLock) {
            if (
              ticket < holder.wandModeAppliedGen ||
                ticket < holder.wandModeFastGen ||
                ticket < holder.resetFloorGen
            ) {
              false
            } else {
              holder.wandModeAppliedGen = ticket
              holder.wandModeFastGen = maxOf(holder.wandModeFastGen, ticket)
              true
            }
          }
        if (!accepted) return@withLock false
        val opGen = synchronized(holder.mirrorLock) { holder.mirrorGeneration }
        val updatedPrefs =
          holder.dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            prefs[Keys.WAND_POINTER_MODE] = mode.name
          }
        syncFastMirror(buildSnapshotFromPrefs(updatedPrefs), expectedGen = opGen)
        true
      }
    }
  }

  suspend fun setWifiOnlyModelDownload(
    enabled: Boolean,
    ticket: Long = nextWriteTicket(),
  ): Boolean {
    return withContext(Dispatchers.IO) {
      holder.dataStoreWriteMutex.withLock {
        val accepted =
          synchronized(holder.mirrorLock) {
            if (
              ticket < holder.wifiOnlyAppliedGen ||
                ticket < holder.wifiOnlyFastGen ||
                ticket < holder.resetFloorGen
            ) {
              false
            } else {
              holder.wifiOnlyAppliedGen = ticket
              holder.wifiOnlyFastGen = maxOf(holder.wifiOnlyFastGen, ticket)
              true
            }
          }
        if (!accepted) return@withLock false
        val opGen = synchronized(holder.mirrorLock) { holder.mirrorGeneration }
        val updatedPrefs =
          holder.dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            prefs[Keys.WIFI_ONLY_MODEL_DOWNLOAD] = enabled
          }
        syncFastMirror(buildSnapshotFromPrefs(updatedPrefs), expectedGen = opGen)
        true
      }
    }
  }

  suspend fun setVoiceControlEnabled(
    enabled: Boolean,
    ticket: Long = nextWriteTicket(),
  ): Boolean {
    return withContext(Dispatchers.IO) {
      holder.dataStoreWriteMutex.withLock {
        val accepted =
          synchronized(holder.mirrorLock) {
            if (
              ticket < holder.voiceEnabledAppliedGen ||
                ticket < holder.voiceEnabledFastGen ||
                ticket < holder.resetFloorGen
            ) {
              false
            } else {
              holder.voiceEnabledAppliedGen = ticket
              holder.voiceEnabledFastGen = maxOf(holder.voiceEnabledFastGen, ticket)
              true
            }
          }
        if (!accepted) return@withLock false
        val opGen = synchronized(holder.mirrorLock) { holder.mirrorGeneration }
        val updatedPrefs =
          holder.dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            prefs[Keys.ENABLE_VOICE_CONTROL] = enabled
          }
        syncFastMirror(buildSnapshotFromPrefs(updatedPrefs), expectedGen = opGen)
        true
      }
    }
  }

  suspend fun setVoiceProtectionMode(
    mode: VoiceProtectionMode,
    ticket: Long = nextWriteTicket(),
  ): Boolean {
    return withContext(Dispatchers.IO) {
      holder.dataStoreWriteMutex.withLock {
        val accepted =
          synchronized(holder.mirrorLock) {
            if (
              ticket < holder.voiceModeAppliedGen ||
                ticket < holder.voiceModeFastGen ||
                ticket < holder.resetFloorGen
            ) {
              false
            } else {
              holder.voiceModeAppliedGen = ticket
              holder.voiceModeFastGen = maxOf(holder.voiceModeFastGen, ticket)
              true
            }
          }
        if (!accepted) return@withLock false
        val opGen = synchronized(holder.mirrorLock) { holder.mirrorGeneration }
        val updatedPrefs =
          holder.dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            prefs[Keys.VOICE_PROTECTION_MODE] = mode.name
          }
        syncFastMirror(buildSnapshotFromPrefs(updatedPrefs), expectedGen = opGen)
        true
      }
    }
  }

  suspend fun setUserStoppedDetector(
    stopped: Boolean,
    ticket: Long? = null,
  ): Boolean {
    val resolvedTicket =
      if (ticket != null) {
        synchronized(holder.mirrorLock) {
          if (ticket >= holder.userStoppedFastGen && ticket >= holder.resetFloorGen) {
            holder.userStoppedFastGen = ticket
            fastMirror
              .edit()
              .putBoolean(MirrorKeys.USER_STOPPED_DETECTOR, stopped)
              .apply()
          }
          ticket
        }
      } else {
        synchronized(holder.mirrorLock) {
          val nextGen = ++holder.mirrorGeneration
          holder.userStoppedFastGen = nextGen
          fastMirror
            .edit()
            .putBoolean(MirrorKeys.USER_STOPPED_DETECTOR, stopped)
            .apply()
          nextGen
        }
      }
    return withContext(Dispatchers.IO) {
      holder.dataStoreWriteMutex.withLock {
        val accepted =
          synchronized(holder.mirrorLock) {
            if (
              resolvedTicket < holder.userStoppedAppliedGen ||
                resolvedTicket < holder.userStoppedFastGen ||
                resolvedTicket < holder.resetFloorGen
            ) {
              false
            } else {
              holder.userStoppedAppliedGen = resolvedTicket
              true
            }
          }
        if (!accepted) return@withLock false
        val opGen = synchronized(holder.mirrorLock) { holder.mirrorGeneration }
        val updatedPrefs =
          holder.dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            prefs[Keys.USER_STOPPED_DETECTOR] = stopped
          }
        syncFastMirror(buildSnapshotFromPrefs(updatedPrefs), expectedGen = opGen)
        true
      }
    }
  }

  suspend fun setBackgroundServiceDesired(
    desired: Boolean,
    ticket: Long? = null,
  ): Boolean {
    val resolvedTicket =
      if (ticket != null) {
        synchronized(holder.mirrorLock) {
          if (ticket >= holder.bgDesiredFastGen && ticket >= holder.resetFloorGen) {
            holder.bgDesiredFastGen = ticket
            fastMirror
              .edit()
              .putBoolean(MirrorKeys.BACKGROUND_SERVICE_DESIRED, desired)
              .apply()
          }
          ticket
        }
      } else {
        synchronized(holder.mirrorLock) {
          val nextGen = ++holder.mirrorGeneration
          holder.bgDesiredFastGen = nextGen
          fastMirror
            .edit()
            .putBoolean(MirrorKeys.BACKGROUND_SERVICE_DESIRED, desired)
            .apply()
          nextGen
        }
      }
    return withContext(Dispatchers.IO) {
      holder.dataStoreWriteMutex.withLock {
        val accepted =
          synchronized(holder.mirrorLock) {
            if (
              resolvedTicket < holder.bgDesiredAppliedGen ||
                resolvedTicket < holder.bgDesiredFastGen ||
                resolvedTicket < holder.resetFloorGen
            ) {
              false
            } else {
              holder.bgDesiredAppliedGen = resolvedTicket
              true
            }
          }
        if (!accepted) return@withLock false
        val opGen = synchronized(holder.mirrorLock) { holder.mirrorGeneration }
        val updatedPrefs =
          holder.dataStore.edit { prefs ->
            prefs[Keys.SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
            prefs[Keys.BACKGROUND_SERVICE_DESIRED] = desired
          }
        syncFastMirror(buildSnapshotFromPrefs(updatedPrefs), expectedGen = opGen)
        true
      }
    }
  }

  suspend fun resetDefaults() {
    withContext(Dispatchers.IO) {
      holder.dataStoreWriteMutex.withLock {
        val opGen =
          synchronized(holder.mirrorLock) {
            val nextGen = ++holder.mirrorGeneration
            holder.resetFloorGen = nextGen
            holder.calibAppliedGen = nextGen
            holder.wandModeAppliedGen = nextGen
            holder.wifiOnlyAppliedGen = nextGen
            holder.voiceEnabledAppliedGen = nextGen
            holder.voiceModeAppliedGen = nextGen
            holder.userStoppedAppliedGen = nextGen
            holder.bgDesiredAppliedGen = nextGen
            holder.calibFastGen = nextGen
            holder.wandModeFastGen = nextGen
            holder.wifiOnlyFastGen = nextGen
            holder.voiceEnabledFastGen = nextGen
            holder.voiceModeFastGen = nextGen
            holder.userStoppedFastGen = nextGen
            holder.bgDesiredFastGen = nextGen
            nextGen
          }
        holder.dataStore.edit { prefs ->
          prefs.clear()
          prefs[Keys.SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }
        syncFastMirror(PersistedAppStateSnapshot(), expectedGen = opGen)
      }
    }
  }

  private fun writeCalibrationToMutable(
    prefs: androidx.datastore.preferences.core.MutablePreferences,
    next: CalibrationSettings,
  ) {
    prefs[Keys.SENSITIVITY] = next.sensitivity
    prefs[Keys.COOLDOWN_MS] = next.cooldownMs
    prefs[Keys.HOLD_DURATION_MS] = next.holdDurationMs
    prefs[Keys.MIRROR_HORIZONTAL] = next.mirrorHorizontal
    prefs[Keys.HAPTIC_FEEDBACK] = next.hapticFeedback
    prefs[Keys.FPS_MODE] = next.fpsMode.name
    prefs[Keys.ENABLE_KALMAN_ROI] = next.enableKalmanRoi
    prefs[Keys.IMU_COMPENSATION] = next.imuCompensationEnabled
    prefs[Keys.WAND_POINTER_MODE] = next.wandPointerMode.name
    prefs[Keys.ADAPTIVE_LOW_LIGHT] = next.adaptiveLowLightEnabled
    prefs[Keys.ENABLE_BIMANUAL_GESTURES] = next.enableBimanualGestures
    prefs[Keys.WIFI_ONLY_MODEL_DOWNLOAD] = next.wifiOnlyModelDownload
    prefs[Keys.ENABLE_VOICE_CONTROL] = next.enableVoiceControl
    prefs[Keys.VOICE_PROTECTION_MODE] = next.voiceProtectionMode.name
  }

  private fun readCalibration(prefs: Preferences): CalibrationSettings {
    val defaults = CalibrationSettings.minimalistDefaults()
    return sanitizeCalibration(
      defaults.copy(
        sensitivity = prefs[Keys.SENSITIVITY] ?: defaults.sensitivity,
        cooldownMs = prefs[Keys.COOLDOWN_MS] ?: defaults.cooldownMs,
        holdDurationMs = prefs[Keys.HOLD_DURATION_MS] ?: defaults.holdDurationMs,
        mirrorHorizontal = prefs[Keys.MIRROR_HORIZONTAL] ?: defaults.mirrorHorizontal,
        hapticFeedback = prefs[Keys.HAPTIC_FEEDBACK] ?: defaults.hapticFeedback,
        fpsMode =
          prefs[Keys.FPS_MODE]?.let { runCatching { AnalysisFpsMode.valueOf(it) }.getOrNull() }
            ?: defaults.fpsMode,
        enableKalmanRoi = prefs[Keys.ENABLE_KALMAN_ROI] ?: defaults.enableKalmanRoi,
        imuCompensationEnabled = prefs[Keys.IMU_COMPENSATION] ?: defaults.imuCompensationEnabled,
        wandPointerMode =
          prefs[Keys.WAND_POINTER_MODE]?.let {
            runCatching { WandPointerMode.valueOf(it) }.getOrNull()
          } ?: defaults.wandPointerMode,
        adaptiveLowLightEnabled =
          prefs[Keys.ADAPTIVE_LOW_LIGHT] ?: defaults.adaptiveLowLightEnabled,
        enableBimanualGestures =
          prefs[Keys.ENABLE_BIMANUAL_GESTURES] ?: defaults.enableBimanualGestures,
        wifiOnlyModelDownload =
          prefs[Keys.WIFI_ONLY_MODEL_DOWNLOAD] ?: defaults.wifiOnlyModelDownload,
        enableVoiceControl =
          prefs[Keys.ENABLE_VOICE_CONTROL] ?: defaults.enableVoiceControl,
        voiceProtectionMode =
          prefs[Keys.VOICE_PROTECTION_MODE]?.let {
            runCatching { VoiceProtectionMode.valueOf(it) }.getOrNull()
          } ?: defaults.voiceProtectionMode,
      )
    )
  }

  private fun sanitizeCalibration(settings: CalibrationSettings): CalibrationSettings =
    CalibrationSettings.minimalistDefaults().copy(
      sensitivity = settings.sensitivity.coerceIn(0.15f, 1.0f),
      cooldownMs = settings.cooldownMs.coerceIn(350, 2000),
      holdDurationMs = settings.holdDurationMs.coerceIn(220, 1500),
      mirrorHorizontal = settings.mirrorHorizontal,
      hapticFeedback = settings.hapticFeedback,
      fpsMode = settings.fpsMode,
      enableKalmanRoi = settings.enableKalmanRoi,
      imuCompensationEnabled = settings.imuCompensationEnabled,
      wandPointerMode = settings.wandPointerMode,
      adaptiveLowLightEnabled = settings.adaptiveLowLightEnabled,
      enableBimanualGestures = settings.enableBimanualGestures,
      wifiOnlyModelDownload = settings.wifiOnlyModelDownload,
      enableVoiceControl = settings.enableVoiceControl,
      voiceProtectionMode = settings.voiceProtectionMode,
    )
}
