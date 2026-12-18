package decaf4j.database;

import decaf4j.database.Outcome.Count;
import decaf4j.database.Outcome.Explained;
import decaf4j.database.Outcome.Failure;
import decaf4j.database.Outcome.Rows;
import java.io.IOException;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLTimeoutException;
import java.sql.SQLWarning;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * An open connection to a database, for one profile, running one statement at a time: others wait their turn. It runs
 * statements (with their parameters bound), explains them, and keeps the connection's transaction: in auto-commit each
 * statement is committed as it runs; otherwise changes wait for {@link #commit} or {@link #rollback}, and
 * {@link #hasPendingChanges} says some may. A statement running can be cancelled from another thread. The profile's
 * time limit is set on the server as the connection opens, so a statement nobody waits for any more ends there even
 * when decaf4j has gone; decaf4j also stops waiting for it a little later, for a server that has no such limit.
 *
 * <p>Identity class: it is a live connection, whose transaction and running statement change.
 */
public final class DatabaseSession implements AutoCloseable {

    private static final Pattern POSTGRESQL_POSITION = Pattern.compile("Position: (\\d+)");
    private static final Pattern MYSQL_NAMED = Pattern.compile("^(?:\\(conn=\\d+\\) )?(?:Unknown column|Table) '([^']+)'");
    private static final Pattern MYSQL_NEAR = Pattern.compile("near '(.*)' at line (\\d+)", Pattern.DOTALL);

    /**
     * How much longer than the server's time limit decaf4j waits for a statement before cancelling it itself, so the
     * server's own message, which says which limit it was, is the one shown.
     */
    private static final int CLIENT_GRACE_SECONDS = 15;

    private static final int MYSQL_TIME_LIMIT = 3024;
    private static final int MARIADB_TIME_LIMIT = 1969;
    private static final String POSTGRESQL_CANCELLED = "57014";

    private final ConnectionProfile profile;
    private final Connection connection;
    private final Dialect dialect;
    private final String server;
    private final String driver;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile Statement running;
    private volatile boolean cancelled;
    private volatile boolean pending;
    private long connectionId = -1;
    private boolean serverLimited;
    private String limitProblem;

    private DatabaseSession(ConnectionProfile profile, Connection connection, Dialect dialect, String server, String driver) {
        this.profile = profile;
        this.connection = connection;
        this.dialect = dialect;
        this.server = server;
        this.driver = driver;
    }

    /**
     * Connects with a profile's driver and password (null or empty for none), read-only when the profile is, sets the
     * profile's time limit on the server, runs the profile's start-up SQL (which may change that limit) and goes to its
     * schema.
     */
    public static DatabaseSession open(ConnectionProfile profile, Driver driver, String password) throws SQLException {
        var properties = new Properties();
        profile.driverProperties().forEach(properties::setProperty);
        if ((password != null) && !password.isEmpty()) {
            properties.setProperty("password", password);
        }
        var url = profile.jdbcUrl();
        var connection = driver.connect(url, properties);
        if (connection == null) {
            throw new SQLException("The driver does not take the URL " + url);
        }
        try {
            var meta = connection.getMetaData();
            var product = meta.getDatabaseProductName();
            var version = meta.getDatabaseProductVersion();
            var dialect = Dialect.of(product, version);
            var session = new DatabaseSession(
                profile,
                connection,
                dialect,
                product + " " + version,
                meta.getDriverName() + " " + meta.getDriverVersion()
            );
            if (profile.readOnly()) {
                connection.setReadOnly(true);
            }
            session.limitStatements();
            session.connectionId = session.readConnectionId();
            for (var statement : SqlScript.of(profile.initSql(), dialect).statements()) {
                try (var run = connection.createStatement()) {
                    run.execute(statement.text());
                } catch (SQLException e) {
                    throw new SQLException(
                        "The profile's start-up SQL failed at “" + statement.text() + "”: " + e.getMessage(),
                        e.getSQLState(),
                        e
                    );
                }
            }
            if (!profile.schema().isBlank()) {
                session.useSchema(profile.schema());
            }
            return session;
        } catch (SQLException | RuntimeException e) {
            connection.close();
            throw e;
        }
    }

    public ConnectionProfile profile() {
        return profile;
    }

    public Dialect dialect() {
        return dialect;
    }

    /**
     * The server's product and version, as its driver gives them.
     */
    public String server() {
        return server;
    }

    public String driver() {
        return driver;
    }

    /**
     * The server's id for this connection, as its process list shows it, or -1 when it could not be read.
     */
    public long connectionId() {
        return connectionId;
    }

    /**
     * Why the server would not take the profile's time limit, or null when it took it or none was asked for.
     */
    public String limitProblem() {
        return limitProblem;
    }

    Connection connection() {
        return connection;
    }

    /**
     * Work on the connection that throws what the server says.
     */
    @FunctionalInterface
    interface Work<T> {
        T run() throws SQLException;
    }

    /**
     * Does work on the connection in its turn, between statements, as reading metadata must.
     */
    <T> T locked(Work<T> work) throws SQLException {
        lock.lock();
        try {
            return work.run();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Runs one statement, binding the values given for its parameters, and reads up to {@code limit} rows of each result
     * it gives (a statement can give several, as a MySQL procedure does), within the profile's time limit. A failure is
     * an outcome, not an exception; so is a cancelled statement.
     */
    public List<Outcome> run(String statement, SqlParameters parameters, List<SqlParameters.Value> values, int limit) {
        lock.lock();
        var shown = parameters.isEmpty() ? statement : parameters.shown(values, dialect);
        var outcomes = new ArrayList<Outcome>();
        var started = System.nanoTime();
        try {
            cancelled = false;
            var prepared = !parameters.isEmpty();
            try (var run = prepared ? connection.prepareStatement(parameters.sql()) : connection.createStatement()) {
                running = run;
                if (limit > 0) {
                    run.setMaxRows(limit + 1);
                }
                limitClient(run);
                boolean results;
                if (run instanceof PreparedStatement ready) {
                    parameters.bind(ready, values, dialect);
                    results = ready.execute();
                } else {
                    results = run.execute(statement);
                }
                var executed = Duration.ofNanos(System.nanoTime() - started);
                while (true) {
                    if (results) {
                        try (var rows = run.getResultSet()) {
                            outcomes.add(new Rows(QueryResult.read(shown, rows, limit, executed, warnings(run))));
                        }
                    } else {
                        var count = updateCount(run);
                        if (count < 0) {
                            break;
                        }
                        outcomes.add(new Count(shown, count, executed, warnings(run)));
                    }
                    results = run.getMoreResults();
                }
                if (outcomes.isEmpty()) {
                    outcomes.add(new Count(shown, -1, executed, warnings(run)));
                }
            }
            if (!connection.getAutoCommit()) {
                pending = true;
            }
        } catch (SQLException | IllegalArgumentException e) {
            if (!isAutoCommit()) {
                pending = true;
            }
            outcomes.add(failure(shown, statement, e, Duration.ofNanos(System.nanoTime() - started), 0));
        } finally {
            running = null;
            lock.unlock();
        }
        return outcomes;
    }

    /**
     * Has the server explain a statement's plan; {@code analyze} runs the statement to time it, and then undoes what it
     * changed: in its own transaction, or back to a savepoint in the open one, rolled back.
     */
    public Outcome explain(String statement, SqlParameters parameters, List<SqlParameters.Value> values, boolean analyze) {
        var query = dialect.explain(statement, analyze);
        if (query == null) {
            return new Failure(statement, "decaf4j cannot ask this kind of server for a plan", null, 0, -1, Duration.ZERO);
        }
        var prefix = query.length() - statement.length();
        lock.lock();
        var started = System.nanoTime();
        var shown = parameters.isEmpty() ? statement : parameters.shown(values, dialect);
        Savepoint savepoint = null;
        var wasAutoCommit = true;
        try {
            cancelled = false;
            var undo = analyze && SqlScript.changesData(statement, dialect);
            if (undo) {
                wasAutoCommit = connection.getAutoCommit();
                if (wasAutoCommit) {
                    connection.setAutoCommit(false);
                } else {
                    savepoint = connection.setSavepoint();
                }
            }
            try {
                var text = new StringBuilder();
                var explainParameters = parameters.isEmpty() ? null : SqlParameters.of(query, dialect);
                var run = (explainParameters == null) ? connection.createStatement() : connection.prepareStatement(explainParameters.sql());
                try (run) {
                    running = run;
                    limitClient(run);
                    boolean results;
                    if (run instanceof PreparedStatement ready) {
                        explainParameters.bind(ready, values, dialect);
                        results = ready.execute();
                    } else {
                        results = run.execute(query);
                    }
                    if (results) {
                        try (var rows = run.getResultSet()) {
                            while (rows.next()) {
                                text.append(rows.getString(1)).append('\n');
                            }
                        }
                    }
                }
                var plan = QueryPlans.parse(shown, dialect, analyze, text.toString());
                return new Explained(shown, plan, Duration.ofNanos(System.nanoTime() - started));
            } finally {
                if (undo) {
                    if (savepoint != null) {
                        connection.rollback(savepoint);
                    } else {
                        connection.rollback();
                        connection.setAutoCommit(wasAutoCommit);
                    }
                }
            }
        } catch (SQLException | IllegalArgumentException e) {
            return failure(shown, statement, e, Duration.ofNanos(System.nanoTime() - started), prefix);
        } finally {
            running = null;
            lock.unlock();
        }
    }

    /**
     * Runs a query again for all its rows and writes them as they come, in an export's format: the first result it
     * gives, never all in memory. Gives the count of rows written, or the failure; an error writing is a failure too.
     */
    public Outcome export(String statement,
                          SqlParameters parameters,
                          List<SqlParameters.Value> values,
                          ResultExport.Settings settings,
                          Appendable out) {
        lock.lock();
        var started = System.nanoTime();
        var shown = parameters.isEmpty() ? statement : parameters.shown(values, dialect);
        try {
            cancelled = false;
            try (var run = parameters.isEmpty() ? connection.createStatement() : connection.prepareStatement(parameters.sql())) {
                running = run;
                limitClient(run);
                try {
                    // MySQL's Connector/J streams rows one at a time only when asked this way, instead of reading them
                    // all first; other drivers fetch in batches of the size given.
                    run.setFetchSize(((dialect == Dialect.MYSQL) && !(run instanceof PreparedStatement)) ? Integer.MIN_VALUE : 1000);
                } catch (SQLException _) {
                    // A driver that refuses the hint reads the rows its own way.
                }
                boolean results;
                if (run instanceof PreparedStatement ready) {
                    parameters.bind(ready, values, dialect);
                    results = ready.execute();
                } else {
                    results = run.execute(statement);
                }
                while (!results && (updateCount(run) >= 0)) {
                    results = run.getMoreResults();
                }
                if (!results) {
                    return new Failure(
                        shown,
                        "The statement gave no rows to export",
                        null,
                        0,
                        -1,
                        Duration.ofNanos(System.nanoTime() - started)
                    );
                }
                try (var rows = run.getResultSet()) {
                    var columns = QueryResult.columns(rows);
                    var sink = ResultExport.open(out, settings, columns);
                    while (rows.next()) {
                        sink.row(QueryResult.row(rows, columns));
                    }
                    sink.finish();
                    return new Count(shown, sink.rows(), Duration.ofNanos(System.nanoTime() - started), List.of());
                }
            }
        } catch (SQLException | IOException | IllegalArgumentException e) {
            return failure(shown, statement, e, Duration.ofNanos(System.nanoTime() - started), 0);
        } finally {
            running = null;
            lock.unlock();
        }
    }

    /**
     * Makes edits to a table's rows, all or none: in a transaction of their own with auto-commit on, else in the open
     * transaction, back to a savepoint if one fails. Each statement must change exactly one row (an insert, or the row
     * found by its key); one that changes none, as when the row was changed or deleted since it was read, or more
     * than one, undoes them all. Gives the rows changed, or the failure.
     */
    public Outcome apply(List<TableEdits.Change> changes) {
        lock.lock();
        var started = System.nanoTime();
        var shown = String.join(";\n", changes.stream().map(TableEdits.Change::shown).toList());
        Savepoint savepoint = null;
        var wasAutoCommit = true;
        try {
            wasAutoCommit = connection.getAutoCommit();
            if (wasAutoCommit) {
                connection.setAutoCommit(false);
            } else {
                savepoint = connection.setSavepoint();
            }
            try {
                var total = 0L;
                for (var change : changes) {
                    try (var run = connection.prepareStatement(change.sql())) {
                        for (var i = 0; i < change.values().size(); i++) {
                            bindEdited(run, i + 1, change.values().get(i));
                        }
                        long count = run.executeUpdate();
                        if (count != 1) {
                            var why = (count == 0)
                                ? "No row was changed by “" + change.shown() + "”: it was changed or deleted since it was read"
                                : "“" + change.shown() + "” changed " + count + " rows: the key does not find one row";
                            throw new SQLException(why);
                        }
                        total += count;
                    }
                }
                if (wasAutoCommit) {
                    connection.commit();
                } else {
                    pending = true;
                }
                return new Count(shown, total, Duration.ofNanos(System.nanoTime() - started), List.of());
            } catch (SQLException e) {
                if (savepoint != null) {
                    connection.rollback(savepoint);
                } else {
                    connection.rollback();
                }
                throw e;
            } finally {
                if (wasAutoCommit) {
                    connection.setAutoCommit(true);
                }
            }
        } catch (SQLException e) {
            return failure(shown, shown, e, Duration.ofNanos(System.nanoTime() - started), 0);
        } finally {
            lock.unlock();
        }
    }

    private void bindEdited(PreparedStatement statement, int index, Object value) throws SQLException {
        switch (value) {
            case null -> statement.setNull(index, Types.NULL);
            case byte[] bytes -> statement.setBytes(index, bytes);
            case String text when dialect == Dialect.POSTGRESQL -> statement.setObject(index, text, Types.OTHER);
            default -> statement.setObject(index, value);
        }
    }

    /**
     * Runs a query of decaf4j's own (as for a table's DDL), giving its rows, or throwing what the server said.
     */
    public QueryResult query(String sql, int limit) throws SQLException {
        lock.lock();
        try (var run = connection.createStatement()) {
            if (limit > 0) {
                run.setMaxRows(limit + 1);
            }
            var started = System.nanoTime();
            try (var rows = run.executeQuery(sql)) {
                return QueryResult.read(sql, rows, limit, Duration.ofNanos(System.nanoTime() - started), List.of());
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Cancels the statement running, if any; it ends with a failure saying it was cancelled.
     */
    public void cancel() {
        var statement = running;
        if (statement != null) {
            cancelled = true;
            try {
                statement.cancel();
            } catch (SQLException _) {
                // The statement ended meanwhile, or the driver cannot cancel: nothing more to do.
            }
        }
    }

    public boolean isRunning() {
        return running != null;
    }

    /**
     * Stops the statement another connection of the same user may still be running on the server, as the connection
     * this session replaced may be after its network went away: the server goes on with a statement until it has
     * something to send, and a count sends nothing until it ends. True when the server was asked to; an id the server
     * no longer knows is nothing to stop.
     */
    public boolean stopStatementOf(long otherConnectionId) {
        var sql = (otherConnectionId < 0) ? null : dialect.stopStatementOf(otherConnectionId);
        if (sql == null) {
            return false;
        }
        lock.lock();
        try (var run = connection.createStatement()) {
            run.execute(sql);
            return true;
        } catch (SQLException _) {
            return false;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Sets the profile's time limit on the server; when it cannot be, says why in {@link #limitProblem}.
     */
    private void limitStatements() {
        var seconds = profile.timeLimit();
        var sql = (seconds > 0) ? dialect.timeLimit(seconds) : null;
        if (sql == null) {
            if (seconds > 0) {
                limitProblem = "decaf4j cannot set a time limit on this kind of server";
            }
            return;
        }
        try (var run = connection.createStatement()) {
            run.execute(sql);
            serverLimited = true;
        } catch (SQLException e) {
            var why = (e.getMessage() == null) ? e.toString() : e.getMessage().strip();
            limitProblem = "The server would not take the time limit (" + why + ")";
        }
    }

    private long readConnectionId() {
        var query = dialect.connectionIdQuery();
        if (query == null) {
            return -1;
        }
        try (var run = connection.createStatement(); var rows = run.executeQuery(query)) {
            return rows.next() ? rows.getLong(1) : -1;
        } catch (SQLException _) {
            return -1;
        }
    }

    /**
     * Has the driver cancel a statement a little after the server should have stopped it, or at the profile's limit
     * when the server has none.
     */
    private void limitClient(Statement statement) throws SQLException {
        var seconds = profile.timeLimit();
        if (seconds > 0) {
            statement.setQueryTimeout(serverLimited ? seconds + CLIENT_GRACE_SECONDS : seconds);
        }
    }

    private boolean timedOut(Exception e) {
        if (e instanceof SQLTimeoutException) {
            return true;
        }
        if (!(e instanceof SQLException sql)) {
            return false;
        }
        if (dialect == Dialect.POSTGRESQL) {
            return POSTGRESQL_CANCELLED.equals(sql.getSQLState()) && serverLimited;
        }
        return (sql.getErrorCode() == MYSQL_TIME_LIMIT) || (sql.getErrorCode() == MARIADB_TIME_LIMIT);
    }

    public boolean isAutoCommit() {
        try {
            return connection.getAutoCommit();
        } catch (SQLException _) {
            return true;
        }
    }

    /**
     * Turns auto-commit on or off; turning it on commits what is pending, as JDBC does.
     */
    public void setAutoCommit(boolean on) throws SQLException {
        lock.lock();
        try {
            connection.setAutoCommit(on);
            if (on) {
                pending = false;
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Whether statements have run since the last commit or rollback with auto-commit off, so changes may be waiting.
     */
    public boolean hasPendingChanges() {
        return pending;
    }

    public void commit() throws SQLException {
        lock.lock();
        try {
            connection.commit();
            pending = false;
        } finally {
            lock.unlock();
        }
    }

    public void rollback() throws SQLException {
        lock.lock();
        try {
            connection.rollback();
            pending = false;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Goes to a schema (in MySQL, a database), where names without one are looked for.
     */
    public void useSchema(String schema) throws SQLException {
        lock.lock();
        try {
            if (dialect.schemasAreCatalogs()) {
                connection.setCatalog(schema);
            } else {
                try {
                    connection.setSchema(schema);
                } catch (AbstractMethodError | SQLFeatureNotSupportedException e) {
                    // A driver older than JDBC 4.1: PostgreSQL's search path does the same.
                    if (dialect != Dialect.POSTGRESQL) {
                        throw new SQLException("The driver cannot change schema", e);
                    }
                    try (var run = connection.createStatement()) {
                        run.execute("SET search_path TO " + dialect.name(schema));
                    }
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * The schema (in MySQL, the database) names without one are looked for in, or empty.
     */
    public String currentSchema() {
        try {
            var schema = dialect.schemasAreCatalogs() ? connection.getCatalog() : connection.getSchema();
            return (schema == null) ? "" : schema;
        } catch (AbstractMethodError | SQLFeatureNotSupportedException _) {
            if (dialect == Dialect.POSTGRESQL) {
                try (var run = connection.createStatement(); var rows = run.executeQuery("SELECT current_schema()")) {
                    return (rows.next() && (rows.getString(1) != null)) ? rows.getString(1) : "";
                } catch (SQLException _) {
                    return "";
                }
            }
            return "";
        } catch (SQLException _) {
            return "";
        }
    }

    /**
     * Whether the connection still works, asking the server within a few seconds; false while a statement runs is never
     * said, as the connection is busy then, not broken.
     */
    public boolean isValid() {
        if (running != null) {
            return true;
        }
        try {
            return connection.isValid(5);
        } catch (SQLException _) {
            return false;
        }
    }

    @Override
    public void close() {
        cancel();
        try {
            connection.close();
        } catch (SQLException _) {
            // Closing a connection that is gone: it is closed.
        }
    }

    /**
     * The rows the last result changed, -1 when it was not a count; a driver older than JDBC 4.2 has only the
     * {@code int} count.
     */
    private static long updateCount(Statement statement) throws SQLException {
        try {
            return statement.getLargeUpdateCount();
        } catch (AbstractMethodError | UnsupportedOperationException | SQLFeatureNotSupportedException _) {
            return statement.getUpdateCount();
        }
    }

    private static List<String> warnings(Statement statement) {
        var warnings = new ArrayList<String>();
        try {
            for (SQLWarning warning = statement.getWarnings(); warning != null; warning = warning.getNextWarning()) {
                warnings.add(warning.getMessage());
            }
            statement.clearWarnings();
        } catch (SQLException _) {
            // No warnings to be had.
        }
        return warnings;
    }

    /**
     * A failure from what the server said, with where in the statement it is when the message says: PostgreSQL gives a
     * position ({@code prefix} is the length of what decaf4j put before the statement, as {@code EXPLAIN}), MySQL quotes
     * the text from there on.
     */
    private Failure failure(String shown, String statement, Exception e, Duration elapsed, int prefix) {
        var message = (e.getMessage() == null) ? e.toString() : e.getMessage();
        if (cancelled) {
            message = "Cancelled: " + message;
        } else if (timedOut(e)) {
            message = message.strip() + "\nStopped at the connection's time limit of " + profile.timeLimit() +
                " seconds; it is set in the connection's Options.";
        }
        var sqlState = (e instanceof SQLException sql) ? sql.getSQLState() : null;
        var code = (e instanceof SQLException sql) ? sql.getErrorCode() : 0;
        return new Failure(shown, message.strip(), sqlState, code, position(statement, message, prefix), elapsed);
    }

    private int position(String statement, String message, int prefix) {
        if (dialect == Dialect.POSTGRESQL) {
            var matcher = POSTGRESQL_POSITION.matcher(message);
            if (matcher.find()) {
                var at = Integer.parseInt(matcher.group(1)) - 1 - prefix;
                return ((at >= 0) && (at <= statement.length())) ? at : -1;
            }
        } else if (dialect.isMySqlFamily()) {
            var named = MYSQL_NAMED.matcher(message);
            if (named.find()) {
                var name = named.group(1);
                var dot = name.lastIndexOf('.');
                var bare = (dot < 0) ? name : name.substring(dot + 1);
                var at = statement.indexOf(bare);
                if ((at >= 0) && (statement.indexOf(bare, at + 1) < 0)) {
                    return at;
                }
            }
            var matcher = MYSQL_NEAR.matcher(message);
            if (matcher.find() && !matcher.group(1).isEmpty()) {
                var line = Integer.parseInt(matcher.group(2));
                var lineStart = 0;
                for (var i = 1; (i < line) && (lineStart >= 0); i++) {
                    lineStart = statement.indexOf('\n', lineStart);
                    lineStart = (lineStart < 0) ? -1 : lineStart + 1;
                }
                var near = matcher.group(1);
                var at = (lineStart < 0) ? -1 : statement.indexOf(near.substring(0, Math.min(near.length(), 40)), lineStart);
                return at;
            }
        }
        return -1;
    }
}
