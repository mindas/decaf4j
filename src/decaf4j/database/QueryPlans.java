package decaf4j.database;

import com.google.common.primitives.Doubles;
import decaf4j.database.PlanNode.Kind;
import decaf4j.database.PlanNode.Property;
import decaf4j.models.JsonData;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * Reads the plans servers explain into {@link QueryPlan}s: PostgreSQL's {@code EXPLAIN (FORMAT JSON)}, with or
 * without {@code ANALYZE}; MySQL's {@code EXPLAIN FORMAT=JSON} in both its formats (the classic one, and version 2 of
 * MySQL 8.3 on) and the tree text of its {@code EXPLAIN ANALYZE}; and MariaDB's {@code EXPLAIN FORMAT=JSON} and
 * {@code ANALYZE FORMAT=JSON}. A plan is told by its shape, not by who sent it.
 */
public final class QueryPlans {

    private static final Pattern TREE_LINE = Pattern.compile("^(\\s*)-> (.*)$");
    private static final Pattern TREE_COST = Pattern.compile("\\(cost=([\\d.e+-]+)(?:\\.\\.([\\d.e+-]+))? rows=([\\d.e+-]+)\\)");
    private static final Pattern TREE_ACTUAL = Pattern.compile(
        "\\(actual time=([\\d.e+-]+)\\.\\.([\\d.e+-]+) rows=([\\d.e+-]+) loops=([\\d.e+-]+)\\)"
    );
    private static final Pattern TREE_OBJECT = Pattern.compile("\\bon (<[^>]+>|`[^`]+`|[\\w$.]+)(?: using ([\\w$]+))?");

    /**
     * The members of a MySQL or MariaDB table that are shown as its own figures, or walked into, rather than listed as
     * properties.
     */
    private static final Set<String> MYSQL_TABLE_SHOWN = Set.of(
        "table_name", "access_type", "cost_info", "materialized_from_subquery", "materialized", "attached_subqueries",
        "rows_produced_per_join", "cost", "r_rows", "r_loops", "r_table_time_ms", "r_other_time_ms", "r_engine_stats"
    );

    private static final Set<String> MYSQL_SUBQUERIES = Set.of(
        "attached_subqueries", "optimized_away_subqueries", "select_list_subqueries", "having_subqueries",
        "order_by_subqueries", "group_by_subqueries", "update_value_subqueries", "subqueries"
    );

    private static final Set<String> POSTGRESQL_SHOWN = Set.of(
        "Node Type", "Plans", "Total Cost", "Plan Rows", "Actual Total Time", "Actual Rows", "Actual Loops", "Relation Name",
        "Alias", "Index Name", "CTE Name", "Function Name", "Join Type", "Strategy", "Partial Mode", "Operation"
    );

    private static final Set<String> V2_SHOWN = Set.of(
        "operation", "inputs", "estimated_total_cost", "estimated_rows", "actual_rows", "actual_last_row_ms", "actual_loops",
        "table_name", "alias", "query"
    );

    private QueryPlans() {
    }

    /**
     * The plan of {@code statement} from the text the server gave. Throws {@link IllegalArgumentException} when it is not
     * a plan decaf4j can read.
     */
    public static QueryPlan parse(String statement, Dialect dialect, boolean analyzed, String text) {
        var trimmed = text.strip();
        if (trimmed.startsWith("->")) {
            return new QueryPlan(statement, tree(trimmed), dialect, analyzed, trimmed, false, Double.NaN, Double.NaN);
        }
        var json = JsonData.parse(trimmed);
        if ((json instanceof JsonArray array) && !array.asList().isEmpty()) {
            json = array.asList().getFirst();
        }
        if (JsonData.member(json, "Plan") != null) {
            var root = postgres(JsonData.member(json, "Plan")).completed();
            var planning = number(json, "Planning Time");
            var execution = number(json, "Execution Time");
            return new QueryPlan(statement, root, dialect, analyzed, trimmed, true, planning, execution);
        }
        if (JsonData.member(json, "query_block") != null) {
            var root = block(JsonData.member(json, "query_block")).completed();
            var optimizing = number(JsonData.member(json, "query_optimization"), "r_total_time_ms");
            var execution = number(JsonData.member(json, "query_block"), "r_total_time_ms");
            return new QueryPlan(statement, root, dialect, analyzed, trimmed, true, optimizing, execution);
        }
        if ((JsonData.member(json, "operation") != null) || (JsonData.member(json, "inputs") != null)) {
            return new QueryPlan(statement, version2(json).completed(), dialect, analyzed, trimmed, true, Double.NaN, Double.NaN);
        }
        throw new IllegalArgumentException("The server's plan is in a form decaf4j does not know");
    }

