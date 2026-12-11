# Eclipse Cockpit — Daily-Driver Power Suite

**Eclipse Cockpit** is a unified, keyboard-first Eclipse IDE productivity suite combining **Eclipse Harpoon** with three daily-driver engineering plugins, packaged as a multi-module Maven Tycho P2 Update Site.

---

## Included Plugins

### 0. Eclipse Harpoon (`com.harpoon.eclipse.plugin`)
- Pin active workspace files into Slots `1`–`5` (`Alt+A`), jump instantaneously (`Alt+1`–`Alt+5`) with exact cursor line/offset restoration, manage slots in a centered popup (`Alt+E`), and view `[H:<slot>]` in the status bar.

### 1. Smart Breakpoint "Presets & Mute-Until-Here" Controller (`io.github.dailydriver.breakpoints`)
- **Mute-Until-Here (`Alt+F9`):** Captures all currently enabled breakpoints, mutes them, sets a one-shot `IJavaLineBreakpoint` at your cursor (resuming any suspended thread), and automatically restores all muted breakpoints the instant the cursor is hit or debugging terminates.
- **Named Breakpoint Profiles (`Alt+B` & Toolbar Dropdown):** Save enabled breakpoints (path, line, and condition) as named profiles (e.g. `"Auth Flow"`, `"Kafka Consumer"`), switch profiles cleanly, or **Restore All** / **Mute All** in one keystroke.

### 2. "Breadcrumbs & Session Story" Daily Standup Recap (`io.github.dailydriver.standup`)
- **100% Local Passive Tracker:** Records file edits, `.git/HEAD` branch & Jira ticket prefixes (e.g. `PROJ-123`), JUnit pass/fail runs, and debug session durations into `.metadata/.plugins/io.github.dailydriver.standup/sessions-YYYY-MM-DD.json`.
- **1-Click Standup Recap (`Alt+T` or Status Bar):** Opens a chronological timeline of today & yesterday plus a copy-pasteable Markdown summary grouped by branch/ticket with Yesterday/Today/Blockers toggles and **Copy Markdown to Clipboard**.

### 3. Terminal/Console Error-to-Code Teleport & Root-Cause Fix Bar (`io.github.dailydriver.consoleteleport`)
- **Real-Time Stream Watcher:** Scans Eclipse `TextConsole` and Terminal buffers for Java/Spring exceptions (`Caused by:`, `APPLICATION FAILED TO START`, `BeanCreationException`, `SQLException`), Maven/Gradle errors, and workspace stack frames.
- **Root-Cause Bar & Instant Teleport (`Alt+G`):** Surfaces `[Root Cause: ... @ File.java:line — Alt+G]` in the status bar; pressing `Alt+G` (or clicking the banner) opens the exact workspace type/file, highlights the offending line, and attaches an inline error marker with the exception message.

---

## Quick Keyboard Cheat Sheet

| Shortcut | Plugin | Action |
| :--- | :--- | :--- |
| `Alt+A` | Harpoon | Pin current file to next slot (1–5) |
| `Alt+1` – `Alt+5` | Harpoon | Jump to Slot 1–5 + restore cursor |
| `Alt+E` | Harpoon | Toggle Harpoon Quick Menu |
| `Alt+F9` | Smart Breakpoints | Arm Mute-Until-Here one-shot cursor breakpoint |
| `Alt+B` | Smart Breakpoints | Toggle Breakpoint Profiles Quick Switcher |
| `Alt+T` | Standup Recap | Open Daily Standup Recap & Markdown generator |
| `Alt+G` | Console Teleport | Teleport to latest Root Cause & highlight line |

---

## Deploy to GitHub Pages & Install Online

1. Create a GitHub repository (e.g. `eclipse-cockpit`) and push `main`:
   ```bash
   git init
   git add .
   git commit -m "Initial Eclipse Cockpit Daily-Driver Power Suite"
   git branch -M main
   git remote add origin https://github.com/<username>/<repo>.git
   git push -u origin main
   ```
2. In GitHub, open **Settings → Pages** and set **Source** to **GitHub Actions**.
3. The `.github/workflows/deploy-p2.yml` workflow builds `io.github.dailydriver.updatesite/target/repository/` via `mvn -B -e clean verify` and publishes it to:
   ```text
   https://<username>.github.io/<repo>/
   ```
4. In Eclipse IDE (**Help → Install New Software... → Add...**), paste your GitHub Pages URL, select **Eclipse Daily-Driver Suite** (or individual plugins under **Individual Suite Plugins**), and finish the wizard.

---

## Building Locally

```bash
mvn clean verify
```

The static P2 update site is generated at `io.github.dailydriver.updatesite/target/repository/`.
