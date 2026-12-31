plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    alias(libs.plugins.google.services)
    alias(libs.plugins.firebase.crashlytics)
}

// Google Analytics for Firebase (docs/ANALYTICS.md). The config lives in
// src/release/google-services.json only, so debug builds have no Firebase app
// and send nothing: testing never shows up in the numbers. WARN rather than
// the default ERROR so that debug builds, and any build before the file is
// added, still build; Analytics checks for a configured app before every call.
googleServices {
    missingGoogleServicesStrategy =
        com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy.WARN
}

// AdMob ids (docs/ADS.md). Not secrets: both are in every installed app.
//
// Google's published test ids serve labelled test ads and earn nothing. Debug
// builds always use them, because tapping real ads on your own phone gets an
// AdMob account suspended for invalid traffic. Release builds use the real
// ones below (the release workflow warns if they are ever set back to the
// test ids).
val admobTestAppId = "ca-app-pub-3940256099942544~3347511713"
val admobTestBannerId = "ca-app-pub-3940256099942544/6300978111"
val admobAppId = "ca-app-pub-1722344576753068~3209395800"
val admobBannerId = "ca-app-pub-1722344576753068/8984466660"

android {
    namespace = "dev.huelin.watchguru"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "dev.huelin.watchguru"
        minSdk = 26
        targetSdk = 36
        // Play rejects a second upload carrying a versionCode it has already
        // seen, so the release workflow sets it from its run number; a local
        // build gets 1, which is all a local build needs.
        versionCode = providers.gradleProperty("watchguru.versionCode").orNull?.toInt() ?: 1
        // The version both apps ship as lives in one file at the repository
        // root, so a release is one edit and a tag (docs/DEPLOYMENT.md).
        // No override on purpose: the store, the bundle's file name and the
        // release tag all have to say the same thing.
        versionName = providers.fileContents(rootProject.layout.projectDirectory.file("../VERSION"))
            .asText.get().trim()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // The Google OAuth *web* client id, not the Android one: Credential
        // Manager mints an ID token whose audience is the web client, and that
        // audience is what the backend's WATCH_GURU_AUTH_AUDIENCES must list.
        // Empty when unset, which SignInViewModel surfaces as a configuration
        // error rather than a mysterious sign-in failure.
        buildConfigField(
            "String",
            "GOOGLE_WEB_CLIENT_ID",
            "\"${providers.gradleProperty("watchguru.googleWebClientId").orNull ?: ""}\"",
        )
    }

    signingConfigs {
        create("release") {
            // Read from the environment so no key material is ever in the repo.
            // Absent locally, in which case the release build stays unsigned
            // and `assembleDebug` is unaffected.
            val keystorePath = System.getenv("WATCHGURU_KEYSTORE_FILE")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("WATCHGURU_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("WATCHGURU_KEY_ALIAS")
                keyPassword = System.getenv("WATCHGURU_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // A local backend over cleartext by default; see
            // src/debug's network_security_config.xml, which permits it for
            // 10.0.2.2 (the emulator's host loopback) only. tools/preview-android.sh sets
            // watchguru.debugApiBaseUrl to the live backend, so a debug build
            // can try a branch against real data and a real Google sign-in.
            val debugApiBaseUrl = providers.gradleProperty("watchguru.debugApiBaseUrl").orNull
                ?: "http://10.0.2.2:8080/"
            buildConfigField("String", "API_BASE_URL", "\"$debugApiBaseUrl\"")
            applicationIdSuffix = ".debug"
            // Pseudo-localisation, as Netflix and Airbnb run it before any
            // translator sees a string: in Developer options pick English
            // (XA) to get every string accented and about a third longer,
            // [Ţĥîš ţéxţ one two], which shows truncation and any text that
            // is not coming from a resource; Arabic (XB) mirrors the layout
            // right to left. Debug builds only, so it never ships.
            isPseudoLocalesEnabled = true
            manifestPlaceholders["admobAppId"] = admobTestAppId
            buildConfigField("String", "ADMOB_APP_ID", "\"$admobTestAppId\"")
            buildConfigField("String", "ADMOB_BANNER_ID", "\"$admobTestBannerId\"")
            // Sign in with Apple (#208): always on in debug builds, to try it.
            buildConfigField("boolean", "APPLE_SIGN_IN", "true")
        }
        release {
            // The deployed backend. A property so that a release can point at
            // a real one; the default is a placeholder that resolves to
            // nothing, and shipping it would produce an app that installs and
            // then cannot sign in. The release workflow refuses to build
            // without the property set, which is where that is caught.
            val apiBaseUrl = providers.gradleProperty("watchguru.apiBaseUrl").orNull
                ?: "https://api.watch-guru.example/"
            buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
            manifestPlaceholders["admobAppId"] = admobAppId
            buildConfigField("String", "ADMOB_APP_ID", "\"$admobAppId\"")
            buildConfigField("String", "ADMOB_BANNER_ID", "\"$admobBannerId\"")
            // Sign in with Apple (#208) stays off in release until a full
            // sign-in has been seen working on a phone against the live
            // backend; then flip the default here.
            val appleSignIn = providers.gradleProperty("watchguru.appleSignIn").orNull ?: "false"
            buildConfigField("boolean", "APPLE_SIGN_IN", appleSignIn)
            // Sign with the upload key when the release workflow provides one.
            // Without this line the config above is defined but never used, and
            // the bundle comes out unsigned, which Play refuses. Left unset
            // locally, where there is no keystore, so the build still runs.
            if (!System.getenv("WATCHGURU_KEYSTORE_FILE").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            // The app's own rules keep crash reports readable (#326). A file
            // that is not named here does nothing, and says nothing (#443).
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Android's own checks (#442), run by CI on the debug variant. Every
    // finding fails the build, so a new one is fixed or named here with its
    // reason, and none is lost in a list nobody reads.
    lint {
        warningsAsErrors = true
        disable += setOf(
            // Newer versions are Dependabot's work, and the target API level
            // is a change of its own (Play's deadline is each August).
            "GradleDependency",
            "NewerVersionAvailable",
            "AndroidGradlePluginVersion",
            "OldTargetApi",
            // Attributes older Android versions ignore, which is the intent.
            "UnusedAttribute",
            // The one onNewToken() stands for is onRegistered() by now.
            "MissingFirebaseInstanceTokenRefresh",
            // Play brings the languages of the phone and of the app's setting;
            // the diagnostics report is in English, which is always there.
            "AppBundleLocaleChanges",
            // EncryptedTokenStore waits for the write on purpose.
            "ApplySharedPref",
            // "%1$d of %2$d watched" and the like, read one by one: what needs
            // a plural has one.
            "PluralsCandidate",
            // Calls "in Folge" and "Prime Video" misspelt.
            "Typos",
            // The widgets' previews are pictures, not icons.
            "VectorRaster",
            // A matter of taste: prefs.edit().putX().apply() or edit { }.
            "UseKtx",
        )
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlin {
        compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":api-client"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.material.icons.extended)
    implementation(libs.reorderable)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.security.crypto)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)

    implementation(libs.ads.nextgen)
    implementation(libs.ump)
    // The in-app rating dialog (#255), shown only at a happy moment.
    implementation(libs.play.review)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.crashlytics)
    // New-episode notifications (#422). Installations gives the id Messaging
    // is registered under.
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.installations)

    implementation(libs.coil.compose)
    implementation(libs.kotlinx.coroutines)

    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)
    implementation(libs.androidx.work.runtime)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.viewmodel.compose)

    coreLibraryDesugaring(libs.desugar.jdk.libs)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
