import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing: keystore and its password live OUTSIDE git (keystore/ is in .gitignore).
// keystore/signing.properties: storeFile, keyAlias, passwordFile (the password itself is never in a build file).
val signingProps = Properties().apply {
    val f = rootProject.file("keystore/signing.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
val signingPassword: String? = signingProps.getProperty("passwordFile")?.let { p ->
    file(p).takeIf { it.isFile }?.readText()?.trim()
}

// Trusted distribution root for this edition. Never use a URL supplied by a WebView or a ZIP.
fun downloadDirectory(property: String): String {
    val value = providers.gradleProperty(property).orNull.orEmpty()
    require(value.isEmpty() || value.matches(
    Regex("https://[a-zA-Z0-9.-]+(:[0-9]{1,5})?/([a-zA-Z0-9_-]+/)*")
)) { "Use an HTTPS directory ending in / without credentials or URL parameters" }
    return value
}
val pmcProgramsUrl = downloadDirectory("pmcProgramsUrl")
val pmcLanguagesUrl = downloadDirectory("pmcLanguagesUrl")
if (signingPassword != null) require(pmcProgramsUrl.isNotEmpty()) { "Configure the program directory before signing" }

android {
    namespace = "mcc.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "eu.petronus.operationalcentre"
        minSdk = 29
        targetSdk = 35
        buildConfigField("String", "PMC_PROGRAMS_URL", "\"$pmcProgramsUrl\"")
        buildConfigField("String", "PMC_LANGUAGES_URL", "\"$pmcLanguagesUrl\"")
        versionCode = 56
        versionName = "0.8.39"
    }

    signingConfigs {
        if (signingPassword != null) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingPassword
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingPassword
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }

    // Package the Termux bridge so Settings can install it from the APK.
    sourceSets["main"].assets.srcDirs("../mcc-side/bridge")

    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    implementation(project(":core"))
    implementation(project(":fm"))
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}
