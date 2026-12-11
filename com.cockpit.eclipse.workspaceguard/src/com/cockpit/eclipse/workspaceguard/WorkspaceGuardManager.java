package com.cockpit.eclipse.workspaceguard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.e4.ui.model.application.ui.SideValue;
import org.eclipse.e4.ui.model.application.ui.basic.MTrimBar;
import org.eclipse.e4.ui.model.application.ui.basic.MTrimmedWindow;
import org.eclipse.e4.ui.model.application.ui.basic.MWindow;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWindowListener;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.osgi.service.prefs.BackingStoreException;

/**
 * Detects workspace identity and Git branches across open projects, applies deterministic
 * or protected-branch warning tinting to Eclipse TrimBars, and persists preferences.
 */
public final class WorkspaceGuardManager {

    private static final String PREF_CUSTOM_COLOR = "guard.customColorHex";
    private static final String PREF_PROTECTED_ENABLED = "guard.protectedEnabled";
    private static final String PREF_BRANCH_RULES = "guard.branchRules";

    public static final String CRIMSON_HEX = "#8B1E1E";
    public static final String AMBER_HEX = "#B45309";
    private static final String[] ACCENT_PALETTE = {
            "#047857", // Emerald
            "#1D4ED8", // Cobalt
            "#0F766E", // Teal
            "#4338CA", // Indigo
            "#6D28D9", // Violet
            "#0369A1"  // Cerulean
    };

    private static final WorkspaceGuardManager INSTANCE = new WorkspaceGuardManager();

    @FunctionalInterface
    public interface GuardChangeListener {
        void onGuardUpdated(GuardState state);
    }

    public record BranchColorRule(String pattern, String hexColor) {
    }

    public record GuardState(
            String workspaceName,
            String activeBranch,
            boolean protectedBranchActive,
            String resolvedHex,
            String customColorHex,
            boolean protectedGuardEnabled,
            List<BranchColorRule> branchRules) {

        public String pillText() {
            String branchPart = (activeBranch != null && !activeBranch.isBlank())
                    ? " | branch: " + activeBranch
                    : "";
            String guardFlag = protectedBranchActive ? " [GUARD]" : "";
            return "[" + workspaceName + branchPart + "]" + guardFlag;
        }
    }

    private final Object lock = new Object();
    private final CopyOnWriteArrayList<GuardChangeListener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, String> projectBranches = new ConcurrentHashMap<>();
    private final List<BranchColorRule> branchRules = new ArrayList<>();
    private final AtomicBoolean initialized = new AtomicBoolean(false);

    private String customColorHex = "";
    private boolean protectedGuardEnabled = true;
    private String activeProjectName = "";

    private Color currentBgColor;
    private Color currentFgColor;
    private IResourceChangeListener resourceListener;
    private IWindowListener windowListener;
    private IPartListener2 partListener;

    private WorkspaceGuardManager() {
    }

    public static WorkspaceGuardManager getInstance() {
        return INSTANCE;
    }

    public void initialize() {
        if (!initialized.compareAndSet(false, true)) {
            return;
        }
        loadPreferences();
        scanAllProjectBranches();
        registerResourceListener();
        registerWorkbenchListeners();
    }

    public void dispose() {
        if (!initialized.compareAndSet(true, false)) {
            return;
        }
        if (resourceListener != null) {
            ResourcesPlugin.getWorkspace().removeResourceChangeListener(resourceListener);
            resourceListener = null;
        }
        if (PlatformUI.isWorkbenchRunning()) {
            IWorkbench wb = PlatformUI.getWorkbench();
            if (windowListener != null) {
                wb.removeWindowListener(windowListener);
            }
            if (partListener != null) {
                for (IWorkbenchWindow w : wb.getWorkbenchWindows()) {
                    w.getPartService().removePartListener(partListener);
                }
            }
        }
        disposeSwtColors();
        listeners.clear();
    }

