plugins {
    alias(libs.plugins.earloft.android.library)
    alias(libs.plugins.earloft.android.compose)
    alias(libs.plugins.earloft.hilt)
}

android {
    namespace = "de.kleinabersmart.earloft.core.ui"
}

// Screens and view models shared by the phone and the car app: server forms, the Audiobookshelf sign-in and their parts.
dependencies {
    api(projects.core.designsystem)
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(projects.core.data)
    implementation(projects.core.download)
    implementation(projects.core.network)
    implementation(projects.core.playback)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.browser)
}
