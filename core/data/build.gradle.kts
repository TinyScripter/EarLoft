plugins {
    alias(libs.plugins.earloft.android.library)
    alias(libs.plugins.earloft.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "de.kleinabersmart.earloft.core.data"
}

dependencies {
    api(projects.core.model)
    api(projects.core.datasource)
    implementation(projects.core.common)
    implementation(libs.androidx.core.ktx)
    implementation(projects.core.database)
    implementation(projects.core.network)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.coroutines.android)
    // Payloads and files of the device sync (`sync_konzept.md`).
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.materialkolor)

    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.work.testing)
}
