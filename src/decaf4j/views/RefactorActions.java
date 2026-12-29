package decaf4j.views;

import com.google.common.html.HtmlEscapers;
import decaf4j.analysis.ChangeSignature;
import decaf4j.analysis.Extract;
import decaf4j.analysis.Generated;
import decaf4j.analysis.Inline;
import decaf4j.analysis.Refactoring;
import decaf4j.controllers.JavaController;
import decaf4j.models.Document;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * The Refactor menu's refactorings, as IntelliJ IDEA's: each asks what it needs (a new name, where to move to), has javac
 * work out what changes in the background, shows the conflicts it found and goes on only if the user says so, and then
 * makes the changes. A file open in the editor is changed there, as one edit that undo takes back, and left to be
 * saved; a file that is not open is changed on disk, as Replace in Files does; a file renamed or moved is written at its
 * new path and its old one deleted, and its tab, if open, shows it from there.
 */
final class RefactorActions {

    /**
     * The most conflicts the dialog lists.
     */
    private static final int CONFLICTS_LISTED = 15;

    /**
     * Asks for a name: a dialog's title, its question and the name to start from; the answer is null when the user
     * cancels.
     */
    @FunctionalInterface
    interface NameQuestion {

        String ask(String title, String question, String name);
    }

    /**
     * What the user chose for an extraction: the name, and whether to replace every occurrence.
     */
    value record ExtractAnswer(String name, boolean replaceAll) {
    }

    /**
     * Asks for an extraction's name, given the dialog's title, what is extracted, the name suggested and how many times
     * the code occurs (a choice to replace them all when more than once); null when the user cancels.
     */
    @FunctionalInterface
    interface ExtractQuestion {

        ExtractAnswer ask(String title, String expression, String name, int occurrences);
    }

    /**
     * What Inline does: every use, taking the declaration away, or only the use at the caret.
     */
    enum InlineChoice {
        ALL,
        THIS_ONLY,
        CANCEL
    }

    /**
     * Asks how to inline what Inline found.
     */
    @FunctionalInterface
    interface InlineQuestion {

        InlineChoice ask(Inline.Target target);
    }

    /**
     * Asks for a method's new signature, given the one it has; null when the user cancels.
     */
    @FunctionalInterface
    interface SignatureQuestion {

        ChangeSignature.Spec ask(ChangeSignature.Current current);
    }

    private final IdeFrame frame;
    private final JavaController java;

    /**
     * The questions the refactorings ask. Tests answer them themselves.
     */
    NameQuestion askName = this::askNameInDialog;

    ExtractQuestion askExtract = this::askExtractInDialog;

    InlineQuestion askInline = this::askInlineInDialog;

    SignatureQuestion askSignature = this::askSignatureInDialog;

    /**
     * Asks whether to go on with a refactoring despite its conflicts. Tests answer it themselves.
     */
    Predicate<Refactoring> goOnDespiteConflicts = this::confirmConflicts;

    RefactorActions(IdeFrame frame, JavaController java) {
        this.frame = frame;
        this.java = java;
    }

    /**
     * The file and text a refactoring starts from, where the caret and selection were, and the other files as the editor
     * has them.
     */
    value record Start(EditorTab tab, Path file, String text, int version, Pos caret, Pos from, Pos to, Map<Path, String> unsaved) {

        /**
         * Whether the text is still what the refactoring started from.
         */
        boolean current() {
            return tab.document().version() == version;
        }
    }

    /**
     * Renames what is named at the caret, and its usages, after asking for the new name.
     */
    void rename() {
        var start = start(IdeAction.RENAME);
        if (start == null) {
            return;
        }
        prepare(
            start,
            "Preparing Rename",
            (analyzer, _, _) -> analyzer.renameTarget(start.file(), start.text(), start.caret(), start.unsaved()),
            "Rename: put the caret on a name declared in the project",
            target -> {
                var question = "Rename " + target.kind() + " " + target.name() + " and its usages to:";
                var name = askName.ask("Rename", question, target.name());
                if ((name == null) || name.strip().equals(target.name())) {
                    return;
                }
                var newName = name.strip();
                run(
                    start,
                    "Renaming " + target.name(),
                    (analyzer, files, stopped) -> analyzer.rename(
                        start.file(),
                        start.text(),
                        start.caret(),
                        newName,
                        start.unsaved(),
                        files,
                        stopped
                    )
                );
            }
        );
    }

