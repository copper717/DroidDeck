package com.droiddeck.launcher.reengine
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
internal object ReEngineModRepack {
 fun toZip(source:File,zip:File,maxBytes:Long=4L*1024*1024*1024) {
  val archive=Archive.readNew()
  try {
   Archive.readSupportFormatRar(archive);Archive.readSupportFormatRar5(archive);Archive.readSupportFormat7zip(archive)
   Archive.readOpenFileName(archive,source.absolutePath.toByteArray(),65536)
   ZipOutputStream(zip.outputStream()).use { out ->
    val buffer=ByteBuffer.allocateDirect(1 shl 18);val chunk=ByteArray(1 shl 18);var total=0L
    while(true){val entry=Archive.readNextHeader(archive);if(entry==0L)break
     if(ArchiveEntry.filetype(entry)!=ArchiveEntry.AE_IFREG)continue
     require(!ArchiveEntry.isEncrypted(entry)){"Password-protected archives are not supported"}
     val name=ArchiveEntry.pathnameUtf8(entry)?:ArchiveEntry.pathname(entry)?.toString(Charsets.UTF_8)?:throw IllegalArgumentException("Archive has an unreadable file name")
     out.putNextEntry(ZipEntry(name.replace('\\','/')))
     while(true){buffer.clear();Archive.readData(archive,buffer);buffer.flip();val n=buffer.remaining();if(n==0)break;total+=n;require(total<=maxBytes){"Mod archive expands beyond the safety limit"};buffer.get(chunk,0,n);out.write(chunk,0,n)}
     out.closeEntry()
    }
   }
  } finally {Archive.readFree(archive)}
 }
}
