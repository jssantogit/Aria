// Top-level build file where you can add configuration options common to all sub-projects/modules.
buildscript {
    repositories {
        google()
    }
    dependencies {
        /*
         * Overrides the D8/R8 that AGP 8.10.1 bundles (8.10.9). Gradle's conflict
         * resolution picks the higher version, so this is the whole mechanism.
         *
         * 8.10.x miscompiles `NowPlayingScreen`, which is large enough — 36
         * parameters, ~5,500 dex instructions, registers past v287 — to hit a
         * register-allocation bug in debug-mode dexing. Resolving phis at one of
         * the join points emits `const/16 v29, #int 48` over the register already
         * holding the `MeshPalette` from `rememberArtworkColors`, and the
         * `MeshGradientBackground` call downstream then reads it back as a
         * reference:
         *
         *   [0x116d] copy-reference v16<-v29 type=PositiveByteConstant
         *
         * ART's verifier rejects the whole class for that, so the dev build died
         * with a VerifyError the moment the player composed. The JVM bytecode
         * kotlinc produces is valid — the fault is entirely in the dex lowering,
         * and it is fixed as of 8.11.32. 8.13.x is the newest 8.x line, and also
         * the first to read Kotlin 2.3 @Metadata: 8.10.9 caps out at 2.2.0 and
         * warns "malformed kotlin.Metadata" on every class this project compiles.
         *
         * Only debug dexing is affected — release-mode allocation keeps the
         * palette in place, which is why prod builds were fine and only dev
         * crashed. Removable once AGP itself bundles something past 8.11.32.
         */
        classpath("com.android.tools:r8:8.13.23")
    }
}
/*
 * The Android application's version is defined here. Android refuses an
 * update whose versionCode is lower than the one installed.
 *
 * No "v" in the name — the in-app updater reads it as a number; the "v" is the
 * release tag's alone.
 */
extra["ariaVersionCode"] = 28
extra["ariaVersionName"] = "1.8.1"

/*
 * Bump this by hand before cutting each sideloaded test build ("beta2",
 * "beta3", ...) and blank it out before cutting the real release. Marks the
 * versionName above as a pre-release: AppUpdateChecker.isNewer() treats any
 * "-suffix" as older than a clean release of the same number, so testers
 * still get the update prompt once the matching tag is actually published.
 *
 * Applied to release builds as well as debug ones, and that is the whole
 * point of it. A sideloaded beta is a *release* build — signed with the real
 * key, installed over the real package — so leaving the marker off it is
 * exactly the case that strands a tester: their build calls itself 1.6.1,
 * the published 1.6.1 then matches it, isNewer() says no, and no prompt ever
 * comes. Blanking this line is the one step that turns a beta into a release,
 * so it is the one place to get right.
 *
 * The watch app carries the same marker. It needs no prompt logic of its own:
 * the phone compares the watch's installed APK with the one it carries, so a
 * beta watch app shows "Update available" as soon as the phone has the release.
 */
extra["ariaBetaSuffix"] = "beta1"

plugins {
    id("com.android.application") version "8.10.1" apply false
    id("com.android.library") version "8.10.1" apply false
    id("org.jetbrains.kotlin.android") version "2.3.20" apply false
    id("com.google.devtools.ksp") version "2.3.11" apply false
    id("org.jetbrains.kotlin.multiplatform") version "2.3.20" apply false
    id("org.jetbrains.kotlin.jvm") version "2.3.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.20" apply false
    id("org.jetbrains.compose") version "1.10.3" apply false
}

/*
 * Room's Kotlin code generation uses KSP. KSP 2.3.11 is intentionally pinned:
 * it supports AGP 8.10.0+, so it fits this project's AGP 8.10.1 baseline,
 * while KSP 2.3.12 raised its minimum supported AGP to 8.12.0.
 *
 * Keep the dependency injection here bounded to :app and migrate it into the
 * module build when the project deliberately revisits build-logic structure.
 */
project(":app") {
    pluginManager.withPlugin("org.jetbrains.kotlin.android") {
        pluginManager.apply("com.google.devtools.ksp")
        dependencies.add("implementation", "androidx.room:room-runtime:2.8.5")
        dependencies.add("implementation", "androidx.room:room-ktx:2.8.5")
        // Experimental dev-debug-only Room processor scoping. The normal
        // compiler wiring is unchanged unless an isolated CI pilot opts in.
        // No KSP task is disabled, excluded, or skipped by this pilot switch.
        if (providers.gradleProperty("bitchord.roomProcessorMainOnlyPilot").orNull == "true") {
            configurations.matching { it.name == "kspDevDebug" }.configureEach {
                project(":app").dependencies.add(name, "androidx.room:room-compiler:2.8.5")
            }
        } else {
            dependencies.add("ksp", "androidx.room:room-compiler:2.8.5")
        }
        dependencies.add("testImplementation", "org.robolectric:robolectric:4.14.1")
    }
}
