import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipInputStream

extension {
    name = "extensions/rambler-enhancements.rve"
}

val offlineNativeJavaDir = layout.buildDirectory.dir("generated/offlineNativeJava")
val offlineNativeAssetsDir = layout.buildDirectory.dir("generated/offlineNativeAssets")

android {
    namespace = "dev.abotmaker.ramblerenhancements"

    defaultConfig {
        minSdk = 26
    }

    sourceSets.named("main") {
        // Hosts rambler_ml/*.bin.gz for JVM/Robolectric tests and patches module resource bundling.
        resources.directories.clear()
        resources.directories.add("src/main/resources")
        java.directories.add(offlineNativeJavaDir.get().asFile.absolutePath)
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
        checkOnly += "NewApi"
    }
}

configurations.configureEach {
    if (!name.contains("Test", ignoreCase = true) && !name.contains("Lint", ignoreCase = true)) {
        exclude(group = "org.jetbrains.kotlin")
        exclude(group = "org.jetbrains", module = "annotations")
    }
}

dependencies {
    implementation("org.itadaki:bzip2:0.9.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun assertElf16KbAligned(file: File, bytes: ByteArray) {
    require(bytes.size >= 64 && bytes[0] == 0x7F.toByte() && bytes[1] == 'E'.code.toByte()
            && bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte() && bytes[4] == 2.toByte()) {
        "Invalid ELF64 binary: $file"
    }
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val phoff = buf.getLong(32).toInt()
    val phentsize = buf.getShort(54).toInt() and 0xFFFF
    val phnum = buf.getShort(56).toInt() and 0xFFFF
    var loadCount = 0
    for (i in 0 until phnum) {
        val off = phoff + i * phentsize
        val pType = buf.getInt(off)
        if (pType == 1) { // PT_LOAD
            loadCount++
            val pAlign = buf.getLong(off + 48)
            require(pAlign >= 16_384L && pAlign % 16_384L == 0L) {
                "${file.name} PT_LOAD[$i] p_align=$pAlign is not 16 KiB aligned"
            }
        }
    }
    require(loadCount > 0) { "${file.name} contains no PT_LOAD segments" }
}

fun gzipLevel9Deterministic(raw: ByteArray): ByteArray {
    val baos = ByteArrayOutputStream(raw.size / 2 + 64)
    // RFC 1952 GZIP header with zeroed MTIME for deterministic CI artifacts
    baos.write(byteArrayOf(0x1f.toByte(), 0x8b.toByte(), 0x08, 0x00, 0x00, 0x00, 0x00, 0x00, 0x02, 0x03))
    val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
    try {
        deflater.setInput(raw)
        deflater.finish()
        val buf = ByteArray(16_384)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) baos.write(buf, 0, n)
        }
    } finally {
        deflater.end()
    }
    val crc = CRC32().apply { update(raw) }.value
    val trailer = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(crc.toInt())
        .putInt(raw.size)
        .array()
    baos.write(trailer)
    return baos.toByteArray()
}

fun findNdkClang(sdkRoot: File?, localPropsFile: File?): File {
    val candidates = mutableListOf<File>()
    var localSdkDir: File? = null
    if (localPropsFile != null && localPropsFile.isFile) {
        val props = Properties()
        localPropsFile.inputStream().use { props.load(it) }
        props.getProperty("ndk.dir")?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
        props.getProperty("sdk.dir")?.takeIf { it.isNotBlank() }?.let { localSdkDir = File(it) }
    }
    listOf("ANDROID_NDK_HOME", "ANDROID_NDK_LATEST_HOME", "ANDROID_NDK_ROOT").forEach { env ->
        System.getenv(env)?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
    }
    listOfNotNull(
        sdkRoot,
        localSdkDir,
        System.getenv("ANDROID_HOME")?.let(::File),
        System.getenv("ANDROID_SDK_ROOT")?.let(::File),
        File("/usr/local/lib/android/sdk").takeIf { it.isDirectory },
    ).forEach { sdk ->
        File(sdk, "ndk").listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }
            ?.forEach { candidates += it }
        File(sdk, "ndk-bundle").takeIf { it.isDirectory }?.let { candidates += it }
    }
    for (ndk in candidates) {
        val prebuilt = File(ndk, "toolchains/llvm/prebuilt")
        val hosts = prebuilt.listFiles()?.filter { it.isDirectory }.orEmpty()
        for (host in hosts) {
            val clang = File(host, "bin/aarch64-linux-android26-clang")
            if (clang.isFile && clang.canExecute()) return clang
        }
    }
    throw GradleException("Android NDK aarch64-linux-android26-clang not found. Checked: ${candidates.distinct()}")
}