    // PostgreSQL

    private static PlanNode postgres(JsonValue node) {
        var type = JsonData.string(node, "Node Type", "Step");
        var operation = postgresOperation(node, type);
        var children = new ArrayList<PlanNode>();
        for (var child : JsonData.list(node, "Plans")) {
            children.add(postgres(child));
        }
        var properties = properties(node, POSTGRESQL_SHOWN);
        var built = PlanNode.of(
            operation,
            postgresObject(node),
            postgresKind(node, type),
            number(node, "Total Cost"),
            Double.NaN,
            number(node, "Plan Rows"),
            properties,
            children
        );
        var loops = number(node, "Actual Loops");
        if (!Double.isNaN(loops)) {
            var time = number(node, "Actual Total Time");
            built = built.withActual(number(node, "Actual Rows"), Double.isNaN(time) ? time : time * Math.max(1, loops), loops);
        }
        return built;
    }

    private static String postgresOperation(JsonValue node, String type) {
        var join = JsonData.string(node, "Join Type", "");
        var operation = type;
        if (type.endsWith("Join") && !join.isEmpty() && !join.equals("Inner")) {
            operation = type.substring(0, type.length() - "Join".length()) + join + " Join";
        } else if (type.equals("Nested Loop") && !join.isEmpty() && !join.equals("Inner")) {
            operation = "Nested Loop " + join + " Join";
        } else if (type.equals("Aggregate")) {
            operation = switch (JsonData.string(node, "Strategy", "")) {
                case "Hashed" -> "HashAggregate";
                case "Sorted" -> "GroupAggregate";
                case "Mixed" -> "MixedAggregate";
                default -> "Aggregate";
            };
        } else if (type.equals("ModifyTable")) {
            operation = JsonData.string(node, "Operation", "Modify");
        }
        var partial = JsonData.string(node, "Partial Mode", "Simple");
        if (!partial.equals("Simple")) {
            operation = partial + " " + operation;
        }
        if (JsonData.bool(node, "Parallel Aware", false)) {
            operation = "Parallel " + operation;
        }
        return operation;
    }

    private static String postgresObject(JsonValue node) {
        var relation = JsonData.string(node, "Relation Name", "");
        var alias = JsonData.string(node, "Alias", "");
        var index = JsonData.string(node, "Index Name", "");
        var named = relation;
        if (named.isEmpty()) {
            named = JsonData.string(node, "CTE Name", JsonData.string(node, "Function Name", alias));
        } else if (!alias.isEmpty() && !alias.equals(relation)) {
            named = relation + " " + alias;
        }
        if (!index.isEmpty()) {
            named = named.isEmpty() ? index : named + " using " + index;
        }
        return named;
    }

