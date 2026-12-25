plugins {
    id("build-logic.android.feature-library")
}
android {
    namespace = "moe.ouom.neriplayer.receipt.contract"
}
dependencies {
    testImplementation(libs.junit)
}
