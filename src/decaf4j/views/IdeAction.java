package decaf4j.views;

import java.util.List;

/**
 * The actions keys can be given to, in the Keymap settings: the main window's menu commands, the editor's own keys, and
 * those of the diff and merge windows. Each has a name in the settings file that never changes, the menu or part of
 * decaf4j it belongs to, its name there, and its keys in IntelliJ IDEA's Windows keymap, written as
 * {@code KeyStroke.getKeyStroke(String)} reads them: the keys of the IntelliJ IDEA action that does the same, or none
 * when that action has none. {@link DefaultKeymap} changes them as IntelliJ IDEA's keymaps for other systems do.
 */
enum IdeAction {

    OPEN_FILE(Scope.MAIN, "file.openFile", "File", "Open File…"),
    OPEN_FOLDER(Scope.MAIN, "file.openFolder", "File", "Open Folder…"),
    SAVE(Scope.MAIN, "file.save", "File", "Save", "ctrl S"),
    CLOSE_TAB(Scope.MAIN, "file.closeTab", "File", "Close Tab", "ctrl F4"),
    SETTINGS(Scope.MAIN, "file.settings", "File", "Settings…", "ctrl alt S"),
    PROJECT_SETTINGS(Scope.MAIN, "file.projectSettings", "File", "Project Settings…", "ctrl alt shift S"),
    LOCAL_HISTORY(Scope.MAIN, "file.localHistory", "File", "Show Local History"),
    LOCAL_HISTORY_SELECTION(Scope.MAIN, "file.localHistorySelection", "File", "Show Local History for Selection"),
    RECENT_CHANGES(Scope.MAIN, "file.recentChanges", "File", "Recent Changes", "alt shift C"),
    PUT_LABEL(Scope.MAIN, "file.putLabel", "File", "Put Label…"),
    CLOSE_WINDOW(Scope.MAIN, "file.closeWindow", "File", "Close Window"),
    EXIT(Scope.MAIN, "file.exit", "File", "Exit"),

    FIND(Scope.MAIN, "edit.find", "Edit", "Find…", "ctrl F", "alt F3"),
    REPLACE(Scope.MAIN, "edit.replace", "Edit", "Replace…", "ctrl R"),
    FIND_NEXT(Scope.MAIN, "edit.findNext", "Edit", "Find Next", "F3", "ctrl L"),
    FIND_PREVIOUS(Scope.MAIN, "edit.findPrevious", "Edit", "Find Previous", "shift F3", "ctrl shift L"),
    FIND_IN_FILES(Scope.MAIN, "edit.findInFiles", "Edit", "Find in Files…", "ctrl shift F"),
    REPLACE_IN_FILES(Scope.MAIN, "edit.replaceInFiles", "Edit", "Replace in Files…", "ctrl shift R"),
    NEXT_RESULT(Scope.MAIN, "edit.nextResult", "Edit", "Next Result", "ctrl alt DOWN"),
    PREVIOUS_RESULT(Scope.MAIN, "edit.previousResult", "Edit", "Previous Result", "ctrl alt UP"),
    SEARCH_PANEL(Scope.MAIN, "edit.searchPanel", "Edit", "Search Results Panel", "alt 3"),
    FIND_USAGES(Scope.MAIN, "edit.findUsages", "Edit", "Find Usages", "alt F7"),
    DATA_FLOW_TO_HERE(Scope.MAIN, "edit.dataFlowToHere", "Edit", "Data Flow to Here"),
    DATA_FLOW_FROM_HERE(Scope.MAIN, "edit.dataFlowFromHere", "Edit", "Data Flow from Here"),
    EDITOR_ONLY(Scope.MAIN, "edit.editorOnly", "Edit", "Editor Only"),
    PREVIEW_ONLY(Scope.MAIN, "edit.previewOnly", "Edit", "Preview Only"),

