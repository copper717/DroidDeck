package com.droiddeck.launcher.reengine
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
/** Regression coverage for generated patch archives and transactional removal. */
class ReEngineModPakTest {
 private fun zip(vararg names:String):File {val file=File.createTempFile("mod",".zip");ZipOutputStream(file.outputStream()).use{out->names.forEach{out.putNextEntry(ZipEntry(it));out.write("data".toByteArray());out.closeEntry()}};return file}
 @Test fun generatedPakUsesSortedHashTableAndValidV4Header(){
  val output=File.createTempFile("generated",".pak")
  val z=File.createTempFile("z-file",".bin").apply{writeText("z")}
  val a=File.createTempFile("a-file",".bin").apply{writeText("a")}
  try{
   ReEngineModPak.write(output,listOf("natives/x64/z.tex" to z,"natives/x64/a.tex" to a))
   val bytes=output.readBytes()
   val table=java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
   assertEquals("KPKA",String(bytes,0,4,Charsets.US_ASCII))
   assertEquals(4,bytes[4].toInt())
   assertEquals(0,bytes[5].toInt())
   assertEquals(2,table.getInt(8))
   val first=((table.getInt(20).toLong() and 0xffffffffL) shl 32) or (table.getInt(16).toLong() and 0xffffffffL)
   val second=((table.getInt(68).toLong() and 0xffffffffL) shl 32) or (table.getInt(64).toLong() and 0xffffffffL)
   assertTrue(first < second)
   assertEquals(112L,table.getLong(24))
   assertTrue(table.getLong(72) > table.getLong(24))
  }finally{output.delete();z.delete();a.delete()}
 }
 @Test fun hashMatchesMurmur3(){assertEquals(0xb5032b8c.toInt(),ReEngineModPak.hash("natives/x64/a.tex"))}
 @Test fun installsPatchesAndFrameworkThenRemovesThemInReverseOrder(){
  val game=Files.createTempDirectory("game").toFile();val first=zip("Mod/natives/x64/a.tex","Mod/extra.pak");val second=zip("dinput8.dll","openvr_api.dll","reframework/autorun/a.lua","natives/x64/b.tex")
  try{File(game,ReEngineModPak.BASE).writeText("base");ReEngineModInstallEngine.install(first,game,"first");ReEngineModInstallEngine.install(second,game,"second")
   assertTrue(File(game,ReEngineModPak.patchName(3)).isFile);assertTrue(File(game,"reframework/autorun/a.lua").isFile);assertFalse(File(game,"openvr_api.dll").exists())
   assertTrue(runCatching{ReEngineModInstallEngine.uninstall(game,"first")}.isFailure);ReEngineModInstallEngine.uninstall(game,"second");ReEngineModInstallEngine.uninstall(game,"first")
   assertFalse(File(game,ReEngineModPak.patchName(1)).exists());assertFalse(File(game,"dinput8.dll").exists());assertEquals("base",File(game,ReEngineModPak.BASE).readText())
  }finally{first.delete();second.delete();game.deleteRecursively()}
 }
}
