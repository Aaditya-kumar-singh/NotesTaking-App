import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing is read from a gitignored keystore.properties when present.
// F-Droid builds without that file, producing an unsigned APK it verifies against
// the published (signed) binary for reproducible builds.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val hasReleaseSigning = keystorePropertiesFile.exists()
val keystoreProperties = Properties().apply {
    if (hasReleaseSigning) keystorePropertiesFile.inputStream().use { load(it) }
}

// Shared public updater trust pins (identical across local and GitHub Actions builds).
val updaterTrust = Properties().apply {
    val shared = file("updater-trust.properties")
    if (shared.exists()) shared.inputStream().use { load(it) }
    val localOverride = rootProject.file("updater-trust.local.properties")
    if (localOverride.exists()) localOverride.inputStream().use { load(it) }
}
fun updaterProp(key: String, envKey: String = "", defaultValue: String = ""): String {
    val fromGradle = providers.gradleProperty(key).orNull?.trim()
    if (!fromGradle.isNullOrEmpty()) return fromGradle
    val fromEnv = if (envKey.isNotEmpty()) System.getenv(envKey)?.trim() else null
    if (!fromEnv.isNullOrEmpty()) return fromEnv
    return updaterTrust.getProperty(key, defaultValue).trim()
}
fun quoteBuildConfig(value: String): String =
    "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

android {
    namespace = "com.notestaking.app"
    compileSdk = 36
    // Pinned toolchain for the vendored native builds (F-Droid reproducibility).
    ndkVersion = "27.0.12077973"

    val enableAbiSplits = providers.gradleProperty("enableAbiSplits").orNull == "true"

    defaultConfig {
        applicationId = "com.notestaking.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        if (!enableAbiSplits) {
            ndk {
                // CI may build ARM64 alone for faster PR checks; all other builds retain every ABI.
                abiFilters += if (providers.gradleProperty("ciArm64Only").orNull == "true") {
                    listOf("arm64-v8a")
                } else {
                    listOf("arm64-v8a", "armeabi-v7a", "x86_64")
                }
            }
        }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
            }
        }
    }

    if (enableAbiSplits) {
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "armeabi-v7a", "x86_64")
                isUniversalApk = true
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            // The tree-sitter parser tables gzip ~6x: compressed packaging keeps the
            // APK at ~12MB instead of ~30MB, at the cost of extract-on-install.
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "DebugProbesKt.bin",
                "kotlin/**/*.kotlin_builtins",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/*.version",
                "META-INF/com.android.tools/**",
                "META-INF/proguard/**",
                "META-INF/maven/**",
                "**/*.proto",
            )
        }
    }

    // F-Droid rejects the AGP dependency-metadata block in the APK signing block.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    val updaterRepo = updaterProp("updater.repo", "UPDATER_REPO", "Aaditya-kumar-singh/NotesTaking-App")

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            buildConfigField("String", "UPDATER_REPO", quoteBuildConfig(updaterRepo))
            buildConfigField("String", "UPDATER_CHANNEL", quoteBuildConfig("test"))
            buildConfigField("String", "UPDATER_CERT_SHA256", quoteBuildConfig(updaterProp("updater.test.certSha256", "UPDATER_TEST_CERT_SHA256")))
            buildConfigField("String", "UPDATER_KEY_ID", quoteBuildConfig(updaterProp("updater.test.keyId", "UPDATER_TEST_KEY_ID")))
            buildConfigField("String", "UPDATER_SPKI_BASE64", quoteBuildConfig(updaterProp("updater.test.spkiBase64", "UPDATER_TEST_SPKI_BASE64")))
        }
        release {
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            // R8 shrinks/optimises release builds (see proguard-rules.pro for the few keeps). R8
            // output is reproducible (pinned AGP fixes the R8 version + mapping); the one
            // non-reproducible artefact, the baseline profile, is dropped below (see ArtProfile).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            buildConfigField("String", "UPDATER_REPO", quoteBuildConfig(updaterRepo))
            buildConfigField("String", "UPDATER_CHANNEL", quoteBuildConfig("production"))
            buildConfigField("String", "UPDATER_CERT_SHA256", quoteBuildConfig(updaterProp("updater.production.certSha256", "UPDATER_PROD_CERT_SHA256")))
            buildConfigField("String", "UPDATER_KEY_ID", quoteBuildConfig(updaterProp("updater.production.keyId", "UPDATER_PROD_KEY_ID")))
            buildConfigField("String", "UPDATER_SPKI_BASE64", quoteBuildConfig(updaterProp("updater.production.spkiBase64", "UPDATER_PROD_SPKI_BASE64")))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Offer English and Hindi in Android's app-language settings, including library resources.
    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en", "hi")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// F-Droid runs verified builds: its from-source APK must byte-match the released one. AGP's
// auto-merged baseline profile (assets/dexopt/baseline.prof, built from the Compose/AndroidX
// library profiles) is not reproducible across build hosts, so omit it from release builds.
// Tradeoff: slightly slower first-run startup (no ART pre-warm profile).
tasks.configureEach {
    if (name.contains("ArtProfile")) enabled = false
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.pdfbox.android)
    implementation(libs.androidsvg)
    implementation(libs.latex.base)
    implementation(libs.latex.parser)
    implementation(libs.latex.renderer)
    implementation(libs.bundles.commonmark)
    debugImplementation(libs.androidx.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.json)
}