    private static Kind postgresKind(JsonValue node, String type) {
        return switch (type) {
            case "Seq Scan", "Sample Scan" -> Kind.FULL_SCAN;
            case "Index Scan", "Index Only Scan" -> (JsonData.member(node, "Index Cond") != null) ? Kind.LOOKUP : Kind.INDEX_SCAN;
            case "Bitmap Heap Scan", "Bitmap Index Scan", "Tid Scan", "Tid Range Scan", "BitmapAnd", "BitmapOr" -> Kind.RANGE;
            case "Nested Loop", "Hash Join", "Merge Join" -> Kind.JOIN;
            case "Sort", "Incremental Sort" -> Kind.SORT;
            case "Aggregate", "WindowAgg", "Group", "Unique", "SetOp" -> Kind.AGGREGATE;
            case "Hash", "Materialize", "Memoize", "CTE Scan", "WorkTable Scan", "Named Tuplestore Scan" -> Kind.MATERIALIZE;
            case "Append", "Merge Append", "Recursive Union" -> Kind.UNION;
            case "Subquery Scan" -> Kind.SUBQUERY;
            case "Limit" -> Kind.LIMIT;
            case "ModifyTable" -> Kind.CHANGE;
            case "Result", "Values Scan" -> (JsonData.member(node, "Plans") == null) ? Kind.CONST : Kind.OTHER;
            default -> "SubPlan".equals(JsonData.string(node, "Parent Relationship", "")) ? Kind.SUBQUERY : Kind.OTHER;
        };
    }

    // MySQL and MariaDB, classic JSON

    private static PlanNode block(JsonValue block) {
        var id = JsonData.string(block, "select_id", "");
        var cost = number(JsonData.member(block, "cost_info"), "query_cost");
        if (Double.isNaN(cost)) {
            cost = number(block, "cost");
        }
        var children = operations(block);
        var properties = new ArrayList<Property>();
        var message = JsonData.string(block, "message", "");
        if (!message.isEmpty()) {
            properties.add(new Property("message", message));
        }
        var operation = id.isEmpty() ? "Query block" : "Query block #" + id;
        var node = PlanNode.of(operation, message, Kind.QUERY, cost, Double.NaN, Double.NaN, properties, children);
        var time = number(block, "r_total_time_ms");
        return Double.isNaN(time) ? node : node.withActual(Double.NaN, time, number(block, "r_loops"));
    }

    /**
     * The steps one level inside a MySQL or MariaDB block or operation: its table, its tables joined, the operations
     * wrapped round them, unions and subqueries.
     */
    private static List<PlanNode> operations(JsonValue holder) {
        var found = new ArrayList<PlanNode>();
        if (!(holder instanceof JsonObject object)) {
            return found;
        }
        for (var entry : object.asMap().entrySet()) {
            var value = entry.getValue();
            switch (entry.getKey()) {
                case "table" -> found.add(table(value));
                case "nested_loop" -> found.add(nestedLoop(JsonData.items(value)));
                case "block-nl-join" -> found.add(table(JsonData.member(value, "table")));
                case "ordering_operation" -> found.add(wrapper(
                    JsonData.bool(value, "using_filesort", false) ? "Sort (filesort)" : "Ordered by an index",
                    Kind.SORT,
                    value,
                    number(JsonData.member(value, "cost_info"), "sort_cost")
                ));
                case "grouping_operation" -> found.add(wrapper(
                    JsonData.bool(value, "using_temporary_table", false) ? "Group (temporary table)" : "Group",
                    Kind.AGGREGATE,
                    value,
                    Double.NaN
                ));
                case "duplicates_removal" -> found.add(wrapper("Distinct", Kind.AGGREGATE, value, Double.NaN));
                case "windowing" -> found.add(wrapper("Window functions", Kind.AGGREGATE, value, Double.NaN));
                case "filesort" -> found.add(wrapper("Sort (filesort)", Kind.SORT, value, Double.NaN));
                case "temporary_table" -> found.add(wrapper("Temporary table", Kind.MATERIALIZE, value, Double.NaN));
                case "read_sorted_file" -> found.addAll(operations(value));
                case "union_result" -> found.add(union(value));
                default -> {
                    if (MYSQL_SUBQUERIES.contains(entry.getKey())) {
                        found.addAll(subqueries(value));
                    }
                }
            }
        }
        return found;
    }

