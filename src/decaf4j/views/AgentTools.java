package decaf4j.views;

import decaf4j.analysis.FileAnalysis;
import decaf4j.controllers.RunController;
import decaf4j.git.ChangedFile;
import decaf4j.git.GitException;
import decaf4j.git.MergeMode;
import decaf4j.git.Repository;
import decaf4j.mcp.McpBridge;
import decaf4j.mcp.McpServer;
import decaf4j.mcp.McpServer.Caller;
import decaf4j.mcp.McpServer.Tool;
import decaf4j.mcp.McpServer.ToolException;
import decaf4j.models.ConfigFolder;
import decaf4j.models.JsonData;
import decaf4j.models.Pos;
import decaf4j.terminal.Activity;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * The tools decaf4j gives an agent running in one of its terminals, through its MCP server ({@link McpServer}): the
 * repository's worktrees and the agents in them (made, run, read, answered, waited for, reviewed, committed, merged,
 * opened as pull requests, removed), the window's editor (files opened, the caret and selection, javac's problems,
 * diffs shown), its run configurations (run, their output read, stopped), and git (status, log, branches, push).
 *
 * <p>A call comes from a terminal, named by the bridge or found by the processes it descends from, and acts in that
 * terminal's window and, unless told otherwise, its worktree. An agent started through these tools is a subagent: it
 * may read, edit and commit its own worktree, but not start agents, act on other worktrees, merge, push or remove. What
 * is hard to undo (merging, pushing, opening a pull request, removing a worktree) asks the user in the window first.
 */
final class AgentTools implements McpServer.Host {

    /**
     * The most of a terminal's or a run's text, or a patch, that a tool answers with.
     */
    private static final int MOST_TEXT = 60_000;

    /**
     * The most of a run's output kept for reading.
     */
    private static final int KEPT_OUTPUT = 400_000;

    /**
     * How long a tool that waits waits at most, unless told less.
     */
    private static final int LONGEST_WAIT_SECONDS = 1800;

    private static McpServer server;
    private static AgentTools tools;
    private static boolean failed;
    private static Predicate<String> answers;

    /**
     * What each run has written, by run, while it is remembered; touched under its own lock.
     */
    private static final Map<RunController.Run, StringBuilder> OUTPUTS = new WeakHashMap<>();

    /**
     * The terminals agents started through these tools, which are subagents; touched only on the event dispatch
     * thread.
     */
    private final Set<TerminalView> subagents = Collections.newSetFromMap(new WeakHashMap<>());

    /**
     * Where a call acts: the terminal it comes from, the window that terminal is in, and whether it is a subagent's.
     */
    private value record Context(IdeFrame window, TerminalView terminal, boolean subagent) {
    }

    private AgentTools() {
    }

    /**
     * Starts the server and writes the bridge's launcher, once; when the socket cannot be made, agents simply get no
     * tools.
     */
    static synchronized void start() {
        if ((server != null) || failed) {
            return;
        }
        try {
            tools = new AgentTools();
            server = McpServer.start(tools);
            McpBridge.writeLauncher(launcher());
            Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        } catch (IOException | RuntimeException e) {
            failed = true;
            System.err.println("decaf4j: agents in its terminals get no tools: " + e.getMessage());
        }
    }

    /**
     * The server's socket, or null when it is not running.
     */
    static synchronized Path socket() {
        return (server == null) ? null : server.socket();
    }

    /**
     * The script an agent starts as decaf4j's MCP server, kept in decaf4j's config folder.
     */
    static Path launcher() {
        return ConfigFolder.of("decaf4j-mcp");
    }

    /**
     * The command that tells Claude Code, for all the user's projects, to start decaf4j's MCP server.
     */
    static String setupCommand() {
        return "claude mcp add --scope user decaf4j -- " + TerminalPanel.quoted(launcher().toString());
    }

    /**
     * Answers the questions these tools ask the user in their place, for tests: {@code answer} gets the question and
     * says whether to go ahead.
     */
    static void answerWith(Predicate<String> answer) {
        answers = answer;
    }

    static void output(RunController.Run run, String text) {
        synchronized (OUTPUTS) {
            var kept = OUTPUTS.computeIfAbsent(run, _ -> new StringBuilder());
            kept.append(text);
            if (kept.length() > KEPT_OUTPUT) {
                kept.delete(0, kept.length() - KEPT_OUTPUT);
            }
        }
    }

    static void finished(RunController.Run run) {
        synchronized (OUTPUTS) {
            OUTPUTS.computeIfAbsent(run, _ -> new StringBuilder());
        }
    }

    // The host.

    @Override
    public boolean knows(Caller caller) {
        try {
            return onEdt(() -> contextOf(caller)) != null;
        } catch (ToolException _) {
            return false;
        }
    }

    @Override
    public String instructions(Caller caller) {
        return """
            You are running in a terminal of decaf4j, a Java IDE, and these tools drive it: the window your terminal is in, \
            its git repository, and that repository's worktrees.
            To split work among subagents: create_worktree gives each piece a worktree beside the repository, on a branch of \
            its own name, with an agent (such as "claude") started there in a terminal tab of its own and given a prompt. \
            Then wait_for_terminals tells you when one finishes or needs an answer; read_terminal shows what it says and \
            send_to_terminal answers it; worktree_changes reviews its work; commit, merge_worktree and remove_worktree bring \
            it back and clean up. The user sees all of it in decaf4j's Worktrees tool window.
            Subagents may not start agents of their own. Merging, pushing, opening pull requests and removing worktrees ask \
            the user first, in decaf4j; a refusal is final for that call.
            Lines and columns are counted from 1. A worktree is named by its folder's name, its branch or its folder.""";
    }

    @Override
    public List<Tool> tools(Caller caller) {
        Context context;
        try {
            context = onEdt(() -> contextOf(caller));
        } catch (ToolException _) {
            context = null;
        }
        if (context == null) {
            return List.of();
        }
        var all = allTools();
        if (!context.subagent()) {
            return all;
        }
        return all.stream().filter(tool -> !LEAD_ONLY.contains(tool.name())).toList();
    }

    /**
     * The tools only an agent the user started may use, not one started through these tools.
     */
    private static final Set<String> LEAD_ONLY = Set.of(
        "create_worktree", "run_agent", "send_to_terminal", "merge_worktree", "create_pull_request", "remove_worktree",
        "git_push", "run_configuration", "stop_run"
    );