    GO_TO_CLASS(Scope.MAIN, "navigate.goToClass", "Navigate", "Go to Class…", "ctrl N"),
    GO_TO_FILE(Scope.MAIN, "navigate.goToFile", "Navigate", "Go to File…", "ctrl shift N"),
    // IntelliJ IDEA opens it with Shift pressed twice, which is no key a keymap can hold: the window watches for it.
    SEARCH_EVERYWHERE(Scope.MAIN, "navigate.searchEverywhere", "Navigate", "Search Everywhere…"),
    GO_TO_DECLARATION(Scope.MAIN, "navigate.goToDeclaration", "Navigate", "Go to Declaration", "ctrl B"),
    GO_TO_IMPLEMENTATION(Scope.MAIN, "navigate.goToImplementation", "Navigate", "Go to Implementation(s)", "ctrl alt B"),
    GO_TO_SUPER_METHOD(Scope.MAIN, "navigate.goToSuperMethod", "Navigate", "Go to Super Method", "ctrl U"),
    GO_TO_LINE(Scope.MAIN, "navigate.goToLine", "Navigate", "Go to Line…", "ctrl G"),
    BACK(Scope.MAIN, "navigate.back", "Navigate", "Back", "ctrl alt LEFT"),
    FORWARD(Scope.MAIN, "navigate.forward", "Navigate", "Forward", "ctrl alt RIGHT"),

    GENERATE(Scope.MAIN, "code.generate", "Code", "Generate…", "alt INSERT"),
    OVERRIDE_METHODS(Scope.MAIN, "code.overrideMethods", "Code", "Override Methods…", "ctrl O"),
    IMPLEMENT_METHODS(Scope.MAIN, "code.implementMethods", "Code", "Implement Methods…", "ctrl I"),
    REFORMAT_CODE(Scope.MAIN, "code.reformat", "Code", "Reformat Code", "ctrl alt L"),
    OPTIMIZE_IMPORTS(Scope.MAIN, "code.optimizeImports", "Code", "Optimize Imports", "ctrl alt O"),

    RENAME(Scope.MAIN, "refactor.rename", "Refactor", "Rename…", "shift F6"),
    CHANGE_SIGNATURE(Scope.MAIN, "refactor.changeSignature", "Refactor", "Change Signature…", "ctrl F6"),
    MOVE(Scope.MAIN, "refactor.move", "Refactor", "Move…", "F6"),
    EXTRACT_VARIABLE(Scope.MAIN, "refactor.extractVariable", "Refactor", "Extract Variable…", "ctrl alt V"),
    EXTRACT_CONSTANT(Scope.MAIN, "refactor.extractConstant", "Refactor", "Extract Constant…", "ctrl alt C"),
    EXTRACT_FIELD(Scope.MAIN, "refactor.extractField", "Refactor", "Extract Field…", "ctrl alt F"),
    EXTRACT_PARAMETER(Scope.MAIN, "refactor.extractParameter", "Refactor", "Extract Parameter…", "ctrl alt P"),
    EXTRACT_METHOD(Scope.MAIN, "refactor.extractMethod", "Refactor", "Extract Method…", "ctrl alt M"),
    INLINE(Scope.MAIN, "refactor.inline", "Refactor", "Inline…", "ctrl alt N"),

    COMPARE_WITH_SAVED(Scope.MAIN, "compare.withSaved", "Compare", "Compare with Saved"),
    COMPARE_WITH_FILE(Scope.MAIN, "compare.withFile", "Compare", "Compare with File…"),
    COMPARE_TWO_FILES(Scope.MAIN, "compare.twoFiles", "Compare", "Compare Two Files…"),
    MERGE_THREE_FILES(Scope.MAIN, "compare.mergeThreeFiles", "Compare", "Merge Three Files…"),
    COMPARE_WITH_HEAD(Scope.MAIN, "compare.withHead", "Compare", "Compare with HEAD"),
    COMPARE_WITH_BRANCH(Scope.MAIN, "compare.withBranch", "Compare", "Compare with Branch…"),

