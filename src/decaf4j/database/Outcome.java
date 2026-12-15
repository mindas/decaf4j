package decaf4j.database;

import java.time.Duration;
import java.util.List;

/**
 * What running one statement came to: rows, a count of rows changed (or none, for a statement that changes none),
 * a plan, or a failure with the server's message.
 */
public sealed interface Outcome {

    /**
     * The statement as run, parameters shown with their values.
     */
    String statement();

    value record Rows(QueryResult result) implements Outcome {

        @Override
        public String statement() {
            return result.statement();
        }
    }

    /**
     * A statement that gave no rows: {@code count} rows changed, or -1 when it changes none (as DDL).
     */
    value record Count(String statement, long count, Duration elapsed, List<String> warnings) implements Outcome {

        public Count {
            warnings = List.copyOf(warnings);
        }
    }

    value record Explained(String statement, QueryPlan plan, Duration elapsed) implements Outcome {
    }

    /**
     * A statement the server refused or that could not be run: its message, SQLSTATE and vendor code when it gave
     * them, and where in the statement the error is ({@code position}, a character offset, -1 when not known).
     */
    value record Failure(String statement,
                         String message,
                         String sqlState,
                         int errorCode,
                         int position,
                         Duration elapsed) implements Outcome {
    }
}
