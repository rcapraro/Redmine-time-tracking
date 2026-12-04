package com.ps.redmine.util

import com.ps.redmine.model.*
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DayCopyTest {
    private val daily = Hours.of(7.5)
    private val absenceIssue = 99

    // 2026-12-03 is a Thursday, 2026-12-04 a Friday, 2026-12-07 the next Monday
    private val thursday = LocalDate(2026, 12, 3)
    private val friday = LocalDate(2026, 12, 4)
    private val monday = LocalDate(2026, 12, 7)

    private fun entry(id: Int, date: LocalDate, hours: Double, issue: Int = id) = TimeEntry(
        id = id,
        date = date,
        hours = Hours.of(hours),
        activity = Activity(1, "Dev"),
        project = Project(1, "Project"),
        issue = Issue(issue, "Issue $issue"),
        comments = "Work on $issue",
    )

    private fun plan(target: LocalDate, entries: List<TimeEntry>, nonWorking: Set<Int> = emptySet()) =
        planDayCopy(target, entries, setOf(absenceIssue), nonWorking, daily)

    @Test
    fun `an empty day repeats the last day with work, in order`() {
        val a = entry(1, friday, 4.0)
        val b = entry(2, friday, 3.5)

        val copy = plan(monday, listOf(entry(3, thursday, 7.5), a, b))

        assertEquals(friday, copy?.sourceDate)
        assertEquals(
            listOf(a.copy(id = null, date = monday), b.copy(id = null, date = monday)),
            copy?.entries,
        )
        assertEquals(daily, copy?.hours)
    }

    @Test
    fun `a partly filled day takes copies up to what is left, the last one shortened`() {
        val a = entry(1, thursday, 4.0)
        val b = entry(2, thursday, 3.5)

        val copy = plan(friday, listOf(a, b, entry(3, friday, 3.0)))

        assertEquals(listOf(Hours.of(4.0), Hours.of(0.5)), copy?.entries?.map { it.hours })
    }

    @Test
    fun `absences are neither copied nor taken as the day to repeat`() {
        val work = entry(1, thursday, 7.5)

        val copy = plan(monday, listOf(work, entry(2, friday, 7.5, issue = absenceIssue)))

        assertEquals(thursday, copy?.sourceDate)
        assertEquals(listOf(work.copy(id = null, date = monday)), copy?.entries)
    }

    @Test
    fun `an absence on the target day leaves less room`() {
        val copy = plan(friday, listOf(entry(1, thursday, 7.5), entry(2, friday, 3.75, issue = absenceIssue)))

        assertEquals(listOf(Hours.of(3.75)), copy?.entries?.map { it.hours })
    }

    @Test
    fun `entries Redmine cut to zero hours are not copied`() {
        val a = entry(1, thursday, 7.5)

        val copy = plan(friday, listOf(a, entry(2, thursday, 0.0)))

        assertEquals(listOf(a.copy(id = null, date = friday)), copy?.entries)
    }

    @Test
    fun `non-working days are not repeated`() {
        val fridaysOff = setOf(5)

        val copy = plan(monday, listOf(entry(1, thursday, 7.5), entry(2, friday, 7.5)), fridaysOff)

        assertEquals(thursday, copy?.sourceDate)
    }

    @Test
    fun `entries already on the target day are not copied again`() {
        val a = entry(1, thursday, 4.0)
        val b = entry(2, thursday, 3.5)

        val copy = plan(friday, listOf(a, b, a.copy(id = 3, date = friday)))

        assertEquals(listOf(b.copy(id = null, date = friday)), copy?.entries)
    }

    @Test
    fun `weekends and non-working days are not filled`() {
        val saturday = LocalDate(2026, 12, 5)
        val work = listOf(entry(1, friday, 7.5))

        assertNull(plan(saturday, work))
        assertNull(plan(monday, work, nonWorking = setOf(1)))
    }

    @Test
    fun `nothing to copy without an earlier day with work or without room`() {
        assertNull(plan(thursday, listOf(entry(1, friday, 7.5))))
        assertNull(plan(friday, listOf(entry(1, thursday, 7.5), entry(2, friday, 7.5))))
    }
}