    public void addListener(GuardChangeListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(GuardChangeListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public GuardState getCurrentState() {
        initialize();
        synchronized (lock) {
            String workspaceName = resolveWorkspaceName();
            String displayBranch = resolvePrimaryBranchLocked();
            String protectedHit = findProtectedBranchLocked();
            boolean isProtected = protectedGuardEnabled && protectedHit != null;

            String hex;
            if (isProtected) {
                hex = isAmberBranch(protectedHit) ? AMBER_HEX : CRIMSON_HEX;
                displayBranch = protectedHit;
            } else {
                String ruleHex = matchBranchRuleLocked(displayBranch);
                if (ruleHex != null) {
                    hex = ruleHex;
                } else if (isValidHex(customColorHex)) {
                    hex = normalizeHex(customColorHex);
                } else {
                    hex = hashWorkspaceColor();
                }
            }

            return new GuardState(
                    workspaceName,
                    displayBranch,
                    isProtected,
                    hex,
                    customColorHex,
                    protectedGuardEnabled,
                    Collections.unmodifiableList(new ArrayList<>(branchRules)));
        }
    }

    public void setCustomColorHex(String hex) {
        initialize();
        synchronized (lock) {
            this.customColorHex = (hex != null && isValidHex(hex)) ? normalizeHex(hex) : "";
            savePreferencesLocked();
        }
        applyToAllWindowsAndNotify();
    }

    public void setProtectedGuardEnabled(boolean enabled) {
        initialize();
        synchronized (lock) {
            this.protectedGuardEnabled = enabled;
            savePreferencesLocked();
        }
        applyToAllWindowsAndNotify();
    }

    public void setBranchRules(List<BranchColorRule> rules) {
        initialize();
        synchronized (lock) {
            branchRules.clear();
            if (rules != null) {
                for (BranchColorRule r : rules) {
                    if (r.pattern() != null && !r.pattern().isBlank() && isValidHex(r.hexColor())) {
                        branchRules.add(new BranchColorRule(r.pattern().trim(), normalizeHex(r.hexColor())));
                    }
                }
            }
            savePreferencesLocked();
        }
        applyToAllWindowsAndNotify();
    }

    public void resetToAutoHash() {
        initialize();
        synchronized (lock) {
            customColorHex = "";
            savePreferencesLocked();
        }
        applyToAllWindowsAndNotify();
    }

    public void applyToAllWindowsAndNotify() {
        GuardState state = getCurrentState();
        if (!PlatformUI.isWorkbenchRunning()) {
            return;
        }
        Display display = PlatformUI.getWorkbench().getDisplay();
        if (display == null || display.isDisposed()) {
            return;
        }
        display.asyncExec(() -> {
            if (!PlatformUI.isWorkbenchRunning() || display.isDisposed()) {
                return;
            }
            updateSwtColors(display, state.resolvedHex());
            for (IWorkbenchWindow w : PlatformUI.getWorkbench().getWorkbenchWindows()) {
                tintWorkbenchWindow(w);
            }
            for (GuardChangeListener listener : listeners) {
                try {
                    listener.onGuardUpdated(state);
                } catch (RuntimeException e) {
                    Activator.logError("WorkspaceGuard listener error", e);
                }
            }
        });
    }

    public Color getCurrentBgColor() {
        return currentBgColor;
    }

    public Color getCurrentFgColor() {
        return currentFgColor;
    }

    private void updateSwtColors(Display display, String hex) {
        RGB bgRgb = parseHexRgb(hex);
        double luminance = (0.299 * bgRgb.red + 0.587 * bgRgb.green + 0.114 * bgRgb.blue) / 255.0;
        RGB fgRgb = luminance > 0.62 ? new RGB(20, 20, 20) : new RGB(255, 255, 255);

        Color oldBg = currentBgColor;
        Color oldFg = currentFgColor;
        currentBgColor = new Color(display, bgRgb);
        currentFgColor = new Color(display, fgRgb);
        if (oldBg != null && !oldBg.isDisposed()) {
            oldBg.dispose();
        }
        if (oldFg != null && !oldFg.isDisposed()) {
            oldFg.dispose();
        }
    }

    private void disposeSwtColors() {
        if (currentBgColor != null && !currentBgColor.isDisposed()) {
            currentBgColor.dispose();
            currentBgColor = null;
        }
        if (currentFgColor != null && !currentFgColor.isDisposed()) {
            currentFgColor.dispose();
            currentFgColor = null;
        }
    }

    private void tintWorkbenchWindow(IWorkbenchWindow window) {
        if (window == null || window.getShell() == null || window.getShell().isDisposed()) {
            return;
        }
        if (currentBgColor == null || currentBgColor.isDisposed()) {
            return;
        }
        MWindow mWindow = window.getService(MWindow.class);
        EModelService modelService = window.getService(EModelService.class);
        if (mWindow instanceof MTrimmedWindow trimmed && modelService != null) {
            MTrimBar topTrim = modelService.getTrim(trimmed, SideValue.TOP);
            if (topTrim != null && topTrim.getWidget() instanceof Control topCtrl) {
                tintControlTree(topCtrl, currentBgColor, currentFgColor);
            }
            MTrimBar bottomTrim = modelService.getTrim(trimmed, SideValue.BOTTOM);
            if (bottomTrim != null && bottomTrim.getWidget() instanceof Control bottomCtrl) {
                tintControlTree(bottomCtrl, currentBgColor, currentFgColor);
            }
        }
    }

    private static void tintControlTree(Control control, Color bg, Color fg) {
        if (control == null || control.isDisposed() || control instanceof Text) {
            return;
        }
        control.setBackground(bg);
        control.setForeground(fg);
        if (control instanceof Composite comp) {
            for (Control child : comp.getChildren()) {
                tintControlTree(child, bg, fg);
            }
        }
    }

    private String resolvePrimaryBranchLocked() {
        if (!activeProjectName.isEmpty()) {
            String branch = projectBranches.get(activeProjectName);
            if (branch != null && !branch.isBlank()) {
                return branch;
            }
        }
        for (String branch : projectBranches.values()) {
            if (branch != null && !branch.isBlank()) {
                return branch;
            }
        }
        return "";
    }

    private String findProtectedBranchLocked() {
        if (!activeProjectName.isEmpty()) {
            String activeBranch = projectBranches.get(activeProjectName);
            if (isProtectedBranchName(activeBranch)) {
                return activeBranch;
            }
        }
        for (String branch : projectBranches.values()) {
            if (isProtectedBranchName(branch)) {
                return branch;
            }
        }
        return null;
    }

    public static boolean isProtectedBranchName(String branch) {
        if (branch == null || branch.isBlank()) {
            return false;
        }
        String b = branch.trim().toLowerCase();
        return "main".equals(b)
                || "master".equals(b)
                || b.startsWith("release/")
                || b.startsWith("prod");
    }

    private static boolean isAmberBranch(String branch) {
        return branch != null && branch.trim().toLowerCase().startsWith("release/");
    }

    private String matchBranchRuleLocked(String branch) {
        if (branch == null || branch.isBlank()) {
            return null;
        }
        for (BranchColorRule rule : branchRules) {
            if (matchesGlob(branch, rule.pattern())) {
                return rule.hexColor();
            }
        }
        return null;
    }

    private static boolean matchesGlob(String text, String glob) {
        String regex = glob.replace(".", "\\.").replace("*", ".*").replace("?", ".");
        return Pattern.compile("^" + regex + "$", Pattern.CASE_INSENSITIVE).matcher(text).matches();
    }

    private static String resolveWorkspaceName() {
        IPath loc = ResourcesPlugin.getWorkspace().getRoot().getLocation();
        if (loc != null && loc.segmentCount() > 0) {
            return loc.lastSegment();
        }
        return "eclipse-workspace";
    }

    public static String hashWorkspaceColor() {
        IPath loc = ResourcesPlugin.getWorkspace().getRoot().getLocation();
        String seed = loc != null ? loc.toPortableString() : "eclipse-workspace";
        int idx = Math.floorMod(seed.hashCode(), ACCENT_PALETTE.length);
        return ACCENT_PALETTE[idx];
    }

    private void scanAllProjectBranches() {
        for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            if (project.isAccessible()) {
                String branch = readGitBranch(project);
                if (!branch.isEmpty()) {
                    projectBranches.put(project.getName(), branch);
                }
            }
        }
    }

    private static String readGitBranch(IProject project) {
        IPath loc = project.getLocation();
        if (loc == null) {
            return "";
        }
        Path current = loc.toFile().toPath();
        for (int depth = 0; depth < 4 && current != null; depth++) {
            Path head = current.resolve(".git").resolve("HEAD");
            if (Files.isRegularFile(head)) {
                try {
                    String content = Files.readString(head, StandardCharsets.UTF_8).trim();
                    if (content.startsWith("ref:")) {
                        String ref = content.substring(4).trim();
                        return ref.startsWith("refs/heads/")
                                ? ref.substring("refs/heads/".length())
                                : ref;
                    }
                    return content.length() >= 7 ? content.substring(0, 7) : content;
                } catch (IOException ignored) {
                    return "";
                }
            }
            current = current.getParent();
        }
        return "";
    }

    private void registerResourceListener() {
        resourceListener = event -> {
            IResourceDelta rootDelta = event.getDelta();
            if (rootDelta == null) {
                return;
            }
            final boolean[] dirty = { false };
            try {
                rootDelta.accept(delta -> {
                    IResource res = delta.getResource();
                    if (res.getType() == IResource.PROJECT) {
                        IProject proj = (IProject) res;
                        if ((delta.getFlags() & IResourceDelta.OPEN) != 0) {
                            if (proj.isAccessible()) {
                                String b = readGitBranch(proj);
                                if (!b.isEmpty()) {
                                    projectBranches.put(proj.getName(), b);
                                }
                            } else {
                                projectBranches.remove(proj.getName());
                            }
                            dirty[0] = true;
                        }
                        return proj.isAccessible();
                    }
                    if (res.getType() == IResource.FILE
                            && ".git/HEAD".equals(res.getProjectRelativePath().toPortableString())) {
                        IProject proj = res.getProject();
                        String b = readGitBranch(proj);
                        if (!b.isEmpty()) {
                            String prev = projectBranches.put(proj.getName(), b);
                            if (!Objects.equals(prev, b)) {
                                dirty[0] = true;
                            }
                        }
                        return false;
                    }
                    return true;
                });
            } catch (CoreException e) {
                Activator.logWarning("WorkspaceGuard resource scan failed", e);
            }
            if (dirty[0]) {
                applyToAllWindowsAndNotify();
            }
        };
        ResourcesPlugin.getWorkspace().addResourceChangeListener(
                resourceListener, IResourceChangeEvent.POST_CHANGE);
    }

    private void registerWorkbenchListeners() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return;
        }
        partListener = new IPartListener2() {
            @Override
            public void partActivated(IWorkbenchPartReference partRef) {
                IWorkbenchPart part = partRef.getPart(false);
                if (part instanceof IEditorPart ep) {
                    IEditorInput input = ep.getEditorInput();
                    IFile file = input != null ? input.getAdapter(IFile.class) : null;
                    if (file != null && file.getProject() != null) {
                        synchronized (lock) {
                            activeProjectName = file.getProject().getName();
                        }
                        String b = readGitBranch(file.getProject());
                        if (!b.isEmpty()) {
                            projectBranches.put(file.getProject().getName(), b);
                        }
                        applyToAllWindowsAndNotify();
                    }
                }
            }

            @Override
            public void partBroughtToTop(IWorkbenchPartReference partRef) {
            }

            @Override
            public void partClosed(IWorkbenchPartReference partRef) {
            }

            @Override
            public void partDeactivated(IWorkbenchPartReference partRef) {
            }

            @Override
            public void partOpened(IWorkbenchPartReference partRef) {
            }

            @Override
            public void partHidden(IWorkbenchPartReference partRef) {
            }

            @Override
            public void partVisible(IWorkbenchPartReference partRef) {
            }

            @Override
            public void partInputChanged(IWorkbenchPartReference partRef) {
            }
        };

