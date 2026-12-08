package com.benton.izukijs.remote

import com.benton.izukijs.TestProjectFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 保证 `docs/REMOTE_API.md` 的接口状态与 [RemoteMethodSupport] 一致。
 *
 * 文档表里用 `未实现` 标记尚未上线的方法；实现后如果忘记同步文档或清单，
 * 这个测试会先失败，而不是等客户端调用才拿到 `unsupported`。
 */
class RemoteApiDocTest {

    private val docs: String by lazy { TestProjectFiles.read("docs/REMOTE_API.md") }

    @Test
    fun unimplementedMethodsAreListedInDocs() {
        val missing = RemoteMethodSupport.unimplemented - documentedMethods()
        assertTrue("文档缺少未实现方法的说明: $missing", missing.isEmpty())
    }

    @Test
    fun unimplementedMarkerMatchesImplementation() {
        for ((method, rows) in methodRows()) {
            val expected = method in RemoteMethodSupport.unimplemented
            for (row in rows) {
                assertEquals(
                    "$method 的文档状态与 RemoteMethodSupport 不一致",
                    expected,
                    UNIMPLEMENTED_MARKER in row,
                )
            }
        }
    }

    /**
     * 只统计首列是带点方法名的表格行，避免把 grant 作用域（`observe` 等）
     * 或参数示例误判成方法。
     */
    private fun methodRows(): Map<String, List<String>> = docs.lineSequence()
        .filter { it.trimStart().startsWith("|") }
        .mapNotNull { line ->
            val method = METHOD.find(line)?.groupValues?.get(1) ?: return@mapNotNull null
            method to line
        }
        .groupBy({ it.first }, { it.second })

    private fun documentedMethods(): Set<String> = methodRows().keys

    private companion object {
        val METHOD = Regex("""^\|\s*`([a-z][a-z0-9_]*(?:\.[a-z0-9_]+)+)`""")
        const val UNIMPLEMENTED_MARKER = "未实现"
    }
}
