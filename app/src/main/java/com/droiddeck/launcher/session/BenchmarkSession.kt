package com.droiddeck.launcher.session

import java.io.File

object BenchmarkSession {
    const val PROGRAM = "/usr/local/bin/droiddeck-benchmark"
    const val ASSET = "usr/local/lib/droiddeck-benchmark/fixed_work.exe"
    fun available(): Boolean = com.droiddeck.launcher.core.AddonPack.BENCHMARK.available

    const val LABEL = "droiddeck-benchmark"

    fun running(mode: String, program: String?): Boolean =
        mode == SessionService.MODE_RUN && program == PROGRAM

    fun isFolder(folder: File): Boolean = folder.name.endsWith("-$LABEL")
}
