plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    // JVM tests only; on-device Android instrumentation is a separate measurement.
    id("org.jetbrains.kotlinx.kover") version "0.9.11"
}

val sourceRevision = providers.environmentVariable("GITHUB_SHA").orElse("local").get()
val releaseVersionName = providers.environmentVariable("OYP_VERSION_NAME").orElse("0.1.1-dev").get()
val releaseVersionCode = providers.environmentVariable("OYP_VERSION_CODE").orElse("2").get().toInt()
val supportedAndroidTargets = mapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "x86_64" to "x86_64-linux-android",
)
// Builds the "ownerCheck" variant: a second app with its own id, for looking at error states on a
// phone that holds a real Library. Without this property the variant does not exist.
val ownerCheckRequested = providers.gradleProperty("oypOwnerCheck").isPresent
// scripts/owner_check.py builds its libraries, which have test-only sources, in its own cargo
// directory. They are staged apart too, so an ordinary build's libraries are never replaced.
val ownerCheckRustDir =
    if (ownerCheckRequested) providers.gradleProperty("oypOwnerCheckRustDir").orNull else null
val rustTargetDir = ownerCheckRustDir ?: "target"
val generatedJniLibsDir = layout.buildDirectory.dir(
    if (ownerCheckRustDir == null) "generated/rustJniLibs" else "generated/ownerCheckRustJniLibs",
).get().asFile
val generatedUniffiKotlinDir = layout.buildDirectory.dir("generated/uniffiKotlin").get().asFile
val verificationUniffiKotlinDir = layout.buildDirectory.dir("generated/uniffiKotlinVerification").get().asFile

val prepareRustJniLibs by tasks.registering(Copy::class) {
    supportedAndroidTargets.forEach { (abi, target) ->
        from(rootProject.layout.projectDirectory.file("$rustTargetDir/$target/debug/liboffline_yt_core.so")) {
            into(abi)
        }
    }
    into(generatedJniLibsDir)
    doFirst {
        supportedAndroidTargets.values.forEach { target ->
            val library = rootProject.file("$rustTargetDir/$target/debug/liboffline_yt_core.so")
            check(library.isFile) {
                "Missing Rust Android native library $library; build offline-yt-core for $target first"
            }
        }
    }
}

// The core's `fixture-sources` cargo feature is for instrumentation only. A release must not
// package a library built with it; the adapter's id is in any library that has it.
val verifyReleaseRustLibrariesHaveNoFixtureSources by tasks.registering {
    dependsOn(prepareRustJniLibs)
    val libraries = generatedJniLibsDir
    doLast {
        val marker = "oyp-fixture-dubbed-source"
        libraries.walkTopDown().filter { it.name == "liboffline_yt_core.so" }.forEach { library ->
            check(!library.readBytes().toString(Charsets.ISO_8859_1).contains(marker)) {
                "$library was built with the fixture-sources feature; rebuild it without that feature"
            }
        }
    }
}

val generateUniffiKotlinBindings by tasks.registering(Exec::class) {
    workingDir = rootProject.projectDir
    outputs.dir(generatedUniffiKotlinDir)
    inputs.files(
        rootProject.fileTree("core/src") { include("**/*.rs") },
        rootProject.file("core/Cargo.toml"),
        rootProject.file("core/uniffi.toml"),
        rootProject.file("Cargo.lock"),
    )
    commandLine(
        "bash",
        "-lc",
        "cargo build -p offline-yt-core && rm -rf '${generatedUniffiKotlinDir.absolutePath}' && cargo run -p uniffi-bindgen -- generate target/debug/liboffline_yt_core.so --language kotlin --out-dir '${generatedUniffiKotlinDir.absolutePath}'",
    )
}

