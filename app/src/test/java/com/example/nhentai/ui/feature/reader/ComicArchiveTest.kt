package com.example.nhentai.ui.feature.reader

import java.io.ByteArrayOutputStream
import kotlin.coroutines.EmptyCoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicArchiveTest {
    @Test
    fun acceptsDotRelativePathsButNotHiddenOrMetadataEntries() {
        assertTrue(isImagePath("./01.png"))
        assertTrue(isImagePath("chapter/./01.JPG"))
        assertTrue(isImagePath("中文/1.avif"))
        assertFalse(isImagePath("__MACOSX/cover.png"))
        assertFalse(isImagePath("chapter/.thumb.jpg"))
        assertFalse(isImagePath("chapter\\.hidden\\01.png"))
        assertFalse(isImagePath("../cover.jpg"))
        assertFalse(isImagePath("cover.jpg.txt"))
    }

    @Test
    fun capsOnlyTheNonSeekableCopyAndAllowsTheExactLimit() {
        val output = ByteArrayOutputStream()
        copyPipe(ByteArray(8).inputStream(), output, EmptyCoroutineContext, limit = 8)
        assertEquals(8, output.size())
        val failure = runCatching {
            copyPipe(ByteArray(9).inputStream(), output, EmptyCoroutineContext, limit = 8)
        }.exceptionOrNull()
        assertEquals(ArchiveFailure.STREAM_LIMIT, (failure as ArchiveReadException).reason)
        assertEquals(8, output.size())
    }

    @Test
    fun sortsChapterAndPageNumbersWithoutIntegerOverflow() {
        val names = listOf(
            "chapter2/001.png", "chapter2/2.webp", "chapter2/10.JPG",
            "chapter2/999999999999999999999.jpg", "chapter10/1.jpg",
        )
        assertEquals(names, names.reversed().sortedWith(::comparePaths))
    }
}
