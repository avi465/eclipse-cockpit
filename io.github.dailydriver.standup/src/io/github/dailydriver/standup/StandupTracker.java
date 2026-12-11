package io.github.dailydriver.standup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Platform;
import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.IDebugEventSetListener;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.jdt.junit.JUnitCore;
import org.eclipse.jdt.junit.TestRunListener;
import org.eclipse.jdt.junit.model.ITestCaseElement;
import org.eclipse.jdt.junit.model.ITestElement;
import org.eclipse.jdt.junit.model.ITestElementContainer;
import org.eclipse.jdt.junit.model.ITestRunSession;

/**
 * 100% local passive activity tracker recording file edits, Git branch/ticket context,
 * JUnit summaries, and debug session durations into per-day JSON files under
 * {@code .metadata/.plugins/io.github.dailydriver.standup/sessions-YYYY-MM-DD.json}.
 */
public final class StandupTracker {

    private static final Pattern TICKET_PATTERN = Pattern.compile("\\b([A-Z][A-Z0-9]{1,9}-\\d+)\\b");
    private static final DateTimeFormatter FILE_DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");
    private static final long MAX_CONTIGUOUS_GAP_MS = 15L * 60L * 1000L;

    private static final StandupTracker INSTANCE = new StandupTracker();

    public enum EventKind {
        FILE_EDIT,
        BRANCH_SWITCH,
        JUNIT_RUN,
        DEBUG_SESSION
    }

    /**
     * Immutable activity breadcrumb recorded locally.
     */
    public record StandupEvent(
            long timestampMillis,
            EventKind kind,
            String project,
            String branch,
            String ticketId,
            String summary,
            long durationSeconds) {

        public String formattedTime() {
            LocalTime time = Instant.ofEpochMilli(timestampMillis)
                    .atZone(ZoneId.systemDefault())
                    .toLocalTime();
            return TIME_FMT.format(time);
        }

        public String groupKey() {
            if (ticketId != null && !ticketId.isBlank()) {
                return ticketId + (branch != null && !branch.isBlank() ? " (" + branch + ")" : "");
            }
            if (branch != null && !branch.isBlank()) {
                return branch;
            }
            return (project != null && !project.isBlank()) ? project : "General Workspace";
        }
    }

    private final Object lock = new Object();
    private final AtomicBoolean initialized = new AtomicBoolean(false);
    private final Map<LocalDate, List<StandupEvent>> eventsByDate = new LinkedHashMap<>();
    private final Map<String, String> projectLastBranch = new ConcurrentHashMap<>();
    private final Map<IDebugTarget, Long> debugStartTimes = new ConcurrentHashMap<>();

    private long lastActivityMillis = 0L;
    private String lastBranchContext = "";
    private String lastTicketContext = "";
    private String lastProjectContext = "";

    private IResourceChangeListener resourceListener;
    private TestRunListener junitListener;
    private IDebugEventSetListener debugListener;

    private StandupTracker() {
    }

    public static StandupTracker getInstance() {
        return INSTANCE;
    }

    public void initialize() {
        if (!initialized.compareAndSet(false, true)) {
            return;
        }
        loadDayFromDisk(LocalDate.now());
        loadDayFromDisk(LocalDate.now().minusDays(1));
        seedInitialGitBranches();
        registerResourceListener();
        registerJUnitListener();
        registerDebugListener();
    }

    public void dispose() {
        if (!initialized.compareAndSet(true, false)) {
            return;
        }
        if (resourceListener != null) {
            ResourcesPlugin.getWorkspace().removeResourceChangeListener(resourceListener);
            resourceListener = null;
        }
        if (junitListener != null) {
            JUnitCore.removeTestRunListener(junitListener);
            junitListener = null;
        }
        if (debugListener != null && DebugPlugin.getDefault() != null) {
            DebugPlugin.getDefault().removeDebugEventListener(debugListener);
            debugListener = null;
        }
        debugStartTimes.clear();
    }

    public List<StandupEvent> getEventsForDate(LocalDate date) {
        initialize();
        synchronized (lock) {
            List<StandupEvent> list = eventsByDate.get(date);
            if (list == null) {
                list = loadDayFromDisk(date);
            }
            return Collections.unmodifiableList(new ArrayList<>(list));
        }
    }

