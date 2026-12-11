package com.cockpit.eclipse.commandpalette;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.ParameterType;
import org.eclipse.core.commands.common.NotDefinedException;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.ui.DebugUITools;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.console.ConsolePlugin;
import org.eclipse.ui.console.IConsole;
import org.eclipse.ui.console.IConsoleManager;
import org.eclipse.ui.console.MessageConsole;
import org.eclipse.ui.console.MessageConsoleStream;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.keys.IBindingService;
import org.eclipse.ui.views.IViewDescriptor;
import org.eclipse.ui.views.IViewRegistry;

/**
 * Multi-source live indexer and fuzzy ranker powering the Command Palette across:
 * Eclipse Commands &amp; Views, Workspace &amp; Open Files, Run/Debug Launch Configurations,
 * Maven Lifecycle Goals, and Local Git Branches.
 */
public final class PaletteIndexService {

    private static final int MAX_INDEXED_FILES = 5000;
    private static final String[] MAVEN_GOALS = {
            "clean install",
            "test",
            "spring-boot:run",
            "dependency:tree",
            "clean verify",
            "package"
    };

    public enum ItemCategory {
        CMD("[Cmd]"),
        FILE("[File]"),
        RUN("[Run]"),
        MAVEN("[Maven]"),
        GIT("[Git]");

        private final String badge;

        ItemCategory(String badge) {
            this.badge = badge;
        }

        public String badge() {
            return badge;
        }
    }

    @FunctionalInterface
    public interface PaletteAction {
        void execute(IWorkbenchWindow window);
    }

    public record PaletteItem(
            ItemCategory category,
            String label,
            String detail,
            String shortcut,
            int basePriority,
            PaletteAction runAction,
            PaletteAction debugAction) {

        public String searchText() {
            return category.badge() + " " + label + " " + detail;
        }
    }

    private record ScoredItem(PaletteItem item, int score) {
    }

    private PaletteIndexService() {
    }

    /**
     * Collects live items from all 5 workspace/workbench providers.
     */
    public static List<PaletteItem> collectAllItems(IWorkbenchWindow window) {
        List<PaletteItem> items = new ArrayList<>();
        collectCommandsAndViews(window, items);
        collectFiles(window, items);
        collectLaunchConfigurations(items);
        collectMavenGoals(window, items);
        collectGitBranches(window, items);
        return items;
    }

    /**
     * Ranks {@code allItems} against {@code rawQuery} using subsequence character scoring + prefix boosts.
     */
    public static List<PaletteItem> filterAndRank(List<PaletteItem> allItems, String rawQuery) {
        String query = rawQuery != null ? rawQuery.trim() : "";
        if (query.isEmpty()) {
            return allItems.stream()
                    .sorted(Comparator.comparingInt(PaletteItem::basePriority).reversed()
                            .thenComparing(PaletteItem::label, String.CASE_INSENSITIVE_ORDER))
                    .toList();
        }

        ItemCategory categoryFilter = null;
        String effectiveQuery = query;
        if (query.startsWith(">")) {
            categoryFilter = ItemCategory.CMD;
            effectiveQuery = query.substring(1).trim();
        } else if (query.startsWith("@")) {
            categoryFilter = ItemCategory.FILE;
            effectiveQuery = query.substring(1).trim();
        }

        String qLower = effectiveQuery.toLowerCase(Locale.ROOT);
        List<ScoredItem> scored = new ArrayList<>();

        for (PaletteItem item : allItems) {
            if (categoryFilter != null && item.category() != categoryFilter) {
                continue;
            }
            if (qLower.isEmpty()) {
                scored.add(new ScoredItem(item, item.basePriority()));
                continue;
            }
            int score = computeFuzzyScore(qLower, item);
            if (score > Integer.MIN_VALUE) {
                scored.add(new ScoredItem(item, score + item.basePriority()));
            }
        }

        scored.sort(Comparator.comparingInt(ScoredItem::score).reversed()
                .thenComparing(si -> si.item().label(), String.CASE_INSENSITIVE_ORDER));

        List<PaletteItem> out = new ArrayList<>(scored.size());
        for (ScoredItem si : scored) {
            out.add(si.item());
        }
        return out;
    }