    /**
     * The terminal a call comes from, by its name, else by the processes it descends from; null when it comes from no
     * terminal of decaf4j's.
     */
    private Context contextOf(Caller caller) {
        for (var window : IdeFrame.windows()) {
            for (var view : window.terminalPanel().views()) {
                if (!caller.terminal().isEmpty() && caller.terminal().equals(view.id())) {
                    return new Context(window, view, subagents.contains(view));
                }
            }
        }
        for (var window : IdeFrame.windows()) {
            for (var view : window.terminalPanel().views()) {
                if (caller.processes().contains((long) view.session().pid())) {
                    return new Context(window, view, subagents.contains(view));
                }
            }
        }
        return null;
    }

    private Context context(Caller caller) throws ToolException {
        var found = onEdt(() -> contextOf(caller));
        if (found == null) {
            throw new ToolException("This agent does not run in a terminal of a decaf4j that is open.");
        }
        return found;
    }

    private List<Tool> allTools() {
        var list = new ArrayList<Tool>();
        // Worktrees and agents.
        list.add(tool("list_worktrees", "List worktrees",
            "Lists the repository's git worktrees: name, folder, branch, base, what changed, the state of their terminals"
                + " (idle, working, needs-you, finished, ended) and their ids, and which one you are in.",
            Map.of(), Set.of(), true, this::listWorktrees));
        list.add(tool("create_worktree", "Create a worktree",
            "Creates a git worktree beside the repository, on a new branch named `name` from `from` (the window's current"
                + " branch by default; an existing branch not checked out anywhere is checked out instead), and starts"
                + " `agent` there (a command such as \"claude\") in a terminal tab of its own, given `prompt` as its task."
                + " Without `agent` nothing runs there. Returns the worktree and the agent's terminal id.",
            Map.of(
                "name", McpServer.property("string", "The worktree's name, which is also its branch's"),
                "from", McpServer.property("string", "The branch, tag or commit the new branch starts from"),
                "agent", McpServer.property("string", "The agent's command, as typed at a shell prompt, e.g. claude"),
                "prompt", McpServer.property("string", "The task given to the agent, passed as its first argument"),
                "resume", McpServer.property("string", "The command that resumes the agent later; suggested for claude and codex")
            ), Set.of("name"), false, this::createWorktree));
        list.add(tool("run_agent", "Run an agent in a worktree",
            "Starts `agent` in an existing worktree, in a terminal tab of its own, given `prompt` as its task.",
            Map.of(
                "worktree", McpServer.property("string", "The worktree's name, branch or folder"),
                "agent", McpServer.property("string", "The agent's command, e.g. claude"),
                "prompt", McpServer.property("string", "The task given to the agent"),
                "resume", McpServer.property("string", "The command that resumes the agent later")
            ), Set.of("worktree", "agent"), false, this::runAgent));
        list.add(tool("list_terminals", "List terminals",
            "Lists decaf4j's terminals in every window: id, name, worktree, state, what its program last said it needs,"
                + " exit code, whether it runs an agent, and which is yours.",
            Map.of(), Set.of(), true, this::listTerminals));
        list.add(tool("read_terminal", "Read a terminal",
            "The last `lines` lines a terminal shows (80 by default), scrollback included, with its state.",
            Map.of(
                "terminal", McpServer.property("string", "The terminal's id, or its worktree's name"),
                "lines", McpServer.property("integer", "How many lines, from the bottom")
            ), Set.of("terminal"), true, this::readTerminal));
        list.add(tool("send_to_terminal", "Type into a terminal",
            "Types `text` into a terminal's program, as a paste, then Enter unless `enter` is false: answers an agent's"
                + " question or gives it more to do.",
            Map.of(
                "terminal", McpServer.property("string", "The terminal's id, or its worktree's name"),
                "text", McpServer.property("string", "What to type"),
                "enter", McpServer.property("boolean", "Whether to press Enter after it (true by default)")
            ), Set.of("terminal", "text"), false, this::sendToTerminal));
        list.add(tool("wait_for_terminals", "Wait for terminals",
            "Waits until one of the terminals named (by id or worktree name; all agents' terminals when none are named)"
                + " needs attention: it asks for the user, finished, went idle after working, or ended; or until"
                + " `timeout_seconds` (300 by default) pass. Returns their states.",
            Map.of(
                "terminals", McpServer.property("array", "Terminal ids or worktree names"),
                "timeout_seconds", McpServer.property("integer", "How long to wait at most")
            ), Set.of(), true, this::waitForTerminals));
        list.add(tool("worktree_changes", "Worktree changes",
            "What changed in a worktree since its branch left its base, committed or not: commits, files, and with"
                + " `diff` the patch of tracked files and the text of new ones.",
            Map.of(
                "worktree", McpServer.property("string", "The worktree's name, branch or folder; yours by default"),
                "diff", McpServer.property("boolean", "Whether to include the patch")
            ), Set.of(), true, this::worktreeChanges));
        list.add(tool("commit", "Commit",
            "Commits every change in a worktree (yours by default), new files included, with `message`.",
            Map.of(
                "message", McpServer.property("string", "The commit message"),
                "worktree", McpServer.property("string", "The worktree's name, branch or folder; yours by default")
            ), Set.of("message"), false, this::commit));
        list.add(tool("merge_worktree", "Merge a worktree",
            "Merges a worktree's branch into the branch of your window's worktree, after the user agrees; conflicts open"
                + " in decaf4j's merge window and are listed.",
            Map.of("worktree", McpServer.property("string", "The worktree's name, branch or folder")),
            Set.of("worktree"), false, this::mergeWorktree));
        list.add(tool("create_pull_request", "Create a pull request",
            "Pushes a worktree's branch and opens a GitHub pull request into `base` (its base by default) with gh, after"
                + " the user agrees. Returns its URL.",
            Map.of(
                "worktree", McpServer.property("string", "The worktree's name, branch or folder"),
                "title", McpServer.property("string", "The pull request's title"),
                "body", McpServer.property("string", "Its description"),
                "base", McpServer.property("string", "The branch to merge into"),
                "draft", McpServer.property("boolean", "Whether it is a draft")
            ), Set.of("worktree", "title"), false, this::createPullRequest));
        list.add(tool("remove_worktree", "Remove a worktree",
            "Ends a worktree's terminals and deletes its folder, after the user agrees; with `delete_branch` its branch"
                + " too, and with `discard_changes` even with changes not committed.",
            Map.of(
                "worktree", McpServer.property("string", "The worktree's name, branch or folder"),
                "delete_branch", McpServer.property("boolean", "Whether to delete its branch too"),
                "discard_changes", McpServer.property("boolean", "Whether to discard changes not committed")
            ), Set.of("worktree"), false, this::removeWorktree));
        // The editor.
        list.add(tool("open_file", "Open a file",
            "Opens a file in your window's editor, at `line` and `column` (from 1) when given. A relative path is from"
                + " your terminal's folder.",
            Map.of(
                "path", McpServer.property("string", "The file"),
                "line", McpServer.property("integer", "The line, from 1"),
                "column", McpServer.property("integer", "The column, from 1")
            ), Set.of("path"), false, this::openFile));
        list.add(tool("get_editor", "Editor state",
            "The file chosen in your window's editor, its caret and selected text, and the files open, with those"
                + " changed but not saved.",
            Map.of(), Set.of(), true, this::editorState));
        list.add(tool("get_problems", "Problems",
            "The errors and warnings decaf4j's Java analysis (javac and its inspections) finds in a Java file, opening it"
                + " in the background if need be; without `path`, in every Java file open.",
            Map.of("path", McpServer.property("string", "The Java file; relative paths are from your terminal's folder")),
            Set.of(), true, this::problems));
        list.add(tool("show_diff", "Show a diff",
            "Shows the user, in decaf4j's diff window, how a file differs from `revision` (HEAD by default).",
            Map.of(
                "path", McpServer.property("string", "The file"),
                "revision", McpServer.property("string", "The revision to compare with")
            ), Set.of("path"), true, this::showDiff));
        // Running.
        list.add(tool("list_run_configurations", "List run configurations",
            "The run configurations of your window's project, with the one chosen.",
            Map.of(), Set.of(), true, this::listRunConfigurations));
        list.add(tool("run_configuration", "Run a configuration",
            "Runs a run configuration in your window, its console in the Run tool window; unless `wait` is false, waits"
                + " for it to end (at most `timeout_seconds`, 300 by default) and returns its exit code and output.",
            Map.of(
                "name", McpServer.property("string", "The configuration's name"),
                "wait", McpServer.property("boolean", "Whether to wait for it to end (true by default)"),
                "timeout_seconds", McpServer.property("integer", "How long to wait at most")
            ), Set.of("name"), false, this::runConfiguration));
        list.add(tool("get_run_output", "Run output",
            "The output of a run started in decaf4j (by its id; the latest by default), whether it still runs, and its"
                + " exit code.",
            Map.of("run", McpServer.property("integer", "The run's id")),
            Set.of(), true, this::runOutput));
        list.add(tool("stop_run", "Stop a run",
            "Stops a run started in decaf4j.",
            Map.of("run", McpServer.property("integer", "The run's id")),
            Set.of("run"), false, this::stopRun));
        // Git.
        list.add(tool("git_status", "Git status",
            "A worktree's branch, its upstream and how far ahead and behind it is, and its changed files.",
            Map.of("worktree", McpServer.property("string", "The worktree's name, branch or folder; yours by default")),
            Set.of(), true, this::gitStatus));
        list.add(tool("git_log", "Git log",
            "The latest commits of a worktree's branch, or of `revision`.",
            Map.of(
                "worktree", McpServer.property("string", "The worktree's name, branch or folder; yours by default"),
                "revision", McpServer.property("string", "A branch or commit"),
                "count", McpServer.property("integer", "How many commits (20 by default)")
            ), Set.of(), true, this::gitLog));
        list.add(tool("git_branches", "Git branches",
            "The repository's local and remote branches, with their upstream state and the worktree each is checked"
                + " out in.",
            Map.of(), Set.of(), true, this::gitBranches));
        list.add(tool("git_push", "Git push",
            "Pushes a worktree's branch to its upstream (yours by default), after the user agrees.",
            Map.of("worktree", McpServer.property("string", "The worktree's name, branch or folder; yours by default")),
            Set.of(), false, this::gitPush));
        return list;
    }

