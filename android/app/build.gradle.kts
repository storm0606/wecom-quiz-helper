import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

// v2.8：发布签名口令从 android/local.properties（已 gitignore）或环境变量读取，不再明文写入版本库
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingSecret(key: String, env: String): String =
    (localProps.getProperty(key) ?: System.getenv(env) ?: "").ifEmpty {
        throw GradleException("缺少发布签名配置 $key：请在 android/local.properties 或环境变量 $env 中配置")
    }

android {
    namespace = "com.qweexam.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.qweexam.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 20
        versionName = "2.9"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // 项目内本地 debug keystore（避免依赖 ~/.android，沙箱/CI 环境也可构建）
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // v1.0 发布签名（密钥库务必妥善备份！口令已移至 android/local.properties / 环境变量）
        create("release") {
            storeFile = file("release.keystore")
            storePassword = signingSecret("release.storePassword", "QWE_RELEASE_STORE_PASSWORD")
            keyAlias = signingSecret("release.keyAlias", "QWE_RELEASE_KEY_ALIAS")
            keyPassword = signingSecret("release.keyPassword", "QWE_RELEASE_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true          // R8 混淆（v1.8 代码保护）
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.recyclerview)
    implementation(libs.kotlinx.coroutines.android)

    // Room（题库存储）
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // 单元测试（JVM，可直接用真实题库文件验证解析器）
    testImplementation(libs.junit)

    // 真机集成测试（instrumented）
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
}
