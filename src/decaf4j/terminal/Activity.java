package decaf4j.terminal;

import java.util.Locale;
import java.util.Map;

/**
 * What the program in a terminal is doing, as far as a terminal can tell: working, waiting for its user, finished,
 * idle, or ended. A coding agent left alone in a tab is the case it is for: the user should see at a glance which tabs
 * need them.
 *
 * <p>It goes by what the program says first, and guesses only when it says nothing:
 * <ol>
 *   <li>a program that reports its state through OSC 7501, the Program Status Protocol herdr's tools read
 *       ({@code state=working:app=claude}), is taken at its word: {@code idle}, {@code working}, {@code blocked} or
 *       {@code done};
 *   <li>a bell, or a desktop notification (OSC 9 or 777), as agents send when they wait for an answer, means the
 *       program needs its user, until the user types something;
 *   <li>otherwise, output that keeps coming without the user having typed just before means it is working, and when it
 *       stops after working a while, it has finished, until the user types something.
 * </ol>
 * No list of known programs is kept and the screen is not read.
 *
 * <p>Not thread-safe: it is told what happens on the thread that feeds the terminal. Not a value class: it is the
 * changing state of one terminal.
 */
public final class Activity {

    public enum State {
        IDLE,
        WORKING,
        /**
         * Waiting for its user: a question, a permission, a choice.
         */
        BLOCKED,
        /**
         * Finished what it was doing, and not looked at since.
         */
        DONE,
        /**
         * The program has ended.
         */
        EXITED
    }

    /**
     * Output this soon after input is the program answering it (echo, a redraw), not working on its own.
     */
    static final long ANSWER_MS = 400;

    /**
     * How long output must have stopped before a working program counts as no longer working.
     */
    static final long QUIET_MS = 1500;

    /**
     * How long a program must have worked for its stopping to count as having finished something.
     */
    static final long FINISHING_MS = 2000;

    private long lastInput = Long.MIN_VALUE / 2;
    private long lastOutput = Long.MIN_VALUE / 2;
    private long workingSince = -1;
    private boolean finished;
    private boolean attention;
    private String reported;
    private String app = "";
    private String detail = "";
    private Integer exitCode;
    private State last = State.IDLE;
    private long lastChange;

    /**
     * Something was sent to the program at {@code now}: typing, a paste, a mouse report, a focus report or a resize.
     * Output that follows at once is its answer.
     */
    public void prompted(long now) {
        lastInput = now;
    }

    /**
     * The user typed, pasted or clicked into the program: they have seen it, so it no longer waits for them, nor counts
     * as having finished unseen.
     */
    public void typed(long now) {
        prompted(now);
        attention = false;
        finished = false;
        workingSince = -1;
    }

    /**
     * The program wrote something at {@code now}.
     */
    public void output(long now) {
        if (now - lastInput < ANSWER_MS) {
            return;
        }
        if ((workingSince < 0) || (now - lastOutput > QUIET_MS)) {
            workingSince = now;
        }
        lastOutput = now;
        finished = false;
    }

    /**
     * The program rang the bell at {@code now}: it wants its user, unless it answers a key (a shell's completion
     * finding nothing).
     */
    public void bell(long now) {
        if (now - lastInput >= ANSWER_MS) {
            attention = true;
        }
    }

    /**
     * The user has looked at the terminal: a program that finished is no longer one that finished unseen. One that
     * asked for something still waits for its answer.
     */
    public void seen() {
        finished = false;
    }

    /**
     * The program sent a desktop notification: it wants its user, and says what for.
     */
    public void notification(String title, String body) {
        attention = true;
        if (title.isBlank()) {
            detail = body;
        } else if (body.isBlank()) {
            detail = title;
        } else {
            detail = title + ": " + body;
        }
    }

    /**
     * The program reported its status (OSC 7501); a {@code state} that is missing or not one of the four leaves the
     * guessing to the other signals.
     */
    public void status(Map<String, String> fields) {
        var state = fields.getOrDefault("state", "").toLowerCase(Locale.ROOT);
        reported = switch (state) {
            case "idle", "working", "blocked", "done" -> state;
            default -> null;
        };
        app = fields.getOrDefault("app", app);
        var message = fields.get("message");
        if (message != null) {
            detail = message;
        }
    }

    public void exited(int code) {
        exitCode = code;
    }

    /**
     * The exit code once the program has ended, else null.
     */
    public Integer exitCode() {
        return exitCode;
    }

    /**
     * The program's name as it reported it (OSC 7501's {@code app}), or "".
     */
    public String app() {
        return app;
    }

    /**
     * What the program last said about what it needs (a notification, a status message), or "".
     */
    public String detail() {
        return detail;
    }

    /**
     * The state at {@code now}.
     */
    public State state(long now) {
        var state = compute(now);
        if (state != last) {
            last = state;
            lastChange = now;
        }
        return state;
    }

    /**
     * When the state last changed, as {@link #state} saw it.
     */
    public long since() {
        return lastChange;
    }

    private State compute(long now) {
        if (exitCode != null) {
            return State.EXITED;
        }
        if (reported != null) {
            return switch (reported) {
                case "working" -> State.WORKING;
                case "blocked" -> State.BLOCKED;
                case "done" -> State.DONE;
                default -> State.IDLE;
            };
        }
        if (attention) {
            return State.BLOCKED;
        }
        if ((workingSince >= 0) && (now - lastOutput <= QUIET_MS)) {
            return State.WORKING;
        }
        if ((workingSince >= 0) && (lastOutput - workingSince >= FINISHING_MS)) {
            finished = true;
        }
        workingSince = -1;
        return finished ? State.DONE : State.IDLE;
    }
}
