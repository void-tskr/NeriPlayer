plugins {
    id("build-logic.android.feature-library")
}
android {
    namespace = "moe.ouom.neriplayer.receipt.trust"
}
dependencies {
    implementation(project(":her-receipt-contract"))
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver)
}
