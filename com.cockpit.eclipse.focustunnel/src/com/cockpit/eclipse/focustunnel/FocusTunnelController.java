package com.cockpit.eclipse.focustunnel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Assignment;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ExpressionStatement;
import org.eclipse.jdt.core.dom.FieldAccess;
import org.eclipse.jdt.core.dom.IfStatement;
import org.eclipse.jdt.core.dom.InfixExpression;
import org.eclipse.jdt.core.dom.Javadoc;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.NodeFinder;
import org.eclipse.jdt.core.dom.NullLiteral;
import org.eclipse.jdt.core.dom.ReturnStatement;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.Statement;
import org.eclipse.jdt.core.dom.ThrowStatement;
import org.eclipse.jdt.ui.JavaUI;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.ITextOperationTarget;
import org.eclipse.jface.text.ITextPresentationListener;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.ITextViewerExtension2;
import org.eclipse.jface.text.ITextViewerExtension4;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.TextPresentation;
import org.eclipse.jface.text.source.Annotation;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.jface.text.source.projection.ProjectionAnnotationModel;
import org.eclipse.jface.text.source.projection.ProjectionViewer;
import org.eclipse.jface.viewers.IPostSelectionProvider;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.ISelectionChangedListener;
import org.eclipse.jface.viewers.ISelectionProvider;
import org.eclipse.swt.custom.CaretEvent;
import org.eclipse.swt.custom.CaretListener;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.RGB;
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
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * Manages AST-aware Focus Tunnel sessions per Java editor:
 * dims code outside the active method and its same-class callees, and temporarily
 * folds multi-line logging, Javadocs, and trivial getters/setters until toggled off.
 */
public final class FocusTunnelController {

    private static final FocusTunnelController INSTANCE = new FocusTunnelController();

    @FunctionalInterface
    public interface TunnelStateListener {
        void onTunnelStateChanged();
    }

    private record Span(int start, int end) {
        int length() {
            return Math.max(0, end - start);
        }
    }

    private record FocusAnalysis(
            String methodKey,
            String activeMethodName,
            List<Span> brightSpans,
            List<Span> foldSpans) {
    }

    private static final class TunnelFoldAnnotation extends ProjectionAnnotation {
        TunnelFoldAnnotation() {
            super(true);
        }
    }

    private static final class FocusSession {
        final ITextEditor editor;
        final ICompilationUnit compilationUnit;
        final ITextViewer viewer;
        final ProjectionViewer projectionViewer;
        final Color mutedColor;

        String currentMethodKey = "";
        String activeMethodName = "";
        List<Span> brightSpans = List.of();

        final Map<ProjectionAnnotation, Boolean> originalCollapsedSnapshot = new LinkedHashMap<>();
        final List<TunnelFoldAnnotation> temporaryFolds = new ArrayList<>();

        ITextPresentationListener presentationListener;
        CaretListener caretListener;
        ISelectionChangedListener selectionListener;

        FocusSession(
                ITextEditor editor,
                ICompilationUnit compilationUnit,
                ITextViewer viewer,
                ProjectionViewer projectionViewer,
                Color mutedColor) {
            this.editor = editor;
            this.compilationUnit = compilationUnit;
            this.viewer = viewer;
            this.projectionViewer = projectionViewer;
            this.mutedColor = mutedColor;
        }
    }

    private final Map<ITextEditor, FocusSession> activeSessions = new HashMap<>();
    private final CopyOnWriteArrayList<TunnelStateListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean initialized = new AtomicBoolean(false);

    private IWindowListener windowListener;
    private IPartListener2 partListener;

    private FocusTunnelController() {
    }

    public static FocusTunnelController getInstance() {
        return INSTANCE;
    }

    public void initialize() {
        if (!initialized.compareAndSet(false, true)) {
            return;
        }
        registerWorkbenchListeners();
    }

