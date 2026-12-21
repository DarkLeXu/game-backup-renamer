pluginManagement {
    repositories {
        // Use the canonical Maven Central endpoint explicitly. Some Android IDE
        // environments redirect the shorthand mavenCentral() repository to an
        // incomplete local cache.
        maven { url = uri("https://repo.maven.apache.org/maven2") }
        google()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("https://repo.maven.apache.org/maven2") }
        google()
    }
}

rootProject.name = "PKGRenamer"
include(":app")