    void extractVariable() {
        extract(IdeAction.EXTRACT_VARIABLE, Extract.Kind.VARIABLE);
    }

    void extractConstant() {
        extract(IdeAction.EXTRACT_CONSTANT, Extract.Kind.CONSTANT);
    }

    void extractField() {
        extract(IdeAction.EXTRACT_FIELD, Extract.Kind.FIELD);
    }

    /**
     * Extracts the expression selected, or at the caret, after asking for the name and whether to replace every
     * occurrence of it.
     */
    private void extract(IdeAction action, Extract.Kind kind) {
        var start = start(action);
        if (start == null) {
            return;
        }
        var title = "Extract " + capitalized(kind.label());
        prepare(
            start,
            "Preparing " + title,
            (analyzer, _, _) -> analyzer.extractProposal(start.file(), start.text(), kind, start.from(), start.to(), start.unsaved()),
            title + ": select an expression",
            proposal -> {
                var answer = askExtract.ask(title, proposal.expression(), proposal.suggestedName(), proposal.occurrences());
                if (answer == null) {
                    return;
                }
                run(
                    start,
                    title,
                    (analyzer, _, stopped) -> analyzer.extract(
                        start.file(),
                        start.text(),
                        kind,
                        start.from(),
                        start.to(),
                        answer.name().strip(),
                        answer.replaceAll(),
                        start.unsaved(),
                        stopped
                    )
                );
            }
        );
    }

    /**
     * Extracts the expression selected, or at the caret, to a new parameter of its method, after asking for its name.
     */
    void extractParameter() {
        var start = start(IdeAction.EXTRACT_PARAMETER);
        if (start == null) {
            return;
        }
        prepare(
            start,
            "Preparing Extract Parameter",
            (analyzer, _, _) -> analyzer.extractProposal(
                start.file(),
                start.text(),
                Extract.Kind.VARIABLE,
                start.from(),
                start.to(),
                start.unsaved()
            ),
            "Extract Parameter: select an expression",
            proposal -> {
                var answer = askExtract.ask("Extract Parameter", proposal.expression(), proposal.suggestedName(), 1);
                if (answer == null) {
                    return;
                }
                run(
                    start,
                    "Extract Parameter",
                    (analyzer, files, stopped) -> analyzer.extractParameter(
                        start.file(),
                        start.text(),
                        start.from(),
                        start.to(),
                        answer.name().strip(),
                        start.unsaved(),
                        files,
                        stopped
                    )
                );
            }
        );
    }

    /**
     * Extracts the statements or expression selected to a method, after asking for its name.
     */
    void extractMethod() {
        var start = start(IdeAction.EXTRACT_METHOD);
        if (start == null) {
            return;
        }
        prepare(
            start,
            "Preparing Extract Method",
            (analyzer, _, _) -> analyzer.extractMethodProposal(start.file(), start.text(), start.from(), start.to(), start.unsaved()),
            "Extract Method: select statements or an expression",
            proposal -> {
                var question = "<html>Name of the new method:<br><code>" + escape(proposal.signature()) + "</code></html>";
                var name = askName.ask("Extract Method", question, proposal.suggestedName());
                if (name == null) {
                    return;
                }
                run(
                    start,
                    "Extract Method",
                    (analyzer, _, stopped) -> analyzer.extractMethod(
                        start.file(),
                        start.text(),
                        start.from(),
                        start.to(),
                        name.strip(),
                        start.unsaved(),
                        stopped
                    )
                );
            }
        );
    }

