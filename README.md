# Eclipse Cockpit

**Eclipse Cockpit** is a 7-plugin, keyboard-first Eclipse IDE productivity, cognitive-focus, and navigation suite packaged with Maven Tycho and published as a live P2 Update Site on GitHub Pages.

---

## Included Plugins

1. **Eclipse Harpoon (`com.harpoon.eclipse.plugin`)** — 5-slot file pinning (`Alt+A`), instant jump + cursor restoration (`Alt+1`–`Alt+5`), centered quick menu (`Alt+E`), and `[H:<slot>]` status bar badge.
2. **Smart Breakpoints (`com.cockpit.eclipse.breakpoints`)** — Mute-Until-Here one-shot cursor breakpoint (`Alt+F9`), named breakpoint profiles (`Alt+B` & icon-only toolbar dropdown), Restore All / Mute All, and `InstanceScope` persistence.
3. **Standup Recap (`com.cockpit.eclipse.standup`)** — 100% local activity breadcrumbs (`.git/HEAD`, file edits, JUnit results, debug durations in `sessions-YYYY-MM-DD.json`) with `Alt+T` timeline + copyable Markdown standup summary.
4. **Console Error Teleport (`com.cockpit.eclipse.consoleteleport`)** — Real-time console & terminal root-cause watcher with status-bar Root-Cause Banner and `Alt+G` teleport + inline problem marker.
5. **Focus Tunnel (`com.cockpit.eclipse.focustunnel`)** — AST-aware Java cognitive-load dimmer & boilerplate folder (`Alt+F`) keeping the active method and direct same-class callees bright while folding Javadocs, logging calls, and trivial getters/setters.
6. **Workspace Guard (`com.cockpit.eclipse.workspaceguard`)** — Branch-aware TrimBar & StatusLine tinting (crimson/amber guard on `main`, `master`, `release/*`, `prod*`, hashed accent hues for dev workspaces), `[workspace | branch]` pill, and `Alt+Shift+W` configurator.
7. **Command Palette (`com.cockpit.eclipse.commandpalette`)** — Centered VS Code-style fuzzy launcher (`Ctrl+Shift+P` / `Alt+P`) over Commands & Views (`[Cmd]`), Workspace & Open Files (`[File]`), Run/Debug Configs (`[Run]`), Maven Goals (`[Maven]`), and Git Branches (`[Git]`).

---

## Keyboard Shortcuts

| Shortcut | Plugin | Action |
| :--- | :--- | :--- |
| `Ctrl+Shift+P` / `Alt+P` | Command Palette | Open centered fuzzy Command Palette |
| `Alt+F` | Focus Tunnel | Toggle AST dimming & boilerplate folding |
| `Alt+Shift+W` | Workspace Guard | Configure workspace color & protected branch guard |
| `Alt+A` | Eclipse Harpoon | Pin current file to next slot (`1`–`5`) |
| `Alt+1` – `Alt+5` | Eclipse Harpoon | Jump to Slot `1`–`5` & restore cursor |
| `Alt+E` | Eclipse Harpoon | Toggle Harpoon Quick Menu |
| `Alt+F9` | Smart Breakpoints | Arm Mute-Until-Here one-shot cursor breakpoint |
| `Alt+B` | Smart Breakpoints | Toggle Breakpoint Profiles switcher |
| `Alt+T` | Standup Recap | Open Daily Standup Recap & Markdown generator |
| `Alt+G` | Console Error Teleport | Teleport to latest Root Cause & highlight line |

---

## Install Online in Eclipse IDE

1. Push to GitHub `main` and enable **Settings → Pages → Source: GitHub Actions**.
2. Wait for `.github/workflows/deploy-p2.yml` to publish `com.cockpit.eclipse.updatesite/target/repository/`.
3. In Eclipse IDE, open **Help → Install New Software... → Add...** and enter:
   ```text
   https://<username>.github.io/<repo>/
   ```
4. Select **Eclipse Focus & Navigation Suite** (or individual plugins under **Individual Suite Plugins**) and finish the wizard.

---

## Building Locally

```bash
mvn clean verify
```

The P2 repository is generated in `com.cockpit.eclipse.updatesite/target/repository/`.
