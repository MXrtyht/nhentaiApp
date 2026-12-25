import java.util.Properties

plugins {
    // AGP 9's built-in Kotlin cannot be combined with KSP, so we keep the classic
    // Kotlin plugin (see android.builtInKotlin=false in gradle.properties).
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

/**
 * Secrets live in local.properties (git-ignored) and are surfaced through BuildConfig.
 * Never hard-code the API key in source files.
 */
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

/**
 * Resolution order: `-P<key>=...` (command line) > `local.properties` > [fallback].
 * The command-line override exists so a build can be pointed at a local tunnel or
 * mock server without editing the git-ignored secrets file.
 */
fun localProperty(key: String, fallback: String): String =
    (providers.gradleProperty(key).orNull ?: localProperties.getProperty(key) ?: fallback)
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")

/**
 * Signing values may come from `-P<key>`, the process environment (CI secrets), or
 * local.properties. Environment support lets a release workflow supply the keystore
 * without writing passwords into the workspace.
 */
fun signingProperty(key: String): String? =
    providers.gradleProperty(key).orNull
        ?: providers.environmentVariable(key).orNull
        ?: localProperties.getProperty(key)

/**
 * The signing material, read the same way.
 *
 * The keystore itself and its passwords are git-ignored -- a released APK is signed
 * for its whole install lifetime, so losing this file means no future build can
 * upgrade an installed copy, and committing it would let anyone else sign as this
 * app.
 *
 * When the properties are absent the release build is left unsigned rather than
 * failing: a contributor without the key can still `assembleRelease` to check that
 * the build works, they just cannot install the result.
 */
val releaseStoreFile: String? = signingProperty("RELEASE_STORE_FILE")
val releaseStorePassword: String? = signingProperty("RELEASE_STORE_PASSWORD")
val releaseKeyAlias: String? = signingProperty("RELEASE_KEY_ALIAS")
val releaseKeyPassword: String? = signingProperty("RELEASE_KEY_PASSWORD")
val hasReleaseSigning =
    releaseStoreFile != null && releaseStorePassword != null &&
        releaseKeyAlias != null && releaseKeyPassword != null

android {
    namespace = "com.example.nhentai"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.nhentai"
        minSdk = 26
        targetSdk = 37
        versionCode = 24
        versionName = "1.5.5"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField(
            "String",
            "BASE_URL",
            "\"${localProperty("NHENTAI_BASE_URL", "https://nhentai.net/")}\"",
        )
        // No API key is shipped. A key compiled into the APK is readable by
        // anyone who unzips it, and it would spend its owner's rate-limit budget
        // on a stranger's traffic -- see AuthInterceptor for the full reasoning.
        // Authenticated requests carry the signed-in user's own token instead.
        //
        // Intentionally pinned to a fixed client identifier rather than tracking
        // `versionName` so HTTP traffic signatures stay stable across app releases.
        buildConfigField("String", "USER_AGENT", "\"NhentaiClient/1.0.0 (android)\"")
    }

    // Ship only the locales the app is actually translated into.
    //
    // Without this, every AndroidX and Compose artefact's own translations are
    // merged into the APK -- dozens of locales' worth of strings, plus the
    // configuration splits they create. `resourceConfigurations` is deprecated in
    // AGP 9 in favour of `androidResources.localeFilters`, which is what is used
    // here; the values are BCP-47 tags, so "zh" matches values-zh.
    androidResources {
        localeFilters += listOf("en", "zh")
    }

    buildTypes {
        debug {
            isMinifyEnabled = false

            // Credentials for the login probe, which only exists in this build
            // type -- see app/src/debug/java/.../TurnstileProbeActivity.kt.
            //
            // They live here rather than in `defaultConfig` because a field
            // declared there is generated for every variant, which would put
            // these names in the release BuildConfig for a screen that the
            // release build does not contain. Reading them from local.properties
            // (git-ignored) keeps them out of the repository.
            buildConfigField(
                "String",
                "PROBE_USERNAME",
                "\"${localProperty("PROBE_USERNAME", "")}\"",
            )
            buildConfigField(
                "String",
                "PROBE_PASSWORD",
                "\"${localProperty("PROBE_PASSWORD", "")}\"",
            )
        }
        release {
            // Tree-shaking and obfuscation together.
            //
            // Both used to be off, which meant every unused class -- including
            // whole libraries added speculatively -- shipped at full size with its
            // symbols intact. Enabling it is what makes removing a dependency
            // actually remove bytes.
            //
            // `isShrinkResources` is the resource half: it drops string, drawable
            // and xml resources that no surviving code path references. It only
            // runs alongside minification, which is why the two are switched on
            // together.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )

            if (hasReleaseSigning) {
                signingConfig = signingConfigs.create("release") {
                    storeFile = rootProject.file(releaseStoreFile!!)
                    storePassword = releaseStorePassword
                    keyAlias = releaseKeyAlias
                    keyPassword = releaseKeyPassword
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    /**
     * Let unit tests call into Android classes without the framework.
     *
     * `android.util.Log` is called from several production classes that are
     * otherwise pure enough to test -- `PowSolver` logs how long a solve took, for
     * instance. Without this, a unit test touching one of those throws "Method d
     * in android.util.Log not mocked" instead of asserting anything.
     *
     * The stubs return `0`, `false` and `null`. Tests that need real framework
     * behaviour still need Robolectric; this only stops an incidental log line
     * from failing an otherwise valid test.
     */
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

/**
 * Several AndroidX artefacts are compiled against a newer Kotlin than the Hilt
 * processor can read (it rejects metadata 2.4.x). Pin the Kotlin/Serialization
 * runtime to the compiler version so KSP stays happy.
 */
configurations.configureEach {
    resolutionStrategy {
        force(
            "org.jetbrains.kotlin:kotlin-stdlib:2.3.21",
            "org.jetbrains.kotlin:kotlin-stdlib-common:2.3.21",
            "org.jetbrains.kotlin:kotlin-stdlib-jdk7:2.3.21",
            "org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.3.21",
            "org.jetbrains.kotlin:kotlin-metadata-jvm:2.3.21",
        )
    }
}

dependencies {
    // AndroidX core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Navigation
    implementation(libs.androidx.navigation.compose)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    // Network
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging.interceptor)
    implementation(libs.kotlinx.serialization.json)

    // Preferences
    implementation(libs.androidx.datastore.preferences)

    // WorkManager
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    // Images
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.libarchive)

    // Test
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
}
