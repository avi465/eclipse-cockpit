package io.github.dailydriver.consoleteleport;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.jdt.core.IJavaModel;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.ui.JavaUI;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.IRegion;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWindowListener;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.console.ConsolePlugin;
import org.eclipse.ui.console.IConsole;
import org.eclipse.ui.console.IConsoleListener;
import org.eclipse.ui.console.IConsoleManager;
import org.eclipse.ui.console.TextConsole;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * Real-time watcher for Eclipse Console and Terminal streams that extracts root-cause
 * failure summaries and deepest workspace-owned stack frames for single-keystroke teleport (Alt+G).
 */
public final class ConsoleTeleportManager {

    private static final Pattern CAUSED_BY_PATTERN = Pattern.compile(
            "^\\s*Caused by:\\s+([\\w.$]+(?:Exception|Error|Throwable))(?::\\s*(.*))?$");

    private static final Pattern TOP_EXCEPTION_PATTERN = Pattern.compile(
            "^(?:\\[ERROR\\]\\s+|Exception in thread \"[^\"]+\"\\s+)?([\\w.$]+(?:Exception|Error))(?::\\s*(.*))?$");

    private static final Pattern SPRING_BOOT_FAILURE_PATTERN = Pattern.compile(
            "(?:APPLICATION FAILED TO START|BeanCreationException|SQLException)(?::\\s*(.*))?$");

    private static final Pattern BUILD_FAILURE_PATTERN = Pattern.compile(
            "(?:\\[ERROR\\]\\s+COMPILATION ERROR.*|\\[ERROR\\]\\s+Failed to execute goal\\s+.*|Execution failed for task\\s+.*)");

    private static final Pattern MAVEN_FILE_ERROR_PATTERN = Pattern.compile(
            "^\\[ERROR\\]\\s+([^:\\[\\]]+\\.java):\\[(\\d+),(\\d+)\\]\\s*(.*)$");

    private static final Pattern STACK_FRAME_PATTERN = Pattern.compile(
            "^\\s*at\\s+([\\w.$]+)\\.([\\w$<>]+)\\(([^():]+\\.java):(\\d+)\\)");

    private static final String MARKER_TYPE = IMarker.PROBLEM;
    private static final String ATTR_TELEPORT_MARKER = "io.github.dailydriver.consoleteleport.marker";

    private static final ConsoleTeleportManager INSTANCE = new ConsoleTeleportManager();

    @FunctionalInterface
    public interface RootCauseListener {
        void onRootCauseUpdated(RootCauseInfo info);
    }

    /**
     * Captured root-cause failure and deepest workspace source location.
     */
    public record RootCauseInfo(
            String exceptionSimpleName,
            String exceptionMessage,
            String fullyQualifiedType,
            String fileName,
            int lineNumber,
            String workspaceFilePath,
            long capturedAtMillis) {

        public String formatBannerText() {
            String name = (exceptionSimpleName != null && !exceptionSimpleName.isBlank())
                    ? exceptionSimpleName
                    : "Build/Runtime Failure";
            String loc = (fileName != null && !fileName.isBlank() && lineNumber > 0)
                    ? " @ " + fileName + ":" + lineNumber
                    : "";
            return "[Root Cause: " + name + loc + " — Alt+G]";
        }

        public String formatFullDetail() {
            String msg = (exceptionMessage != null && !exceptionMessage.isBlank())
                    ? exceptionSimpleName + ": " + exceptionMessage
                    : exceptionSimpleName;
            if (fileName != null && !fileName.isBlank() && lineNumber > 0) {
                return msg + " (" + fileName + ":" + lineNumber + ")";
            }
            return msg;
        }
    }

    private final Object stateLock = new Object();
    private final CopyOnWriteArrayList<RootCauseListener> listeners = new CopyOnWriteArrayList<>();
    private final Map<TextConsole, IDocumentListener> attachedConsoles = new ConcurrentHashMap<>();
    private final Map<StyledText, Integer> terminalLastLength = new ConcurrentHashMap<>();
    private final AtomicBoolean initialized = new AtomicBoolean(false);

