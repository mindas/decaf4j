package decaf4j.controllers;

import decaf4j.database.ConnectionProfile;
import decaf4j.database.ConnectionProfiles;
import decaf4j.database.DatabaseObjects;
import decaf4j.database.DatabaseObjects.Column;
import decaf4j.database.DatabaseObjects.Routine;
import decaf4j.database.DatabaseObjects.Table;
import decaf4j.database.DatabaseObjects.TableDetails;
import decaf4j.database.DatabaseSession;
import decaf4j.database.Dialect;
import decaf4j.database.Drivers;
import decaf4j.database.Outcome;
import decaf4j.database.PasswordStorage;
import decaf4j.database.Passwords;
import decaf4j.database.QueryHistory;
import decaf4j.database.ResultExport;
import decaf4j.database.SqlCompletion;
import decaf4j.database.SqlParameters;
import decaf4j.database.SqlScript;
import decaf4j.database.TableEdits;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Driver;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * A window's databases: the project's connection profiles and query history, the connections open to them, and the
 * work done on them in the background: connecting (asking the window for a password or a driver when it needs one),
 * running statements one after another, explaining them, reading what a database holds (kept for completion), making
 * edits to a table's rows, exporting all of a query's rows, and the connection's transaction. Each connected profile
 * has two connections: one for statements, one for reading metadata, so the database panel and completion work while
 * a long query runs.
 *
 * <p>Identity class: it holds the open connections and the profiles as they change.
 */
public final class DatabaseController {

    /**
     * What the controller asks of and tells the window. The questions are asked from a background thread and wait for
     * the answer; the reports come on background threads too.
     */
    public interface View {

        /**
         * Asks for a profile's password, saying why when it was refused; null when the user gave up.
         */
        String password(ConnectionProfile profile, String problem);

        /**
         * Asks the user to choose the jars of a profile's driver, saying what is wrong; null when they gave up.
         */
        List<Path> driver(ConnectionProfile profile, String problem);

        void connected(ConnectionProfile profile, String server);

        void disconnected(String profileId);

        /**
         * One statement of a run came to something; {@code index} is its place in the run.
         */
        void outcome(Run run, int index, Outcome outcome);

        /**
         * A run ended: all its statements ran, one failed (and the rest did not run), or connecting failed.
         */
        void finished(Run run);

        /**
         * The transaction of a profile's connection changed: committed, rolled back, auto-commit turned on or off, or a
         * statement left changes pending.
         */
        void transactionChanged(String profileId);

        /**
         * Something to say in the status bar, as a connection failing.
         */
        void message(String text);
    }

    public enum Kind {
        EXECUTE,
        EXPLAIN,
        EXPLAIN_ANALYZE
    }

    /**
     * A statement to run, where it starts in the editor's text (to put the caret at an error), its parameters, and the
     * values given for them.
     */
    public value record Statement(String text, int start, SqlParameters parameters, List<SqlParameters.Value> values) {

        public Statement {
            values = List.copyOf(values);
        }

        public static Statement plain(String text, int start, Dialect dialect) {
            return new Statement(text, start, SqlParameters.of(text, dialect), List.of());
        }
    }

    /**
     * Statements to run on a profile one after another, in a schema (blank for the connection's own), reading up to
     * {@code limit} rows of each result; {@code source} names what asked (a console's file), so its results go there.
     */
    public value record Run(long id, String profileId, String schema, List<Statement> statements, Kind kind, int limit, Object source) {

        public Run {
            statements = List.copyOf(statements);
            schema = (schema == null) ? "" : schema;
        }
    }

    /**
     * What background reading came to: the value, or what went wrong.
     */
    public sealed interface Answer<T> {
    }

    public value record Got<T>(T value) implements Answer<T> {
    }

    public value record Failed<T>(String message) implements Answer<T> {
    }