    private static int computeFuzzyScore(String queryLower, PaletteItem item) {
        String label = item.label();
        String labelLower = label.toLowerCase(Locale.ROOT);
        String detailLower = item.detail().toLowerCase(Locale.ROOT);

        int labelScore = subsequenceScore(queryLower, label, labelLower);
        if (labelScore > Integer.MIN_VALUE) {
            if (labelLower.startsWith(queryLower)) {
                labelScore += 150;
            } else if (labelLower.contains(queryLower)) {
                labelScore += 80;
            }
            return labelScore + 50;
        }

        String combined = (item.category().badge() + " " + label + " " + item.detail());
        int combinedScore = subsequenceScore(queryLower, combined, combined.toLowerCase(Locale.ROOT));
        if (combinedScore > Integer.MIN_VALUE && detailLower.contains(queryLower)) {
            combinedScore += 30;
        }
        return combinedScore;
    }

    private static int subsequenceScore(String queryLower, String targetOriginal, String targetLower) {
        int qLen = queryLower.length();
        int tLen = targetLower.length();
        if (qLen == 0) {
            return 0;
        }
        if (qLen > tLen) {
            return Integer.MIN_VALUE;
        }

        int score = 0;
        int qIdx = 0;
        int lastMatchIdx = -2;

        for (int tIdx = 0; tIdx < tLen && qIdx < qLen; tIdx++) {
            if (targetLower.charAt(tIdx) == queryLower.charAt(qIdx)) {
                score += 10;
                if (tIdx == lastMatchIdx + 1) {
                    score += 15; // consecutive character match bonus
                }
                if (tIdx == 0) {
                    score += 25; // start-of-string bonus
                } else {
                    char prev = targetOriginal.charAt(tIdx - 1);
                    char curr = targetOriginal.charAt(tIdx);
                    if (!Character.isLetterOrDigit(prev)
                            || (Character.isLowerCase(prev) && Character.isUpperCase(curr))) {
                        score += 18; // word boundary / camelCase bonus
                    }
                }
                lastMatchIdx = tIdx;
                qIdx++;
            }
        }

        return qIdx == qLen ? score - (tLen / 8) : Integer.MIN_VALUE;
    }

    private static void collectCommandsAndViews(IWorkbenchWindow window, List<PaletteItem> items) {
        if (window == null) {
            return;
        }
        ICommandService cmdService = window.getService(ICommandService.class);
        IBindingService bindingService = window.getService(IBindingService.class);
        IHandlerService handlerService = window.getService(IHandlerService.class);

        if (cmdService != null && handlerService != null) {
            for (Command cmd : cmdService.getDefinedCommands()) {
                try {
                    if (!cmd.isDefined() || !cmd.isEnabled()) {
                        continue;
                    }
                    if (hasRequiredParameters(cmd)) {
                        continue;
                    }
                    String name = cmd.getName();
                    if (name == null || name.isBlank()) {
                        continue;
                    }
                    String categoryName = cmd.getCategory() != null && cmd.getCategory().isDefined()
                            ? cmd.getCategory().getName()
                            : "Command";
                    String shortcut = bindingService != null
                            ? nullToEmpty(bindingService.getBestActiveBindingFormattedFor(cmd.getId()))
                            : "";
                    String cmdId = cmd.getId();
                    items.add(new PaletteItem(
                            ItemCategory.CMD,
                            name,
                            categoryName + " — " + cmdId,
                            shortcut,
                            20,
                            w -> executeWorkbenchCommand(w, cmdId),
                            null));
                } catch (NotDefinedException ignored) {
                }
            }
        }

        IViewRegistry viewRegistry = PlatformUI.getWorkbench().getViewRegistry();
        if (viewRegistry != null) {
            for (IViewDescriptor view : viewRegistry.getViews()) {
                String label = view.getLabel();
                if (label == null || label.isBlank()) {
                    continue;
                }
                String viewId = view.getId();
                items.add(new PaletteItem(
                        ItemCategory.CMD,
                        "Show View: " + label,
                        viewId,
                        "",
                        15,
                        w -> showView(w, viewId),
                        null));
            }
        }
    }

    private static boolean hasRequiredParameters(Command cmd) {
        var params = cmd.getParameters();
        if (params == null || params.length == 0) {
            return false;
        }
        for (var p : params) {
            if (!p.isOptional()) {
                ParameterType ignored = null;
                try {
                    ignored = p.getParameterType();
                } catch (NotDefinedException e) {
                    // ignore
                }
                return true;
            }
        }
        return false;
    }