    private static Tool tool(String name,
                             String title,
                             String description,
                             Map<String, JsonObject> properties,
                             Set<String> required,
                             boolean readOnly,
                             McpServer.Handler handler) {
        return new Tool(name, title, description, McpServer.schema(new LinkedHashMap<>(properties), required), readOnly, handler);
    }

    // Worktrees and agents.

    /**
     * The repository of a call's window, read now.
     */
    private static Repository repository(Context context) throws ToolException {
        var repo = onEdt(() -> context.window().gitActions().controller().repository());
        if (repo == null) {
            throw new ToolException("Your window's project is not in a git repository.");
        }
        return repo;
    }

    private static WorktreesPanel.Reading reading(Repository repo) throws ToolException {
        try {
            return WorktreesPanel.read(repo);
        } catch (GitException e) {
            throw new ToolException("Cannot list the worktrees: " + e.getMessage());
        }
    }

    /**
     * The worktree a folder is in, among {@code rows}: the one holding it most closely; null when none does.
     */
    private static WorktreesPanel.Row ownerOf(List<WorktreesPanel.Row> rows, Path folder) {
        var where = folder.toAbsolutePath().normalize();
        WorktreesPanel.Row best = null;
        for (var row : rows) {
            if (where.startsWith(row.folder()) && ((best == null) || (row.folder().getNameCount() > best.folder().getNameCount()))) {
                best = row;
            }
        }
        return best;
    }

    /**
     * The worktree an argument names, by its folder's name, its branch or its folder; the caller's own when the
     * argument is missing and {@code mine} allows that.
     */
    private static WorktreesPanel.Row worktree(Context context, List<WorktreesPanel.Row> rows, JsonValue arguments, boolean mine)
        throws ToolException {
        var named = JsonData.string(arguments, "worktree", "").strip();
        if (named.isEmpty()) {
            if (!mine) {
                throw new ToolException("Say which worktree.");
            }
            var own = ownerOf(rows, context.terminal().folder());
            if (own == null) {
                throw new ToolException("Your terminal is in no worktree of this repository: say which worktree.");
            }
            return own;
        }
        for (var row : rows) {
            if (row.name().equals(named) || named.equals(row.branch()) || row.folder().toString().equals(named)) {
                return row;
            }
        }
        throw new ToolException("No worktree " + named + ": list_worktrees says which there are.");
    }

