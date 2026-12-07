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

    /** Robolectric needs access to internal JDK classes on JDK 25. */
    const val ROBOLECTRIC_JVM_ARGS = "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED"
}

val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

fun VersionCatalog.library(alias: String): Provider<MinimalExternalModuleDependency> =
    findLibrary(alias).orElseThrow { IllegalArgumentException("Library '$alias' is missing in the version catalog") }
