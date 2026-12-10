import java.io.File
import java.util.Properties

pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

// Auto-create local.properties if absent and ANDROID_HOME / ANDROID_SDK_ROOT are unset,
// probing PATH tools and standard SDK locations so fresh checkouts/ZIPs build directly.
runCatching {
  val localPropsFile = File(settingsDir, "local.properties")
  val hasEnvSdk =
    listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")
      .mapNotNull { envName -> System.getenv(envName)?.trim()?.takeIf { it.isNotEmpty() } }
      .any { File(it).isDirectory }
  val hasPropSdk =
    System.getProperty("android.home")?.trim()?.takeIf { it.isNotEmpty() }?.let {
      File(it).isDirectory
    } == true

  if (!localPropsFile.exists() && !hasEnvSdk && !hasPropSdk) {
    val pathCandidates =
      System.getenv("PATH")
        .orEmpty()
        .split(File.pathSeparatorChar)
        .filter { it.isNotBlank() }
        .flatMap { entry ->
          val binDir = File(entry)
          listOfNotNull(
            binDir.takeIf { File(it, "adb").isFile || File(it, "adb.exe").isFile }?.parentFile,
            binDir
              .takeIf { File(it, "sdkmanager").isFile || File(it, "sdkmanager.bat").isFile }
              ?.parentFile
              ?.parentFile,
            binDir
              .takeIf { File(it, "sdkmanager").isFile || File(it, "sdkmanager.bat").isFile }
              ?.parentFile
              ?.parentFile
              ?.parentFile,
          )
        }
    val homeDir = System.getProperty("user.home").orEmpty()
    val standardCandidates =
      listOfNotNull(
        File("/opt/android-sdk"),
        File("/usr/local/lib/android/sdk"),
        File("/usr/lib/android-sdk"),
        File("/workspace/android-sdk"),
        File("/root/Android/Sdk"),
        homeDir.takeIf { it.isNotEmpty() }?.let { File(it, "Android/Sdk") },
        homeDir.takeIf { it.isNotEmpty() }?.let { File(it, "Library/Android/sdk") },
        System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { File(it, "Android/Sdk") },
      )
    val detectedSdk =
      (pathCandidates + standardCandidates).firstOrNull { candidate ->
        candidate.isDirectory && File(candidate, "platforms").isDirectory
      }
    if (detectedSdk != null) {
      val props = Properties().apply { setProperty("sdk.dir", detectedSdk.absolutePath) }
      localPropsFile.writer(Charsets.UTF_8).use { writer ->
        props.store(writer, "Auto-detected Android SDK location")
      }
    }
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "GestoCam"

include(":app")
