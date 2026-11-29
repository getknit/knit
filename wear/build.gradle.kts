import org.jlleitschuh.gradle.ktlint.reporter.ReporterType
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.detekt)
    alias(libs.plugins.ktlint)
}

// Release signing, as :app's (see the loader there): keystore.properties at the repo root, else KNIT_SIGNING_* /
// KNIT_UPLOAD_* env vars, else unsigned. The watch app only ever goes to Play, in the phone app's listing, so the
// credentials to hand it are the Play *upload* key's: Play App Signing then signs both with the one app signing
// key (Wear OS quality WO-G7: same package name, same signing key). Never the F-Droid distribution key.
val keystoreProps =
    Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }

fun releaseSigningCred(
    prop: String,
    envSuffix: String,
): String? =
    (
        keystoreProps.getProperty(prop)
            ?: System.getenv("KNIT_SIGNING_$envSuffix")
            ?: System.getenv("KNIT_UPLOAD_$envSuffix")
    )?.takeIf { it.isNotBlank() }

// Play wants a watch APK's version code unique across every form factor in the listing, on a scheme of its own.
// Deriving it from the phone's keeps one counter (gradle.properties) and keeps both rising together.
val wearVersionCodeBase = 1_000_000_000

// Whether a read tries the phone's LE GATT fallback after RFCOMM (ADR 2026-09.wetm's eighth amendment): ON in debug, OFF
// in a release, since a shipped phone build serves RFCOMM alone and each LE leg would only connect to it, take one of
// its LE slots and find no service. The same `-PwearStatusLe=true|false` :app reads, so one value builds both ends alike.
val wearStatusLe = (project.findProperty("wearStatusLe") as? String)?.toBoolean()

// The Wear OS watch app for the mesh-status prototype: complications, a tile and a status screen, fed by one
// read of the phone's `WearStatusServer` (RFCOMM first, the GATT characteristic as the fallback). In the build
// only under `-Pknit.wear=true` (settings.gradle.kts), so nothing here ever reaches :app's graph or a shipped
// artifact.
android {
    namespace = "app.getknit.knit.wear"
    // Lockstep with :app (see the compileSdk / buildToolsVersion comments there).
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 1
            }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        // Wear OS convention: the watch app shares the phone app's id (Play pairs the two by it).
        applicationId = "app.getknit.knit"
        // Wear OS 3 (API 30) — the lab's watch.
        minSdk = 30
        targetSdk = 36
        versionCode = wearVersionCodeBase + providers.gradleProperty("knit.versionCode").get().toInt()
        versionName = providers.gradleProperty("knit.versionName").get()
    }

    signingConfigs {
        val store = releaseSigningCred("storeFile", "STORE_FILE")
        val storePass = releaseSigningCred("storePassword", "STORE_PASSWORD")
        val alias = releaseSigningCred("keyAlias", "KEY_ALIAS")
        val keyPass = releaseSigningCred("keyPassword", "KEY_PASSWORD")
        if (store != null && storePass != null && alias != null && keyPass != null) {
            create("release") {
                storeFile = file(store)
                storePassword = storePass
                keyAlias = alias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.findByName("release")
            buildConfigField("boolean", "LE_FALLBACK", (wearStatusLe ?: false).toString())
        }
        getByName("debug") {
            buildConfigField("boolean", "LE_FALLBACK", (wearStatusLe ?: true).toString())
            // A debuggable APK runs Compose (and the tile's ProtoLayout) without ART's JIT/AOT optimisations,
            // which on a watch's small cores is visibly laggy. Still the debug variant — debug key, the debug-only
            // DemoReceiver — just not debuggable, so no run-as and no debugger attach.
            isDebuggable = false
        }
    }

    buildFeatures {
        compose = true
        // For `LE_FALLBACK` alone (see `wearStatusLe` above).
        buildConfig = true
    }

    androidResources {
        // Android 13+ lists the watch app's languages under its own language setting, written from the
        // res/values-<locale>/ directories as :app's is (res/resources.properties names the default's language).
        generateLocaleConfig = true
    }

    testOptions {
        unitTests {
            // StatusTextTest words every surface from the real English resources under Robolectric
            // (src/test/resources/robolectric.properties pins the SDK, as :app's does).
            isIncludeAndroidResources = true
            all { test ->
                // Robolectric 4.17's JPMS escapes for JDK 17+, verbatim from :app's testOptions.
                test.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                    "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
                )
            }
        }
    }

    sourceSets {
        // The one codec both ends read — compiled here from :app's tree rather than copied, so a phone build
        // and a watch build cannot disagree on a byte. The package is pure Kotlin by rule (see its header).
        getByName("main") {
            kotlin.directories.add("../app/src/main/java/app/getknit/knit/wearstatus")
        }
    }
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
}

// As :app's: detekt runs only with type resolution, on every source folder — src/main (with the wearstatus codec it
// compiles from :app's tree) + src/debug, and src/test — and the plugin's plain `detekt` stands for it (ADR 2026-11.acs5).
val detektAll =
    tasks.register("detektAll") {
        group = "verification"
        description = "Run detekt with type resolution on every Kotlin source folder of :wear"
        dependsOn("detektDebug", "detektDebugUnitTest")
    }

tasks.named("detekt") {
    enabled = false
    dependsOn(detektAll)
}

ktlint {
    version.set(libs.versions.ktlint.get())
    reporters {
        reporter(ReporterType.PLAIN)
    }
}

dependencyLocking {
    lockAllConfigurations()
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.wear.compose.material3)
    implementation(libs.androidx.wear.compose.foundation)
    implementation(libs.androidx.wear.complications.data.source.ktx)
    implementation(libs.androidx.wear.tiles)
    implementation(libs.androidx.wear.protolayout)
    implementation(libs.androidx.wear.protolayout.expression)
    implementation(libs.androidx.wear.protolayout.material3)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)

    // HardcodedUiText: a literal in Text or a contentDescription fails, as in :app.
    detektPlugins(project(":detekt-rules"))
}
