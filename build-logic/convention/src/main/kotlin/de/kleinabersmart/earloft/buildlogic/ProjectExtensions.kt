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
     * The languages phone and watch app are built with; each needs its own Play listing in
     * `fastlane/metadata/android/<locale>/` (Wear OS app quality WO-G2). To add a language, add it here and, for the
     * phone, in `app/src/main/res/xml/locales_config.xml` (the watch generates its list from the built resources).
     * `pt` is Brazilian Portuguese (`values-pt`); European Portuguese (`values-pt-rPT`) needs its own entry, `pt` alone drops it.
     */
    val APP_LANGUAGES = setOf("en", "de", "fr", "es", "it", "pt", "pt-rPT", "nl", "pl", "sv", "da", "nb", "fi", "cs")

    /** Robolectric needs access to internal JDK classes on JDK 25. */
    const val ROBOLECTRIC_JVM_ARGS = "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED"
}

val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

fun VersionCatalog.library(alias: String): Provider<MinimalExternalModuleDependency> =
    findLibrary(alias).orElseThrow { IllegalArgumentException("Library '$alias' is missing in the version catalog") }
