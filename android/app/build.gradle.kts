import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.easysignal"
    compileSdk = 36
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "app.easysignal"
        minSdk = 26
        targetSdk = 36
        versionCode = 9
        versionName = "0.2.7"
    }

    // Firma della release: la chiave e le password stanno FUORI dal repository, in un file indicato da
    // keystore.properties (storeFile, storePassword, keyAlias, keyPassword) o dalla variabile EASYSIGNAL_KEYSTORE_PROPS.
    // Senza quel file la release si compila ma non è firmata.
    val keyProps = Properties().apply {
        val f = System.getenv("EASYSIGNAL_KEYSTORE_PROPS")?.let { file(it) } ?: rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        if (keyProps.containsKey("storeFile")) create("release") {
            storeFile = file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("rustJniLibs"))
}

// ---- nucleo Rust (easysignal-core via ffi-android) compilato per arm64 e incluso nell'APK
val rustRoot = rootProject.projectDir.parentFile
val buildRust by tasks.registering(Exec::class) {
    group = "rust"
    description = "Compila libeasysignal_ffi.so per arm64-v8a"
    val ndkBin = android.ndkDirectory.resolve("toolchains/llvm/prebuilt/windows-x86_64/bin")
    workingDir = rustRoot
    environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER", ndkBin.resolve("aarch64-linux-android26-clang.cmd").absolutePath)
    environment("AR_aarch64_linux_android", ndkBin.resolve("llvm-ar.exe").absolutePath)
    commandLine("cargo", "build", "--release", "--target", "aarch64-linux-android", "-p", "easysignal-ffi")
    inputs.dir(rustRoot.resolve("core/src")); inputs.dir(rustRoot.resolve("ffi-android/src"))
    inputs.files(rustRoot.resolve("Cargo.toml"), rustRoot.resolve("core/Cargo.toml"), rustRoot.resolve("ffi-android/Cargo.toml"))
    outputs.file(rustRoot.resolve("target/aarch64-linux-android/release/libeasysignal_ffi.so"))
}
val copyRustLib by tasks.registering(Copy::class) {
    dependsOn(buildRust)
    from(rustRoot.resolve("target/aarch64-linux-android/release/libeasysignal_ffi.so"))
    into(layout.buildDirectory.dir("rustJniLibs/arm64-v8a"))
}
tasks.named("preBuild") { dependsOn(copyRustLib) }

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.08.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("com.google.ar:core:1.50.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
