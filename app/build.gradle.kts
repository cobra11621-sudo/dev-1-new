import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val buildMoment = ZonedDateTime.now(ZoneId.of("Asia/Seoul"))
val timestampVersionCode =
    ((buildMoment.year - 2000) * 366 + buildMoment.dayOfYear) * 86_400 + buildMoment.toLocalTime().toSecondOfDay()
val timestampVersionName = buildMoment.format(DateTimeFormatter.ofPattern("yyyy.MM.dd-HH:mm:ss"))

android {
    namespace = "com.cobra.dev1new"
    compileSdk = 36

    // All APKs and Gradle-generated build products belong in the disposable
    // workspace area. Deleting this folder is safe; Gradle recreates it.
    layout.buildDirectory.set(rootProject.layout.projectDirectory.dir("../delete/dev-1-new-build"))

    defaultConfig {
        applicationId = "com.cobra.dev1new"
        minSdk = 29
        targetSdk = 36
        versionCode = timestampVersionCode
        versionName = timestampVersionName
    }

    signingConfigs {
        create("workspaceDebug") {
            storeFile = rootProject.file("../nodelete/android-signing/native-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("workspaceDebug")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.10.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.compose.runtime:runtime-saveable")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
