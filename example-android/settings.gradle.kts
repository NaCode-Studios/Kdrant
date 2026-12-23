// A build of its own, so that nobody needs an Android SDK to build Kdrant. It consumes the artifacts the way an
// application does, from a repository, and `.github/scripts/prove-android.sh` puts them there first.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri("../build/repository") } }
            filter { includeGroup("io.github.nacode-studios") }
        }
        google()
        mavenCentral()
    }
    versionCatalogs { create("libs") { from(files("../gradle/libs.versions.toml")) } }
}

rootProject.name = "example-android"
