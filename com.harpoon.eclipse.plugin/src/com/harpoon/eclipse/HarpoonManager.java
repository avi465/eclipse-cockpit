package com.harpoon.eclipse;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWindowListener;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.ITextEditor;
import org.osgi.service.prefs.BackingStoreException;

/**
 * Central state manager for Eclipse Harpoon slots (1-5), cursor restoration,
 * workspace resource tracking, and per-workspace IEclipsePreferences persistence.
 */
public final class HarpoonManager {

    public static final int MAX_SLOTS = 5;

    private static final String PREF_KEY_PREFIX = "harpoon.slot.";
    private static final String PREF_PATH_SUFFIX = ".path";
    private static final String PREF_LINE_SUFFIX = ".line";
    private static final String PREF_OFFSET_SUFFIX = ".offset";

    private static final HarpoonManager INSTANCE = new HarpoonManager();

    /**
     * Listener notified whenever slots or active editor pin state changes.
     */
    @FunctionalInterface
    public interface HarpoonChangeListener {
        void onHarpoonChanged();
    }

    /**
     * Immutable representation of a pinned file slot.
     */
    public static final class HarpoonEntry {
        private final int slot;
        private final String workspacePath;
        private final int line;
        private final int offset;

        public HarpoonEntry(int slot, String workspacePath, int line, int offset) {
            this.slot = slot;
            this.workspacePath = Objects.requireNonNull(workspacePath, "workspacePath");
            this.line = Math.max(0, line);
            this.offset = Math.max(0, offset);
        }

        public int getSlot() {
            return slot;
        }

        public String getWorkspacePath() {
            return workspacePath;
        }

        public int getLine() {
            return line;
        }

        public int getOffset() {
            return offset;
        }

        public IPath getIPath() {
            return Path.fromPortableString(workspacePath);
        }

        public String getFileName() {
            String last = getIPath().lastSegment();
            return last != null ? last : workspacePath;
        }

        public String getProjectName() {
            IPath path = getIPath();
            return path.segmentCount() > 0 ? path.segment(0) : "";
        }

        public String getWorkspaceRelativeDisplayPath() {
            return getIPath().makeRelative().toString();
        }

        public IFile resolveFile() {
            IPath path = getIPath();
            if (path.segmentCount() < 2) {
                return null;
            }
            IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
            return root.getFile(path);
        }

        public boolean isProjectOpen() {
            IFile file = resolveFile();
            if (file == null) {
                return false;
            }
            IProject project = file.getProject();
            return project != null && project.isAccessible();
        }

        public boolean exists() {
            IFile file = resolveFile();
            return file != null && file.isAccessible();
        }

        public HarpoonEntry withSlot(int newSlot) {
            return new HarpoonEntry(newSlot, workspacePath, line, offset);
        }

        public HarpoonEntry withPosition(int newLine, int newOffset) {
            return new HarpoonEntry(slot, workspacePath, newLine, newOffset);
        }

        public HarpoonEntry withPath(String newWorkspacePath) {
            return new HarpoonEntry(slot, newWorkspacePath, line, offset);
        }
    }

    /**
     * Outcome of a pin operation.
     */
    public static final class PinResult {
        public enum Status {
            PINNED,
            MOVED_SLOT,
            ALREADY_PINNED,
            SLOTS_FULL,
            NO_ACTIVE_WORKSPACE_FILE
        }

        private final Status status;
        private final int slot;
        private final HarpoonEntry entry;

        private PinResult(Status status, int slot, HarpoonEntry entry) {
            this.status = status;
            this.slot = slot;
            this.entry = entry;
        }

        public Status getStatus() {
            return status;
        }

        public int getSlot() {
            return slot;
        }

        public HarpoonEntry getEntry() {
            return entry;
        }

        static PinResult pinned(int slot, HarpoonEntry entry) {
            return new PinResult(Status.PINNED, slot, entry);
        }

        static PinResult movedSlot(int slot, HarpoonEntry entry) {
            return new PinResult(Status.MOVED_SLOT, slot, entry);
        }