val verifyReproducibleUniffiKotlinBindings by tasks.registering(Exec::class) {
    dependsOn(generateUniffiKotlinBindings)
    workingDir = rootProject.projectDir
    inputs.dir(generatedUniffiKotlinDir)
    outputs.dir(verificationUniffiKotlinDir)
    commandLine(
        "bash",
        "-lc",
        "rm -rf '${verificationUniffiKotlinDir.absolutePath}' && cargo run -p uniffi-bindgen -- generate target/debug/liboffline_yt_core.so --language kotlin --out-dir '${verificationUniffiKotlinDir.absolutePath}' && diff -ru '${generatedUniffiKotlinDir.absolutePath}' '${verificationUniffiKotlinDir.absolutePath}'",
    )
}

val verifyUniffiKotlinBindings by tasks.registering {
    dependsOn(verifyReproducibleUniffiKotlinBindings)
    doLast {
        val generatedFiles = generatedUniffiKotlinDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()
        check(generatedFiles.isNotEmpty()) {
            "UniFFI generated no Kotlin files under $generatedUniffiKotlinDir"
        }
        check(generatedFiles.any { file -> file.readText().contains("package com.ekkus.offlineytplayer.core") }) {
            "Generated UniFFI Kotlin files do not use the expected Android package"
        }
    }
}

android {
    namespace = "com.ekkus.offlineytplayer"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ekkus.offlineytplayer"
        minSdk = 26
        targetSdk = 36
        versionCode = releaseVersionCode
        versionName = releaseVersionName
        buildConfigField("String", "SOURCE_REVISION", "\"$sourceRevision\"")
        ndk {
            abiFilters += supportedAndroidTargets.keys
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Only the dedicated API 29 instrumentation coverage job enables bytecode
    // coverage. Keep regular smoke APKs and release builds uninstrumented.
    buildTypes {
        getByName("debug") {
            enableAndroidTestCoverage =
                providers.gradleProperty("oypAndroidTestCoverage").orNull == "true"
        }
        // Android keeps each application id's data apart, so nothing this app does, and nothing
        // scripts/owner_check.py does to it, can reach the real app's Library.
        create("ownerCheck") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".ownercheck"
        }
    }

    sourceSets.getByName("main").jniLibs.srcDir(generatedJniLibsDir)
    // AGP 9 built-in Kotlin ignores .kt directories registered as Java sources.
    sourceSets.getByName("main").kotlin.directories += generatedUniffiKotlinDir.absolutePath

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        lintConfig = file("lint.xml")
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("ownerCheck")) { it.enable = ownerCheckRequested }
}

val jniLibMergeTasks = setOf("mergeDebugJniLibFolders", "mergeReleaseJniLibFolders", "mergeOwnerCheckJniLibFolders")
tasks.matching { it.name in jniLibMergeTasks }.configureEach {
    dependsOn(prepareRustJniLibs)
}

tasks.matching { it.name == "mergeReleaseJniLibFolders" }.configureEach {
    dependsOn(verifyReleaseRustLibrariesHaveNoFixtureSources)
}

// Debug and release carry the real application id and must never get the test copy's libraries.
if (ownerCheckRustDir != null) {
    tasks.matching { it.name in setOf("mergeDebugJniLibFolders", "mergeReleaseJniLibFolders") }.configureEach {
        doFirst { error("oypOwnerCheckRustDir is only for :app:assembleOwnerCheck") }
    }
}

tasks.matching { it.name.matches(Regex("compile.*Kotlin")) }.configureEach {
    dependsOn(generateUniffiKotlinBindings)
}

dependencies {
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)
    // UniFFI's generated Kotlin bindings use JNA. The plain JAR omits Android's
    // libjnidispatch.so; the AAR packages it for each supported APK ABI.
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.compose.ui.test.junit4)
    // Compose's test artifacts pull in Espresso 3.5.0, which looks up the hidden
    // InputManager.getInstance() by reflection. Android 17 removed it, so every UI
    // test failed there; 3.7.0 asks the Context for the InputManager instead.
    androidTestImplementation(libs.androidx.test.espresso.core)
}

kover {
    reports {
        filters {
            excludes {
                // Generated UniFFI/JNA Kotlin code is not hand-maintained app logic.
                classes(
                    "com.ekkus.offlineytplayer.core.*",
                    "*.BuildConfig",
                    "*.R",
                    "*.R$*",
                )
            }
        }
    }
}
