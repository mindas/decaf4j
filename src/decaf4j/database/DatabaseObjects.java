package decaf4j.database;

import com.google.common.collect.MultimapBuilder;
import com.google.common.collect.Multimaps;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * What a database holds, read through JDBC's {@link DatabaseMetaData} for the database panel and completion: its
 * schemas (MySQL's databases), each schema's tables, views and routines, and each table's columns, keys, foreign keys
 * and indexes; and a table's or view's DDL, as the server writes it where it can (MySQL's {@code SHOW CREATE}, a
 * PostgreSQL view's definition) and otherwise put together from what the metadata says.
 */
public final class DatabaseObjects {

    /**
     * A table, view or other relation of a schema: {@code type} as the driver names it ("TABLE", "VIEW",
     * "MATERIALIZED VIEW", "PARTITIONED TABLE"…), and its comment.
     */
    public value record Table(String schema, String name, String type, String comment) {

        public boolean isView() {
            return type.toUpperCase(Locale.ROOT).contains("VIEW");
        }
    }

    /**
     * A column: its type as the server writes it, with its size, whether it may be null, its default, and whether it is
     * part of the primary key (its place there, from 1; 0 when it is not).
     */
    public value record Column(String name,
                               String type,
                               int jdbcType,
                               int size,
                               int scale,
                               boolean nullable,
                               String defaultValue,
                               boolean autoIncrement,
                               int keySequence,
                               String comment) {

        /**
         * The type with its size, as a column list shows it: {@code varchar(100)}, {@code numeric(10,2)}.
         */
        public String typeText() {
            var lower = type.toLowerCase(Locale.ROOT);
            var sized = lower.contains("char") || lower.contains("binary") || lower.equals("bit") || lower.equals("varbit");
            var scaled = lower.equals("numeric") || lower.equals("decimal");
            if (scaled && (size > 0) && (size < 1000)) {
                return type + "(" + size + "," + scale + ")";
            }
            if (sized && (size > 0) && (size < 65536)) {
                return type + "(" + size + ")";
            }
            return type;
        }
    }

    public value record Index(String name, boolean unique, List<String> columns) {

        public Index {
            columns = List.copyOf(columns);
        }
    }

    public value record ForeignKey(String name, List<String> columns, String targetSchema, String targetTable, List<String> targetColumns) {

        public ForeignKey {
            columns = List.copyOf(columns);
            targetColumns = List.copyOf(targetColumns);
        }
    }

    public value record Routine(String schema, String name, boolean function, String comment) {
    }

    /**
     * Everything about one table, as its node in the panel shows it.
     */
    public value record TableDetails(Table table, List<Column> columns, List<Index> indexes, List<ForeignKey> foreignKeys) {

        public TableDetails {
            columns = List.copyOf(columns);
            indexes = List.copyOf(indexes);
            foreignKeys = List.copyOf(foreignKeys);
        }

        /**
         * The primary key's columns, in key order; empty when there is none.
         */
        public List<String> primaryKey() {
            return columns.stream()
                .filter(column -> column.keySequence() > 0)
                .sorted(Comparator.comparingInt(Column::keySequence))
                .map(Column::name)
                .toList();
        }
    }

    /**
     * PostgreSQL's schemas and relations are read from its catalog rather than through the driver, whose metadata
     * queries an old driver writes for catalogs the server has since changed.
     */
    private static final String POSTGRESQL_SCHEMAS = "SELECT nspname FROM pg_catalog.pg_namespace";

    private static final String POSTGRESQL_TABLES = """
        SELECT c.relname,
               CASE c.relkind WHEN 'r' THEN 'TABLE' WHEN 'v' THEN 'VIEW' WHEN 'm' THEN 'MATERIALIZED VIEW'
                              WHEN 'p' THEN 'PARTITIONED TABLE' WHEN 'f' THEN 'FOREIGN TABLE' END,
               pg_catalog.obj_description(c.oid, 'pg_class')
        FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ? AND c.relkind IN ('r', 'v', 'm', 'p', 'f')
        ORDER BY lower(c.relname)
        """;

    private static final String POSTGRESQL_ROUTINES = """
        SELECT p.proname, pg_catalog.obj_description(p.oid, 'pg_proc')
        FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = ?
        ORDER BY lower(p.proname)
        """;

    private static final String POSTGRESQL_INDEXES = "SELECT indexname, indexdef FROM pg_catalog.pg_indexes WHERE schemaname = ? AND tablename = ? ORDER BY indexname";

    private static final String POSTGRESQL_FOREIGN_KEYS = """
        SELECT c.conname, pg_catalog.pg_get_constraintdef(c.oid)
        FROM pg_catalog.pg_constraint c
        JOIN pg_catalog.pg_class t ON t.oid = c.conrelid
        JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
        WHERE c.contype = 'f' AND n.nspname = ? AND t.relname = ?
        ORDER BY c.conname
        """;

    private static final Pattern INDEX_COLUMNS = Pattern.compile("USING \\w+ \\((.*)\\)");
    private static final Pattern FOREIGN_KEY = Pattern.compile("FOREIGN KEY \\((.*?)\\) REFERENCES ([^(]+)\\((.*?)\\)");

    private static final Set<String> HIDDEN_TYPES = Set.of(
        "INDEX",
        "SEQUENCE",
        "TYPE",
        "TOAST TABLE",
        "TEMPORARY INDEX",
        "TEMPORARY SEQUENCE"
    );

    private DatabaseObjects() {
    }

    /**
     * The schemas (MySQL's databases), in name order.
     */
    public static List<String> schemas(DatabaseSession session) throws SQLException {
        return session.locked(() -> readSchemas(session));
    }

    private static List<String> readSchemas(DatabaseSession session) throws SQLException {
        var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        if (session.dialect() == Dialect.POSTGRESQL) {
            try (var run = session.connection().createStatement(); var rows = run.executeQuery(POSTGRESQL_SCHEMAS)) {
                while (rows.next()) {
                    add(names, rows.getString(1));
                }
            }
            return List.copyOf(names);
        }
        var meta = session.connection().getMetaData();
        if (session.dialect().schemasAreCatalogs()) {
            try (var rows = meta.getCatalogs()) {
                while (rows.next()) {
                    add(names, rows.getString("TABLE_CAT"));
                }
            }
        } else {
            try (var rows = meta.getSchemas()) {
                while (rows.next()) {
                    add(names, rows.getString("TABLE_SCHEM"));
                }
            }
            if (names.isEmpty()) {
                try (var rows = meta.getCatalogs()) {
                    while (rows.next()) {
                        add(names, rows.getString("TABLE_CAT"));
                    }
                }
            }
        }
        return List.copyOf(names);
    }

    /**
     * A schema's tables, views and the like, in name order; indexes, sequences and types are left out.
     */
    public static List<Table> tables(DatabaseSession session, String schema) throws SQLException {
        return session.locked(() -> readTables(session, schema));
    }

    private static List<Table> readTables(DatabaseSession session, String schema) throws SQLException {
        var tables = new ArrayList<Table>();
        if (session.dialect() == Dialect.POSTGRESQL) {
            try (var run = session.connection().prepareStatement(POSTGRESQL_TABLES)) {
                run.setString(1, schema);
                try (var rows = run.executeQuery()) {
                    while (rows.next()) {
                        tables.add(new Table(schema, rows.getString(1), rows.getString(2), orEmpty(rows.getString(3))));
                    }
                }
            }
            return tables;
        }
        var meta = session.connection().getMetaData();
        try (var rows = catalogs(session) ? meta.getTables(schema, null, "%", null) : meta.getTables(null, schema, "%", null)) {
            while (rows.next()) {
                var type = orEmpty(rows.getString("TABLE_TYPE"));
                var upper = type.toUpperCase(Locale.ROOT);
                if (HIDDEN_TYPES.contains(upper) || (upper.startsWith("SYSTEM ") && !session.dialect().isSystemSchema(schema))) {
                    continue;
                }
                tables.add(new Table(schema, rows.getString("TABLE_NAME"), type, orEmpty(rows.getString("REMARKS"))));
            }
        }
        tables.sort(Comparator.comparing(Table::name, String.CASE_INSENSITIVE_ORDER));
        return tables;
    }

    /**
     * A schema's functions and procedures, in name order, each name once.
     */
    public static List<Routine> routines(DatabaseSession session, String schema) throws SQLException {
        return session.locked(() -> readRoutines(session, schema));
    }

    private static List<Routine> readRoutines(DatabaseSession session, String schema) throws SQLException {
        var found = new LinkedHashMap<String, Routine>();
        if (session.dialect() == Dialect.POSTGRESQL) {
            try (var run = session.connection().prepareStatement(POSTGRESQL_ROUTINES)) {
                run.setString(1, schema);
                try (var rows = run.executeQuery()) {
                    while (rows.next()) {
                        var name = rows.getString(1);
                        found.putIfAbsent(name, new Routine(schema, name, true, orEmpty(rows.getString(2))));
                    }
                }
            }
            return List.copyOf(found.values());
        }
        var meta = session.connection().getMetaData();
        var catalogs = catalogs(session);
        try (var rows = catalogs ? meta.getFunctions(schema, null, "%") : meta.getFunctions(null, schema, "%")) {
            while (rows.next()) {
                var name = rows.getString("FUNCTION_NAME");
                found.putIfAbsent(name, new Routine(schema, name, true, orEmpty(rows.getString("REMARKS"))));
            }
        } catch (SQLException | AbstractMethodError _) {
            // A driver without functions in its metadata: procedures only.
        }
        try (var rows = catalogs ? meta.getProcedures(schema, null, "%") : meta.getProcedures(null, schema, "%")) {
            while (rows.next()) {
                var name = rows.getString("PROCEDURE_NAME");
                var function = rows.getShort("PROCEDURE_TYPE") == DatabaseMetaData.procedureReturnsResult;
                found.putIfAbsent(name, new Routine(schema, name, function, orEmpty(rows.getString("REMARKS"))));
            }
        }
        var routines = new ArrayList<>(found.values());
        routines.sort(Comparator.comparing(Routine::name, String.CASE_INSENSITIVE_ORDER));
        return routines;
    }

    /**
     * A table's columns, in their order, with its primary key marked.
     */
    public static List<Column> columns(DatabaseSession session, String schema, String table) throws SQLException {
        return session.locked(() -> readColumns(session, schema, table));
    }

    private static List<Column> readColumns(DatabaseSession session, String schema, String table) throws SQLException {
        var meta = session.connection().getMetaData();
        var catalogs = catalogs(session);
        var key = new LinkedHashMap<String, Integer>();
        try (var rows = catalogs ? meta.getPrimaryKeys(schema, null, table) : meta.getPrimaryKeys(null, schema, table)) {
            while (rows.next()) {
                key.put(rows.getString("COLUMN_NAME"), rows.getInt("KEY_SEQ"));
            }
        } catch (SQLException _) {
            // A view has no key, and some drivers refuse to say.
        }
        var columns = new ArrayList<Column>();
        try (var rows = catalogs ? meta.getColumns(schema, null, table, "%") : meta.getColumns(null, schema, table, "%")) {
            while (rows.next()) {
                var name = rows.getString("COLUMN_NAME");
                columns.add(new Column(
                    name,
                    orEmpty(rows.getString("TYPE_NAME")),
                    rows.getInt("DATA_TYPE"),
                    rows.getInt("COLUMN_SIZE"),
                    rows.getInt("DECIMAL_DIGITS"),
                    rows.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls,
                    rows.getString("COLUMN_DEF"),
                    "YES".equalsIgnoreCase(optional(rows, "IS_AUTOINCREMENT")),
                    key.getOrDefault(name, 0),
                    orEmpty(rows.getString("REMARKS"))
                ));
            }
        }
        return columns;
    }

    /**
     * Everything about a table: its columns, indexes and foreign keys.
     */
    public static TableDetails details(DatabaseSession session, Table table) throws SQLException {
        return session.locked(() -> readDetails(session, table));
    }

    private static TableDetails readDetails(DatabaseSession session, Table table) throws SQLException {
        return new TableDetails(
            table,
            readColumns(session, table.schema(), table.name()),
            indexes(session, table),
            foreignKeys(session, table)
        );
    }

    private static List<Index> indexes(DatabaseSession session, Table table) throws SQLException {
        if (table.isView()) {
            return List.of();
        }
        if (session.dialect() == Dialect.POSTGRESQL) {
            var indexes = new ArrayList<Index>();
            for (var definition : postgresIndexes(session, table)) {
                var matcher = INDEX_COLUMNS.matcher(definition.definition());
                var columns = matcher.find() ? List.of(matcher.group(1).split(",\\s*")) : List.<String>of();
                indexes.add(new Index(definition.name(), definition.definition().startsWith("CREATE UNIQUE"), columns));
            }
            return indexes;
        }
        var meta = session.connection().getMetaData();
        var catalogs = catalogs(session);
        var columns = MultimapBuilder.linkedHashKeys().arrayListValues().<String, String>build();
        var unique = new LinkedHashMap<String, Boolean>();
        try (var rows = catalogs
            ? meta.getIndexInfo(table.schema(), null, table.name(), false, true)
            : meta.getIndexInfo(null, table.schema(), table.name(), false, true)) {
            while (rows.next()) {
                var name = rows.getString("INDEX_NAME");
                var column = rows.getString("COLUMN_NAME");
                if ((name == null) || (rows.getShort("TYPE") == DatabaseMetaData.tableIndexStatistic)) {
                    continue;
                }
                columns.put(name, (column == null) ? "(expression)" : column);
                unique.put(name, !rows.getBoolean("NON_UNIQUE"));
            }
        } catch (SQLException _) {
            return List.of();
        }
        var indexes = new ArrayList<Index>();
        for (var name : columns.keySet()) {
            indexes.add(new Index(name, unique.get(name), columns.get(name)));
        }
        return indexes;
    }

    private static List<ForeignKey> foreignKeys(DatabaseSession session, Table table) throws SQLException {
        if (table.isView()) {
            return List.of();
        }
        if (session.dialect() == Dialect.POSTGRESQL) {
            var keys = new ArrayList<ForeignKey>();
            try (var run = session.connection().prepareStatement(POSTGRESQL_FOREIGN_KEYS)) {
                run.setString(1, table.schema());
                run.setString(2, table.name());
                try (var rows = run.executeQuery()) {
                    while (rows.next()) {
                        var matcher = FOREIGN_KEY.matcher(rows.getString(2));
                        if (matcher.find()) {
                            var target = matcher.group(2).replace("\"", "");
                            var dot = target.lastIndexOf('.');
                            keys.add(new ForeignKey(
                                rows.getString(1),
                                names(matcher.group(1)),
                                (dot < 0) ? table.schema() : target.substring(0, dot),
                                (dot < 0) ? target : target.substring(dot + 1),
                                names(matcher.group(3))
                            ));
                        }
                    }
                }
            }
            return keys;
        }
        var meta = session.connection().getMetaData();
        var catalogs = catalogs(session);
        value record Part(String name, String column, String targetSchema, String targetTable, String targetColumn) {
        }
        var parts = MultimapBuilder.linkedHashKeys().arrayListValues().<String, Part>build();
        var catalog = catalogs ? table.schema() : null;
        var schema = catalogs ? null : table.schema();
        try (var rows = meta.getImportedKeys(catalog, schema, table.name())) {
            while (rows.next()) {
                var name = orEmpty(rows.getString("FK_NAME"));
                var targetSchema = catalogs ? rows.getString("PKTABLE_CAT") : rows.getString("PKTABLE_SCHEM");
                var part = new Part(
                    name,
                    rows.getString("FKCOLUMN_NAME"),
                    orEmpty(targetSchema),
                    rows.getString("PKTABLE_NAME"),
                    rows.getString("PKCOLUMN_NAME")
                );
                parts.put(name + "\0" + part.targetTable(), part);
            }
        } catch (SQLException _) {
            return List.of();
        }
        var keys = new ArrayList<ForeignKey>();
        for (var group : Multimaps.asMap(parts).values()) {
            var first = group.getFirst();
            keys.add(new ForeignKey(
                first.name(),
                group.stream().map(Part::column).toList(),
                first.targetSchema(),
                first.targetTable(),
                group.stream().map(Part::targetColumn).toList()
            ));
        }
        return keys;
    }

    /**
     * A table's or view's DDL: the server's own where it gives one, else put together from the metadata, saying so.
     */
    public static String ddl(DatabaseSession session, Table table) throws SQLException {
        return session.locked(() -> readDdl(session, table));
    }

    private static String readDdl(DatabaseSession session, Table table) throws SQLException {
        var dialect = session.dialect();
        var qualified = dialect.name(table.schema()) + "." + dialect.name(table.name());
        if (dialect.isMySqlFamily()) {
            var result = session.query((table.isView() ? "SHOW CREATE VIEW " : "SHOW CREATE TABLE ") + qualified, 1);
            if (!result.rows().isEmpty() && (result.rows().getFirst().size() > 1)) {
                return result.rows().getFirst().get(1) + ";\n";
            }
        }
        if ((dialect == Dialect.POSTGRESQL) && table.isView()) {
            var literal = "'" + qualified.replace("'", "''") + "'";
            var result = session.query("SELECT pg_get_viewdef(" + literal + "::regclass, true)", 1);
            if (!result.rows().isEmpty()) {
                var kind = table.type().toUpperCase(Locale.ROOT).contains("MATERIALIZED") ? "MATERIALIZED VIEW" : "VIEW";
                return "CREATE " + kind + " " + qualified + " AS\n" + result.rows().getFirst().getFirst() + "\n";
            }
        }
        return built(session, table, qualified);
    }

    private static String built(DatabaseSession session, Table table, String qualified) throws SQLException {
        var dialect = session.dialect();
        var details = readDetails(session, table);
        var text = new StringBuilder("-- Put together by decaf4j from the server's metadata\n");
        text.append("CREATE TABLE ").append(qualified).append(" (\n");
        var lines = new ArrayList<String>();
        for (var column : details.columns()) {
            var line = new StringBuilder("    ").append(dialect.name(column.name())).append(' ').append(column.typeText());
            if (!column.nullable()) {
                line.append(" NOT NULL");
            }
            if ((column.defaultValue() != null) && !column.defaultValue().isBlank()) {
                line.append(" DEFAULT ").append(column.defaultValue());
            }
            lines.add(line.toString());
        }
        var key = details.primaryKey();
        if (!key.isEmpty()) {
            lines.add("    PRIMARY KEY (" + String.join(", ", key.stream().map(dialect::name).toList()) + ")");
        }
        for (var foreign : details.foreignKeys()) {
            var prefix = foreign.targetSchema().isBlank() ? "" : dialect.name(foreign.targetSchema()) + ".";
            var target = prefix + dialect.name(foreign.targetTable());
            lines.add("    CONSTRAINT " + dialect.name(foreign.name()) + " FOREIGN KEY (" +
                String.join(", ", foreign.columns().stream().map(dialect::name).toList()) + ") REFERENCES " + target + " (" +
                String.join(", ", foreign.targetColumns().stream().map(dialect::name).toList()) + ")");
        }
        text.append(String.join(",\n", lines)).append("\n);\n");
        if (dialect == Dialect.POSTGRESQL) {
            for (var definition : postgresIndexes(session, table)) {
                var constraint = definition.name().equals(table.name() + "_pkey");
                if (!constraint) {
                    text.append(definition.definition()).append(";\n");
                }
            }
        }
        for (var index : (dialect == Dialect.POSTGRESQL) ? List.<Index>of() : details.indexes()) {
            if (index.columns().equals(key) && index.unique()) {
                continue;
            }
            text.append(index.unique() ? "CREATE UNIQUE INDEX " : "CREATE INDEX ").append(dialect.name(index.name()))
                .append(" ON ").append(qualified).append(" (")
                .append(String.join(", ", index.columns().stream().map(dialect::name).toList())).append(");\n");
        }
        if (!table.comment().isBlank()) {
            text.append("COMMENT ON TABLE ").append(qualified).append(" IS '").append(table.comment().replace("'", "''")).append("';\n");
        }
        return text.toString();
    }

    private value record IndexDefinition(String name, String definition) {
    }

    private static List<IndexDefinition> postgresIndexes(DatabaseSession session, Table table) throws SQLException {
        var found = new ArrayList<IndexDefinition>();
        try (var run = session.connection().prepareStatement(POSTGRESQL_INDEXES)) {
            run.setString(1, table.schema());
            run.setString(2, table.name());
            try (var rows = run.executeQuery()) {
                while (rows.next()) {
                    found.add(new IndexDefinition(rows.getString(1), rows.getString(2)));
                }
            }
        }
        return found;
    }

    private static List<String> names(String list) {
        return List.of(list.split(",\\s*")).stream().map(name -> name.strip().replace("\"", "")).toList();
    }

    private static void add(Set<String> names, String name) {
        if (name != null) {
            names.add(name);
        }
    }

    private static boolean catalogs(DatabaseSession session) {
        return session.dialect().schemasAreCatalogs();
    }

    private static String optional(ResultSet rows, String column) {
        try {
            return rows.getString(column);
        } catch (SQLException _) {
            return "";
        }
    }

    private static String orEmpty(String text) {
        return (text == null) ? "" : text;
    }
}