        static PinResult alreadyPinned(int slot, HarpoonEntry entry) {
            return new PinResult(Status.ALREADY_PINNED, slot, entry);
        }

        static PinResult slotsFull() {
            return new PinResult(Status.SLOTS_FULL, -1, null);
        }

        static PinResult noActiveFile() {
            return new PinResult(Status.NO_ACTIVE_WORKSPACE_FILE, -1, null);
        }
    }

    /**
     * Outcome of a jump-to-slot operation.
     */
    public static final class JumpResult {
        public enum Status {
            JUMPED,
            SLOT_EMPTY,
            PROJECT_CLOSED,
            FILE_MISSING,
            OPEN_FAILED
        }

        private final Status status;
        private final int slot;
        private final HarpoonEntry entry;
        private final String detail;

        private JumpResult(Status status, int slot, HarpoonEntry entry, String detail) {
            this.status = status;
            this.slot = slot;
            this.entry = entry;
            this.detail = detail;
        }

        public Status getStatus() {
            return status;
        }

        public int getSlot() {
            return slot;
        }

        public HarpoonEntry getEntry() {
            return entry;
        }

        public String getDetail() {
            return detail;
        }
    }

    private final Object lock = new Object();
    private final HarpoonEntry[] slots = new HarpoonEntry[MAX_SLOTS];
    private final CopyOnWriteArrayList<HarpoonChangeListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean initialized = new AtomicBoolean(false);

    private IResourceChangeListener resourceChangeListener;
    private IWindowListener windowListener;
    private IPartListener2 partListener;

    private HarpoonManager() {
    }

    public static HarpoonManager getInstance() {
        return INSTANCE;
    }

    /**
     * Initializes persisted state and registers workbench/workspace listeners once.
     */
    public void initialize() {
        if (!initialized.compareAndSet(false, true)) {
            return;
        }
        loadFromPreferences();
        registerResourceListener();
        registerWorkbenchListeners();
    }

