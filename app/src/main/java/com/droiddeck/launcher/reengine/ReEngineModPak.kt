package com.droiddeck.launcher.reengine

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Writes a plain RE Engine KPKA v4 patch archive.
 *
 * RE Engine resolves entries through the hash table; keep records sorted by
 * the combined upper/lower path hash, as in the game's own archives.
 */
internal object ReEngineModPak {
    const val BASE = "re_chunk_000.pak"
    private const val HEADER_SIZE = 16
    private const val ENTRY_SIZE = 48

    private val patch = Regex("re_chunk_000\\.pak\\.patch_(\\d{3})\\.pak", RegexOption.IGNORE_CASE)

    const val MAX_PATCH_SLOT = 999

    fun patchName(slot: Int): String {
        require(slot in 0..MAX_PATCH_SLOT) { "Invalid RE Engine patch slot: $slot" }
        return "$BASE.patch_${slot.toString().padStart(3, '0')}.pak"
    }
    fun slotOf(name: String): Int? = patch.matchEntire(name)?.groupValues?.get(1)?.toInt()

    fun write(out: File, files: List<Pair<String, File>>) {
        require(files.isNotEmpty()) { "Cannot create an empty RE Engine patch archive" }

        val sorted = files.map { (path, source) ->
            require(source.isFile) { "PAK source is not a regular file: $path" }
            val lower = hash(path.lowercase())
            val upper = hash(path.uppercase())
            val combined = ((upper.toLong() and 0xffffffffL) shl 32) or
                (lower.toLong() and 0xffffffffL)
            Triple(path, source, combined)
        }.sortedBy { it.third }

        require(sorted.zipWithNext().none { (a, b) -> a.third == b.third }) {
            "Two mod files resolve to the same RE Engine path hash"
        }

        val tableSize = HEADER_SIZE + ENTRY_SIZE * sorted.size
        val table = ByteBuffer.allocate(tableSize).order(ByteOrder.LITTLE_ENDIAN)
        table.put("KPKA".toByteArray(Charsets.US_ASCII))
            .put(4) // major version
            .put(0) // minor version
            .putShort(0) // feature flags
            .putInt(sorted.size)
            .putInt(0) // header fingerprint (zero for plain patch archives)

        RandomAccessFile(out, "rw").use { pak ->
            pak.setLength(0)
            pak.seek(tableSize.toLong())
            for ((path, source, _) in sorted) {
                val offset = pak.filePointer
                source.inputStream().use { input ->
                    val buffer = ByteArray(1 shl 20)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        pak.write(buffer, 0, count)
                    }
                }
                val size = pak.filePointer - offset
                table.putInt(hash(path.lowercase()))
                    .putInt(hash(path.uppercase()))
                    .putLong(offset)
                    .putLong(size) // stored size
                    .putLong(size) // uncompressed size
                    .putLong(0) // attributes: uncompressed, unencrypted
                    .putLong(0) // checksum
            }
            pak.seek(0)
            pak.write(table.array())
            pak.fd.sync()
        }
    }

    /** MurmurHash3 x86-32 over the UTF-16LE path, using RE Engine's 0xffffffff seed. */
    fun hash(path: String): Int {
        val data = path.toByteArray(Charsets.UTF_16LE)
        fun byte(index: Int) = data[index].toInt() and 0xff
        fun mix(value: Int) =
            Integer.rotateLeft(value * 0xcc9e2d51.toInt(), 15) * 0x1b873593

        var result = -1
        var index = 0
        while (index + 4 <= data.size) {
            val block = byte(index) or
                (byte(index + 1) shl 8) or
                (byte(index + 2) shl 16) or
                (byte(index + 3) shl 24)
            result = result xor mix(block)
            result = Integer.rotateLeft(result, 13) * 5 + 0xe6546b64.toInt()
            index += 4
        }
        if (index < data.size) {
            var tail = byte(index)
            if (index + 1 < data.size) tail = tail or (byte(index + 1) shl 8)
            result = result xor mix(tail)
        }
        result = result xor data.size
        result = result xor (result ushr 16)
        result *= 0x85ebca6b.toInt()
        result = result xor (result ushr 13)
        result *= 0xc2b2ae35.toInt()
        return result xor (result ushr 16)
    }
}
