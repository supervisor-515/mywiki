pluginManagement {
    repositories {
        google()
        // Maven Central이 요청이 많다며 거절할 때가 있어 구글의 미러를 먼저 쓴다.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        // Maven Central이 요청이 많다며 거절할 때가 있어 구글의 미러를 먼저 쓴다.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
    }
}
rootProject.name = "mywiki"
include(":core", ":app")