    /**
     * Refuses a subagent acting on another worktree than its own.
     */
    private static void ownOnly(Context context, List<WorktreesPanel.Row> rows, WorktreesPanel.Row row) throws ToolException {
        if (!context.subagent()) {
            return;
        }
        var own = ownerOf(rows, context.terminal().folder());
        if ((own == null) || !own.folder().equals(row.folder())) {
            throw new ToolException("A subagent may change its own worktree only.");
        }
    }

    private String listWorktrees(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var reading = reading(repository(context));
        var own = ownerOf(reading.rows(), context.terminal().folder());
        var items = new ArrayList<Object>();
        for (var row : reading.rows()) {
            var terminals = onEdt(() -> terminalsIn(reading.rows(), row));
            var states = new ArrayList<Object>();
            for (var view : terminals) {
                states.add(map("id", view.id(), "state", onEdt(() -> stateName(view.state()))));
            }
            items.add(map(
                "name", row.name(),
                "folder", row.folder().toString(),
                "branch", row.branch(),
                "base", row.base(),
                "main", row.isMain(),
                "changes", WorktreesPanel.changesText(reading.counts().get(row.folder())),
                "agent", row.command(),
                "terminals", states,
                "yours", (own != null) && own.folder().equals(row.folder())
            ));
        }
        return text(items);
    }

    private static List<TerminalView> terminalsIn(List<WorktreesPanel.Row> rows, WorktreesPanel.Row row) {
        var found = new ArrayList<TerminalView>();
        for (var view : IdeFrame.terminalsEverywhere()) {
            var owner = ownerOf(rows, view.folder());
            if ((owner != null) && owner.folder().equals(row.folder())) {
                found.add(view);
            }
        }
        return found;
    }

    private static String stateName(Activity.State state) {
        return switch (state) {
            case IDLE -> "idle";
            case WORKING -> "working";
            case BLOCKED -> "needs-you";
            case DONE -> "finished";
            case EXITED -> "ended";
        };
    }

    private String createWorktree(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var name = required(arguments, "name");
        if (!NewWorktreeForm.isBranchName(name)) {
            throw new ToolException("\"" + name + "\" cannot be a git branch's name.");
        }
        var repo = repository(context);
        var reading = reading(repo);
        var folder = reading.repository().resolveSibling(reading.repository().getFileName() + "-worktrees")
            .resolve(name.replaceAll("[^A-Za-z0-9._-]+", "-"));
        if (isUsed(folder)) {
            throw new ToolException(folder + " is not empty: choose another name.");
        }
        boolean existing;
        String from;
        try {
            var branch = repo.branches().stream().filter(each -> !each.isRemote() && each.name().equals(name)).findFirst().orElse(null);
            if ((branch != null) && (branch.worktree() != null)) {
                throw new ToolException(name + " is checked out in " + branch.worktree() + " already.");
            }
            existing = branch != null;
            from = JsonData.string(arguments, "from", "").strip();
            if (from.isEmpty()) {
                var status = repo.status();
                from = (status.branch() == null) ? "HEAD" : status.branch();
            }
            Files.createDirectories(folder.getParent());
            repo.addWorktree(folder, name, !existing, existing ? null : from);
        } catch (IOException e) {
            throw new ToolException("Cannot create the worktree: " + e.getMessage());
        }
        var agent = JsonData.string(arguments, "agent", "").strip();
        var command = commandLine(agent, JsonData.string(arguments, "prompt", ""));
        var resume = JsonData.string(arguments, "resume", WorktreesPanel.resumeFor(agent)).strip();
        var request = new NewWorktreeForm.Request(name, folder, existing ? "" : from, existing, command, resume);
        var view = onEdt(() -> {
            var started = context.window().worktreesPanel().adopt(request, false);
            if (started != null) {
                subagents.add(started);
            }
            context.window().gitActions().controller().refresh();
            return started;
        });
        if (!command.isEmpty() && (view == null)) {
            throw new ToolException("The worktree " + folder + " was made, but its agent could not start.");
        }
        return text(map(
            "worktree", name,
            "folder", folder.toString(),
            "branch", name,
            "base", existing ? "" : from,
            "terminal", (view == null) ? null : view.id(),
            "note", existing ? "the existing branch was checked out" : "a new branch from " + from
        ));
    }

    /**
     * An agent's command with its prompt as its first argument, quoted for the shell.
     */
    private static String commandLine(String agent, String prompt) {
        if (agent.isEmpty()) {
            return "";
        }
        return prompt.isBlank() ? agent : agent + " " + TerminalPanel.quoted(prompt);
    }

    private static boolean isUsed(Path where) {
        if (!Files.exists(where)) {
            return false;
        }
        if (!Files.isDirectory(where)) {
            return true;
        }
        try (var entries = Files.list(where)) {
            return entries.findAny().isPresent();
        } catch (IOException _) {
            return true;
        }
    }

    private String runAgent(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var reading = reading(repository(context));
        var row = worktree(context, reading.rows(), arguments, false);
        if (!Files.isDirectory(row.folder())) {
            throw new ToolException("The worktree's folder " + row.folder() + " is gone.");
        }
        var agent = required(arguments, "agent");
        var command = commandLine(agent, JsonData.string(arguments, "prompt", ""));
        var resume = JsonData.string(arguments, "resume", WorktreesPanel.resumeFor(agent)).strip();
        var view = onEdt(() -> {
            var started = context.window().worktreesPanel().runAgent(row.folder(), command, resume, false);
            if (started != null) {
                subagents.add(started);
            }
            return started;
        });
        if (view == null) {
            throw new ToolException("The agent could not start.");
        }
        return text(map("worktree", row.name(), "terminal", view.id()));
    }

    private String listTerminals(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var rows = reading(repository(context)).rows();
        return onEdt(() -> {
            var items = new ArrayList<Object>();
            for (var window : IdeFrame.windows()) {
                var panel = window.terminalPanel();
                for (var view : panel.views()) {
                    var owner = ownerOf(rows, view.folder());
                    var state = view.state();
                    items.add(map(
                        "id", view.id(),
                        "name", panel.nameOf(view),
                        "worktree", (owner == null) ? null : owner.name(),
                        "folder", view.folder().toString(),
                        "state", stateName(state),
                        "says", view.activity().detail(),
                        "exit_code", view.activity().exitCode(),
                        "agent", !window.worktreesPanel().againFor(view).isEmpty() || subagents.contains(view),
                        "yours", view == context.terminal()
                    ));
                }
            }
            return text(items);
        });
    }