    /**
     * Inlines the variable, field or method named at the caret, after asking whether to inline every use or only this
     * one.
     */
    void inline() {
        var start = start(IdeAction.INLINE);
        if (start == null) {
            return;
        }
        prepare(
            start,
            "Preparing Inline",
            (analyzer, files, stopped) -> analyzer.inlineTarget(start.file(), start.text(), start.caret(), start.unsaved(), files, stopped),
            "Inline: put the caret on a variable, field or method",
            target -> {
                var choice = askInline.ask(target);
                if (choice == InlineChoice.CANCEL) {
                    return;
                }
                var thisOnly = choice == InlineChoice.THIS_ONLY;
                run(
                    start,
                    "Inline",
                    (analyzer, files, stopped) -> analyzer.inline(
                        start.file(),
                        start.text(),
                        start.caret(),
                        thisOnly,
                        start.unsaved(),
                        files,
                        stopped
                    )
                );
            }
        );
    }

    /**
     * Changes the signature of the method or constructor named at the caret, after asking for the new one.
     */
    void changeSignature() {
        var start = start(IdeAction.CHANGE_SIGNATURE);
        if (start == null) {
            return;
        }
        prepare(
            start,
            "Preparing Change Signature",
            (analyzer, files, stopped) -> analyzer.signature(start.file(), start.text(), start.caret(), start.unsaved(), files, stopped),
            "Change Signature: put the caret on a method or constructor",
            current -> {
                var spec = askSignature.ask(current);
                if (spec == null) {
                    return;
                }
                run(
                    start,
                    "Change Signature",
                    (analyzer, files, stopped) -> analyzer.changeSignature(
                        start.file(),
                        start.text(),
                        start.caret(),
                        spec,
                        start.unsaved(),
                        files,
                        stopped
                    )
                );
            }
        );
    }

    /**
     * Moves the file's class to another package, after asking which.
     */
    void move() {
        var start = start(IdeAction.MOVE);
        if (start == null) {
            return;
        }
        prepare(
            start,
            "Preparing Move",
            (analyzer, _, _) -> analyzer.moveTarget(start.file(), start.text(), start.caret(), start.unsaved()),
            "Move: put the caret in a class",
            target -> {
                var question = "Move class " + target.name() + " to package:";
                var name = askName.ask("Move", question, target.packageName());
                if ((name == null) || name.strip().equals(target.packageName())) {
                    return;
                }
                run(
                    start,
                    "Moving " + target.name(),
                    (analyzer, files, stopped) -> analyzer.moveClass(
                        start.file(),
                        start.text(),
                        start.caret(),
                        name.strip(),
                        start.unsaved(),
                        files,
                        stopped
                    )
                );
            }
        );
    }

    /**
     * Where a refactoring starts: the tab being edited, when it is one of the project's Java files; else null, after
     * saying so.
     */
    Start start(IdeAction action) {
        var tab = frame.activeTab();
        if ((tab == null) || !frame.analysable(tab)) {
            frame.showMessage(action.label().replace("…", "") + " works in the project's Java files");
            return null;
        }
        var editor = tab.editor();
        return new Start(
            tab,
            tab.path(),
            tab.document().text(),
            tab.document().version(),
            editor.caret(),
            editor.selectionStart(),
            editor.selectionEnd(),
            frame.unsaved(tab)
        );
    }

    /**
     * Works out what a refactoring's dialog needs in the background, then, if the text has not changed meanwhile, hands
     * it to {@code then} on the event thread; says {@code nothing} when there is nothing there to refactor.
     */
    <T> void prepare(Start start, String activity, JavaController.RefactoringWork<T> work, String nothing, Consumer<T> then) {
        java.refactor(start.file(), start.text(), activity, work, worked -> SwingUtilities.invokeLater(() -> {
            var result = result(worked, nothing);
            if ((result != null) && start.current()) {
                then.accept(result);
            }
        }));
    }

