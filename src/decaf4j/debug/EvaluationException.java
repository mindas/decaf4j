package decaf4j.debug;

/**
 * Why an expression or a value could not be worked out in the program being debugged, said for the user.
 */
final class EvaluationException extends RuntimeException {

    EvaluationException(String message) {
        super(message);
    }

    EvaluationException(String message, Throwable cause) {
        super(message, cause);
    }
}