    private static void collectFiles(IWorkbenchWindow window, List<PaletteItem> items) {
        Set<String> openPaths = new LinkedHashSet<>();
        IWorkbenchPage page = window != null ? window.getActivePage() : null;
        if (page != null) {
            for (IEditorReference ref : page.getEditorReferences()) {
                try {
                    IEditorInput input = ref.getEditorInput();
                    IFile file = input != null ? input.getAdapter(IFile.class) : null;
                    if (file != null && file.exists()) {
                        String fullPath = file.getFullPath().toPortableString();
                        if (openPaths.add(fullPath)) {
                            items.add(new PaletteItem(
                                    ItemCategory.FILE,
                                    file.getName(),
                                    file.getFullPath().makeRelative().toString() + " (open)",
                                    "",
                                    40,
                                    w -> openWorkspaceFile(w, file),
                                    null));
                        }
                    }
                } catch (CoreException ignored) {
                }
            }
        }

        final int[] count = { 0 };
        try {
            ResourcesPlugin.getWorkspace().getRoot().accept(res -> {
                if (count[0] >= MAX_INDEXED_FILES) {
                    return false;
                }
                int type = res.getType();
                if (type == IResource.FOLDER || type == IResource.PROJECT) {
                    String name = res.getName();
                    if ("target".equals(name) || "build".equals(name) || "bin".equals(name)
                            || ".git".equals(name) || "node_modules".equals(name) || ".settings".equals(name)) {
                        return false;
                    }
                    return res.isAccessible();
                }
                if (type == IResource.FILE) {
                    IFile file = (IFile) res;
                    String fullPath = file.getFullPath().toPortableString();
                    if (openPaths.add(fullPath)) {
                        count[0]++;
                        items.add(new PaletteItem(
                                ItemCategory.FILE,
                                file.getName(),
                                file.getFullPath().makeRelative().toString(),
                                "",
                                25,
                                w -> openWorkspaceFile(w, file),
                                null));
                    }
                }
                return true;
            });
        } catch (CoreException e) {
            Activator.logWarning("Failed indexing workspace files for Command Palette", e);
        }
    }

    private static void collectLaunchConfigurations(List<PaletteItem> items) {
        ILaunchManager lm = DebugPlugin.getDefault().getLaunchManager();
        if (lm == null) {
            return;
        }
        try {
            for (ILaunchConfiguration config : lm.getLaunchConfigurations()) {
                String typeName = config.getType() != null ? config.getType().getName() : "Launch";
                items.add(new PaletteItem(
                        ItemCategory.RUN,
                        config.getName(),
                        typeName + " (Enter: Run | Shift+Enter: Debug)",
                        "",
                        35,
                        w -> DebugUITools.launch(config, ILaunchManager.RUN_MODE),
                        w -> DebugUITools.launch(config, ILaunchManager.DEBUG_MODE)));
            }
        } catch (CoreException e) {
            Activator.logWarning("Failed reading launch configurations", e);
        }
    }

    private static void collectMavenGoals(IWorkbenchWindow window, List<PaletteItem> items) {
        IProject targetProject = resolveTargetMavenProject(window);
        if (targetProject == null) {
            return;
        }
        for (String goal : MAVEN_GOALS) {
            items.add(new PaletteItem(
                    ItemCategory.MAVEN,
                    "mvn " + goal,
                    "Project: " + targetProject.getName(),
                    "",
                    30,
                    w -> runMavenGoal(w, targetProject, goal),
                    null));
        }
    }

    private static void collectGitBranches(IWorkbenchWindow window, List<PaletteItem> items) {
        IProject activeProject = resolveActiveProject(window);
        List<IProject> candidates = new ArrayList<>();
        if (activeProject != null && activeProject.isAccessible()) {
            candidates.add(activeProject);
        }
        for (IProject p : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            if (p.isAccessible() && !p.equals(activeProject)) {
                candidates.add(p);
            }
        }

        Set<Path> seenRepos = new LinkedHashSet<>();
        for (IProject project : candidates) {
            Path gitDir = findGitDir(project);
            if (gitDir == null || !seenRepos.add(gitDir)) {
                continue;
            }
            String currentBranch = readCurrentBranch(gitDir);
            for (String branch : readLocalBranches(gitDir)) {
                boolean isCurrent = branch.equals(currentBranch);
                items.add(new PaletteItem(
                        ItemCategory.GIT,
                        (isCurrent ? "* " : "") + "Checkout " + branch,
                        project.getName() + (isCurrent ? " (current branch)" : ""),
                        "",
                        isCurrent ? 18 : 28,
                        w -> checkoutGitBranch(w, gitDir.getParent(), project, branch),
                        null));
            }
        }
    }

