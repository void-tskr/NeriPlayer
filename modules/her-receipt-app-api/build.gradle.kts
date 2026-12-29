plugins {
    id("build-logic.android.feature-library")
}
android {
    namespace = "moe.ouom.neriplayer.receipt.contract"
}
dependencies {
    api(libs.gson)
    testImplementation(libs.junit)
}