    private IConsoleListener consoleListener;
    private IWindowListener windowListener;
    private IPartListener2 partListener;

    private String pendingExceptionName = "";
    private String pendingExceptionMessage = "";
    private boolean awaitingDeepestFrameForException = false;
    private RootCauseInfo latestRootCause;
    private IMarker activeTeleportMarker;

    private ConsoleTeleportManager() {
    }

    public static ConsoleTeleportManager getInstance() {
        return INSTANCE;
    }

    public void initialize() {
        if (!initialized.compareAndSet(false, true)) {
            return;
        }
        registerConsoleWatcher();
        registerTerminalPartWatcher();
    }

    public void dispose() {
        if (!initialized.compareAndSet(true, false)) {
            return;
        }
        clearActiveMarker();
        if (consoleListener != null && ConsolePlugin.getDefault() != null) {
            ConsolePlugin.getDefault().getConsoleManager().removeConsoleListener(consoleListener);
            consoleListener = null;
        }
        for (Map.Entry<TextConsole, IDocumentListener> entry : attachedConsoles.entrySet()) {
            IDocument doc = entry.getKey().getDocument();
            if (doc != null) {
                doc.removeDocumentListener(entry.getValue());
            }
        }
        attachedConsoles.clear();
        terminalLastLength.clear();

        if (PlatformUI.isWorkbenchRunning()) {
            IWorkbench workbench = PlatformUI.getWorkbench();
            if (windowListener != null) {
                workbench.removeWindowListener(windowListener);
            }
            if (partListener != null) {
                for (IWorkbenchWindow w : workbench.getWorkbenchWindows()) {
                    w.getPartService().removePartListener(partListener);
                }
            }
        }
        windowListener = null;
        partListener = null;
        listeners.clear();
    }

