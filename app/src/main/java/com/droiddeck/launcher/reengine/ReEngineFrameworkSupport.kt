package com.droiddeck.launcher.reengine

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal object ReEngineFrameworkSupport {
    const val RELEASE_URL = "https://github.com/praydog/REFramework-nightly/releases/tag/nightly-01481-186a3435b7ce4ff4ac270aa9f9605436c7836786"
    const val PACKAGE_URL = "https://github.com/praydog/REFramework-nightly/releases/download/nightly-01481-186a3435b7ce4ff4ac270aa9f9605436c7836786/REFramework.zip"
    const val PACKAGE_SHA256 = "1749cc2d172c4a8eb596b15c9f8d45f591eb6a1ae0c4c5feb4a521b2a40aa312"
    private const val MAX_PROXY_BYTES = 128L * 1024 * 1024
    private const val MAX_LOG_TAIL = 256 * 1024
    private const val ROOT_LOG = "re2_framework_log.txt"
    private const val PREVIOUS_LOG = "re2_framework_log.prev.txt"

    enum class Evidence { NO_LOG, UNKNOWN, STARTED, INITIALIZED, ILLEGAL_INSTRUCTION, INIT_FAILURE, RUNTIME_EXCEPTION }

    data class Report(val proxyPresent: Boolean, val logs: List<File>, val evidence: Evidence, val commit: String?)

    fun prepareNonVrPackage(source: File, output: File, expectedSha256: String = PACKAGE_SHA256) {
        require(source.canonicalFile != output.canonicalFile && !output.exists()) { "Choose a new mod archive destination." }
        require(sha256(source).equals(expectedSha256, ignoreCase = true)) {
            "This ZIP does not match the selected ARM64EC-compatible release. Download REFramework.zip from the release page."
        }
        try {
            ZipFile(source).use { zip ->
                val entries = zip.entries().asSequence().filter { !it.isDirectory && it.name.equals("dinput8.dll", true) }.toList()
                val proxy = entries.singleOrNull() ?: error("The release must contain exactly one root dinput8.dll.")
                require(proxy.size in 1..MAX_PROXY_BYTES) { "Invalid REFramework DLL size." }
                ZipOutputStream(output.outputStream()).use { out ->
                    out.putNextEntry(ZipEntry("dinput8.dll"))
                    zip.getInputStream(proxy).use { input ->
                        val buffer = ByteArray(8192)
                        var copied = 0L
                        while (true) {
                            val size = input.read(buffer)
                            if (size < 0) break
                            copied += size
                            require(copied <= MAX_PROXY_BYTES) { "REFramework DLL exceeds the size limit." }
                            out.write(buffer, 0, size)
                        }
                        require(copied == proxy.size) { "Incomplete REFramework DLL." }
                    }
                    out.closeEntry()
                }
            }
        } catch (error: Exception) {
            output.delete()
            throw error
        }
    }

    internal fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun inside(root: File, file: File): Boolean =
        runCatching { file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()) }.getOrDefault(false)

    fun inspect(gameDir: File): Report {
        val rootFiles = gameDir.listFiles().orEmpty()
        val proxy = rootFiles.any { it.name.equals("dinput8.dll", true) && it.isFile && inside(gameDir, it) }
        val rootLogs = rootFiles.filter { it.name.equals(ROOT_LOG, true) || it.name.equals(PREVIOUS_LOG, true) }
        val framework = File(gameDir, "reframework")
        val folders = listOf(framework, File(framework, "logs")).filter { inside(gameDir, it) }
        val logs = (rootLogs + folders.flatMap { folder ->
            folder.listFiles().orEmpty().filter { it.extension.equals("log", true) ||
                (it.name.contains("log", true) && it.extension.equals("txt", true)) }
        }).filter { it.isFile && inside(gameDir, it) }.distinctBy { it.absolutePath }.sortedByDescending { it.lastModified() }
        val current = rootLogs.firstOrNull { it.name.equals(ROOT_LOG, true) && it in logs }
        val tail = current?.let { runCatching { readTail(gameDir, it) }.getOrNull() }
        val evidence = if (current == null) Evidence.NO_LOG else if (tail == null) Evidence.UNKNOWN else classify(tail)
        val commit = current?.let { runCatching {
            RandomAccessFile(it, "r").use { input ->
                val bytes = ByteArray(minOf(input.length(), 16384L).toInt())
                input.readFully(bytes)
                Regex("Commit hash:\\s*([0-9a-fA-F]{7,40})").find(bytes.toString(Charsets.UTF_8))?.groupValues?.get(1)
            }
        }.getOrNull() }
        return Report(proxy, logs, evidence, commit)
    }

    fun readTail(gameDir: File, file: File): String {
        require(file.isFile && inside(gameDir, file)) { "The selected log is outside the game folder or has been removed." }
        return RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            val count = minOf(length, MAX_LOG_TAIL.toLong()).toInt()
            input.seek(length - count)
            val data = ByteArray(count)
            input.readFully(data)
            data.toString(Charsets.UTF_8).lineSequence().let {
                if (length > count) it.drop(1) else it
            }.toList().takeLast(500).joinToString("\n")
        }
    }

    internal fun classify(text: String): Evidence = when {
        text.contains("c000001d", true) || text.contains("STATUS_ILLEGAL_INSTRUCTION", true) -> Evidence.ILLEGAL_INSTRUCTION
        text.contains("Initialization of mods failed", true) || text.contains("Timed out waiting for VM to initialize", true) -> Evidence.INIT_FAILURE
        Regex("(?i)exception occurred|status_access_violation|\\bc0000005\\b|\\bc0000409\\b").containsMatchIn(text) -> Evidence.RUNTIME_EXCEPTION
        text.contains("REFramework initialized", true) -> Evidence.INITIALIZED
        text.contains("REFramework entry", true) || text.contains("Initializing REFramework SDK", true) -> Evidence.STARTED
        else -> Evidence.UNKNOWN
    }
}
