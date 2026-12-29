pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "NeriPlayer"
include(":app")
fun includeOwnedLibrary(path: String) {
    include(path)
    project(path).projectDir = file("modules/${path.drop(1).replace(':', '/')}")
}

val ownedLibraryPaths = file("gradle/owned-modules.txt").readLines().filter { it.isNotBlank() }
ownedLibraryPaths.forEach(::includeOwnedLibrary)
ownedLibraryPaths.filter { it.count { character -> character == ':' } > 1 }
    .map { it.substringBeforeLast(':') }.distinct().forEach { parent ->
        project(parent).projectDir = file("modules/${parent.drop(1).replace(':', '/')}")
    }
include(":her-receipt-app-api")
project(":her-receipt-app-api").projectDir = file("modules/her-receipt-app-api")
include(":her-receipt-legacy-api")
project(":her-receipt-legacy-api").projectDir = file("modules/her-receipt-legacy-api")
include(":her-receipt-trusted-core")
project(":her-receipt-trusted-core").projectDir = file("modules/her-receipt-trusted-core")
include(":her-receipt-integration-tests")
project(":her-receipt-integration-tests").projectDir = file("modules/her-receipt-integration-tests")
include(":ksp-annotations")
include(":ksp-processor")
include(":accompanist-lyrics-core")
include(":accompanist-lyrics-ui")
include(":hidden-api")
include(":baselineprofile")
includeBuild("build-logic")

project(":accompanist-lyrics-core").projectDir = file("np-submodule/accompanist-lyrics-core")
project(":accompanist-lyrics-ui").projectDir = file("np-submodule/accompanist-lyrics-ui/src")
