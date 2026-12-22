import de.kleinabersmart.earloft.buildlogic.Platform
import de.kleinabersmart.earloft.buildlogic.appVersion

// The app for cars with Android Automotive OS (concept 18). The car draws the media UI itself from the PlaybackService of
// :core:playback; this module adds the manifest, the bindings and the settings and sign-in activity.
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
    implementation(projects.core.designsystem)
    // The phone's server forms and settings rows.
    implementation(projects.core.ui)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.serialization.json)
    // The QR code for pairing with the phone (concept 18.4a); only the encoder, no camera.
    implementation(libs.zxing.core)

    // ViewModel tests with the real Hilt graph under Robolectric, as in :app.
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.compiler)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    // Google Drive for the pairing.
    testImplementation(libs.okhttp.mockwebserver)
}