    COMMIT(Scope.MAIN, "git.commit", "Git", "Commit…", "ctrl K"),
    PUSH(Scope.MAIN, "git.push", "Git", "Push…", "ctrl shift K"),
    FORCE_PUSH(Scope.MAIN, "git.forcePush", "Git", "Force Push…"),
    PULL_MERGE(Scope.MAIN, "git.pullMerge", "Git", "Pull (Merge)", "ctrl T"),
    PULL_REBASE(Scope.MAIN, "git.pullRebase", "Git", "Pull (Rebase)"),
    FETCH(Scope.MAIN, "git.fetch", "Git", "Fetch"),
    BRANCHES(Scope.MAIN, "git.branches", "Git", "Branches…", "ctrl shift BACK_QUOTE"),
    NEW_BRANCH(Scope.MAIN, "git.newBranch", "Git", "New Branch…"),
    STASH(Scope.MAIN, "git.stash", "Git", "Stash Changes…"),
    RESOLVE_CONFLICTS(Scope.MAIN, "git.resolveConflicts", "Git", "Resolve Conflicts…"),
    CONTINUE(Scope.MAIN, "git.continue", "Git", "Continue"),
    SKIP_COMMIT(Scope.MAIN, "git.skipCommit", "Git", "Skip Commit"),
    ABORT(Scope.MAIN, "git.abort", "Git", "Abort"),
    NEW_WORKTREE(Scope.MAIN, "git.newWorktree", "Git", "New Worktree…"),
    SHOW_WORKTREES(Scope.MAIN, "git.showWorktrees", "Git", "Show Worktrees"),
    SHOW_PULL_REQUESTS(Scope.MAIN, "git.showPullRequests", "Git", "Show Pull Requests"),
    CREATE_PULL_REQUEST(Scope.MAIN, "git.createPullRequest", "Git", "Create Pull Request…"),
    FILE_HISTORY(Scope.MAIN, "git.fileHistory", "Git", "Show History for File"),
    BLAME(Scope.MAIN, "git.blame", "Git", "Annotate with Git Blame"),
    SHOW_LOG(Scope.MAIN, "git.log", "Git", "Show Log"),
    GIT_PANEL(Scope.MAIN, "git.panel", "Git", "Git Panel", "alt 9"),

    IMPORT_BUILD(Scope.MAIN, "build.import", "Build", "Import Maven, Gradle or sbt Project…"),
    RELOAD_BUILD(Scope.MAIN, "build.reload", "Build", "Reload Maven/Gradle/sbt Build", "ctrl shift O"),

    RUN(Scope.MAIN, "run.run", "Run", "Run", "shift F10"),
    RUN_CURRENT_FILE(Scope.MAIN, "run.runCurrentFile", "Run", "Run Current File", "ctrl shift F10"),
    EDIT_CONFIGURATIONS(Scope.MAIN, "run.editConfigurations", "Run", "Edit Configurations…"),
    DEBUG(Scope.MAIN, "run.debug", "Run", "Debug", "shift F9"),
    DEBUG_CURRENT_FILE(Scope.MAIN, "run.debugCurrentFile", "Run", "Debug Current File"),
    ATTACH_DEBUGGER(Scope.MAIN, "run.attachDebugger", "Run", "Attach Debugger to JVM…", "ctrl alt F5"),
    RERUN_TESTS(Scope.MAIN, "run.rerunTests", "Run", "Rerun Tests", "alt shift R"),
    RERUN_FAILED_TESTS(Scope.MAIN, "run.rerunFailedTests", "Run", "Rerun Failed Tests"),
    RELOAD_CLASSES(Scope.MAIN, "run.reloadClasses", "Run", "Reload Changed Classes", "ctrl F9"),
    STOP(Scope.MAIN, "run.stop", "Run", "Stop", "ctrl F2"),
    RUN_PANEL(Scope.MAIN, "run.panel", "Run", "Run Panel", "alt 4"),
    TOGGLE_BREAKPOINT(Scope.MAIN, "run.toggleBreakpoint", "Run", "Toggle Breakpoint", "ctrl F8"),
    VIEW_BREAKPOINTS(Scope.MAIN, "run.viewBreakpoints", "Run", "View Breakpoints…", "ctrl shift F8"),
    RESUME(Scope.MAIN, "run.resume", "Run", "Resume Program", "F9"),
    PAUSE(Scope.MAIN, "run.pause", "Run", "Pause Program"),
    STEP_OVER(Scope.MAIN, "run.stepOver", "Run", "Step Over", "F8"),
    STEP_INTO(Scope.MAIN, "run.stepInto", "Run", "Step Into", "F7"),
    STEP_OUT(Scope.MAIN, "run.stepOut", "Run", "Step Out", "shift F8"),
    RUN_TO_CURSOR(Scope.MAIN, "run.runToCursor", "Run", "Run to Cursor", "alt F9"),
    EVALUATE(Scope.MAIN, "run.evaluate", "Run", "Evaluate Expression…", "alt F8"),

