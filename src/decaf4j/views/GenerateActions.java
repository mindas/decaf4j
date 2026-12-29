package decaf4j.views;

import decaf4j.analysis.Generate;
import decaf4j.controllers.JavaController;
import decaf4j.models.Pos;
import java.util.List;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;

/**
 * The Code menu's Generate, Override Methods and Implement Methods, as IntelliJ IDEA's: each has javac find what there is
 * to choose from in the class at the caret, asks for the fields or methods, and writes them in as one edit that undo takes
 * back.
 */
final class GenerateActions {

    /**
     * Asks which of the fields or methods proposed to write; their ids, or null when the user cancels.
     */
    @FunctionalInterface
    interface MembersQuestion {

        List<String> ask(Generate.Proposal proposal);
    }

    private final IdeFrame frame;
    private final JavaController java;
    private final RefactorActions actions;

    /**
     * Asks for the members to write. Tests answer it themselves.
     */
    MembersQuestion askMembers = this::askMembersInDialog;

    /**
     * What Generate offers, for tests: the popup it showed last.
     */
    private JPopupMenu popup;

    GenerateActions(IdeFrame frame, JavaController java, RefactorActions actions) {
        this.frame = frame;
        this.java = java;
        this.actions = actions;
    }

    /**
     * Shows what Generate can write, at the caret.
     */
    void choose() {
        var start = actions.start(IdeAction.GENERATE);
        if (start == null) {
            return;
        }
        var menu = new JPopupMenu("Generate");
        for (var kind : Generate.Kind.values()) {
            var item = new JMenuItem(kind.ofMethods() ? kind.label() + "…" : kind.label());
            if (kind == Generate.Kind.OVERRIDE) {
                menu.addSeparator();
            }
            item.addActionListener(_ -> {
                MenuSelectionManager.defaultManager().clearSelectedPath();
                generate(kind);
            });
            menu.add(item);
        }
        popup = menu;
        var editor = start.tab().editor();
        var at = editor.pointBelow(editor.caret());
        menu.show(editor, at.x, at.y);
        MenuSelectionManager.defaultManager().setSelectedPath(new MenuElement[] {menu, (MenuElement) menu.getComponent(0)});
    }

    JPopupMenu popup() {
        return popup;
    }

    void generate(Generate.Kind kind) {
        var action = switch (kind) {
            case OVERRIDE -> IdeAction.OVERRIDE_METHODS;
            case IMPLEMENT -> IdeAction.IMPLEMENT_METHODS;
            default -> IdeAction.GENERATE;
        };
        var start = actions.start(action);
        if (start != null) {
            generate(kind, start, start.caret());
        }
    }

    /**
     * Implement Methods for the class whose declaration ends at {@code header}, before the brace of its body.
     */
    void implement(EditorTab tab, Pos header) {
        var start = actions.start(IdeAction.IMPLEMENT_METHODS);
        if ((start != null) && (start.tab() == tab)) {
            generate(Generate.Kind.IMPLEMENT, start, braceAfter(start, header));
        }
    }

    private static Pos braceAfter(RefactorActions.Start start, Pos header) {
        var document = start.tab().document();
        for (var line = header.line(); line < document.lineCount(); line++) {
            var brace = document.line(line).indexOf('{', (line == header.line()) ? header.column() : 0);
            if (brace >= 0) {
                return new Pos(line, brace);
            }
        }
        return header;
    }

    private void generate(Generate.Kind kind, RefactorActions.Start start, Pos at) {
        var libraries = java.librarySources();
        var nothing = kind.label() + ": put the caret in a class";
        actions.prepare(
            start,
            "Preparing " + kind.label(),
            (analyzer, _, _) -> analyzer.generateProposal(start.file(), start.text(), kind, at, start.unsaved(), libraries),
            nothing,
            proposal -> {
                // A class with no fields has only one toString() and one constructor to write.
                var chosen = proposal.choices().isEmpty() ? List.<String>of() : askMembers.ask(proposal);
                if (chosen == null) {
                    return;
                }
                actions.prepare(
                    start,
                    kind.label(),
                    (analyzer, _, stopped) -> analyzer.generate(
                        start.file(),
                        start.text(),
                        kind,
                        at,
                        chosen,
                        start.unsaved(),
                        libraries,
                        stopped
                    ),
                    nothing,
                    actions::insert
                );
            }
        );
    }

    private List<String> askMembersInDialog(Generate.Proposal proposal) {
        return new MembersDialog(frame, proposal).ask();
    }
}
