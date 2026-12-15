package decaf4j.git;

/**
 * A multi-step command that stopped part way, usually on a conflict, and waits to be continued or aborted.
 */
public enum Operation {
    NONE("", ""),
    MERGING("MERGING", "merge"),
    REBASING("REBASING", "rebase"),
    CHERRY_PICKING("CHERRY-PICKING", "cherry-pick"),
    REVERTING("REVERTING", "revert"),
    APPLYING_PATCHES("APPLYING PATCHES", "am");

    private final String label;
    private final String command;

    Operation(String label, String command) {
        this.label = label;
        this.command = command;
    }

    /**
     * The state as git's own prompt shows it, such as "MERGING".
     */
    public String label() {
        return label;
    }

    /**
     * The git command that continues or aborts it.
     */
    public String command() {
        return command;
    }

    /**
     * The command's name for menus, such as "Cherry-pick".
     */
    public String title() {
        return command.isEmpty() ? "" : Character.toUpperCase(command.charAt(0)) + command.substring(1);
    }

    /**
     * Tells whether the current step can be skipped, dropping the commit being applied.
     */
    public boolean canSkip() {
        return (this == REBASING) || (this == CHERRY_PICKING) || (this == REVERTING) || (this == APPLYING_PATCHES);
    }
}