    private static void executeWorkbenchCommand(IWorkbenchWindow window, String cmdId) {
        IHandlerService hs = window.getService(IHandlerService.class);
        if (hs == null) {
            return;
        }
        try {
            hs.executeCommand(cmdId, null);
        } catch (Exception e) {
            Activator.logWarning("Command execution failed: " + cmdId, e);
            Activator.notifyUser(window, "Command failed: " + e.getMessage(), true);
        }
    }

    private static void showView(IWorkbenchWindow window, String viewId) {
        IWorkbenchPage page = window.getActivePage();
        if (page == null) {
            return;
        }
        try {
            page.showView(viewId);
        } catch (CoreException e) {
            Activator.logWarning("Could not open view: " + viewId, e);
            Activator.notifyUser(window, "Could not open view: " + e.getMessage(), true);
        }
    }

    private static void openWorkspaceFile(IWorkbenchWindow window, IFile file) {
        IWorkbenchPage page = window.getActivePage();
        if (page == null || !file.exists()) {
            return;
        }
        try {
            IDE.openEditor(page, file, true);
        } catch (CoreException e) {
            Activator.logWarning("Could not open file: " + file.getFullPath(), e);
        }
    }

    private static void runMavenGoal(IWorkbenchWindow window, IProject project, String goal) {
        IPath loc = project.getLocation();
        if (loc == null) {
            Activator.notifyUser(window, "Maven: Project has no local filesystem path.", true);
            return;
        }
        File workDir = loc.toFile();
        List<String> cmd = buildMavenCommand(workDir, goal);

        Job job = new Job("Maven: " + goal + " (" + project.getName() + ")") {
            @Override
            protected IStatus run(IProgressMonitor monitor) {
                MessageConsole console = getOrCreateConsole("Command Palette Maven");
                showConsole(console);
                try (MessageConsoleStream out = console.newMessageStream()) {
                    out.println(">> [" + project.getName() + "] " + String.join(" ", cmd));
                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.directory(workDir);
                    pb.redirectErrorStream(true);
                    Process process = pb.start();
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (monitor.isCanceled()) {
                                process.destroyForcibly();
                                return Status.CANCEL_STATUS;
                            }
                            out.println(line);
                        }
                    }
                    int exit = process.waitFor();
                    out.println(">> Finished with exit code " + exit);
                    project.refreshLocal(IResource.DEPTH_INFINITE, null);
                    Activator.notifyUser(window,
                            "Maven '" + goal + "' finished (exit " + exit + ").", exit != 0);
                    return exit == 0 ? Status.OK_STATUS : Status.warning("Maven exited with " + exit);
                } catch (IOException | InterruptedException | CoreException e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    Activator.logError("Failed running Maven goal: " + goal, e);
                    Activator.notifyUser(window, "Maven failed: " + e.getMessage(), true);
                    return Status.error("Maven execution failed", e);
                }
            }
        };
        job.setUser(true);
        job.schedule();
    }

    private static List<String> buildMavenCommand(File workDir, String goal) {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> cmd = new ArrayList<>();
        File wrapper = new File(workDir, isWindows ? "mvnw.cmd" : "mvnw");
        if (wrapper.isFile()) {
            cmd.add(wrapper.getAbsolutePath());
        } else {
            cmd.add(isWindows ? "mvn.cmd" : "mvn");
        }
        for (String token : goal.split("\\s+")) {
            if (!token.isBlank()) {
                cmd.add(token);
            }
        }
        return cmd;
    }

    private static void checkoutGitBranch(
            IWorkbenchWindow window,
            Path repoRoot,
            IProject project,
            String branch) {
        Job job = new Job("Git Checkout: " + branch) {
            @Override
            protected IStatus run(IProgressMonitor monitor) {
                try {
                    ProcessBuilder pb = new ProcessBuilder("git", "checkout", branch);
                    pb.directory(repoRoot.toFile());
                    pb.redirectErrorStream(true);
                    Process process = pb.start();
                    String output;
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) {
                            sb.append(line).append(' ');
                        }
                        output = sb.toString().trim();
                    }
                    int exit = process.waitFor();
                    project.refreshLocal(IResource.DEPTH_INFINITE, null);
                    if (exit == 0) {
                        Activator.notifyUser(window, "Git: Checked out branch '" + branch + "'.", false);
                        return Status.OK_STATUS;
                    }
                    Activator.notifyUser(window, "Git checkout failed: " + output, true);
                    return Status.warning("git checkout exited with " + exit);
                } catch (IOException | InterruptedException | CoreException e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    Activator.notifyUser(window, "Git checkout error: " + e.getMessage(), true);
                    return Status.error("Git checkout failed", e);
                }
            }
        };
        job.setUser(true);
        job.schedule();
    }

    private static IProject resolveActiveProject(IWorkbenchWindow window) {
        if (window == null || window.getActivePage() == null) {
            return null;
        }
        IEditorPart editor = window.getActivePage().getActiveEditor();
        if (editor == null || editor.getEditorInput() == null) {
            return null;
        }
        IFile file = editor.getEditorInput().getAdapter(IFile.class);
        return file != null ? file.getProject() : null;
    }

    private static IProject resolveTargetMavenProject(IWorkbenchWindow window) {
        IProject active = resolveActiveProject(window);
        if (active != null && active.isAccessible() && active.getFile("pom.xml").exists()) {
            return active;
        }
        for (IProject p : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            if (p.isAccessible() && p.getFile("pom.xml").exists()) {
                return p;
            }
        }
        return active;
    }

    private static Path findGitDir(IProject project) {
        IPath loc = project.getLocation();
        if (loc == null) {
            return null;
        }
        Path current = loc.toFile().toPath();
        for (int depth = 0; depth < 4 && current != null; depth++) {
            Path gitDir = current.resolve(".git");
            if (Files.isDirectory(gitDir)) {
                return gitDir;
            }
            current = current.getParent();
        }
        return null;
    }

    private static String readCurrentBranch(Path gitDir) {
        Path head = gitDir.resolve("HEAD");
        if (!Files.isRegularFile(head)) {
            return "";
        }
        try {
            String content = Files.readString(head, StandardCharsets.UTF_8).trim();
            if (content.startsWith("ref: refs/heads/")) {
                return content.substring("ref: refs/heads/".length());
            }
        } catch (IOException ignored) {
        }
        return "";
    }

    private static List<String> readLocalBranches(Path gitDir) {
        Set<String> branches = new LinkedHashSet<>();
        Path headsDir = gitDir.resolve("refs").resolve("heads");
        if (Files.isDirectory(headsDir)) {
            try (Stream<Path> walk = Files.walk(headsDir)) {
                walk.filter(Files::isRegularFile).forEach(p -> {
                    String rel = headsDir.relativize(p).toString().replace('\\', '/');
                    branches.add(rel);
                });
            } catch (IOException ignored) {
            }
        }
        Path packedRefs = gitDir.resolve("packed-refs");
        if (Files.isRegularFile(packedRefs)) {
            try {
                for (String line : Files.readAllLines(packedRefs, StandardCharsets.UTF_8)) {
                    if (line.startsWith("#") || line.startsWith("^")) {
                        continue;
                    }
                    int sp = line.indexOf(' ');
                    if (sp > 0) {
                        String ref = line.substring(sp + 1).trim();
                        if (ref.startsWith("refs/heads/")) {
                            branches.add(ref.substring("refs/heads/".length()));
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return new ArrayList<>(branches);
    }

    private static MessageConsole getOrCreateConsole(String name) {
        IConsoleManager mgr = ConsolePlugin.getDefault().getConsoleManager();
        for (IConsole existing : mgr.getConsoles()) {
            if (name.equals(existing.getName()) && existing instanceof MessageConsole mc) {
                return mc;
            }
        }
        MessageConsole console = new MessageConsole(name, null);
        mgr.addConsoles(new IConsole[] { console });
        return console;
    }

    private static void showConsole(MessageConsole console) {
        Display display = PlatformUI.isWorkbenchRunning()
                ? PlatformUI.getWorkbench().getDisplay()
                : Display.getDefault();
        if (display != null && !display.isDisposed()) {
            display.asyncExec(() -> ConsolePlugin.getDefault().getConsoleManager().showConsoleView(console));
        }
    }

    private static String nullToEmpty(String value) {
        return value != null ? value : "";
    }
}