    // Ctrl+Enter is IntelliJ IDEA's Console.Execute.Multiline, which runs a database console's statement; it works in SQL
    // files, which are decaf4j's consoles. Ctrl+Alt+E is Console.History.Browse.
    DB_EXECUTE(Scope.MAIN, "database.execute", "Database", "Execute", "ctrl ENTER"),
    DB_EXPLAIN(Scope.MAIN, "database.explain", "Database", "Explain Plan"),
    DB_EXPLAIN_ANALYZE(Scope.MAIN, "database.explainAnalyze", "Database", "Explain Analyze"),
    DB_HISTORY(Scope.MAIN, "database.history", "Database", "Query History…", "ctrl alt E"),
    DB_COMMIT(Scope.MAIN, "database.commit", "Database", "Commit Transaction"),
    DB_ROLLBACK(Scope.MAIN, "database.rollback", "Database", "Roll Back Transaction"),
    DB_NEW_CONSOLE(Scope.MAIN, "database.newConsole", "Database", "New Console"),
    DB_CONNECTIONS(Scope.MAIN, "database.connections", "Database", "Connections…"),
    DB_PANEL(Scope.MAIN, "database.panel", "Database", "Database Tool Window"),

    PROJECT_PANEL(Scope.MAIN, "window.projectPanel", "Window", "Project Tool Window", "alt 1"),
    TERMINAL_PANEL(Scope.MAIN, "window.terminalPanel", "Window", "Terminal Tool Window", "alt F12"),
    // IntelliJ IDEA has nothing like these: their keys are decaf4j's own, ones its keymaps leave free.
    WORKTREES_PANEL(Scope.MAIN, "window.worktreesPanel", "Window", "Worktrees Tool Window", "ctrl alt shift A"),
    AGENT_NEEDING_YOU(Scope.MAIN, "window.agentNeedingYou", "Window", "Go to Terminal That Needs You", "alt shift W"),
    // IntelliJ IDEA's Activity Monitor (Help › Diagnostic Tools) has no key.
    PROFILE_THREADS(Scope.MAIN, "profile.threads", "Profile", "Threads of a Running Program…"),
    PROFILE_MEMORY(Scope.MAIN, "profile.memory", "Profile", "Memory Snapshot of a Running Program…"),
    PROFILE_RECORD(Scope.MAIN, "profile.record", "Profile", "Record a Program on a Server…"),
    PROFILE_OPEN(Scope.MAIN, "profile.open", "Profile", "Open Snapshot, Recording or Thread Dump…"),

    ACTIVITY_MONITOR(Scope.MAIN, "window.activityMonitor", "Window", "Activity Monitor"),

    HIDE_TOOL_WINDOW(Scope.MAIN, "window.hideToolWindow", "Window", "Hide Active Tool Window", "shift ESCAPE"),

