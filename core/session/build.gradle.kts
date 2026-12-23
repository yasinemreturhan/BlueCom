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
    api(project(":core:transport"))
    api(project(":core:security"))
    api(project(":core:media"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