        windowListener = new IWindowListener() {
            @Override
            public void windowOpened(IWorkbenchWindow window) {
                window.getPartService().addPartListener(partListener);
                applyToAllWindowsAndNotify();
            }

            @Override
            public void windowActivated(IWorkbenchWindow window) {
                applyToAllWindowsAndNotify();
            }

            @Override
            public void windowClosed(IWorkbenchWindow window) {
                window.getPartService().removePartListener(partListener);
            }

            @Override
            public void windowDeactivated(IWorkbenchWindow window) {
            }
        };

        Display display = PlatformUI.getWorkbench().getDisplay();
        if (display != null && !display.isDisposed()) {
            display.asyncExec(() -> {
                if (!PlatformUI.isWorkbenchRunning() || !initialized.get()) {
                    return;
                }
                IWorkbench wb = PlatformUI.getWorkbench();
                wb.addWindowListener(windowListener);
                for (IWorkbenchWindow w : wb.getWorkbenchWindows()) {
                    w.getPartService().addPartListener(partListener);
                    IWorkbenchPage page = w.getActivePage();
                    if (page != null && page.getActiveEditor() != null) {
                        IFile f = page.getActiveEditor().getEditorInput().getAdapter(IFile.class);
                        if (f != null && f.getProject() != null) {
                            synchronized (lock) {
                                activeProjectName = f.getProject().getName();
                            }
                        }
                    }
                }
                applyToAllWindowsAndNotify();
            });
        }
    }

    private void loadPreferences() {
        IEclipsePreferences prefs = InstanceScope.INSTANCE.getNode(Activator.PLUGIN_ID);
        synchronized (lock) {
            customColorHex = prefs.get(PREF_CUSTOM_COLOR, "");
            protectedGuardEnabled = prefs.getBoolean(PREF_PROTECTED_ENABLED, true);
            branchRules.clear();
            String rawRules = prefs.get(PREF_BRANCH_RULES, "");
            if (!rawRules.isBlank()) {
                for (String entry : rawRules.split("\\|")) {
                    int eq = entry.indexOf('=');
                    if (eq > 0 && eq < entry.length() - 1) {
                        String pat = entry.substring(0, eq).trim();
                        String hex = entry.substring(eq + 1).trim();
                        if (!pat.isEmpty() && isValidHex(hex)) {
                            branchRules.add(new BranchColorRule(pat, normalizeHex(hex)));
                        }
                    }
                }
            }
        }
    }

    private void savePreferencesLocked() {
        IEclipsePreferences prefs = InstanceScope.INSTANCE.getNode(Activator.PLUGIN_ID);
        if (customColorHex != null && !customColorHex.isBlank()) {
            prefs.put(PREF_CUSTOM_COLOR, customColorHex);
        } else {
            prefs.remove(PREF_CUSTOM_COLOR);
        }
        prefs.putBoolean(PREF_PROTECTED_ENABLED, protectedGuardEnabled);

        StringBuilder rulesStr = new StringBuilder();
        for (int i = 0; i < branchRules.size(); i++) {
            if (i > 0) {
                rulesStr.append('|');
            }
            BranchColorRule r = branchRules.get(i);
            rulesStr.append(r.pattern().replace("|", "").replace("=", ""))
                    .append('=')
                    .append(r.hexColor());
        }
        prefs.put(PREF_BRANCH_RULES, rulesStr.toString());

        try {
            prefs.flush();
        } catch (BackingStoreException e) {
            Activator.logError("Failed to persist Workspace Guard preferences", e);
        }
    }

    public static boolean isValidHex(String hex) {
        return hex != null && hex.trim().matches("^#?[0-9a-fA-F]{6}$");
    }

    public static String normalizeHex(String hex) {
        String clean = hex.trim().toUpperCase();
        return clean.startsWith("#") ? clean : "#" + clean;
    }

    public static RGB parseHexRgb(String hex) {
        String norm = normalizeHex(hex).substring(1);
        int r = Integer.parseInt(norm.substring(0, 2), 16);
        int g = Integer.parseInt(norm.substring(2, 4), 16);
        int b = Integer.parseInt(norm.substring(4, 6), 16);
        return new RGB(r, g, b);
    }

    public static String rgbToHex(RGB rgb) {
        return String.format("#%02X%02X%02X", rgb.red, rgb.green, rgb.blue);
    }

    public Map<String, String> getDetectedProjectBranches() {
        return new LinkedHashMap<>(projectBranches);
    }
}
