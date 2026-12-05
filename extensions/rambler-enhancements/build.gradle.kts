import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream

extension {
    name = "extensions/rambler-enhancements.rve"
}

val neuralPayloadSourceDir = layout.projectDirectory.dir("native-payload/arm64-v8a")
val generatedNeuralPayloadDir = layout.buildDirectory.dir(
    "generated/source/neuralPayload/java"
)

android {
    namespace = "dev.abotmaker.ramblerenhancements"

    defaultConfig {
        minSdk = 26
    }

    sourceSets.named("main") {
        java.directories.add(generatedNeuralPayloadDir.get().asFile.absolutePath)
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
        checkOnly += "NewApi"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

val generateNeuralNativePayload = tasks.register("generateNeuralNativePayload") {
    val payloadFile = neuralPayloadSourceDir.file("librambler_neural_jni.so")
    val metaOutputFile = generatedNeuralPayloadDir.map { directory ->
        directory.file(
            "com/akshaykadam/pixelboard/extension/rambler/RamblerNeuralPayloadMeta.java"
        )
    }
    val payloadOutputFile = generatedNeuralPayloadDir.map { directory ->
        directory.file(
            "com/akshaykadam/pixelboard/extension/rambler/RamblerNeuralNativePayload.java"
        )
    }

    inputs.file(payloadFile).optional()
    inputs.property("payloadPresent", provider { payloadFile.asFile.isFile })
    outputs.dir(generatedNeuralPayloadDir)

    doLast {
        val sourceFile = payloadFile.asFile
        val metaOutput = metaOutputFile.get().asFile
        val payloadOutput = payloadOutputFile.get().asFile
        metaOutput.parentFile.mkdirs()
        payloadOutput.parentFile.mkdirs()
        payloadOutput.parentFile.listFiles()?.filter {
            it.name.startsWith("RamblerNeuralNativePayloadPart") && it.name.endsWith(".java")
        }?.forEach { it.delete() }

        if (!sourceFile.isFile) {
            metaOutput.writeText(
                """
                package com.akshaykadam.pixelboard.extension.rambler;

                public final class RamblerNeuralPayloadMeta {
                    private static final String ABI = "arm64-v8a";
                    private static final String LIBRARY_NAME = "librambler_neural_jni.so";
                    private static final String SHA256 = "";

                    private RamblerNeuralPayloadMeta() {
                    }

                    public static boolean isAvailable() {
                        return false;
                    }

                    public static String abi() {
                        return ABI;
                    }

                    public static String libraryName() {
                        return LIBRARY_NAME;
                    }

                    public static String sha256() {
                        return SHA256;
                    }

                    public static int byteLength() {
                        return 0;
                    }

                    public static int chunkCount() {
                        return 0;
                    }
                }
                """.trimIndent() + "\n"
            )
            payloadOutput.writeText(
                """
                package com.akshaykadam.pixelboard.extension.rambler;

                public final class RamblerNeuralNativePayload {
                    private static final String ABI = "arm64-v8a";
                    private static final String LIBRARY_NAME = "librambler_neural_jni.so";
                    private static final String SHA256 = "";
                    private static final String[] BASE64_CHUNKS = new String[0];

                    private RamblerNeuralNativePayload() {
                    }

                    public static boolean isAvailable() {
                        return false;
                    }

                    public static boolean isGzipped() {
                        return false;
                    }

                    public static String abi() {
                        return ABI;
                    }

                    public static String libraryName() {
                        return LIBRARY_NAME;
                    }

                    public static String sha256() {
                        return SHA256;
                    }

                    public static int byteLength() {
                        return 0;
                    }

                    public static int chunkCount() {
                        return 0;
                    }

                    public static String[] base64Chunks() {
                        return BASE64_CHUNKS.clone();
                    }

                    public static String base64() {
                        return "";
                    }
                }
                """.trimIndent() + "\n"
            )
            return@doLast
        }

        val bytes = sourceFile.readBytes()
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { value -> "%02x".format(value) }
        val gzOut = ByteArrayOutputStream()
        object : GZIPOutputStream(gzOut) {
            init {
                def.setLevel(Deflater.BEST_COMPRESSION)
            }
        }.use { gzip ->
            gzip.write(bytes)
        }
        val gzBytes = gzOut.toByteArray()
        // Zero GZIP header MTIME (bytes 4..7) & OS (byte 9) for byte-reproducible builds.
        if (gzBytes.size >= 10) {
            gzBytes[4] = 0
            gzBytes[5] = 0
            gzBytes[6] = 0
            gzBytes[7] = 0
            gzBytes[9] = 3
        }
        val base64 = Base64.getEncoder().encodeToString(gzBytes)
        // Multiple of 4 so each chunk decodes independently without large heap concatenation.
        val chunkSize = 16384
        val chunks = buildList {
            var index = 0
            while (index < base64.length) {
                add(base64.substring(index, minOf(index + chunkSize, base64.length)))
                index += chunkSize
            }
        }
        // Shard into <=64 chunks (~1.05 MB) per Java file so Android Lint never hits its 2.5 MB PSI cap.
        val chunksPerShard = 64
        val shardCount = (chunks.size + chunksPerShard - 1) / chunksPerShard
        for (shardIdx in 0 until shardCount) {
            val from = shardIdx * chunksPerShard
            val to = minOf(from + chunksPerShard, chunks.size)
            val shardRendered = chunks.subList(from, to).joinToString(",\n") { chunk ->
                "                        \"$chunk\""
            }
            val shardFile = payloadOutput.parentFile.resolve("RamblerNeuralNativePayloadPart$shardIdx.java")
            shardFile.writeText(
                """
                    package com.akshaykadam.pixelboard.extension.rambler;

                    final class RamblerNeuralNativePayloadPart$shardIdx {
                        static final String[] CHUNKS = new String[] {
$shardRendered
                        };

                        private RamblerNeuralNativePayloadPart$shardIdx() {
                        }
                    }
                """.trimIndent() + "\n"
            )
        }
        val shardRefs = (0 until shardCount).joinToString(",\n") { shardIdx ->
            "                            RamblerNeuralNativePayloadPart$shardIdx.CHUNKS"
        }
        metaOutput.writeText(
            """
                package com.akshaykadam.pixelboard.extension.rambler;

                public final class RamblerNeuralPayloadMeta {
                    private static final String ABI = "arm64-v8a";
                    private static final String LIBRARY_NAME = "librambler_neural_jni.so";
                    private static final String SHA256 = "$sha256";
                    private static final int BYTE_LENGTH = ${bytes.size};
                    private static final int CHUNK_COUNT = ${chunks.size};

                    private RamblerNeuralPayloadMeta() {
                    }

                    public static boolean isAvailable() {
                        return true;
                    }

                    public static String abi() {
                        return ABI;
                    }

                    public static String libraryName() {
                        return LIBRARY_NAME;
                    }

                    public static String sha256() {
                        return SHA256;
                    }

                    public static int byteLength() {
                        return BYTE_LENGTH;
                    }

                    public static int chunkCount() {
                        return CHUNK_COUNT;
                    }
                }
            """.trimIndent() + "\n"
        )
        payloadOutput.writeText(
            """
                package com.akshaykadam.pixelboard.extension.rambler;

                public final class RamblerNeuralNativePayload {
                    private static final String ABI = "arm64-v8a";
                    private static final String LIBRARY_NAME = "librambler_neural_jni.so";
                    private static final String SHA256 = "$sha256";
                    private static final int BYTE_LENGTH = ${bytes.size};
                    private static final int CHUNK_COUNT = ${chunks.size};

                    private RamblerNeuralNativePayload() {
                    }

                    public static boolean isAvailable() {
                        return true;
                    }

                    public static boolean isGzipped() {
                        return true;
                    }

                    public static String abi() {
                        return ABI;
                    }

                    public static String libraryName() {
                        return LIBRARY_NAME;
                    }

                    public static String sha256() {
                        return SHA256;
                    }

                    public static int byteLength() {
                        return BYTE_LENGTH;
                    }

                    public static int chunkCount() {
                        return CHUNK_COUNT;
                    }

                    public static String[] base64Chunks() {
                        String[][] parts = new String[][] {
$shardRefs
                        };
                        String[] all = new String[CHUNK_COUNT];
                        int pos = 0;
                        for (String[] part : parts) {
                            System.arraycopy(part, 0, all, pos, part.length);
                            pos += part.length;
                        }
                        return all;
                    }

                    public static String base64() {
                        StringBuilder builder = new StringBuilder(${base64.length});
                        for (String chunk : base64Chunks()) {
                            builder.append(chunk);
                        }
                        return builder.toString();
                    }
                }
            """.trimIndent() + "\n"
        )
    }
}

tasks.named("preBuild") {
    dependsOn(generateNeuralNativePayload)
}

tasks.matching {
    it.name.startsWith("compile") || it.name.contains("Lint") || it.name.startsWith("lint")
}.configureEach {
    dependsOn(generateNeuralNativePayload)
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
            "Ldev/abotmaker/ramblerenhancements/RamblerEnhancementsActivity;",
            "Lcom/akshaykadam/pixelboard/extension/ramblerlite/GboardRamblerLiteScriptRuntime;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerScriptFix;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerSegmentLock;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerSentenceLang;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerLoanSpell;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerBanglaLM;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerBanglaLMData;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerPhoneticDecoder;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/GboardRamblerEnglishG2P;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/RamblerNeuralPayloadMeta;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/RamblerNeuralNativePayload;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/RamblerNeuralLibraryLoader;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/RamblerNeuralModelManager;",
            "Lcom/akshaykadam/pixelboard/extension/rambler/RamblerNeuralBanglaEngine;",
        ).forEach { descriptor ->
            check(dexText.contains(descriptor)) {
                "Morphe extension dex is missing required type: $descriptor"
            }
        }
    }
}
