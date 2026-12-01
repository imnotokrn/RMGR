// AGP 9 ships built-in Kotlin, so there is no org.jetbrains.kotlin.android plugin here.
// The Kotlin version is pinned through the buildscript classpath and must match the compose compiler plugin.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.0")
    }
}

plugins {
    id("com.android.application") version "9.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.0" apply false
}
