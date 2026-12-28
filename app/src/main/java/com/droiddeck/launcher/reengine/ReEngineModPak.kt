package com.droiddeck.launcher.reengine
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
internal object ReEngineModPak {
 const val BASE="re_chunk_000.pak"
 private val patch=Regex("re_chunk_000\\.pak\\.patch_(\\d{3})\\.pak",RegexOption.IGNORE_CASE)
 fun patchName(slot:Int)="$BASE.patch_${slot.toString().padStart(3,'0')}.pak"
 fun slotOf(name:String):Int?=patch.matchEntire(name)?.groupValues?.get(1)?.toInt()
 fun write(out:File,files:List<Pair<String,File>>) {
  val head=ByteBuffer.allocate(16+48*files.size).order(ByteOrder.LITTLE_ENDIAN)
  head.put("KPKA".toByteArray()).put(4).put(0).putShort(0).putInt(files.size).putInt(0)
  RandomAccessFile(out,"rw").use { pak -> pak.setLength(0);pak.seek(head.capacity().toLong());val buf=ByteArray(1 shl 20)
   for((path,source) in files){val off=pak.filePointer;source.inputStream().use{input->while(true){val n=input.read(buf);if(n<0)break;pak.write(buf,0,n)}};val size=pak.filePointer-off
    head.putInt(hash(path.lowercase())).putInt(hash(path.uppercase())).putLong(off).putLong(size).putLong(size).putLong(0).putLong(0)}
   pak.seek(0);pak.write(head.array());pak.fd.sync()
  }
 }
 fun hash(path:String):Int {val data=path.toByteArray(Charsets.UTF_16LE);fun byte(i:Int)=data[i].toInt() and 255
  fun mix(k:Int)=Integer.rotateLeft(k*0xcc9e2d51.toInt(),15)*0x1b873593
  var h=-1;var i=0;while(i+4<=data.size){h=h xor mix(byte(i) or (byte(i+1) shl 8) or (byte(i+2) shl 16) or (byte(i+3) shl 24));h=Integer.rotateLeft(h,13)*5+0xe6546b64.toInt();i+=4}
  if(i<data.size)h=h xor mix(byte(i) or (byte(i+1) shl 8));h=h xor data.size;h=(h xor (h ushr 16))*0x85ebca6b.toInt();h=(h xor (h ushr 13))*0xc2b2ae35.toInt();return h xor (h ushr 16)}
}
