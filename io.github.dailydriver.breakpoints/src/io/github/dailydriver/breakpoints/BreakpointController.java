package io.github.dailydriver.breakpoints;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.IBreakpointManager;
import org.eclipse.debug.core.IDebugEventSetListener;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.ILineBreakpoint;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.debug.core.model.IThread;
import org.eclipse.debug.ui.DebugUITools;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.debug.core.JDIDebugModel;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.osgi.service.prefs.BackingStoreException;

/**
 * Thread-safe controller managing "Mute-Until-Here" one-shot cursor breakpoints
 * and persistent named Breakpoint Profiles.
 */
public final class BreakpointController {

    private static final String PREF_PROFILES_JSON = "dailydriver.breakpoints.profiles.json";
    private static final String PREF_ACTIVE_PROFILE = "dailydriver.breakpoints.activeProfile";
    private static final String ATTR_TEMP_MUTE_UNTIL_HERE = "io.github.dailydriver.breakpoints.tempMuteUntilHere";

    private static final BreakpointController INSTANCE = new BreakpointController();

    /**
     * Listener notified when profiles or mute-until-here state change.
     */
    @FunctionalInterface
    public interface ProfileChangeListener {
        void onProfilesChanged();
    }

    /**
     * Snapshot of a single breakpoint inside a profile.
     */
    public record BreakpointSpec(
            String resourcePath,
            int lineNumber,
            String condition,
            boolean conditionEnabled) {
    }

    /**
     * Named set of saved breakpoint specifications.
     */
    public record BreakpointProfile(String name, List<BreakpointSpec> specs) {
        public BreakpointProfile {
            name = Objects.requireNonNull(name, "name").trim();
            specs = Collections.unmodifiableList(new ArrayList<>(specs));
        }
    }

    /**
     * Summary returned after applying a profile.
     */
    public record ApplyResult(int enabledCount, int disabledCount, int missingCount) {
    }

    /**
     * Summary returned after arming Mute-Until-Here.
     */
    public record MuteUntilHereResult(int mutedCount, boolean resumedThread, String locationLabel) {
    }

    private final Object lock = new Object();
    private final Map<String, BreakpointProfile> profiles = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<ProfileChangeListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean initialized = new AtomicBoolean(false);

    private String activeProfileName;
    private IJavaLineBreakpoint tempBreakpoint;
    private final List<IBreakpoint> mutedForCursor = new ArrayList<>();
    private IWorkbenchWindow muteOwnerWindow;
    private IDebugEventSetListener debugListener;

    private BreakpointController() {
    }

    public static BreakpointController getInstance() {
        return INSTANCE;
    }

    public void initialize() {
        if (!initialized.compareAndSet(false, true)) {
            return;
        }
        loadProfiles();
        registerDebugListener();
    }

    public void dispose() {
        if (!initialized.compareAndSet(true, false)) {
            return;
        }
        restoreMutedBreakpointsIfActive();
        if (debugListener != null && DebugPlugin.getDefault() != null) {
            DebugPlugin.getDefault().removeDebugEventListener(debugListener);
            debugListener = null;
        }
        listeners.clear();
    }

