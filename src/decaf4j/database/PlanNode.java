package decaf4j.database;

import java.util.ArrayList;
import java.util.List;

/**
 * One step of a query plan: what it does ({@code operation}, as "Hash Join" or "Full table scan"), on what
 * ({@code object}, a table, alias or index; empty when on nothing), the server's estimates (its {@code cost}, counting
 * the steps under it, the part of that that is its own, {@code selfCost}, and the rows it gives), and, for a plan
 * that was run (EXPLAIN ANALYZE), what it really took: rows and milliseconds, over its {@code loops}. A number the
 * server did not give is {@code NaN}. {@code properties} are the rest of what the server said of the step, in its
 * own words.
 */
public value record PlanNode(String operation,
                             String object,
                             Kind kind,
                             double cost,
                             double selfCost,
                             double rows,
                             double actualRows,
                             double actualTime,
                             double loops,
                             List<Property> properties,
                             List<PlanNode> children) {

    /**
     * What sort of step it is, which colours it in the plan diagram, as MySQL Workbench colours its visual explain:
     * reading a whole table red, a whole index orange, a range yellow, looking rows up by key green, a constant blue,
     * and steps that work on rows already read grey.
     */
    public enum Kind {
        FULL_SCAN("Reads the whole table"),
        INDEX_SCAN("Reads a whole index"),
        RANGE("Reads a range of an index"),
        LOOKUP("Looks rows up by an index"),
        UNIQUE_LOOKUP("Looks one row up by a unique key"),
        CONST("Reads a constant or a single row"),
        JOIN("Joins rows"),
        SORT("Sorts rows"),
        AGGREGATE("Groups or aggregates rows"),
        MATERIALIZE("Keeps rows in memory or a temporary table"),
        UNION("Puts rows together"),
        SUBQUERY("Runs a subquery"),
        LIMIT("Limits rows"),
        CHANGE("Changes rows"),
        QUERY("A query block"),
        OTHER("Works on rows");

        private final String description;

        Kind(String description) {
            this.description = description;
        }

        public String description() {
            return description;
        }

        /**
         * Whether it reads a table or index, a leaf of the plan.
         */
        public boolean reads() {
            return (this == FULL_SCAN) ||
                (this == INDEX_SCAN) ||
                (this == RANGE) ||
                (this == LOOKUP) ||
                (this == UNIQUE_LOOKUP) ||
                (this == CONST);
        }
    }

    public value record Property(String name, String value) {
    }

    public PlanNode {
        operation = (operation == null) ? "" : operation;
        object = (object == null) ? "" : object;
        properties = List.copyOf(properties);
        children = List.copyOf(children);
    }

    /**
     * A step with only its own estimates; {@link #completed()} works out what can be worked out of the rest.
     */
    public static PlanNode of(String operation,
                              String object,
                              Kind kind,
                              double cost,
                              double selfCost,
                              double rows,
                              List<Property> properties,
                              List<PlanNode> children) {
        return new PlanNode(operation, object, kind, cost, selfCost, rows, Double.NaN, Double.NaN, Double.NaN, properties, children);
    }

    public PlanNode withActual(double newActualRows, double newActualTime, double newLoops) {
        return new PlanNode(operation, object, kind, cost, selfCost, rows, newActualRows, newActualTime, newLoops, properties, children);
    }

    /**
     * The step and those under it with the costs the server left out filled in where they follow from the others: its
     * own cost is its cost less its children's, and its cost is its own plus its children's. An own cost is never
     * below 0 (a step's cost may count its children's once while they run many times).
     */
    public PlanNode completed() {
        var done = new ArrayList<PlanNode>();
        var childCost = 0.0;
        var childCostKnown = true;
        for (var child : children) {
            var completed = child.completed();
            done.add(completed);
            if (Double.isNaN(completed.cost)) {
                childCostKnown = false;
            } else {
                childCost += completed.cost;
            }
        }
        var total = cost;
        var own = selfCost;
        if (Double.isNaN(own) && !Double.isNaN(total) && childCostKnown) {
            own = Math.max(0, total - childCost);
        }
        if (Double.isNaN(total) && !Double.isNaN(own) && childCostKnown) {
            total = own + childCost;
        }
        if (Double.isNaN(total) && Double.isNaN(own) && !done.isEmpty() && childCostKnown) {
            total = childCost;
        }
        return new PlanNode(operation, object, kind, total, own, rows, actualRows, actualTime, loops, properties, done);
    }

    /**
     * The step and every step under it, the step first, then its children's, depth first.
     */
    public List<PlanNode> flattened() {
        var all = new ArrayList<PlanNode>();
        collect(all);
        return all;
    }

    private void collect(List<PlanNode> all) {
        all.add(this);
        for (var child : children) {
            child.collect(all);
        }
    }

    /**
     * The value of a property, or null.
     */
    public String property(String name) {
        for (var property : properties) {
            if (property.name().equals(name)) {
                return property.value();
            }
        }
        return null;
    }

    public boolean analyzed() {
        return !Double.isNaN(actualTime) || !Double.isNaN(actualRows);
    }
}
