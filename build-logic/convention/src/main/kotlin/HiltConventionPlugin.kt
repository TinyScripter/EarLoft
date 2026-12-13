import de.kleinabersmart.earloft.buildlogic.libs
import de.kleinabersmart.earloft.buildlogic.library
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/** Must be applied after the Android plugin. */
class HiltConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.google.devtools.ksp")
            pluginManager.apply("com.google.dagger.hilt.android")

            dependencies {
                "implementation"(libs.library("hilt-android"))
                "ksp"(libs.library("hilt-compiler"))
                // Lets Hilt read the metadata of the Kotlin version the project compiles with.
                "ksp"(libs.library("kotlin-metadata-jvm"))
            }
        }
    }
}
