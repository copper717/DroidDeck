package com.droiddeck.launcher.reengine
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
/** Regression coverage for generated patch archives and transactional removal. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ReEngineModPakTest {
 private fun zip(vararg names:String):File {
  val file=File.createTempFile("mod",".zip")
  ZipOutputStream(file.outputStream()).use{out->names.forEach{name->
   out.putNextEntry(ZipEntry(name))
   if(name.endsWith(".pak",true)){
    val source=File.createTempFile("pak-source",".bin").apply{writeText("pak-data")}
    val pak=File.createTempFile("mod-pak",".pak")
    try{ReEngineModPak.write(pak,listOf("natives/x64/mod-resource.tex" to source));out.write(pak.readBytes())}
    finally{source.delete();pak.delete()}
   }else out.write("data".toByteArray())
   out.closeEntry()
  }}
  return file
 }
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
 @Test fun patchSlotNamesAreBounded(){
  assertEquals(999,ReEngineModPak.slotOf(ReEngineModPak.patchName(999)))
  assertTrue(runCatching{ReEngineModPak.patchName(1000)}.isFailure)
 }
 @Test fun rejectsExhaustedSlotsWithoutChangingGame(){
  val game=Files.createTempDirectory("game").toFile()
  val mod=zip("extra.pak")
  try{
   File(game,ReEngineModPak.BASE).writeText("base")
   val last=File(game,ReEngineModPak.patchName(999)).apply{writeText("last")}
   assertTrue(runCatching{ReEngineModInstallEngine.install(mod,game,"full")}.isFailure)
   assertEquals("last",last.readText())
   assertFalse(File(game,"re_chunk_000.pak.patch_1000.pak").exists())
  }finally{mod.delete();game.deleteRecursively()}
 }
 @Test fun hashMatchesMurmur3(){assertEquals(0xb5032b8c.toInt(),ReEngineModPak.hash("natives/x64/a.tex"))}
 @Test fun installsLooseNativesWithOriginalPakInvalidationAndPatchPaksInOrder(){
  val game=Files.createTempDirectory("game").toFile()
  val base=File(game,ReEngineModPak.BASE)
  val baseA=File.createTempFile("base-a",".bin").apply{writeText("base-a")}
  val baseB=File.createTempFile("base-b",".bin").apply{writeText("base-b")}
  val first=zip("Mod/natives/x64/a.tex","Mod/extra.pak")
  val second=zip("dinput8.dll","openvr_api.dll","reframework/autorun/a.lua","natives/x64/b.tex","extra2.pak")
  try{
   ReEngineModPak.write(base,listOf("natives/x64/a.tex" to baseA,"natives/x64/b.tex" to baseB))
   val originalBase=base.readBytes()
   ReEngineModInstallEngine.install(first,game,"first")
   assertTrue(File(game,"natives/x64/a.tex").isFile)
   assertTrue(File(game,ReEngineModPak.patchName(1)).isFile)
   ReEngineModInstallEngine.install(second,game,"second")
   assertTrue(File(game,ReEngineModPak.patchName(2)).isFile)
   assertTrue(File(game,"reframework/autorun/a.lua").isFile)
   assertFalse(File(game,"openvr_api.dll").exists())
   assertTrue(runCatching{ReEngineModInstallEngine.uninstall(game,"first")}.isFailure)
   ReEngineModInstallEngine.uninstall(game,"second")
   ReEngineModInstallEngine.uninstall(game,"first")
   assertFalse(File(game,ReEngineModPak.patchName(1)).exists())
   assertFalse(File(game,ReEngineModPak.patchName(2)).exists())
   assertFalse(File(game,"dinput8.dll").exists())
   assertTrue(originalBase.contentEquals(base.readBytes()))
  }finally{first.delete();second.delete();baseA.delete();baseB.delete();game.deleteRecursively()}
 }
 @Test fun invalidatesAndRestoresMatchingOriginalPakEntries(){
  val pak=File.createTempFile("original",".pak")
  val source=File.createTempFile("resource",".bin").apply{writeText("original")}
  try{
   ReEngineModPak.write(pak,listOf("natives/x64/a.tex" to source,"natives/x64/b.tex" to source))
   val before=pak.readBytes()
   val matches=ReEngineModPakInvalidator.inspect(pak,listOf("natives/x64/a.tex"))
   assertEquals(1,matches.entries.size)
   val invalidated=ReEngineModPakInvalidator.invalidate(pak,listOf("natives/x64/a.tex"))
   assertEquals(matches.entries,invalidated)
   val after=pak.readBytes()
   val offset=16+invalidated.single().index*48
   assertEquals(0,java.nio.ByteBuffer.wrap(after).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(offset))
   assertEquals(0,java.nio.ByteBuffer.wrap(after).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(offset+4))
   ReEngineModPakInvalidator.restore(pak,invalidated)
   assertTrue(before.contentEquals(pak.readBytes()))
  }finally{pak.delete();source.delete()}
 }
 @Test fun invalidatorDoesNotChangeArchivesWhenNoPathMatches(){
  val pak=File.createTempFile("original",".pak")
  val source=File.createTempFile("resource",".bin").apply{writeText("original")}
  try{
   ReEngineModPak.write(pak,listOf("natives/x64/a.tex" to source))
   val before=pak.readBytes()
   assertTrue(ReEngineModPakInvalidator.invalidate(pak,listOf("natives/x64/missing.tex")).isEmpty())
   assertTrue(before.contentEquals(pak.readBytes()))
  }finally{pak.delete();source.delete()}
 }

 @Test fun patchSlotAllocationContinuesPastSevenExistingArchives(){
  val game=Files.createTempDirectory("game-slots").toFile()
  val source=File.createTempFile("slot-source",".bin").apply{writeText("slot")}
  val base=File(game,ReEngineModPak.BASE)
  val mod=zip("extra.pak")
  try{
   ReEngineModPak.write(base,listOf("natives/x64/base.tex" to source))
   for(slot in 1..7){
    val existing=File(game,ReEngineModPak.patchName(slot))
    ReEngineModPak.write(existing,listOf("natives/x64/slot$slot.tex" to source))
   }
   ReEngineModInstallEngine.install(mod,game,"after-seven")
   assertTrue(File(game,ReEngineModPak.patchName(8)).isFile)
   ReEngineModInstallEngine.uninstall(game,"after-seven")
   assertFalse(File(game,ReEngineModPak.patchName(8)).exists())
   for(slot in 1..7) assertTrue(File(game,ReEngineModPak.patchName(slot)).isFile)
  }finally{mod.delete();source.delete();game.deleteRecursively()}
 }


 @Test fun skipsEmptyNamedGamePatchArchiveAndReportsWarning(){
  val game=Files.createTempDirectory("game-empty-patch").toFile()
  val base=File(game,ReEngineModPak.BASE)
  val emptyPatch=File(game,ReEngineModPak.patchName(3))
  val source=File.createTempFile("base-resource",".bin").apply{writeText("base")}
  val mod=zip("natives/x64/mod-resource.tex")
  try{
   ReEngineModPak.write(base,listOf("natives/x64/base-resource.tex" to source))
   emptyPatch.writeBytes(byteArrayOf())
   val result=ReEngineModInstallEngine.install(mod,game,"native-mod")
   assertTrue(File(game,"natives/x64/mod-resource.tex").isFile)
   assertEquals(0L,emptyPatch.length())
   assertTrue(result.explanation.contains(emptyPatch.name))
   assertTrue(result.explanation.contains("0 bytes"))
   ReEngineModInstallEngine.uninstall(game,"native-mod")
  }finally{mod.delete();source.delete();game.deleteRecursively()}
 }

 @Test fun rejectsNamedGamePakShorterThanHeaderAndReportsItsSize(){
  val game=Files.createTempDirectory("game-short-pak").toFile()
  val base=File(game,ReEngineModPak.BASE)
  val shortPatch=File(game,ReEngineModPak.patchName(3))
  val source=File.createTempFile("base-resource",".bin").apply{writeText("base")}
  val mod=zip("natives/x64/mod-resource.tex")
  try{
   ReEngineModPak.write(base,listOf("natives/x64/base-resource.tex" to source))
   shortPatch.writeBytes(ByteArray(8))
   val error=runCatching {
    ReEngineModInstallEngine.install(mod,game,"native-mod")
   }.exceptionOrNull()
   assertTrue(error is IllegalArgumentException || error is IllegalStateException)
   assertTrue(error?.message.orEmpty().contains(shortPatch.name))
   assertTrue(error?.message.orEmpty().contains("8 bytes"))
   assertEquals(8L,shortPatch.length())
   assertFalse(File(game,"natives/x64/mod-resource.tex").exists())
  }finally{mod.delete();source.delete();game.deleteRecursively()}
 }

}