    /**
     * Works out a refactoring in the background, then offers it.
     */
    private void run(Start start, String activity, JavaController.RefactoringWork<Refactoring> work) {
        java.refactor(start.file(), start.text(), activity, work, worked -> SwingUtilities.invokeLater(() -> {
            var refactoring = result(worked, activity + ": nothing to change");
            if (refactoring != null) {
                offer(refactoring);
            }
        }));
    }

    /**
     * What a refactoring's work came to, or null after saying why there is nothing: the reason it was refused, or
     * {@code nothing} when it found nothing to work on.
     */
    private <T> T result(JavaController.Worked<T> worked, String nothing) {
        return switch (worked) {
            case JavaController.Refused<T>(var reason) -> {
                frame.showMessage(reason);
                yield null;
            }
            case JavaController.Done<T>(var result) -> {
                if (result == null) {
                    frame.showMessage(nothing);
                }
                yield result;
            }
        };
    }

    /**
     * Makes a refactoring's changes, after asking about its conflicts if it has any.
     */
    void offer(Refactoring refactoring) {
        if (refactoring.changes().isEmpty()) {
            frame.showMessage(refactoring.title() + ": nothing to change");
            return;
        }
        if (!refactoring.conflicts().isEmpty() && !goOnDespiteConflicts.test(refactoring)) {
            frame.showMessage(refactoring.title() + ": cancelled");
            return;
        }
        apply(refactoring);
    }

    /**
     * Puts written code in, and the caret where the user goes on from.
     */
    void insert(Generated generated) {
        if (!apply(generated.refactoring())) {
            return;
        }
        var tab = frame.openFile(generated.file());
        if (tab != null) {
            tab.editor().showPosition(generated.caret(), false);
        }
    }

    /**
     * Makes the changes, unless a file changed since they were worked out or cannot be changed, which is said instead
     * and changes nothing. Returns whether they were made.
     */
    private boolean apply(Refactoring refactoring) {
        for (var change : refactoring.changes()) {
            var problem = cannotChange(change);
            if (problem != null) {
                frame.showMessage(refactoring.title() + ": " + problem + ", so nothing was changed; try again");
                return false;
            }
        }
        var failed = new ArrayList<String>();
        for (var change : refactoring.changes()) {
            try {
                make(change);
            } catch (IOException | RuntimeException e) {
                failed.add(change.file().getFileName() + " (" + e.getMessage() + ")");
            }
        }
        if (!failed.isEmpty()) {
            frame.showMessage(refactoring.title() + ": could not change " + String.join(", ", failed));
            return false;
        }
        var count = refactoring.fileCount();
        frame.showMessage(refactoring.title() + ((count == 1) ? " (1 file)" : " (" + count + " files)"));
        return true;
    }

    /**
     * Why a file cannot be changed as worked out, or null when it can.
     */
    private String cannotChange(Refactoring.FileChange change) {
        var name = change.file().getFileName();
        if ((change.movedTo() != null) && Files.exists(change.movedTo())) {
            return change.movedTo().getFileName() + " exists";
        }
        if (change.created()) {
            return Files.exists(change.file()) ? name + " exists" : null;
        }
        var tab = frame.openTab(change.file());
        if (tab != null) {
            if (!tab.editor().isEditable()) {
                return name + " is read-only";
            }
            return sameText(tab.document(), change.before()) ? null : name + " changed meanwhile";
        }
        try {
            return sameText(Document.load(change.file()), change.before()) ? null : name + " changed meanwhile";
        } catch (IOException e) {
            return name + " cannot be read";
        }
    }

    private static boolean sameText(Document document, String text) {
        return String.join("\n", document.lines()).equals(text.replace("\r\n", "\n").replace('\r', '\n'));
    }