    /**
     * The terminal an argument names: by its id, else the agent's tab of the worktree of that name, else that
     * worktree's terminal most in need of the user.
     */
    private TerminalView terminal(Context context, String named) throws ToolException {
        var rows = reading(repository(context)).rows();
        var found = onEdt(() -> {
            for (var view : IdeFrame.terminalsEverywhere()) {
                if (view.id().equals(named)) {
                    return view;
                }
            }
            for (var row : rows) {
                if (row.name().equals(named) || named.equals(row.branch())) {
                    var agent = context.window().worktreesPanel().agentTabOf(row.folder());
                    if (agent != null) {
                        return agent;
                    }
                    TerminalView best = null;
                    for (var view : terminalsIn(rows, row)) {
                        if ((best == null) || subagents.contains(view)) {
                            best = view;
                        }
                    }
                    return best;
                }
            }
            return null;
        });
        if (found == null) {
            throw new ToolException("No terminal " + named + ": list_terminals says which there are.");
        }
        return found;
    }

    private String readTerminal(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var view = terminal(context, required(arguments, "terminal"));
        var count = Math.clamp(JsonData.integer(arguments, "lines", 80), 1, 2000);
        return onEdt(() -> {
            var lines = new ArrayList<String>();
            var terminal = view.terminal();
            for (var row = 0; row < terminal.scrollbackSize(); row++) {
                lines.add(terminal.scrollbackLine(row).text().stripTrailing());
            }
            for (var row = 0; row < terminal.rows(); row++) {
                lines.add(terminal.line(row).text().stripTrailing());
            }
            while (!lines.isEmpty() && lines.getLast().isEmpty()) {
                lines.removeLast();
            }
            var shown = String.join("\n", lines.subList(Math.max(0, lines.size() - count), lines.size()));
            var state = TerminalPanel.describe(view, view.state());
            return "[" + view.name() + ": " + state + "]\n" + tail(shown);
        });
    }

    private String sendToTerminal(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var view = terminal(context, required(arguments, "terminal"));
        if (view == context.terminal()) {
            throw new ToolException("That is your own terminal.");
        }
        var typed = JsonData.string(arguments, "text", "");
        var enter = JsonData.bool(arguments, "enter", true);
        onEdt(() -> {
            if (view.session().isEnded()) {
                throw new ToolException("Its program has ended.");
            }
            view.typeText(typed, enter);
            return null;
        });
        return "Typed into " + view.name() + (enter ? ", then Enter." : ".");
    }

