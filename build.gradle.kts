import java.security.MessageDigest

buildscript {
    // Newer Kotlin than the one bundled with AGP: needed for the Compose libraries in use.
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.20") }
}
plugins {
    id("com.android.application") version "9.0.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20" apply false
}

// Binaries that are not on Maven: fetched once from their origin and verified on every build.
val sherpaVersion = "2.0.3"
val sherpaAar = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaVersion.aar").asFile
val wakeDir = layout.projectDirectory.dir("app/src/main/assets/wake").asFile
val sherpaReleases = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
val wakeReleases = "https://github.com/dscripka/openWakeWord/releases/download/v0.5.1"
val binaries = listOf(
    Triple(sherpaAar, "$sherpaReleases/v$sherpaVersion/${sherpaAar.name}", "4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50"),
    Triple(wakeDir.resolve("silero_vad.onnx"), "$sherpaReleases/asr-models/silero_vad.onnx", "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"),
    Triple(wakeDir.resolve("melspectrogram.tflite"), "$wakeReleases/melspectrogram.tflite", "96fa0adccb6e8cf95cb14465409a1a2898ee4a96a85bb9ed3c7eb0e68bf163e8"),
    Triple(wakeDir.resolve("embedding_model.tflite"), "$wakeReleases/embedding_model.tflite", "c0aea21eb84a4ce90a08c870da41b7a7173b45269e6a3207c71d67c40f3a59d8"),
    // Speech without a wake word, for learning on the device (FLEURS, CC-BY-4.0).
    Triple(wakeDir.resolve("negatives.bin"), "https://github.com/Elias02345/Hermes-Home/releases/download/data-1/negatives.bin", "a7a2d0ae85e18aa4dcc2f4ab935cd0eeca16afef37bf5412cd3c75b1dc16386f"),
    Triple(wakeDir.resolve("hey_hermes.tflite"), "https://github.com/NousResearch/hermes-agent/raw/v0.23.5/tools/wakewords/hey_hermes.tflite", "744fdd81fedc28ff1b9268baee20876cdf9bf1bc6f06bc2ed5c9cbebc1a44b1d"),
)
tasks.register("fetchSherpa") {
    val items = binaries
    outputs.files(items.map { it.first })
    doLast {
        for ((target, url, sha) in items) {
            if (!target.exists()) {
                target.parentFile.mkdirs()
                // Hosts answer "too many requests" now and then.
                for (attempt in 1..6) {
                    try { uri(url).toURL().openStream().use { i -> target.outputStream().use { i.copyTo(it) } }; break }
                    catch (e: java.io.IOException) { target.delete(); if (attempt == 6) throw e; Thread.sleep(15_000L * attempt) }
                }
            }
            val actual = MessageDigest.getInstance("SHA-256").digest(target.readBytes()).joinToString("") { "%02x".format(it) }
            if (actual != sha) { target.delete(); error("checksum mismatch: ${target.name} $actual") }
        }
    }
}
extra["sherpaAar"] = sherpaAar
