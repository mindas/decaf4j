package decaf4j.models;

/**
 * A caret and what is selected with it: the text between where the selection started and the caret, on either side of it.
 */
public value record Selection(Pos anchor, Pos caret) {

    /**
     * A caret with nothing selected.
     */
    public static Selection at(Pos caret) {
        return new Selection(caret, caret);
    }

    public Pos start() {
        return Pos.min(anchor, caret);
    }

    public Pos end() {
        return Pos.max(anchor, caret);
    }

    public boolean isEmpty() {
        return anchor.equals(caret);
    }
}
