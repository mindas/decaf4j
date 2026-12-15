package decaf4j.views;

import decaf4j.analysis.Completion;
import decaf4j.controllers.DatabaseController;
import decaf4j.controllers.DatabaseController.Failed;
import decaf4j.controllers.DatabaseController.Got;
import decaf4j.controllers.DatabaseController.Kind;
import decaf4j.controllers.DatabaseController.Run;
import decaf4j.controllers.DatabaseController.Statement;
import decaf4j.database.ConnectionProfile;
import decaf4j.database.ConnectionProfiles;
import decaf4j.database.DatabaseKind;
import decaf4j.database.DatabaseObjects.Column;
import decaf4j.database.DatabaseObjects.Table;
import decaf4j.database.DatabaseObjects.TableDetails;
import decaf4j.database.Dialect;
import decaf4j.database.Outcome;
import decaf4j.database.QueryResult;
import decaf4j.database.ResultExport;
import decaf4j.database.SqlCompletion;
import decaf4j.database.SqlParameters;
import decaf4j.database.SqlScript;
import decaf4j.database.TableEdits;
import decaf4j.models.LineOffsets;
import decaf4j.models.Pos;
import java.awt.Component;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * The database client: it ties the {@link DatabaseController} to the window's parts, the Database tool window
 * ({@link DatabasePanel}), the results panel below the editor ({@link ResultsPanel}), and the bar over each SQL file
 * ({@link SqlBar}), which makes the file a console on a connection. It works out what to run from the caret or the
 * selection, asks for parameters' values, asks before changing a production database or every row of a table, opens
 * consoles (kept in the project's {@code .decaf4j/consoles}), and makes a result editable when its rows come from one
 * table with a primary key.
 *
 * <p>Identity class: it holds the window's live database state.
 */
final class DatabaseTool implements DatabaseController.View, ResultGrid.Actions, SqlBar.Actions, DatabasePanel.Actions {

    /**
     * What the tool needs of the window.
     */
    interface Host {

        Component window();

        void showResults();

        void showDatabasePanel();

        void showMessage(String text);

        /**
         * Opens a file in a tab and chooses it; null when it cannot be opened.
         */
        EditorTab openFile(Path file);
    }

    /**
     * Asks the user to choose; tests answer in its place. Gives the index of the option chosen, or -1.
     */
    @FunctionalInterface
    interface Questions {
        int ask(String title, String message, List<String> options);
    }

    static final String CONSOLES = "consoles";

    private final Host host;
    private final DatabaseController controller;
    private final DatabasePanel panel;
    private final ResultsPanel results;
    private final Map<EditorTab, SqlBar> bars = new LinkedHashMap<>();

    /**
     * The tables runs opened from the tool window read, by run id, so their results can be edited without guessing.
     */
    private final Map<Long, Table> openedTables = new HashMap<>();
    private Questions questions = this::askInDialog;

    DatabaseTool(Host host, Runnable hidePanel, Runnable hideResults) {
        this.host = host;
        controller = new DatabaseController(this);
        panel = new DatabasePanel(controller, this, hidePanel);
        results = new ResultsPanel(this, hideResults);
    }

    DatabaseController controller() {
        return controller;
    }

    DatabasePanel panel() {
        return panel;
    }

    ResultsPanel results() {
        return results;
    }

    void setQuestions(Questions newQuestions) {
        questions = newQuestions;
    }

    /**
     * Opens a project's connections, closing the last project's.
     */
    void open(Path project) {
        controller.closeAll();
        controller.open(project);
        panel.setProfiles(controller.profiles().profiles());
        updateBars();
    }

    // ---- SQL files

    /**
     * Puts the console bar over a tab when its file is SQL.
     */
    void attach(EditorTab tab) {
        if (!isSql(tab.path())) {
            return;
        }
        var bar = new SqlBar(tab, this);
        tab.setToolBar(bar);
        bars.put(tab, bar);
        updateBar(bar);
    }

    void detach(EditorTab tab) {
        bars.remove(tab);
    }

    static boolean isSql(Path path) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".sql");
    }

    SqlBar bar(EditorTab tab) {
        return bars.get(tab);
    }

    private void updateBars() {
        for (var bar : bars.values()) {
            updateBar(bar);
        }
    }

    private void updateBars(String profileId) {
        for (var bar : bars.values()) {
            if (profileId.equals(bar.profileId())) {
                updateBar(bar);
            }
        }
    }

    private void updateBar(SqlBar bar) {
        var profiles = controller.profiles();
        var binding = profiles.binding(bar.tab().path());
        var profileId = (binding == null) ? null : binding.profileId();
        if ((profileId != null) && (profiles.byId(profileId) == null)) {
            profileId = null;
        }
        var schema = (binding == null) ? "" : binding.schema();
        var session = (profileId == null) ? null : controller.session(profileId);
        var connected = session != null;
        var autoCommit = !connected || session.isAutoCommit();
        var pending = connected && session.hasPendingChanges();
        var running = (profileId != null) && controller.isRunning(profileId);
        bar.update(profiles.profiles(), profileId, schema, connected, autoCommit, pending, running);
    }

    private ConnectionProfile profile(String profileId) {
        return (profileId == null) ? null : controller.profiles().byId(profileId);
    }

    private Dialect dialect(String profileId) {
        var session = controller.session(profileId);
        if (session != null) {
            return session.dialect();
        }
        var profile = profile(profileId);
        return (profile == null) ? Dialect.GENERIC : Dialect.of(profile.kind());
    }

    // ---- SqlBar.Actions

    @Override
    public void execute(SqlBar bar, Kind kind) {
        var profileId = bar.profileId();
        if (profileId == null) {
            if (controller.profiles().profiles().isEmpty()) {
                host.showMessage("Add a database connection first");
                editConnections(null);
            } else {
                host.showMessage("Choose the connection to run on");
                bar.profileCombo().showPopup();
            }
            return;
        }
        var profile = profile(profileId);
        var dialect = dialect(profileId);
        var tab = bar.tab();
        var texts = statementsToRun(tab, dialect, kind);
        if (texts.isEmpty()) {
            host.showMessage("No statement at the caret");
            return;
        }
        var statements = new ArrayList<Statement>();
        for (var text : texts) {
            var parameters = SqlParameters.of(text.text(), dialect);
            var values = List.<SqlParameters.Value>of();
            if (!parameters.isEmpty()) {
                values = ParametersDialog.ask(host.window(), parameters, dialect, controller.history().parameters());
                if (values == null) {
                    return;
                }
                controller.rememberParameters(ParametersDialog.byName(parameters.names(), values));
            }
            statements.add(new Statement(text.text(), text.start(), parameters, values));
        }
        if ((kind != Kind.EXPLAIN) && !confirmChanges(profile, statements, dialect)) {
            return;
        }
        var run = new Run(controller.nextRunId(), profileId, bar.schema(), statements, kind, bar.limit(), tab.path());
        start(run);
    }

    /**
     * Asks before statements change a production database, or every row of a table; true to go on.
     */
    private boolean confirmChanges(ConnectionProfile profile, List<Statement> statements, Dialect dialect) {
        var unsafe = statements.stream().filter(statement -> SqlScript.unsafe(statement.text(), dialect)).toList();
        if (!unsafe.isEmpty()) {
            var verb = SqlScript.verb(unsafe.getFirst().text(), dialect);
            var answer = questions.ask(
                "Unsafe Statement",
                verb + " without WHERE changes every row of the table:\n\n" + ResultsPanel.firstLines(unsafe.getFirst().text()),
                List.of("Run It", "Cancel")
            );
            if (answer != 0) {
                return false;
            }
        }
        var changing = statements.stream().filter(statement -> SqlScript.changesData(statement.text(), dialect)).count();
        if (profile.production() && (changing > 0)) {
            var answer = questions.ask(
                "Production Database",
                profile.displayName() + " is a production database, and " + changing
                    + ((changing == 1) ? " statement changes" : " statements change") + " it. Run?",
                List.of("Run", "Cancel")
            );
            return answer == 0;
        }
        return true;
    }

    private void start(Run run) {
        var profile = profile(run.profileId());
        results.started(run, (profile == null) ? "?" : profile.displayName());
        host.showResults();
        controller.run(run);
        updateBars(run.profileId());
    }

    /**
     * A statement to run and where it starts in the file.
     */
    value record Text(String text, int start) {
    }

    /**
     * What Execute runs in a tab: the statements in the selection, or the selected text when it holds no whole
     * statement; else the statement at the caret. Explaining takes only the first.
     */
    static List<Text> statementsToRun(EditorTab tab, Dialect dialect, Kind kind) {
        var document = tab.document();
        var offsets = LineOffsets.of(document.lines());
        var text = offsets.text();
        var editor = tab.editor();
        var found = new ArrayList<Text>();
        var script = SqlScript.of(text, dialect);
        if (editor.hasSelection()) {
            var start = offsets.offset(editor.selectionStart());
            var end = offsets.offset(editor.selectionEnd());
            for (var statement : script.within(start, end)) {
                found.add(new Text(statement.text(), statement.start()));
            }
            var selected = text.substring(start, end);
            if (found.isEmpty() && !selected.isBlank()) {
                var lead = selected.length() - selected.stripLeading().length();
                found.add(new Text(selected.strip(), start + lead));
            }
        } else {
            var statement = script.at(offsets.offset(editor.caret()));
            if (statement != null) {
                found.add(new Text(statement.text(), statement.start()));
            }
        }
        if ((kind != Kind.EXECUTE) && (found.size() > 1)) {
            return List.of(found.getFirst());
        }
        return found;
    }

    @Override
    public void cancel(SqlBar bar) {
        if (bar.profileId() != null) {
            controller.cancel(bar.profileId());
            host.showMessage("Cancelling…");
        }
    }

    /**
     * Cancels what runs on the chosen tab's connection, as Stop does; false when nothing runs there.
     */
    boolean cancelRunning(EditorTab tab) {
        var bar = bars.get(tab);
        if ((bar == null) || (bar.profileId() == null) || !controller.isRunning(bar.profileId())) {
            return false;
        }
        cancel(bar);
        return true;
    }

    @Override
    public void chose(SqlBar bar, String profileId, String schema) {
        var profiles = controller.profiles();
        var path = bar.tab().path();
        var before = profiles.binding(path);
        var binding = (profileId == null) ? null : new ConnectionProfiles.FileBinding(profileId, schema);
        if (sameBinding(before, binding)) {
            return;
        }
        if ((binding != null) && (before != null) && !profileId.equals(before.profileId())) {
            // Another connection: its own schema, not the last one's.
            binding = new ConnectionProfiles.FileBinding(profileId, "");
        }
        save(profiles.withFile(path, binding));
        updateBar(bar);
        if ((profileId != null) && !controller.isConnected(profileId)) {
            controller.connect(profileId, _ -> later(() -> updateBars(profileId)));
        }
    }

    private static boolean sameBinding(ConnectionProfiles.FileBinding one, ConnectionProfiles.FileBinding other) {
        if ((one == null) || (other == null)) {
            return one == other;
        }
        return one.profileId().equals(other.profileId()) && one.schema().equals(other.schema());
    }

    @Override
    public void listSchemas(SqlBar bar) {
        var profileId = bar.profileId();
        if (profileId == null) {
            return;
        }
        controller.schemas(profileId, answer -> later(() -> {
            if (answer instanceof Got<List<String>>(var schemas)) {
                bar.setSchemas(schemas);
            }
        }));
    }

    @Override
    public void setAutoCommit(SqlBar bar, boolean on) {
        var profileId = bar.profileId();
        if (profileId == null) {
            return;
        }
        if (!controller.isConnected(profileId)) {
            controller.connect(profileId, connected -> {
                if (connected) {
                    controller.setAutoCommit(profileId, on);
                }
            });
            return;
        }
        controller.setAutoCommit(profileId, on);
    }

    @Override
    public void commit(SqlBar bar) {
        if (bar.profileId() != null) {
            controller.commit(bar.profileId());
        }
    }

    @Override
    public void rollback(SqlBar bar) {
        if (bar.profileId() != null) {
            controller.rollback(bar.profileId());
        }
    }

    @Override
    public void history(SqlBar bar) {
        showHistory(bar.tab());
    }

    /**
     * Shows the statements run in the project and puts the one chosen in a console: the tab's, or one on the last
     * connection used.
     */
    void showHistory(EditorTab tab) {
        var statement = QueryHistoryDialog.choose(host.window(), controller.history());
        if (statement == null) {
            return;
        }
        if ((tab != null) && bars.containsKey(tab)) {
            insert(tab, statement);
        } else {
            var entries = controller.history().entries();
            var profileId = entries.isEmpty() ? null : entries.getFirst().profileId();
            if ((profileId != null) && (profile(profileId) != null)) {
                var console = openConsole(profileId, "");
                if (console != null) {
                    insert(console, statement);
                }
            } else {
                var selection = new StringSelection(statement);
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, selection);
                host.showMessage("Copied the statement: open a console to run it");
            }
        }
    }

    @Override
    public void configure(SqlBar bar) {
        editConnections(bar.profileId());
    }

    /**
     * Puts text into a tab at the end, after a blank line, with the caret at its start.
     */
    private static void insert(EditorTab tab, String statement) {
        var document = tab.document();
        var end = document.end();
        var last = document.line(end.line());
        var lead = last.isBlank() ? ((end.line() == 0) ? "" : "\n") : "\n\n";
        var text = statement.strip();
        if (!text.endsWith(";")) {
            text += ";";
        }
        tab.editor().replace(end, end, lead + text + "\n");
        var at = new Pos(end.line() + (int) lead.chars().filter(c -> c == '\n').count(), 0);
        tab.editor().moveCaretTo(at);
        tab.editor().showPosition(at, false);
        tab.editor().requestFocusInWindow();
    }

    // ---- Completion

    /**
     * Completes SQL in a console: keywords, functions, schemas, tables, and the columns of the tables the statement
     * names, read from the connection as needed. Returns false when the tab is not a console.
     */
    boolean complete(EditorTab tab, boolean explicit) {
        var bar = bars.get(tab);
        if (bar == null) {
            return false;
        }
        var profileId = bar.profileId();
        var dialect = (profileId == null) ? Dialect.GENERIC : dialect(profileId);
        SqlCompletion.Catalog catalog = (profileId == null) || !controller.isConnected(profileId)
            ? EMPTY_CATALOG
            : controller.catalog(profileId, bar.schema(), () -> later(() -> {
                if (tab.editor().isCompleting() || explicit) {
                    showCompletion(tab, false, profileId, bar);
                }
            }));
        showCompletion(tab, explicit, profileId, bar, dialect, catalog);
        return true;
    }

    private void showCompletion(EditorTab tab, boolean explicit, String profileId, SqlBar bar) {
        if ((profileId == null) || !controller.isConnected(profileId)) {
            return;
        }
        showCompletion(tab, explicit, profileId, bar, dialect(profileId), controller.catalog(profileId, bar.schema(), () -> {
            // Asked once; what came is shown now.
        }));
    }

    private void showCompletion(EditorTab tab,
                                boolean explicit,
                                String profileId,
                                SqlBar bar,
                                Dialect dialect,
                                SqlCompletion.Catalog catalog) {
        var offsets = LineOffsets.of(tab.document().lines());
        var caret = offsets.offset(tab.editor().caret());
        var completed = SqlCompletion.complete(offsets.text(), caret, dialect, catalog);
        var items = new ArrayList<CompletionPopup.Item>();
        for (var item : completed.items()) {
            items.add(new CompletionPopup.Item(completion(item), null));
        }
        var shown = tab.editor().showCompletions(offsets.pos(completed.start()), items, 0);
        if (!shown && explicit) {
            host.showMessage((profileId == null) ? "Choose a connection to complete its tables and columns" : "Nothing to complete here");
        }
    }

    private static Completion completion(SqlCompletion.Item item) {
        var kind = switch (item.kind()) {
            case SCHEMA -> Completion.Kind.PACKAGE;
            case TABLE, VIEW -> Completion.Kind.TYPE;
            case COLUMN -> Completion.Kind.FIELD;
            case ALIAS -> Completion.Kind.LOCAL;
            case FUNCTION -> Completion.Kind.METHOD;
            case KEYWORD -> Completion.Kind.KEYWORD;
        };
        return new Completion(item.name(), item.name(), item.detail(), kind, item.insert(), item.caret(), item.rank(), null);
    }

    private static final SqlCompletion.Catalog EMPTY_CATALOG = new SqlCompletion.Catalog() {
        @Override
        public List<String> schemas() {
            return List.of();
        }

        @Override
        public String defaultSchema() {
            return "";
        }

        @Override
        public List<Table> tables(String schema) {
            return List.of();
        }

        @Override
        public List<Column> columns(String schema, String table) {
            return List.of();
        }
    };

    // ---- DatabaseController.View (called on background threads)

    @Override
    public String password(ConnectionProfile profile, String problem) {
        return onEventThread(() -> PasswordPrompt.ask(host.window(), profile, problem));
    }

    @Override
    public List<Path> driver(ConnectionProfile profile, String problem) {
        return onEventThread(() -> DriverDialog.choose(host.window(), profile, problem));
    }

    private static <T> T onEventThread(Supplier<T> question) {
        if (SwingUtilities.isEventDispatchThread()) {
            return question.get();
        }
        var answer = new AtomicReference<T>();
        try {
            SwingUtilities.invokeAndWait(() -> answer.set(question.get()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(e.getCause());
        }
        return answer.get();
    }

    @Override
    public void connected(ConnectionProfile profile, String server) {
        later(() -> {
            results.note("Connected to " + profile.displayName() + ": " + server, false);
            host.showMessage("Connected to " + profile.displayName());
            panel.connectionChanged(profile.id(), true);
            updateBars(profile.id());
        });
    }

    @Override
    public void disconnected(String profileId) {
        later(() -> {
            var profile = profile(profileId);
            results.note("Disconnected from " + ((profile == null) ? "a database" : profile.displayName()), false);
            panel.connectionChanged(profileId, false);
            updateBars(profileId);
        });
    }

    @Override
    public void outcome(Run run, int index, Outcome outcome) {
        later(() -> show(run, index, outcome));
    }

    private void show(Run run, int index, Outcome outcome) {
        var profile = profile(run.profileId());
        var profileName = (profile == null) ? "?" : profile.displayName();
        var dialect = dialect(run.profileId());
        var statement = run.statements().get(index);
        if ((run.source() instanceof ResultGrid grid) && (outcome instanceof Outcome.Rows(var result))) {
            var old = grid.context();
            grid.show(
                new ResultGrid.Context(old.profileId(), old.profileName(), old.dialect(), old.statement(), run.limit(), old.title()),
                result
            );
            host.showMessage(ResultsPanel.rowsText(result));
            return;
        }
        var title = title(run, outcome, dialect);
        var context = new ResultGrid.Context(run.profileId(), profileName, dialect, statement, run.limit(), title);
        var grid = results.outcome(run, outcome, context);
        if (grid != null) {
            makeEditable(run, grid, dialect);
        }
        switch (outcome) {
            case Outcome.Failure failure -> {
                host.showMessage(firstLine(failure.message()));
                showError(run, statement, failure);
            }
            case Outcome.Count count -> {
                host.showMessage((count.count() < 0) ? "Done" : count.count() + " rows affected");
                var verb = SqlScript.verb(count.statement(), dialect);
                if (List.of("CREATE", "ALTER", "DROP", "RENAME", "TRUNCATE", "COMMENT").contains(verb)) {
                    panel.refresh(run.profileId());
                }
            }
            case Outcome.Rows(var result) -> host.showMessage(ResultsPanel.rowsText(result));
            case Outcome.Explained _ -> host.showMessage("Plan ready");
        }
    }

    /**
     * Puts the caret where the server says the statement went wrong, in the console it came from.
     */
    private void showError(Run run, Statement statement, Outcome.Failure failure) {
        if ((failure.position() < 0) || !(run.source() instanceof Path path)) {
            return;
        }
        for (var tab : bars.keySet()) {
            if (tab.path().equals(path)) {
                var offsets = LineOffsets.of(tab.document().lines());
                var at = offsets.pos(statement.start() + failure.position());
                tab.editor().moveCaretTo(at);
                tab.editor().showPosition(at, false);
                return;
            }
        }
    }

    private String title(Run run, Outcome outcome, Dialect dialect) {
        var table = openedTables.get(run.id());
        if (table != null) {
            return table.name();
        }
        if (outcome instanceof Outcome.Rows(var result)) {
            var from = SqlScript.singleTable(result.statement(), dialect);
            if (from != null) {
                return from.name();
            }
        }
        return "Result";
    }

    /**
     * Lets a result be edited when its rows are a table's (opened from the tool window, or a query of one table) and
     * the table has a primary key whose columns, like all the others, are in the result as they are in the table.
     */
    private void makeEditable(Run run, ResultGrid grid, Dialect dialect) {
        var result = grid.result();
        var table = openedTables.remove(run.id());
        if (table == null) {
            var named = SqlScript.singleTable(result.statement(), dialect);
            if (named == null) {
                return;
            }
            var schema = named.schema().isBlank() ? run.schema() : named.schema();
            if (schema.isBlank()) {
                schema = controller.currentSchema(run.profileId());
            }
            table = new Table((schema == null) ? "" : schema, named.name(), "TABLE", "");
        }
        if (table.isView()) {
            return;
        }
        var target = table;
        controller.details(run.profileId(), table, answer -> later(() -> {
            if (answer instanceof Got<TableDetails>(var details)) {
                var editable = target(target, details, result);
                if (editable != null) {
                    grid.setTarget(editable);
                }
            }
        }));
    }

    /**
     * The table a result's edits go to, or null when its rows cannot be told apart or its columns are not all the
     * table's.
     */
    static TableEdits.Target target(Table table, TableDetails details, QueryResult result) {
        var key = details.primaryKey();
        if (key.isEmpty()) {
            return null;
        }
        var tableColumns = details.columns().stream().map(column -> column.name().toLowerCase(Locale.ROOT)).toList();
        var names = new ArrayList<String>();
        for (var column : result.columns()) {
            var name = column.name().isBlank() ? column.label() : column.name();
            if (!tableColumns.contains(name.toLowerCase(Locale.ROOT)) || names.contains(name)) {
                return null;
            }
            names.add(name);
        }
        var keyIndexes = new ArrayList<Integer>();
        for (var part : key) {
            var found = -1;
            for (var i = 0; i < names.size(); i++) {
                if (names.get(i).equalsIgnoreCase(part)) {
                    found = i;
                }
            }
            if (found < 0) {
                return null;
            }
            keyIndexes.add(found);
        }
        return new TableEdits.Target(
            details.table().schema().isBlank() ? table.schema() : details.table().schema(),
            details.table().name(),
            names,
            keyIndexes
        );
    }

    @Override
    public void finished(Run run) {
        later(() -> {
            updateBars(run.profileId());
            if (controller.session(run.profileId()) == null) {
                panel.connectionChanged(run.profileId(), false);
            }
        });
    }

    @Override
    public void transactionChanged(String profileId) {
        later(() -> updateBars(profileId));
    }

    @Override
    public void message(String text) {
        later(() -> {
            host.showMessage(text);
            results.note(text, text.startsWith("Could not") || text.contains("failed"));
        });
    }

    private static void later(Runnable action) {
        SwingUtilities.invokeLater(action);
    }

    // ---- ResultGrid.Actions

    @Override
    public void rerun(ResultGrid grid, int limit) {
        var context = grid.context();
        if (grid.pendingCount() > 0) {
            var answer = questions.ask(
                "Reload Rows",
                "Reloading forgets the " + grid.pendingCount() + " changes not submitted.",
                List.of("Reload", "Cancel")
            );
            if (answer != 0) {
                return;
            }
            grid.revert();
        }
        var run = new Run(controller.nextRunId(), context.profileId(), "", List.of(context.statement()), Kind.EXECUTE, limit, grid);
        controller.run(run);
        host.showMessage("Fetching rows…");
    }

    @Override
    public void export(ResultGrid grid) {
        var context = grid.context();
        var source = new ExportDialog.Source(
            grid.columns(),
            grid.shownRows(),
            grid.selectedRows(),
            grid.allColumns(),
            grid.selectedColumns(),
            grid.result().more(),
            grid.tableName(),
            context.dialect()
        );
        var choice = ExportDialog.ask(host.window(), source);
        if (choice == null) {
            return;
        }
        if (choice.rows() == ExportDialog.Rows.ALL) {
            host.showMessage("Exporting all rows to " + choice.file().getFileName() + "…");
            controller.export(context.profileId(), context.statement(), choice.settings(), choice.file(), outcome -> later(() -> {
                switch (outcome) {
                    case Outcome.Count count -> {
                        var text = "Exported " + count.count() + " rows to " + choice.file();
                        host.showMessage(text);
                        results.note(text, false);
                    }
                    case Outcome.Failure failure -> {
                        host.showMessage("Export failed: " + firstLine(failure.message()));
                        results.note("Export failed: " + failure.message(), true);
                    }
                    default -> {
                        // An export gives a count or a failure.
                    }
                }
            }));
            return;
        }
        var rows = (choice.rows() == ExportDialog.Rows.SELECTED) ? grid.selectedRows() : grid.shownRows();
        var columns = choice.selectedColumns() ? grid.selectedColumns() : grid.allColumns();
        if (choice.file() == null) {
            var text = ResultExport.text(choice.settings(), grid.columns(), columns, rows);
            var selection = new StringSelection(text);
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, selection);
            host.showMessage("Copied " + rows.size() + " rows");
            return;
        }
        try {
            write(choice.file(), choice.settings(), grid.columns(), columns, rows);
            host.showMessage("Exported " + rows.size() + " rows to " + choice.file());
        } catch (IOException | RuntimeException e) {
            questions.ask("Export Rows", "Could not write " + choice.file() + ": " + e.getMessage(), List.of("OK"));
        }
    }

    /**
     * Writes rows into a file in its encoding, with a byte order mark when the settings ask for one.
     */
    static void write(Path file,
                      ResultExport.Settings settings,
                      List<QueryResult.ResultColumn> columns,
                      List<Integer> columnIndexes,
                      List<List<Object>> rows) throws IOException {
        var charset = Charset.forName(settings.csv().charset());
        try (var out = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(file), charset))) {
            if ((settings.format() == ResultExport.Format.CSV) && settings.csv().byteOrderMark()) {
                out.write('﻿');
            }
            ResultExport.write(out, settings, columns, columnIndexes, rows);
        }
    }

    @Override
    public void submit(ResultGrid grid, List<TableEdits.Change> changes) {
        var context = grid.context();
        var profile = profile(context.profileId());
        if ((profile != null) && profile.production()) {
            var answer = questions.ask(
                "Production Database",
                profile.displayName() + " is a production database. Make " + changes.size() + " changes to it?",
                List.of("Submit", "Cancel")
            );
            if (answer != 0) {
                grid.submitted(false);
                return;
            }
        }
        controller.apply(context.profileId(), changes, outcome -> later(() -> {
            if (outcome instanceof Outcome.Failure failure) {
                grid.submitted(false);
                host.showMessage("The changes were not made: " + firstLine(failure.message()));
                results.note("The changes were not made: " + failure.message(), true);
                return;
            }
            grid.submitted(true);
            var session = controller.session(context.profileId());
            var committed = (session == null) || session.isAutoCommit();
            var noun = (changes.size() == 1) ? " change" : " changes";
            var text = "Saved " + changes.size() + noun + (committed ? "" : " (not committed yet)");
            host.showMessage(text);
            results.note(text, false);
        }));
    }

    @Override
    public void showMessage(String text) {
        host.showMessage(text);
    }

    // ---- DatabasePanel.Actions

    @Override
    public void addConnection(DatabaseKind kind) {
        var result = ConnectionDialog.create(host.window(), controller, controller.profiles(), kind);
        if (result != null) {
            save(result.profiles());
            host.showDatabasePanel();
        }
    }

    @Override
    public void editConnections(String profileId) {
        var result = ConnectionDialog.edit(host.window(), controller, controller.profiles(), profileId);
        if (result == null) {
            return;
        }
        var before = controller.profiles();
        save(result.profiles());
        // A connection whose settings changed connects again with them when next used.
        for (var profile : before.profiles()) {
            var after = result.profiles().byId(profile.id());
            if (controller.isConnected(profile.id()) && ((after == null) || !after.equals(profile))) {
                controller.disconnect(profile.id());
            }
        }
    }

    private void save(ConnectionProfiles profiles) {
        try {
            controller.saveProfiles(profiles);
        } catch (IOException e) {
            questions.ask("Database Connections", "The connections could not be saved: " + e.getMessage(), List.of("OK"));
        }
        panel.setProfiles(controller.profiles().profiles());
        updateBars();
    }

    @Override
    public void connect(String profileId) {
        controller.connect(profileId, _ -> later(() -> updateBars(profileId)));
    }

    @Override
    public void disconnect(String profileId) {
        var session = controller.session(profileId);
        if ((session != null) && session.hasPendingChanges()) {
            var answer = questions.ask(
                "Disconnect",
                profile(profileId).displayName() + " has changes not committed.",
                List.of("Commit", "Roll Back", "Cancel")
            );
            if ((answer < 0) || (answer == 2)) {
                return;
            }
            if (!finish(profileId, answer == 0)) {
                return;
            }
        }
        controller.disconnect(profileId);
    }

    /**
     * Commits or rolls back a connection's transaction at once, as before disconnecting; false when it failed (said).
     */
    private boolean finish(String profileId, boolean commit) {
        var session = controller.session(profileId);
        try {
            if (commit) {
                session.commit();
            } else {
                session.rollback();
            }
            return true;
        } catch (Exception e) {
            questions.ask("Transaction", (commit ? "Commit" : "Rollback") + " failed: " + firstLine(e.getMessage()), List.of("OK"));
            return false;
        }
    }

    @Override
    public void newConsole(String profileId, String schema) {
        openConsole(profileId, schema);
    }

    /**
     * Opens the console of a connection, {@code .decaf4j/consoles/<name>.sql}, making it the first time; it runs in
     * {@code schema} when one is given.
     */
    EditorTab openConsole(String profileId, String schema) {
        var project = controller.project();
        var profile = profile(profileId);
        if ((project == null) || (profile == null)) {
            return null;
        }
        var file = consoleFile(project, profile);
        try {
            Files.createDirectories(file.getParent());
            if (!Files.exists(file)) {
                Files.writeString(file, "");
            }
        } catch (IOException e) {
            host.showMessage("Could not make the console: " + e.getMessage());
            return null;
        }
        var profiles = controller.profiles();
        var binding = profiles.binding(file);
        if ((binding == null) || !binding.profileId().equals(profileId) || (!schema.isBlank() && !schema.equals(binding.schema()))) {
            var kept = ((binding != null) && binding.profileId().equals(profileId) && schema.isBlank()) ? binding.schema() : schema;
            save(profiles.withFile(file, new ConnectionProfiles.FileBinding(profileId, kept)));
        }
        var tab = host.openFile(file);
        if (tab != null) {
            var bar = bars.get(tab);
            if (bar != null) {
                updateBar(bar);
            }
            if (!controller.isConnected(profileId)) {
                connect(profileId);
            }
        }
        return tab;
    }

    static Path consoleFile(Path project, ConnectionProfile profile) {
        var name = profile.displayName().replaceAll("[^A-Za-z0-9_.-]+", "_").replaceAll("^[._]+", "");
        if (name.isBlank()) {
            name = "console";
        }
        return project.resolve(".decaf4j").resolve(CONSOLES).resolve(name + ".sql");
    }

    @Override
    public void openData(String profileId, Table table) {
        var dialect = dialect(profileId);
        var sql = "SELECT * FROM " + qualified(table, dialect);
        var statement = Statement.plain(sql, 0, dialect);
        var run = new Run(
            controller.nextRunId(),
            profileId,
            "",
            List.of(statement),
            Kind.EXECUTE,
            SqlBar.DEFAULT_LIMIT,
            "data:" + profileId + ":" + table.schema() + "." + table.name()
        );
        openedTables.put(run.id(), table);
        start(run);
    }

    private static String qualified(Table table, Dialect dialect) {
        return table.schema().isBlank() ? dialect.name(table.name()) : dialect.name(table.schema()) + "." + dialect.name(table.name());
    }

    @Override
    public void showDdl(String profileId, Table table) {
        controller.ddl(profileId, table, answer -> later(() -> {
            switch (answer) {
                case Got<String>(var ddl) -> ValueViewer.show(host.window(), "DDL of " + table.name(), ddl);
                case Failed<String>(var message) -> host.showMessage("Could not read the DDL: " + message);
            }
        }));
    }

    @Override
    public void generate(String profileId, Table table, String verb) {
        controller.details(profileId, table, answer -> later(() -> {
            switch (answer) {
                case Got<TableDetails>(var details) -> {
                    var console = openConsole(profileId, "");
                    if (console != null) {
                        insert(console, statement(details, table, verb, dialect(profileId)));
                    }
                }
                case Failed<TableDetails>(var message) -> host.showMessage("Could not read " + table.name() + ": " + message);
            }
        }));
    }

    /**
     * A statement for a table, its values left as named parameters, which Execute asks for.
     */
    static String statement(TableDetails details, Table table, String verb, Dialect dialect) {
        var name = qualified(table, dialect);
        var columns = details.columns().stream().map(column -> column.name()).toList();
        var key = details.primaryKey().isEmpty() ? columns : details.primaryKey();
        var where = String.join(" AND ", key.stream().map(column -> dialect.name(column) + " = :" + parameter(column)).toList());
        return switch (verb) {
            case "INSERT" -> "INSERT INTO " + name + " (" + String.join(", ", columns.stream().map(dialect::name).toList()) + ")\nVALUES ("
                + String.join(", ", columns.stream().map(column -> ":" + parameter(column)).toList()) + ")";
            case "UPDATE" -> {
                var set = columns.stream()
                    .filter(column -> !key.contains(column))
                    .map(column -> dialect.name(column) + " = :" + parameter(column))
                    .toList();
                var assignments = set.isEmpty() ? List.of("-- no columns outside the key") : set;
                yield "UPDATE " + name + "\nSET " + String.join(",\n    ", assignments) + "\nWHERE " + where;
            }
            case "DELETE" -> "DELETE FROM " + name + "\nWHERE " + where;
            default -> "SELECT " + String.join(", ", columns.stream().map(dialect::name).toList()) + "\nFROM " + name;
        };
    }

    private static String parameter(String column) {
        var name = column.replaceAll("[^A-Za-z0-9_]", "_");
        return (name.isEmpty() || Character.isDigit(name.charAt(0))) ? "p_" + name : name;
    }

    // ---- Closing

    /**
     * Asks what to do with transactions not committed and result edits not submitted before the window closes; false
     * when the user would rather not close.
     */
    boolean canClose() {
        if (results.hasPendingEdits()) {
            var answer = questions.ask(
                "Close",
                "Some results have edits not submitted to the database.",
                List.of("Discard Them", "Cancel")
            );
            if (answer != 0) {
                return false;
            }
        }
        var pending = controller.pendingChanges();
        if (pending.isEmpty()) {
            return true;
        }
        var names = String.join(", ", pending.stream().map(ConnectionProfile::displayName).toList());
        var answer = questions.ask(
            "Close",
            names + ((pending.size() == 1) ? " has" : " have") + " changes not committed.",
            List.of("Commit", "Roll Back", "Cancel")
        );
        if ((answer < 0) || (answer == 2)) {
            return false;
        }
        for (var profile : pending) {
            if (!finish(profile.id(), answer == 0)) {
                return false;
            }
        }
        return true;
    }

    void close() {
        controller.closeAll();
    }

    private int askInDialog(String title, String message, List<String> options) {
        var chosen = JOptionPane.showOptionDialog(
            host.window(),
            message,
            title,
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            options.toArray(),
            options.getFirst()
        );
        return chosen;
    }

    private static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        var line = text.strip();
        var end = line.indexOf('\n');
        return (end < 0) ? line : line.substring(0, end);
    }
}