    /**
     * Unregisters listeners on bundle shutdown.
     */
    public void dispose() {
        if (!initialized.compareAndSet(true, false)) {
            return;
        }
        if (resourceChangeListener != null) {
            ResourcesPlugin.getWorkspace().removeResourceChangeListener(resourceChangeListener);
            resourceChangeListener = null;
        }
        if (PlatformUI.isWorkbenchRunning()) {
            IWorkbench workbench = PlatformUI.getWorkbench();
            if (windowListener != null) {
                workbench.removeWindowListener(windowListener);
            }
            if (partListener != null) {
                for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
                    window.getPartService().removePartListener(partListener);
                }
            }
        }
        windowListener = null;
        partListener = null;
        listeners.clear();
    }

    public void addChangeListener(HarpoonChangeListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeChangeListener(HarpoonChangeListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    /**
     * Pins the active editor file into the next available slot (1-5).
     */
    public PinResult pinActiveEditor(IWorkbenchWindow window) {
        return pinActiveEditorInternal(window, -1);
    }

    /**
     * Pins the active editor file into a specific slot (1-5), moving or overwriting as needed
     * while preventing duplicate pins.
     */
    public PinResult pinActiveEditorToSlot(IWorkbenchWindow window, int targetSlot) {
        validateSlot(targetSlot);
        return pinActiveEditorInternal(window, targetSlot);
    }

    private PinResult pinActiveEditorInternal(IWorkbenchWindow window, int targetSlot) {
        initialize();
        IEditorPart editor = getActiveEditor(window);
        IFile file = extractFile(editor);
        if (file == null) {
            return PinResult.noActiveFile();
        }

        int[] cursor = extractCursorPosition(editor);
        PinResult result = pinFile(file, targetSlot, cursor[0], cursor[1]);

        if (result.getStatus() == PinResult.Status.ALREADY_PINNED && window != null) {
            IWorkbenchPage page = window.getActivePage();
            if (page != null && editor != null) {
                page.activate(editor);
            }
        }
        return result;
    }

    /**
     * Pins a workspace file to either the specified slot (1-5) or the next open slot (targetSlot <= 0).
     */
    public PinResult pinFile(IFile file, int targetSlot, int line, int offset) {
        initialize();
        if (file == null) {
            return PinResult.noActiveFile();
        }
        if (targetSlot > 0) {
            validateSlot(targetSlot);
        }

        String pathStr = file.getFullPath().toPortableString();
        PinResult result;

        synchronized (lock) {
            int existingIdx = findSlotIndexByPathLocked(pathStr);

            if (targetSlot <= 0) {
                if (existingIdx >= 0) {
                    HarpoonEntry updated = slots[existingIdx].withPosition(line, offset);
                    slots[existingIdx] = updated;
                    saveToPreferencesLocked();
                    result = PinResult.alreadyPinned(existingIdx + 1, updated);
                } else {
                    int freeIdx = findFirstEmptySlotIndexLocked();
                    if (freeIdx < 0) {
                        return PinResult.slotsFull();
                    }
                    HarpoonEntry created = new HarpoonEntry(freeIdx + 1, pathStr, line, offset);
                    slots[freeIdx] = created;
                    saveToPreferencesLocked();
                    result = PinResult.pinned(freeIdx + 1, created);
                }
            } else {
                int targetIdx = targetSlot - 1;
                if (existingIdx == targetIdx) {
                    HarpoonEntry updated = slots[targetIdx].withPosition(line, offset);
                    slots[targetIdx] = updated;
                    saveToPreferencesLocked();
                    result = PinResult.alreadyPinned(targetSlot, updated);
                } else if (existingIdx >= 0) {
                    slots[existingIdx] = null;
                    HarpoonEntry moved = new HarpoonEntry(targetSlot, pathStr, line, offset);
                    slots[targetIdx] = moved;
                    saveToPreferencesLocked();
                    result = PinResult.movedSlot(targetSlot, moved);
                } else {
                    HarpoonEntry assigned = new HarpoonEntry(targetSlot, pathStr, line, offset);
                    slots[targetIdx] = assigned;
                    saveToPreferencesLocked();
                    result = PinResult.pinned(targetSlot, assigned);
                }
            }
        }

        notifyListeners();
        return result;
    }

    /**
     * Unpins the given slot (1-5). Returns true if the slot was occupied.
     */
    public boolean unpinSlot(int slot) {
        initialize();
        validateSlot(slot);
        boolean changed = false;
        synchronized (lock) {
            int idx = slot - 1;
            if (slots[idx] != null) {
                slots[idx] = null;
                saveToPreferencesLocked();
                changed = true;
            }
        }
        if (changed) {
            notifyListeners();
        }
        return changed;
    }

    /**
     * Unpins the specified workspace file if present. Returns the former 1-based slot, or -1.
     */
    public int unpinFile(IFile file) {
        initialize();
        if (file == null) {
            return -1;
        }
        String pathStr = file.getFullPath().toPortableString();
        int removedSlot = -1;
        synchronized (lock) {
            int idx = findSlotIndexByPathLocked(pathStr);
            if (idx >= 0) {
                slots[idx] = null;
                removedSlot = idx + 1;
                saveToPreferencesLocked();
            }
        }
        if (removedSlot > 0) {
            notifyListeners();
        }
        return removedSlot;
    }

    /**
     * Clears all 5 Harpoon slots. Returns the number of slots that were cleared.
     */
    public int clearAll() {
        initialize();
        int cleared = 0;
        synchronized (lock) {
            for (int i = 0; i < MAX_SLOTS; i++) {
                if (slots[i] != null) {
                    slots[i] = null;
                    cleared++;
                }
            }
            if (cleared > 0) {
                saveToPreferencesLocked();
            }
        }
        if (cleared > 0) {
            notifyListeners();
        }
        return cleared;
    }

    /**
     * Moves the entry in {@code slot} one position up (toward Slot 1), swapping with the neighbor.
     */
    public boolean moveSlotUp(int slot) {
        initialize();
        validateSlot(slot);
        if (slot <= 1) {
            return false;
        }
        return swapSlots(slot, slot - 1);
    }

    /**
     * Moves the entry in {@code slot} one position down (toward Slot 5), swapping with the neighbor.
     */
    public boolean moveSlotDown(int slot) {
        initialize();
        validateSlot(slot);
        if (slot >= MAX_SLOTS) {
            return false;
        }
        return swapSlots(slot, slot + 1);
    }

    private boolean swapSlots(int slotA, int slotB) {
        boolean changed = false;
        synchronized (lock) {
            int idxA = slotA - 1;
            int idxB = slotB - 1;
            HarpoonEntry entryA = slots[idxA];
            HarpoonEntry entryB = slots[idxB];
            if (entryA != null || entryB != null) {
                slots[idxA] = entryB != null ? entryB.withSlot(slotA) : null;
                slots[idxB] = entryA != null ? entryA.withSlot(slotB) : null;
                saveToPreferencesLocked();
                changed = true;
            }
        }
        if (changed) {
            notifyListeners();
        }
        return changed;
    }

    /**
     * Opens/focuses the file pinned to {@code slot} and restores its last known cursor line and offset.
     */
    public JumpResult jumpToSlot(int slot, IWorkbenchWindow window) {
        initialize();
        validateSlot(slot);
        if (window == null) {
            return new JumpResult(JumpResult.Status.OPEN_FAILED, slot, null, "No active workbench window.");
        }

        // Persist current cursor position before switching away from a pinned editor.
        IEditorPart currentEditor = getActiveEditor(window);
        if (currentEditor != null) {
            captureCursorPosition(currentEditor);
        }

        HarpoonEntry entry;
        synchronized (lock) {
            entry = slots[slot - 1];
        }

        if (entry == null) {
            return new JumpResult(JumpResult.Status.SLOT_EMPTY, slot, null, "Slot " + slot + " is empty.");
        }

        IFile file = entry.resolveFile();
        if (file == null) {
            unpinSlot(slot);
            return new JumpResult(JumpResult.Status.FILE_MISSING, slot, entry,
                    "Invalid workspace path in Slot " + slot + ". Slot cleared.");
        }

        IProject project = file.getProject();
        if (project == null || !project.isAccessible()) {
            String projName = project != null ? project.getName() : entry.getProjectName();
            return new JumpResult(JumpResult.Status.PROJECT_CLOSED, slot, entry,
                    "Project '" + projName + "' is closed or unavailable.");
        }

        if (!file.exists()) {
            unpinSlot(slot);
            return new JumpResult(JumpResult.Status.FILE_MISSING, slot, entry,
                    "File '" + entry.getFileName() + "' no longer exists. Slot " + slot + " cleared.");
        }

        IWorkbenchPage page = window.getActivePage();
        if (page == null) {
            return new JumpResult(JumpResult.Status.OPEN_FAILED, slot, entry, "No active workbench page.");
        }

        try {
            IEditorPart opened = IDE.openEditor(page, file, true);
            if (opened != null) {
                page.activate(opened);
                restoreCursorPosition(opened, entry.getLine(), entry.getOffset());
            }
            notifyListeners();
            return new JumpResult(JumpResult.Status.JUMPED, slot, entry, entry.getFileName());
        } catch (PartInitException e) {
            Activator.logError("Failed to open pinned file: " + entry.getWorkspacePath(), e);
            return new JumpResult(JumpResult.Status.OPEN_FAILED, slot, entry, e.getMessage());
        }
    }

    /**
     * Returns the entry for a 1-based slot (1-5), or empty if unoccupied.
     */
    public Optional<HarpoonEntry> getSlot(int slot) {
        initialize();
        validateSlot(slot);
        synchronized (lock) {
            return Optional.ofNullable(slots[slot - 1]);
        }
    }

    /**
     * Returns a fixed-length 5-element snapshot array of slots (null for empty slots).
     */
    public HarpoonEntry[] getSlotsSnapshot() {
        initialize();
        synchronized (lock) {
            HarpoonEntry[] copy = new HarpoonEntry[MAX_SLOTS];
            System.arraycopy(slots, 0, copy, 0, MAX_SLOTS);
            return copy;
        }
    }

    /**
     * Returns the 1-based slot index for {@code file}, if pinned.
     */
    public OptionalInt getPinnedSlot(IFile file) {
        initialize();
        if (file == null) {
            return OptionalInt.empty();
        }
        String pathStr = file.getFullPath().toPortableString();
        synchronized (lock) {
            int idx = findSlotIndexByPathLocked(pathStr);
            return idx >= 0 ? OptionalInt.of(idx + 1) : OptionalInt.empty();
        }
    }

    /**
     * Returns the 1-based slot index of the currently active editor in {@code window}, if pinned.
     */
    public OptionalInt getActiveEditorSlot(IWorkbenchWindow window) {
        IEditorPart editor = getActiveEditor(window);
        IFile file = extractFile(editor);
        return getPinnedSlot(file);
    }

    /**
     * Captures and persists the latest cursor line/offset for {@code editor} if its file is pinned.
     */
    public void captureCursorPosition(IEditorPart editor) {
        if (editor == null) {
            return;
        }
        IFile file = extractFile(editor);
        if (file == null) {
            return;
        }
        int[] cursor = extractCursorPosition(editor);
        String pathStr = file.getFullPath().toPortableString();

        synchronized (lock) {
            int idx = findSlotIndexByPathLocked(pathStr);
            if (idx < 0) {
                return;
            }
            HarpoonEntry current = slots[idx];
            if (current.getLine() == cursor[0] && current.getOffset() == cursor[1]) {
                return;
            }
            slots[idx] = current.withPosition(cursor[0], cursor[1]);
            saveToPreferencesLocked();
        }
    }

    public static IEditorPart getActiveEditor(IWorkbenchWindow window) {
        if (window == null) {
            return null;
        }
        IWorkbenchPage page = window.getActivePage();
        return page != null ? page.getActiveEditor() : null;
    }

    public static IFile extractFile(IEditorPart editor) {
        if (editor == null) {
            return null;
        }
        IEditorInput input = editor.getEditorInput();
        if (input == null) {
            return null;
        }
        if (input instanceof IFileEditorInput fileInput) {
            return fileInput.getFile();
        }
        return input.getAdapter(IFile.class);
    }

    private static ITextEditor adaptTextEditor(IEditorPart editor) {
        if (editor instanceof ITextEditor textEditor) {
            return textEditor;
        }
        return editor != null ? editor.getAdapter(ITextEditor.class) : null;
    }

    private static int[] extractCursorPosition(IEditorPart editor) {
        ITextEditor textEditor = adaptTextEditor(editor);
        if (textEditor == null || textEditor.getSelectionProvider() == null) {
            return new int[] { 0, 0 };
        }
        ISelection selection = textEditor.getSelectionProvider().getSelection();
        if (!(selection instanceof ITextSelection textSelection)) {
            return new int[] { 0, 0 };
        }
        int offset = Math.max(0, textSelection.getOffset());
        int line = textSelection.getStartLine();
        if (line < 0) {
            IDocumentProvider provider = textEditor.getDocumentProvider();
            IDocument doc = provider != null ? provider.getDocument(textEditor.getEditorInput()) : null;
            if (doc != null) {
                try {
                    int clamped = Math.min(offset, doc.getLength());
                    line = doc.getLineOfOffset(clamped);
                } catch (BadLocationException ignored) {
                    line = 0;
                }
            } else {
                line = 0;
            }
        }
        return new int[] { Math.max(0, line), offset };
    }

    private static void restoreCursorPosition(IEditorPart editor, int targetLine, int targetOffset) {
        ITextEditor textEditor = adaptTextEditor(editor);
        if (textEditor == null) {
            return;
        }
        IDocumentProvider provider = textEditor.getDocumentProvider();
        IDocument doc = provider != null ? provider.getDocument(textEditor.getEditorInput()) : null;
        if (doc == null) {
            return;
        }
        int lineCount = doc.getNumberOfLines();
        if (lineCount <= 0) {
            return;
        }

        int clampedLine = Math.max(0, Math.min(targetLine, lineCount - 1));
        int resolvedOffset;
        try {
            if (targetOffset >= 0 && targetOffset <= doc.getLength()
                    && doc.getLineOfOffset(targetOffset) == clampedLine) {
                resolvedOffset = targetOffset;
            } else {
                resolvedOffset = doc.getLineOffset(clampedLine);
            }
            textEditor.selectAndReveal(resolvedOffset, 0);
        } catch (BadLocationException e) {
            Activator.logWarning("Could not restore cursor position at line " + clampedLine + ": " + e.getMessage());
        }
    }

    private int findSlotIndexByPathLocked(String portablePath) {
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (slots[i] != null && slots[i].getWorkspacePath().equals(portablePath)) {
                return i;
            }
        }
        return -1;
    }

    private int findFirstEmptySlotIndexLocked() {
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (slots[i] == null) {
                return i;
            }
        }
        return -1;
    }

    private void loadFromPreferences() {
        IEclipsePreferences prefs = InstanceScope.INSTANCE.getNode(Activator.PLUGIN_ID);
        synchronized (lock) {
            for (int i = 0; i < MAX_SLOTS; i++) {
                int slotNum = i + 1;
                String prefix = PREF_KEY_PREFIX + slotNum;
                String path = prefs.get(prefix + PREF_PATH_SUFFIX, null);
                if (path != null && !path.isBlank()) {
                    IPath parsed = Path.fromPortableString(path);
                    if (parsed.segmentCount() >= 2) {
                        int line = Math.max(0, prefs.getInt(prefix + PREF_LINE_SUFFIX, 0));
                        int offset = Math.max(0, prefs.getInt(prefix + PREF_OFFSET_SUFFIX, 0));
                        slots[i] = new HarpoonEntry(slotNum, path, line, offset);
                    } else {
                        slots[i] = null;
                    }
                } else {
                    slots[i] = null;
                }
            }
        }
    }

    private void saveToPreferencesLocked() {
        IEclipsePreferences prefs = InstanceScope.INSTANCE.getNode(Activator.PLUGIN_ID);
        for (int i = 0; i < MAX_SLOTS; i++) {
            int slotNum = i + 1;
            String prefix = PREF_KEY_PREFIX + slotNum;
            HarpoonEntry entry = slots[i];
            if (entry != null) {
                prefs.put(prefix + PREF_PATH_SUFFIX, entry.getWorkspacePath());
                prefs.putInt(prefix + PREF_LINE_SUFFIX, entry.getLine());
                prefs.putInt(prefix + PREF_OFFSET_SUFFIX, entry.getOffset());
            } else {
                prefs.remove(prefix + PREF_PATH_SUFFIX);
                prefs.remove(prefix + PREF_LINE_SUFFIX);
                prefs.remove(prefix + PREF_OFFSET_SUFFIX);
            }
        }
        try {
            prefs.flush();
        } catch (BackingStoreException e) {
            Activator.logError("Failed to persist Eclipse Harpoon preferences", e);
        }
    }

    private void registerResourceListener() {
        resourceChangeListener = this::handleResourceChange;
        ResourcesPlugin.getWorkspace().addResourceChangeListener(
                resourceChangeListener, IResourceChangeEvent.POST_CHANGE);
    }

    private void handleResourceChange(IResourceChangeEvent event) {
        IResourceDelta rootDelta = event.getDelta();
        if (rootDelta == null) {
            return;
        }
        final boolean[] modified = { false };
        try {
            rootDelta.accept(delta -> {
                IResource resource = delta.getResource();
                if (resource.getType() == IResource.PROJECT) {
                    // Do not purge pins when a project is closed or opened.
                    if ((delta.getFlags() & IResourceDelta.OPEN) != 0 && !((IProject) resource).isOpen()) {
                        return false;
                    }
                    return true;
                }
                if (resource.getType() != IResource.FILE) {
                    return true;
                }
                String oldPath = resource.getFullPath().toPortableString();
                if (delta.getKind() == IResourceDelta.REMOVED) {
                    if ((delta.getFlags() & IResourceDelta.MOVED_TO) != 0 && delta.getMovedToPath() != null) {
                        String newPath = delta.getMovedToPath().toPortableString();
                        synchronized (lock) {
                            int idx = findSlotIndexByPathLocked(oldPath);
                            if (idx >= 0) {
                                slots[idx] = slots[idx].withPath(newPath);
                                saveToPreferencesLocked();
                                modified[0] = true;
                            }
                        }
                    } else {
                        synchronized (lock) {
                            int idx = findSlotIndexByPathLocked(oldPath);
                            if (idx >= 0) {
                                slots[idx] = null;
                                saveToPreferencesLocked();
                                modified[0] = true;
                            }
                        }
                    }
                }
                return false;
            });
        } catch (CoreException e) {
            Activator.logError("Error processing workspace resource change in Harpoon", e);
        }

        if (modified[0]) {
            notifyListeners();
        }
    }

    private void registerWorkbenchListeners() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return;
        }
        partListener = new IPartListener2() {
            @Override
            public void partActivated(IWorkbenchPartReference partRef) {
                notifyListeners();
            }

            @Override
            public void partBroughtToTop(IWorkbenchPartReference partRef) {
                notifyListeners();
            }

            @Override
            public void partClosed(IWorkbenchPartReference partRef) {
                IWorkbenchPart part = partRef.getPart(false);
                if (part instanceof IEditorPart editorPart) {
                    captureCursorPosition(editorPart);
                }
                notifyListeners();
            }

            @Override
            public void partDeactivated(IWorkbenchPartReference partRef) {
                IWorkbenchPart part = partRef.getPart(false);
                if (part instanceof IEditorPart editorPart) {
                    captureCursorPosition(editorPart);
                }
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
                notifyListeners();
            }
        };

        windowListener = new IWindowListener() {
            @Override
            public void windowActivated(IWorkbenchWindow window) {
                notifyListeners();
            }

            @Override
            public void windowDeactivated(IWorkbenchWindow window) {
            }

            @Override
            public void windowClosed(IWorkbenchWindow window) {
                if (partListener != null) {
                    window.getPartService().removePartListener(partListener);
                }
            }

            @Override
            public void windowOpened(IWorkbenchWindow window) {
                if (partListener != null) {
                    window.getPartService().addPartListener(partListener);
                }
            }
        };

        Display display = PlatformUI.getWorkbench().getDisplay();
        if (display != null && !display.isDisposed()) {
            display.asyncExec(() -> {
                if (!PlatformUI.isWorkbenchRunning() || !initialized.get()) {
                    return;
                }
                IWorkbench workbench = PlatformUI.getWorkbench();
                workbench.addWindowListener(windowListener);
                for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
                    window.getPartService().addPartListener(partListener);
                }
                notifyListeners();
            });
        }
    }

    public void notifyListeners() {
        if (listeners.isEmpty()) {
            return;
        }
        Display display = PlatformUI.isWorkbenchRunning()
                ? PlatformUI.getWorkbench().getDisplay()
                : Display.getDefault();
        if (display != null && !display.isDisposed()) {
            if (Display.getCurrent() == display) {
                fireListenersOnUiThread();
            } else {
                display.asyncExec(this::fireListenersOnUiThread);
            }
        }
    }

    private void fireListenersOnUiThread() {
        for (HarpoonChangeListener listener : listeners) {
            try {
                listener.onHarpoonChanged();
            } catch (RuntimeException e) {
                Activator.logError("Harpoon change listener failed", e);
            }
        }
    }

    private static void validateSlot(int slot) {
        if (slot < 1 || slot > MAX_SLOTS) {
            throw new IllegalArgumentException("Harpoon slot must be between 1 and " + MAX_SLOTS + ", got: " + slot);
        }
    }
}
