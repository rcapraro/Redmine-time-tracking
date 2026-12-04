# RedmineTime

A desktop application for managing time entries in Redmine with a modern user interface built using Compose for Desktop.

[Version française (French version)](README_FR.md)

![RedmineTime Application Screenshot (Light Theme)](docs/images/redmine-time-screenshot.png)

*The screenshot above shows the application in light theme. The application also supports a dark theme that can be
enabled in the settings.*

## Features

- **Monthly time entry overview** with intuitive navigation
- **Weekly and monthly progress bars** with completion percentage and tooltips per ISO week
- **Configurable working time** — daily target (6 / 6.5 / 7 / 7.5 h) and up to four non-working weekdays
- **Add, edit, and delete time entries** with comprehensive validation
- **Exact hours** — two-decimal input (3.75), totals free of rounding errors, and a warning when Redmine will cap the day
- **Lucca absences import** — leaves and public holidays logged in Redmine in one click, also for an impersonated
  teammate
- **Duplicate entries** to the same day, the next working day, or over a date range
- **Bulk edit and bulk delete** — select several entries to change project, activity, issue, hours, or comment in one go
- **Project, issue, and activity pickers** with searchable dropdowns
- **Easy month navigation** with arrow buttons, a "Today" shortcut, and keyboard shortcuts
- **In-app help** (top-bar Help button) summarizing actions, icons, and shortcuts
- **In-app updates** — a "Download" button appears in the top bar when a new stable release is available
- **Impersonation** — administrators can log time on behalf of any Redmine user from the top bar
- **Live status bar** showing today's date, the current time, and the ISO week number
- **SSL support** (including self-signed certificates with automatic trust and hostname verification disabled)
- **Native look and feel** that integrates with your operating system
- **Light and dark theme support**
- **Keyboard shortcuts** for improved productivity
- **Multilingual support** (French and English) with intelligent fallback
- **Robust error handling** with user-friendly error messages
- **Real-time validation** for all form fields

## Language Support

The application supports multiple languages with an intelligent fallback system:

- French (default language)
    - Primary language for all users
    - Falls back to English if a translation is missing

- English (fallback language)
    - Alternative language
    - Falls back to French if a translation is missing

### Language Configuration

The application uses French by default. You can change the language in the configuration panel:

1. Click the **Settings** button (gear icon) in the top bar
2. Select your preferred language (French or English) from the dropdown
3. Click Save

The application will reload with the selected language, and all dates will be formatted according to the selected
language.

Note: The application will automatically handle missing translations by falling back to the alternative language.

## Prerequisites

- JetBrains Runtime 21 with JCEF (pinned in `mise.toml` and the CI workflow), required to build the embedded Lucca login browser
- Redmine server instance (with API access enabled)

## Configuration

The application can be configured in two ways:

### GUI Configuration

Click the **Settings** button (gear icon) in the top bar to open the configuration dialog. You can set:

- **Redmine URL**
- **API Key** — the Redmine API key (a show/hide toggle and a "How to get your API key?" link are provided)
- **Dark theme** — toggle between light and dark Material 3 color schemes
- **Language** — French or English
- **Hours per day** — 6, 6.5, 7, or 7.5 (drives daily/weekly/monthly targets)
- **Non-working days** — pick up to 4 weekdays (Mon–Fri) that should not count as working days

The configuration is automatically saved and stored securely using Java Preferences API in your system's preferences:

- Windows: Registry under `HKEY_CURRENT_USER\Software\JavaSoft\Prefs`
- macOS: `~/Library/Preferences/com.ps.redmine.plist` (Key: `/com/ps/redmine`)
- Linux: `~/.java/.userPrefs/com/ps/redmine/prefs.xml`

The configuration values are stored under the node `/com/ps/redmine` in these system-specific locations. The mapping of
Lucca leave types to Redmine issues is stored there too (key `lucca.absenceTargets`). The Lucca session is kept in the
system keychain instead (macOS Keychain, Windows Credential Manager).

### Environment Variables

Alternatively, you can use environment variables (they take precedence over saved configuration):

- `REDMINE_URL`: The URL of your Redmine server
- `REDMINE_API_KEY`: Your Redmine API key
- `REDMINE_DARK_THEME`: Set to "true" to enable the dark theme; otherwise the light theme is used. Default: "false".

Note: Language settings can only be changed through the configuration panel.

## Installation

### From Source

1. Clone the repository
2. Build the application:
   ```bash
   ./gradlew build
   ```
3. Run the application:
   ```bash
   ./gradlew run
   ```

### Running from IntelliJ IDEA

The Lucca login window embeds Chromium through JCEF, which only ships with JetBrains Runtime 21 with JCEF. Both compiling
and running need it: with another JDK, the build fails on `org.cef` imports or the app reports that the embedded browser
is not available.

1. Install the JDK declared in `mise.toml`:
   ```bash
   mise install
   ```
2. Point IntelliJ's Gradle JVM at it, without registering a global SDK:
   ```bash
   echo "java.home=$(mise where java)" > .gradle/config.properties
   ```
   Then select `GRADLE_LOCAL_JAVA_HOME` in *Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JVM*
   and reload the Gradle project. Run the command again after upgrading the JDK with mise.
