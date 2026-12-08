import java.io.FileInputStream
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// 版本号只来自 gradle.properties（check_versions.py 会校验）；不保留回退默认值，
// 避免默认值与真实版本静默漂移。
val appVersionCode = providers.gradleProperty("izuki.versionCode").get().toInt()
val appVersionName = providers.gradleProperty("izuki.versionName").get()

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        FileInputStream(keystorePropertiesFile).use { load(it) }
    }
}

// 仅显式开启时才让 debug 复用正式证书；同时要求证书文件真实存在，
// 避免只有 keystore.properties 而 storeFile 失效时把 debug 构建直接卡死。
val debugSharedSignature =
    providers.gradleProperty("izuki.debugSharedSignature").orNull?.toBoolean() == true
// 本地临时出 release 包时才允许显式回退 debug 签名；默认直接失败，避免误分发。
val allowDebugReleaseSignature =
    providers.gradleProperty("izuki.allowDebugReleaseSignature").orNull?.toBoolean() == true
val releaseStoreFile = keystoreProperties.getProperty("storeFile")
    ?.takeIf { it.isNotBlank() }
    ?.let { file(it) }
val releaseSigningAvailable = keystorePropertiesFile.exists() && releaseStoreFile?.exists() == true

// 仓库 docs/ 是文档的唯一事实源：构建时只把 .md 复制进 assets/docs，供 MCP 资源与
// `docs` 工具读取；docs/images 等非文本资源不打包，避免 APK 多出几 MB。
val docsAssetsDir = layout.buildDirectory.dir("generated/docsAssets")
val copyDocsAssets = tasks.register<Copy>("copyDocsAssets") {
    from(rootProject.file("docs")) {
        include("**/*.md")
    }
    into(docsAssetsDir.map { it.dir("docs") })
}

android {
    namespace = "com.benton.izukijs"
    compileSdk {
        // Compose 1.13（BOM 2026.11.01）的 AAR 元数据要求 minCompileSdk 37.1，
        // 只写 release(37) 会在 checkDebugAarMetadata 阶段失败。
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "com.benton.izukijs"
        minSdk = 28
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 依赖 AAR（OpenCV / ONNX Runtime 等）自带 32 位 x86 库，若不过滤会被
        // universal 包一并打入，白白多出上百 MB；这里与 splits.abi 保持一致。
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("release") {
            if (releaseSigningAvailable) {
                storeFile = releaseStoreFile
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // 默认保持 AGP 的 debug 签名；只有 izuki.debugSharedSignature=true 且
            // 正式证书可用时才复用 release 签名，便于本地 debug/release 覆盖安装。
            if (debugSharedSignature && releaseSigningAvailable) {
                signingConfig = signingConfigs.getByName("release")
            } else if (debugSharedSignature) {
                logger.warn(
                    "[Izuki] izuki.debugSharedSignature=true 但正式签名不可用，" +
                        "debug 继续使用 debug 签名。",
                )
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = when {
                releaseSigningAvailable -> signingConfigs.getByName("release")
                // 只有显式开关才允许本地回退；否则 release 任务会在 taskGraph 校验时失败。
                allowDebugReleaseSignature -> {
                    logger.warn(
                        "[Izuki] 正式签名不可用，按 -Pizuki.allowDebugReleaseSignature=true " +
                            "使用 debug 签名，仅用于本地验证。",
                    )
                    signingConfigs.getByName("debug")
                }

                else -> null
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
    }
    lint {
        // 现有告警不阻断；一旦出现 error 级问题必须停下来修，而不是静默出包。
        abortOnError = true
        checkReleaseBuilds = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    // AGP 的 SourceSet API 不接受 Provider（无法判断目录是否只读生成物），
    // 这里传具体目录；产出任务依赖在 android 块之后显式挂上。
    sourceSets.getByName("main").assets.srcDir(docsAssetsDir.get().asFile)
}

// 缺少正式签名时不要让 release 静默产出 debug 签名包；只在真正打包 release 时失败，
// debug / 单元测试不受影响。
gradle.taskGraph.whenReady {
    val releasePackaging = allTasks.any {
        it.name == "assembleRelease" ||
            it.name == "bundleRelease" ||
            it.name.startsWith("packageRelease") ||
            it.name.startsWith("signRelease")
    }
    if (releasePackaging && !releaseSigningAvailable && !allowDebugReleaseSignature) {
        error(
            "正式签名不可用：请配置 keystore.properties（storeFile 必须存在），" +
                "或显式使用 -Pizuki.allowDebugReleaseSignature=true 仅做本地验证。",
        )
    }
}

// AGP 不会推导出自定义 assets 目录的产出任务，显式挂到资源合并与 preBuild 上。
tasks.matching {
    it.name == "preBuild" || (it.name.startsWith("merge") && it.name.endsWith("Assets"))
}.configureEach {
    dependsOn(copyDocsAssets)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.quickjs.android)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.libadb.android)
    implementation(libs.bouncycastle.bcpkix)
    implementation(libs.opencv)
    implementation(libs.onnxruntime.android)
    implementation(libs.mlkit.text.recognition.chinese)
    implementation(libs.mlkit.barcode.scanning)
    implementation(libs.material)
    implementation(libs.koin.android)
    // 远程控制需要 wss 长连接；OkHttp 负责 TLS、WebSocket 帧与心跳，避免手写安全敏感的协议栈。
    implementation(libs.okhttp)
    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