    /**
     * A profile's open connections and the password they were opened with, kept while connected so the second
     * connection and reconnecting need not ask again.
     *
     * <p>Identity class: it is the live pair of connections, closed and replaced as the profile reconnects.
     */
    private static final class Link {

        private final DatabaseSession statements;
        private final String password;
        private volatile DatabaseSession metadata;

        Link(DatabaseSession statements, String password) {
            this.statements = statements;
            this.password = password;
        }

        void close() {
            statements.close();
            var meta = metadata;
            if (meta != null) {
                meta.close();
            }
        }
    }

    /**
     * What has been read of a profile's database, for completion.
     *
     * <p>Identity class: it fills in as reading ends.
     */
    private static final class Cache {
        private volatile List<String> schemas;
        private final Map<String, List<Table>> tables = new ConcurrentHashMap<>();
        private final Map<String, List<Column>> columns = new ConcurrentHashMap<>();
        private final Set<String> loading = ConcurrentHashMap.newKeySet();
    }

    /**
     * How many times a password is asked for again after the server refused it.
     */
    private static final int PASSWORD_TRIES = 3;

    private final View view;
    private final Activities activities = new Activities();
    private final Map<String, Link> links = new ConcurrentHashMap<>();
    private final Map<String, Object> connecting = new ConcurrentHashMap<>();
    private final Map<String, Cache> caches = new ConcurrentHashMap<>();
    private final AtomicLong runIds = new AtomicLong();
    private volatile Path project;
    private volatile ConnectionProfiles profiles = ConnectionProfiles.EMPTY;
    private volatile QueryHistory history = QueryHistory.EMPTY;

    public DatabaseController(View view) {
        this.view = view;
    }

    public Activities activities() {
        return activities;
    }

    /**
     * Reads a project's profiles and history, closing the connections of the project before.
     */
    public void open(Path newProject) {
        closeAll();
        project = newProject;
        profiles = (newProject == null) ? ConnectionProfiles.EMPTY : ConnectionProfiles.load(newProject);
        history = (newProject == null) ? QueryHistory.EMPTY : QueryHistory.load(newProject);
    }

    public Path project() {
        return project;
    }

    public ConnectionProfiles profiles() {
        return profiles;
    }

    /**
     * Keeps a project's profiles (as changed in the dialog), closing the connections of profiles that were changed or
     * removed so the next connection takes the change.
     */
    public void saveProfiles(ConnectionProfiles changed) throws IOException {
        var before = profiles;
        profiles = changed;
        for (var old : before.profiles()) {
            var now = changed.byId(old.id());
            if ((now == null) || !connectionSettingsEqual(old, now)) {
                disconnect(old.id());
            }
            if (now == null) {
                Passwords.forget(old.id());
            }
        }
        if (project != null) {
            changed.save(project);
        }
    }

    private static boolean connectionSettingsEqual(ConnectionProfile a, ConnectionProfile b) {
        return a.withName("").equals(b.withName(""));
    }

    public QueryHistory history() {
        return history;
    }

    /**
     * Remembers the values given for named parameters, to offer them next time.
     */
    public void rememberParameters(Map<String, SqlParameters.Value> values) {
        history = history.withParameters(values);
        saveHistory();
    }

    private void saveHistory() {
        var root = project;
        if (root == null) {
            return;
        }
        try {
            history.save(root);
        } catch (IOException e) {
            view.message("The query history could not be kept: " + e.getMessage());
        }
    }

    public boolean isConnected(String profileId) {
        return links.containsKey(profileId);
    }

    /**
     * The connection statements run on, or null when not connected.
     */
    public DatabaseSession session(String profileId) {
        var link = links.get(profileId);
        return (link == null) ? null : link.statements;
    }

    /**
     * Connects to a profile in the background, if not connected; {@code done} is told whether it is connected.
     */
    public void connect(String profileId, Consumer<Boolean> done) {
        Thread.ofVirtual().name("connect").start(() -> done.accept(link(profileId) != null));
    }

