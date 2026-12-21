// Explicit repositories for legacy buildscript classpath dependencies.
// Code On The Go reported looking for this artifact only in its local Maven cache.
buildscript {
    repositories {
        maven { url = uri("https://repo.maven.apache.org/maven2") }
        google()
        gradlePluginPortal()
    }
}

plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