    private String waitForTerminals(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var views = new ArrayList<TerminalView>();
        for (var named : JsonData.list(arguments, "terminals")) {
            if (named instanceof JsonString text) {
                views.add(terminal(context, text.asString()));
            }
        }
        if (views.isEmpty()) {
            views.addAll(onEdt(() -> subagents.stream().filter(view -> view.session() != null).toList()));
            views.remove(context.terminal());
        }
        if (views.isEmpty()) {
            throw new ToolException("There is no agent's terminal to wait for: name the terminals.");
        }
        var seconds = Math.clamp(JsonData.integer(arguments, "timeout_seconds", 300), 1, LONGEST_WAIT_SECONDS);
        var deadline = System.currentTimeMillis() + (seconds * 1000L);
        var worked = new HashSet<TerminalView>();
        var ready = new ArrayList<TerminalView>();
        while (true) {
            ready.clear();
            onEdt(() -> {
                for (var view : views) {
                    var state = view.state();
                    if (state == Activity.State.WORKING) {
                        worked.add(view);
                    }
                    var closed = !IdeFrame.terminalsEverywhere().contains(view);
                    var attention = (state == Activity.State.BLOCKED) || (state == Activity.State.DONE) || (state == Activity.State.EXITED);
                    if (closed || attention || ((state == Activity.State.IDLE) && worked.contains(view))) {
                        ready.add(view);
                    }
                }
                return null;
            });
            if (!ready.isEmpty() || (System.currentTimeMillis() >= deadline)) {
                break;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        var timedOut = ready.isEmpty();
        return onEdt(() -> {
            var items = new ArrayList<Object>();
            for (var view : views) {
                var closed = !IdeFrame.terminalsEverywhere().contains(view);
                items.add(map(
                    "id", view.id(),
                    "name", view.name(),
                    "state", closed ? "closed" : stateName(view.state()),
                    "says", view.activity().detail(),
                    "needs_attention", ready.contains(view)
                ));
            }
            return text(map("timed_out", timedOut, "terminals", items));
        });
    }

    private String worktreeChanges(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var repo = repository(context);
        var reading = reading(repo);
        var row = worktree(context, reading.rows(), arguments, true);
        try {
            var worktree = repo.at(row.folder());
            var from = row.base().isBlank() ? "HEAD" : worktree.mergeBase(row.base(), "HEAD");
            var commits = row.base().isBlank() ? 0 : worktree.commitsBetween(row.base(), "HEAD");
            var files = worktree.changesSince(from);
            var listed = new ArrayList<Object>();
            for (var file : files) {
                listed.add(map("status", String.valueOf(file.status()), "path", file.path(), "was", file.oldPath()));
            }
            var answer = new StringBuilder(text(map(
                "worktree", row.name(),
                "branch", row.branch(),
                "base", row.base(),
                "commits_since_base", commits,
                "files", listed
            )));
            if (JsonData.bool(arguments, "diff", false)) {
                var patch = worktree.patchSince(from);
                if (!patch.isBlank()) {
                    answer.append("\n\n").append(patch.strip());
                }
                var tracked = worktree.changes(from, null).stream().map(ChangedFile::path).collect(Collectors.toSet());
                for (var file : files) {
                    if (!tracked.contains(file.path())) {
                        answer.append("\n\n--- new file ").append(file.path()).append(" ---\n");
                        answer.append(readText(row.folder().resolve(file.path())));
                    }
                }
            }
            return tail(answer.toString());
        } catch (GitException e) {
            throw new ToolException("Cannot read its changes: " + e.getMessage());
        }
    }

    private static String readText(Path file) {
        try {
            if (Files.size(file) > MOST_TEXT) {
                return "(" + Files.size(file) + " bytes, not shown)";
            }
            return Files.readString(file);
        } catch (IOException | RuntimeException e) {
            return "(not text: " + e.getMessage() + ")";
        }
    }

    private String commit(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var repo = repository(context);
        var rows = reading(repo).rows();
        var row = worktree(context, rows, arguments, true);
        ownOnly(context, rows, row);
        var message = required(arguments, "message");
        try {
            var worktree = repo.at(row.folder());
            if (worktree.status().isClean()) {
                throw new ToolException(row.name() + " has nothing to commit.");
            }
            worktree.stageAll();
            var id = worktree.commit(message, false);
            refreshed(context);
            return "Committed " + id + " on " + row.branch() + " in " + row.name() + ".";
        } catch (GitException e) {
            throw new ToolException("Cannot commit: " + e.getMessage());
        }
    }

    private static void refreshed(Context context) throws ToolException {
        onEdt(() -> {
            context.window().gitActions().controller().refresh();
            context.window().worktreesPanel().refresh();
            return null;
        });
    }

    private String mergeWorktree(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var repo = repository(context);
        var reading = reading(repo);
        var row = worktree(context, reading.rows(), arguments, false);
        if (row.branch() == null) {
            throw new ToolException(row.name() + " is on no branch (detached).");
        }
        var counts = reading.counts().get(row.folder());
        if ((counts != null) && (counts.uncommitted() > 0)) {
            throw new ToolException(row.name() + " has " + GitActions.count(counts.uncommitted(), "file")
                + " not committed, which a merge leaves out: commit them first.");
        }
        var unsaved = onEdt(() -> context.window().openTabs().stream().anyMatch(tab -> tab.document().isModified()));
        if (unsaved) {
            throw new ToolException("The window has files changed but not saved: ask the user to save them first.");
        }
        String into;
        try {
            var status = repo.status();
            into = status.headName();
        } catch (GitException e) {
            throw new ToolException("Cannot read the window's branch: " + e.getMessage());
        }
        if (repo.workTree().toAbsolutePath().normalize().equals(row.folder())) {
            throw new ToolException("Your window is on " + row.branch() + " itself.");
        }
        ask(context, "Merge " + row.branch() + " into " + into + "?");
        try {
            var outcome = repo.merge(row.branch(), MergeMode.DEFAULT);
            refreshed(context);
            if (outcome.conflicted()) {
                var conflicts = repo.status().conflicts().stream().map(file -> file.path()).toList();
                onEdt(() -> {
                    context.window().gitActions().showConflicts();
                    return null;
                });
                return "The merge stopped on conflicts, shown to the user in decaf4j's merge window: " + String.join(", ", conflicts)
                    + ". Resolve them in the files and commit, or ask the user to.";
            }
            return "Merged " + row.branch() + " into " + into + ".\n" + outcome.output().strip();
        } catch (GitException e) {
            throw new ToolException("The merge failed: " + e.getMessage());
        }
    }

    private String createPullRequest(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var repo = repository(context);
        var row = worktree(context, reading(repo).rows(), arguments, false);
        if (row.branch() == null) {
            throw new ToolException(row.name() + " is on no branch (detached).");
        }
        var title = required(arguments, "title");
        var base = JsonData.string(arguments, "base", row.base()).strip();
        ask(context, "Push " + row.branch() + " and open a pull request into " + (base.isEmpty() ? "the default branch" : base)
            + ", titled \"" + title + "\"?");
        try {
            var github = onEdt(() -> context.window().gitActions().controller().github());
            var body = JsonData.string(arguments, "body", "");
            var url = github.create(repo.at(row.folder()), title, body, base, JsonData.bool(arguments, "draft", false));
            refreshed(context);
            return "Opened " + url;
        } catch (GitException e) {
            throw new ToolException("Cannot open the pull request: " + e.getMessage());
        }
    }

    private String removeWorktree(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var repo = repository(context);
        var reading = reading(repo);
        var row = worktree(context, reading.rows(), arguments, false);
        if (row.isMain()) {
            throw new ToolException("The main worktree holds the repository and cannot be removed.");
        }
        if (context.terminal().folder().toAbsolutePath().normalize().startsWith(row.folder())) {
            throw new ToolException("You run in that worktree.");
        }
        var discard = JsonData.bool(arguments, "discard_changes", false);
        var alsoBranch = JsonData.bool(arguments, "delete_branch", false) && (row.branch() != null);
        var counts = reading.counts().get(row.folder());
        if (!discard && (counts != null) && (counts.uncommitted() > 0)) {
            throw new ToolException(row.name() + " has " + GitActions.count(counts.uncommitted(), "file")
                + " not committed: commit them, or remove it with discard_changes.");
        }
        ask(context, "Delete the worktree " + row.folder() + (alsoBranch ? " and its branch " + row.branch() : "")
            + (discard ? ", discarding its changes not committed" : "") + "?");
        onEdt(() -> {
            IdeFrame.closeTerminalsUnder(row.folder());
            IdeFrame.closeWindowsUnder(row.folder());
            return null;
        });
        try {
            if (Files.isDirectory(row.folder())) {
                repo.removeWorktree(row.folder(), discard);
            } else {
                repo.pruneWorktrees();
            }
            if (alsoBranch) {
                repo.deleteBranch(row.branch(), true);
            }
        } catch (GitException e) {
            throw new ToolException("Cannot remove it: " + e.getMessage());
        }
        onEdt(() -> {
            context.window().worktreesPanel().forget(row.folder());
            context.window().gitActions().controller().refresh();
            return null;
        });
        return "Removed " + row.name() + (alsoBranch ? " and its branch." : "; its branch " + row.branch() + " is kept.");
    }

    // The editor.

    private static Path path(Context context, JsonValue arguments) throws ToolException {
        var named = required(arguments, "path");
        try {
            var given = Path.of(named);
            if (given.isAbsolute()) {
                return given.normalize();
            }
            var from = onEdt(() -> TerminalPanel.currentFolder(context.terminal()));
            return from.resolve(given).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new ToolException(named + " is not a path.");
        }
    }

    private String openFile(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var file = path(context, arguments);
        if (!Files.isRegularFile(file)) {
            throw new ToolException("No file " + file);
        }
        var line = JsonData.integer(arguments, "line", 0);
        var column = JsonData.integer(arguments, "column", 1);
        return onEdt(() -> {
            var tab = context.window().openFile(file);
            if (tab == null) {
                throw new ToolException("Cannot open " + file);
            }
            if (line > 0) {
                tab.editor().moveCaretTo(new Pos(line - 1, Math.max(0, column - 1)));
            }
            return "Opened " + file + ((line > 0) ? " at line " + line : "") + ".";
        });
    }

    private String editorState(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        return onEdt(() -> {
            var window = context.window();
            var active = window.activeTab();
            var open = new ArrayList<Object>();
            for (var tab : window.openTabs()) {
                open.add(map("path", tab.path().toString(), "unsaved", tab.document().isModified()));
            }
            Object chosen = null;
            if (active != null) {
                var editor = active.editor();
                var caret = editor.caret();
                var selected = editor.hasSelection() ? active.document().text(editor.selectionStart(), editor.selectionEnd()) : "";
                chosen = map(
                    "path", active.path().toString(),
                    "line", caret.line() + 1,
                    "column", caret.column() + 1,
                    "selection", tail(selected)
                );
            }
            var root = window.project().root();
            return text(map("project", (root == null) ? null : root.toString(), "active", chosen, "open", open));
        });
    }

    private String problems(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var tabs = new ArrayList<EditorTab>();
        if (JsonData.member(arguments, "path") != null) {
            var file = path(context, arguments);
            if (!file.toString().endsWith(".java")) {
                throw new ToolException("decaf4j analyses Java files only.");
            }
            if (!Files.isRegularFile(file)) {
                throw new ToolException("No file " + file);
            }
            var tab = onEdt(() -> {
                var opened = context.window().openInBackground(file);
                if (opened != null) {
                    context.window().analyzeTab(opened);
                }
                return opened;
            });
            if (tab == null) {
                throw new ToolException("Cannot open " + file);
            }
            tabs.add(tab);
        } else {
            tabs.addAll(onEdt(() -> context.window().openTabs().stream().filter(tab -> tab.path().toString().endsWith(".java")).toList()));
        }
        var deadline = System.currentTimeMillis() + 30_000;
        var items = new ArrayList<Object>();
        for (var tab : tabs) {
            FileAnalysis analysis = null;
            while ((analysis == null) && (System.currentTimeMillis() < deadline)) {
                analysis = onEdt(tab::lastAnalysis);
                if (analysis == null) {
                    pause(200);
                }
            }
            if (analysis == null) {
                items.add(map("path", tab.path().toString(), "problem", "not analysed yet"));
                continue;
            }
            for (var problem : analysis.problems()) {
                items.add(map(
                    "path", tab.path().toString(),
                    "line", problem.start().line() + 1,
                    "column", problem.start().column() + 1,
                    "severity", problem.error() ? "error" : "warning",
                    "message", problem.message()
                ));
            }
        }
        return items.isEmpty() ? "No problems." : text(items);
    }

    private String showDiff(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var file = path(context, arguments);
        var revision = JsonData.string(arguments, "revision", "HEAD").strip();
        var repo = repository(context);
        var rows = reading(repo).rows();
        var row = ownerOf(rows, file);
        if (row == null) {
            throw new ToolException(file + " is in no worktree of the repository.");
        }
        var relative = row.folder().relativize(file).toString().replace('\\', '/');
        Repository worktree;
        try {
            worktree = repo.at(row.folder());
        } catch (GitException e) {
            throw new ToolException("Cannot read its worktree: " + e.getMessage());
        }
        onEdt(() -> {
            var changed = new ChangedFile('M', relative, null);
            context.window().gitActions().showFileDiff(worktree, List.of(changed), changed, revision, null, revision, "Working tree");
            return null;
        });
        return "Showing " + relative + " against " + revision + " in decaf4j's diff window.";
    }

    // Running.

    private String listRunConfigurations(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        return onEdt(() -> {
            var configurations = context.window().runController().configurations();
            var items = new ArrayList<Object>();
            for (var each : configurations.list()) {
                items.add(map("name", each.name(), "kind", each.kind().label(), "chosen", each.name().equals(configurations.selected())));
            }
            return items.isEmpty() ? "The project has no run configurations." : text(items);
        });
    }

    private String runConfiguration(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var name = required(arguments, "name");
        var run = onEdt(() -> {
            var runs = context.window().runController();
            var configuration = runs.configurations().find(name);
            if (configuration == null) {
                throw new ToolException("No run configuration " + name + ": list_run_configurations says which there are.");
            }
            return runs.run(configuration);
        });
        if (run == null) {
            throw new ToolException("It could not start.");
        }
        if (!JsonData.bool(arguments, "wait", true)) {
            return "Started run " + run.id() + " of " + name + ".";
        }
        var seconds = Math.clamp(JsonData.integer(arguments, "timeout_seconds", 300), 1, LONGEST_WAIT_SECONDS);
        var deadline = System.currentTimeMillis() + (seconds * 1000L);
        while (run.isRunning() && (System.currentTimeMillis() < deadline)) {
            pause(200);
        }
        return describeRun(run);
    }

    private static String describeRun(RunController.Run run) {
        String written;
        synchronized (OUTPUTS) {
            var kept = OUTPUTS.get(run);
            written = (kept == null) ? "" : kept.toString();
        }
        var state = run.isRunning() ? "still running" : "ended with exit code " + run.exitCode();
        return "Run " + run.id() + " of " + run.configuration().name() + ": " + state + ".\n" + tail(written);
    }

    private RunController.Run findRun(JsonValue arguments) throws ToolException {
        var id = JsonData.integer(arguments, "run", -1);
        synchronized (OUTPUTS) {
            RunController.Run latest = null;
            for (var run : OUTPUTS.keySet()) {
                if (run.id() == id) {
                    return run;
                }
                if ((latest == null) || (run.id() > latest.id())) {
                    latest = run;
                }
            }
            if ((id < 0) && (latest != null)) {
                return latest;
            }
        }
        throw new ToolException((id < 0) ? "Nothing has run yet." : "No run " + id + ".");
    }

    private String runOutput(Caller caller, JsonValue arguments) throws ToolException {
        context(caller);
        return describeRun(findRun(arguments));
    }

    private String stopRun(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var run = findRun(arguments);
        onEdt(() -> {
            context.window().runController().stop(run);
            return null;
        });
        return "Stopping run " + run.id() + ".";
    }

    // Git.

    private String gitStatus(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var repo = repository(context);
        var row = worktree(context, reading(repo).rows(), arguments, true);
        try {
            var status = repo.at(row.folder()).status();
            var files = new ArrayList<Object>();
            for (var file : status.files()) {
                files.add(map(
                    "path", file.path(),
                    "staged", String.valueOf(file.staged()),
                    "unstaged", String.valueOf(file.unstaged()),
                    "kind", file.kind().name().toLowerCase(Locale.ROOT)
                ));
            }
            return text(map(
                "worktree", row.name(),
                "branch", status.headName(),
                "upstream", status.upstream(),
                "ahead", status.ahead(),
                "behind", status.behind(),
                "operation", (status.operation() == null) ? null : status.operation().toString(),
                "files", files
            ));
        } catch (GitException e) {
            throw new ToolException("Cannot read its status: " + e.getMessage());
        }
    }

    private String gitLog(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var repo = repository(context);
        var row = worktree(context, reading(repo).rows(), arguments, true);
        var revision = JsonData.string(arguments, "revision", "HEAD").strip();
        var count = Math.clamp(JsonData.integer(arguments, "count", 20), 1, 500);
        try {
            var items = new ArrayList<Object>();
            for (var commit : repo.at(row.folder()).log(List.of(revision), count, null)) {
                items.add(map(
                    "id", commit.shortId(),
                    "subject", commit.subject(),
                    "author", commit.author(),
                    "time", commit.time().toString(),
                    "refs", commit.refs()
                ));
            }
            return text(items);
        } catch (GitException e) {
            throw new ToolException("Cannot read the log: " + e.getMessage());
        }
    }

    private String gitBranches(Caller caller, JsonValue arguments) throws ToolException {
        var repo = repository(context(caller));
        try {
            var items = new ArrayList<Object>();
            for (var branch : repo.branches()) {
                items.add(map(
                    "name", branch.name(),
                    "remote", branch.isRemote(),
                    "current", branch.current(),
                    "upstream", branch.upstream(),
                    "ahead", branch.ahead(),
                    "behind", branch.behind(),
                    "worktree", branch.worktree(),
                    "subject", branch.subject()
                ));
            }
            return text(items);
        } catch (GitException e) {
            throw new ToolException("Cannot read the branches: " + e.getMessage());
        }
    }

    private String gitPush(Caller caller, JsonValue arguments) throws ToolException {
        var context = context(caller);
        var repo = repository(context);
        var row = worktree(context, reading(repo).rows(), arguments, true);
        if (row.branch() == null) {
            throw new ToolException(row.name() + " is on no branch (detached).");
        }
        ask(context, "Push " + row.branch() + " from " + row.name() + "?");
        try {
            var said = repo.at(row.folder()).push(false);
            refreshed(context);
            return "Pushed " + row.branch() + ".\n" + said.strip();
        } catch (GitException e) {
            throw new ToolException("The push failed: " + e.getMessage());
        }
    }

    // Helpers.

    /**
     * Asks the user, in the caller's window, whether an agent may go ahead; refuses the call when they say no.
     */
    private static void ask(Context context, String question) throws ToolException {
        var who = onEdt(() -> context.window().terminalPanel().nameOf(context.terminal()));
        var full = "The agent in the terminal \"" + who + "\" asks:\n\n" + question;
        var allowed = onEdt(() -> {
            if (answers != null) {
                return answers.test(full);
            }
            var choice = JOptionPane.showOptionDialog(
                context.window(),
                full,
                "Agent Asks",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE,
                null,
                new Object[] {"Allow", "Deny"},
                "Deny"
            );
            return choice == 0;
        });
        if (!allowed) {
            throw new ToolException("The user said no.");
        }
    }

    private static String required(JsonValue arguments, String name) throws ToolException {
        var value = JsonData.string(arguments, name, "").strip();
        if (value.isEmpty()) {
            throw new ToolException("Give " + name + ".");
        }
        return value;
    }

    private static void pause(long millis) throws ToolException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            throw new ToolException("Interrupted.");
        }
    }

