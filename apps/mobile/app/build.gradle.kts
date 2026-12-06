import groovy.json.JsonSlurper
import java.util.Properties

plugins {
    id("com.android.application")
}

// El nombre y el color salen de brand.json y la versión de apps/web/package.json: no hay que
// tocar nada acá al cambiar el nombre ni al subir la versión (CLAUDE.md).
val repo = rootProject.projectDir.resolve("../..")
@Suppress("UNCHECKED_CAST")
val brand = JsonSlurper().parse(repo.resolve("brand.json")) as Map<String, Any>
@Suppress("UNCHECKED_CAST")
val web = JsonSlurper().parse(repo.resolve("apps/web/package.json")) as Map<String, Any>
val version = web["version"] as String
val (major, minor, patch) = version.split(".").map { it.toInt() }

// Firma del release: keystore.properties (fuera del repo) con storeFile, storePassword, keyAlias
// y keyPassword. Sin ese archivo el release sale firmado con la clave de debug.
val keystore = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "dev.mrtn.library"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.mrtn.library"
        minSdk = 26
        targetSdk = 37
        versionCode = major * 10000 + minor * 100 + patch
        versionName = version
        resValue("string", "app_name", brand["name"] as String)
        resValue("color", "brand_bg", brand["themeColor"] as String)
    }
    signingConfigs {
        if (!keystore.isEmpty) {
            create("release") {
                storeFile = rootProject.file(keystore.getProperty("storeFile"))
                storePassword = keystore.getProperty("storePassword")
                keyAlias = keystore.getProperty("keyAlias")
                keyPassword = keystore.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    buildFeatures {
        resValues = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

base {
    archivesName = "${brand["name"]}-$version"
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.webkit:webkit:1.14.0")
}
