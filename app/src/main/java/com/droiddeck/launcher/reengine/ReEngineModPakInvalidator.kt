package com.droiddeck.launcher.reengine

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads and invalidates path entries in legacy RE Engine KPKA v4 archives.
 *
 * Callers must create and durably record an original-archive backup before
 * invoking [invalidate]. This class deliberately does not choose game PAKs,
 * manage backups, or claim that an installed mod has loaded in-game.
 */
internal object ReEngineModPakInvalidator {
    private const val HEADER_SIZE = 16L
    private const val ENTRY_SIZE = 48L
    private const val SUPPORTED_MAJOR_VERSION = 4

    data class Entry(
        val index: Int,
        val lowerHash: Int,
        val upperHash: Int,
        val dataOffset: Long,
        val storedSize: Long,
        val unpackedSize: Long,
        val attributes: Long,
        val checksum: Long,
    )

    data class ArchiveInfo(
        val majorVersion: Int,
        val minorVersion: Int,
        val entryCount: Int,
        val entries: List<Entry>,
    )

    fun inspect(archive: File, paths: Collection<String>): ArchiveInfo {
        require(archive.isFile && archive.canRead()) { "PAK archive is not readable: ${archive.name}" }
        val wanted = pathHashes(paths)
        RandomAccessFile(archive, "r").use { pak ->
            require(pak.length() >= HEADER_SIZE) { "PAK archive is shorter than its header" }
            val header = ByteArray(HEADER_SIZE.toInt())
            pak.readFully(header)
            val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            require(String(header, 0, 4, Charsets.US_ASCII) == "KPKA") { "Unsupported PAK signature" }
            val major = header[4].toInt() and 0xff
            val minor = header[5].toInt() and 0xff
            require(major == SUPPORTED_MAJOR_VERSION) {
                "Unsupported KPKA version $major.$minor; only version 4 is supported for safe invalidation"
            }
            val count = buffer.getInt(8)
            require(count >= 0 && count.toLong() <= (pak.length() - HEADER_SIZE) / ENTRY_SIZE) {
                "PAK entry table is truncated or has an invalid entry count"
            }
            val tableEnd = HEADER_SIZE + count.toLong() * ENTRY_SIZE
            val matches = ArrayList<Entry>()
            val record = ByteArray(ENTRY_SIZE.toInt())
            for (index in 0 until count) {
                val recordOffset = HEADER_SIZE + index.toLong() * ENTRY_SIZE
                pak.seek(recordOffset)
                pak.readFully(record)
                val item = ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN)
                val lower = item.getInt(0)
                val upper = item.getInt(4)
                val dataOffset = item.getLong(8)
                val storedSize = item.getLong(16)
                val unpackedSize = item.getLong(24)
                val attributes = item.getLong(32)
                val checksum = item.getLong(40)
                require(dataOffset >= tableEnd && storedSize >= 0L && unpackedSize >= 0L &&
                    dataOffset <= pak.length() && storedSize <= pak.length() - dataOffset) {
                    "PAK entry $index points outside the archive"
                }
                if (lower != 0 || upper != 0) {
                    if ((lower to upper) in wanted) {
                        matches += Entry(index, lower, upper, dataOffset, storedSize, unpackedSize, attributes, checksum)
                    }
                }
            }
            return ArchiveInfo(major, minor, count, matches)
        }
    }

    /**
     * Zeroes both path hashes for matching entries. The caller must have
     * backed up the complete archive first and persist the returned entries
     * in its transaction journal before considering installation complete.
     */
    fun invalidate(archive: File, paths: Collection<String>): List<Entry> {
        val matches = inspect(archive, paths).entries
        invalidateEntries(archive, matches)
        return matches
    }

    /** Invalidates a previously inspected set of entries and is safe to retry after a partial transaction. */
    fun invalidateEntries(archive: File, entries: Collection<Entry>) {
        require(archive.isFile && archive.canWrite()) { "PAK archive is not writable: ${archive.name}" }
        RandomAccessFile(archive, "rw").use { pak ->
            require(pak.length() >= HEADER_SIZE) { "PAK archive is shorter than its header" }
            val header = ByteArray(HEADER_SIZE.toInt())
            pak.seek(0)
            pak.readFully(header)
            require(String(header, 0, 4, Charsets.US_ASCII) == "KPKA" &&
                (header[4].toInt() and 0xff) == SUPPORTED_MAJOR_VERSION) {
                "PAK archive changed format; refusing to invalidate entries"
            }
            val count = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(8)
            require(count >= 0 && count.toLong() <= (pak.length() - HEADER_SIZE) / ENTRY_SIZE) {
                "PAK entry table is truncated"
            }
            for (entry in entries) {
                require(entry.index in 0 until count) { "PAK entry index is out of range" }
                val offset = HEADER_SIZE + entry.index.toLong() * ENTRY_SIZE
                pak.seek(offset)
                val current = ByteArray(ENTRY_SIZE.toInt())
                pak.readFully(current)
                val view = ByteBuffer.wrap(current).order(ByteOrder.LITTLE_ENDIAN)
                val lower = view.getInt(0)
                val upper = view.getInt(4)
                require(view.getLong(8) == entry.dataOffset &&
                    view.getLong(16) == entry.storedSize &&
                    view.getLong(24) == entry.unpackedSize &&
                    view.getLong(32) == entry.attributes &&
                    view.getLong(40) == entry.checksum) {
                    "PAK entry ${entry.index} metadata changed; refusing to invalidate it"
                }
                if (lower == 0 && upper == 0) continue
                require(lower == entry.lowerHash && upper == entry.upperHash) {
                    "PAK entry ${entry.index} changed during invalidation; refusing to overwrite it"
                }
                pak.seek(offset)
                pak.write(ByteArray(8))
            }
            pak.fd.sync()
        }
    }

    /** Restores only entries that are still invalidated; unexpected edits are preserved. */
    fun restore(archive: File, entries: Collection<Entry>) {
        require(archive.isFile && archive.canWrite()) { "PAK archive is not writable: ${archive.name}" }
        RandomAccessFile(archive, "rw").use { pak ->
            require(pak.length() >= HEADER_SIZE) { "PAK archive is shorter than its header" }
            val header = ByteArray(HEADER_SIZE.toInt())
            pak.seek(0)
            pak.readFully(header)
            require(String(header, 0, 4, Charsets.US_ASCII) == "KPKA" &&
                (header[4].toInt() and 0xff) == SUPPORTED_MAJOR_VERSION) {
                "PAK archive changed format; refusing to restore entries"
            }
            val count = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(8)
            require(count >= 0 && count.toLong() <= (pak.length() - HEADER_SIZE) / ENTRY_SIZE) {
                "PAK entry table is truncated"
            }
            for (entry in entries) {
                require(entry.index in 0 until count) { "Invalidated PAK entry index is out of range" }
                val offset = HEADER_SIZE + entry.index.toLong() * ENTRY_SIZE
                pak.seek(offset)
                val current = ByteArray(ENTRY_SIZE.toInt())
                pak.readFully(current)
                val view = ByteBuffer.wrap(current).order(ByteOrder.LITTLE_ENDIAN)
                val lower = view.getInt(0)
                val upper = view.getInt(4)
                require(view.getLong(8) == entry.dataOffset &&
                    view.getLong(16) == entry.storedSize &&
                    view.getLong(24) == entry.unpackedSize &&
                    view.getLong(32) == entry.attributes &&
                    view.getLong(40) == entry.checksum) {
                    "PAK entry ${entry.index} metadata changed after invalidation; refusing to restore it"
                }
                if (lower == entry.lowerHash && upper == entry.upperHash) continue
                require(lower == 0 && upper == 0) {
                    "PAK entry ${entry.index} changed after invalidation; refusing to overwrite it"
                }
                pak.seek(offset)
                val restored = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(entry.lowerHash).putInt(entry.upperHash).array()
                pak.write(restored)
            }
            pak.fd.sync()
        }
    }

    private fun pathHashes(paths: Collection<String>): Set<Pair<Int, Int>> =
        paths.map { raw ->
            val path = raw.replace('\\', '/').trimStart('/')
            require(path.isNotBlank() && !path.split('/').any { it.isBlank() || it == "." || it == ".." }) {
                "Invalid RE Engine resource path: $raw"
            }
            ReEngineModPak.hash(path.lowercase()) to ReEngineModPak.hash(path.uppercase())
        }.toSet()
}