3. Run or debug the shared **RedmineTime** configuration (`.run/RedmineTime.run.xml`, Gradle `run` task).

The ▶ gutter icon next to `main()` uses the Project SDK instead. To use it, and to get `org.cef` resolved in the editor,
set *Project Structure → SDK* to the same JDK (*Add JDK from disk…* → the `mise where java` path).

### Native Installers

The application can be packaged as a native installer for different platforms:

- macOS (DMG)
- Windows (MSI and portable ZIP)
- Linux (DEB): the Lucca absences feature is not supported yet. The build does not bundle the Chromium files the
  embedded login browser needs on Linux, so signing in to Lucca reports that the embedded browser is unavailable.

To create native installers:

```bash
./gradlew packageReleaseDmg    # For macOS
./gradlew packageReleaseMsi    # For Windows MSI installer
./gradlew createReleaseDistributable    # For Windows distributable files
# Then zip the files
# Windows: Compress-Archive -Path build/compose/binaries/main-release/app/* -DestinationPath RedmineTime-portable.zip
# Linux/macOS: zip -r RedmineTime-portable.zip build/compose/binaries/main-release/app/*
./gradlew packageReleaseDeb    # For Linux
```

### Continuous Integration

The project uses GitHub Actions for continuous integration and automated builds. On each push to the main branch or pull
request:

1. The application is built and tested on Windows and macOS
2. Native installers are created automatically:
    - Windows MSI installer
    - Windows portable application (ZIP)
    - macOS DMG

These artifacts are available for download from the GitHub Actions workflow run.

### Releases

When a new version is ready for release:

1. Create and push a tag with the version number prefixed with 'v' (e.g., `v1.0.0`, `v2.1.3`)
   ```bash
   git tag v1.0.0
   git push origin v1.0.0
   ```
2. GitHub Actions will automatically:
    - Build the application for all supported platforms
    - Create a new GitHub release with the tag name
    - Attach all built installers to the release

A tag containing a hyphen (e.g. `v2.4.0-beta`) is published as a pre-release, which the in-app updater does not offer.

The released installers will be available on the GitHub Releases page.

## Usage

### Initial Setup

1. **Configure Redmine Connection**:
    - Option 1: Click the **Settings** button (gear icon) in the top bar to configure your Redmine connection
    - Option 2: Set the environment variables as described in the Configuration section
2. **Launch the application**

### Top Bar

The top bar groups status information and global actions:

- **User chip** — shows your account; administrators can click it to impersonate any Redmine user (a coloured badge then
  reminds you whose time you are logging). Choose "Myself" to return to your own account. Impersonation is never
  persisted.
- **Status chips** — today's date, the current time, and the current ISO week number.
- **Update** (download icon, with a red dot) — appears only when a newer stable release is available; opens the update
  dialog with release notes and a one-click installer download for your OS.
- **Absences** (beach umbrella icon) — opens the Lucca absences import window (see below).
- **Settings** (gear icon) — opens the configuration dialog.
- **Help** (question-mark icon) — opens an in-app guide listing every action, icon, and shortcut.

### Managing Time Entries

1. **Navigate between months** using the arrows above the entry list, the "Today (Alt+T)" shortcut, or the keyboard
   shortcuts (Alt+← / Alt+→).
2. **View monthly and weekly progress**: a column of weekly progress bars sits on the far left, alongside the monthly
   total. The application displays:
    - Total hours logged for the month
    - Monthly progress with completion percentage and a celebration when the month is complete
    - Working days for the current month (excluding weekends and your configured non-working days)
    - Expected hours (working days × your configured daily hours)
    - Remaining hours needed to complete the month
    - Per-week progress bars with tooltips showing the date range and hours / target. Click a weekly bar to jump to the
      first working day of that week.
3. **Add a new time entry**: the right-hand panel is the create/edit form. Click **New entry on this day**, pick a day
   without entries, or cancel the current entry to show the create form, then fill in:
    - **Date** — pick a date with the calendar icon, or use the `-1 / +1 day` buttons, which skip weekends and your
      non-working days
    - **Project** — searchable dropdown
    - **Issue** — searchable dropdown filtered by the selected project
    - **Activity** — searchable dropdown
    - **Hours** — number of hours worked, with at most two decimals (`3.75` or `3,75`). The "Full Day" button fills it
      with your daily hours; when the day already has other entries it becomes "Rest of Day" and fills in what is left,
      and the form shows how many hours those other entries hold. Redmine caps each day at those hours: when an entry
      would go past them, the form shows how many hours will actually be kept.
    - **Comments** — required, max 255 characters
4. **Edit existing entries**: click any entry in the list to load it into the form on the right. Changing the day in the
   form (calendar, -1/+1, Today) loads that day's entry, preferably the one on the same issue, or an empty form when the
   day has none; a day in another month switches the list to that month. A new entry already filled in keeps its values
   and simply moves to the chosen day. When the day has entries, arrows under the date step through them, and **New
   entry on this day** opens an empty form on the same day; a new entry cannot be added to a day that is already full.
   In the create form, **Repeat** (for example "Repeat Thu 3 · 7.5 h") copies the entries of the last working day with
   work logged, Lucca absences excluded, onto the working day shown, up to what is left of it and skipping those it
   already holds, then opens the first copy. The last working day is looked for in the month shown only, so Repeat is
   not offered on the first working day of a month.