val sherpaAarVersion = "1.13.8"
val sherpaAarSha256 = "633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96"
val sherpaAarCacheFile = layout.buildDirectory.file("caches/sherpa-onnx-$sherpaAarVersion.aar")
val ortShimSource = layout.projectDirectory.file("src/main/cpp/rambler_ort_jni.c")
val ortIncludeDir = layout.projectDirectory.dir("src/main/cpp/include")

val prepareOfflineNativePayloads = tasks.register("prepareOfflineNativePayloads") {
    description = "Fetches verified sherpa-onnx 1.13.8 arm64 libs, compiles C11 ORT JNI shim (16KiB), and stages gzip assets."
    inputs.file(ortShimSource)
    inputs.dir(ortIncludeDir)
    inputs.property("sherpaVersion", sherpaAarVersion)
    inputs.property("sherpaSha256", sherpaAarSha256)
    outputs.dir(offlineNativeAssetsDir)
    outputs.dir(offlineNativeJavaDir)

    val sdkDirectoryProvider = androidComponents.sdkComponents.sdkDirectory
    val localPropertiesFile = rootProject.file("local.properties")

    doLast {
        val aarFile = sherpaAarCacheFile.get().asFile
        if (!aarFile.isFile || sha256Hex(aarFile.readBytes()) != sherpaAarSha256) {
            aarFile.parentFile.mkdirs()
            val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaAarVersion/sherpa-onnx-$sherpaAarVersion.aar"
            logger.lifecycle("Downloading pinned sherpa-onnx AAR: $url")
            val tmp = File(aarFile.parentFile, "${aarFile.name}.part")
            URI(url).toURL().openStream().use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            val actual = sha256Hex(tmp.readBytes())
            check(actual == sherpaAarSha256) {
                tmp.delete()
                "sherpa-onnx-$sherpaAarVersion.aar SHA-256 mismatch: $actual != $sherpaAarSha256"
            }
            tmp.renameTo(aarFile)
        }

        val extracted = mutableMapOf<String, ByteArray>()
        ZipInputStream(aarFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                when (entry.name) {
                    "jni/arm64-v8a/libonnxruntime.so" -> extracted["libonnxruntime.so"] = zis.readBytes()
                    "jni/arm64-v8a/libsherpa-onnx-jni.so" -> extracted["libsherpa-onnx-jni.so"] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        val ortBytes = extracted["libonnxruntime.so"]
            ?: throw GradleException("libonnxruntime.so missing in sherpa-onnx-$sherpaAarVersion.aar")
        val sherpaBytes = extracted["libsherpa-onnx-jni.so"]
            ?: throw GradleException("libsherpa-onnx-jni.so missing in sherpa-onnx-$sherpaAarVersion.aar")

        val shimOut = layout.buildDirectory.file("caches/librambler_shobdo_ort.so").get().asFile
        shimOut.parentFile.mkdirs()
        val resolvedSdk = runCatching { sdkDirectoryProvider.orNull?.asFile }.getOrNull()
        val clang = findNdkClang(resolvedSdk, localPropertiesFile)
        val cmd = listOf(
            clang.absolutePath,
            "-O2",
            "-std=c11",
            "-D_GNU_SOURCE",
            "-shared",
            "-fPIC",
            "-Wall",
            "-Wextra",
            "-Werror",
            "-Wno-unused-parameter",
            "-I", ortIncludeDir.asFile.absolutePath,
            ortShimSource.asFile.absolutePath,
            "-Wl,-z,max-page-size=16384",
            "-Wl,--gc-sections",
            "-Wl,-soname,librambler_shobdo_ort.so",
            "-llog",
            "-ldl",
            "-o", shimOut.absolutePath,
        )
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val clangOut = proc.inputStream.bufferedReader().readText()
        val exitCode = proc.waitFor()
        if (exitCode != 0) {
            throw GradleException("Clang compilation of rambler_ort_jni.c failed ($exitCode):\n$clangOut")
        }
        val shimBytes = shimOut.readBytes()

        val payloads = linkedMapOf(
            "libonnxruntime.so" to ortBytes,
            "libsherpa-onnx-jni.so" to sherpaBytes,
            "librambler_shobdo_ort.so" to shimBytes,
        )

        val assetAbiDir = offlineNativeAssetsDir.get().dir("rambler-offline-native/arm64-v8a").asFile
        assetAbiDir.mkdirs()
        val hashes = linkedMapOf<String, String>()
        for ((soName, rawBytes) in payloads) {
            val rawFile = File(assetAbiDir.parentFile, soName)
            assertElf16KbAligned(rawFile, rawBytes)
            hashes[soName] = sha256Hex(rawBytes)
            File(assetAbiDir, "$soName.gz").writeBytes(gzipLevel9Deterministic(rawBytes))
        }

        val manifestFile = offlineNativeJavaDir.get().file(
            "dev/abotmaker/ramblerenhancements/RamblerOfflineNativeManifest.java"
        ).asFile
        manifestFile.parentFile.mkdirs()
        manifestFile.writeText(
            """
            package dev.abotmaker.ramblerenhancements;

            /** Build-generated manifest of pinned SHA-256 digests and asset paths for offline voice libs. */
            public final class RamblerOfflineNativeManifest {
                public static final String ABI = "arm64-v8a";
                public static final String SHERPA_VERSION = "$sherpaAarVersion";

                public static final String ORT_LIB = "libonnxruntime.so";
                public static final String ORT_ASSET = "rambler-offline-native/arm64-v8a/libonnxruntime.so.gz";
                public static final String ORT_SHA256 = "${hashes["libonnxruntime.so"]}";

                public static final String SHERPA_LIB = "libsherpa-onnx-jni.so";
                public static final String SHERPA_ASSET = "rambler-offline-native/arm64-v8a/libsherpa-onnx-jni.so.gz";
                public static final String SHERPA_SHA256 = "${hashes["libsherpa-onnx-jni.so"]}";

                public static final String BRIDGE_LIB = "librambler_shobdo_ort.so";
                public static final String BRIDGE_ASSET = "rambler-offline-native/arm64-v8a/librambler_shobdo_ort.so.gz";
                public static final String BRIDGE_SHA256 = "${hashes["librambler_shobdo_ort.so"]}";

                private RamblerOfflineNativeManifest() {}
            }
            """.trimIndent() + "\n",
            StandardCharsets.UTF_8,
        )
    }
}

tasks.named("preBuild") {
    dependsOn(prepareOfflineNativePayloads)
}

tasks.configureEach {
    if ((name.startsWith("compile") && name.contains("JavaWithJavac"))
        || name.startsWith("javaPreCompile")
        || name.startsWith("lint")
        || name.startsWith("extract")
        || (name.startsWith("merge") && name.endsWith("Assets"))
        || (name.startsWith("process") && name.endsWith("UnitTestJavaRes"))
    ) {
        dependsOn(prepareOfflineNativePayloads)
    }
}

tasks.named("syncExtension") {
    dependsOn("lintDebug")
    doLast {
        val extensionDex = layout.buildDirectory.file(
            "morphe/extensions/rambler-enhancements.rve"
        ).get().asFile
        check(extensionDex.isFile) {
            "Morphe extension dex was not generated: $extensionDex"
        }
        val dexText = String(extensionDex.readBytes(), StandardCharsets.ISO_8859_1)
        listOf(
            "Ldev/abotmaker/ramblerenhancements/RamblerDynamicConfig;",
            "Ldev/abotmaker/ramblerenhancements/RamblerFlagRuntime;",
            "Ldev/abotmaker/ramblerenhancements/RamblerMuseStatsBridge;",
            "Ldev/abotmaker/ramblerenhancements/RamblerContactsRuntime;",
            "Ldev/abotmaker/ramblerenhancements/RamblerWaveformRuntime;",
            "Ldev/abotmaker/ramblerenhancements/RamblerWaveformEngine;",
            "Ldev/abotmaker/ramblerenhancements/RamblerEnhancementsActivity;",
            "Ldev/abotmaker/ramblerenhancements/RamblerPlaygroundSection;",
            "Ldev/abotmaker/ramblerenhancements/RamblerStripMacroResolver;",
            "Ldev/abotmaker/ramblerenhancements/RamblerStripManagerDialog;",
            "Ldev/abotmaker/ramblerenhancements/RamblerAtMentionStripRuntime;",
            "Ldev/abotmaker/ramblerenhancements/RamblerClipboardReorderRuntime;",
            "Ldev/abotmaker/ramblerenhancements/RamblerAutoUpdater;",
            "Ldev/abotmaker/ramblerenhancements/RamblerByokCleanupEngine;",
            "Ldev/abotmaker/ramblerenhancements/RamblerDirectAsrModelManager;",
            "Ldev/abotmaker/ramblerenhancements/RamblerDirectAsrEngine;",
            "Ldev/abotmaker/ramblerenhancements/RamblerDirectAsrController;",
            "Ldev/abotmaker/ramblerenhancements/RamblerDictationSounds;",
            "Ldev/abotmaker/ramblerenhancements/HexOfflineSettings;",
            "Ldev/abotmaker/ramblerenhancements/HexSpokenCleanup;",
            "Ldev/abotmaker/ramblerenhancements/HexSpokenText;",
            "Ldev/abotmaker/ramblerenhancements/HexVocabularyStore;",
            "Ldev/abotmaker/ramblerenhancements/HexLearnedFixesStore;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOfflineHeaderBarHost;",
            "Ldev/abotmaker/ramblerenhancements/HexInlineMenuView;",
            "Ldev/abotmaker/ramblerenhancements/HexOfflineStudioSection;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOfflineVoiceController;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOfflineVoiceSelectorRuntime;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOfflineNativeLoader;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOfflineNativeManifest;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOrtBridge;",
            "Ldev/abotmaker/ramblerenhancements/RamblerUnigramTokenizer;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOnnxNmtEngine;",
            "Ldev/abotmaker/ramblerenhancements/RamblerShobdoEarEngine;",
            "Ldev/abotmaker/ramblerenhancements/RamblerSherpaAsrEngine;",
            "Ldev/abotmaker/ramblerenhancements/RamblerSherpaOnnxBridge;",
            "Ldev/abotmaker/ramblerenhancements/RamblerTarBz2Extractor;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOfflineModelCatalog;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOfflineIpc;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOfflineInferenceService;",
            "Ldev/abotmaker/ramblerenhancements/RamblerOfflineVoiceBackendClient;",
            "Lcom/k2fsa/sherpa/onnx/OfflineRecognizer;",
            "Lcom/k2fsa/sherpa/onnx/Vad;",
            "Ldev/abotmaker/ramblerenhancements/RamblerVoiceTranslateSettings;",
            "Ldev/abotmaker/ramblerenhancements/RamblerVoiceTranslateEngine;",
            "Ldev/abotmaker/ramblerenhancements/RamblerVoiceTranslateRuntime;",
            "Ldev/abotmaker/ramblerenhancements/RamblerVoiceTranslateSheet;",
            "Ldev/abotmaker/ramblerenhancements/RamblerVoiceTranslateStripOverlay;",
            "Ldev/abotmaker/ramblerenhancements/RamblerBanglaAiSettings;",
            "Ldev/abotmaker/ramblerenhancements/RamblerWritingStyleStore;",
            "Ldev/abotmaker/ramblerenhancements/RamblerBanglaRewriteEngine;",
            "Ldev/abotmaker/ramblerenhancements/RamblerBanglaSmartReplyEngine;",
            "Ldev/abotmaker/ramblerenhancements/RamblerBanglaContextSuggester;",
            "Ldev/abotmaker/ramblerenhancements/RamblerBanglaAiSheet;",
            "Ldev/abotmaker/ramblerenhancements/RamblerBanglaAiSection;",
            "Ldev/abotmaker/ramblerenhancements/GboardTranslateRuntime;",
            "Ldev/abotmaker/ramblerenhancements/GboardFeaturesMenuAccessibilityRuntime;",
            "Lcom/akshaykadam/pixelboard/extension/ramblerlite/GboardRamblerLiteScriptRuntime;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerScriptFix;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerSegmentLock;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerSentenceLang;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerLoanSpell;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerLoanRepair;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerLoanRepairData;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerBanglaLexicon;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerBanglaLexiconData;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerBanglaLM;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerBanglaLMData;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerCodeSwitchModel;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerCodeSwitchData;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerPunctuation;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerPunctuationData;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerBanglaITN;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerSpokenCommands;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerPhoneticDecoder;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerEnglishG2P;",
        ).forEach { descriptor ->
            check(dexText.contains(descriptor)) {
                "Morphe extension dex is missing required type: $descriptor"
            }
        }
    }
}

// Robolectric's runtime SDK jars are downloaded by MavenArtifactFetcher outside
// Gradle's repositories. Use Google's Maven Central mirror to avoid repo1 429s.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    systemProperty(
        "robolectric.dependency.repo.url",
        providers.gradleProperty("robolectricDependencyRepoUrl")
            .orElse("https://maven-central.storage-download.googleapis.com/maven2")
            .get(),
    )
}