    /**
     * Generates a copy-pasteable Markdown Standup Summary grouped by Git branch / Jira ticket ID.
     */
    public String generateMarkdownSummary(
            boolean includeYesterday,
            boolean includeToday,
            boolean includeBlockers,
            String customBlockerText) {
        initialize();
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);

        StringBuilder md = new StringBuilder();
        md.append("### Daily Standup Recap (").append(FILE_DATE_FMT.format(today)).append(")\n");

        if (includeYesterday) {
            md.append("\n#### Yesterday (").append(FILE_DATE_FMT.format(yesterday)).append(")\n");
            appendGroupedDayMarkdown(md, getEventsForDate(yesterday));
        }

        if (includeToday) {
            md.append("\n#### Today (").append(FILE_DATE_FMT.format(today)).append(")\n");
            appendGroupedDayMarkdown(md, getEventsForDate(today));
        }

        if (includeBlockers) {
            md.append("\n#### Blockers\n");
            String trimmedBlocker = customBlockerText != null ? customBlockerText.trim() : "";
            List<String> failingTests = extractFailingJUnitSummaries(getEventsForDate(today));
            if (trimmedBlocker.isEmpty() && failingTests.isEmpty()) {
                md.append("- None\n");
            } else {
                if (!trimmedBlocker.isEmpty()) {
                    for (String line : trimmedBlocker.split("\\R")) {
                        String l = line.trim();
                        if (!l.isEmpty()) {
                            md.append(l.startsWith("-") ? l : "- " + l).append('\n');
                        }
                    }
                }
                for (String fail : failingTests) {
                    md.append("- Failing JUnit run: ").append(fail).append('\n');
                }
            }
        }
        return md.toString().trim() + "\n";
    }

    private static void appendGroupedDayMarkdown(StringBuilder md, List<StandupEvent> events) {
        if (events.isEmpty()) {
            md.append("- _No tracked activity recorded._\n");
            return;
        }

        Map<String, List<StandupEvent>> grouped = new LinkedHashMap<>();
        for (StandupEvent ev : events) {
            grouped.computeIfAbsent(ev.groupKey(), k -> new ArrayList<>()).add(ev);
        }

        for (Map.Entry<String, List<StandupEvent>> entry : grouped.entrySet()) {
            String group = entry.getKey();
            List<StandupEvent> groupEvents = entry.getValue();

            long totalSeconds = 0L;
            Set<String> editedFiles = new LinkedHashSet<>();
            int junitCount = 0;
            int junitFailCount = 0;
            int debugCount = 0;

            for (StandupEvent ev : groupEvents) {
                totalSeconds += Math.max(0L, ev.durationSeconds());
                switch (ev.kind()) {
                    case FILE_EDIT -> editedFiles.add(ev.summary());
                    case JUNIT_RUN -> {
                        junitCount++;
                        if (ev.summary().contains("FAIL") || ev.summary().contains("ERROR")) {
                            junitFailCount++;
                        }
                    }
                    case DEBUG_SESSION -> debugCount++;
                    case BRANCH_SWITCH -> {
                        // tracked via group key
                    }
                }
            }

            md.append("- **").append(group).append("**");
            if (totalSeconds >= 60) {
                md.append(" (~").append(formatDuration(totalSeconds)).append(')');
            }
            md.append('\n');

            if (!editedFiles.isEmpty()) {
                List<String> fileList = new ArrayList<>(editedFiles);
                int shown = Math.min(fileList.size(), 8);
                md.append("  - Edited: ");
                for (int i = 0; i < shown; i++) {
                    if (i > 0) {
                        md.append(", ");
                    }
                    md.append('`').append(fileList.get(i)).append('`');
                }
                if (fileList.size() > shown) {
                    md.append(" (+").append(fileList.size() - shown).append(" more)");
                }
                md.append('\n');
            }

            if (junitCount > 0) {
                md.append("  - Tests: ").append(junitCount).append(" JUnit run(s)");
                if (junitFailCount > 0) {
                    md.append(" (").append(junitFailCount).append(" with failures)");
                }
                md.append('\n');
            }

            if (debugCount > 0) {
                md.append("  - Debugging: ").append(debugCount).append(" session(s)\n");
            }
        }
    }

    private static List<String> extractFailingJUnitSummaries(List<StandupEvent> events) {
        List<String> failures = new ArrayList<>();
        for (StandupEvent ev : events) {
            if (ev.kind() == EventKind.JUNIT_RUN
                    && (ev.summary().contains("FAIL") || ev.summary().contains("ERROR"))) {
                failures.add(ev.summary() + " [" + ev.groupKey() + "]");
            }
        }
        return failures;
    }

    private static String formatDuration(long seconds) {
        long mins = Math.max(1, Math.round(seconds / 60.0));
        if (mins < 60) {
            return mins + "m";
        }
        long hours = mins / 60;
        long rem = mins % 60;
        return rem > 0 ? hours + "h " + rem + "m" : hours + "h";
    }

    private void seedInitialGitBranches() {
        for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            if (project.isAccessible()) {
                String branch = detectGitBranch(project);
                if (!branch.isEmpty()) {
                    projectLastBranch.put(project.getName(), branch);
                    if (lastBranchContext.isEmpty()) {
                        lastBranchContext = branch;
                        lastTicketContext = extractTicketId(branch);
                        lastProjectContext = project.getName();
                    }
                }
            }
        }
    }

    private void registerResourceListener() {
        resourceListener = this::handleResourceChange;
        ResourcesPlugin.getWorkspace().addResourceChangeListener(
                resourceListener, IResourceChangeEvent.POST_CHANGE);
    }

    private void handleResourceChange(IResourceChangeEvent event) {
        IResourceDelta rootDelta = event.getDelta();
        if (rootDelta == null) {
            return;
        }
        List<StandupEvent> pending = new ArrayList<>();
        long now = System.currentTimeMillis();

        try {
            rootDelta.accept(delta -> {
                IResource res = delta.getResource();
                if (res.getType() == IResource.ROOT) {
                    return true;
                }
                String name = res.getName();
                if (res.getType() == IResource.FOLDER) {
                    if ("bin".equals(name) || "target".equals(name) || ".settings".equals(name)
                            || ".metadata".equals(name) || "node_modules".equals(name)) {
                        return false;
                    }
                    return true;
                }
                if (res.getType() != IResource.FILE) {
                    return true;
                }

                IProject project = res.getProject();
                if (project == null || !project.isAccessible()) {
                    return false;
                }

                String projRelative = res.getProjectRelativePath().toPortableString();
                if (".git/HEAD".equals(projRelative)) {
                    String newBranch = detectGitBranch(project);
                    String prevBranch = projectLastBranch.put(project.getName(), newBranch);
                    if (!newBranch.isEmpty() && !Objects.equals(prevBranch, newBranch)) {
                        String ticket = extractTicketId(newBranch);
                        pending.add(new StandupEvent(
                                now, EventKind.BRANCH_SWITCH, project.getName(),
                                newBranch, ticket, "Switched branch to " + newBranch, 0L));
                    }
                    return false;
                }

                if (projRelative.startsWith(".git/") || projRelative.startsWith("target/")
                        || projRelative.startsWith("bin/")) {
                    return false;
                }

                boolean contentChanged = delta.getKind() == IResourceDelta.ADDED
                        || (delta.getKind() == IResourceDelta.CHANGED
                                && (delta.getFlags() & IResourceDelta.CONTENT) != 0);
                if (!contentChanged) {
                    return false;
                }

                String branch = resolveBranchForProject(project);
                String ticket = extractTicketId(branch);
                long deltaSec = computeContiguousSeconds(now, branch);
                updateActiveContext(now, project.getName(), branch, ticket);

                pending.add(new StandupEvent(
                        now, EventKind.FILE_EDIT, project.getName(),
                        branch, ticket, projRelative, deltaSec));
                return false;
            });
        } catch (CoreException e) {
            Activator.logWarning("Error scanning workspace delta in StandupTracker", e);
        }

        for (StandupEvent ev : pending) {
            recordEvent(ev);
        }
    }

    private void registerJUnitListener() {
        junitListener = new TestRunListener() {
            @Override
            public void sessionFinished(ITestRunSession session) {
                long now = System.currentTimeMillis();
                int[] counts = new int[4]; // pass, fail, error, ignored
                collectTestCounts(session, counts);
                int total = counts[0] + counts[1] + counts[2] + counts[3];
                String status = (counts[1] > 0 || counts[2] > 0) ? "FAIL" : "PASS";
                String summary = session.getTestRunName() + " — " + status
                        + " (" + counts[0] + "/" + total + " passed"
                        + (counts[1] > 0 ? ", " + counts[1] + " failed" : "")
                        + (counts[2] > 0 ? ", " + counts[2] + " error" : "") + ")";
                long elapsedSec = Math.max(1L, Math.round(session.getElapsedTimeInSeconds()));

                String branch;
                String ticket;
                String project;
                synchronized (lock) {
                    branch = lastBranchContext;
                    ticket = lastTicketContext;
                    project = lastProjectContext;
                }
                recordEvent(new StandupEvent(
                        now, EventKind.JUNIT_RUN, project, branch, ticket, summary, elapsedSec));
            }
        };
        JUnitCore.addTestRunListener(junitListener);
    }

    private static void collectTestCounts(ITestElement element, int[] counts) {
        if (element instanceof ITestCaseElement testCase) {
            ITestElement.Result result = testCase.getTestResult(false);
            if (result == ITestElement.Result.OK) {
                counts[0]++;
            } else if (result == ITestElement.Result.FAILURE) {
                counts[1]++;
            } else if (result == ITestElement.Result.ERROR) {
                counts[2]++;
            } else if (result == ITestElement.Result.IGNORED) {
                counts[3]++;
            }
            return;
        }
        if (element instanceof ITestElementContainer container) {
            for (ITestElement child : container.getChildren()) {
                collectTestCounts(child, counts);
            }
        }
    }

    private void registerDebugListener() {
        debugListener = events -> {
            long now = System.currentTimeMillis();
            for (DebugEvent event : events) {
                if (!(event.getSource() instanceof IDebugTarget target)) {
                    continue;
                }
                if (event.getKind() == DebugEvent.CREATE) {
                    debugStartTimes.put(target, now);
                } else if (event.getKind() == DebugEvent.TERMINATE) {
                    Long started = debugStartTimes.remove(target);
                    long durationSec = started != null ? Math.max(1L, (now - started) / 1000L) : 0L;
                    String targetName;
                    try {
                        targetName = target.getName();
                    } catch (CoreException e) {
                        targetName = "Debug Target";
                    }
                    String branch;
                    String ticket;
                    String project;
                    synchronized (lock) {
                        branch = lastBranchContext;
                        ticket = lastTicketContext;
                        project = lastProjectContext;
                    }
                    recordEvent(new StandupEvent(
                            now, EventKind.DEBUG_SESSION, project, branch, ticket,
                            "Debugged " + targetName + " (" + formatDuration(Math.max(60, durationSec)) + ")",
                            durationSec));
                }
            }
        };
        DebugPlugin.getDefault().addDebugEventListener(debugListener);
    }

    private String resolveBranchForProject(IProject project) {
        String detected = detectGitBranch(project);
        if (!detected.isEmpty()) {
            projectLastBranch.put(project.getName(), detected);
            return detected;
        }
        return projectLastBranch.getOrDefault(project.getName(), "");
    }

    private static String detectGitBranch(IProject project) {
        IPath loc = project.getLocation();
        if (loc == null) {
            return "";
        }
        Path current = loc.toFile().toPath();
        for (int depth = 0; depth < 4 && current != null; depth++) {
            Path headFile = current.resolve(".git").resolve("HEAD");
            if (Files.isRegularFile(headFile)) {
                try {
                    String content = Files.readString(headFile, StandardCharsets.UTF_8).trim();
                    if (content.startsWith("ref:")) {
                        String ref = content.substring(4).trim();
                        if (ref.startsWith("refs/heads/")) {
                            return ref.substring("refs/heads/".length());
                        }
                        return ref;
                    }
                    if (content.length() >= 7) {
                        return "detached-" + content.substring(0, 7);
                    }
                } catch (IOException ignored) {
                    return "";
                }
            }
            current = current.getParent();
        }
        return "";
    }

    public static String extractTicketId(String branchName) {
        if (branchName == null || branchName.isBlank()) {
            return "";
        }
        Matcher m = TICKET_PATTERN.matcher(branchName.toUpperCase());
        return m.find() ? m.group(1) : "";
    }

    private long computeContiguousSeconds(long now, String branch) {
        synchronized (lock) {
            if (lastActivityMillis <= 0L || !Objects.equals(lastBranchContext, branch)) {
                return 60L;
            }
            long diffMs = now - lastActivityMillis;
            if (diffMs <= 0L || diffMs > MAX_CONTIGUOUS_GAP_MS) {
                return 60L;
            }
            return Math.max(1L, diffMs / 1000L);
        }
    }

    private void updateActiveContext(long now, String project, String branch, String ticket) {
        synchronized (lock) {
            lastActivityMillis = now;
            if (project != null && !project.isBlank()) {
                lastProjectContext = project;
            }
            if (branch != null && !branch.isBlank()) {
                lastBranchContext = branch;
                lastTicketContext = ticket != null ? ticket : "";
            }
        }
    }

    private void recordEvent(StandupEvent event) {
        LocalDate date = Instant.ofEpochMilli(event.timestampMillis())
                .atZone(ZoneId.systemDefault())
                .toLocalDate();
        synchronized (lock) {
            List<StandupEvent> list = eventsByDate.computeIfAbsent(date, this::loadDayFromDisk);
            list.add(event);
            persistDayToDisk(date, list);
        }
    }

    private Path getSessionFilePath(LocalDate date) {
        IPath stateLoc = Platform.getStateLocation(Activator.getDefault().getBundle());
        return stateLoc.toFile().toPath().resolve("sessions-" + FILE_DATE_FMT.format(date) + ".json");
    }

    private List<StandupEvent> loadDayFromDisk(LocalDate date) {
        List<StandupEvent> loaded = new ArrayList<>();
        if (Activator.getDefault() == null) {
            eventsByDate.put(date, loaded);
            return loaded;
        }
        Path file = getSessionFilePath(date);
        if (!Files.isRegularFile(file)) {
            eventsByDate.put(date, loaded);
            return loaded;
        }
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            if (!raw.isBlank()) {
                loaded.addAll(parseEventsJson(raw));
            }
        } catch (IOException | RuntimeException e) {
            Activator.logWarning("Failed to read standup session file " + file, e);
        }
        eventsByDate.put(date, loaded);
        return loaded;
    }

    private void persistDayToDisk(LocalDate date, List<StandupEvent> list) {
        if (Activator.getDefault() == null) {
            return;
        }
        Path file = getSessionFilePath(date);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, serializeEventsJson(list), StandardCharsets.UTF_8);
        } catch (IOException e) {
            Activator.logError("Failed to persist standup session file " + file, e);
        }
    }

    private static String serializeEventsJson(List<StandupEvent> list) {
        StringBuilder sb = new StringBuilder();
        sb.append("[\n");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(",\n");
            }
            StandupEvent e = list.get(i);
            sb.append("  {\"ts\":").append(e.timestampMillis())
                    .append(",\"kind\":").append(jsonString(e.kind().name()))
                    .append(",\"project\":").append(jsonString(nullToEmpty(e.project())))
                    .append(",\"branch\":").append(jsonString(nullToEmpty(e.branch())))
                    .append(",\"ticket\":").append(jsonString(nullToEmpty(e.ticketId())))
                    .append(",\"summary\":").append(jsonString(nullToEmpty(e.summary())))
                    .append(",\"durationSec\":").append(e.durationSeconds())
                    .append('}');
        }
        sb.append("\n]\n");
        return sb.toString();
    }

    private static List<StandupEvent> parseEventsJson(String json) {
        List<StandupEvent> out = new ArrayList<>();
        Object parsed = new SimpleJsonParser(json).parseValue();
        if (!(parsed instanceof List<?> arr)) {
            return out;
        }
        for (Object item : arr) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            long ts = map.get("ts") instanceof Number n ? n.longValue() : 0L;
            String kindStr = map.get("kind") instanceof String s ? s : EventKind.FILE_EDIT.name();
            EventKind kind;
            try {
                kind = EventKind.valueOf(kindStr);
            } catch (IllegalArgumentException ex) {
                kind = EventKind.FILE_EDIT;
            }
            String project = map.get("project") instanceof String s ? s : "";
            String branch = map.get("branch") instanceof String s ? s : "";
            String ticket = map.get("ticket") instanceof String s ? s : "";
            String summary = map.get("summary") instanceof String s ? s : "";
            long duration = map.get("durationSec") instanceof Number n ? n.longValue() : 0L;
            if (ts > 0L) {
                out.add(new StandupEvent(ts, kind, project, branch, ticket, summary, duration));
            }
        }
        return out;
    }

    private static String nullToEmpty(String s) {
        return s != null ? s : "";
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
                map.put(key, parseValue());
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