    private static PlanNode wrapper(String operation, Kind kind, JsonValue value, double selfCost) {
        var shown = Set.of("nested_loop", "table", "cost_info", "ordering_operation", "grouping_operation", "duplicates_removal",
            "windowing", "filesort", "temporary_table", "read_sorted_file", "union_result", "block-nl-join");
        var properties = new ArrayList<>(properties(value, shown));
        properties.removeIf(property -> MYSQL_SUBQUERIES.contains(property.name()));
        var object = JsonData.string(value, "sort_key", "");
        var node = PlanNode.of(
            operation,
            object,
            kind,
            Double.NaN,
            selfCost,
            number(value, "r_output_rows"),
            properties,
            operations(value)
        );
        var time = number(value, "r_total_time_ms");
        return Double.isNaN(time) ? node : node.withActual(number(value, "r_output_rows"), time, number(value, "r_loops"));
    }

    /**
     * Tables joined one after another, as MySQL Workbench draws them: each next table joined to the rows of those before
     * it, by a nested loop whose cost is the join's prefix cost so far.
     */
    private static PlanNode nestedLoop(List<JsonValue> items) {
        PlanNode joined = null;
        for (var item : items) {
            var tables = operations(item);
            if (tables.isEmpty()) {
                continue;
            }
            var next = tables.getFirst();
            if (joined == null) {
                joined = next;
                continue;
            }
            var table = JsonData.member(item, "table");
            if (table == null) {
                table = JsonData.member(JsonData.member(item, "block-nl-join"), "table");
            }
            var prefix = number(JsonData.member(table, "cost_info"), "prefix_cost");
            var rows = number(table, "rows_produced_per_join");
            var algorithm = (JsonData.member(item, "block-nl-join") != null) ? "Block nested loop" : "Nested loop";
            var properties = new ArrayList<Property>();
            var joinType = JsonData.string(JsonData.member(item, "block-nl-join"), "join_type", "");
            if (!joinType.isEmpty()) {
                properties.add(new Property("join_type", joinType));
            }
            joined = PlanNode.of(algorithm, "", Kind.JOIN, prefix, Double.NaN, rows, properties, List.of(joined, next));
        }
        if (joined != null) {
            return joined;
        }
        return PlanNode.of("Nested loop", "", Kind.JOIN, Double.NaN, Double.NaN, Double.NaN, List.of(), List.of());
    }

    private static PlanNode table(JsonValue table) {
        var access = JsonData.string(table, "access_type", "");
        var costs = JsonData.member(table, "cost_info");
        var own = number(costs, "read_cost") + number(costs, "eval_cost");
        if (Double.isNaN(own)) {
            own = number(table, "cost");
        }
        var rows = number(table, "rows_produced_per_join");
        if (Double.isNaN(rows)) {
            rows = number(table, "rows");
        }
        var children = new ArrayList<PlanNode>();
        var materialized = JsonData.member(table, "materialized_from_subquery");
        if (materialized == null) {
            materialized = JsonData.member(table, "materialized");
        }
        if (materialized != null) {
            var inner = JsonData.member(materialized, "query_block");
            children.add(PlanNode.of("Materialize", "", Kind.MATERIALIZE, Double.NaN, Double.NaN, Double.NaN, List.of(),
                (inner == null) ? List.of() : List.of(block(inner))));
        }
        children.addAll(subqueries(JsonData.member(table, "attached_subqueries")));
        var properties = new ArrayList<Property>();
        for (var name : List.of("read_cost", "eval_cost", "prefix_cost", "data_read_per_join")) {
            var value = JsonData.string(costs, name, "");
            if (!value.isEmpty()) {
                properties.add(new Property(name, value));
            }
        }
        properties.addAll(properties(table, MYSQL_TABLE_SHOWN));
        var operation = accessLabel(access);
        if (JsonData.bool(table, "update", false)) {
            operation = "Update: " + operation;
        } else if (JsonData.bool(table, "delete", false)) {
            operation = "Delete: " + operation;
        } else if (JsonData.bool(table, "insert", false)) {
            operation = "Insert";
        }
        var node = PlanNode.of(
            operation,
            JsonData.string(table, "table_name", ""),
            accessKind(access),
            Double.NaN,
            own,
            rows,
            properties,
            children
        );
        var loops = number(table, "r_loops");
        if (!Double.isNaN(loops)) {
            var time = number(table, "r_table_time_ms") + number(table, "r_other_time_ms");
            node = node.withActual(number(table, "r_rows"), time, loops);
        }
        return node;
    }

