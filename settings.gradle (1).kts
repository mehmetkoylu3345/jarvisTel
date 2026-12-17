pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Maven Central geçici olarak yanıt vermezse yedek adresler denenir.
        maven { url = uri("https://repo1.maven.org/maven2/") }
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
    }
}
rootProject.name = "Jarvis"
include(":app")
