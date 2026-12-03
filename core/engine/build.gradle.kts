plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":core:dsp"))
    // Same ai.onnxruntime API as onnxruntime-android; the app supplies the Android build at runtime,
    // the benchmark supplies the desktop build.
    compileOnly(libs.onnxruntime.jvm)
}