    private static PlanNode union(JsonValue union) {
        var children = new ArrayList<PlanNode>();
        for (var specification : JsonData.list(union, "query_specifications")) {
            children.add(block(JsonData.member(specification, "query_block")));
        }
        var properties = properties(union, Set.of("query_specifications", "table_name", "access_type"));
        return PlanNode.of(
            "Union",
            JsonData.string(union, "table_name", ""),
            Kind.UNION,
            Double.NaN,
            Double.NaN,
            Double.NaN,
            properties,
            children
        );
    }

    private static List<PlanNode> subqueries(JsonValue list) {
        var found = new ArrayList<PlanNode>();
        for (var item : JsonData.items(list)) {
            var inner = JsonData.member(item, "query_block");
            if (inner == null) {
                continue;
            }
            var label = JsonData.bool(item, "dependent", false) ? "Dependent subquery" : "Subquery";
            found.add(PlanNode.of(label, "", Kind.SUBQUERY, Double.NaN, 0, Double.NaN, List.of(), List.of(block(inner))));
        }
        return found;
    }

    /**
     * An access type as MySQL Workbench names it.
     */
    private static String accessLabel(String access) {
        return switch (access) {
            case "ALL" -> "Full table scan";
            case "index" -> "Full index scan";
            case "range" -> "Index range scan";
            case "ref" -> "Non-unique key lookup";
            case "eq_ref" -> "Unique key lookup";
            case "const", "system" -> "Single row (constant)";
            case "fulltext" -> "Fulltext index search";
            case "ref_or_null" -> "Key lookup and NULL";
            case "index_merge" -> "Index merge";
            case "unique_subquery" -> "Unique key lookup in a subquery";
            case "index_subquery" -> "Key lookup in a subquery";
            case "" -> "Table";
            default -> access;
        };
    }

    private static Kind accessKind(String access) {
        return switch (access) {
            case "ALL" -> Kind.FULL_SCAN;
            case "index" -> Kind.INDEX_SCAN;
            case "range", "index_merge", "fulltext" -> Kind.RANGE;
            case "ref", "ref_or_null", "index_subquery" -> Kind.LOOKUP;
            case "eq_ref", "unique_subquery" -> Kind.UNIQUE_LOOKUP;
            case "const", "system" -> Kind.CONST;
            default -> Kind.OTHER;
        };
    }

    // MySQL, JSON version 2

    private static PlanNode version2(JsonValue node) {
        var children = new ArrayList<PlanNode>();
        if (node instanceof JsonObject object) {
            for (var entry : object.asMap().entrySet()) {
                for (var item : JsonData.items(entry.getValue())) {
                    if ((item instanceof JsonObject) && (JsonData.member(item, "operation") != null)) {
                        children.add(version2(item));
                    }
                }
            }
        }
        var table = JsonData.string(node, "table_name", "");
        var alias = JsonData.string(node, "alias", "");
        var object = (!alias.isEmpty() && !alias.equals(table)) ? table + " " + alias : table;
        var built = PlanNode.of(
            JsonData.string(node, "operation", "Step"),
            object,
            version2Kind(node),
            number(node, "estimated_total_cost"),
            Double.NaN,
            number(node, "estimated_rows"),
            properties(node, V2_SHOWN),
            children
        );
        var loops = number(node, "actual_loops");
        if (!Double.isNaN(loops)) {
            built = built.withActual(number(node, "actual_rows"), number(node, "actual_last_row_ms") * Math.max(1, loops), loops);
        }
        return built;
    }

