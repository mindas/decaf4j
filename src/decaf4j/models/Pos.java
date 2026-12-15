package decaf4j.models;

/**
 * A position in a document: a line and a character offset within it, both counted from 0.
 */
public value record Pos(int line, int column) implements Comparable<Pos> {

    @Override
    public int compareTo(Pos other) {
        if (line != other.line) {
            return Integer.compare(line, other.line);
        }
        return Integer.compare(column, other.column);
    }

    public boolean isBefore(Pos other) {
        return compareTo(other) < 0;
    }

    public static Pos min(Pos a, Pos b) {
        return (a.compareTo(b) <= 0) ? a : b;
    }

    public static Pos max(Pos a, Pos b) {
        return (a.compareTo(b) >= 0) ? a : b;
    }
}