    /**
     * What testing a profile came to: whether it connected, and what the server said it is or why it did not connect.
     */
    public value record Tested(boolean connected, String message) {
    }

    /**
     * Tries a profile, saved or not, with a password, in the background, as the connection dialog's Test Connection
     * does: loads its driver (asking for one when none is chosen), connects, reads what the server is, and disconnects.
     */
    public void test(ConnectionProfile profile, String password, Consumer<Tested> done) {
        Thread.ofVirtual().name("test-connection").start(() -> {
            try (var _ = activities.start("Testing the connection to " + profile.displayName())) {
                done.accept(tested(profile, password));
            }
        });
    }

    private Tested tested(ConnectionProfile profile, String password) {
        Driver driver;
        try {
            driver = Drivers.load(profile);
        } catch (Drivers.DriverException e) {
            if (!e.missing()) {
                return new Tested(false, e.getMessage());
            }
            var jars = view.driver(profile, e.getMessage());
            if ((jars == null) || jars.isEmpty()) {
                return new Tested(false, "No driver was chosen");
            }
            try {
                Drivers.choose(profile, jars);
                driver = Drivers.load(profile);
            } catch (IOException | Drivers.DriverException again) {
                return new Tested(false, again.getMessage());
            }
        }
        var started = System.nanoTime();
        try (var session = DatabaseSession.open(profile, driver, (password == null) ? "" : password)) {
            var millis = (System.nanoTime() - started) / 1_000_000;
            return new Tested(true, "Connected to " + session.server() + " in " + millis + " ms");
        } catch (SQLException e) {
            return new Tested(false, hint(e));
        } catch (RuntimeException | LinkageError e) {
            return new Tested(false, e.toString());
        }
    }

    /**
     * The profile's link, connecting first when there is none, or connecting again when its connection was lost, and
     * then stopping what the lost one may still be running on the server; null when it cannot be had (the failure is
     * said). Runs on a background thread.
     */
    private Link link(String profileId) {
        var profile = profiles.byId(profileId);
        if (profile == null) {
            view.message("That connection profile is gone");
            return null;
        }
        var guard = connecting.computeIfAbsent(profileId, _ -> new Object());
        synchronized (guard) {
            var link = links.get(profileId);
            if (link != null) {
                if (link.statements.isValid()) {
                    return link;
                }
                var lost = link.statements.hasPendingChanges();
                links.remove(profileId);
                link.close();
                view.disconnected(profileId);
                var detail = lost ? ": its uncommitted changes are gone" : "";
                view.message("The connection to " + profile.displayName() + " was lost" + detail + "; connecting again");
                var again = open(profile, link.password);
                if (again != null) {
                    again.statements.stopStatementOf(link.statements.connectionId());
                    return again;
                }
            }
            return open(profile, null);
        }
    }

    private Link open(ConnectionProfile profile, String knownPassword) {
        try (var _ = activities.start("Connecting to " + profile.displayName())) {
            var password = knownPassword;
            var problem = (String) null;
            for (var attempt = 0; attempt <= PASSWORD_TRIES; attempt++) {
                Driver driver;
                try {
                    driver = Drivers.load(profile);
                } catch (Drivers.DriverException e) {
                    if (!e.missing()) {
                        view.message(e.getMessage());
                        return null;
                    }
                    var jars = view.driver(profile, e.getMessage());
                    if ((jars == null) || jars.isEmpty()) {
                        return null;
                    }
                    try {
                        Drivers.choose(profile, jars);
                    } catch (IOException written) {
                        view.message("The driver chosen could not be kept: " + written.getMessage());
                    }
                    attempt--;
                    continue;
                }
                if (password == null) {
                    password = Passwords.find(profile);
                }
                if (password == null) {
                    password = view.password(profile, problem);
                    if (password == null) {
                        return null;
                    }
                }
                try {
                    var session = DatabaseSession.open(profile, driver, password);
                    try {
                        Passwords.keep(profile, password);
                    } catch (IOException e) {
                        view.message("The password could not be saved: " + e.getMessage());
                    }
                    var link = new Link(session, password);
                    links.put(profile.id(), link);
                    caches.remove(profile.id());
                    view.connected(profile, session.server());
                    if (session.limitProblem() != null) {
                        view.message(
                            session.limitProblem() + ". On " + profile.displayName() +
                                ", a statement decaf4j stops waiting for may go on running on the server."
                        );
                    }
                    return link;
                } catch (SQLException e) {
                    if (refusedPassword(e) && (profile.passwordStorage() != PasswordStorage.NONE)) {
                        try {
                            Passwords.forget(profile.id());
                        } catch (IOException _) {
                            // Asked again either way.
                        }
                        problem = "The server refused the password: " + firstLine(e.getMessage());
                        password = null;
                        continue;
                    }
                    view.message("Could not connect to " + profile.displayName() + ": " + hint(e));
                    return null;
                } catch (RuntimeException | LinkageError e) {
                    view.message("Could not connect to " + profile.displayName() + ": " + e);
                    return null;
                }
            }
            view.message("Could not connect to " + profile.displayName() + ": the password was refused");
            return null;
        }
    }