    private static Kind version2Kind(JsonValue node) {
        var access = JsonData.string(node, "access_type", "");
        var operation = JsonData.string(node, "operation", "");
        var table = JsonData.string(node, "table_name", "");
        return switch (access) {
            case "table" -> table.startsWith("<") ? Kind.MATERIALIZE : Kind.FULL_SCAN;
            case "index" -> switch (JsonData.string(node, "index_access_type", "")) {
                case "index_scan" -> Kind.INDEX_SCAN;
                case "index_range_scan" -> Kind.RANGE;
                default -> operation.startsWith("Single-row") ? Kind.UNIQUE_LOOKUP : Kind.LOOKUP;
            };
            case "join" -> Kind.JOIN;
            case "sort" -> Kind.SORT;
            case "aggregate", "temp_table_aggregate", "group", "window", "stream", "remove_duplicates" -> Kind.AGGREGATE;
            case "materialize", "temp_table", "materialize_information_schema" -> Kind.MATERIALIZE;
            case "union", "append" -> Kind.UNION;
            case "limit" -> Kind.LIMIT;
            case "zero_rows", "rows_fetched_before_execution", "constant", "fake_single_row" -> Kind.CONST;
            case "update_rows", "delete_rows", "insert_values" -> Kind.CHANGE;
            default -> Kind.OTHER;
        };
    }

    // MySQL's EXPLAIN ANALYZE tree text

