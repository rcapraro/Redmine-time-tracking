package com.ps.redmine

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BeachAccess
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.ps.redmine.api.KtorRedmineClient
import com.ps.redmine.api.RedmineClientInterface
import com.ps.redmine.components.*
import com.ps.redmine.config.ConfigurationManager
import com.ps.redmine.di.appModule
import com.ps.redmine.lucca.AbsenceTargetStore
import com.ps.redmine.lucca.JcefRuntime
import com.ps.redmine.lucca.LuccaClient
import com.ps.redmine.model.*
import com.ps.redmine.resources.Strings
import com.ps.redmine.ui.RedmineTimeTheme
import com.ps.redmine.update.UpdateManager
import com.ps.redmine.util.*
import com.ps.redmine.util.KeyShortcut
import com.ps.redmine_time.generated.resources.Res
import com.ps.redmine_time.generated.resources.app_icon
import kotlinx.coroutines.*
import kotlinx.datetime.*
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject
import org.koin.core.context.startKoin
import java.awt.Desktop
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.util.*
import kotlin.coroutines.cancellation.CancellationException

private val UserMenuWidth = 300.dp

/**
 * Checks if an exception is a connection error.
 *
 * @param e The exception to check
 * @return true if the exception is a connection error, false otherwise
 */
fun isConnectionError(e: Exception): Boolean {
    return e is java.net.ConnectException ||
            e is java.net.SocketTimeoutException ||
            e is java.net.UnknownHostException ||
            e is java.io.IOException ||
            e is KtorRedmineClient.RedmineApiException && e.statusCode != 422
}

internal fun List<TimeEntry>.withSavedEntry(saved: TimeEntry, month: YearMonth): List<TimeEntry> {
    val others = filter { it.id != saved.id }
    return if (YearMonth(saved.date.year, saved.date.month) == month) others + saved else others
}

/**
 * Routes an exception to the appropriate UI surface:
 * - 422 validation errors → toast (short, inline-actionable).
 * - Connection / unknown errors → modal ErrorDialog with stacktrace.
 */
fun handleException(
    e: Exception,
    notifier: Notifier,
    errorDialogMessage: (String) -> Unit,
    errorDialogDetails: (String) -> Unit,
    showErrorDialog: (Boolean) -> Unit
) {
    val isValidationError = e is KtorRedmineClient.RedmineApiException && e.statusCode == 422
    if (isValidationError) {
        notifier.error(e.message ?: Strings["error_dialog_message"])
        return
    }

    val userMessage = if (isConnectionError(e)) {
        Strings["error_api_unreachable"]
    } else {
        Strings["error_dialog_message"]
    }
    errorDialogMessage(userMessage)
    errorDialogDetails("${e.javaClass.simpleName}: ${e.message}\n${e.stackTraceToString()}")
    showErrorDialog(true)
}

