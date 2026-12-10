plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

android {
  namespace = "com.aistudio.gestocam.vnxrkq"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.gestocam.vnxrkq"
    minSdk = 24
    targetSdk = 36
    versionCode = 2
    versionName = "1.1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = System.getenv("KEY_ALIAS") ?: "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all { testTask ->
        testTask.minHeapSize = "256m"
        testTask.maxHeapSize = "2048m"
        testTask.forkEvery = 1L
        testTask.jvmArgs("-XX:+UseG1GC")
        testTask.systemProperty(
          "robolectric.dependency.repo.url",
          "https://maven-central.storage-download.googleapis.com/maven2",
        )
        testTask.systemProperty("robolectric.dependency.repo.id", "mavenCentral")
        testTask.systemProperty("robolectric.logging.enabled", "true")
        testTask.systemProperty("sun.net.client.defaultConnectTimeout", "15000")
        testTask.systemProperty("sun.net.client.defaultReadTimeout", "60000")
        testTask.testLogging {
          events(
            org.gradle.api.tasks.testing.logging.TestLogEvent.STARTED,
            org.gradle.api.tasks.testing.logging.TestLogEvent.PASSED,
            org.gradle.api.tasks.testing.logging.TestLogEvent.SKIPPED,
            org.gradle.api.tasks.testing.logging.TestLogEvent.FAILED,
          )
          showStandardStreams = true
          showExceptions = true
          showCauses = true
          showStackTraces = true
          exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  androidResources {
    noCompress += listOf("task", "tflite")
  }
  packaging {
    jniLibs {
      useLegacyPackaging = false
    }
  }
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.service)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.mediapipe.tasks.vision)
  implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
  implementation(libs.vosk.android) {
    exclude(group = "net.java.dev.jna", module = "jna")
  }
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
}

abstract class EnsureDebugKeystoreTask
@javax.inject.Inject
constructor(private val execOperations: org.gradle.process.ExecOperations) :
  org.gradle.api.DefaultTask() {
  @get:org.gradle.api.tasks.OutputFile
  abstract val keystoreFile: org.gradle.api.file.RegularFileProperty

  @get:org.gradle.api.tasks.Input
  abstract val javaHomePath: org.gradle.api.provider.Property<String>

  @get:org.gradle.api.tasks.Input
  abstract val osName: org.gradle.api.provider.Property<String>

  @org.gradle.api.tasks.TaskAction
  fun generateIfMissing() {
    val target = keystoreFile.get().asFile
    if (target.exists()) return
    target.parentFile?.mkdirs()
    val isWindows = osName.get().contains("win", ignoreCase = true)
    val keytoolCandidate = File(javaHomePath.get(), if (isWindows) "bin/keytool.exe" else "bin/keytool")
    val keytoolCmd = if (keytoolCandidate.exists()) keytoolCandidate.absolutePath else "keytool"
    execOperations.exec {
      commandLine(
        keytoolCmd,
        "-genkeypair",
        "-v",
        "-keystore",
        target.absolutePath,
        "-storetype",
        "PKCS12",
        "-alias",
        "androiddebugkey",
        "-keyalg",
        "RSA",
        "-keysize",
        "2048",
        "-validity",
        "10000",
        "-storepass",
        "android",
        "-keypass",
        "android",
        "-dname",
        "CN=Android Debug,O=Android,C=US",
      )
    }
  }
}

val rootDebugKeystore = rootProject.layout.projectDirectory.file("debug.keystore")

val ensureDebugKeystore =
  tasks.register<EnsureDebugKeystoreTask>("ensureDebugKeystore") {
    keystoreFile.set(rootDebugKeystore)
    javaHomePath.set(providers.systemProperty("java.home"))
    osName.set(providers.systemProperty("os.name"))
    onlyIf { !keystoreFile.get().asFile.exists() }
  }

tasks
  .matching { it.name == "validateSigningDebug" || it.name == "packageDebug" }
  .configureEach { dependsOn(ensureDebugKeystore) }