    private static PlanNode tree(String text) {
        value record Line(int depth, String text) {
        }
        var lines = new ArrayList<Line>();
        for (var line : text.split("\\R")) {
            var matcher = TREE_LINE.matcher(line);
            if (matcher.matches()) {
                lines.add(new Line(matcher.group(1).length(), matcher.group(2)));
            } else if (!lines.isEmpty() && !line.isBlank()) {
                var last = lines.removeLast();
                lines.add(new Line(last.depth(), last.text() + " " + line.strip()));
            }
        }
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("The server's plan has no steps");
        }
        var at = new int[] {0};
        var roots = new ArrayList<PlanNode>();
        while (at[0] < lines.size()) {
            roots.add(treeNode(lines.stream().map(Line::depth).toList(), lines.stream().map(Line::text).toList(), at));
        }
        return (roots.size() == 1) ? roots.getFirst() : PlanNode.of(
            "Query",
            "",
            Kind.QUERY,
            Double.NaN,
            Double.NaN,
            Double.NaN,
            List.of(),
            roots
        );
    }

    private static PlanNode treeNode(List<Integer> depths, List<String> texts, int[] at) {
        var depth = depths.get(at[0]);
        var text = texts.get(at[0]);
        at[0]++;
        var children = new ArrayList<PlanNode>();
        while ((at[0] < depths.size()) && (depths.get(at[0]) > depth)) {
            children.add(treeNode(depths, texts, at));
        }
        var operation = text;
        var cut = text.indexOf("  (");
        if (cut >= 0) {
            operation = text.substring(0, cut);
        }
        var cost = Double.NaN;
        var rows = Double.NaN;
        var costs = TREE_COST.matcher(text);
        if (costs.find()) {
            cost = parse(costs.group(2) != null ? costs.group(2) : costs.group(1));
            rows = parse(costs.group(3));
        }
        var object = "";
        var properties = new ArrayList<Property>();
        var named = TREE_OBJECT.matcher(operation);
        if (named.find()) {
            object = named.group(1);
            if (named.group(2) != null) {
                properties.add(new Property("index", named.group(2)));
            }
        }
        var node = PlanNode.of(operation, object, treeKind(operation), cost, Double.NaN, rows, properties, children);
        var actual = TREE_ACTUAL.matcher(text);
        if (actual.find()) {
            var loops = parse(actual.group(4));
            node = node.withActual(parse(actual.group(3)), parse(actual.group(2)) * Math.max(1, loops), loops);
        }
        return node;
    }

    private static Kind treeKind(String operation) {
        var text = operation.toLowerCase(Locale.ROOT);
        if (text.startsWith("table scan on <")) {
            return Kind.MATERIALIZE;
        }
        if (text.startsWith("table scan")) {
            return Kind.FULL_SCAN;
        }
        if (text.contains("index range scan") || text.contains("index skip scan") || text.contains("index merge")) {
            return Kind.RANGE;
        }
        if (text.contains("index scan")) {
            return Kind.INDEX_SCAN;
        }
        if (text.contains("single-row index lookup") || text.contains("single-row covering index lookup")) {
            return Kind.UNIQUE_LOOKUP;
        }
        if (text.contains("index lookup")) {
            return Kind.LOOKUP;
        }
        if (text.startsWith("constant row") || text.startsWith("rows fetched before execution") || text.startsWith("zero rows")) {
            return Kind.CONST;
        }
        if (text.contains(" join") || text.contains("semijoin") || text.contains("antijoin")) {
            return Kind.JOIN;
        }
        if (text.startsWith("sort")) {
            return Kind.SORT;
        }
        if (text.contains("aggregate") || text.startsWith("group") || text.startsWith("window") || text.contains("remove duplicates")) {
            return Kind.AGGREGATE;
        }
        if (text.startsWith("materialize") || text.contains("temporary table") || text.startsWith("hash")) {
            return Kind.MATERIALIZE;
        }
        if (text.startsWith("union") || text.startsWith("append")) {
            return Kind.UNION;
        }
        if (text.startsWith("limit")) {
            return Kind.LIMIT;
        }
        return Kind.OTHER;
    }

    // Shared

    /**
     * A member as a number, whether written as a number or as text (MySQL writes costs as text); {@code NaN} when it is
     * neither.
     */
    static double number(JsonValue object, String name) {
        return switch (JsonData.member(object, name)) {
            case JsonNumber number -> number.asDouble();
            case JsonString text -> parse(text.asString());
            case null, default -> Double.NaN;
        };
    }

    private static double parse(String text) {
        var number = Doubles.tryParse(text.strip());
        return (number == null) ? Double.NaN : number;
    }

    /**
     * The members of a step that are not shown otherwise, as text: arrays of plain values joined with commas, objects
     * flattened one level ({@code r_engine_stats.pages_accessed}).
     */
    private static List<Property> properties(JsonValue node, Set<String> shown) {
        var properties = new ArrayList<Property>();
        if (!(node instanceof JsonObject object)) {
            return properties;
        }
        for (Map.Entry<String, JsonValue> entry : object.asMap().entrySet()) {
            if (shown.contains(entry.getKey())) {
                continue;
            }
            switch (entry.getValue()) {
                case JsonString text -> properties.add(new Property(entry.getKey(), text.asString()));
                case JsonNumber number -> properties.add(new Property(entry.getKey(), number.toString()));
                case JsonBoolean bool -> properties.add(new Property(entry.getKey(), String.valueOf(bool.asBoolean())));
                case JsonArray array -> {
                    var plain = array.asList().stream().allMatch(item -> (item instanceof JsonString) || (item instanceof JsonNumber));
                    if (plain) {
                        var joined = array.asList().stream()
                            .map(item -> (item instanceof JsonString text) ? text.asString() : item.toString())
                            .toList();
                        properties.add(new Property(entry.getKey(), String.join(", ", joined)));
                    }
                }
                case JsonObject inner -> {
                    for (var member : inner.asMap().entrySet()) {
                        if ((member.getValue() instanceof JsonString) || (member.getValue() instanceof JsonNumber)) {
                            var value = (member.getValue() instanceof JsonString text) ? text.asString() : member.getValue().toString();
                            properties.add(new Property(entry.getKey() + "." + member.getKey(), value));
                        }
                    }
                }
                default -> {
                }
            }
        }
        return properties;
    }
}