@Composable
fun App(
    redmineClient: RedmineClientInterface,
    onLanguageChanged: (String) -> Unit = {},
) {
    val updateManager: UpdateManager = koinInject()
    val luccaClient: LuccaClient = koinInject()

    var selectedTimeEntry by remember { mutableStateOf<TimeEntry?>(null) }
    // Reported by the detail pane and read only from event handlers, so it never recomposes App.
    var formHasChanges by remember { mutableStateOf(false) }
    var pendingFormLeave by remember { mutableStateOf<(() -> Unit)?>(null) }
    // An entry to copy into the new-entry form, until the form has applied it.
    var formCopySource by remember { mutableStateOf<TimeEntry?>(null) }
    var isCopyingDay by remember { mutableStateOf(false) }
    // The absences dialog is where their issues are mapped: re-read once it closes.
    var absenceMappingVersion by remember { mutableStateOf(0) }
    val absenceIssueIds = remember(absenceMappingVersion) {
        AbsenceTargetStore.load().values.map { it.issueId }.toSet()
    }

    // Runs [action] once the user agrees to drop the form's unsaved edits. Without an open
    // entry, clearing the selection keeps the new-entry form as typed, so nothing is lost.
    fun leaveForm(replacesForm: Boolean = selectedTimeEntry != null, action: () -> Unit) {
        if (replacesForm && formHasChanges) pendingFormLeave = action else action()
    }
    var timeEntries by remember { mutableStateOf<List<TimeEntry>>(emptyList()) }
    var entriesMonth by remember { mutableStateOf<YearMonth?>(null) }
    var entriesUser by remember { mutableStateOf<User?>(null) }
    var entriesConfigVersion by remember { mutableStateOf(0) }
    var isLoading by remember { mutableStateOf(false) } // For data loading
    var isGlobalLoading by remember { mutableStateOf(false) } // For global loading (config changes)
    var deletingEntryId by remember { mutableStateOf<Int?>(null) }
    var selectedEntryIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var showBulkDeleteConfirm by remember { mutableStateOf(false) }
    var showBulkEditDialog by remember { mutableStateOf(false) }
    var showConfigDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showAbsencesDialog by remember { mutableStateOf(false) }
    var configVersion by remember { mutableStateOf(0) }

    // Error dialog state
    var showErrorDialog by remember { mutableStateOf(false) }
    var errorDialogMessage by remember { mutableStateOf("") }
    var errorDialogDetails by remember { mutableStateOf<String?>(null) }

    // Update state
    val updateState by updateManager.updateState.collectAsState()

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val notifier = rememberNotifier(snackbarHostState)

    // Add a state variable to track the current language
    var currentLanguage by remember { mutableStateOf(ConfigurationManager.loadConfig().language) }

    // Create a state variable for the current locale based on the language
    val currentLocale = remember(currentLanguage) {
        when (currentLanguage.lowercase()) {
            "en" -> Locale.ENGLISH
            else -> Locale.FRENCH
        }
    }

    // Update Strings object when language changes
    LaunchedEffect(currentLanguage) {
        Strings.updateLanguage(currentLanguage)
        // Update locale
        Locale.setDefault(currentLocale)
    }

    // Start update checks when app launches
    LaunchedEffect(Unit) {
        updateManager.startPeriodicUpdateChecks()
        updateManager.checkForUpdates()
    }

    // Authenticated Redmine user (resolved from the API key — always the *real* user,
    // even while impersonation is active). Reloaded when configVersion bumps.
    var currentUser by remember { mutableStateOf<User?>(null) }

    // Full user list — populated only when [currentUser] is an admin. Used to
    // power the impersonation dropdown in [StatusPill].
    var allUsers by remember { mutableStateOf<List<User>>(emptyList()) }

    // Currently impersonated user, or null when acting as self. Session-only —
    // never persisted, and reset on every credentials change.
    var impersonatedUser by remember { mutableStateOf<User?>(null) }

    LaunchedEffect(configVersion) {
        // A credentials change must drop any prior impersonation before we even
        // ask the new server who we are.
        impersonatedUser = null
        val user = redmineClient.getCurrentUser()
        currentUser = user
        allUsers = if (user?.admin == true) {
            try {
                redmineClient.listUsers()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                System.err.println("Warning: Failed to load users for impersonation: ${e.message}")
                emptyList()
            }
        } else {
            emptyList()
        }
    }

    // Non-working days (Mon–Fri) from configuration
    var nonWorkingIsoDays by remember { mutableStateOf(ConfigurationManager.loadConfig().nonWorkingIsoDays) }

    // Configured daily hours, hoisted into state so a change repaints the bars and day headers
    var dailyHours by remember { mutableStateOf(ConfigurationManager.loadConfig().dailyHours) }

    // Cleanup update manager when app is disposed
    DisposableEffect(Unit) {
        onDispose {
            updateManager.cleanup()
        }
    }

    var currentMonth by remember { mutableStateOf(YearMonth.now()) }
    // Bumped after a save, a cancel or a month change from the list: the form's date then
    // follows selectedDate again, and the Date field takes the focus.
    var focusRequestKey by remember { mutableStateOf(0) }
    // Set when the form follows a month change: once loaded, a full day opens its first entry.
    var openFullDayOnLoad by remember { mutableStateOf(false) }

    fun showMonth(month: YearMonth) = leaveForm {
        // A new entry being typed keeps the day picked for it rather than jumping into this month.
        val formFollows = selectedTimeEntry != null || !formHasChanges
        if (formFollows) focusRequestKey++
        if (month != currentMonth) openFullDayOnLoad = formFollows
        selectedTimeEntry = null
        currentMonth = month
    }
    val totalHours = remember(timeEntries) { timeEntries.sumOfHours { it.hours } }

    // Working-day arithmetic for the current month — lifted so onSave can detect a completion transition.
    val effectiveDays = remember(currentMonth, nonWorkingIsoDays) {
        val firstK = kotlinx.datetime.LocalDate(currentMonth.year, currentMonth.monthValue, 1)
        val lastK = kotlinx.datetime.LocalDate(
            currentMonth.year,
            currentMonth.monthValue,
            lengthOfMonth(currentMonth.year, currentMonth.monthValue)
        )
        countWorkingDays(firstK, lastK, nonWorkingIsoDays)
    }
    val expectedHours = dailyHours * effectiveDays
    val isCompleted = expectedHours > Hours.ZERO && totalHours >= expectedHours

    // Confetti trigger key — incrementing fires a fresh burst.
    var confettiTrigger by remember { mutableStateOf(0) }

    fun celebrateIfMonthJustCompleted(previousTotal: Hours) {
        if (previousTotal < expectedHours && timeEntries.sumOfHours { it.hours } >= expectedHours) confettiTrigger++
    }

    // Selected calendar date used to initialize the date field when creating a new entry
    var selectedDate by remember { mutableStateOf(com.ps.redmine.util.today) }

    // In-flight month load, cancelled whenever a new one starts
    var loadJob by remember { mutableStateOf<Job?>(null) }

    // Compute the earliest non-complete working day in the given month
    fun computeFirstIncompleteDate(
        yearMonth: YearMonth,
        entries: List<TimeEntry>,
        excludedIsoDays: Set<Int>
    ): LocalDate {
        val firstDay = yearMonth.atDay(1)
        val lastDay = if (yearMonth.monthValue == 12) {
            kotlinx.datetime.LocalDate(yearMonth.year + 1, 1, 1).minus(1, kotlinx.datetime.DateTimeUnit.DAY)
        } else {
            kotlinx.datetime.LocalDate(yearMonth.year, yearMonth.monthValue + 1, 1)
                .minus(1, kotlinx.datetime.DateTimeUnit.DAY)
        }

        var d = firstDay
        var firstWorkingDay: LocalDate? = null
        while (d <= lastDay) {
            val iso = d.dayOfWeek.isoDayNumber
            if (iso in 1..5 && !excludedIsoDays.contains(iso)) {
                if (firstWorkingDay == null) firstWorkingDay = d
                if (!WorkHours.isDayFull(entries.sumOfHours { if (it.date == d) it.hours else Hours.ZERO }, dailyHours)) {
                    return d
                }
            }
            d = d.plus(1, kotlinx.datetime.DateTimeUnit.DAY)
        }
        return firstWorkingDay ?: today
    }

    fun loadTimeEntries(yearMonth: YearMonth) {
        // The fetch runs in the composition scope, not in the caller's LaunchedEffect, so a
        // month change never cancels it on its own — track and cancel the previous load
        // explicitly, otherwise a late reply overwrites a newer month's entries.
        loadJob?.cancel()
        val user = impersonatedUser
        val version = configVersion
        val openFullDay = openFullDayOnLoad
        openFullDayOnLoad = false
        loadJob = scope.launch {
            isLoading = true
            try {
                timeEntries = redmineClient.getTimeEntriesForMonth(
                    yearMonth.year,
                    yearMonth.monthValue
                )
                entriesMonth = yearMonth
                entriesUser = user
                entriesConfigVersion = version
                // After loading, set selectedDate to first non-complete day of the month
                val firstDate = computeFirstIncompleteDate(yearMonth, timeEntries, nonWorkingIsoDays)
                selectedDate = firstDate
                // A complete month has no incomplete day: show the first day's entry, as day navigation does.
                val dayEntries = timeEntries.filter { it.date == firstDate }
                val dayIsFull = WorkHours.isDayFull(dayEntries.sumOfHours { it.hours }, dailyHours)
                if (openFullDay && dayIsFull && selectedTimeEntry == null && !formHasChanges) {
                    selectedTimeEntry = dayEntries.firstOrNull()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleException(
                    e,
                    notifier,
                    { errorDialogMessage = it },
                    { errorDialogDetails = it },
                    { showErrorDialog = it }
                )
                // Clear the time entries list when an error occurs
                timeEntries = emptyList()
                entriesMonth = null
                // In case of error, keep selectedDate unchanged
            } finally {
                // A cancelled load must not clear the flags its successor just set
                if (isActive) {
                    isLoading = false
                    // If this was triggered by a config change, also update isGlobalLoading
                    if (isGlobalLoading) {
                        isGlobalLoading = false
                    }
                }
            }
        }
    }

    fun resolveDuplicateDates(timeEntry: TimeEntry, target: DuplicateTarget): List<LocalDate> {
        fun isWorkingDay(d: LocalDate): Boolean {
            val iso = d.dayOfWeek.isoDayNumber
            return iso in 1..5 && iso !in nonWorkingIsoDays
        }
        return when (target) {
            DuplicateTarget.SameDay -> listOf(timeEntry.date)
            DuplicateTarget.NextDay -> {
                var d = timeEntry.date.plus(1, DateTimeUnit.DAY)
                while (!isWorkingDay(d)) d = d.plus(1, DateTimeUnit.DAY)
                listOf(d)
            }

            is DuplicateTarget.Range -> buildList {
                var d = target.from
                while (d <= target.to) {
                    if (isWorkingDay(d)) add(d)
                    d = d.plus(1, DateTimeUnit.DAY)
                }
            }
        }
    }

    fun copyDay(copy: DayCopy) {
        if (isCopyingDay) return
        isCopyingDay = true
        val showError: (Exception) -> Unit = { e ->
            handleException(e, notifier, { errorDialogMessage = it }, { errorDialogDetails = it }, { showErrorDialog = it })
        }
        val target = copy.entries.first().date
        val month = YearMonth(target.year, target.month)
        scope.launch {
            try {
                val previousTotal = totalHours
                val created = mutableListOf<TimeEntry>()
                var failure: Exception? = null
                // One after the other: the copies were sized together to fit what is left of the day.
                for (entry in copy.entries) {
                    try {
                        created += redmineClient.createTimeEntry(entry)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure = failure ?: e
                        // A copy Redmine refuses (a closed issue, say) must not keep the others out.
                        if (isConnectionError(e)) break
                    }
                }
                if (created.isNotEmpty()) {
                    notifier.success(
                        if (created.size == 1) Strings["entry_created"]
                        else Strings["duplicate_entries_created"].format(created.size)
                    )
                }
                failure?.let(showError)
                // Another month shown meanwhile has its own load: its list and day are left alone.
                if (currentMonth != month) return@launch

                val refreshed = try {
                    timeEntries = redmineClient.getTimeEntriesForMonth(month.year, month.monthValue)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showError(e)
                    false
                }
                // Otherwise the list misses the copies, and the button would offer them again.
                if (!refreshed) timeEntries = created.fold(timeEntries) { entries, entry -> entries.withSavedEntry(entry, month) }
                // The form stays on the day just filled and opens its first copy, unless an entry is being typed.
                selectedDate = target
                // Only a refreshed row holds the hours Redmine kept once it capped the day.
                val firstCopy = created.firstOrNull()?.takeIf { refreshed }?.let { first -> timeEntries.firstOrNull { it.id == first.id } }
                if (firstCopy != null && selectedTimeEntry == null && !formHasChanges) selectedTimeEntry = firstCopy
                if (refreshed) celebrateIfMonthJustCompleted(previousTotal)
            } finally {
                isCopyingDay = false
            }
        }
    }

    fun duplicateTimeEntry(timeEntry: TimeEntry, target: DuplicateTarget) {
        val dates = resolveDuplicateDates(timeEntry, target)
        if (dates.isEmpty()) {
            notifier.warning(Strings["duplicate_range_no_working_days"])
            return
        }
        scope.launch {
            try {
                val previousTotal = totalHours
                coroutineScope {
                    dates.map { date ->
                        async { redmineClient.createTimeEntry(timeEntry.copy(id = null, date = date)) }
                    }.awaitAll()
                }
                timeEntries = redmineClient.getTimeEntriesForMonth(
                    currentMonth.year,
                    currentMonth.monthValue
                )
                val message = if (dates.size == 1) {
                    Strings["entry_created"]
                } else {
                    Strings["duplicate_entries_created"].format(dates.size)
                }
                notifier.success(message)

                celebrateIfMonthJustCompleted(previousTotal)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleException(
                    e,
                    notifier,
                    { errorDialogMessage = it },
                    { errorDialogDetails = it },
                    { showErrorDialog = it }
                )
            }
        }
    }

    fun deleteTimeEntry(timeEntry: TimeEntry) {
        scope.launch {
            timeEntry.id?.let { id ->
                deletingEntryId = id
                try {
                    redmineClient.deleteTimeEntry(id)
                    notifier.success(Strings["time_entry_deleted"])
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    handleException(
                        e,
                        notifier,
                        { errorDialogMessage = it },
                        { errorDialogDetails = it },
                        { showErrorDialog = it }
                    )
                } finally {
                    // Always refresh the list and clear selection
                    loadTimeEntries(currentMonth)
                    if (selectedTimeEntry?.id == timeEntry.id) selectedTimeEntry = null
                    deletingEntryId = null
                }
            }
        }
    }

    fun bulkDeleteSelected() {
        val ids = selectedEntryIds.toList()
        if (ids.isEmpty()) return
        // Optimistic UI: remove rows + clear selection immediately so the user
        // sees the result while the network calls are still in flight.
        timeEntries = timeEntries.filter { it.id !in ids }
        selectedEntryIds = emptySet()
        if (selectedTimeEntry?.id in ids) selectedTimeEntry = null
        scope.launch {
            try {
                coroutineScope {
                    ids.map { id -> async { redmineClient.deleteTimeEntry(id) } }.awaitAll()
                }
                notifier.success(Strings["bulk_entries_deleted"].format(ids.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleException(
                    e,
                    notifier,
                    { errorDialogMessage = it },
                    { errorDialogDetails = it },
                    { showErrorDialog = it }
                )
            } finally {
                loadTimeEntries(currentMonth)
            }
        }
    }

    fun bulkUpdateSelected(
        newProject: Project?,
        newActivity: Activity?,
        newIssue: Issue?,
        newHours: Hours?,
        newComments: String?,
    ) {
        val targets = timeEntries.filter { it.id != null && it.id in selectedEntryIds }
        if (targets.isEmpty()) return
        selectedEntryIds = emptySet()
        scope.launch {
            try {
                val previousTotal = totalHours
                coroutineScope {
                    targets.map { entry ->
                        async {
                            val updated = entry.copy(
                                project = newProject ?: entry.project,
                                activity = newActivity ?: entry.activity,
                                issue = newIssue ?: entry.issue,
                                hours = newHours ?: entry.hours,
                                comments = newComments ?: entry.comments,
                            )
                            redmineClient.updateTimeEntry(updated)
                        }
                    }.awaitAll()
                }
                timeEntries = redmineClient.getTimeEntriesForMonth(
                    currentMonth.year,
                    currentMonth.monthValue
                )
                // The detail pane keys on the entry object: re-point it at the refreshed one,
                // otherwise a save from there would push the pre-edit payload back.
                selectedTimeEntry = selectedTimeEntry?.id?.let { id -> timeEntries.firstOrNull { it.id == id } }
                notifier.success(Strings["bulk_entries_updated"].format(targets.size))

                celebrateIfMonthJustCompleted(previousTotal)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleException(
                    e,
                    notifier,
                    { errorDialogMessage = it },
                    { errorDialogDetails = it },
                    { showErrorDialog = it }
                )
            }
        }
    }

    LaunchedEffect(currentMonth) {
        selectedEntryIds = emptySet()
        loadTimeEntries(currentMonth)
    }

    // Apply impersonation to the API client and reload entries when the target changes.
    // Skipped on the very first composition — the LaunchedEffect(currentMonth) above
    // already loads on initial show.
    var impersonationInitialized by remember { mutableStateOf(false) }
    LaunchedEffect(impersonatedUser) {
        if (!impersonationInitialized) {
            impersonationInitialized = true
            return@LaunchedEffect
        }
        redmineClient.setImpersonation(impersonatedUser?.login)
        selectedTimeEntry = null
        selectedEntryIds = emptySet()
        loadTimeEntries(currentMonth)
    }

    // Handle keyboard shortcuts
    DisposableEffect(Unit) {
        val callback: (KeyShortcut) -> Unit = { shortcut ->
            when (shortcut) {
                // Navigation shortcuts
                KeyShortcut.PreviousMonth -> showMonth(currentMonth.minusMonths(1))
                KeyShortcut.NextMonth -> showMonth(currentMonth.plusMonths(1))
                KeyShortcut.CurrentMonth -> showMonth(YearMonth.now())
                // Save/Cancel shortcuts - only handle if TimeEntryDetail is open
                KeyShortcut.Save,
                KeyShortcut.Cancel -> {
                } // Let TimeEntryDetail handle these
            }
        }
        KeyShortcutManager.setShortcutCallback(callback)

        onDispose {
            KeyShortcutManager.removeShortcutCallback(callback)
        }
    }

    // Surface update-check failures once per error-transition (avoids spamming on periodic checks).
    LaunchedEffect(updateState.error) {
        updateState.error?.let {
            notifier.warning(Strings["update_check_failed"])
            updateManager.clearError()
        }
    }

    // Load configuration to get theme preference
    val config = remember { ConfigurationManager.loadConfig() }
    var isDarkTheme by remember { mutableStateOf(config.isDarkTheme) }

    RedmineTimeTheme(darkTheme = isDarkTheme) {
        if (showConfigDialog) {
            ConfigurationDialog(
                redmineClient = redmineClient,
                onDismiss = { showConfigDialog = false },
                onConfigSaved = { redmineConfigChanged, languageChanged, themeChanged ->
                    // Set isGlobalLoading to true immediately to show the loading overlay for any change
                    if (redmineConfigChanged || languageChanged || themeChanged) {
                        isGlobalLoading = true
                    }
                    scope.launch {
                        notifier.success(Strings["configuration_saved"])
                        // Reload configuration to get updated preferences
                        val newConfig = ConfigurationManager.loadConfig()
                        isDarkTheme = newConfig.isDarkTheme
                        nonWorkingIsoDays = newConfig.nonWorkingIsoDays
                        dailyHours = newConfig.dailyHours
                        // Update the language state to trigger recomposition
                        currentLanguage = newConfig.language
                        // Propagate to the window title, which lives above App
                        onLanguageChanged(newConfig.language)

                        // Only reload data and increment configVersion if Redmine configuration changed
                        if (redmineConfigChanged) {
                            // Increment configVersion to trigger reloading of dropdowns
                            configVersion++
                            // Reload data with new configuration
                            loadTimeEntries(currentMonth)
                        } else {
                            // For language or theme changes, we don't need to reload data
                            // Just set isGlobalLoading back to false after a short delay to allow UI to update
                            kotlinx.coroutines.delay(300)
                            isGlobalLoading = false
                        }
                    }
                },
                onError = { notifier.error(Strings["error_saving_config"]) }
            )
        }

        // Update dialog
        if (updateState.showUpdateDialog) {
            UpdateDialog(
                updateInfo = updateState.availableUpdate,
                onDismiss = {
                    updateManager.dismissUpdateDialog()
                }
            )
        }

        if (showHelpDialog) {
            key(currentLanguage) {
                HelpDialog(onDismiss = { showHelpDialog = false })
            }
        }

        pendingFormLeave?.let { leave ->
            DiscardChangesDialog(
                onDiscard = {
                    pendingFormLeave = null
                    leave()
                },
                onDismiss = { pendingFormLeave = null }
            )
        }

        if (showAbsencesDialog) {
            AbsencesDialog(
                luccaClient = luccaClient,
                redmineClient = redmineClient,
                month = currentMonth,
                locale = currentLocale,
                impersonatedUser = impersonatedUser,
                onTimeEntriesChanged = { loadTimeEntries(currentMonth) },
                onDismiss = {
                    showAbsencesDialog = false
                    absenceMappingVersion++
                },
            )
        }

        Scaffold(
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.padding(8.dp)
                ) { data -> TypedSnackbar(data) }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier.fillMaxSize().padding(innerPadding)
            ) {
                // Top bar — user identity + live clock on the left, update/settings on the right.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        currentUser = currentUser,
                        impersonatedUser = impersonatedUser,
                        allUsers = allUsers,
                        onImpersonate = { target -> leaveForm(replacesForm = true) { impersonatedUser = target } },
                        locale = currentLocale,
                        languageKey = currentLanguage,
                    )
                    key(currentLanguage) {
                        ActionPill(
                            hasUpdate = updateState.availableUpdate != null,
                            onUpdateClick = {
                                if (updateState.availableUpdate != null) {
                                    updateManager.showUpdateDialog()
                                }
                            },
                            onAbsencesClick = { showAbsencesDialog = true },
                            onSettingsClick = { showConfigDialog = true },
                            onHelpClick = { showHelpDialog = true },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp).padding(bottom = 4.dp)
                ) {
                    // Weekly progress bars on the far left
                    // Use key parameter to force recomposition when language or non-working days change
                    key(currentLanguage, nonWorkingIsoDays) {
                        WeeklyProgressBars(
                            timeEntries = timeEntries,
                            currentMonth = currentMonth,
                            excludedIsoDays = nonWorkingIsoDays,
                            dailyHours = dailyHours,
                            selectedDate = selectedDate,
                            modifier = Modifier.padding(2.dp).focusProperties { canFocus = false },
                            onWeekClick = { weekInfo ->
                                selectedDate = weekInfo.startDate
                            }
                        )
                    }

                    // Left panel - Time entries list (wrapped in card)
                    Surface(
                        modifier = Modifier.weight(1.5f).fillMaxHeight().padding(4.dp)
                            .focusProperties { canFocus = false },
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 10.dp)) {
                            // Month navigation and total hours
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(
                                            onClick = {
                                                if (!isLoading && !isGlobalLoading) showMonth(currentMonth.minusMonths(1))
                                            },
                                            modifier = Modifier
                                                .size(32.dp)
                                                .alpha(if (isLoading || isGlobalLoading) 0.6f else 1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                                contentDescription = Strings["nav_previous"],
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        AnimatedContent(
                                            targetState = currentMonth,
                                            transitionSpec = {
                                                val forward = targetState > initialState
                                                val direction = if (forward) 1 else -1
                                                (slideInHorizontally(tween(280)) { it * direction } + fadeIn(tween(280))) togetherWith
                                                        (slideOutHorizontally(tween(280)) { -it * direction } + fadeOut(
                                                            tween(280)
                                                        ))
                                            },
                                            label = "monthLabel",
                                        ) { month ->
                                            Text(
                                                text = "${
                                                    LocaleNames.monthName(
                                                        month.monthValue,
                                                        currentLocale,
                                                        full = true
                                                    )
                                                } ${month.year}",
                                                style = MaterialTheme.typography.titleLarge
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                if (!isLoading && !isGlobalLoading) showMonth(currentMonth.plusMonths(1))
                                            },
                                            modifier = Modifier
                                                .size(32.dp)
                                                .alpha(if (isLoading || isGlobalLoading) 0.6f else 1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                contentDescription = Strings["nav_next"],
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                    // Use key parameter to force recomposition when language changes
                                    key(currentLanguage) {
                                        TextButton(
                                            onClick = {
                                                if (!isLoading && !isGlobalLoading) showMonth(YearMonth.now())
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                            modifier = Modifier
                                                .heightIn(min = 24.dp)
                                                .alpha(if (isLoading || isGlobalLoading) 0.6f else 1f)
                                        ) {
                                            Text(
                                                text = Strings["today_shortcut"],
                                                style = MaterialTheme.typography.labelLarge,
                                            )
                                        }
                                    }
                                    // Use key parameter to force recomposition when language changes
                                    key(currentLanguage) {
                                        Text(
                                            text = Strings["nav_help"],
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = Strings["total_hours"],
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = totalHours.format(),
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }

                                // Monthly progress indicator
                                // Capped below 100 so an unfinished month never reads as complete.
                                val completionPercentage = when {
                                    isCompleted -> 100f
                                    expectedHours > Hours.ZERO -> totalHours.percentOf(expectedHours).coerceAtMost(99.9f)
                                    else -> 0f
                                }

                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = Strings["monthly_progress"],
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        Text(
                                            text = if (isCompleted) {
                                                Strings["month_completed"]
                                            } else {
                                                Strings["completion_percentage"].format(completionPercentage)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isCompleted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
                                        )
                                    }

                                    LinearProgressIndicator(
                                        progress = { completionPercentage / 100 },
                                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).height(6.dp),
                                        color = if (isCompleted) MaterialTheme.colorScheme.secondary
                                        else MaterialTheme.colorScheme.primary,
                                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                        drawStopIndicator = {},
                                    )

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${Strings["working_days"]} $effectiveDays",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "${Strings["expected_hours"]} ${expectedHours.format()}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    if (expectedHours > totalHours) {
                                        val remainingHours = expectedHours - totalHours
                                        Text(
                                            text = Strings["hours_remaining"].format(remainingHours.format()),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(top = 2.dp)
                                        )
                                    }
                                }
                            }

                            BulkActionBar(
                                count = selectedEntryIds.size,
                                onClear = { selectedEntryIds = emptySet() },
                                onEdit = { showBulkEditDialog = true },
                                onDelete = { showBulkDeleteConfirm = true },
                            )

                            Crossfade(
                                targetState = isLoading && !isGlobalLoading && deletingEntryId == null,
                                animationSpec = tween(220),
                                label = "loadingCrossfade",
                            ) { showLoading ->
                                if (showLoading) {
                                    TimeEntriesListSkeleton(modifier = Modifier.fillMaxSize())
                                } else {
                                    // dailyHours is in the key because DateHeader reads it from config, not from a parameter.
                                    // The entries* values rebuild the list when a reload replaces every row.
                                    key(currentLanguage, dailyHours, entriesMonth, entriesUser, entriesConfigVersion) {
                                        TimeEntriesList(
                                            timeEntries = timeEntries,
                                            selectedTimeEntry = selectedTimeEntry,
                                            onTimeEntrySelected = { entry ->
                                                if (entry != selectedTimeEntry) {
                                                    leaveForm(replacesForm = true) { selectedTimeEntry = entry }
                                                }
                                            },
                                            onDelete = { entry -> deleteTimeEntry(entry) },
                                            onDuplicate = { entry, target -> duplicateTimeEntry(entry, target) },
                                            onCopyToForm = { entry ->
                                                leaveForm(replacesForm = true) {
                                                    selectedTimeEntry = null
                                                    formCopySource = entry
                                                }
                                            },
                                            selectedEntryIds = selectedEntryIds,
                                            onToggleSelect = { entry ->
                                                entry.id?.let { id ->
                                                    selectedEntryIds = if (id in selectedEntryIds) {
                                                        selectedEntryIds - id
                                                    } else {
                                                        selectedEntryIds + id
                                                    }
                                                }
                                            },
                                            deletingEntryId = deletingEntryId,
                                            locale = currentLocale,
                                            selectedDate = selectedDate,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    // Right panel - Time entry details (wrapped in card)
                    Surface(
                        modifier = Modifier.weight(1.3f).fillMaxHeight().padding(4.dp),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        // Use key parameter to force recomposition when language changes
                        key(currentLanguage) {
                            TimeEntryDetail(
                                timeEntry = selectedTimeEntry,
                                redmineClient = redmineClient,
                                onSave = { updatedEntry ->
                                    val showError: (Exception) -> Unit = { e ->
                                        handleException(
                                            e,
                                            notifier,
                                            { errorDialogMessage = it },
                                            { errorDialogDetails = it },
                                            { showErrorDialog = it }
                                        )
                                    }
                                    val savedEntry = try {
                                        if (updatedEntry.id == null) {
                                            redmineClient.createTimeEntry(updatedEntry)
                                        } else {
                                            redmineClient.updateTimeEntry(updatedEntry)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        showError(e)
                                        null
                                    } ?: return@TimeEntryDetail

                                    val previousTotal = totalHours
                                    // A failed refresh must still clear the form: the entry is saved,
                                    // and saving the form again would create a duplicate.
                                    val refreshed = try {
                                        timeEntries = redmineClient.getTimeEntriesForMonth(
                                            currentMonth.year,
                                            currentMonth.monthValue
                                        )
                                        true
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        showError(e)
                                        false
                                    }
                                    // Otherwise the list keeps the entry's old row, which a later save would write back.
                                    if (!refreshed) timeEntries = timeEntries.withSavedEntry(savedEntry, currentMonth)
                                    // Only a refreshed row holds the hours Redmine kept once it capped the day.
                                    val createdEntry = if (updatedEntry.id == null && refreshed) {
                                        timeEntries.firstOrNull { it.id == savedEntry.id }
                                    } else {
                                        null
                                    }
                                    selectedDate = createdEntry?.date
                                        ?: computeFirstIncompleteDate(currentMonth, timeEntries, nonWorkingIsoDays)
                                    val message = if (updatedEntry.id == null)
                                        Strings["entry_created"]
                                    else
                                        Strings["entry_updated"]
                                    selectedTimeEntry = createdEntry
                                    notifier.success(message)

                                    // Fire confetti when this save flips the month from incomplete to complete
                                    if (refreshed) celebrateIfMonthJustCompleted(previousTotal)

                                    // Trigger focus back to Date field for next entry
                                    focusRequestKey++
                                },
                                onCancel = {
                                    selectedTimeEntry = null
                                    // Trigger focus back to Date field when cancelling entry
                                    focusRequestKey++
                                },
                                locale = currentLocale,
                                configVersion = configVersion,
                                impersonationKey = impersonatedUser?.login,
                                isGlobalLoading = isGlobalLoading,
                                focusRequestKey = focusRequestKey,
                                initialDate = selectedDate,
                                loggedEntries = if (entriesUser == impersonatedUser) timeEntries else emptyList(),
                                dailyHours = dailyHours,
                                nonWorkingIsoDays = nonWorkingIsoDays,
                                entriesMonth = entriesMonth.takeIf { entriesUser == impersonatedUser },
                                onEntrySelected = { selectedTimeEntry = it },
                                onChangesStateChanged = { formHasChanges = it },
                                onMonthRequested = { month ->
                                    if (month == currentMonth) loadTimeEntries(month) else currentMonth = month
                                },
                                copySource = formCopySource,
                                onCopyApplied = { formCopySource = null },
                                isCopyingDay = isCopyingDay,
                                absenceIssueIds = absenceIssueIds,
                                onCopyDay = { copyDay(it) },
                                onError = { notifier.error(it) }
                            )
                        }
                    }
                }
            }

            // Show loading overlay when reloading after configuration changes
            if (isGlobalLoading) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .semantics { contentDescription = "Global Loading Indicator" },
                    color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            tonalElevation = 4.dp,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(48.dp),
                                    strokeWidth = 4.dp,
                                )
                                Text(
                                    text = Strings["loading"],
                                    style = MaterialTheme.typography.titleLarge,
                                )
                            }
                        }
                    }
                }
            }

            // Festive overlay when the month is fully filled in.
            key(currentLanguage) {
                ConfettiOverlay(
                    triggerKey = confettiTrigger,
                    title = Strings["month_completed_celebration_title"],
                    subtitle = Strings["month_completed_celebration_subtitle"],
                    modifier = Modifier.padding(innerPadding),
                )
            }
        }

        // Show error dialog when needed
        if (showErrorDialog) {
            ErrorDialog(
                errorMessage = errorDialogMessage,
                technicalDetails = errorDialogDetails,
                onDismiss = { showErrorDialog = false }
            )
        }

        if (showBulkDeleteConfirm) {
            ConfirmDialog(
                title = Strings["bulk_delete_title"],
                message = Strings["bulk_delete_message"].format(selectedEntryIds.size),
                confirmLabel = Strings["confirm_delete_yes"],
                dismissLabel = Strings["confirm_delete_no"],
                destructive = true,
                onConfirm = {
                    showBulkDeleteConfirm = false
                    bulkDeleteSelected()
                },
                onDismiss = { showBulkDeleteConfirm = false },
            )
        }

        if (showBulkEditDialog) {
            val selectedEntries = remember(timeEntries, selectedEntryIds) {
                timeEntries.filter { it.id != null && it.id in selectedEntryIds }
            }
            BulkEditDialog(
                selectedEntries = selectedEntries,
                redmineClient = redmineClient,
                onDismiss = { showBulkEditDialog = false },
                onApply = { newProject, newActivity, newIssue, newHours, newComments ->
                    showBulkEditDialog = false
                    bulkUpdateSelected(newProject, newActivity, newIssue, newHours, newComments)
                },
            )
        }
    }
}

// TimeEntriesList and TimeEntryItem moved to com.ps.redmine.components.TimeEntriesList

@Composable
fun TimeEntryDetail(
    timeEntry: TimeEntry?,
    redmineClient: RedmineClientInterface,
    onSave: suspend (TimeEntry) -> Unit,
    onCancel: () -> Unit = {},
    locale: Locale = Locale.getDefault(),
    configVersion: Int = 0,
    impersonationKey: String? = null,
    isGlobalLoading: Boolean = false,
    focusRequestKey: Int = 0,
    initialDate: kotlinx.datetime.LocalDate,
    loggedEntries: List<TimeEntry> = emptyList(),
    dailyHours: Hours = WorkHours.DAILY_STANDARD_HOURS,
    nonWorkingIsoDays: Set<Int> = emptySet(),
    entriesMonth: YearMonth? = null,
    onEntrySelected: (TimeEntry?) -> Unit = {},
    onChangesStateChanged: (Boolean) -> Unit = {},
    onMonthRequested: (YearMonth) -> Unit = {},
    copySource: TimeEntry? = null,
    onCopyApplied: () -> Unit = {},
    isCopyingDay: Boolean = false,
    absenceIssueIds: Set<Int> = emptySet(),
    onCopyDay: (DayCopy) -> Unit = {},
    onError: (String) -> Unit = {}
) {
    // Set just before leaving an entry for a day without one: the new-entry form must open on
    // that day, not on initialDate. Cleared once the form has switched.
    var carriedDate by remember { mutableStateOf<LocalDate?>(null) }
    LaunchedEffect(timeEntry) { carriedDate = null }
    // initialDate is deliberately NOT a remember key: it is recomputed by every background
    // reload, and re-keying would discard the user's own pick regardless of the guard below.
    var date by remember(timeEntry) {
        mutableStateOf(
            timeEntry?.date ?: carriedDate ?: initialDate
        )
    }
    // Also re-keyed on focusRequestKey, which the parent bumps after a save, a cancel or a month
    // change from the list: the date must then follow the recomputed initialDate again.
    var dateTouched by remember(timeEntry, focusRequestKey) { mutableStateOf(timeEntry == null && carriedDate != null) }
    // Keep date in sync with selected initialDate when creating a new entry
    LaunchedEffect(initialDate, timeEntry, focusRequestKey) {
        if (timeEntry == null && !dateTouched) {
            date = initialDate
        }
    }
    var hours by remember(timeEntry) {
        mutableStateOf(timeEntry?.hours?.toString() ?: "")
    }
    val parsedHours = remember(hours) { Hours.parse(hours) }
    var comments by remember(timeEntry) {
        mutableStateOf(timeEntry?.comments ?: "")
    }
    var selectedProject by remember {
        mutableStateOf<Project?>(null)
    }
    var selectedActivity by remember {
        mutableStateOf<Activity?>(null)
    }
    var selectedIssue by remember {
        mutableStateOf(timeEntry?.issue)
    }
    var projects by remember { mutableStateOf<List<Project>>(emptyList()) }
    // projects only lists those with open issues: an entry or a copy from another project
    // adds it, until the user picks a different one.
    val projectChoices = remember(projects, selectedProject) {
        val current = selectedProject
        if (current == null || projects.any { it.id == current.id }) projects else projects + current
    }
    var activities by remember { mutableStateOf<List<Activity>>(emptyList()) }
    var activitiesProjectId by remember { mutableStateOf<Int?>(null) }
    var issues by remember { mutableStateOf<List<Issue>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var isLoadingIssues by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var showCancelConfirmation by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    // Outside the loaded month the day's entries, and so its room, are unknown.
    val dayIsLoaded = YearMonth(date.year, date.month) == entriesMonth
    val dayEntries = loggedEntries.filter { it.date == date }
    // Redmine keeps nothing of an entry added to a full day, so no new one is offered there.
    val dayIsFull = dayIsLoaded && WorkHours.isDayFull(dayEntries.sumOfHours { it.hours }, dailyHours)
    val lastDayCopy = remember(date, loggedEntries, entriesMonth, absenceIssueIds, nonWorkingIsoDays, dailyHours) {
        if (!dayIsLoaded) null
        else planDayCopy(date, loggedEntries, absenceIssueIds, nonWorkingIsoDays, dailyHours)
    }

    // Check if the form is valid and not in a loading state
    val isValid =
        remember(selectedProject, selectedActivity, hours, dailyHours, selectedIssue, comments, isLoading, isGlobalLoading, timeEntry, dayIsFull, isCopyingDay) {
            val hasProject = selectedProject != null
            val hasActivity = selectedActivity != null
            val hasHours = parsedHours != null && parsedHours > Hours.ZERO && parsedHours <= dailyHours
            val hasIssue = selectedIssue != null
            val hasComments = comments.isNotEmpty()
            val notLoading = !isLoading && !isGlobalLoading

            val roomForNewEntry = timeEntry != null || !dayIsFull

            hasProject && hasActivity && hasHours && hasIssue && hasComments && notLoading && roomForNewEntry && !isCopyingDay
        }

    val hasChanges = remember(timeEntry, hours, comments, selectedProject, selectedActivity, date, selectedIssue) {
        if (timeEntry == null) {
            hours.isNotEmpty() || comments.isNotEmpty() || selectedProject != null || selectedActivity != null || selectedIssue != null
        } else {
            // A null selection is one not restored yet (its list is still loading): the
            // dropdowns cannot be cleared, so it is never an edit.
            // The field shows hours rounded to two decimals: 1h20 (1.3333 h) reads back as 1.33.
            parsedHours != Hours.parse(timeEntry.hours.toString()) ||
                    comments != (timeEntry.comments ?: "") ||
                    selectedProject.let { it != null && it.id != timeEntry.project.id } ||
                    selectedActivity.let { it != null && it.id != timeEntry.activity.id } ||
                    selectedIssue.let { it != null && it.id != timeEntry.issue.id } ||
                    date != timeEntry.date
        }
    }
    SideEffect { onChangesStateChanged(hasChanges) }
    val isFilledNewEntry = timeEntry == null && hasChanges
    // An untouched new-entry form flags no missing field: nothing has been left out yet.
    val showMissingFields = timeEntry != null || hasChanges

    fun saveEntry() {
        if (!isValid || isSaving || isGlobalLoading) {
            return
        }

        val project = selectedProject ?: return
        val activity = selectedActivity ?: return
        val issue = selectedIssue ?: return

        // Set synchronously: onSave suspends, so the flag must already be visible to the
        // guards above by the time a second Ctrl+S is dispatched.
        isSaving = true
        val timeEntryToSave = TimeEntry(
            id = timeEntry?.id,
            date = date,
            hours = parsedHours ?: Hours.ZERO,
            project = project,
            issue = issue,
            activity = activity,
            comments = comments
        )
        scope.launch {
            try {
                onSave(timeEntryToSave)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // onSave handles its own exceptions; this is a defensive
                // fallback for unexpected synchronous errors
                onError(e.message ?: Strings["error_dialog_message"])
            } finally {
                isSaving = false
            }
        }
    }

    fun resetAndCancel() {
        date = initialDate
        dateTouched = false
        hours = ""
        comments = ""
        selectedProject = null
        selectedActivity = null
        selectedIssue = null
        onCancel()
    }

    fun handleCancel() {
        if (hasChanges) {
            showCancelConfirmation = true
        } else {
            resetAndCancel()
        }
    }

    fun openNewEntry(day: LocalDate) {
        if (timeEntry == null) {
            date = day
            dateTouched = true
        } else {
            carriedDate = day
            onEntrySelected(null)
        }
    }

    fun showDay(day: LocalDate, preferredIssueId: Int? = selectedIssue?.id) {
        val candidates = loggedEntries.filter { it.date == day }
        val dayEntry = candidates.firstOrNull { it.issue.id == preferredIssueId } ?: candidates.firstOrNull()
        if (dayEntry != null) onEntrySelected(dayEntry) else openNewEntry(day)
    }

    // A day outside the list's month, with the issue to prefer, until that month's entries arrive.
    var awaitedDay by remember { mutableStateOf<Pair<LocalDate, Int?>?>(null) }
    LaunchedEffect(entriesMonth, loggedEntries) {
        val (day, preferredIssueId) = awaitedDay ?: return@LaunchedEffect
        if (entriesMonth != YearMonth(day.year, day.month)) return@LaunchedEffect
        awaitedDay = null
        // Anything typed while the month loaded wins over the day's existing entries.
        if (date == day && timeEntry == null && !isFilledNewEntry) showDay(day, preferredIssueId)
    }

    var pendingSwitch by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun switchForm(replacesForm: Boolean, switch: () -> Unit) {
        if (replacesForm && hasChanges) {
            pendingSwitch = switch
        } else {
            switch()
        }
    }

    fun selectDay(day: LocalDate) {
        if (day == date) return
        val month = YearMonth(day.year, day.month)
        if (isFilledNewEntry) {
            // A new entry being filled in (or copied) moves to that day; the navigator lists the day's entries.
            openNewEntry(day)
            if (month != entriesMonth) onMonthRequested(month)
        } else if (month == entriesMonth) {
            switchForm(timeEntry != null) { showDay(day) }
        } else {
            switchForm(timeEntry != null) {
                awaitedDay = day to selectedIssue?.id
                openNewEntry(day)
                onMonthRequested(month)
            }
        }
    }

    // The day's entries in list order, followed by a new entry on that day.
    val dayPosition = if (timeEntry == null) {
        dayEntries.size.takeIf { dayIsLoaded }
    } else {
        dayEntries.indexOfFirst { it.id == timeEntry.id }.takeIf { it >= 0 }
    }

    fun showDayPosition(position: Int) {
        val day = date
        switchForm(replacesForm = true) {
            dayEntries.getOrNull(position)?.let(onEntrySelected) ?: openNewEntry(day)
        }
    }

    // Load projects
    // Reloads on a configuration change and on an impersonation change — project visibility
    // differs per user, so the dropdowns must not keep the previous user's list.
    LaunchedEffect(redmineClient, configVersion, impersonationKey) {
        isLoading = true
        try {
            // Get projects that have open issues only
            projects = redmineClient.getProjectsWithOpenIssues()
            // Activities will be loaded when a project is selected
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(Strings["error_loading_projects"])
        } finally {
            isLoading = false
        }
    }

    // Load activities and issues when project changes
    LaunchedEffect(selectedProject) {
        val project = selectedProject
        if (project != null) {
            isLoadingIssues = true
            try {
                // Load activities for the selected project
                activities = redmineClient.getActivitiesForProject(project.id)

                // Load issues for the selected project
                issues = redmineClient.getIssues(project.id)
                activitiesProjectId = project.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(Strings["error_loading_issues_activities"])
                issues = emptyList()
                activities = emptyList()
                activitiesProjectId = project.id
            } finally {
                isLoadingIssues = false
            }
        } else {
            issues = emptyList()
            activities = emptyList()
            selectedIssue = null
            selectedActivity = null
        }
    }

    // Update selections when timeEntry changes or lists are loaded
    LaunchedEffect(timeEntry, projects) {
        if (timeEntry != null && projects.isNotEmpty()) {
            // Always update all fields when a time entry is selected
            selectedProject = projects.find { it.id == timeEntry.project.id } ?: timeEntry.project
            selectedIssue = timeEntry.issue
            // Note: hours and comments are already handled by remember(timeEntry) above
        } else if (timeEntry == null) {
            // Clear selections when no time entry is selected
            selectedProject = null
            selectedIssue = null
            selectedActivity = null
        }
    }

    // Update activity selection when activities list changes or timeEntry changes
    LaunchedEffect(activities, timeEntry) {
        if (timeEntry != null && activities.isNotEmpty()) {
            selectedActivity = activities.find { it.id == timeEntry.activity.id }
        } else if (timeEntry == null) {
            selectedActivity = selectedActivity?.let { current -> activities.find { it.id == current.id } }
        }
    }

    // A copy from the list fills the new-entry form once, then is handed back so that it never applies again.
    LaunchedEffect(copySource, projects, timeEntry) {
        val source = copySource ?: return@LaunchedEffect
        if (timeEntry != null) {
            onCopyApplied()
            return@LaunchedEffect
        }
        if (projects.isEmpty()) return@LaunchedEffect
        hours = source.hours.toString()
        comments = source.comments ?: ""
        selectedProject = projects.find { it.id == source.project.id } ?: source.project
        selectedIssue = source.issue
        selectedActivity = activities.find { it.id == source.activity.id } ?: source.activity
        onCopyApplied()
    }

    pendingSwitch?.let { switch ->
        DiscardChangesDialog(
            onDiscard = {
                pendingSwitch = null
                switch()
            },
            onDismiss = { pendingSwitch = null }
        )
    }

    if (showCancelConfirmation) {
        DiscardChangesDialog(
            onDiscard = {
                showCancelConfirmation = false
                resetAndCancel()
            },
            onDismiss = { showCancelConfirmation = false }
        )
    }

    val shortcutHandler = Modifier.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false

        when {
            event.isSaveShortcut() && isValid && !isLoading && !isSaving && !isGlobalLoading -> {
                saveEntry()
                true
            }

            event.key == Key.Escape -> {
                if (!isGlobalLoading) {
                    handleCancel()
                    true
                } else false
            }

            else -> false
        }
    }

    // Make the right pane scrollable with a visible scrollbar so the bottom action button is always reachable on small heights
    val scrollState = rememberScrollState()

    // Ensure the Date field is the first to receive focus in the right pane
    val dateFocusRequester = remember { FocusRequester() }
    LaunchedEffect(timeEntry, isGlobalLoading, focusRequestKey) {
        if (!isGlobalLoading) {
            // Defer to give Compose time to lay out the node tree, then request focus
            dateFocusRequester.requestFocus()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .verticalScroll(scrollState)
                .then(shortcutHandler)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (timeEntry == null) Strings["add_time_entry"] else Strings["edit_time_entry"],
                    style = MaterialTheme.typography.titleLarge
                )
                Button(
                    onClick = { handleCancel() },
                    enabled = !isLoading && !isSaving && !isGlobalLoading
                ) {
                    Text(Strings["cancel_shortcut"])
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Date picker and Today button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DatePicker(
                    selectedDate = date,
                    onDateSelected = { selectDay(it) },
                    modifier = Modifier.width(200.dp).heightIn(min = 48.dp).focusRequester(dateFocusRequester),
                    locale = locale,
                    enabled = !isLoading && !isSaving && !isGlobalLoading,
                    nonWorkingIsoDays = nonWorkingIsoDays
                )

                TextButton(
                    onClick = { selectDay(today) },
                    enabled = !isLoading && !isSaving && !isGlobalLoading
                ) {
                    Text(Strings["today"])
                }
            }

            if (dayPosition != null) {
                DayEntriesNavigator(
                    position = dayPosition,
                    count = dayEntries.size,
                    canAddEntry = !dayIsFull,
                    enabled = !isLoading && !isSaving && !isGlobalLoading,
                    onPosition = { showDayPosition(it) },
                    dayCopy = lastDayCopy,
                    copyEnabled = !isLoading && !isSaving && !isGlobalLoading && !isCopyingDay,
                    onCopyDay = { lastDayCopy?.let(onCopyDay) },
                    locale = locale,
                )
            } else {
                Spacer(modifier = Modifier.height(ButtonDefaults.MinHeight))
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Project dropdown
            Column(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                SearchableDropdown(
                    items = projectChoices,
                    selectedItem = selectedProject,
                    onItemSelected = { project: Project ->
                        selectedProject = project
                        selectedIssue = null  // Reset only issue selection
                    },
                    itemText = { project: Project -> project.name },
                    label = { Text(Strings["project_label"]) },
                    isError = showMissingFields && !isLoading && projects.isNotEmpty() && selectedProject == null,
                    enabled = !isLoading && !isGlobalLoading,
                    isLoading = isLoading,
                    noItemsText = Strings["no_projects"]
                )
                if (!isLoading && projects.isEmpty()) {
                    Text(
                        text = Strings["no_projects"],
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Issue dropdown
            Column(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                SearchableDropdown(
                    items = issues,
                    selectedItem = selectedIssue,
                    onItemSelected = { issue: Issue ->
                        selectedIssue = issue
                    },
                    itemText = { issue: Issue -> "#${issue.id} - ${issue.subject}" },
                    label = { Text(Strings["issue_label"]) },
                    placeholder = { Text(Strings["select_issue_placeholder"]) },
                    isError = showMissingFields && !isLoading && issues.isNotEmpty() && selectedIssue == null,
                    enabled = !isLoading && !isGlobalLoading,
                    isLoading = isLoadingIssues,
                    noItemsText = Strings["no_issues_available"]
                )
                when {
                    isLoadingIssues -> {
                        val project = selectedProject
                        Text(
                            text = if (project != null)
                                Strings["loading_issues_for_project"].format(project.name)
                            else
                                Strings["loading_issues"],
                            color = MaterialTheme.colorScheme.secondary,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                        )
                    }

                    selectedProject == null -> {
                        Text(
                            text = Strings["select_project_first"],
                            color = MaterialTheme.colorScheme.secondary,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                        )
                    }

                    issues.isEmpty() -> {
                        // Snapshot state values once so the branch body sees a consistent view
                        val currentIssue = selectedIssue
                        val project = selectedProject
                        val text = when {
                            currentIssue != null -> Strings["showing_issue"].format(currentIssue.id)
                            project != null -> Strings["no_issues_for_project"].format(project.name)
                            else -> Strings["no_issues_available"]
                        }
                        Text(
                            text = text,
                            color = if (currentIssue != null) MaterialTheme.colorScheme.secondary
                            else MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Activity dropdown
            Column(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                SearchableDropdown(
                    items = activities,
                    selectedItem = selectedActivity,
                    onItemSelected = { activity: Activity ->
                        selectedActivity = activity
                    },
                    itemText = { activity: Activity -> activity.name },
                    label = { Text(Strings["activity_label"]) },
                    isError = showMissingFields && !isLoading && activities.isNotEmpty() && selectedActivity == null,
                    enabled = !isLoading && !isGlobalLoading,
                    isLoading = isLoading,
                    noItemsText = Strings["no_activities"]
                )
                if (selectedProject.let { it != null && it.id == activitiesProjectId } && activities.isEmpty()) {
                    Text(
                        text = Strings["no_activities"],
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Hours
            Column(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                val otherHours = loggedEntries
                    .filter { it.date == date && it.id != timeEntry?.id }
                    .sumOfHours { it.hours }
                val remainingHours = (dailyHours - otherHours).coerceAtLeast(Hours.ZERO).roundedDownToHundredths()
                val hoursError = when {
                    hours.isEmpty() -> null
                    parsedHours == null -> Strings["invalid_number"]
                    parsedHours <= Hours.ZERO -> Strings["hours_must_be_positive"]
                    parsedHours > dailyHours -> Strings["hours_max_value"].format(dailyHours.format())
                    else -> null
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = hours,
                        onValueChange = { input: String ->
                            if (input.isEmpty() || input.matches(Hours.INPUT_REGEX)) {
                                hours = input
                            }
                        },
                        modifier = Modifier.width(200.dp).heightIn(min = 48.dp).then(shortcutHandler),
                        label = { Text(Strings["hours_label"]) },
                        isError = hoursError != null,
                        singleLine = true,
                        enabled = !isLoading && !isGlobalLoading,
                        trailingIcon = {
                            if (hours.isNotEmpty()) {
                                IconButton(
                                    onClick = { hours = "" },
                                    enabled = !isLoading && !isGlobalLoading
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Clear,
                                        contentDescription = Strings["clear_button_description"],
                                    )
                                }
                            }
                        }
                    )

                    TextButton(
                        onClick = { hours = remainingHours.format() },
                        enabled = !isLoading && !isGlobalLoading && remainingHours > Hours.ZERO
                    ) {
                        Text(
                            if (otherHours == Hours.ZERO) {
                                Strings["full_day"]
                            } else {
                                Strings["rest_of_day"].format(formatHours(remainingHours, locale))
                            }
                        )
                    }
                }

                val keptHours = parsedHours?.let { WorkHours.hoursKept(it, otherHours, dailyHours) }
                when {
                    hoursError != null -> Text(
                        text = hoursError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )

                    timeEntry == null && dayIsFull -> Text(
                        text = Strings["day_full_no_new_entry"],
                        color = Tone.Warning.contentColor(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )

                    parsedHours != null && keptHours != null && keptHours < parsedHours -> Text(
                        text = if (keptHours == Hours.ZERO) {
                            Strings["hours_day_full"]
                        } else {
                            Strings["hours_capped_by_day"]
                                .format(formatHours(keptHours, locale), formatHours(dailyHours, locale))
                        },
                        color = Tone.Warning.contentColor(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )

                    otherHours > Hours.ZERO -> Text(
                        text = Strings["hours_other_entries"]
                            .format(formatHours(otherHours, locale), formatHours(dailyHours, locale)),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Comments
            Column(modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp)) {
                OutlinedTextField(
                    value = comments,
                    onValueChange = { newValue: String ->
                        if (newValue.length <= 255) {
                            comments = newValue
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp).then(shortcutHandler),
                    label = { Text(Strings["comments_label"]) },
                    minLines = 5,
                    enabled = !isLoading && !isGlobalLoading,
                    isError = showMissingFields && !isLoading && comments.isEmpty(),
                    trailingIcon = if (comments.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = { comments = "" },
                                enabled = !isLoading && !isGlobalLoading
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = Strings["clear_button_description"],
                                )
                            }
                        }
                    } else null
                )

                if (showMissingFields && !isLoading && comments.isEmpty()) {
                    Text(
                        text = Strings["comments_required"],
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Text(
                        text = Strings["char_count"].format(comments.length),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (comments.length > 240) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Keyboard shortcuts help
                Text(
                    text = Strings["keyboard_shortcuts"],
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(
                    onClick = { saveEntry() },
                    enabled = isValid && !isLoading && !isSaving && !isGlobalLoading
                ) {
                    SaveButtonContent(
                        if (timeEntry?.id == null) Strings["add_entry"] else Strings["update_entry"],
                        busy = isSaving
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }

        VerticalScrollbar(
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            adapter = rememberScrollbarAdapter(scrollState)
        )
    }
}

@Composable
private fun DiscardChangesDialog(onDiscard: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Strings["discard_changes_title"], modifier = Modifier.heightIn(min = 24.dp)) },
        text = { Text(Strings["discard_changes_message"], modifier = Modifier.heightIn(min = 24.dp)) },
        confirmButton = {
            TextButton(onClick = onDiscard) {
                Text(Strings["discard"])
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(Strings["continue_editing"])
            }
        }
    )
}

// Position count is a new entry on that day, after its count existing entries.
@Composable
private fun DayEntriesNavigator(
    position: Int,
    count: Int,
    canAddEntry: Boolean,
    enabled: Boolean,
    onPosition: (Int) -> Unit,
    dayCopy: DayCopy?,
    copyEnabled: Boolean,
    onCopyDay: () -> Unit,
    locale: Locale,
) {
    val isNew = position == count
    // Fixed to the button's height so that the form below never moves when the button hides.
    Row(
        modifier = Modifier.fillMaxWidth().height(ButtonDefaults.MinHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // The label alone gives way to the button: only it is weighted in this group.
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { onPosition(position - 1) },
                enabled = enabled && position > 0,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = Strings["previous_day_entry"],
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = when {
                    count == 0 -> Strings["day_no_entries"]
                    isNew -> Strings["day_new_entry_position"].format(count)
                    else -> Strings["day_entry_position"].format(position + 1, count)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            IconButton(
                onClick = { onPosition(position + 1) },
                enabled = enabled && position < count - 1,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = Strings["next_day_entry"],
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (!isNew) {
            TextButton(onClick = { onPosition(count) }, enabled = enabled && canAddEntry) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(Strings["new_entry_same_day"])
            }
        } else if (dayCopy != null) {
            CopyLastDayButton(dayCopy, enabled = copyEnabled, onClick = onCopyDay, locale = locale)
        }
    }
}

@Composable
private fun CopyLastDayButton(copy: DayCopy, enabled: Boolean, onClick: () -> Unit, locale: Locale) {
    val source = copy.sourceDate
    val hours = formatHours(copy.hours, locale)
    val tooltip = if (copy.entries.size == 1) {
        Strings["copy_last_day_tooltip_one"].format(DateFormatter.formatFull(source, locale), hours)
    } else {
        Strings["copy_last_day_tooltip_many"].format(DateFormatter.formatFull(source, locale), copy.entries.size, hours)
    }
    TooltipArea(
        tooltip = {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = MaterialTheme.shapes.small,
                tonalElevation = 2.dp,
                shadowElevation = 4.dp,
            ) {
                Text(
                    text = tooltip,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        },
        delayMillis = 500,
    ) {
        TextButton(onClick = onClick, enabled = enabled) {
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                Strings["copy_last_day"].format(
                    "${LocaleNames.weekdayName(source.dayOfWeek.isoDayNumber, locale, full = false)} ${source.day}",
                    hours,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SaveButtonContent(label: String, busy: Boolean) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp
            )
        }
        Text(label)
    }
}

fun main() {
    // An exception escaping a LaunchedEffect cancels the Recomposer's effect job, which stops
    // recomposition for the whole window while Swing keeps repainting the last frame — the app
    // just looks frozen. Record it so that failure mode is never silent again.
    //
    // stderr alone is not enough: the packaged installers launch through jpackage (javaw on
    // Windows) with no console attached, so a user hitting this would have nothing to send back.
    // Append to a crash log as well, which is reachable from any build.
    Thread.setDefaultUncaughtExceptionHandler { thread, e ->
        System.err.println("Uncaught exception on thread ${thread.name}")
        e.printStackTrace()
        runCatching {
            val log = File(File(System.getProperty("user.home"), ".redmine-time"), "crash.log")
            log.parentFile?.mkdirs()
            PrintWriter(FileWriter(log, true)).use { out ->
                out.println("=== ${java.time.LocalDateTime.now()} — thread ${thread.name} ===")
                e.printStackTrace(out)
            }
        }
    }

    // Load configuration
    val config = ConfigurationManager.loadConfig()

    // Set default locale based on language configuration
    val locale = when (config.language.lowercase()) {
        "en" -> Locale.ENGLISH
        else -> Locale.FRENCH
    }
    Locale.setDefault(locale)

    // Update Strings with the configured language
    Strings.updateLanguage(config.language)

    // Started outside application { } so that recomposing it — which the observable window
    // title below now causes on a language change — cannot re-enter startKoin.
    startKoin {
        properties(
            mapOf(
                "redmine.uri" to config.redmineUri,
                "redmine.apiKey" to config.apiKey
            )
        )
        modules(appModule)
    }

    application {
        val redmineClient = koinInject<RedmineClientInterface>()
        val luccaClient = koinInject<LuccaClient>()

        // The window title lives outside App, so it needs its own language state to follow
        var language by remember { mutableStateOf(config.language) }

        fun quit() {
            // Close the RedmineClient to release resources
            redmineClient.close()
            luccaClient.close()
            JcefRuntime.shutdown()
            exitApplication()
        }

        // Without a handler, Cmd+Q on macOS exits the JVM directly and skips the cleanup above.
        DisposableEffect(Unit) {
            val desktop = if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().takeIf { it.isSupported(Desktop.Action.APP_QUIT_HANDLER) }
            } else {
                null
            }
            desktop?.setQuitHandler { _, response ->
                response.cancelQuit()
                quit()
            }
            onDispose { desktop?.setQuitHandler(null) }
        }

        Window(
            onCloseRequest = ::quit,
            title = remember(language) { Strings["window_title"] },
            icon = painterResource(Res.drawable.app_icon),
            onKeyEvent = KeyShortcutManager::handleKeyEvent,
            state = rememberWindowState(width = 1100.dp, height = 900.dp),
        ) {
            App(redmineClient, onLanguageChanged = { language = it })
        }
    }
}

// Shared by both top bar pills so they line up whatever their content: avatar, plain text or buttons.
private val TopBarPillHeight = 40.dp

@Composable
private fun StatusPill(
    currentUser: User?,
    impersonatedUser: User?,
    allUsers: List<User>,
    onImpersonate: (User?) -> Unit,
    locale: Locale,
    languageKey: String,
) {
    // Ticked here rather than in App: read from the Scaffold content lambda it would
    // invalidate that whole scope. The pill only renders minutes, so tick on the minute.
    var clockNow by remember { mutableStateOf(nowLocalDateTime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L - (clockNow.second * 1000L + clockNow.nanosecond / 1_000_000L))
            clockNow = nowLocalDateTime()
        }
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Row(
            modifier = Modifier.height(TopBarPillHeight).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            currentUser?.let { real ->
                val displayed = impersonatedUser ?: real
                val isAdminWithUsers = real.admin && allUsers.isNotEmpty()
                if (isAdminWithUsers) {
                    UserSwitcher(
                        displayedUser = displayed,
                        isImpersonating = impersonatedUser != null,
                        allUsers = allUsers,
                        onImpersonate = onImpersonate,
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UserAvatar(displayed.displayName, badged = false)
                        Text(
                            text = displayed.displayName,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                StatusDivider()
            }
            key(languageKey) {
                InfoChip(
                    icon = Icons.Outlined.CalendarToday,
                    text = "${
                        LocaleNames.weekdayName(
                            clockNow.date.dayOfWeek.isoDayNumber,
                            locale,
                            full = false
                        )
                    } ${clockNow.date.day} ${
                        LocaleNames.monthName(
                            clockNow.date.month.number,
                            locale,
                            full = false
                        )
                    }",
                )
            }
            StatusDivider()
            InfoChip(
                icon = Icons.Outlined.Schedule,
                text = "%02d:%02d".format(clockNow.hour, clockNow.minute),
            )
            StatusDivider()
            key(languageKey) {
                InfoChip(
                    icon = Icons.Outlined.DateRange,
                    text = Strings["week_label"].format(isoWeekNumber(clockNow.date)),
                )
            }
        }
    }
}

@Composable
private fun StatusDivider() {
    VerticalDivider(
        modifier = Modifier.height(18.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Composable
private fun ActionPill(
    hasUpdate: Boolean,
    onUpdateClick: () -> Unit,
    onAbsencesClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onHelpClick: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Row(
            modifier = Modifier.height(TopBarPillHeight).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (hasUpdate) {
                ActionChip(
                    icon = Icons.Default.Download,
                    text = Strings["update"],
                    contentDescription = Strings["update_available_title"],
                    onClick = onUpdateClick,
                    badged = true,
                )
                StatusDivider()
            }
            ActionChip(
                icon = Icons.Outlined.BeachAccess,
                text = Strings["absences"],
                contentDescription = Strings["absences"],
                onClick = onAbsencesClick,
            )
            StatusDivider()
            ActionChip(
                icon = Icons.Default.Settings,
                text = Strings["settings"],
                contentDescription = Strings["settings"],
                onClick = onSettingsClick,
            )
            StatusDivider()
            ActionChip(
                icon = Icons.AutoMirrored.Outlined.HelpOutline,
                text = Strings["help"],
                contentDescription = Strings["help"],
                onClick = onHelpClick,
            )
        }
    }
}

@Composable
private fun ActionChip(
    icon: ImageVector,
    text: String,
    contentDescription: String,
    onClick: () -> Unit,
    badged: Boolean = false,
) {
    Row(
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (badged) {
            BadgedBox(
                badge = {
                    Badge(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                },
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun InfoChip(icon: ImageVector, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun UserAvatar(name: String, badged: Boolean = false) {
    val initials = remember(name) { computeInitials(name) }
    val bg = if (badged) MaterialTheme.colorScheme.tertiaryContainer
    else MaterialTheme.colorScheme.primaryContainer
    val fg = if (badged) MaterialTheme.colorScheme.onTertiaryContainer
    else MaterialTheme.colorScheme.onPrimaryContainer
    Box(contentAlignment = Alignment.Center) {
        val circle = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(bg)
            .let {
                if (badged) it.border(2.dp, MaterialTheme.colorScheme.tertiary, CircleShape)
                else it
            }
        Box(modifier = circle, contentAlignment = Alignment.Center) {
            Text(
                text = initials,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = fg,
            )
        }
        if (badged) {
            // Prominent overlay that signals "you are impersonating someone".
            // Outer ring uses the surrounding surface color so the badge stands out
            // against the avatar regardless of background.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(1.5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.tertiary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.SwitchAccount,
                    contentDescription = Strings["impersonate_acting_as"],
                    tint = MaterialTheme.colorScheme.onTertiary,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}

@Composable
private fun UserSwitcher(
    displayedUser: User,
    isImpersonating: Boolean,
    allUsers: List<User>,
    onImpersonate: (User?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    // Highlighted row: 0 = "Myself", 1..filtered.size = user rows, null = nothing highlighted.
    // Null is what a non-blank query matching nobody produces; it must render no highlight, so
    // that Enter doing nothing is what the user sees rather than a contradiction.
    var highlightedIndex by remember { mutableStateOf<Int?>(0) }
    val listState = rememberLazyListState()
    val searchFocus = remember { FocusRequester() }
    var searchFocused by remember { mutableStateOf(false) }

    val filtered = remember(query, allUsers) {
        if (query.isBlank()) allUsers else allUsers.filter { it.matchesQuery(query) }
    }
    val rowCount = 1 + filtered.size

    // Reset on open, not on close: Material3 keeps the popup composed through its exit
    // transition, so clearing the query on close would visibly repopulate the list with every
    // user while the menu fades out.
    LaunchedEffect(expanded) {
        if (expanded) {
            query = ""
            highlightedIndex = 0
        }
    }

    fun commitSelection() {
        when (val index = highlightedIndex) {
            null -> return
            0 -> {
                expanded = false
                onImpersonate(null)
            }

            else -> filtered.getOrNull(index - 1)?.let { user ->
                expanded = false
                onImpersonate(user)
            }
        }
    }

    Box {
        Row(
            modifier = Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable { expanded = true }
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UserAvatar(displayedUser.displayName, badged = isImpersonating)
            Text(
                text = displayedUser.displayName,
                style = MaterialTheme.typography.labelLarge,
                color = if (isImpersonating) MaterialTheme.colorScheme.tertiary
                else MaterialTheme.colorScheme.onSurface,
            )
            Icon(
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.width(UserMenuWidth),
        ) {
            // This must live inside the popup content: on Desktop the popup is a separate
            // ComposeSceneLayer, so the search field is not attached yet when an outer
            // LaunchedEffect first runs — and requestFocus() throws IllegalStateException on an
            // unattached node. An exception escaping a LaunchedEffect cancels the Recomposer's
            // effect job, which silently freezes the entire window, so it must never escape.
            //
            // Keyed on `expanded` rather than Unit: Material3 keeps this content composed through
            // the menu's exit transition, so a close-then-reopen inside that window would never
            // re-run a LaunchedEffect(Unit). And the retry polls the field's own focus state —
            // requestFocus() also returns normally on an attached-but-not-yet-placed node, so
            // "did not throw" is not "focused".
            LaunchedEffect(expanded) {
                if (!expanded) return@LaunchedEffect
                repeat(30) {
                    if (searchFocused) return@LaunchedEffect
                    withFrameNanos { }
                    runCatching { searchFocus.requestFocus() }
                }
                System.err.println("Warning: user switcher search field never took focus")
            }

            // LazyColumn layout: index 0 = Self, 1 = divider, 2..N+1 = users.
            ScrollIntoViewEffect(
                listState = listState,
                enabled = expanded,
                targetIndex = highlightedIndex?.let { if (it == 0) 0 else it + 1 },
            )

            OutlinedTextField(
                value = query,
                onValueChange = { newQuery ->
                    query = newQuery
                    // Re-anchored here rather than from an effect: typing should preselect the
                    // first match (so Enter picks them) and an empty query stays on "Myself", but
                    // an effect would leave the highlight pointing into the previous `filtered`
                    // for a frame — long enough for a fast Enter to commit the wrong user.
                    highlightedIndex = when {
                        newQuery.isBlank() -> 0
                        allUsers.any { it.matchesQuery(newQuery) } -> 1
                        else -> null
                    }
                },
                singleLine = true,
                placeholder = { Text(Strings["impersonate_search_placeholder"]) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .focusRequester(searchFocus)
                    .onFocusChanged { searchFocused = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        if (!expanded) return@onPreviewKeyEvent false
                        val isDown = event.type == KeyEventType.KeyDown
                        when (event.key) {
                            Key.Enter, Key.NumPadEnter -> {
                                if (isDown) commitSelection()
                                true
                            }

                            // From "nothing highlighted", Down enters at the top and Up at the
                            // bottom — an explicit arrow press re-arms Enter.
                            Key.DirectionDown -> {
                                if (isDown) {
                                    highlightedIndex =
                                        ((highlightedIndex ?: -1) + 1).coerceAtMost(rowCount - 1)
                                }
                                true
                            }

                            Key.DirectionUp -> {
                                if (isDown) {
                                    highlightedIndex =
                                        ((highlightedIndex ?: rowCount) - 1).coerceAtLeast(0)
                                }
                                true
                            }

                            Key.Escape -> {
                                if (isDown) expanded = false
                                true
                            }

                            else -> false
                        }
                    },
            )
            // BOTH dimensions must be fixed, not capped. DropdownMenuContent wraps this in
            // Modifier.width(IntrinsicSize.Max), and Column.maxIntrinsicWidth measures every child
            // at its max intrinsic *height* — so a heightIn(max = …) cap, which is not a fixed
            // constraint, delegates the query straight into the LazyColumn's SubcomposeLayout and
            // throws. Fixed sizes fast-return the queried value instead. The cost is a full-height
            // panel for a short list; shrink-wrapping is not reachable while the body is lazy.
            Box(modifier = Modifier.width(UserMenuWidth).height(336.dp)) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    // "Myself" entry — clears impersonation. The leading icon mirrors the
                    // size of user avatars below so the row aligns visually, and uses the
                    // primary color to make "this is the real account" unmistakable.
                    item {
                        val isHighlighted = highlightedIndex == 0
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AccountCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(28.dp),
                                    )
                                    Text(
                                        text = Strings["impersonate_self"],
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    )
                                }
                            },
                            onClick = {
                                expanded = false
                                onImpersonate(null)
                            },
                            modifier = Modifier.background(
                                if (isHighlighted) MaterialTheme.colorScheme.surfaceVariant
                                else Color.Transparent
                            ),
                        )
                    }
                    item { HorizontalDivider() }
                    if (filtered.isEmpty()) {
                        item {
                            DropdownMenuItem(
                                enabled = false,
                                text = { Text(Strings["impersonate_no_users"]) },
                                onClick = {},
                            )
                        }
                    } else {
                        itemsIndexed(filtered) { index, user ->
                            val isHighlighted = (index + 1) == highlightedIndex
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        UserAvatar(user.displayName, badged = false)
                                        Text(user.displayName)
                                    }
                                },
                                onClick = {
                                    expanded = false
                                    onImpersonate(user)
                                },
                                modifier = Modifier.background(
                                    if (isHighlighted) MaterialTheme.colorScheme.surfaceVariant
                                    else Color.Transparent
                                ),
                            )
                        }
                    }
                }
                VerticalScrollbar(
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    adapter = rememberScrollbarAdapter(listState),
                )
            }
        }
    }
}

private fun User.matchesQuery(query: String): Boolean =
    displayName.contains(query, ignoreCase = true) || login.contains(query, ignoreCase = true)

private fun computeInitials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> "${parts.first().first()}${parts.last().first()}".uppercase()
    }
}
