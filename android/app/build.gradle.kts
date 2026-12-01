plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.chempair.agent"
    compileSdk = 34
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.chempair.agent"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.add("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                arguments += "-DCMAKE_BUILD_TYPE=Release"
                arguments += "-DBUILD_SHARED_LIBS=ON"
                arguments += "-DLLAMA_BUILD_COMMON=ON"
                arguments += "-DLLAMA_BUILD_TOOLS=ON"
                arguments += "-DLLAMA_OPENSSL=OFF"
                arguments += "-DGGML_NATIVE=OFF"
                arguments += "-DGGML_LLAMAFILE=ON"
                arguments += "-DLLAMA_CURL=OFF"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    androidResources {
        noCompress.add("gguf")
        noCompress.add("bin")
        noCompress.add("onnx")
        noCompress.add("db")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.6")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // CameraX for standalone offline handheld capture on Android 8.0+
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    // PP-DocLayoutV3 layout detection runtime for MiniCPM-OCR 1.0 (CPU XNNPACK safe on ARM64)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

    // JVM Unit & Real SQLite DB Integration Tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.xerial:sqlite-jdbc:3.46.1.3")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")

    // Android Instrumentation & E2E Tests
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}

fun runNativeCmd(vararg args: String) {
    val proc = ProcessBuilder(*args).inheritIO().start()
    val rc = proc.waitFor()
    if (rc != 0) error("Command failed (rc=$rc): ${args.joinToString(" ")}")
}

val sdkRootDir: String = System.getenv("ANDROID_HOME")
    ?: file("../local.properties").takeIf { it.exists() }?.readLines()
        ?.firstOrNull { it.startsWith("sdk.dir=") }?.substringAfter("=")
    ?: "${System.getProperty("user.home")}/Library/Android/sdk"

fun registerGgmlCpuVariantTask(variantTag: String, armArchFlag: String) {
    tasks.register("buildGgmlCpu_$variantTag") {
        group = "native"
        description = "Build libggml-cpu-$variantTag.so for $armArchFlag"

        val destSo = file("src/main/jniLibs/arm64-v8a/libggml-cpu-$variantTag.so")
        outputs.file(destSo)

        doLast {
            val cmakeBin = listOf("$sdkRootDir/cmake/4.1.2/bin/cmake", "$sdkRootDir/cmake/3.22.1/bin/cmake")
                .firstOrNull { File(it).exists() }
                ?: error("CMake not found under $sdkRootDir/cmake/")
            val toolchain = "$sdkRootDir/ndk/27.0.12077973/build/cmake/android.toolchain.cmake"
            val bd = File(project.layout.buildDirectory.asFile.get(), "$variantTag-cmake/arm64-v8a")
            bd.mkdirs()

            runNativeCmd(
                cmakeBin,
                "-DCMAKE_TOOLCHAIN_FILE=$toolchain",
                "-DANDROID_ABI=arm64-v8a",
                "-DANDROID_PLATFORM=android-24",
                "-DCMAKE_BUILD_TYPE=Release",
                "-DBUILD_SHARED_LIBS=ON",
                "-DLLAMA_BUILD_COMMON=ON",
                "-DLLAMA_OPENSSL=OFF",
                "-DLLAMA_CURL=OFF",
                "-DLLAMA_BUILD_TOOLS=ON",
                "-DGGML_NATIVE=OFF",
                "-DGGML_LLAMAFILE=ON",
                "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                "-DGGML_CPU_ARM_ARCH=$armArchFlag",
                "-S", file("src/main/cpp").absolutePath,
                "-B", bd.absolutePath,
            )

            runNativeCmd(
                cmakeBin,
                "--build", bd.absolutePath,
                "--target", "ggml-cpu",
                "-j", Runtime.getRuntime().availableProcessors().toString(),
            )

            val builtSo = fileTree(bd).matching { include("**/libggml-cpu.so") }.singleFile
            destSo.parentFile.mkdirs()
            builtSo.copyTo(destSo, overwrite = true)
            logger.lifecycle("Copied $variantTag ggml-cpu -> ${destSo.absolutePath} (${destSo.length() / 1024}K)")
        }
    }
}

registerGgmlCpuVariantTask("v82", "armv8.2-a+dotprod+fp16")
registerGgmlCpuVariantTask("v86", "armv8.6-a+dotprod+i8mm+fp16+bf16")

afterEvaluate {
    listOf("Debug", "Release").forEach { buildType ->
        tasks.findByName("merge${buildType}JniLibFolders")?.dependsOn("buildGgmlCpu_v82", "buildGgmlCpu_v86")
    }
}