    LEFT(Scope.EDITOR, "editor.left", "Editor", "Left", "LEFT"),
    LEFT_SELECTING(Scope.EDITOR, "editor.leftSelecting", "Editor", "Left with Selection", "shift LEFT"),
    RIGHT(Scope.EDITOR, "editor.right", "Editor", "Right", "RIGHT"),
    RIGHT_SELECTING(Scope.EDITOR, "editor.rightSelecting", "Editor", "Right with Selection", "shift RIGHT"),
    WORD_LEFT(Scope.EDITOR, "editor.wordLeft", "Editor", "Previous Word", "ctrl LEFT"),
    WORD_LEFT_SELECTING(Scope.EDITOR, "editor.wordLeftSelecting", "Editor", "Previous Word with Selection", "ctrl shift LEFT"),
    WORD_RIGHT(Scope.EDITOR, "editor.wordRight", "Editor", "Next Word", "ctrl RIGHT"),
    WORD_RIGHT_SELECTING(Scope.EDITOR, "editor.wordRightSelecting", "Editor", "Next Word with Selection", "ctrl shift RIGHT"),
    UP(Scope.EDITOR, "editor.up", "Editor", "Up", "UP"),
    UP_SELECTING(Scope.EDITOR, "editor.upSelecting", "Editor", "Up with Selection", "shift UP"),
    DOWN(Scope.EDITOR, "editor.down", "Editor", "Down", "DOWN"),
    DOWN_SELECTING(Scope.EDITOR, "editor.downSelecting", "Editor", "Down with Selection", "shift DOWN"),
    PAGE_UP(Scope.EDITOR, "editor.pageUp", "Editor", "Page Up", "PAGE_UP"),
    PAGE_UP_SELECTING(Scope.EDITOR, "editor.pageUpSelecting", "Editor", "Page Up with Selection", "shift PAGE_UP"),
    PAGE_DOWN(Scope.EDITOR, "editor.pageDown", "Editor", "Page Down", "PAGE_DOWN"),
    PAGE_DOWN_SELECTING(Scope.EDITOR, "editor.pageDownSelecting", "Editor", "Page Down with Selection", "shift PAGE_DOWN"),
    LINE_START(Scope.EDITOR, "editor.lineStart", "Editor", "Line Start", "HOME"),
    LINE_START_SELECTING(Scope.EDITOR, "editor.lineStartSelecting", "Editor", "Line Start with Selection", "shift HOME"),
    LINE_END(Scope.EDITOR, "editor.lineEnd", "Editor", "Line End", "END"),
    LINE_END_SELECTING(Scope.EDITOR, "editor.lineEndSelecting", "Editor", "Line End with Selection", "shift END"),
    DOCUMENT_START(Scope.EDITOR, "editor.documentStart", "Editor", "Document Start", "ctrl HOME"),
    DOCUMENT_START_SELECTING(Scope.EDITOR, "editor.documentStartSelecting", "Editor", "Document Start with Selection", "ctrl shift HOME"),
    DOCUMENT_END(Scope.EDITOR, "editor.documentEnd", "Editor", "Document End", "ctrl END"),
    DOCUMENT_END_SELECTING(Scope.EDITOR, "editor.documentEndSelecting", "Editor", "Document End with Selection", "ctrl shift END"),
    BACKSPACE(Scope.EDITOR, "editor.backspace", "Editor", "Delete Previous Character", "BACK_SPACE", "shift BACK_SPACE"),
    DELETE(Scope.EDITOR, "editor.delete", "Editor", "Delete Next Character", "DELETE"),
    NEW_LINE(Scope.EDITOR, "editor.newLine", "Editor", "New Line", "ENTER"),
    START_NEW_LINE(Scope.EDITOR, "editor.startNewLine", "Editor", "Start New Line", "shift ENTER"),
    START_NEW_LINE_BEFORE(Scope.EDITOR, "editor.startNewLineBefore", "Editor", "Start New Line Before Current", "ctrl alt ENTER"),
    DUPLICATE(Scope.EDITOR, "editor.duplicate", "Editor", "Duplicate Line or Selection", "ctrl D"),
    DELETE_LINE(Scope.EDITOR, "editor.deleteLine", "Editor", "Delete Line", "ctrl Y"),
    JOIN_LINES(Scope.EDITOR, "editor.joinLines", "Editor", "Join Lines", "ctrl shift J"),
    MOVE_LINE_UP(Scope.EDITOR, "editor.moveLineUp", "Editor", "Move Line Up", "alt shift UP"),
    MOVE_LINE_DOWN(Scope.EDITOR, "editor.moveLineDown", "Editor", "Move Line Down", "alt shift DOWN"),
    MOVE_STATEMENT_UP(Scope.EDITOR, "editor.moveStatementUp", "Editor", "Move Statement Up", "ctrl shift UP"),
    MOVE_STATEMENT_DOWN(Scope.EDITOR, "editor.moveStatementDown", "Editor", "Move Statement Down", "ctrl shift DOWN"),
    EXTEND_SELECTION(Scope.EDITOR, "editor.extendSelection", "Editor", "Extend Selection", "ctrl W"),
    SHRINK_SELECTION(Scope.EDITOR, "editor.shrinkSelection", "Editor", "Shrink Selection", "ctrl shift W"),
    SELECT_NEXT_OCCURRENCE(Scope.EDITOR, "editor.selectNextOccurrence", "Editor", "Add Selection for Next Occurrence", "alt J"),
    UNSELECT_OCCURRENCE(Scope.EDITOR, "editor.unselectOccurrence", "Editor", "Unselect Occurrence", "alt shift J"),
    SELECT_ALL_OCCURRENCES(Scope.EDITOR, "editor.selectAllOccurrences", "Editor", "Select All Occurrences", "ctrl alt shift J"),
    CARET_PER_LINE(Scope.EDITOR, "editor.caretPerLine", "Editor", "Add Carets to Ends of Selected Lines", "alt shift G"),
    CLONE_CARET_ABOVE(Scope.EDITOR, "editor.cloneCaretAbove", "Editor", "Clone Caret Above"),
    CLONE_CARET_BELOW(Scope.EDITOR, "editor.cloneCaretBelow", "Editor", "Clone Caret Below"),
    INSERT_LIVE_TEMPLATE(Scope.EDITOR, "editor.insertLiveTemplate", "Editor", "Insert Live Template…", "ctrl J"),
    SURROUND_WITH(Scope.EDITOR, "editor.surroundWith", "Editor", "Surround With…", "ctrl alt T"),
    INDENT(Scope.EDITOR, "editor.indent", "Editor", "Indent", "TAB"),
    UNINDENT(Scope.EDITOR, "editor.unindent", "Editor", "Unindent", "shift TAB"),
    SELECT_ALL(Scope.EDITOR, "editor.selectAll", "Editor", "Select All", "ctrl A"),
    COPY(Scope.EDITOR, "editor.copy", "Editor", "Copy", "ctrl C", "ctrl INSERT"),
    CUT(Scope.EDITOR, "editor.cut", "Editor", "Cut", "ctrl X", "shift DELETE"),
    PASTE(Scope.EDITOR, "editor.paste", "Editor", "Paste", "ctrl V", "shift INSERT"),
    UNDO(Scope.EDITOR, "editor.undo", "Editor", "Undo", "ctrl Z", "alt BACK_SPACE"),
    REDO(Scope.EDITOR, "editor.redo", "Editor", "Redo", "ctrl shift Z", "alt shift BACK_SPACE"),
    TOGGLE_LINE_COMMENT(Scope.EDITOR, "editor.toggleLineComment", "Editor", "Comment with Line Comment", "ctrl SLASH", "ctrl DIVIDE"),
    MATCHING_BRACKET(Scope.EDITOR, "editor.matchingBracket", "Editor", "Go to Matching Bracket", "ctrl shift M"),
    FOLD(Scope.EDITOR, "editor.fold", "Editor", "Fold Block", "ctrl MINUS", "ctrl SUBTRACT"),
    UNFOLD(Scope.EDITOR, "editor.unfold", "Editor", "Unfold Block", "ctrl EQUALS", "ctrl ADD"),
    FOLD_ALL(Scope.EDITOR, "editor.foldAll", "Editor", "Fold All", "ctrl shift MINUS", "ctrl shift SUBTRACT"),
    UNFOLD_ALL(Scope.EDITOR, "editor.unfoldAll", "Editor", "Unfold All", "ctrl shift EQUALS", "ctrl shift ADD"),
    NEXT_PROBLEM(Scope.EDITOR, "editor.nextProblem", "Editor", "Next Problem", "F2"),
    PREVIOUS_PROBLEM(Scope.EDITOR, "editor.previousProblem", "Editor", "Previous Problem", "shift F2"),
    COMPLETE(Scope.EDITOR, "editor.complete", "Editor", "Complete Code", "ctrl SPACE"),
    PARAMETER_INFO(Scope.EDITOR, "editor.parameterInfo", "Editor", "Parameter Info", "ctrl P"),
    QUICK_DOCUMENTATION(Scope.EDITOR, "editor.quickDocumentation", "Editor", "Quick Documentation", "ctrl Q"),
    SHOW_CONTEXT_MENU(Scope.EDITOR, "editor.contextMenu", "Editor", "Show Context Menu", "CONTEXT_MENU"),
    SHOW_CONTEXT_ACTIONS(Scope.EDITOR, "editor.contextActions", "Editor", "Show Context Actions", "alt ENTER"),

