package io.github.dailydriver.breakpoints;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.ui.JavaUI;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;
import org.eclipse.ui.texteditor.ITextEditor;

import io.github.dailydriver.breakpoints.BreakpointController.MuteUntilHereResult;

/**
 * Handler for Alt+F9: mutes all active breakpoints, sets a temporary one-shot
 * cursor breakpoint in the active Java editor, and auto-restores breakpoints on hit/termination.
 */
public class MuteUntilHereHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window == null) {
            return null;
        }

        IEditorPart activeEditor = HandlerUtil.getActiveEditor(event);
        ITextEditor textEditor = activeEditor instanceof ITextEditor te
                ? te
                : (activeEditor != null ? activeEditor.getAdapter(ITextEditor.class) : null);

        if (textEditor == null) {
            Activator.notifyUser(window, "Mute-Until-Here: Open a Java editor first.", true);
            return null;
        }

        IEditorInput input = textEditor.getEditorInput();
        IFile file = input instanceof IFileEditorInput fileInput
                ? fileInput.getFile()
                : (input != null ? input.getAdapter(IFile.class) : null);
        ITypeRoot typeRoot = input != null ? JavaUI.getEditorInputTypeRoot(input) : null;

        if (file == null || typeRoot == null) {
            Activator.notifyUser(window, "Mute-Until-Here: Active editor is not a workspace Java file.", true);
            return null;
        }

        ISelection selection = textEditor.getSelectionProvider() != null
                ? textEditor.getSelectionProvider().getSelection()
                : null;
        if (!(selection instanceof ITextSelection textSel) || textSel.getStartLine() < 0) {
            Activator.notifyUser(window, "Mute-Until-Here: Place cursor on an executable line.", true);
            return null;
        }

        int lineNumber = textSel.getStartLine() + 1;
        String typeName = resolveTypeName(typeRoot, textSel.getOffset());
        if (typeName == null || typeName.isBlank()) {
            Activator.notifyUser(window, "Mute-Until-Here: Could not resolve Java type at cursor.", true);
            return null;
        }

        try {
            MuteUntilHereResult res = BreakpointController.getInstance()
                    .armMuteUntilHere(file, typeName, lineNumber, window);
            String msg = "Mute-Until-Here armed @ " + res.locationLabel()
                    + " (muted " + res.mutedCount() + " breakpoint" + (res.mutedCount() == 1 ? "" : "s")
                    + (res.resumedThread() ? ", resumed thread" : "") + ").";
            Activator.notifyUser(window, msg, false);
        } catch (CoreException e) {
            Activator.logError("Failed to arm Mute-Until-Here", e);
            Activator.notifyUser(window, "Mute-Until-Here failed: " + e.getMessage(), true);
        }
        return null;
    }

    private static String resolveTypeName(ITypeRoot typeRoot, int offset) {
        try {
            IJavaElement element = typeRoot.getElementAt(Math.max(0, offset));
            if (element != null) {
                IType enclosing = (IType) element.getAncestor(IJavaElement.TYPE);
                if (enclosing != null) {
                    return enclosing.getFullyQualifiedName('$');
                }
            }
            IType primary = typeRoot.findPrimaryType();
            return primary != null ? primary.getFullyQualifiedName('$') : null;
        } catch (CoreException e) {
            Activator.logWarning("Failed to resolve Java type at offset " + offset, e);
            return null;
        }
    }
}