    private void make(Refactoring.FileChange change) throws IOException {
        if (change.created()) {
            Files.writeString(change.file(), change.after(), StandardOpenOption.CREATE_NEW);
            return;
        }
        var changes = new ArrayList<Document.Change>();
        for (var edit : change.edits()) {
            changes.add(new Document.Change(edit.start(), edit.end(), edit.text()));
        }
        if (change.movedTo() != null) {
            Files.createDirectories(change.movedTo().getParent());
        }
        var tab = frame.openTab(change.file());
        if (tab != null) {
            tab.editor().applyChanges(changes);
            if (change.movedTo() != null) {
                tab.document().save(change.movedTo());
                Files.delete(change.file());
                frame.replaceTab(tab, change.movedTo());
            }
            return;
        }
        var document = Document.load(change.file());
        document.replaceAll(changes, new Pos(0, 0));
        document.save(change.target());
        if (change.movedTo() != null) {
            Files.delete(change.file());
        }
    }

    private String askNameInDialog(String title, String question, String name) {
        var answer = JOptionPane.showInputDialog(frame, question, title, JOptionPane.QUESTION_MESSAGE, null, null, name);
        return (answer == null) ? null : answer.toString();
    }

    private ExtractAnswer askExtractInDialog(String title, String expression, String name, int occurrences) {
        var panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.add(new JLabel("<html>Name for <code>" + escape(shortened(expression)) + "</code>:</html>"));
        var field = new JTextField(name, 24);
        field.selectAll();
        panel.add(field);
        var all = new JCheckBox("Replace all " + occurrences + " occurrences", true);
        if (occurrences > 1) {
            panel.add(all);
        }
        SwingUtilities.invokeLater(field::requestFocusInWindow);
        var choice = JOptionPane.showConfirmDialog(frame, panel, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return null;
        }
        return new ExtractAnswer(field.getText(), (occurrences > 1) && all.isSelected());
    }

    private InlineChoice askInlineInDialog(Inline.Target target) {
        var uses = (target.uses() == 1) ? "1 use" : target.uses() + " uses";
        if (!target.atUse()) {
            var message = "Inline " + target.kind() + " " + target.name() + " (" + uses + ") and remove it?";
            var choice = JOptionPane.showConfirmDialog(frame, message, "Inline", JOptionPane.OK_CANCEL_OPTION);
            return (choice == JOptionPane.OK_OPTION) ? InlineChoice.ALL : InlineChoice.CANCEL;
        }
        var options = List.of("Inline all and remove the " + target.kind(), "Inline this use only", "Cancel").toArray();
        var choice = JOptionPane.showOptionDialog(
            frame,
            "Inline " + target.kind() + " " + target.name() + " (" + uses + ")",
            "Inline",
            JOptionPane.YES_NO_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            options,
            options[0]
        );
        return switch (choice) {
            case 0 -> InlineChoice.ALL;
            case 1 -> InlineChoice.THIS_ONLY;
            default -> InlineChoice.CANCEL;
        };
    }

    private ChangeSignature.Spec askSignatureInDialog(ChangeSignature.Current current) {
        return new ChangeSignatureDialog(frame, current).ask();
    }

    private boolean confirmConflicts(Refactoring refactoring) {
        var listed = new ArrayList<>(refactoring.conflicts().subList(0, Math.min(CONFLICTS_LISTED, refactoring.conflicts().size())));
        var more = refactoring.conflicts().size() - listed.size();
        if (more > 0) {
            listed.add("… and " + more + " more");
        }
        var message = refactoring.title() + " would bring these problems:\n\n" + String.join("\n", listed) + "\n\nGo on anyway?";
        var options = List.of("Continue", "Cancel").toArray();
        var choice = JOptionPane.showOptionDialog(
            frame,
            message,
            "Problems Detected",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null,
            options,
            options[1]
        );
        return choice == 0;
    }

    private static String capitalized(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static String shortened(String code) {
        var line = code.strip().replaceAll("\\s+", " ");
        return (line.length() > 60) ? line.substring(0, 57) + "…" : line;
    }

    private static String escape(String text) {
        return HtmlEscapers.htmlEscaper().escape(text);
    }
}
