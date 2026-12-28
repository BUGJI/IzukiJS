package com.benton.izukijs.runtime

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogTailTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun trailingNewlineIsNotARecord() {
        val file = temp.newFile()
        assertEquals("", LogTail.read(file, 65536, 1))
        for (suffix in listOf("", "\n", "\n\n")) {
            file.writeText("一\n二\n三$suffix")
            assertEquals("三", LogTail.read(file, 65536, 1))
            assertEquals("二\n三", LogTail.read(file, 65536, 2))
            assertEquals("", LogTail.read(file, 65536, 0))
        }
    }

    @Test
    fun onlyCompleteUtf8RecordsWithinTheWindowAreReturned() {
        val file = temp.newFile()
        val record = "1|INFO|汉" + "a".repeat(8190) + "\n"
        val length = record.toByteArray().size.toLong()
        file.writeText("上一条\n$record")
        assertEquals(record.trimEnd(), LogTail.read(file, length, 20))
        assertEquals("", LogTail.read(file, length - 1, 20))
        assertEquals("", LogTail.read(file, 8192, 20))
        file.appendText("2|DEBUG|尾部\n")
        assertEquals("2|DEBUG|尾部", LogTail.read(file, 8192, 20))
        assertEquals(record + "2|DEBUG|尾部", LogTail.read(file, 65536, 2))
    }

    @Test
    fun filtersBeforeLimitingAndSearchesMessageOnly() {
        val file = temp.newFile()
        file.writeText(
            "1|ERROR|warn old\n2|warn|WARN A\n3|INFO|warn\n4|ERROR|B|warn\n" +
                "5|WARN|ok\n6|bad|warn\ninvalid|WARN|warn\n7|WARN|wArN C\n",
        )
        val accept = LogTail.filter(" WARN ", 2L, "warn")
        assertEquals("4|ERROR|B|warn\n7|WARN|wArN C", LogTail.read(file, 65536, 2, accept))
        assertEquals("2|warn|WARN A\n4|ERROR|B|warn\n7|WARN|wArN C", LogTail.read(file, 65536, 20, accept))
    }
}
