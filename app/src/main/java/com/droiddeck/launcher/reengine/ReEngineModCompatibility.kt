package com.droiddeck.launcher.reengine

/**
 * Conservative compatibility hints for imported archives.
 *
 * Archive contents alone cannot prove that a mod works on Android. This analyzer
 * only flags common Windows-only payloads and otherwise reports "needs review".
 * It never labels a mod as confirmed compatible.
 */
internal object ReEngineModCompatibility {
    enum class Status { BLOCKED, REVIEW }

    data class Result(
        val status: Status,
        val reason: String,
        val flaggedFiles: List<String>,
    )

    private val windowsOnlyExtensions = setOf(
        ".exe", ".dll", ".bat", ".cmd", ".ps1", ".msi", ".asi"
    )

    fun isFrameworkPlugin(path: String): Boolean =
        path.startsWith("reframework/plugins/", true) && path.endsWith(".dll", true)

    fun analyze(files: List<String>): Result {
        val flagged = files.filter { path ->
            val name = path.substringAfterLast('/').lowercase()
            if (name in setOf("dinput8.dll", "openvr_api.dll", "openxr_loader.dll")) return@filter false
            if (isFrameworkPlugin(path)) return@filter false
            windowsOnlyExtensions.any { name.endsWith(it) }
        }.distinct()

        return if (flagged.isNotEmpty()) {
            Result(
                status = Status.BLOCKED,
                reason = "Contains Windows executable or native plugin files. These cannot run directly on Android; the mod may require a Windows-only loader or patcher.",
                flaggedFiles = flagged,
            )
        } else {
            Result(
                status = Status.REVIEW,
                reason = if (files.any(::isFrameworkPlugin))
                    "REFramework plugin for Proton detected. Only install trusted plugins; architecture, game version and REFramework compatibility are unverified."
                else "No common Windows executable was detected. This is not proof of Android compatibility; check the mod's instructions and required files.",
                flaggedFiles = emptyList(),
            )
        }
    }
}
