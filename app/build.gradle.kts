plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "org.jarsi.betascout"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.jarsi.betascout"
        minSdk = 26
        targetSdk = 36
        versionCode = 21
        versionName = "0.6.10"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // No default for the "disposableInstall" runner argument, on purpose.
        // Some instrumented tests change the installed app itself (grant the
        // notification permission, finish onboarding, post and cancel the
        // sign-in notice) and cannot put it back; they are skipped unless the
        // person starting the run says the install may be changed:
        //   -Pandroid.testInstrumentationRunnerArguments.disposableInstall=true
        // A Gradle run alone proves nothing about that — it installs over an
        // existing debug install, and can be told to leave the app in place.
    }

    signingConfigs {
        // Signing material comes from the environment (CI secrets or a local
        // shell); without it the release build stays unsigned.
        create("release") {
            val keystorePath = System.getenv("BETASCOUT_KEYSTORE")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("BETASCOUT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("BETASCOUT_KEY_ALIAS")
                keyPassword = System.getenv("BETASCOUT_KEY_PASSWORD")
            }
        }
    }

    // F-Droid's build server strips nothing (AGP finds no matching NDK there), so
    // the AndroidX native libraries must ship untouched here too, whatever NDK
    // this machine or CI has; otherwise the two builds differ byte for byte.
    packaging {
        jniLibs {
            keepDebugSymbols += "**/*.so"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // The git-revision file AGP embeds would tie reproducibility to the
            // exact checkout state.
            vcsInfo {
                include = false
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // aapt2's default ignore list plus the tooling-generated, gitignored
        // adi-registration.properties that otherwise rides along from
        // src/main/assets into every locally built APK (but not CI's), leaking a
        // developer-machine identifier and making the two builds differ.
        ignoreAssetsPattern =
            "!.svn:!.git:!.ds_store:!*.scc:.*:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~:" +
                "!adi-registration.properties"
    }

    dependenciesInfo {
        // The dependency block AGP adds to the APK signing block is encrypted for
        // Google Play only; F-Droid's scanner flags it as an opaque blob.
        includeInApk = false
        includeInBundle = false
    }

    testOptions {
        // Diagnostic android.util.Log calls in data classes become no-ops in JVM unit tests.
        unitTests.isReturnDefaultValues = true
    }

    // Exercise the gesture fixture's scroll checks in host tests as well.
    sourceSets["test"].java.srcDir("src/sharedTest/java")
    sourceSets["androidTest"].java.srcDir("src/sharedTest/java")

    // Exported Room schemas double as fixtures for the instrumented migration test.
    sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    // Chrome Custom Tabs for the in-app "Join the beta" web opt-in.
    implementation(libs.androidx.browser)

    implementation(libs.kotlinx.serialization.json)

    // Jsoup (MIT) parses the authenticated Play testing page HTML to read the
    // user's beta membership and the open/full/closed status.
    implementation(libs.jsoup)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation(libs.androidx.room.testing)
}

// LocaleParityTest reads the original resource files directly.
tasks.withType<Test>().configureEach {
    inputs.dir(layout.projectDirectory.dir("src/main/res"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