    public void addListener(RootCauseListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(RootCauseListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public RootCauseInfo getLatestRootCause() {
        initialize();
        synchronized (stateLock) {
            return latestRootCause;
        }
    }

    public void clearRootCause() {
        clearActiveMarker();
        synchronized (stateLock) {
            pendingExceptionName = "";
            pendingExceptionMessage = "";
            awaitingDeepestFrameForException = false;
            latestRootCause = null;
        }
        notifyListeners(null);
    }

    /**
     * Teleports the active editor to the latest captured root cause, scrolling to
     * and highlighting the exact offending line with an inline error marker.
     */
    public boolean teleportToLatestRootCause(IWorkbenchWindow window) {
        initialize();
        if (window == null) {
            return false;
        }
        RootCauseInfo info = getLatestRootCause();
        if (info == null) {
            Activator.notifyUser(window, "Console Teleport: No console or terminal failure captured yet.", false);
            return false;
        }

        IWorkbenchPage page = window.getActivePage();
        if (page == null) {
            return false;
        }

        try {
            IEditorPart editor = openTargetEditor(page, info);
            if (editor == null) {
                Activator.notifyUser(window,
                        "Console Teleport: Could not locate source file for " + info.formatFullDetail(), true);
                return false;
            }
            page.activate(editor);
            revealLineAndMark(editor, info);
            Activator.notifyUser(window, "Root Cause: " + info.formatFullDetail(), true);
            return true;
        } catch (CoreException e) {
            Activator.logError("Failed to teleport to root cause", e);
            Activator.notifyUser(window, "Console Teleport failed: " + e.getMessage(), true);
            return false;
        }
    }

    private IEditorPart openTargetEditor(IWorkbenchPage page, RootCauseInfo info) throws CoreException {
        if (info.fullyQualifiedType() != null && !info.fullyQualifiedType().isBlank()) {
            IType type = findWorkspaceJavaType(info.fullyQualifiedType());
            if (type != null && type.exists()) {
                return JavaUI.openInEditor(type);
            }
        }
        if (info.workspaceFilePath() != null && !info.workspaceFilePath().isBlank()) {
            IFile file = ResourcesPlugin.getWorkspace().getRoot()
                    .getFile(Path.fromPortableString(info.workspaceFilePath()));
            if (file != null && file.exists()) {
                return IDE.openEditor(page, file, true);
            }
        }
        return null;
    }

    private void revealLineAndMark(IEditorPart editor, RootCauseInfo info) {
        ITextEditor textEditor = editor instanceof ITextEditor te
                ? te
                : editor.getAdapter(ITextEditor.class);
        if (textEditor == null) {
            return;
        }

        int targetLineZeroBased = Math.max(0, info.lineNumber() - 1);
        IDocument doc = textEditor.getDocumentProvider() != null
                ? textEditor.getDocumentProvider().getDocument(textEditor.getEditorInput())
                : null;
        if (doc != null && doc.getNumberOfLines() > 0) {
            int clamped = Math.min(targetLineZeroBased, doc.getNumberOfLines() - 1);
            try {
                IRegion lineInfo = doc.getLineInformation(clamped);
                textEditor.selectAndReveal(lineInfo.getOffset(), lineInfo.getLength());
            } catch (BadLocationException e) {
                Activator.logWarning("Could not reveal target line " + info.lineNumber(), e);
            }
        }

        IFile file = editor.getEditorInput() != null ? editor.getEditorInput().getAdapter(IFile.class) : null;
        if (file != null && file.exists()) {
            createOrReplaceTeleportMarker(file, info);
        }
    }

    private void createOrReplaceTeleportMarker(IFile file, RootCauseInfo info) {
        clearActiveMarker();
        try {
            IMarker marker = file.createMarker(MARKER_TYPE);
            marker.setAttribute(IMarker.SEVERITY, IMarker.SEVERITY_ERROR);
            marker.setAttribute(IMarker.LINE_NUMBER, Math.max(1, info.lineNumber()));
            marker.setAttribute(IMarker.MESSAGE, "[Root Cause] " + info.formatFullDetail());
            marker.setAttribute(ATTR_TELEPORT_MARKER, Boolean.TRUE);
            synchronized (stateLock) {
                activeTeleportMarker = marker;
            }
        } catch (CoreException e) {
            Activator.logWarning("Could not attach root-cause marker", e);
        }
    }

    private void clearActiveMarker() {
        IMarker marker;
        synchronized (stateLock) {
            marker = activeTeleportMarker;
            activeTeleportMarker = null;
        }
        if (marker != null && marker.exists()) {
            try {
                marker.delete();
            } catch (CoreException ignored) {
                // ignore stale marker cleanup errors
            }
        }
    }

    private void registerConsoleWatcher() {
        if (ConsolePlugin.getDefault() == null) {
            return;
        }
        IConsoleManager manager = ConsolePlugin.getDefault().getConsoleManager();
        for (IConsole console : manager.getConsoles()) {
            attachToConsole(console);
        }
        consoleListener = new IConsoleListener() {
            @Override
            public void consolesAdded(IConsole[] consoles) {
                for (IConsole console : consoles) {
                    attachToConsole(console);
                }
            }

            @Override
            public void consolesRemoved(IConsole[] consoles) {
                for (IConsole console : consoles) {
                    if (console instanceof TextConsole textConsole) {
                        IDocumentListener dl = attachedConsoles.remove(textConsole);
                        if (dl != null && textConsole.getDocument() != null) {
                            textConsole.getDocument().removeDocumentListener(dl);
                        }
                    }
                }
            }
        };
        manager.addConsoleListener(consoleListener);
    }

    private void attachToConsole(IConsole console) {
        if (!(console instanceof TextConsole textConsole) || attachedConsoles.containsKey(textConsole)) {
            return;
        }
        IDocument doc = textConsole.getDocument();
        if (doc == null) {
            return;
        }

        IDocumentListener listener = new IDocumentListener() {
            @Override
            public void documentAboutToBeChanged(DocumentEvent event) {
            }

            @Override
            public void documentChanged(DocumentEvent event) {
                if (event.getText() == null || event.getText().isEmpty()) {
                    return;
                }
                IDocument changedDoc = event.getDocument();
                try {
                    int startLine = changedDoc.getLineOfOffset(event.getOffset());
                    int endOffset = Math.min(changedDoc.getLength(), event.getOffset() + event.getText().length());
                    int endLine = changedDoc.getLineOfOffset(endOffset);
                    StringBuilder chunk = new StringBuilder();
                    for (int line = startLine; line <= endLine; line++) {
                        IRegion reg = changedDoc.getLineInformation(line);
                        chunk.append(changedDoc.get(reg.getOffset(), reg.getLength())).append('\n');
                    }
                    analyzeTextChunk(chunk.toString());
                } catch (BadLocationException e) {
                    analyzeTextChunk(event.getText());
                }
            }
        };

        if (attachedConsoles.putIfAbsent(textConsole, listener) == null) {
            doc.addDocumentListener(listener);
            // Analyze existing buffer tail in case console already emitted an error before activation
            if (doc.getLength() > 0) {
                try {
                    int tailStart = Math.max(0, doc.getLength() - 16384);
                    analyzeTextChunk(doc.get(tailStart, doc.getLength() - tailStart));
                } catch (BadLocationException ignored) {
                }
            }
        }
    }

    private void registerTerminalPartWatcher() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return;
        }
        partListener = new IPartListener2() {
            @Override
            public void partOpened(IWorkbenchPartReference partRef) {
                hookIfTerminalPart(partRef.getPart(false));
            }

            @Override
            public void partActivated(IWorkbenchPartReference partRef) {
                hookIfTerminalPart(partRef.getPart(false));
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
            public void partHidden(IWorkbenchPartReference partRef) {
            }

            @Override
            public void partVisible(IWorkbenchPartReference partRef) {
                hookIfTerminalPart(partRef.getPart(false));
            }

            @Override
            public void partInputChanged(IWorkbenchPartReference partRef) {
            }
        };

        windowListener = new IWindowListener() {
            @Override
            public void windowOpened(IWorkbenchWindow window) {
                window.getPartService().addPartListener(partListener);
            }

            @Override
            public void windowClosed(IWorkbenchWindow window) {
                window.getPartService().removePartListener(partListener);
            }

            @Override
            public void windowActivated(IWorkbenchWindow window) {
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
                    if (w.getActivePage() != null) {
                        for (var viewRef : w.getActivePage().getViewReferences()) {
                            hookIfTerminalPart(viewRef.getPart(false));
                        }
                    }
                }
            });
        }
    }

    private void hookIfTerminalPart(IWorkbenchPart part) {
        if (part == null || !part.getClass().getName().toLowerCase().contains("terminal")) {
            return;
        }
        IWorkbenchWindow window = part.getSite() != null ? part.getSite().getWorkbenchWindow() : null;
        if (window == null || window.getShell() == null || window.getShell().isDisposed()) {
            return;
        }
        hookStyledTextsRecursively(window.getShell());
    }

    private void hookStyledTextsRecursively(Control control) {
        if (control == null || control.isDisposed()) {
            return;
        }
        if (control instanceof StyledText styled && !terminalLastLength.containsKey(styled)) {
            if (isOwnedByTerminalControl(styled)) {
                terminalLastLength.put(styled, styled.getCharCount());
                styled.addModifyListener(e -> {
                    if (styled.isDisposed()) {
                        return;
                    }
                    int prev = terminalLastLength.getOrDefault(styled, 0);
                    int curr = styled.getCharCount();
                    terminalLastLength.put(styled, curr);
                    if (curr > prev) {
                        String delta = styled.getText(prev, curr - 1);
                        analyzeTextChunk(delta);
                    }
                });
                styled.addDisposeListener(e -> terminalLastLength.remove(styled));
            }
        }
        if (control instanceof Composite comp) {
            for (Control child : comp.getChildren()) {
                hookStyledTextsRecursively(child);
            }
        }
    }

    private static boolean isOwnedByTerminalControl(Control control) {
        Control cursor = control;
        while (cursor != null) {
            String cls = cursor.getClass().getName().toLowerCase();
            if (cls.contains("terminal")) {
                return true;
            }
            cursor = cursor.getParent();
        }
        return false;
    }

    /**
     * Scans a chunk of console/terminal output lines and updates the latest root-cause banner.
     */
    public void analyzeTextChunk(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        RootCauseInfo updated = null;
        String[] lines = text.split("\\R");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            RootCauseInfo candidate = processLine(line);
            if (candidate != null) {
                updated = candidate;
            }
        }
        if (updated != null) {
            notifyListeners(updated);
        }
    }

    private RootCauseInfo processLine(String line) {
        Matcher causedBy = CAUSED_BY_PATTERN.matcher(line);
        if (causedBy.matches()) {
            String simple = simplifyClassName(causedBy.group(1));
            String msg = causedBy.group(2) != null ? causedBy.group(2).trim() : "";
            synchronized (stateLock) {
                pendingExceptionName = simple;
                pendingExceptionMessage = msg;
                awaitingDeepestFrameForException = true;
            }
            return null;
        }

        Matcher springFail = SPRING_BOOT_FAILURE_PATTERN.matcher(line);
        if (springFail.find()) {
            String detail = springFail.group(1) != null ? springFail.group(1).trim() : line;
            String label = line.contains("APPLICATION FAILED TO START") ? "SpringStartupFailure"
                    : (line.contains("SQLException") ? "SQLException" : "BeanCreationException");
            synchronized (stateLock) {
                pendingExceptionName = label;
                pendingExceptionMessage = detail;
                awaitingDeepestFrameForException = true;
                RootCauseInfo fallback = new RootCauseInfo(
                        label, detail, "", "", 0, "", System.currentTimeMillis());
                latestRootCause = fallback;
                return fallback;
            }
        }

        Matcher mavenError = MAVEN_FILE_ERROR_PATTERN.matcher(line);
        if (mavenError.matches()) {
            String rawPath = mavenError.group(1).trim();
            int lineNum = parsePositiveInt(mavenError.group(2));
            String msg = mavenError.group(4).trim();
            IFile file = resolveWorkspaceFileByPathOrName(rawPath);
            if (file != null) {
                RootCauseInfo info = new RootCauseInfo(
                        "CompilationError",
                        msg,
                        "",
                        file.getName(),
                        lineNum,
                        file.getFullPath().toPortableString(),
                        System.currentTimeMillis());
                synchronized (stateLock) {
                    latestRootCause = info;
                }
                return info;
            }
        }

        if (BUILD_FAILURE_PATTERN.matcher(line).find()) {
            synchronized (stateLock) {
                if (latestRootCause == null) {
                    pendingExceptionName = "BuildFailure";
                    pendingExceptionMessage = line;
                    awaitingDeepestFrameForException = true;
                    RootCauseInfo info = new RootCauseInfo(
                            "BuildFailure", line, "", "", 0, "", System.currentTimeMillis());
                    latestRootCause = info;
                    return info;
                }
            }
            return null;
        }

        Matcher topEx = TOP_EXCEPTION_PATTERN.matcher(line);
        if (topEx.matches()) {
            String rawType = topEx.group(1);
            if (rawType.contains(".")) {
                String simple = simplifyClassName(rawType);
                String msg = topEx.group(2) != null ? topEx.group(2).trim() : "";
                synchronized (stateLock) {
                    pendingExceptionName = simple;
                    pendingExceptionMessage = msg;
                    awaitingDeepestFrameForException = true;
                }
                return null;
            }
        }

        Matcher frame = STACK_FRAME_PATTERN.matcher(line);
        if (frame.find()) {
            String fqn = frame.group(1);
            String fileName = frame.group(3);
            int lineNum = parsePositiveInt(frame.group(4));
            if (lineNum <= 0) {
                return null;
            }
            IType workspaceType = findWorkspaceJavaType(fqn);
            if (workspaceType == null) {
                return null;
            }

            synchronized (stateLock) {
                boolean sameRootBlock = latestRootCause != null
                        && Objects.equals(latestRootCause.exceptionSimpleName(), pendingExceptionName)
                        && !awaitingDeepestFrameForException;
                if (sameRootBlock) {
                    return null;
                }

                String exName = !pendingExceptionName.isEmpty() ? pendingExceptionName : "RuntimeException";
                String exMsg = pendingExceptionMessage;
                String wsPath = workspaceType.getResource() != null
                        ? workspaceType.getResource().getFullPath().toPortableString()
                        : "";
                RootCauseInfo info = new RootCauseInfo(
                        exName,
                        exMsg,
                        workspaceType.getFullyQualifiedName(),
                        fileName,
                        lineNum,
                        wsPath,
                        System.currentTimeMillis());
                latestRootCause = info;
                awaitingDeepestFrameForException = false;
                return info;
            }
        }

        return null;
    }

    /**
     * Searches open workspace IJavaProjects for {@code fqn} (including inner/nested types).
     */
    public static IType findWorkspaceJavaType(String fqn) {
        if (fqn == null || fqn.isBlank()) {
            return null;
        }
        IJavaModel javaModel = JavaCore.create(ResourcesPlugin.getWorkspace().getRoot());
        IJavaProject[] projects;
        try {
            projects = javaModel.getJavaProjects();
        } catch (JavaModelException e) {
            return null;
        }

        String[] candidates = buildTypeCandidates(fqn);
        for (IJavaProject jp : projects) {
            if (!jp.getProject().isAccessible()) {
                continue;
            }
            for (String candidate : candidates) {
                try {
                    IType type = jp.findType(candidate);
                    if (type != null && type.exists() && !type.isBinary()) {
                        return type;
                    }
                } catch (JavaModelException ignored) {
                }
            }
        }
        return null;
    }

    private static String[] buildTypeCandidates(String fqn) {
        int dollarIdx = fqn.indexOf('$');
        if (dollarIdx > 0) {
            String outer = fqn.substring(0, dollarIdx);
            String dotted = fqn.replace('$', '.');
            return new String[] { fqn, dotted, outer };
        }
        return new String[] { fqn };
    }

    private static IFile resolveWorkspaceFileByPathOrName(String rawPath) {
        IPath fsPath = new Path(rawPath.replace('\\', '/'));
        IFile[] found = ResourcesPlugin.getWorkspace().getRoot().findFilesForLocationURI(
                java.io.File.class.cast(fsPath.toFile()).toURI());
        if (found != null && found.length > 0 && found[0].exists()) {
            return found[0];
        }
        String fileName = fsPath.lastSegment();
        if (fileName == null) {
            return null;
        }
        for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            if (!project.isAccessible()) {
                continue;
            }
            IFile direct = findFileBySuffix(project, fsPath);
            if (direct != null) {
                return direct;
            }
        }
        return null;
    }

    private static IFile findFileBySuffix(IProject project, IPath fsPath) {
        final IFile[] match = { null };
        try {
            project.accept(res -> {
                if (match[0] != null) {
                    return false;
                }
                if (res.getType() == IResource.FILE && res.getName().equals(fsPath.lastSegment())) {
                    if (fsPath.toPortableString().endsWith(res.getProjectRelativePath().toPortableString())) {
                        match[0] = (IFile) res;
                        return false;
                    }
                }
                return true;
            });
        } catch (CoreException ignored) {
        }
        return match[0];
    }

    private static String simplifyClassName(String fqn) {
        int lastDot = fqn.lastIndexOf('.');
        String simple = lastDot >= 0 ? fqn.substring(lastDot + 1) : fqn;
        int dollar = simple.indexOf('$');
        return dollar > 0 ? simple.substring(0, dollar) : simple;
    }

    private static int parsePositiveInt(String text) {
        try {
            int val = Integer.parseInt(text);
            return val > 0 ? val : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void notifyListeners(RootCauseInfo info) {
        if (listeners.isEmpty() || !PlatformUI.isWorkbenchRunning()) {
            return;
        }
        Display display = PlatformUI.getWorkbench().getDisplay();
        if (display != null && !display.isDisposed()) {
            display.asyncExec(() -> {
                for (RootCauseListener listener : listeners) {
                    try {
                        listener.onRootCauseUpdated(info);
                    } catch (RuntimeException e) {
                        Activator.logError("Root-cause listener error", e);
                    }
                }
            });
        }
    }
}
