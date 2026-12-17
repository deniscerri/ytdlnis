package com.deniscerri.ytdl

import com.deniscerri.ytdl.util.TmpDirResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CacheTmpPathTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test fun tmpLivesUnderConfiguredCachePathWhenWritable() {
        val cache = tempFolder.newFolder("sd_cache")
        val fallback = File(tempFolder.root, "internal_tmp")

        val resolved = TmpDirResolver.resolve(cache.absolutePath, fallback)

        assertEquals(File(cache, "tmp").absolutePath, resolved.absolutePath)
        assertTrue(resolved.isDirectory)
        // the write probe must not leave files behind
        assertTrue(resolved.listFiles().isNullOrEmpty())
    }

    @Test fun fallsBackToInternalWhenConfiguredPathNotWritable() {
        // a regular file where the cache dir should be: tmp cannot be created
        // under it, like an SD path the app cannot write to directly
        val notADir = tempFolder.newFile("sd_cache")
        val fallback = File(tempFolder.root, "internal_tmp")

        val resolved = TmpDirResolver.resolve(notADir.absolutePath, fallback)

        assertEquals(fallback.absolutePath, resolved.absolutePath)
        assertTrue(resolved.isDirectory)
    }

    @Test fun fallsBackToInternalWhenNoCachePathConfigured() {
        val fallback = File(tempFolder.root, "internal_tmp")

        assertEquals(fallback.absolutePath, TmpDirResolver.resolve("", fallback).absolutePath)
        assertEquals(fallback.absolutePath, TmpDirResolver.resolve(null, fallback).absolutePath)
        assertTrue(fallback.isDirectory)
    }
}
