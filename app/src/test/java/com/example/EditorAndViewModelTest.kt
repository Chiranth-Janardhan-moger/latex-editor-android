package com.example

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.example.ui.LatexSyntaxTransformation
import com.example.ui.PdfDocumentSession
import com.example.ui.PdfFileKey
import com.example.ui.applySnippetToValue
import com.example.ui.computeLogicalLineStarts
import com.example.ui.findLogicalLineIndex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class EditorAndViewModelTest {

    @Test
    fun logicalLineIndexing_handlesEmptyTrailingNewlinesAndOutOfBounds() {
        assertArrayEquals(intArrayOf(0), computeLogicalLineStarts(""))
        assertEquals(0, findLogicalLineIndex(intArrayOf(0), -5))
        assertEquals(0, findLogicalLineIndex(intArrayOf(0), 100))

        val sample = "abc\ndefg\n\nhi\n"
        val starts = computeLogicalLineStarts(sample)
        assertArrayEquals(intArrayOf(0, 4, 9, 10, 13), starts)

        assertEquals(0, findLogicalLineIndex(starts, 0))
        assertEquals(0, findLogicalLineIndex(starts, 3))
        assertEquals(1, findLogicalLineIndex(starts, 4))
        assertEquals(1, findLogicalLineIndex(starts, 8))
        assertEquals(2, findLogicalLineIndex(starts, 9))
        assertEquals(3, findLogicalLineIndex(starts, 10))
        assertEquals(4, findLogicalLineIndex(starts, 13))
        assertEquals(4, findLogicalLineIndex(starts, 99))
    }

    @Test
    fun syntaxTransformation_cachesAndHandlesLargeDocuments() {
        val transformation = LatexSyntaxTransformation(
            commandColor = Color.Blue,
            bracketColor = Color.Yellow,
            commentColor = Color.Gray,
            mathColor = Color.Green
        )

        val source = AnnotatedString("\\section{Intro} % comment\n$ x^2 $ \\\\")
        val first = transformation.filter(source)
        val second = transformation.filter(AnnotatedString(source.text))

        assertSame(first.text, second.text)
        assertTrue(first.text.spanStyles.isNotEmpty())

        val oversized = AnnotatedString("a".repeat(150_001))
        val oversizedOut = transformation.filter(oversized)
        assertTrue(oversizedOut.text.spanStyles.isEmpty())
    }

    @Test
    fun snippetApplication_placesCursorInsideBracesAndReplacesSelection() {
        val initial = TextFieldValue("Hello world", selection = TextRange(6, 11))
        val after = applySnippetToValue(initial, "\\textbf{}", cursorOffsetFromEnd = 1)
        assertEquals("Hello \\textbf{}", after.text)
        assertEquals(TextRange("Hello \\textbf{".length), after.selection)
    }

    @Test
    fun viewModel_preservesUndoRedoWithoutMarkingDirtyOnCursorMove() {
        val vm = LatexViewModel()
        val initialText = vm.editorTextFieldValue.value.text
        assertFalse(vm.isDirty.value)
        assertFalse(vm.canUndo.value)

        // Cursor-only change must not mark dirty or push undo
        vm.onEditorValueChange(TextFieldValue(initialText, selection = TextRange(2)))
        assertFalse(vm.isDirty.value)
        assertFalse(vm.canUndo.value)

        // Real edit marks dirty & records undo snapshot without composition
        val edited = TextFieldValue("$initialText\n% line", selection = TextRange(10), composition = TextRange(0, 3))
        vm.onEditorValueChange(edited)
        assertTrue(vm.isDirty.value)
        assertTrue(vm.canUndo.value)

        vm.performUndo()
        assertEquals(initialText, vm.editorTextFieldValue.value.text)
        assertFalse(vm.isDirty.value)
        assertTrue(vm.canRedo.value)

        vm.performRedo()
        assertEquals("$initialText\n% line", vm.editorTextFieldValue.value.text)
        assertEquals(null, vm.editorTextFieldValue.value.composition)
    }

    @Test
    fun viewModel_includes100PageBenchmarkTemplate() {
        val benchmark = LatexViewModel.BUILT_IN_TEMPLATES.firstOrNull { it.id == "benchmark100" }
        assertNotNull(benchmark)
        assertTrue(benchmark!!.content.contains("\\ifnum\\pageidx<101"))
    }

    @Test
    fun incrementalCache_reuses18ExistingPackagesAndAddsOnly2Missing() {
        val tempRoot = Files.createTempDirectory("tectonic_reuse_test").toFile()
        try {
            val digest = "6ffe055852f8faf66c0acbe1a7fb27f87b869a90bad1204f3bf4d9683f597c7c"
            val cacheDir = File(tempRoot, "Tectonic").apply { mkdirs() }
            val filesDir = File(cacheDir, "files").apply { mkdirs() }
            val manifestsDir = File(cacheDir, "manifests").apply { mkdirs() }
            val manifestFile = File(manifestsDir, "$digest.txt")

            // Seed 18 packages already cached locally
            val manifestBuilder = StringBuilder()
            for (i in 1..18) {
                val pkgName = "pkg$i.sty"
                val payload = "% package $i\n".toByteArray()
                val sha = MessageDigest.getInstance("SHA-256")
                    .digest(payload)
                    .joinToString("") { "%02x".format(it) }
                val stored = File(filesDir, "${sha.substring(0, 2)}/${sha.substring(2)}")
                stored.parentFile?.mkdirs()
                stored.writeBytes(payload)
                manifestBuilder.append("$pkgName ${payload.size} $sha\n")
            }
            manifestFile.writeText(manifestBuilder.toString())

            val flatDir = LocalLatexCompiler.ensureFlatBundle(tempRoot, cacheDir, digest)
            assertEquals("$digest", File(flatDir, "SHA256SUM").readText().trim())
            for (i in 1..18) {
                assertTrue("pkg$i.sty must exist in flat bundle", File(flatDir, "pkg$i.sty").exists())
            }
            assertFalse(File(flatDir, "pkg19.sty").exists())

            // Simulate compile missing 2 packages -> extractMissingFileCandidates + index lookup + install
            val texLog = """
                ! LaTeX Error: File `pkg19.sty' not found.
                ! I can't find file `pkg20.sty'.
            """.trimIndent()
            val missingCandidates = LocalLatexCompiler.extractMissingFileCandidates(texLog)
            assertTrue(missingCandidates.contains("pkg19.sty"))
            assertTrue(missingCandidates.contains("pkg20.sty"))

            val indexFile = File(cacheDir, "indexes/$digest.txt").apply {
                parentFile?.mkdirs()
                writeText("pkg19.sty 1024 14\npkg20.sty 2048 14\n")
            }
            val found19 = LocalLatexCompiler.lookupInIndex(indexFile, listOf("pkg19.sty"))
            val found20 = LocalLatexCompiler.lookupInIndex(indexFile, listOf("pkg20.sty"))
            assertEquals(1024L, found19?.offset)
            assertEquals(2048L, found20?.offset)

            // Install only the 2 missing packages; verify all 18 older files remain untouched and 20 total exist
            val pkg19BeforeMtime = File(flatDir, "pkg1.sty").lastModified()
            LocalLatexCompiler.installFetchedBytesIntoCache(cacheDir, flatDir, digest, "pkg19.sty", "% package 19\n".toByteArray())
            LocalLatexCompiler.installFetchedBytesIntoCache(cacheDir, flatDir, digest, "pkg20.sty", "% package 20\n".toByteArray())

            assertEquals(pkg19BeforeMtime, File(flatDir, "pkg1.sty").lastModified())
            for (i in 1..20) {
                assertTrue("pkg$i.sty must exist after incremental install", File(flatDir, "pkg$i.sty").exists())
                assertTrue("pkg$i.sty must exist in data/$digest", File(cacheDir, "data/$digest/pkg$i.sty").exists())
            }
            val manifestLines = manifestFile.readLines().filter { it.isNotBlank() }
            assertEquals(20, manifestLines.size)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun pdfCacheKey_invalidatesOnTimestampLengthPageAndWidth() {
        val f = File("build/dummy.pdf")
        val s1 = PdfDocumentSession(f, PdfFileKey("build/dummy.pdf", 1000L, 5000L))
        val s2 = PdfDocumentSession(f, PdfFileKey("build/dummy.pdf", 2000L, 5000L))
        val s3 = PdfDocumentSession(f, PdfFileKey("build/dummy.pdf", 1000L, 5001L))

        assertNotEquals(s1.cacheKey(0, 1080), s2.cacheKey(0, 1080))
        assertNotEquals(s1.cacheKey(0, 1080), s3.cacheKey(0, 1080))
        assertNotEquals(s1.cacheKey(0, 1080), s1.cacheKey(1, 1080))
        assertNotEquals(s1.cacheKey(0, 1080), s1.cacheKey(0, 2160))
    }
}