    /**
     * The end of a long text, at most {@link #MOST_TEXT} characters, saying what was left out.
     */
    private static String tail(String text) {
        if (text.length() <= MOST_TEXT) {
            return text;
        }
        return "(" + (text.length() - MOST_TEXT) + " characters before this left out)\n" + text.substring(text.length() - MOST_TEXT);
    }

    /**
     * Work done on the event dispatch thread, which may refuse.
     */
    @FunctionalInterface
    private interface EdtWork<T> {
        T get() throws ToolException;
    }

    private static <T> T onEdt(EdtWork<T> work) throws ToolException {
        if (SwingUtilities.isEventDispatchThread()) {
            return work.get();
        }
        var result = new AtomicReference<T>();
        var failure = new AtomicReference<Exception>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    result.set(work.get());
                } catch (ToolException | RuntimeException e) {
                    failure.set(e);
                }
            });
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            throw new ToolException("Interrupted.");
        } catch (InvocationTargetException e) {
            throw new ToolException(String.valueOf(e.getCause()));
        }
        if (failure.get() instanceof ToolException refused) {
            throw refused;
        }
        if (failure.get() != null) {
            throw new ToolException(failure.get().toString());
        }
        return result.get();
    }

    /**
     * A map of names and values, in order, for {@link #text}; a null value is left out.
     */
    private static Map<String, Object> map(Object... namesAndValues) {
        var map = new LinkedHashMap<String, Object>();
        for (var i = 0; i < namesAndValues.length; i += 2) {
            if (namesAndValues[i + 1] != null) {
                map.put((String) namesAndValues[i], namesAndValues[i + 1]);
            }
        }
        return map;
    }

    /**
     * Maps, lists, text, numbers and truth values as JSON on one line, for the agent to read.
     */
    private static String text(Object value) {
        return JsonData.compact(json(value));
    }

    private static JsonValue json(Object value) {
        return switch (value) {
            case JsonValue already -> already;
            case String text -> JsonString.of(text);
            case Boolean truth -> JsonBoolean.of(truth);
            case Integer number -> JsonNumber.of(number);
            case Long number -> JsonNumber.of(number);
            case Map<?, ?> map -> {
                var members = new LinkedHashMap<String, JsonValue>();
                for (var entry : map.entrySet()) {
                    members.put(String.valueOf(entry.getKey()), json(entry.getValue()));
                }
                yield JsonObject.of(members);
            }
            case List<?> list -> JsonArray.of(list.stream().map(AgentTools::json).toList());
            default -> JsonString.of(String.valueOf(value));
        };
    }
}
