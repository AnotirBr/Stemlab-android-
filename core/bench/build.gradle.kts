plugins {
    alias(libs.plugins.kotlin.jvm)
    application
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

application {
    mainClass.set("com.anotir.stemlab.bench.BenchKt")
    applicationDefaultJvmArgs = listOf("-Xmx6g")
}

dependencies {
    implementation(project(":core:engine"))
    implementation(libs.onnxruntime.jvm)
}