    public void dispose() {
        if (!initialized.compareAndSet(true, false)) {
            return;
        }
        for (ITextEditor editor : new ArrayList<>(activeSessions.keySet())) {
            deactivate(editor);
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
        windowListener = null;
        partListener = null;
        listeners.clear();
    }

    public void addListener(TunnelStateListener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(TunnelStateListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public boolean isTunnelActive(IEditorPart editor) {
        ITextEditor textEditor = adaptTextEditor(editor);
        return textEditor != null && activeSessions.containsKey(textEditor);
    }

    public String getActiveScopeLabel(IEditorPart editor) {
        ITextEditor textEditor = adaptTextEditor(editor);
        if (textEditor == null) {
            return null;
        }
        FocusSession session = activeSessions.get(textEditor);
        if (session == null) {
            return null;
        }
        return session.activeMethodName.isEmpty() ? "File" : session.activeMethodName + "()";
    }

    /**
     * Toggles Focus Tunnel Mode in {@code editor}. Returns true if now active.
     */
    public boolean toggle(IEditorPart editor, IWorkbenchWindow window) {
        initialize();
        ITextEditor textEditor = adaptTextEditor(editor);
        if (textEditor == null) {
            Activator.notifyUser(window, "Focus Tunnel: Open a Java editor first.", true);
            return false;
        }

        if (activeSessions.containsKey(textEditor)) {
            deactivate(textEditor);
            Activator.notifyUser(window, "Focus Tunnel: OFF (restored full highlighting & folding).", false);
            notifyListeners();
            return false;
        }

        ITypeRoot typeRoot = JavaUI.getEditorInputTypeRoot(textEditor.getEditorInput());
        if (!(typeRoot instanceof ICompilationUnit cu)) {
            Activator.notifyUser(window, "Focus Tunnel: Active editor must be a Java source file.", true);
            return false;
        }

        ITextOperationTarget target = textEditor.getAdapter(ITextOperationTarget.class);
        if (!(target instanceof ITextViewer viewer)) {
            Activator.notifyUser(window, "Focus Tunnel: Could not access text viewer.", true);
            return false;
        }

        StyledText textWidget = viewer.getTextWidget();
        if (textWidget == null || textWidget.isDisposed()) {
            return false;
        }

        Color mutedColor = createMutedColor(textWidget);
        ProjectionViewer projViewer = (viewer instanceof ProjectionViewer pv) ? pv : null;
        FocusSession session = new FocusSession(textEditor, cu, viewer, projViewer, mutedColor);

        snapshotOriginalFolds(session);
        attachSessionListeners(session);
        activeSessions.put(textEditor, session);

        int offset = resolveCursorOffset(textEditor, viewer);
        updateScope(session, offset, true);

        String scopeLabel = session.activeMethodName.isEmpty() ? "scope" : session.activeMethodName + "()";
        Activator.notifyUser(window, "Focus Tunnel: ON (" + scopeLabel + ").", false);
        notifyListeners();
        return true;
    }

    private void deactivate(ITextEditor editor) {
        FocusSession session = activeSessions.remove(editor);
        if (session == null) {
            return;
        }

        if (session.viewer instanceof ITextViewerExtension4 ext4 && session.presentationListener != null) {
            ext4.removeTextPresentationListener(session.presentationListener);
        }
        StyledText widget = session.viewer.getTextWidget();
        if (widget != null && !widget.isDisposed() && session.caretListener != null) {
            widget.removeCaretListener(session.caretListener);
        }
        ISelectionProvider sp = editor.getSelectionProvider();
        if (sp instanceof IPostSelectionProvider postSp && session.selectionListener != null) {
            postSp.removePostSelectionChangedListener(session.selectionListener);
        }

        restoreOriginalFolds(session);

        IDocument doc = session.viewer.getDocument();
        if (session.viewer instanceof ITextViewerExtension2 ext2
                && widget != null && !widget.isDisposed() && doc != null) {
            ext2.invalidateTextPresentation(0, doc.getLength());
        }
        if (session.mutedColor != null && !session.mutedColor.isDisposed()) {
            session.mutedColor.dispose();
        }
    }

    private void attachSessionListeners(FocusSession session) {
        if (session.viewer instanceof ITextViewerExtension4 ext4) {
            session.presentationListener = presentation -> applyDimming(session, presentation);
            ext4.addTextPresentationListener(session.presentationListener);
        }

        StyledText widget = session.viewer.getTextWidget();
        session.caretListener = (CaretEvent event) -> updateScope(session, event.caretOffset, false);
        widget.addCaretListener(session.caretListener);

        ISelectionProvider sp = session.editor.getSelectionProvider();
        if (sp instanceof IPostSelectionProvider postSp) {
            session.selectionListener = event -> {
                if (event.getSelection() instanceof ITextSelection ts) {
                    updateScope(session, ts.getOffset(), false);
                }
            };
            postSp.addPostSelectionChangedListener(session.selectionListener);
        }
    }

    private void updateScope(FocusSession session, int cursorOffset, boolean forceRefresh) {
        IDocument doc = session.viewer.getDocument();
        if (doc == null) {
            return;
        }
        FocusAnalysis analysis = analyzeScope(session.compilationUnit, doc, cursorOffset);
        if (!forceRefresh && Objects.equals(session.currentMethodKey, analysis.methodKey())) {
            return;
        }

        session.currentMethodKey = analysis.methodKey();
        session.activeMethodName = analysis.activeMethodName();
        session.brightSpans = analysis.brightSpans();

        applyTemporaryFolds(session, doc, analysis.foldSpans());
        if (session.viewer instanceof ITextViewerExtension2 ext2) {
            ext2.invalidateTextPresentation(0, doc.getLength());
        }
        notifyListeners();
    }

    private void applyDimming(FocusSession session, TextPresentation presentation) {
        IRegion extent = presentation.getExtent();
        if (extent == null || extent.getLength() <= 0 || session.mutedColor.isDisposed()) {
            return;
        }

        int extStart = extent.getOffset();
        int extEnd = extStart + extent.getLength();
        List<Span> bright = session.brightSpans;

        if (bright.isEmpty()) {
            presentation.mergeStyleRange(new StyleRange(extStart, extent.getLength(), session.mutedColor, null));
            return;
        }

        int cursor = extStart;
        for (Span b : bright) {
            if (b.end() <= cursor) {
                continue;
            }
            if (b.start() >= extEnd) {
                break;
            }
            if (b.start() > cursor) {
                int dimEnd = Math.min(b.start(), extEnd);
                presentation.mergeStyleRange(new StyleRange(cursor, dimEnd - cursor, session.mutedColor, null));
            }
            cursor = Math.max(cursor, Math.min(b.end(), extEnd));
        }

        if (cursor < extEnd) {
            presentation.mergeStyleRange(new StyleRange(cursor, extEnd - cursor, session.mutedColor, null));
        }
    }

    private static FocusAnalysis analyzeScope(ICompilationUnit cu, IDocument doc, int cursorOffset) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setSource(cu);
        parser.setResolveBindings(false);
        CompilationUnit astRoot = (CompilationUnit) parser.createAST(null);

        int clampedOffset = Math.max(0, Math.min(cursorOffset, doc.getLength()));
        ASTNode node = NodeFinder.perform(astRoot, clampedOffset, 0);
        MethodDeclaration activeMethod = findAncestorMethod(node);

        if (activeMethod == null) {
            return new FocusAnalysis("FILE", "", List.of(), collectNonActiveFolds(astRoot, doc, null, Set.of()));
        }

        String methodKey = activeMethod.getStartPosition() + ":" + activeMethod.getLength();
        String methodName = activeMethod.getName().getIdentifier();

        AbstractTypeDeclaration ownerType = findAncestorType(activeMethod);
        Set<MethodDeclaration> callees = resolveIntraFileCallees(activeMethod, ownerType);

        List<Span> bright = new ArrayList<>();
        List<Span> boilerplateInsideActive = collectBoilerplateSpansInMethod(activeMethod);

        // Add active method minus single-line boilerplate spans
        addMethodWithoutBoilerplate(bright, activeMethod, boilerplateInsideActive);

        // Add direct same-class callees
        for (MethodDeclaration callee : callees) {
            bright.add(new Span(callee.getStartPosition(), callee.getStartPosition() + callee.getLength()));
        }

        List<Span> mergedBright = mergeSpans(bright);
        List<Span> foldSpans = collectNonActiveFolds(astRoot, doc, activeMethod, callees);
        // Also fold multi-line boilerplate statements inside the active method
        for (Span bp : boilerplateInsideActive) {
            if (spansMultipleLines(doc, bp.start(), bp.length())) {
                foldSpans.add(bp);
            }
        }

        return new FocusAnalysis(methodKey, methodName, mergedBright, mergeSpans(foldSpans));
    }

    private static void addMethodWithoutBoilerplate(
            List<Span> out,
            MethodDeclaration method,
            List<Span> boilerplate) {
        int mStart = method.getStartPosition();
        int mEnd = mStart + method.getLength();
        if (boilerplate.isEmpty()) {
            out.add(new Span(mStart, mEnd));
            return;
        }
        int cursor = mStart;
        for (Span bp : mergeSpans(boilerplate)) {
            if (bp.start() > cursor) {
                out.add(new Span(cursor, Math.min(bp.start(), mEnd)));
            }
            cursor = Math.max(cursor, Math.min(bp.end(), mEnd));
        }
        if (cursor < mEnd) {
            out.add(new Span(cursor, mEnd));
        }
    }

    private static Set<MethodDeclaration> resolveIntraFileCallees(
            MethodDeclaration activeMethod,
            AbstractTypeDeclaration ownerType) {
        Set<MethodDeclaration> callees = new HashSet<>();
        if (ownerType == null || activeMethod.getBody() == null) {
            return callees;
        }

        List<MethodDeclaration> classMethods = new ArrayList<>();
        for (Object bd : ownerType.bodyDeclarations()) {
            if (bd instanceof MethodDeclaration md && md != activeMethod) {
                classMethods.add(md);
            }
        }
        if (classMethods.isEmpty()) {
            return callees;
        }

        activeMethod.getBody().accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodInvocation inv) {
                Expression receiver = inv.getExpression();
                if (receiver == null || "this".equals(receiver.toString())) {
                    String calledName = inv.getName().getIdentifier();
                    int argCount = inv.arguments().size();
                    for (MethodDeclaration candidate : classMethods) {
                        if (candidate.getName().getIdentifier().equals(calledName)
                                && candidate.parameters().size() == argCount) {
                            callees.add(candidate);
                        }
                    }
                }
                return true;
            }
        });
        return callees;
    }

    private static List<Span> collectBoilerplateSpansInMethod(MethodDeclaration method) {
        List<Span> spans = new ArrayList<>();
        if (method.getBody() == null) {
            return spans;
        }
        method.getBody().accept(new ASTVisitor() {
            @Override
            public boolean visit(ExpressionStatement stmt) {
                Expression expr = stmt.getExpression();
                if (expr instanceof MethodInvocation inv && isBoilerplateInvocation(inv)) {
                    spans.add(new Span(stmt.getStartPosition(), stmt.getStartPosition() + stmt.getLength()));
                }
                return false;
            }

            @Override
            public boolean visit(IfStatement ifStmt) {
                if (isNullGuardClause(ifStmt)) {
                    spans.add(new Span(ifStmt.getStartPosition(), ifStmt.getStartPosition() + ifStmt.getLength()));
                    return false;
                }
                return true;
            }
        });
        return spans;
    }

    private static boolean isBoilerplateInvocation(MethodInvocation inv) {
        String name = inv.getName().getIdentifier();
        Expression receiver = inv.getExpression();
        String recvText = receiver != null ? receiver.toString() : "";

        if (("debug".equals(name) || "trace".equals(name))
                && (recvText.equalsIgnoreCase("log") || recvText.equalsIgnoreCase("logger"))) {
            return true;
        }
        return "requireNonNull".equals(name)
                && ("Objects".equals(recvText) || "java.util.Objects".equals(recvText));
    }

    private static boolean isNullGuardClause(IfStatement ifStmt) {
        if (ifStmt.getElseStatement() != null) {
            return false;
        }
        if (!(ifStmt.getExpression() instanceof InfixExpression infix)
                || infix.getOperator() != InfixExpression.Operator.EQUALS) {
            return false;
        }
        boolean hasNull = infix.getLeftOperand() instanceof NullLiteral
                || infix.getRightOperand() instanceof NullLiteral;
        if (!hasNull) {
            return false;
        }
        Statement thenStmt = ifStmt.getThenStatement();
        if (thenStmt instanceof ThrowStatement) {
            return true;
        }
        if (thenStmt instanceof Block block && block.statements().size() == 1) {
            return block.statements().get(0) instanceof ThrowStatement;
        }
        return false;
    }

    private static List<Span> collectNonActiveFolds(
            CompilationUnit astRoot,
            IDocument doc,
            MethodDeclaration activeMethod,
            Set<MethodDeclaration> callees) {
        List<Span> folds = new ArrayList<>();
        astRoot.accept(new ASTVisitor() {
            @Override
            public boolean visit(Javadoc node) {
                ASTNode parent = node.getParent();
                if (parent != activeMethod && spansMultipleLines(doc, node.getStartPosition(), node.getLength())) {
                    folds.add(new Span(node.getStartPosition(), node.getStartPosition() + node.getLength()));
                }
                return false;
            }

            @Override
            public boolean visit(MethodDeclaration md) {
                if (md != activeMethod && !callees.contains(md) && isTrivialAccessor(md)
                        && spansMultipleLines(doc, md.getStartPosition(), md.getLength())) {
                    folds.add(new Span(md.getStartPosition(), md.getStartPosition() + md.getLength()));
                }
                return false;
            }
        });
        return folds;
    }

    private static boolean isTrivialAccessor(MethodDeclaration md) {
        Block body = md.getBody();
        if (body == null || body.statements().size() != 1) {
            return false;
        }
        Object single = body.statements().get(0);
        if (md.parameters().isEmpty() && single instanceof ReturnStatement ret) {
            Expression expr = ret.getExpression();
            return expr instanceof SimpleName || expr instanceof FieldAccess;
        }
        if (md.parameters().size() == 1 && single instanceof ExpressionStatement es
                && es.getExpression() instanceof Assignment) {
            return true;
        }
        return false;
    }

    private static boolean spansMultipleLines(IDocument doc, int offset, int length) {
        if (length <= 0 || offset < 0 || offset + length > doc.getLength()) {
            return false;
        }
        try {
            return doc.getLineOfOffset(offset) < doc.getLineOfOffset(offset + length);
        } catch (BadLocationException e) {
            return false;
        }
    }

    private static List<Span> mergeSpans(List<Span> raw) {
        if (raw.isEmpty()) {
            return List.of();
        }
        List<Span> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingInt(Span::start).thenComparingInt(Span::end));
        List<Span> merged = new ArrayList<>();
        Span current = sorted.get(0);
        for (int i = 1; i < sorted.size(); i++) {
            Span next = sorted.get(i);
            if (next.start() <= current.end()) {
                current = new Span(current.start(), Math.max(current.end(), next.end()));
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        return merged;
    }

    private static void snapshotOriginalFolds(FocusSession session) {
        if (session.projectionViewer == null) {
            return;
        }
        ProjectionAnnotationModel model = session.projectionViewer.getProjectionAnnotationModel();
        if (model == null) {
            return;
        }
        Iterator<?> it = model.getAnnotationIterator();
        while (it.hasNext()) {
            if (it.next() instanceof ProjectionAnnotation pa && !(pa instanceof TunnelFoldAnnotation)) {
                session.originalCollapsedSnapshot.put(pa, pa.isCollapsed());
            }
        }
    }

    private static void applyTemporaryFolds(FocusSession session, IDocument doc, List<Span> foldSpans) {
        if (session.projectionViewer == null) {
            return;
        }
        ProjectionAnnotationModel model = session.projectionViewer.getProjectionAnnotationModel();
        if (model == null) {
            return;
        }

        Annotation[] removals = session.temporaryFolds.toArray(Annotation[]::new);
        session.temporaryFolds.clear();

        Map<ProjectionAnnotation, Position> additions = new LinkedHashMap<>();
        for (Span span : foldSpans) {
            if (span.length() <= 0 || span.end() > doc.getLength()) {
                continue;
            }
            // Snap fold end to include trailing newline cleanly as JFace ProjectionAnnotation expects
            int end = span.end();
            try {
                int endLine = doc.getLineOfOffset(end);
                IRegion lineReg = doc.getLineInformation(endLine);
                String delim = doc.getLineDelimiter(endLine);
                end = lineReg.getOffset() + lineReg.getLength() + (delim != null ? delim.length() : 0);
            } catch (BadLocationException ignored) {
            }
            int len = Math.min(doc.getLength() - span.start(), Math.max(1, end - span.start()));
            TunnelFoldAnnotation ann = new TunnelFoldAnnotation();
            session.temporaryFolds.add(ann);
            additions.put(ann, new Position(span.start(), len));
        }

        model.modifyAnnotations(removals, additions, null);
    }

    private static void restoreOriginalFolds(FocusSession session) {
        if (session.projectionViewer == null) {
            return;
        }
        ProjectionAnnotationModel model = session.projectionViewer.getProjectionAnnotationModel();
        if (model == null) {
            return;
        }
        if (!session.temporaryFolds.isEmpty()) {
            model.modifyAnnotations(session.temporaryFolds.toArray(Annotation[]::new), null, null);
            session.temporaryFolds.clear();
        }
        for (Map.Entry<ProjectionAnnotation, Boolean> entry : session.originalCollapsedSnapshot.entrySet()) {
            ProjectionAnnotation pa = entry.getKey();
            if (model.getPosition(pa) == null) {
                continue;
            }
            if (Boolean.TRUE.equals(entry.getValue())) {
                model.collapse(pa);
            } else {
                model.expand(pa);
            }
        }
        session.originalCollapsedSnapshot.clear();
    }

    private static MethodDeclaration findAncestorMethod(ASTNode node) {
        ASTNode cursor = node;
        while (cursor != null) {
            if (cursor instanceof MethodDeclaration md) {
                return md;
            }
            cursor = cursor.getParent();
        }
        return null;
    }

    private static AbstractTypeDeclaration findAncestorType(ASTNode node) {
        ASTNode cursor = node;
        while (cursor != null) {
            if (cursor instanceof AbstractTypeDeclaration td) {
                return td;
            }
            cursor = cursor.getParent();
        }
        return null;
    }

    private static Color createMutedColor(StyledText widget) {
        RGB fg = widget.getForeground().getRGB();
        RGB bg = widget.getBackground().getRGB();
        int r = (int) Math.round(fg.red * 0.30 + bg.red * 0.70);
        int g = (int) Math.round(fg.green * 0.30 + bg.green * 0.70);
        int b = (int) Math.round(fg.blue * 0.30 + bg.blue * 0.70);
        return new Color(widget.getDisplay(), r, g, b);
    }

    private static int resolveCursorOffset(ITextEditor editor, ITextViewer viewer) {
        if (editor.getSelectionProvider() != null) {
            ISelection sel = editor.getSelectionProvider().getSelection();
            if (sel instanceof ITextSelection ts) {
                return Math.max(0, ts.getOffset());
            }
        }
        StyledText widget = viewer.getTextWidget();
        return (widget != null && !widget.isDisposed()) ? widget.getCaretOffset() : 0;
    }

    private static ITextEditor adaptTextEditor(IEditorPart editor) {
        if (editor instanceof ITextEditor te) {
            return te;
        }
        return editor != null ? editor.getAdapter(ITextEditor.class) : null;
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
            public void partClosed(IWorkbenchPartReference partRef) {
                IWorkbenchPart part = partRef.getPart(false);
                if (part instanceof IEditorPart ep) {
                    ITextEditor te = adaptTextEditor(ep);
                    if (te != null) {
                        deactivate(te);
                    }
                }
                notifyListeners();
            }

            @Override
            public void partBroughtToTop(IWorkbenchPartReference partRef) {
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
                notifyListeners();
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
                notifyListeners();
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
                }
            });
        }
    }

    private void notifyListeners() {
        if (listeners.isEmpty() || !PlatformUI.isWorkbenchRunning()) {
            return;
        }
        Display display = PlatformUI.getWorkbench().getDisplay();
        if (display != null && !display.isDisposed()) {
            display.asyncExec(() -> {
                for (TunnelStateListener listener : listeners) {
                    try {
                        listener.onTunnelStateChanged();
                    } catch (RuntimeException e) {
                        Activator.logError("Focus tunnel listener failed", e);
                    }
                }
            });
        }
    }
}
