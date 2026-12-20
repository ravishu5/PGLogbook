import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun config(name: String): String =
    (localProps.getProperty(name) ?: providers.gradleProperty(name).orNull ?: System.getenv(name) ?: "").trim()

// ---- versioning: android/version.properties is the single source of truth (the release workflow bumps it).
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val appVersionName: String = (providers.gradleProperty("VERSION_NAME").orNull ?: versionProps.getProperty("VERSION_NAME") ?: "1.0.0").trim().removePrefix("v")

/** MAJOR * 10000 + MINOR * 100 + PATCH, so every release has a higher versionCode and installs over the last one. */
fun versionCodeOf(name: String): Int {
    val parts = name.substringBefore('-').split('.').map { it.toIntOrNull() ?: error("Invalid VERSION_NAME '$name'") }
    require(parts.size == 3 && parts[1] < 100 && parts[2] < 100) { "VERSION_NAME must be MAJOR.MINOR.PATCH with MINOR and PATCH below 100: '$name'" }
    return parts[0] * 10000 + parts[1] * 100 + parts[2]
}

// ---- release signing: the same key must sign every release, or phones refuse the in-place update.
val releaseStoreFile = config("RELEASE_STORE_FILE")

android {
    namespace = "org.mdpeds.logbook"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.mdpeds.logbook"
        minSdk = 26
        targetSdk = 36
        versionCode = versionCodeOf(appVersionName)
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
        buildConfigField("String", "SMTP_HOST", "\"${config("SMTP_HOST")}\"")
        buildConfigField("int", "SMTP_PORT", (config("SMTP_PORT").toIntOrNull() ?: 465).toString())
        buildConfigField("String", "SMTP_USER", "\"${config("SMTP_USER")}\"")
        buildConfigField("String", "SMTP_PASS", "\"${config("SMTP_PASS")}\"")
        buildConfigField("String", "SMTP_FROM", "\"${config("SMTP_FROM")}\"")
        buildConfigField("String", "SMTP_SECURITY", "\"${config("SMTP_SECURITY").ifBlank { "SSL" }}\"")
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"${config("GOOGLE_CLIENT_ID")}\"")
        // GitHub repository ("owner/name") whose releases the app checks for updates; blank disables the check.
        buildConfigField("String", "UPDATE_REPO", "\"${config("UPDATE_REPO").ifBlank { "ravishu5/PGLogbook" }}\"")
    }

    signingConfigs {
        if (releaseStoreFile.isNotEmpty()) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = config("RELEASE_STORE_PASSWORD")
                keyAlias = config("RELEASE_KEY_ALIAS")
                keyPassword = config("RELEASE_KEY_PASSWORD").ifBlank { config("RELEASE_STORE_PASSWORD") }
            }
        }
    }

    flavorDimensions += "backend"
    productFlavors {
        // In-memory backend with seeded development data and the same RBAC rules.
        create("demo") {
            dimension = "backend"
            applicationIdSuffix = ".demo"
            versionNameSuffix = "-demo"
            buildConfigField("String", "UPDATE_ASSET", "\"PGLogbook-demo.apk\"")
            buildConfigField("String", "SUPABASE_URL", "\"\"")
            buildConfigField("String", "SUPABASE_ANON_KEY", "\"\"")
        }
        // Production backend: Supabase (PostgreSQL + Auth + RLS + Storage).
        create("supabase") {
            dimension = "backend"
            buildConfigField("String", "SUPABASE_URL", "\"${config("SUPABASE_URL")}\"")
            buildConfigField("String", "SUPABASE_ANON_KEY", "\"${config("SUPABASE_ANON_KEY")}\"")
            buildConfigField("String", "UPDATE_ASSET", "\"PGLogbook.apk\"")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Without a release key (local builds) fall back to the debug key; CI always provides the release key.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Canonical reference data shared with the Supabase seed generator.
    sourceSets {
        getByName("main") {
            assets.srcDir("../../reference-data")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

kotlin {
    compilerOptions {
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
        )
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.browser)

    implementation(libs.retrofit)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
