plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** Same Tink version as backend/build.gradle.kts (SPEC §3: one pinned version). */
val tinkVersion = "1.24.0"

// Public demo keys from `cd backend && ./gradlew generateKeys` are bundled as assets (SPEC §3).
val publicKeysDir = rootDir.resolve("../keys/public")
val keyAssetsDir = layout.buildDirectory.dir("generated/keyAssets")

val copyPublicKeys by tasks.registering(Copy::class) {
    val required = listOf("hpke_public.json", "command_public.b64")
    doFirst {
        val missing = required.filterNot { publicKeysDir.resolve(it).isFile }
        check(missing.isEmpty()) {
            "Missing ${missing.joinToString()} in ${publicKeysDir.normalize()}. " +
                "Run `cd backend && ./gradlew generateKeys` once for the whole team, or pull keys/public from main."
        }
    }
    from(publicKeysDir) { include(required) }
    into(keyAssetsDir)
}

android {
    namespace = "app.rubblemesh"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.rubblemesh"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0-bhl"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    sourceSets["main"].assets.srcDir(keyAssetsDir)

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

tasks.named("preBuild") { dependsOn(copyPublicKeys) }

dependencies {
    implementation("app.rubblemesh:protocol")

    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("com.google.android.gms:play-services-base:18.5.0")
    implementation("com.google.crypto.tink:tink-android:$tinkVersion")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    testImplementation("junit:junit:4.13.2")
}
