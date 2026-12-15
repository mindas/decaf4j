package decaf4j.database;

import java.util.Comparator;
import java.util.List;

/**
 * A statement's plan, as the server explained it: its steps, from the root ({@code root}, the step whose rows are the
 * result) down to the tables read; whether the statement was run to time it (EXPLAIN ANALYZE); the server's own text
 * of it ({@code raw}, JSON, or MySQL's tree text for EXPLAIN ANALYZE); and, when the server said, how long planning and
 * running took, in milliseconds ({@code NaN} when not said).
 */
public value record QueryPlan(String statement,
                              PlanNode root,
                              Dialect dialect,
                              boolean analyzed,
                              String raw,
                              boolean json,
                              double planningTime,
                              double executionTime) {

    /**
     * The estimated cost of the whole statement, in the server's units, or {@code NaN}.
     */
    public double totalCost() {
        return root.cost();
    }

    /**
     * The steps whose own cost is the greatest, most expensive first: where the time goes.
     */
    public List<PlanNode> costliest(int count) {
        return root.flattened().stream()
            .filter(node -> !Double.isNaN(node.selfCost()) && (node.selfCost() > 0))
            .sorted(Comparator.comparingDouble(PlanNode::selfCost).reversed())
            .limit(count)
            .toList();
    }

    /**
     * The share of the statement's cost that is a step's own, from 0 to 1; 0 when either is not known.
     */
    public double share(PlanNode node) {
        var total = totalCost();
        if (Double.isNaN(total) || (total <= 0) || Double.isNaN(node.selfCost())) {
            return 0;
        }
        return Math.min(1, node.selfCost() / total);
    }
}
