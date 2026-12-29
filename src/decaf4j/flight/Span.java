package decaf4j.flight;

/**
 * A stretch of time, in milliseconds since 1970, {@code from} included and {@code to} not.
 */
public value record Span(long from, long to) {

    public Span {
        to = Math.max(from, to);
    }

    public long millis() {
        return to - from;
    }

    public boolean has(long moment) {
        return (moment >= from) && (moment < to);
    }

    /**
     * How much of a stretch that starts at {@code start} is in this one.
     */
    public long overlap(long start, long millis) {
        return Math.max(0, Math.min(to, start + millis) - Math.max(from, start));
    }
}
