package com.benton.izukijs.remote

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class RemotePathGuardTest {

    private lateinit var temp: File
    private lateinit var appRoot: File
    private lateinit var scriptsRoot: File
    private lateinit var guard: RemotePathGuard

    @Before
    fun setUp() {
        temp = Files.createTempDirectory("izuki-path-test").toFile()
        appRoot = File(temp, "app").apply { mkdirs() }
        scriptsRoot = File(temp, "scripts").apply { mkdirs() }
        guard = RemotePathGuard(mapOf("app" to appRoot, "scripts" to scriptsRoot))
    }

    @After
    fun tearDown() {
        temp.deleteRecursively()
    }

    @Test
    fun resolvesRelativePathUnderScope() {
        val result = guard.resolve("app", "notes/a.txt") as RemotePathGuard.Result.Ok
        assertEquals("app", result.scope)
        assertEquals(File(appRoot, "notes/a.txt").canonicalPath, result.file.path)
    }

    @Test
    fun resolvesAbsolutePathByLongestRoot() {
        val target = File(appRoot, "a.txt")
        val result = guard.resolve(null, target.absolutePath) as RemotePathGuard.Result.Ok
        assertEquals("app", result.scope)
        assertEquals(target.canonicalPath, result.file.path)
    }

    @Test
    fun rejectsParentTraversal() {
        val result = guard.resolve("app", "../outside.txt")
        assertTrue(result is RemotePathGuard.Result.Error)
        assertEquals("path_denied", (result as RemotePathGuard.Result.Error).code)
    }

    @Test
    fun rejectsAbsolutePathOutsideRoots() {
        val result = guard.resolve(null, File(temp, "outside.txt").absolutePath)
        assertEquals("path_denied", (result as RemotePathGuard.Result.Error).code)
    }

    @Test
    fun rejectsProtectedFilesInAppScope() {
        listOf(
            "shared_prefs/izukijs_remote.xml",
            "adb_identity.enc",
            "global_env.json",
            ".izuki-upload-1.part",
            "cert.p12",
            "scripts/demo.js",
            "projects/demo/index.js",
        ).forEach { path ->
            val result = guard.resolve("app", path)
            assertTrue("$path should be denied", result is RemotePathGuard.Result.Error)
        }
    }

    @Test
    fun scriptsScopeAllowsUnlockNamedScript() {
        val result = guard.resolve("scripts", "unlock.js")
        assertTrue(result is RemotePathGuard.Result.Ok)
    }

    @Test
    fun unknownScopeIsInvalid() {
        val result = guard.resolve("root", "etc/hosts")
        assertEquals("invalid_argument", (result as RemotePathGuard.Result.Error).code)
    }

    @Test
    fun rejectsNullByteAndLongPath() {
        assertEquals(
            "path_denied",
            (guard.resolve("app", "a\u0000b") as RemotePathGuard.Result.Error).code,
        )
        assertEquals(
            "path_denied",
            (guard.resolve("app", "a".repeat(5000)) as RemotePathGuard.Result.Error).code,
        )
    }

    @Test
    fun symlinkEscapeIsRejectedWhenSupported() {
        val outside = File(temp, "outside").apply { mkdirs() }
        val link = File(appRoot, "link")
        val created = runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess
        assumeTrue("当前文件系统不支持符号链接", created)
        val result = guard.resolve("app", "link/secret.txt")
        assertEquals("path_denied", (result as RemotePathGuard.Result.Error).code)
    }
}
