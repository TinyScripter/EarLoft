import de.kleinabersmart.earloft.buildlogic.Platform
import de.kleinabersmart.earloft.buildlogic.appVersion

// The app for cars with Android Automotive OS (concept 18). The car draws the media UI itself from the PlaybackService of
// :core:playback; this module only adds the manifest, the bindings and (later) the settings and sign-in screens.
plugins {
    alias(libs.plugins.earloft.android.application)
    alias(libs.plugins.earloft.android.compose)
    alias(libs.plugins.earloft.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "de.kleinabersmart.earloft.automotive"

    defaultConfig {
        // Same as the phone app: one Play listing, the car gets its own track (concept 18.1).
        applicationId = "de.kleinabersmart.earloft"
        // Every car with Android Automotive OS runs Android 9 or newer.
        minSdk = 28
        versionCode = appVersion.versionCode(Platform.AUTOMOTIVE)
        versionName = appVersion.name
    }

    buildTypes {
        debug {
            // Same as phone and watch, so the Drive sync and its OAuth client of the debug app work here too.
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
    implementation(projects.core.model)
    implementation(projects.core.database)
    implementation(projects.core.network)
    implementation(projects.core.datasource)
    implementation(projects.core.data)
    implementation(projects.core.download)
    implementation(projects.core.playback)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.serialization.json)
}
