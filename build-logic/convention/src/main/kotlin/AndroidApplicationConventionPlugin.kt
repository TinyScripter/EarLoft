import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.HasUnitTestBuilder
import de.kleinabersmart.earloft.buildlogic.BuildConfig
import de.kleinabersmart.earloft.buildlogic.libs
import de.kleinabersmart.earloft.buildlogic.library
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import java.util.Properties

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.application")

            extensions.configure<ApplicationAndroidComponentsExtension> {
                beforeVariants { variantBuilder ->
                    (variantBuilder as? HasUnitTestBuilder)?.enableUnitTest = true
                }
            }


            extensions.configure<ApplicationExtension> {
                compileSdk {
                    version = release(BuildConfig.COMPILE_SDK) { minorApiLevel = BuildConfig.COMPILE_SDK_MINOR }
                }
                defaultConfig {
                    minSdk = BuildConfig.MIN_SDK
                    targetSdk = BuildConfig.TARGET_SDK
                    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                }
                // Only the enabled languages go into the APK; see BuildConfig.APP_LANGUAGES.
                androidResources.localeFilters += BuildConfig.APP_LANGUAGES
                compileOptions {
                    sourceCompatibility = BuildConfig.JAVA_VERSION
                    targetCompatibility = BuildConfig.JAVA_VERSION
                }
                testOptions.unitTests {
                    isIncludeAndroidResources = true
                    all { it.jvmArgs(BuildConfig.ROBOLECTRIC_JVM_ARGS) }
                }

                // keystore.properties in the project root (not checked in): storeFile, storePassword, keyAlias, keyPassword.
                // If the file is missing, release stays unsigned so the build still runs.
                val keystoreFile = rootProject.file("keystore.properties")
                if (keystoreFile.exists()) {
                    val props = Properties().apply { keystoreFile.inputStream().use(::load) }
                    signingConfigs {
                        create("release") {
                            storeFile = rootProject.file(props.getProperty("storeFile"))
                            storePassword = props.getProperty("storePassword")
                            keyAlias = props.getProperty("keyAlias")
                            keyPassword = props.getProperty("keyPassword")
                        }
                    }
                    buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
                }
            }

            tasks.withType(org.jetbrains.kotlin.gradle.tasks.KotlinCompile::class.java).configureEach {
                compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(BuildConfig.JAVA_VERSION.toString()))
            }

            dependencies {
                "testImplementation"(libs.library("junit"))
            }
        }
    }
}
