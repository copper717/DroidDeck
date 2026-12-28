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
