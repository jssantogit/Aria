import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/**
 * Signing details, kept out of the repository in `keystore.properties`
 * (see keystore.properties.example). Absent on a fresh checkout, in which case
 * the release build still runs and simply comes out unsigned rather than
 * failing — only whoever holds the key can produce a shippable APK.
 */
val signing = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val lastfmApiKey: String = (
    localProps.getProperty("LASTFM_API_KEY")
        ?: System.getenv("LASTFM_API_KEY")
        ?: ""
    ).trim()
val lastfmSecret: String = (
    localProps.getProperty("LASTFM_SECRET")
        ?: System.getenv("LASTFM_SECRET")
        ?: ""
    ).trim()

/*
 * Where Listen Together's party server lives. Not a credential — it is a public
 * URL, and every device in a party has to be pointed at the same one — but it is
 * deployment-specific rather than a property of the source, which is what puts
 * it here beside the others instead of in a constant.
 *
 * Empty is a supported state, not a broken build: the field below is only the
 * *default* the address box on the Listen Together screen starts with, and
 * anything typed there wins and persists. So a fresh checkout without this line
 * builds and runs, and simply asks for an address the first time somebody opens
 * the screen. See ListenTogether.DEFAULT_SERVER.
 */
val listenTogetherServer: String = (
    localProps.getProperty("LISTEN_TOGETHER_SERVER")
        ?: System.getenv("LISTEN_TOGETHER_SERVER")
        ?: ""
    ).trim().trimEnd('/')

// See the root build.gradle.kts for the Android version.
val betaSuffix = rootProject.extra["ariaBetaSuffix"] as String

// Explicit, isolated dev-only physical smoke build; never a release opt-in.
val amsPhysicalSmoke = providers.gradleProperty("aria.amsPhysicalSmoke").orNull == "true"

// Explicit external deployment inputs. Only the independently pinned public
// key and a verified signed package are embedded; never a private signing key.
val mbIndexBundle = providers.gradleProperty("aria.musicBrainzIndexBundle").orNull
val mbIndexTrust = providers.gradleProperty("aria.musicBrainzIndexTrustKey").orNull
val mbIndexRequired = providers.gradleProperty("aria.musicBrainzIndexRequired").orNull == "true"
require((mbIndexBundle == null) == (mbIndexTrust == null)) {
    "MusicBrainz index bundle and independent trust key must be supplied together"
}
require(!mbIndexRequired || mbIndexBundle != null) {
    "A signed MusicBrainz index package is required for this build"
}
val mbIndexAssets = layout.buildDirectory.dir("generated/musicbrainzIndexAssets")
val stageMusicBrainzIndexAssets = tasks.register("stageMusicBrainzIndexAssets") {
    outputs.dir(mbIndexAssets)
    // The package has a wall-clock expiry, even when its input files are unchanged.
    outputs.upToDateWhen { false }
    doLast {
        val output = mbIndexAssets.get().asFile
        output.deleteRecursively()
        if (mbIndexBundle != null && mbIndexTrust != null) {
            val process = ProcessBuilder(
                "python3", rootProject.file("scripts/stage_musicbrainz_index_assets.py").absolutePath,
                "--bundle", rootProject.file(mbIndexBundle).absolutePath,
                "--trusted-key", rootProject.file(mbIndexTrust).absolutePath,
                "--allow-aged",
                "--output", output.absolutePath,
            ).inheritIO().start()
            check(process.waitFor() == 0) { "MusicBrainz signed index asset validation failed" }
        } else {
            check(output.mkdirs() || output.isDirectory)
        }
    }
}

