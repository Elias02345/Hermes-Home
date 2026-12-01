plugins { id("com.android.application") }

tasks.named("preBuild") { dependsOn(":fetchSherpa") }

android {
    namespace = "dev.hermeshome.bench"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.hermeshome.bench"
        minSdk = 31
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(files(rootProject.extra["sherpaAar"] as File))
    implementation("com.google.ai.edge.litert:litert:1.4.1")
}
