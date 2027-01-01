import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jlleitschuh.gradle.ktlint")
    id("dev.detekt")
}

// Upload/release key lives outside the repo. Either a project-local
// keystore.properties (gitignored) or ~/.android/ytmusicdl-keystore.properties.
val keystorePropertiesFile =
    sequenceOf(
        rootProject.file("keystore.properties"),
        File(System.getProperty("user.home"), ".android/ytmusicdl-keystore.properties"),
    ).firstOrNull { it.isFile }
val keystoreProperties =
    Properties().apply {
        keystorePropertiesFile?.inputStream()?.use { load(it) }
    }
val uploadKeyFile = keystoreProperties.getProperty("storeFile")?.let { File(it) }
val hasUploadKey = uploadKeyFile?.isFile == true

android {
    namespace = "com.ytmusicdl.app"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 2
            }
    }

    defaultConfig {
        applicationId = "com.ytmusicdl.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 12
        versionName = "1.10"
    }

    signingConfigs {
        if (hasUploadKey) {
            create("release") {
                storeFile = uploadKeyFile
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Debug signing keeps direct APK installs updatable over existing builds.
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        if (hasUploadKey) {
            // Play uploads use the upload key: ./gradlew bundlePlay
            create("play") {
                initWith(getByName("release"))
                signingConfig = signingConfigs.getByName("release")
                matchingFallbacks += listOf("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
    }

    lint {
        // We don't own youtube.com domains (no app-link verification) and the
        // multi-data VIEW filter is intentional. Selected-photo access is not
        // used; the app reads audio/video via MediaStore/SAF.
        disable += setOf("AppLinkWarning", "IntentFilterUniqueDataAttributes", "SelectedPhotoAccess")
    }

    androidResources {
        // The UI is English-only; drop unused translations shipped by libraries.
        localeFilters += listOf("en")
    }

    testOptions {
        // FileDownloader logs on resume/retry; android.util.Log is a stub in JVM tests.
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes +=
                setOf(
                    "/META-INF/{AL2.0,LGPL2.1}",
                    "META-INF/DEPENDENCIES",
                    "META-INF/LICENSE*",
                    "META-INF/NOTICE*",
                    "META-INF/**/LICENSE",
                    "META-INF/**/LICENSE.txt",
                    "META-INF/**/NOTICE",
                    "META-INF/**/NOTICE.txt",
                )
        }
        jniLibs {
            // Prebuilt Compose path library has no strippable symbols.
            keepDebugSymbols += "**/libandroidx.graphics.path.so"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ktlint {
    android.set(true)
    ignoreFailures.set(false)
    filter {
        exclude("**/build/**")
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom("$rootDir/config/detekt/detekt.yml")
    baseline = file("$rootDir/config/detekt/baseline.xml")
}

tasks.withType<dev.detekt.gradle.Detekt>().configureEach {
    jvmTarget.set("17")
    reports {
        html.required.set(true)
        checkstyle.required.set(true)
        sarif.required.set(true)
        markdown.required.set(true)
    }
}

tasks.withType<dev.detekt.gradle.DetektCreateBaselineTask>().configureEach {
    jvmTarget.set("17")
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.ui:ui")
    debugImplementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.1")
    implementation("io.coil-kt:coil-compose:2.7.0")

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM tests (the android.jar stub only returns defaults).
    testImplementation("org.json:json:20261213")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
