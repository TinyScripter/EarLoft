import de.kleinabersmart.earloft.buildlogic.Platform
import de.kleinabersmart.earloft.buildlogic.appVersion

plugins {
    alias(libs.plugins.earloft.android.application)
    alias(libs.plugins.earloft.android.compose)
    alias(libs.plugins.earloft.hilt)
    alias(libs.plugins.kotlin.serialization)
    // Generates the list of all dependencies with their licenses at build time (Settings → Licenses).
    alias(libs.plugins.aboutlibraries.android)
}

/**
 * Splits the library list of the watch app (`:wear:exportLibraryDefinitions`) into extra definitions for the AboutLibraries plugin
 * (`libraries/`, `licenses/`). That way the phone's license list also covers everything only the watch uses; the watch shows none of its own.
 */
abstract class WearLicenseDefinitions : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val wearLibraries: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun split() {
        val out = outputDir.get().asFile.apply { deleteRecursively() }
        @Suppress("UNCHECKED_CAST")
        val export = groovy.json.JsonSlurper().parse(wearLibraries.get().asFile) as Map<String, Any?>
        fun write(dir: String, name: String, value: Any?) =
            out.resolve(dir).apply { mkdirs() }.resolve("$name.json").writeText(groovy.json.JsonOutput.toJson(value))
        @Suppress("UNCHECKED_CAST")
        (export["libraries"] as List<Map<String, Any?>>).forEach { write("libraries", it["uniqueId"].toString().replace(':', '_'), it) }
        @Suppress("UNCHECKED_CAST")
        (export["licenses"] as Map<String, Any?>).forEach { (key, license) -> write("licenses", key, license) }
    }
}

val wearLicenseDefinitions = tasks.register<WearLicenseDefinitions>("wearLicenseDefinitions") {
    dependsOn(":wear:exportLibraryDefinitions")
    wearLibraries = rootProject.layout.projectDirectory.file("wear/build/aboutLibraries/wear-libraries.json")
    outputDir = layout.buildDirectory.dir("generated/wearLicenseDefinitions")
}

aboutLibraries {
    collect {
        configPath = wearLicenseDefinitions.flatMap { it.outputDir }
    }
}

/**
 * Puts `PRIVACY.md` and `PRIVACY.de.md` from the project root into the app as assets (About → Privacy policy),
 * so they exist only once. Which file is shown is defined by the string resource `privacy_asset`.
 */
abstract class PrivacyPolicyAsset : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val sources: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        sources.forEach { it.copyTo(out.resolve(it.name)) }
    }
}

val privacyPolicyAsset = tasks.register<PrivacyPolicyAsset>("privacyPolicyAsset") {
    sources.from(rootProject.layout.projectDirectory.files("PRIVACY.md", "PRIVACY.de.md"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(privacyPolicyAsset, PrivacyPolicyAsset::outputDir)
    }
}

/**
 * Pairing a car (concept 18.4a): the "Pair car" row in Sync between devices and the earloft://pair link. Off until the car app
 * (:automotive) is released; on in debug builds for its development. As a constant (`BuildConfig.CAR_PAIRING`), so R8 removes
 * the page from builds without it, and as a resource (`@bool/car_pairing`) for the manifest. The code scanner library is only a
 * debug dependency (`PairingCodeScanner.kt` in `src/debug` and `src/release`), and the link's `PairCarLinkActivity` is only in
 * `src/debug/AndroidManifest.xml`. To release car pairing: switch it on here, make the library an `implementation`, move the debug
 * `PairingCodeScanner.kt` and the activity alias to `src/main`, and name the scanner in `PRIVACY.md`, `PRIVACY.de.md` and Play's
 * data safety form again.
 */
fun com.android.build.api.dsl.VariantDimension.carPairing(enabled: Boolean) {
    buildConfigField("boolean", "CAR_PAIRING", enabled.toString())
    resValue("bool", "car_pairing", enabled.toString())
}

android {
    namespace = "de.kleinabersmart.earloft"

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    defaultConfig {
        applicationId = "de.kleinabersmart.earloft"
        versionCode = appVersion.versionCode(Platform.MOBILE)
        versionName = appVersion.name
        carPairing(false)
    }

    buildTypes {
        debug {
            carPairing(true)
            // Debug and release can be installed side by side. The watch gets the same suffix
            // so the debug apps on phone and watch still find each other (same applicationId, Data Layer).
            applicationIdSuffix = ".debug"
        }
        release {
            optimization {
                enable = true
            }
        }
    }
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.designsystem)
    implementation(projects.core.ui)
    implementation(projects.core.data)
    implementation(projects.core.playback)
    implementation(projects.core.download)
    implementation(projects.core.wearsync)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    // Navigation rail instead of a bottom bar on wide windows (tablet, foldable, landscape).
    implementation(libs.androidx.compose.navigationsuite)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.coil.compose)
    // Podcast images come straight from the feed (web addresses); without this Coil doesn't load http(s) URLs.
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    // Widget: per-second ticks at speed ≠ 1× only while the app itself is not in the foreground.
    implementation(libs.androidx.lifecycle.process)
    // Keeps the process alive while files are going to the watch (WatchTransferWorker).
    implementation(libs.androidx.work.runtime)
    // Chromecast only on the phone; :core:playback (also used by :wear) only knows PlayerFactory.
    implementation(libs.androidx.media3.cast)
    // Episode clips (concept 13): cut a part to an audio file and listen to it before sharing, beside the session's player.
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.aboutlibraries.compose.m3)
    // Audiobookshelf sign-in via OpenID in an Auth Tab (concept 12.11).
    implementation(libs.androidx.browser)
    // Sync via Google Drive: access to the app's hidden folder (sync_konzept.md 4.1).
    implementation(libs.play.services.auth)
    implementation(libs.kotlinx.coroutines.play.services)
    // Reads the car's pairing code (concept 18.4a) without the camera permission; not in the release, see carPairing above.
    debugImplementation(libs.play.services.code.scanner)

    // ViewModel tests (review A3): real Hilt graph under Robolectric, only playback is faked.
    testImplementation(libs.hilt.android.testing)
    // Write test data directly into the database.
    testImplementation(projects.core.database)
    // Hold the database in a test, e.g. to keep a write pending.
    testImplementation(libs.androidx.room.runtime)
    kspTest(libs.hilt.compiler)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.work.testing)
    // A server that answers the form's connection test when the test says so.
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