    NEXT_CHANGE(Scope.DIFF, "diff.nextChange", "Diff and Merge", "Next Change", "F7"),
    PREVIOUS_CHANGE(Scope.DIFF, "diff.previousChange", "Diff and Merge", "Previous Change", "shift F7"),
    CLOSE_DIFF(Scope.DIFF, "diff.close", "Diff and Merge", "Close the Diff", "ESCAPE"),
    ACCEPT_LEFT(Scope.DIFF, "merge.acceptLeft", "Diff and Merge", "Take the Left Side's Change", "ctrl alt R"),
    ACCEPT_RIGHT(Scope.DIFF, "merge.acceptRight", "Diff and Merge", "Take the Right Side's Change", "ctrl alt A"),
    REVERT_CHANGE(Scope.DIFF, "merge.revert", "Diff and Merge", "Revert the Change"),
    SAVE_MERGE(Scope.DIFF, "merge.save", "Diff and Merge", "Save the Result", "ctrl S"),

    // Copying copies only when text is selected; otherwise the key goes to the program, so Ctrl+C still interrupts it.
    TERMINAL_COPY(Scope.TERMINAL, "terminal.copy", "Terminal", "Copy", "ctrl C", "ctrl INSERT"),
    TERMINAL_PASTE(Scope.TERMINAL, "terminal.paste", "Terminal", "Paste", "ctrl V", "shift INSERT"),
    TERMINAL_SELECT_ALL(Scope.TERMINAL, "terminal.selectAll", "Terminal", "Select All"),
    TERMINAL_CLEAR(Scope.TERMINAL, "terminal.clear", "Terminal", "Clear Buffer"),
    TERMINAL_NEW_TAB(Scope.TERMINAL, "terminal.newTab", "Terminal", "New Tab", "ctrl shift T"),
    TERMINAL_CLOSE_TAB(Scope.TERMINAL, "terminal.closeTab", "Terminal", "Close Tab", "ctrl F4"),
    TERMINAL_MOVE_TO_EDITOR(Scope.TERMINAL, "terminal.moveToEditor", "Terminal", "Move to Editor"),
    TERMINAL_MOVE_TO_PANEL(Scope.TERMINAL, "terminal.moveToPanel", "Terminal", "Move to Terminal Tool Window"),
    TERMINAL_LINE_UP(Scope.TERMINAL, "terminal.lineUp", "Terminal", "Scroll Up a Line", "ctrl UP"),
    TERMINAL_LINE_DOWN(Scope.TERMINAL, "terminal.lineDown", "Terminal", "Scroll Down a Line", "ctrl DOWN"),
    TERMINAL_PAGE_UP(Scope.TERMINAL, "terminal.pageUp", "Terminal", "Scroll Up a Page", "shift PAGE_UP"),
    TERMINAL_PAGE_DOWN(Scope.TERMINAL, "terminal.pageDown", "Terminal", "Scroll Down a Page", "shift PAGE_DOWN");

