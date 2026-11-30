package com.ps.redmine

import com.ps.redmine.model.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SavedEntryTest {
    private val november = YearMonth(2026, 11)

    private fun entry(id: Int?, date: LocalDate, hours: Double = 7.5) = TimeEntry(
        id = id,
        date = date,
        hours = Hours.of(hours),
        activity = Activity(1, "Dev"),
        project = Project(1, "Project"),
        issue = Issue(1, "Issue"),
    )

    @Test
    fun `a moved entry replaces its old row`() {
        val monday = entry(1, LocalDate(2026, 11, 2))
        val other = entry(2, LocalDate(2026, 11, 3))
        val moved = monday.copy(date = LocalDate(2026, 11, 4))

        assertEquals(listOf(other, moved), listOf(monday, other).withSavedEntry(moved, november))
    }

    @Test
    fun `a copy is added next to its original`() {
        val original = entry(1, LocalDate(2026, 11, 2))
        val copy = entry(3, LocalDate(2026, 11, 4))

        assertEquals(listOf(original, copy), listOf(original).withSavedEntry(copy, november))
    }

    @Test
    fun `an entry moved to another month leaves the list`() {
        val monday = entry(1, LocalDate(2026, 11, 2))
        val moved = monday.copy(date = LocalDate(2026, 12, 1))

        assertEquals(emptyList<TimeEntry>(), listOf(monday).withSavedEntry(moved, november))
    }

    @Test
    fun `an entry created in another month is not added`() {
        val monday = entry(1, LocalDate(2026, 11, 2))
        val december = entry(3, LocalDate(2026, 12, 1))

        assertEquals(listOf(monday), listOf(monday).withSavedEntry(december, november))
    }
}
