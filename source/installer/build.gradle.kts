// Veil Installer: an Android phone app that installs Veil on a TV over Wi-Fi (wireless debugging),
// doing what install.ps1 / install.sh do on a computer. Released separately from Veil, with tags like
// installer-v1.0.0 (Veil and the computer installers ignore those tags).
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Official releases: -PveilRelease=true -PveilVersion=1.0.0, signed with Veil's release key.
val officialRelease = findProperty("veilRelease") == "true"
val releaseVersion = (findProperty("veilVersion") as String?)?.removePrefix("v")?.removePrefix("installer-v")
val releaseCode: Int? = releaseVersion?.split('.')?.mapNotNull { it.toIntOrNull() }?.let { v ->
    require(v.size == 3) { "veilVersion must look like 1.0.0" }
    v[0] * 10_000 + v[1] * 100 + v[2]
}
val releaseKeystore = System.getenv("VEIL_KEYSTORE")?.takeIf { it.isNotBlank() }

android {
    namespace = "dev.veil.installer"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.veil.installer"
        minSdk = 28 // Android 9: the TLS that wireless-debugging pairing needs
        targetSdk = 34
        versionCode = releaseCode ?: 1
        versionName = releaseVersion ?: "1.0-source"
    }

    signingConfigs {
        if (releaseKeystore != null) create("veil") {
            storeFile = file(releaseKeystore)
            storePassword = System.getenv("VEIL_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("VEIL_KEY_ALIAS") ?: "veil"
            keyPassword = System.getenv("VEIL_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("veil")?.takeIf { officialRelease } ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
    // Tests run on the PC (JVM): Android calls return defaults instead of throwing.
    testOptions { unitTests.isReturnDefaultValues = true; unitTests.all { it.environment("VEIL_TEST_TV", System.getenv("VEIL_TEST_TV") ?: "") } }
    packaging { resources { excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES") } }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // ADB client with wireless-debugging pairing (GPL-3.0-or-later / Apache-2.0), plus the TLS 1.3 it needs
    // and BouncyCastle to make this app's own ADB certificate.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81") // same BouncyCastle line as libadb
    testImplementation("junit:junit:4.13.2")
    // The PC test talks to a real TV: Conscrypt for the PC instead of the Android one.
    testImplementation("org.conscrypt:conscrypt-openjdk-uber:2.5.2")
}
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "org.conscrypt", module = "conscrypt-android")
}