    public void addChangeListener(ProfileChangeListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeChangeListener(ProfileChangeListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    /**
     * Arms a one-shot temporary Java line breakpoint at {@code file:lineNumber},
     * mutes all currently enabled breakpoints until it is hit or debug terminates,
     * and resumes any suspended debug thread in context.
     */
    public MuteUntilHereResult armMuteUntilHere(
            IFile file,
            String fullyQualifiedTypeName,
            int lineNumber,
            IWorkbenchWindow window) throws CoreException {
        initialize();
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(fullyQualifiedTypeName, "fullyQualifiedTypeName");

        IBreakpointManager manager = DebugPlugin.getDefault().getBreakpointManager();
        int mutedCount;

        synchronized (lock) {
            // If re-arming while an earlier one-shot session is still armed, replace only the temp breakpoint
            // and preserve the originally muted breakpoints list.
            if (tempBreakpoint != null) {
                deleteBreakpointSafely(tempBreakpoint);
                tempBreakpoint = null;
            } else {
                mutedForCursor.clear();
                for (IBreakpoint bp : manager.getBreakpoints()) {
                    if (isTempMuteBreakpoint(bp)) {
                        deleteBreakpointSafely(bp);
                        continue;
                    }
                    if (bp.isEnabled()) {
                        mutedForCursor.add(bp);
                        bp.setEnabled(false);
                    }
                }
            }

            Map<String, Object> attrs = new HashMap<>();
            attrs.put(ATTR_TEMP_MUTE_UNTIL_HERE, Boolean.TRUE);
            IJavaLineBreakpoint created = JDIDebugModel.createLineBreakpoint(
                    file,
                    fullyQualifiedTypeName,
                    lineNumber,
                    -1,
                    -1,
                    1,
                    true,
                    attrs);
            created.setDisableOnHit(true);
            tempBreakpoint = created;
            muteOwnerWindow = window;
            mutedCount = mutedForCursor.size();
        }

        boolean resumed = resumeActiveSuspendedThread();
        String label = file.getName() + ":" + lineNumber;
        return new MuteUntilHereResult(mutedCount, resumed, label);
    }

    /**
     * Saves all currently enabled workspace breakpoints into a named profile.
     */
    public BreakpointProfile saveCurrentProfile(String rawName) throws CoreException {
        initialize();
        String name = rawName != null ? rawName.trim() : "";
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Profile name cannot be blank.");
        }

        IBreakpointManager manager = DebugPlugin.getDefault().getBreakpointManager();
        List<BreakpointSpec> specs = new ArrayList<>();

        for (IBreakpoint bp : manager.getBreakpoints()) {
            if (!bp.isEnabled() || isTempMuteBreakpoint(bp)) {
                continue;
            }
            IMarker marker = bp.getMarker();
            if (marker == null || !marker.exists()) {
                continue;
            }
            IResource resource = marker.getResource();
            if (resource == null) {
                continue;
            }
            String resourcePath = resource.getFullPath().toPortableString();
            int lineNumber = extractLineNumber(bp, marker);
            if (lineNumber <= 0) {
                continue;
            }
            String condition = null;
            boolean conditionEnabled = false;
            if (bp instanceof IJavaLineBreakpoint javaBp) {
                condition = javaBp.getCondition();
                conditionEnabled = javaBp.isConditionEnabled();
            }
            specs.add(new BreakpointSpec(resourcePath, lineNumber, condition, conditionEnabled));
        }

        BreakpointProfile profile = new BreakpointProfile(name, specs);
        synchronized (lock) {
            profiles.put(name, profile);
            activeProfileName = name;
            saveProfilesLocked();
        }
        notifyListeners();
        return profile;
    }

    /**
     * Enables only breakpoints matching the named profile and disables all other breakpoints.
     */
    public ApplyResult applyProfile(String name) throws CoreException {
        initialize();
        BreakpointProfile profile;
        synchronized (lock) {
            profile = profiles.get(name);
            if (profile == null) {
                throw new IllegalArgumentException("Unknown breakpoint profile: " + name);
            }
            activeProfileName = name;
            saveProfilesLocked();
        }

        IBreakpointManager manager = DebugPlugin.getDefault().getBreakpointManager();
        Map<String, BreakpointSpec> targetIndex = new HashMap<>();
        for (BreakpointSpec spec : profile.specs()) {
            targetIndex.put(specKey(spec.resourcePath(), spec.lineNumber()), spec);
        }

        int enabled = 0;
        int disabled = 0;
        int matchedCount = 0;

        for (IBreakpoint bp : manager.getBreakpoints()) {
            if (isTempMuteBreakpoint(bp)) {
                continue;
            }
            IMarker marker = bp.getMarker();
            if (marker == null || !marker.exists() || marker.getResource() == null) {
                continue;
            }
            String key = specKey(marker.getResource().getFullPath().toPortableString(), extractLineNumber(bp, marker));
            BreakpointSpec match = targetIndex.remove(key);
            if (match != null) {
                if (!bp.isEnabled()) {
                    bp.setEnabled(true);
                }
                if (bp instanceof IJavaLineBreakpoint javaBp) {
                    javaBp.setCondition(match.condition());
                    javaBp.setConditionEnabled(match.conditionEnabled());
                }
                enabled++;
                matchedCount++;
            } else if (bp.isEnabled()) {
                bp.setEnabled(false);
                disabled++;
            }
        }

        int missing = profile.specs().size() - matchedCount;
        notifyListeners();
        return new ApplyResult(enabled, disabled, Math.max(0, missing));
    }

    public boolean deleteProfile(String name) {
        initialize();
        boolean removed;
        synchronized (lock) {
            removed = profiles.remove(name) != null;
            if (removed) {
                if (Objects.equals(activeProfileName, name)) {
                    activeProfileName = null;
                }
                saveProfilesLocked();
            }
        }
        if (removed) {
            notifyListeners();
        }
        return removed;
    }

    public int restoreAllBreakpoints() throws CoreException {
        initialize();
        IBreakpointManager manager = DebugPlugin.getDefault().getBreakpointManager();
        int count = 0;
        for (IBreakpoint bp : manager.getBreakpoints()) {
            if (!isTempMuteBreakpoint(bp) && !bp.isEnabled()) {
                bp.setEnabled(true);
                count++;
            }
        }
        synchronized (lock) {
            activeProfileName = null;
            saveProfilesLocked();
        }
        notifyListeners();
        return count;
    }

    public int muteAllBreakpoints() throws CoreException {
        initialize();
        IBreakpointManager manager = DebugPlugin.getDefault().getBreakpointManager();
        int count = 0;
        for (IBreakpoint bp : manager.getBreakpoints()) {
            if (!isTempMuteBreakpoint(bp) && bp.isEnabled()) {
                bp.setEnabled(false);
                count++;
            }
        }
        synchronized (lock) {
            activeProfileName = null;
            saveProfilesLocked();
        }
        notifyListeners();
        return count;
    }

    public List<BreakpointProfile> getProfilesSnapshot() {
        initialize();
        synchronized (lock) {
            return new ArrayList<>(profiles.values());
        }
    }

    public String getActiveProfileName() {
        initialize();
        synchronized (lock) {
            return activeProfileName;
        }
    }

    public boolean isMuteUntilHereArmed() {
        synchronized (lock) {
            return tempBreakpoint != null;
        }
    }

    private void registerDebugListener() {
        debugListener = events -> {
            for (DebugEvent event : events) {
                if (event.getKind() == DebugEvent.SUSPEND && event.getDetail() == DebugEvent.BREAKPOINT) {
                    if (didHitTempBreakpoint(event.getSource())) {
                        restoreMutedBreakpointsIfActive();
                        return;
                    }
                } else if (event.getKind() == DebugEvent.TERMINATE && event.getSource() instanceof IDebugTarget) {
                    if (!hasLiveDebugTargets()) {
                        restoreMutedBreakpointsIfActive();
                        return;
                    }
                }
            }
        };
        DebugPlugin.getDefault().addDebugEventListener(debugListener);
    }

    private boolean didHitTempBreakpoint(Object source) {
        IJavaLineBreakpoint armed;
        synchronized (lock) {
            armed = tempBreakpoint;
        }
        if (armed == null) {
            return false;
        }
        if (source instanceof IThread thread) {
            for (IBreakpoint hit : thread.getBreakpoints()) {
                if (hit.equals(armed) || isTempMuteBreakpoint(hit)) {
                    return true;
                }
            }
        }
        try {
            return armed.isRegistered() && !armed.isEnabled();
        } catch (CoreException e) {
            return false;
        }
    }

    private static boolean hasLiveDebugTargets() {
        for (IDebugTarget target : DebugPlugin.getDefault().getLaunchManager().getDebugTargets()) {
            if (!target.isTerminated()) {
                return true;
            }
        }
        return false;
    }

    private void restoreMutedBreakpointsIfActive() {
        IJavaLineBreakpoint toDelete;
        List<IBreakpoint> toRestore;
        IWorkbenchWindow ownerWindow;

        synchronized (lock) {
            if (tempBreakpoint == null && mutedForCursor.isEmpty()) {
                return;
            }
            toDelete = tempBreakpoint;
            toRestore = new ArrayList<>(mutedForCursor);
            ownerWindow = muteOwnerWindow;
            tempBreakpoint = null;
            mutedForCursor.clear();
            muteOwnerWindow = null;
        }

        if (toDelete != null) {
            deleteBreakpointSafely(toDelete);
        }
        int restored = 0;
        for (IBreakpoint bp : toRestore) {
            try {
                IMarker marker = bp.getMarker();
                if (marker != null && marker.exists()) {
                    bp.setEnabled(true);
                    restored++;
                }
            } catch (CoreException e) {
                Activator.logWarning("Could not restore muted breakpoint", e);
            }
        }
        if (ownerWindow != null) {
            Activator.notifyUser(ownerWindow,
                    "Smart Breakpoints: Restored " + restored + " muted breakpoint(s).", false);
        }
    }

    private static boolean resumeActiveSuspendedThread() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return false;
        }
        Object context = DebugUITools.getDebugContext();
        IThread thread = null;
        if (context instanceof IStackFrame frame) {
            thread = frame.getThread();
        } else if (context instanceof IThread directThread) {
            thread = directThread;
        }
        if (thread != null && thread.isSuspended() && thread.canResume()) {
            try {
                thread.resume();
                return true;
            } catch (DebugException e) {
                Activator.logWarning("Could not auto-resume suspended thread for Mute-Until-Here", e);
            }
        }
        return false;
    }

    private static void deleteBreakpointSafely(IBreakpoint bp) {
        try {
            bp.delete();
        } catch (CoreException e) {
            Activator.logWarning("Failed to delete temporary cursor breakpoint", e);
        }
    }

    private static boolean isTempMuteBreakpoint(IBreakpoint bp) {
        IMarker marker = bp.getMarker();
        if (marker == null || !marker.exists()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(marker.getAttribute(ATTR_TEMP_MUTE_UNTIL_HERE));
        } catch (CoreException e) {
            return false;
        }
    }

    private static int extractLineNumber(IBreakpoint bp, IMarker marker) {
        if (bp instanceof ILineBreakpoint lineBp) {
            try {
                return lineBp.getLineNumber();
            } catch (CoreException ignored) {
                // fallback to marker attribute
            }
        }
        return marker.getAttribute(IMarker.LINE_NUMBER, -1);
    }

    private static String specKey(String resourcePath, int lineNumber) {
        return resourcePath + "#" + lineNumber;
    }

    private void loadProfiles() {
        IEclipsePreferences prefs = InstanceScope.INSTANCE.getNode(Activator.PLUGIN_ID);
        String json = prefs.get(PREF_PROFILES_JSON, "");
        String savedActive = prefs.get(PREF_ACTIVE_PROFILE, null);

        synchronized (lock) {
            profiles.clear();
            if (!json.isBlank()) {
                for (BreakpointProfile p : deserializeProfiles(json)) {
                    profiles.put(p.name(), p);
                }
            }
            activeProfileName = (savedActive != null && profiles.containsKey(savedActive)) ? savedActive : null;
        }
    }

    private void saveProfilesLocked() {
        IEclipsePreferences prefs = InstanceScope.INSTANCE.getNode(Activator.PLUGIN_ID);
        prefs.put(PREF_PROFILES_JSON, serializeProfiles(new ArrayList<>(profiles.values())));
        if (activeProfileName != null) {
            prefs.put(PREF_ACTIVE_PROFILE, activeProfileName);
        } else {
            prefs.remove(PREF_ACTIVE_PROFILE);
        }
        try {
            prefs.flush();
        } catch (BackingStoreException e) {
            Activator.logError("Failed to persist breakpoint profiles", e);
        }
    }

    private void notifyListeners() {
        if (listeners.isEmpty() || !PlatformUI.isWorkbenchRunning()) {
            return;
        }
        Display display = PlatformUI.getWorkbench().getDisplay();
        if (display != null && !display.isDisposed()) {
            display.asyncExec(() -> {
                for (ProfileChangeListener listener : listeners) {
                    try {
                        listener.onProfilesChanged();
                    } catch (RuntimeException e) {
                        Activator.logError("Breakpoint profile listener error", e);
                    }
                }
            });
        }
    }

    private static String serializeProfiles(List<BreakpointProfile> list) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            BreakpointProfile p = list.get(i);
            sb.append("{\"name\":").append(jsonString(p.name())).append(",\"specs\":[");
            for (int j = 0; j < p.specs().size(); j++) {
                if (j > 0) {
                    sb.append(',');
                }
                BreakpointSpec s = p.specs().get(j);
                sb.append("{\"path\":").append(jsonString(s.resourcePath()))
                        .append(",\"line\":").append(s.lineNumber())
                        .append(",\"cond\":").append(s.condition() != null ? jsonString(s.condition()) : "null")
                        .append(",\"condEnabled\":").append(s.conditionEnabled())
                        .append('}');
            }
            sb.append("]}");
        }
        sb.append(']');
        return sb.toString();
    }

    private static List<BreakpointProfile> deserializeProfiles(String json) {
        List<BreakpointProfile> result = new ArrayList<>();
        try {
            Object parsed = new SimpleJsonParser(json).parseValue();
            if (!(parsed instanceof List<?> arr)) {
                return result;
            }
            for (Object item : arr) {
                if (!(item instanceof Map<?, ?> obj)) {
                    continue;
                }
                Object nameVal = obj.get("name");
                if (!(nameVal instanceof String name) || name.isBlank()) {
                    continue;
                }
                List<BreakpointSpec> specs = new ArrayList<>();
                Object specsVal = obj.get("specs");
                if (specsVal instanceof List<?> specArr) {
                    for (Object specObj : specArr) {
                        if (!(specObj instanceof Map<?, ?> sm)) {
                            continue;
                        }
                        String path = sm.get("path") instanceof String ps ? ps : null;
                        int line = sm.get("line") instanceof Number ln ? ln.intValue() : -1;
                        String cond = sm.get("cond") instanceof String cs ? cs : null;
                        boolean condEnabled = Boolean.TRUE.equals(sm.get("condEnabled"));
                        if (path != null && !path.isBlank() && line > 0) {
                            specs.add(new BreakpointSpec(path, line, cond, condEnabled));
                        }
                    }
                }
                result.add(new BreakpointProfile(name, specs));
            }
        } catch (RuntimeException e) {
            Activator.logWarning("Could not parse saved breakpoint profiles; starting empty.", e);
        }
        return result;
    }

    private static String jsonString(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 8);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /**
     * Minimal zero-dependency JSON parser for persisted profile payloads.
     */
    private static final class SimpleJsonParser {
        private final String src;
        private int pos;

        SimpleJsonParser(String src) {
            this.src = src;
        }

        Object parseValue() {
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object val = parseValue();
                map.put(key, val);
                skipWhitespace();
                if (peek('}')) {
                    pos++;
                    return map;
                }
                expect(',');
            }
        }

        private List<Object> parseArray() {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (peek(']')) {
                    pos++;
                    return list;
                }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\' && pos < src.length()) {
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            sb.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> sb.append(esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Boolean parseBoolean() {
            if (src.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (src.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("Invalid boolean at " + pos);
        }

        private Object parseNull() {
            if (src.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw new IllegalArgumentException("Invalid null at " + pos);
        }

        private Number parseNumber() {
            int start = pos;
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            String token = src.substring(start, pos);
            if (token.contains(".") || token.contains("e") || token.contains("E")) {
                return Double.parseDouble(token);
            }
            return Long.parseLong(token);
        }

        private void skipWhitespace() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        private boolean peek(char expected) {
            return pos < src.length() && src.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (pos >= src.length() || src.charAt(pos) != expected) {
                throw new IllegalArgumentException("Expected '" + expected + "' at " + pos);
            }
            pos++;
        }
    }
}