    /**
     * Where an action's keys work: in the main window, in every editor (in the diff and merge windows too), in the
     * diff and merge windows, or in a terminal. A key does one thing where it works: two actions that work in the same
     * place cannot share it, and an editor's key is taken before its window's. A terminal sends the program every key
     * but its own actions' and the Window menu's, so its keys may be the editor's and the window's too.
     */
    enum Scope {
        MAIN,
        EDITOR,
        DIFF,
        TERMINAL;

        boolean overlaps(Scope other) {
            if ((this == TERMINAL) || (other == TERMINAL)) {
                return this == other;
            }
            return (this == other) || (this == EDITOR) || (other == EDITOR);
        }
    }

    private final Scope scope;
    private final String id;
    private final String group;
    private final String label;
    private final List<String> defaults;

    IdeAction(Scope scope, String id, String group, String label, String... defaults) {
        this.scope = scope;
        this.id = id;
        this.group = group;
        this.label = label;
        this.defaults = List.of(defaults);
    }

    Scope scope() {
        return scope;
    }

    /**
     * The action's name in the settings file.
     */
    String id() {
        return id;
    }

    /**
     * The menu, or the part of decaf4j, the action belongs to.
     */
    String group() {
        return group;
    }

    String label() {
        return label;
    }

    /**
     * Its keys in IntelliJ IDEA's Windows keymap, as written in this file; {@link DefaultKeymap#keys} gives those of the
     * system decaf4j runs on.
     */
    List<String> defaults() {
        return defaults;
    }

    /**
     * The action with that name in the settings file, or null when there is none.
     */
    static IdeAction byId(String id) {
        for (var action : values()) {
            if (action.id.equals(id)) {
                return action;
            }
        }
        return null;
    }
}
