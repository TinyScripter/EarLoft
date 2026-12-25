package de.kleinabersmart.earloft.buildlogic

import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider
import org.gradle.kotlin.dsl.getByType

/** Shared SDK and Java levels for all modules. */
object BuildConfig {
    const val COMPILE_SDK = 37

    /** Minor API level of [COMPILE_SDK] (37.1); compile-time only, runtime behavior follows [TARGET_SDK]. */
    const val COMPILE_SDK_MINOR = 1
    const val TARGET_SDK = 37
    const val MIN_SDK = 26
    const val MIN_SDK_WEAR = 30
    val JAVA_VERSION = JavaVersion.VERSION_17

    /**
     * The languages phone, watch and car app are built with. The other translations stay in `values-*` but are left out of
     * the build, including those of the libraries: the Play listing has to be in every language the app offers (Wear OS app
     * quality WO-G2), and it only exists in English and German. To enable a language again, add it here and, for the phone,
     * in `app/src/main/res/xml/locales_config.xml` (the watch generates its list from the built resources), and move its
     * listing from `fastlane/metadata/disabled/<locale>/` back to `fastlane/metadata/android/`.
     * Translated so far: fr, es, it, pt (Brazilian, `values-pt`), pt-rPT (needs its own entry, `pt` alone drops it), nl, pl,
     * sv, da, nb, fi, cs.
     */
    val APP_LANGUAGES = setOf("en", "de")

    /**
     * For the unit tests: Robolectric needs access to internal JDK classes on JDK 25. IPv4 only, because the mock servers
     * listen on 127.0.0.1 while `localhost` is tried as ::1 first: if another process (e.g. an emulator) happens to have
     * the same port there, it gets the request and the test times out.
     */
    val UNIT_TEST_JVM_ARGS = listOf(
        "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
        "-Djava.net.preferIPv4Stack=true",
    )
}

val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

fun VersionCatalog.library(alias: String): Provider<MinimalExternalModuleDependency> =
    findLibrary(alias).orElseThrow { IllegalArgumentException("Library '$alias' is missing in the version catalog") }
