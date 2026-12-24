package com.kriniks.kcam.core.logging

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/** Bug 72 — observe each append separately. [TESTED: 2026-12-24 · two appends failed 1 of 2 tests] */
class LogRecordTest {
    private val midnight = LocalDateTime.parse("2026-12-25T00:00:00")

    @Test fun exceptionStaysWithItsHeaderInOneAppend() {
        val writes = mutableListOf<Pair<LocalDate, String>>()
        val failure = IllegalStateException("camera")
        writeLogRecord(midnight.minusNanos(1), LogLevel.ERROR, "USB", "offline", failure) { day, text ->
            writes.add(day to text)
        }
        assertEquals(1, writes.size)
        assertEquals(LocalDate.parse("2026-12-24"), writes.single().first)
        assertEquals("[23:59:59.999] [ERROR] [USB] offline\n${failure.stackTraceToString()}\n", writes.single().second)
    }

    @Test fun firstMessageOfNewDayKeepsPaddingAndNewline() {
        val writes = mutableListOf<Pair<LocalDate, String>>()
        writeLogRecord(midnight, LogLevel.INFO, "USB", "online", null) { day, text ->
            writes.add(day to text)
        }
        assertEquals(listOf(LocalDate.parse("2026-12-25") to "[00:00:00.000] [INFO ] [USB] online\n"), writes)
    }
}
