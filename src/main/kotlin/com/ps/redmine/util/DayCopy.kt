package com.ps.redmine.util

import com.ps.redmine.model.Hours
import com.ps.redmine.model.TimeEntry
import com.ps.redmine.model.sumOfHours
import kotlinx.datetime.LocalDate

/** The entries to create on a day so that it repeats the work logged on [sourceDate]. */
data class DayCopy(val sourceDate: LocalDate, val entries: List<TimeEntry>) {
    val hours: Hours get() = entries.sumOfHours { it.hours }
}

/**
 * Copies onto the business day [target] the last earlier business day with work, up to what is left of [dailyHours],
 * skipping entries [target] already holds. Null when there is nothing to copy or no room left.
 */
fun planDayCopy(
    target: LocalDate,
    entries: List<TimeEntry>,
    absenceIssueIds: Set<Int>,
    nonWorkingIsoDays: Set<Int>,
    dailyHours: Hours,
): DayCopy? {
    if (!target.isBusinessDay(nonWorkingIsoDays)) return null
    val work = entries.filter { it.issue.id !in absenceIssueIds && it.hours > Hours.ZERO }
    val sourceDate = work.map { it.date }
        .filter { it < target && it.isBusinessDay(nonWorkingIsoDays) }
        .maxOrNull() ?: return null
    val onTarget = entries.filter { it.date == target }
    val alreadyThere = onTarget.map { it.copyKey() }.toMutableList()
    var room = (dailyHours - onTarget.sumOfHours { it.hours }).roundedDownToHundredths()
    val copies = buildList {
        for (entry in work.filter { it.date == sourceDate }) {
            if (alreadyThere.remove(entry.copyKey())) continue
            if (room <= Hours.ZERO) break
            val hours = minOf(entry.hours, room)
            add(entry.copy(id = null, date = target, hours = hours))
            room -= hours
        }
    }
    return copies.takeIf { it.isNotEmpty() }?.let { DayCopy(sourceDate, it) }
}

private fun TimeEntry.copyKey() = Triple(issue.id, activity.id, comments.orEmpty())
