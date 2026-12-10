plugins {
    alias(libs.plugins.earloft.android.library)
    alias(libs.plugins.earloft.hilt)
}

android {
    namespace = "de.kleinabersmart.earloft.core.datasource"
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.common)
    implementation(libs.androidx.core.ktx)
    api(projects.core.network)

    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.androidx.media3.inspector)
    // Tags of files on a WebDAV share: Media3 reads them through the shared OkHttp client (RemoteTagReader).
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.datasource.okhttp)

    testImplementation(libs.okhttp.mockwebserver)
    // XmlPullParser for `metadata.opf` (android.jar only has stubs).
    testImplementation(libs.kxml2)
    testImplementation(libs.kotlinx.coroutines.test)
    // RemoteTagReaderTest runs Media3's extractors on sample files.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