    /**
     * Whether the server refused the user or password: SQLSTATE 28000 or 28P01, or MySQL's access denied (1045).
     */
    private static boolean refusedPassword(SQLException e) {
        var state = (e.getSQLState() == null) ? "" : e.getSQLState();
        return state.startsWith("28") || (e.getErrorCode() == 1045);
    }

    /**
     * The server's message, with what to do about the one MySQL 8 users meet most.
     */
    private static String hint(SQLException e) {
        var message = firstLine(e.getMessage());
        if (message.contains("Public Key Retrieval is not allowed")) {
            return message + " (turn SSL on, or add the driver property allowPublicKeyRetrieval=true)";
        }
        return message;
    }

    private static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        var line = text.strip();
        var end = line.indexOf('\n');
        return (end < 0) ? line : line.substring(0, end).strip();
    }

    public void disconnect(String profileId) {
        var link = links.remove(profileId);
        caches.remove(profileId);
        if (link != null) {
            Thread.ofVirtual().name("disconnect").start(link::close);
            view.disconnected(profileId);
        }
    }

    /**
     * Closes every connection, as when the window closes; changes not committed are rolled back by the servers.
     */
    public void closeAll() {
        for (var profileId : List.copyOf(links.keySet())) {
            disconnect(profileId);
        }
    }

    /**
     * The profiles connected with changes not committed, as the window asks about before closing.
     */
    public List<ConnectionProfile> pendingChanges() {
        var pending = new ArrayList<ConnectionProfile>();
        links.forEach((id, link) -> {
            if (link.statements.hasPendingChanges() && (profiles.byId(id) != null)) {
                pending.add(profiles.byId(id));
            }
        });
        return pending;
    }

    /**
     * A new run's id.
     */
    public long nextRunId() {
        return runIds.incrementAndGet();
    }

    /**
     * Runs statements in the background, one after another, stopping at the first that fails. A read-only profile does
     * not run one that changes data. Each statement run is put in the history.
     */
    public void run(Run run) {
        Thread.ofVirtual().name("sql").start(() -> {
            var profile = profiles.byId(run.profileId());
            try (var _ = activities.start("Running SQL on " + ((profile == null) ? "a database" : profile.displayName()))) {
                var link = link(run.profileId());
                if (link == null) {
                    return;
                }
                var session = link.statements;
                if (!run.schema().isBlank() && !run.schema().equals(session.currentSchema())) {
                    try {
                        session.useSchema(run.schema());
                    } catch (SQLException e) {
                        view.message("Could not go to " + run.schema() + ": " + firstLine(e.getMessage()));
                    }
                }
                for (var i = 0; i < run.statements().size(); i++) {
                    var statement = run.statements().get(i);
                    var outcomes = outcomes(session, run, statement);
                    var failed = false;
                    for (var outcome : outcomes) {
                        record(session, outcome);
                        view.outcome(run, i, outcome);
                        failed |= outcome instanceof Outcome.Failure;
                    }
                    if (!session.isAutoCommit()) {
                        view.transactionChanged(run.profileId());
                    }
                    if (failed) {
                        break;
                    }
                }
            } finally {
                view.finished(run);
            }
        });
    }

    private List<Outcome> outcomes(DatabaseSession session, Run run, Statement statement) {
        var profile = session.profile();
        if ((run.kind() != Kind.EXPLAIN) && profile.readOnly() && SqlScript.changesData(statement.text(), session.dialect())) {
            var refused = new Outcome.Failure(
                statement.text(),
                profile.displayName() + " is read-only: this statement would change it",
                null,
                0,
                -1,
                Duration.ZERO
            );
            return List.of(refused);
        }
        return switch (run.kind()) {
            case EXECUTE -> session.run(statement.text(), statement.parameters(), statement.values(), run.limit());
            case EXPLAIN -> List.of(session.explain(statement.text(), statement.parameters(), statement.values(), false));
            case EXPLAIN_ANALYZE -> List.of(session.explain(statement.text(), statement.parameters(), statement.values(), true));
        };
    }

    private void record(DatabaseSession session, Outcome outcome) {
        var profile = session.profile();
        var summary = switch (outcome) {
            case Outcome.Rows rows -> new Summary(rows.result().executed().plus(rows.result().fetched()), false,
                rows.result().rowCount() + (rows.result().more() ? "+" : "") + " rows");
            case Outcome.Count count -> new Summary(count.elapsed(), false, (count.count() < 0) ? "done" : count.count() + " rows changed");
            case Outcome.Explained explained -> new Summary(explained.elapsed(), false, "plan");
            case Outcome.Failure failure -> new Summary(failure.elapsed(), true, firstLine(failure.message()));
        };
        history = history.with(new QueryHistory.Entry(
            Instant.now(),
            profile.id(),
            profile.displayName(),
            outcome.statement(),
            summary.elapsed().toMillis(),
            summary.failed(),
            summary.text()
        ));
        saveHistory();
    }

    private value record Summary(Duration elapsed, boolean failed, String text) {
    }

    /**
     * Cancels the statement running on a profile's connection, if one is.
     */
    public void cancel(String profileId) {
        var link = links.get(profileId);
        if (link != null) {
            Thread.ofVirtual().name("cancel").start(link.statements::cancel);
        }
    }

    public boolean isRunning(String profileId) {
        var link = links.get(profileId);
        return (link != null) && link.statements.isRunning();
    }

    /**
     * Turns a profile's auto-commit on or off, in the background; turning it on commits what is pending.
     */
    public void setAutoCommit(String profileId, boolean on) {
        var label = on ? "auto-commit on" : "auto-commit off";
        transaction(profileId, "Turning " + label, "Turned " + label, session -> session.setAutoCommit(on));
    }

    public void commit(String profileId) {
        transaction(profileId, "Committing", "Committed", DatabaseSession::commit);
    }

    public void rollback(String profileId) {
        transaction(profileId, "Rolling back", "Rolled back", DatabaseSession::rollback);
    }

    @FunctionalInterface
    private interface TransactionStep {
        void run(DatabaseSession session) throws SQLException;
    }

    private void transaction(String profileId, String label, String done, TransactionStep step) {
        var link = links.get(profileId);
        if (link == null) {
            view.message("Not connected");
            return;
        }
        Thread.ofVirtual().name("transaction").start(() -> {
            try (var _ = activities.start(label)) {
                step.run(link.statements);
                view.message(done + " · " + link.statements.profile().displayName());
            } catch (SQLException e) {
                view.message(label + " failed: " + firstLine(e.getMessage()));
            } finally {
                view.transactionChanged(profileId);
            }
        });
    }

    /**
     * Makes edits to a table's rows in the background, all or none.
     */
    public void apply(String profileId, List<TableEdits.Change> changes, Consumer<Outcome> done) {
        Thread.ofVirtual().name("edits").start(() -> {
            try (var _ = activities.start("Saving changes to the table")) {
                var link = link(profileId);
                if (link == null) {
                    done.accept(new Outcome.Failure("", "Not connected", null, 0, -1, Duration.ZERO));
                    return;
                }
                var outcome = link.statements.apply(changes);
                record(link.statements, outcome);
                done.accept(outcome);
                view.transactionChanged(profileId);
            }
        });
    }

    /**
     * Runs a statement again for all its rows and writes them into a file as they come, in the background.
     */
    public void export(String profileId, Statement statement, ResultExport.Settings settings, Path file, Consumer<Outcome> done) {
        Thread.ofVirtual().name("export").start(() -> {
            try (var _ = activities.start("Exporting rows to " + file.getFileName())) {
                var link = link(profileId);
                if (link == null) {
                    done.accept(new Outcome.Failure(statement.text(), "Not connected", null, 0, -1, Duration.ZERO));
                    return;
                }
                var temporary = file.resolveSibling(file.getFileName() + ".part");
                Outcome outcome;
                var encoding = Charset.forName(settings.csv().charset());
                try (var out = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(temporary), encoding))) {
                    if ((settings.format() == ResultExport.Format.CSV) && settings.csv().byteOrderMark()) {
                        out.write('﻿');
                    }
                    outcome = link.statements.export(statement.text(), statement.parameters(), statement.values(), settings, out);
                } catch (IOException | RuntimeException e) {
                    outcome = new Outcome.Failure(
                        statement.text(),
                        "Could not write " + file + ": " + e.getMessage(),
                        null,
                        0,
                        -1,
                        Duration.ZERO
                    );
                }
                try {
                    if (outcome instanceof Outcome.Failure) {
                        Files.deleteIfExists(temporary);
                    } else {
                        Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException e) {
                    outcome = new Outcome.Failure(
                        statement.text(),
                        "Could not write " + file + ": " + e.getMessage(),
                        null,
                        0,
                        -1,
                        Duration.ZERO
                    );
                }
                done.accept(outcome);
            }
        });
    }

    // Reading what a database holds

    @FunctionalInterface
    private interface Read<T> {
        T read(DatabaseSession session) throws SQLException;
    }

    /**
     * Reads something of a profile's database on its metadata connection, in the background, connecting first when
     * needed.
     */
    private <T> void read(String profileId, String label, Read<T> read, Consumer<Answer<T>> done) {
        Thread.ofVirtual().name("metadata").start(() -> {
            try (var _ = activities.start(label)) {
                var session = metadataSession(profileId);
                if (session == null) {
                    done.accept(new Failed<>("Not connected"));
                    return;
                }
                done.accept(new Got<>(read.read(session)));
            } catch (SQLException | RuntimeException e) {
                done.accept(new Failed<>(firstLine(e.getMessage())));
            }
        });
    }

    private DatabaseSession metadataSession(String profileId) throws SQLException {
        var link = link(profileId);
        if (link == null) {
            return null;
        }
        var guard = connecting.computeIfAbsent(profileId, _ -> new Object());
        synchronized (guard) {
            var meta = link.metadata;
            if ((meta == null) || !meta.isValid()) {
                if (meta != null) {
                    meta.close();
                }
                var profile = link.statements.profile();
                try {
                    meta = DatabaseSession.open(profile, Drivers.load(profile), link.password);
                } catch (Drivers.DriverException e) {
                    throw new SQLException(e.getMessage(), e);
                }
                link.metadata = meta;
            }
            return meta;
        }
    }

    public void schemas(String profileId, Consumer<Answer<List<String>>> done) {
        read(profileId, "Reading the database's schemas", DatabaseObjects::schemas, answer -> {
            if (answer instanceof Got<List<String>>(var schemas)) {
                cache(profileId).schemas = schemas;
            }
            done.accept(answer);
        });
    }

    public void tables(String profileId, String schema, Consumer<Answer<List<Table>>> done) {
        read(profileId, "Reading the tables of " + schema, session -> DatabaseObjects.tables(session, schema), answer -> {
            if (answer instanceof Got<List<Table>>(var tables)) {
                cache(profileId).tables.put(schema, tables);
            }
            done.accept(answer);
        });
    }

    public void routines(String profileId, String schema, Consumer<Answer<List<Routine>>> done) {
        read(profileId, "Reading the routines of " + schema, session -> DatabaseObjects.routines(session, schema), done);
    }

    public void details(String profileId, Table table, Consumer<Answer<TableDetails>> done) {
        read(profileId, "Reading " + table.name(), session -> DatabaseObjects.details(session, table), answer -> {
            if (answer instanceof Got<TableDetails>(var details)) {
                cache(profileId).columns.put(table.schema() + "\0" + table.name(), details.columns());
            }
            done.accept(answer);
        });
    }

    public void ddl(String profileId, Table table, Consumer<Answer<String>> done) {
        read(profileId, "Reading the DDL of " + table.name(), session -> DatabaseObjects.ddl(session, table), done);
    }

    /**
     * The schema names without one go to on a profile's connection, as the console's schema list starts at.
     */
    public String currentSchema(String profileId) {
        var link = links.get(profileId);
        return (link == null) ? "" : link.statements.currentSchema();
    }

    /**
     * Forgets what was read of a profile's database, so completion and the panel read it again.
     */
    public void forgetCatalog(String profileId) {
        caches.remove(profileId);
    }

    private Cache cache(String profileId) {
        return caches.computeIfAbsent(profileId, _ -> new Cache());
    }

    /**
     * What completion knows of a connected profile's database, in a schema (blank for the connection's own): what has
     * been read, empty for the rest, which is read in the background, {@code loaded} being told when some arrives so
     * completion can be asked again. A profile not connected knows nothing and is not connected for it.
     */
    public SqlCompletion.Catalog catalog(String profileId, String schema, Runnable loaded) {
        var cache = cache(profileId);
        var connected = isConnected(profileId);
        return new SqlCompletion.Catalog() {
            @Override
            public List<String> schemas() {
                var schemas = cache.schemas;
                if ((schemas == null) && connected && cache.loading.add("\0schemas")) {
                    DatabaseController.this.schemas(profileId, answer -> {
                        cache.loading.remove("\0schemas");
                        loaded.run();
                    });
                }
                return (schemas == null) ? List.of() : schemas;
            }

            @Override
            public String defaultSchema() {
                return schema.isBlank() ? currentSchema(profileId) : schema;
            }

            @Override
            public List<Table> tables(String name) {
                if ((name == null) || name.isBlank()) {
                    return List.of();
                }
                var tables = cache.tables.get(name);
                if ((tables == null) && connected && cache.loading.add("\0tables\0" + name)) {
                    DatabaseController.this.tables(profileId, name, _ -> {
                        cache.loading.remove("\0tables\0" + name);
                        loaded.run();
                    });
                }
                return (tables == null) ? List.of() : tables;
            }

            @Override
            public List<Column> columns(String schemaName, String table) {
                var key = schemaName + "\0" + table;
                var columns = cache.columns.get(key);
                if ((columns == null) && connected && cache.loading.add("\0columns\0" + key)) {
                    var known = tables(schemaName).stream().filter(each -> each.name().equalsIgnoreCase(table)).findFirst();
                    if (known.isEmpty()) {
                        cache.loading.remove("\0columns\0" + key);
                        return List.of();
                    }
                    details(profileId, known.get(), _ -> {
                        cache.loading.remove("\0columns\0" + key);
                        loaded.run();
                    });
                }
                return (columns == null) ? List.of() : columns;
            }
        };
    }
}