android {
    sourceSets.getByName("main").assets.srcDir(mbIndexAssets)
    namespace = "com.music.aria"
    // InnerTubeX's AAR requires compiling against 37; targetSdk (runtime behaviour) stays 36.
    compileSdk = 37

    defaultConfig {
        applicationId = "com.music.aria"
        // 26 keeps reach wide; real-time blur (RenderEffect) kicks in on API 31+,
        // Haze falls back to a translucent scrim below that.
        minSdk = 26
        targetSdk = 36
        versionCode = rootProject.extra["ariaVersionCode"] as Int
        versionName = rootProject.extra["ariaVersionName"] as String

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "AMS_PHYSICAL_SMOKE", "false")

        // Last.fm credentials are supplied locally and never committed.
        buildConfigField("String", "LASTFM_API_KEY", "\"${lastfmApiKey.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        buildConfigField("String", "LASTFM_SECRET", "\"${lastfmSecret.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        buildConfigField(
            "String",
            "LISTEN_TOGETHER_SERVER",
            "\"${listenTogetherServer.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
        )
        // Only Aria Android distribution assets are accepted by the updater.
        // See AppUpdateChecker.apkAssetUrl.
        buildConfigField("String", "UPDATE_APK_PREFIX", "\"Aria-\"")
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // applicationId can only be overridden per flavor, not per build type, so a
    // dev/prod dimension exists purely to let both sit installed side by side
    // on the same device instead of the dev build overwriting the prod one.
    flavorDimensions += "env"
    productFlavors {
        create("dev") {
            dimension = "env"
            applicationId = if (amsPhysicalSmoke) "com.dev.aria.ams.smoke" else "com.dev.aria"
            resValue("string", "app_name", if (amsPhysicalSmoke) "Aria AMS Smoke" else "Aria Dev")
            buildConfigField("boolean", "AMS_PHYSICAL_SMOKE", amsPhysicalSmoke.toString())
        }
        create("prod") {
            dimension = "env"
            // Production Aria application ID; deliberately separate from the legacy app.
        }
    }

    signingConfigs {
        // Both halves have to be there, not just the properties file: it *names*
        // the keystore rather than containing it, and both are gitignored
        // separately, so a checkout can easily end up with the one and not the
        // other. A signing config pointing at a keystore that is not on disk
        // fails the release build outright at validateSigningRelease — which is
        // exactly the failure the unsigned fallback above exists to avoid, so
        // the keystore has to be looked for rather than assumed.
        val store = signing.getProperty("storeFile")?.let { rootProject.file(it) }
        if (store != null && store.exists()) {
            create("release") {
                storeFile = store
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            if (betaSuffix.isNotEmpty()) versionNameSuffix = "-$betaSuffix"
        }
        release {
            // Carried here too — see [betaSuffix]. A sideloaded beta is a
            // release build, and it is the one that most needs the marker.
            if (betaSuffix.isNotEmpty()) versionNameSuffix = "-$betaSuffix"
            /*
             * On for what it does to speed, not size. Compose is written to be
             * run through R8 — without it every composable keeps the debug-era
             * shape the compiler emits, and the whole UI runs measurably slower.
             *
             * Nothing is renamed (-dontobfuscate), and every library that reaches
             * for classes by name — Rhino running YouTube's player JavaScript,
             * NewPipe, InnerTubeX, QuickJS, SMBJ and BouncyCastle, ONNX's JNI,
             * protobuf-lite, Ktor — is kept whole: see proguard-rules.pro. What R8
             * is left to optimise is Compose, Media3, coroutines and our own
             * code, which is where the time goes. Checked on a device through the
             * `benchmark` build type below before it ships.
             */
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Null without a keystore to sign with: the build then produces
            // app-release-unsigned.apk instead of failing outright.
            signingConfig = signingConfigs.findByName("release")
        }
        /*
         * The release build, installable next to the dev and prod apps: same R8,
         * same non-debuggable runtime, signed with the debug key under its own
         * package so it never replaces either. For measuring startup the way
         * users get it and for checking that shrinking broke nothing — a debug
         * build is interpreted and verified at runtime and says little about
         * either. `./gradlew installDevBenchmark`.
         */
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".benchmark"
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        jniLibs {
            // Transitive AARs may supply 32-bit x86 libraries even when the
            // ABI split list excludes x86. Keep the universal APK consistent
            // with the three supported ABIs and their Aria JNI implementations.
            excludes += "**/x86/**"
        }
        resources {
            // SMBJ's BouncyCastle and jspecify both ship this descriptor.
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            // The three BouncyCastle jars (bcprov, bcutil, bcpkix) ship one licence between them.
            pickFirsts += setOf("META-INF/LICENSE.md", "META-INF/LICENSE.txt", "META-INF/NOTICE.md")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        // Robolectric resolves the framework jars at runtime. Use the same
        // canonical Maven Central endpoint as Gradle instead of its repo1 default.
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
            // CI prepares the exact pinned framework jars before starting tests.
            // Local developers retain the existing online default unless opted in.
            providers.gradleProperty("ariaRobolectricFrameworkDir").orNull?.let { directory ->
                it.systemProperty("robolectric.offline", "true")
                it.systemProperty("robolectric.dependency.dir", directory)
                it.inputs.dir(directory)
            }
            if (providers.gradleProperty("ariaRobolectricPreflight").isPresent) {
                it.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
        unitTests {
            // Unit tests run against a stub android.jar whose methods throw
            // rather than return. That is the right default for anything whose
            // behaviour depends on the framework, and wrong for android.util.Log
            // — which [TrackLog] calls on every decision the source layer makes,
            // so a test of that layer fails on the logging rather than on the
            // logic it was written to check.
            isReturnDefaultValues = true
            // Robolectric Compose ActivityScenario must resolve the merged debug manifest.
            // Without resources the app appears as org.robolectric.default and all UI tests fail before composition.
            isIncludeAndroidResources = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Robolectric fetches its Android framework JARs at test runtime, outside Gradle's
// repositories. The default repo1.maven.org endpoint returned HTTP 429 in Android CI
// while resolving android-all-instrumented for API 34. Use the Maven Central mirror
// used by Robolectric upstream, without changing the SDK or weakening any tests.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    systemProperty(
        "robolectric.dependency.repo.url",
        "https://maven-central.storage-download.googleapis.com/maven2/",
    )
    // Do not enable arbitrary test stdout: catalog/provider tests can contain
    // private evidence. Forward only the Lab's synthetic numeric rows.
    val labOutputClasses = setOf(
        "com.music.aria.data.listening.LabMatrixEvaluatorTest",
        "com.music.aria.data.listening.LabRoomPairedEvaluatorTest",
        "com.music.aria.data.listening.MusicTasteProfileLabTest",
        "com.music.aria.data.listening.LabLatentFactorModelTest",
        "com.music.aria.data.listening.LabItemMeanModelTest",
        "com.music.aria.data.listening.LabAcousticGroupedRegressionTest",
        "com.music.aria.data.listening.LabDiscoveryFactorProbeTest",
        "com.music.aria.data.listening.LabPersonalPolarityRoomTest",
        "com.music.aria.data.listening.LabPersonalArtistEvidenceRoomTest",
        "com.music.aria.data.listening.LabPersonalOpportunityCalibrationTest",
    )
    val labMetricPattern = Regex(
        """ARIA_LAB_METRIC_V2,(?:stars-vs-production|lexical-vs-rotation|stars-vs-relationships|stars-vs-production-drift|stars-vs-multi-interest|stars-vs-taste-drift|production-vs-taste-(?:clean|sparse|noisy|absent)|taste-inclusive-vs-independent|taste-guard-(?:sparse|noisy)|taste-union-vs-consensus|stars-vs-collaborative-factors|production-vs-collaborative-factors|collaborative-vs-temporal-factors|item-mean-vs-collaborative-factors|temporal-vs-support-weighted-factors|production-vs-temporal-validation-world[12]|temporal-vs-cold-(?:prior|target)-(?:clean|noisy|absent)|(?:temporal|mean|shuffled)-vs-acoustic-cold(?:-target)?|temporal-vs-exposure-rotation|temporal-vs-manual-completion|production-vs-personal-content-(?:clean|sparse|noisy|absent)|taste-vs-personal-content-clean|personal-aggregate-vs-recovery|personal-aggregate-vs-manual-context),[0-9]+,[0-9]+,10,(?:CALIBRATION|VALIDATION|HOLDOUT),[0-9]+,(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),[0-9eE+.,-]+"""
    )
    val labAcousticPattern = Regex(
        """ARIA_ACOUSTIC_REGRESSION_V1,(?:12345|67890),(?:aligned|independent),(?:[0-9]+,){3}(?:[0-9eE+.-]*,){4}[0-9]+,[0-9]+,[0-9]+"""
    )
    val labAblationPattern = Regex(
        """ARIA_ACOUSTIC_ABLATION_V2,(?:12345|67890),(?:aligned|independent),(?:[0-9]+,){2}(?:[0-9eE+.-]*,){5}[0-9]+,[0-9]+"""
    )
    val labDiversityPattern = Regex(
        """ARIA_LAB_DIVERSITY_V1,34[01],(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),(?:[0-9]+,){4}(?:[0-9eE+.-]*,){5}[0-9eE+.-]*"""
    )
    val labManualReplayPattern = Regex(
        """ARIA_MANUAL_REPLAY_V1,350,(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),(?:[0-9]+,){3}(?:[0-9eE+.-]*,){6}[0-9]+,[0-9]+"""
    )
    val labManualStrataPattern = Regex(
        """ARIA_MANUAL_STRATA_V1,350,(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),(?:FAMILIARITY,(?:NO_PRIOR_OBSERVATION|OBSERVED_WITHOUT_COMPLETION|PRIOR_COMPLETION)|RATING,(?:UNRATED|NEGATIVE|NEUTRAL|POSITIVE)),(?:[0-9]+,){3}(?:[0-9eE+.-]*,){6}(?:[0-9]+,){6}[0-9]+"""
    )
    val labManualSignalPattern = Regex(
        """ARIA_MANUAL_SIGNAL_V1,360,(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),(?:[0-9]+,){3}(?:[0-9eE+.-]*,){6}(?:[0-9]+,){8}[0-9]+"""
    )
    val labDiscoveryPattern = Regex(
        """ARIA_DISCOVERY_REPLAY_V1,(?:12345,(?:350|370|371)|67890,37[23]),(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),[0-9]+,[0-9]+,(?:[0-9eE+.-]*,){10}(?:[0-9]+,){6}[0-9]+"""
    )
    val labDiscoveryFactorPattern = Regex(
        """ARIA_DISCOVERY_FACTOR_V1,(?:12345,38[01]|67890,38[23]),(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),(?:[0-9]+,){4}(?:[0-9eE+.-]*,){2}[0-9]+,(?:[0-9eE+.-]*,){9}(?:[0-9]+,){6}[0-9]+"""
    )
    val labPersonalDiscoveryPattern = Regex(
        """ARIA_PERSONAL_DISCOVERY_V1,(?:12345,391|67890,392),(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),[0-9]+,[0-9]+,(?:[0-9eE+.-]*,){10}(?:[0-9]+,){7}[0-9eE+.-]*,[0-9eE+.-]*"""
    )
    val labPersonalSessionPattern = Regex(
        """ARIA_PERSONAL_SESSION_V1,390,(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),(?:clean|sparse|noisy|absent|taste),8,(?:[0-8],){3}[0-5]?,(?:[0-8],){6}[0-5]?,(?:[0-8],){2}[0-8]"""
    )
    val labPersonalRecoveryPattern = Regex(
        """ARIA_PERSONAL_RECOVERY_V1,(?:12345,394|67890,395),(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),8,(?:[0-8],){7}[0-5]?,[0-5]?,(?:[0-8],){5}[0-8]"""
    )
    val labPersonalLanePattern = Regex(
        """ARIA_PERSONAL_LANE_V1,(?:12345,396|67890,397),(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),(?:[0-9]+,){6}(?:[0-9eE+.-]*,){10}(?:[0-9]+,){6}[0-9]+"""
    )
    val labPersonalContextPattern = Regex(
        """ARIA_PERSONAL_CONTEXT_V1,(?:12345,(?:398|400)|67890,(?:399|401)),(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),8,[02],(?:[0-8],){3}[0-9.]*,[0-9.]*,-?[0-9.]*,[0-9.]+,[0-9.]+,-?[0-9.]+,(?:[0-8],){6}[0-5]?,[0-5]?,(?:[0-8],){5}[0-8]"""
    )
    val labPersonalPriorityPattern = Regex(
        """ARIA_PERSONAL_PRIORITY_V1,(?:12345,402|67890,403),(?:FOCUSED|MULTI_CLUSTER|DRIFT|ECLECTIC|PASSIVE),(?:NONE|SPARSE|ACTIVE),(?:[0-9]+,){6}(?:[0-9eE+.-]*,){10}(?:[0-9]+,){6}[0-9]+"""
    )
    val labPersonalSparseLibraryPattern = Regex(
        """ARIA_PERSONAL_SPARSE_LIBRARY_V1,1,4096,12,8,4,8,140,3956,48,400,16384,(?:[0-9eE+.-]+,){13}[0-9]+"""
    )
    val labPersonalSparseNoisePattern = Regex(
        """ARIA_PERSONAL_SPARSE_NOISE_V2,2,(?:CLEAN|SPARSE|NOISY|ABSENT),1024,16,8,8,(?:[0-9]+,){3}(?:[0-9eE+.-]+,){6}(?:[0-9]+,){12}[0-9]+"""
    )
    val labPersonalSparseDepthPattern = Regex(
        """ARIA_PERSONAL_SPARSE_DEPTH_V2,2,(?:CLEAN|SPARSE|NOISY|ABSENT),(?:SEEDED_STYLE|UNSEEDED_STYLE),1024,4,(?:[0-9]+,){8}[0-9]+"""
    )
    val labPersonalSparseExposurePattern = Regex(
        """ARIA_PERSONAL_SPARSE_EXPOSURE_V2,2,(?:CLEAN|SPARSE|NOISY|ABSENT),1024,8,10,(?:[0-9]+,){13}[0-9]+"""
    )
    val labPersonalPolarityPattern = Regex(
        """ARIA_PERSONAL_POLARITY_V1,1,(?:LIKED_STYLE|DISLIKED_STYLE|UNSEEDED_STYLE),384,164,2,(?:[0-9]+,){6}[0-9]+"""
    )
    val labPersonalOpportunityPattern = Regex(
        """ARIA_PERSONAL_OPPORTUNITY_V1,1,(?:CLEAN|SPARSE|NOISY|ABSENT),1024,8,(?:[0-9]+,){12}[0-9]+"""
    )
    val labPersonalOpportunityCalibrationPattern = Regex(
        """ARIA_PERSONAL_OPPORTUNITY_CAL_V2,1,CLEAN,1024,8,(?:[0-9]+,){26}[0-9]+"""
    )
    val labPersonalArtistConcentrationPattern = Regex(
        """ARIA_PERSONAL_ARTIST_CONCENTRATION_V1,1,162,128,128,0,128,1,4,2,2,2,3,2,1,1"""
    )
    val labPersonalArtistMixedPolarityPattern = Regex(
        """ARIA_PERSONAL_ARTIST_MIXED_POLARITY_V1,1,322,6,2,2,1,1,3,2,0\.6666666666666666"""
    )
    val labLogger = logger
    addTestOutputListener(org.gradle.api.tasks.testing.TestOutputListener { descriptor, event ->
        if (descriptor.className in labOutputClasses &&
            event.destination == org.gradle.api.tasks.testing.TestOutputEvent.Destination.StdOut) {
            event.message.lineSequence().map { it.trim() }
                .filter { line ->
                    line.length <= 512 && ((line.split(',').size == 33 && labMetricPattern.matches(line)) ||
                        (descriptor.className == "com.music.aria.data.listening.LabAcousticGroupedRegressionTest" &&
                            ((line.split(',').size == 13 && labAcousticPattern.matches(line)) ||
                                (line.split(',').size == 12 && labAblationPattern.matches(line)))) ||
                        (descriptor.className == "com.music.aria.data.listening.LabRoomPairedEvaluatorTest" &&
                            ((line.split(',').size == 14 && labDiversityPattern.matches(line)) ||
                                (line.split(',').size == 15 && labManualReplayPattern.matches(line)) ||
                                (line.split(',').size == 22 && labManualStrataPattern.matches(line)) ||
                                (line.split(',').size == 22 && labManualSignalPattern.matches(line)) ||
                                (line.split(',').size == 24 && labDiscoveryPattern.matches(line)) ||
                                (line.split(',').size == 26 && labPersonalDiscoveryPattern.matches(line)) ||
                                (line.split(',').size == 20 && labPersonalSessionPattern.matches(line)) ||
                                (line.split(',').size == 21 && labPersonalRecoveryPattern.matches(line)) ||
                                (line.split(',').size == 28 && labPersonalLanePattern.matches(line)) ||
                                (line.split(',').size == 28 && labPersonalPriorityPattern.matches(line)) ||
                                (line.split(',').size == 26 && labPersonalSparseLibraryPattern.matches(line)) ||
                                (line.split(',').size == 29 && labPersonalSparseNoisePattern.matches(line)) ||
                                (line.split(',').size == 15 && labPersonalSparseDepthPattern.matches(line)) ||
                                (line.split(',').size == 20 && labPersonalSparseExposurePattern.matches(line)) ||
                                (line.split(',').size == 18 && labPersonalOpportunityPattern.matches(line)) ||
                                (line.split(',').size == 30 && labPersonalContextPattern.matches(line)))) ||
                        (descriptor.className == "com.music.aria.data.listening.LabPersonalPolarityRoomTest" &&
                            line.split(',').size == 13 && labPersonalPolarityPattern.matches(line)) ||
                        (descriptor.className == "com.music.aria.data.listening.LabPersonalOpportunityCalibrationTest" &&
                            line.split(',').size == 32 && labPersonalOpportunityCalibrationPattern.matches(line)) ||
                        (descriptor.className == "com.music.aria.data.listening.LabPersonalArtistEvidenceRoomTest" &&
                            ((line.split(',').size == 16 && labPersonalArtistConcentrationPattern.matches(line)) ||
                                (line.split(',').size == 11 && labPersonalArtistMixedPolarityPattern.matches(line)))) ||
                        (descriptor.className == "com.music.aria.data.listening.LabDiscoveryFactorProbeTest" &&
                            line.split(',').size == 28 && labDiscoveryFactorPattern.matches(line)))
                }
                .forEach { labLogger.lifecycle(it) }
        }
    })
}


dependencies {
    implementation(project(":shared"))
    implementation(project(":sharedUi"))

    // ---- Compose (Material 3) ----
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    // Pinned above the BOM's 1.7.6: [IosOverscroll] uses OverscrollFactory,
    // which that version doesn't have. Newer foundation alongside the BOM's
    // older ui/material3 is a combination Compose supports deliberately —
    // foundation depends on ui, not the reverse — and this exact pairing was
    // already in effect (foundation was reaching 1.10.0 transitively through
    // the liquid-glass library before that dependency was removed).
    implementation("androidx.compose.foundation:foundation:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    // ProcessLifecycleOwner: whether the app is on screen, for the open-app count.
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    // Explicit Room API dependency: no longer inherited accidentally from InnertubeX.
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    // Offline ListenBrainz outbox: OS-managed retries across process death.
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // ---- Media playback: Media3 / ExoPlayer ----
    implementation("androidx.media3:media3-exoplayer:1.11.0")
    implementation("androidx.media3:media3-session:1.11.0")
    implementation("androidx.media3:media3-common:1.11.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.0")
    // Audio is progressive, but Apple serves its motion artwork as HLS — this
    // is what lets the animated sleeve play it. See CanvasArtworkPlayer.
    implementation("androidx.media3:media3-exoplayer-hls:1.11.0")
    // Source modules hand back manifests rather than files, and which kind is
    // the backend's choice, not ours: the Tidal one served `.m3u8` until
    // September 2026 and `.mpd` after it, for the same track and the same
    // request. Without this artifact a DASH manifest is not merely unplayed —
    // DefaultMediaSourceFactory cannot build a source for it, falls back to
    // progressive, and the extractors try to sniff XML as audio
    // (ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED). See withResolvedStreamType.
    implementation("androidx.media3:media3-exoplayer-dash:1.11.0")
    // FFmpeg audio decoding for what the phone has no decoder of its own for:
    // ALAC on every phone, and AC-4, E-AC-3 / AC-3 (Dolby Atmos music),
    // TrueHD and DTS on phones without Dolby or DTS licensed in. Added as the
    // *last* audio renderer in silenceSkippingRenderers, so a platform decoder
    // still wins wherever one exists. No artifact: the extension's Java half is
    // vendored under app/src/main/java/androidx/media3/decoder/ffmpeg, and
    // libffmpegJNI.so under src/main/jniLibs is built from librempeg (the only
    // FFmpeg line with an AC-4 decoder) by native/ffmpeg/build.sh. It needs
    // media3-decoder, which media3-exoplayer already brings.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.9.0")

    // ---- Images: Coil 3 + Palette (dominant colors for the mesh gradient) ----
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    // Title logos are PNG, but artist signatures are usually SVG — without
    // this Coil can't decode them (see ArtistSignatureRepository).
    implementation("io.coil-kt.coil3:coil-svg:3.0.4")
    implementation("androidx.palette:palette-ktx:1.0.0")

    // ---- Frosted glass / progressive blur (Telegram-style bars) ----
    // HazeDialog (added in 1.4) aligns source-backed effects across Android
    // Dialog windows; the 1.3.1 pin left rating/alert cards visually solid.
    // Android-only upgrade: sharedUi/desktop keep their platform-specific
    // dependency resolution and must pass their own build gates.
    implementation("dev.chrisbanes.haze:haze:1.5.4")
    implementation("dev.chrisbanes.haze:haze-materials:1.5.4")

    // ---- QR encoding, for the party invite ----
    // `core` only: the `android-core`/`zxing-android-embedded` artifacts bring
    // a camera scanner and an Activity with it, and nothing here reads a code —
    // a party is joined by tapping somebody else's link or typing six
    // characters. This produces the bit matrix; the drawing is ours, in
    // [com.music.aria.ui.components.QrCode], so the result is styled like
    // the rest of the app rather than a stock black-and-white bitmap.
    implementation("com.google.zxing:core:3.5.3")

    // ---- Markdown rendering (release notes in the update dialog) ----
    // Pure Compose, not an AndroidView wrapper — needed so the text composes
    // correctly under the dialog's Haze blur.
    implementation("com.halilibo.compose-richtext:richtext-ui-material3:0.20.0")
    implementation("com.halilibo.compose-richtext:richtext-commonmark:0.20.0")

    // ---- HTTP and JSON for provider integrations ----
    implementation("io.ktor:ktor-client-core:3.5.2")
    implementation("io.ktor:ktor-client-okhttp:3.5.2")
    implementation("io.ktor:ktor-client-content-negotiation:3.5.2")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.5.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    // ---- Discord Rich Presence: the gateway is a WebSocket, so Ktor needs the plugin ----
    implementation("io.ktor:ktor-client-websockets:3.5.2")

    implementation("org.jsoup:jsoup:1.22.2")
    implementation("com.google.code.findbugs:jsr305:3.0.2")
    implementation("com.google.protobuf:protobuf-javalite:4.35.0")
    implementation("org.mozilla:rhino:1.8.1")
    implementation("org.mozilla:rhino-engine:1.8.1")

    // ---- Auth/session storage ----
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // ---- JS module execution: QuickJS VM for style source plugins ----
    // This VM runs standalone JavaScript source modules.
    implementation("io.github.dokar3:quickjs-kt-android:1.0.14")

    // ---- SMB file shares: pure-Java SMB2/3 client (listing + streaming) ----
    implementation("com.hierynomus:smbj:0.15.0")

    // ---- Automix: on-device beat/downbeat model (Beat This!, MIT-licensed) ----
    // The full android artifact, not onnxruntime-mobile: mobile only loads .ort
    // files, which would put an offline conversion step between the model and
    // the app for a saving that does not matter in a self-distributed APK.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.28.0")

    // ---- Casting: Google Cast sender + the route discovery it sits on ----
    // The framework and the router only. media3-cast is left out on purpose:
    // its CastPlayer hands the receiver whatever URI a MediaItem carries, and
    // ours are `bitchord://` addresses that only the service's resolver can
    // turn into a real stream — see [com.music.aria.playback.cast.CastPlayback].
    implementation("com.google.android.gms:play-services-cast-framework:22.2.0")
    implementation("androidx.mediarouter:mediarouter:1.8.1")

    // Retain crypto providers independently of the retired watch installer.
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.85")

    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    // Exercise the concrete XmlPull provider used by the JVM probe for release XML proof.
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // A real HTTP server for the addon tests. The addon protocol is entirely
    // "what does this app send, and what does it do with what comes back", and
    // a hand-rolled fake of the client would be a test of the fake. Pinned to
    // the OkHttp version already on the runtime classpath.
    testImplementation("com.squareup.okhttp3:mockwebserver:5.3.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}

/*
 * A debug APK lands on the device uncompiled — `dumpsys package dexopt` reports
 * it as run-from-apk — so every launch verifies the whole app's classes at
 * runtime before a line of our code runs. Measured on the BlueStacks box, that
 * was about two seconds of every cold start and most of why the dev build felt
 * so much slower than a release one. `verify` is the cheapest filter that
 * removes it (~15s once per install), and unlike `speed` it leaves the debug
 * build debuggable exactly as before.
 *
 * Runs after `installDevDebug` from the command line. Android Studio's Run
 * button deploys on its own and never reaches this task, so from there run
 * `./gradlew verifyDevInstall` after installing.
 */
val verifyDevInstall = tasks.register("verifyDevInstall") {
    group = "install"
    description = "Pre-verifies the installed dev build on every connected device."
    val adb = androidComponents.sdkComponents.adb
    doLast {
        val adbPath = adb.get().asFile.absolutePath
        val serials = ProcessBuilder(adbPath, "devices").start()
            .inputStream.bufferedReader().readLines()
            .drop(1)
            .mapNotNull { line -> line.split('\t').takeIf { it.size == 2 && it[1] == "device" }?.get(0) }
        serials.forEach { serial ->
            logger.lifecycle("verifyDevInstall: compiling com.dev.aria on $serial")
            ProcessBuilder(
                adbPath, "-s", serial, "shell", "cmd", "package", "compile",
                "-m", "verify", "-f", "com.dev.aria",
            ).inheritIO().start().waitFor()
        }
    }
}
tasks.matching { it.name == "installDevDebug" }.configureEach { finalizedBy(verifyDevInstall) }

// Main assets are shared by every variant. AGP also reads this directory
// directly when building Lint models (including release vital analysis).
// Declare the producer for every asset merge and Lint consumer; do not rely
// on mergeAssets running first or disable the release Lint gate.
tasks.matching {
    (it.name.startsWith("merge") && it.name.endsWith("Assets")) ||
        it.name.contains("Lint", ignoreCase = true)
}.configureEach {
    dependsOn(stageMusicBrainzIndexAssets)
}