5. **Duplicate an entry**: each row has a copy icon that opens a menu — duplicate to the same day, to the next working
   day, or over a date range (only working days inside the range are duplicated). **Into the form** fills a new entry
   with its values instead, so you can adjust them and pick the day before saving.
6. **Delete an entry**: click the red trash icon on the row; a confirmation dialog is shown.
7. **Bulk actions**: tick the checkbox on several entries to reveal the bulk action bar above the list:
    - **Edit** — open the bulk edit dialog and toggle which fields (project, activity, issue, hours, comment) to apply
      to all selected entries.
    - **Delete** — delete every selected entry after confirmation.
    - **Close** (X) — clear the current selection.
8. **Save changes**: use Ctrl/Cmd+S or click the Save button. A created entry then opens in the form, as Redmine
   kept it; after an update, the form moves to the first incomplete day of the month.
9. **Cancel changes**: press Escape or click Cancel.

### Lucca Absences

The **Absences** button in the top bar logs the absences recorded in Lucca into Redmine, for the displayed month and the
next one.

1. **Sign in to Lucca**: the first time, a Lucca sign-in window opens inside the application (SSO included). The session
   is kept in the system keychain; "Sign out" clears it.
2. **Map the leave types**: each type (paid leave, RTT, public holiday…) is mapped once to a Redmine issue and activity.
   Lucca public holidays falling on a weekday show up under the "Jour férié" type. Remote work is not counted as an
   absence.
3. **Pick the absences to log**: each absence day gets a status (to add, already logged, different hours, overbooked,
   cancelled…). A half day counts as 3.75 h. Only absences approved in Lucca and missing from Redmine are ticked by
   default.
4. **Save to Redmine**: nothing already in Redmine changes without your consent. An absence logged with other hours, or
   since cancelled in Lucca, is never ticked by default. Before saving, a confirmation lists the replaced hours, the
   deleted entries, and the days Redmine will cap.

While impersonating, the window shows the teammate's Lucca absences, read with your own Lucca session, and imports them
into their Redmine. The teammate is found in Lucca by first and last name, whatever the case, accents, hyphens, and
apostrophes; if several people share that name, nobody is picked. If Lucca does not let you read their absences, the
window says so. [docs/lucca-impersonation-test.md](docs/lucca-impersonation-test.md) (in French) explains how to check
and troubleshoot it.

The Lucca instance is set in `LuccaClient.kt` (`LUCCA_BASE_URL`). Signing in to Lucca is not supported on Linux yet
(see Native Installers).

### Monthly Progress Tracking

The application automatically calculates and displays:

- **Working days** in the current month (Mon–Fri minus your configured non-working days)
- **Expected hours** (working days × your configured daily hours)
- **Completion percentage** with visual progress indicator
- **Per-week breakdown** so you can see at a glance which week is missing hours
- **Color-coded status**: Green when the day or month is complete, amber/red when hours are missing or in excess
- **Remaining hours** needed to reach the monthly target

Note: You can update your Redmine connection settings at any time from the **Settings** button in the top bar. The
application picks up the new credentials and reloads the data without restarting.

## Keyboard Shortcuts

- `Ctrl/Cmd + S`: Save current time entry
- `Escape`: Cancel current operation
- `Alt + Left Arrow`: Navigate to previous month
- `Alt + Right Arrow`: Navigate to next month
- `Alt + T`: Jump to current month

## Technical Details

Built with:

- **Kotlin** 2.3.21
- **Compose for Desktop** 1.10.3 (Material 3 1.9.0)
- **Ktor Client** 3.4.3 (HTTP client for the Redmine and Lucca APIs)
- **Kotlin Coroutines** 1.11.0
- **Kotlinx DateTime** 0.8.0
- **Kotlinx Serialization** 1.11.0
- **Koin** 4.2.1 (Dependency Injection)
- **JCEF** (shipped with JetBrains Runtime 21) for the Lucca sign-in window
- **java-keyring** 1.0.4 (Lucca session in the system keychain)
- **SLF4J** 2.0.17 (Logging)
- **JUnit** 6.0.3 + **MockK** 1.14.9 (Testing)

### Architecture

The application follows modern Kotlin development practices:

- **Compose UI**: Declarative UI framework for desktop applications
- **Coroutines**: Asynchronous programming for non-blocking operations
- **Dependency Injection**: Clean architecture with Koin
- **HTTP Client**: Ktor for robust API communication with SSL support
- **Serialization**: Kotlinx Serialization for JSON parsing
- **Date/Time**: Kotlinx DateTime for cross-platform date handling

## Credits

- Application icon created by Fabrice Perez
    - LinkedIn: [https://www.linkedin.com/in/perezfabrice/](https://www.linkedin.com/in/perezfabrice/)
