package decaf4j.git;

import decaf4j.models.JsonData;
import decaf4j.process.Processes;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jdk.incubator.json.JsonValue;

/**
 * Pull requests, through GitHub's {@code gh} command-line tool, which keeps the user's login. Pull requests are not
 * part of git: they live on GitHub, so this talks to GitHub, while their commits are fetched with git.
 */
public value class GitHub {

    /**
     * How a pull request's commits go into its base branch.
     */
    public enum MergeMethod {
        MERGE("Create a merge commit"),
        SQUASH("Squash and merge"),
        REBASE("Rebase and merge");

        private final String description;

        MergeMethod(String description) {
            this.description = description;
        }

        @Override
        public String toString() {
            return description;
        }
    }

    /**
     * A pull request's changes: the commit its branch started from on the base branch, its newest commit, and the
     * files that differ between them, as GitHub's "Files changed" shows them.
     */
    public value record Changes(PullRequest pullRequest, String base, String head, List<ChangedFile> files) {
    }

    private static final String FIELDS = "number,title,author,headRefName,baseRefName,isDraft,state,url,isCrossRepository";

    private final String executable;
    private final Map<String, String> environment;

    public GitHub(String executable, Map<String, String> environment) {
        this.executable = executable;
        this.environment = Map.copyOf(environment);
    }

    /**
     * The gh on the PATH, or the one named by the {@code DECAF4J_GH} environment variable.
     */
    public static GitHub system() {
        var named = System.getenv("DECAF4J_GH");
        return new GitHub(((named == null) || named.isBlank()) ? "gh" : named, Map.of());
    }

    /**
     * Throws a readable error when gh is not installed or not logged in.
     */
    public void requireAvailable(Repository repository) throws GitException {
        var version = run(repository, "--version");
        if (!version.ok()) {
            var problem = GitException.of(version).getMessage();
            throw new GitException("Pull requests need GitHub's gh tool (https://cli.github.com): " + problem, version);
        }
        var auth = run(repository, "auth", "status");
        if (!auth.ok()) {
            throw new GitException("gh is not logged in to GitHub: run 'gh auth login' in a terminal", auth);
        }
    }

    /**
     * The repository's pull requests in a state: "open", "closed", "merged" or "all".
     */
    public List<PullRequest> list(Repository repository, String state) throws GitException {
        var result = check(repository, "pr", "list", "--state", state, "--limit", "200", "--json", FIELDS);
        var pulls = new ArrayList<PullRequest>();
        for (var item : JsonData.items(json(result.out()))) {
            pulls.add(pullRequest(item));
        }
        return pulls;
    }

    public PullRequest view(Repository repository, int number) throws GitException {
        return pullRequest(json(check(repository, "pr", "view", Integer.toString(number), "--json", FIELDS).out()));
    }

    /**
     * Checks out a pull request's branch locally, as gh names it.
     */
    public void checkout(Repository repository, PullRequest pullRequest) throws GitException {
        check(repository, "pr", "checkout", Integer.toString(pullRequest.number()));
    }

    /**
     * Opens a pull request from the current branch into {@code base}, pushing the branch first. Returns its URL.
     */
    public String create(Repository repository, String title, String body, String base, boolean draft) throws GitException {
        var status = repository.status();
        if (status.branch() == null) {
            throw new GitException("HEAD is detached: check out the branch to open a pull request from", null);
        }
        repository.push(false);
        var args = new ArrayList<>(List.of("pr", "create", "--title", title, "--body", body, "--head", status.branch()));
        if ((base != null) && !base.isBlank()) {
            args.addAll(List.of("--base", base));
        }
        if (draft) {
            args.add("--draft");
        }
        var lines = check(repository, args.toArray(String[]::new)).out().strip().lines().toList();
        return lines.isEmpty() ? "" : lines.getLast();
    }

    /**
     * Merges a pull request on GitHub, deleting its branch afterwards if asked.
     */
    public String merge(Repository repository, PullRequest pullRequest, MergeMethod method, boolean deleteBranch) throws GitException {
        var args = new ArrayList<>(List.of("pr", "merge", Integer.toString(pullRequest.number())));
        args.add("--" + method.name().toLowerCase(Locale.ROOT));
        if (deleteBranch) {
            args.add("--delete-branch");
        }
        var result = check(repository, args.toArray(String[]::new));
        return (result.out() + "\n" + result.errors()).strip();
    }

    /**
     * Fetches a pull request's commits and its base branch from the base repository, and lists the files it changes.
     * Works for pull requests from forks too, since GitHub keeps every pull request's commits under
     * {@code refs/pull/N/head} in the base repository.
     */
    public Changes changes(Repository repository, PullRequest pullRequest) throws GitException {
        var remote = remoteFor(repository, pullRequest);
        var base = repository.fetchRef(remote, "refs/heads/" + pullRequest.base());
        var head = repository.fetchRef(remote, "refs/pull/" + pullRequest.number() + "/head");
        var start = repository.mergeBase(base, head);
        return new Changes(pullRequest, start, head, repository.changes(start, head));
    }

    /**
     * The remote whose URL is the pull request's repository ("github.com/owner/name"), else the default remote.
     */
    static String remoteFor(Repository repository, PullRequest pullRequest) throws GitException {
        var url = pullRequest.url();
        var marker = "/pull/";
        if ((url != null) && url.contains(marker)) {
            var slug = url.substring(0, url.indexOf(marker));
            slug = slug.substring(slug.indexOf("://") + 3);
            slug = slug.substring(slug.indexOf('/') + 1).toLowerCase(Locale.ROOT);
            for (var remote : repository.remotes()) {
                var remoteUrl = repository.remoteUrl(remote).toLowerCase(Locale.ROOT);
                if (remoteUrl.endsWith(".git")) {
                    remoteUrl = remoteUrl.substring(0, remoteUrl.length() - 4);
                }
                if (remoteUrl.endsWith("/" + slug) || remoteUrl.endsWith(":" + slug)) {
                    return remote;
                }
            }
        }
        var remote = repository.defaultRemote();
        if (remote == null) {
            throw new GitException("The repository has no remote to fetch the pull request from", null);
        }
        return remote;
    }

    /**
     * A pull request from what {@code gh --json} prints for one; a field that is missing, as an older gh may leave one
     * out, reads as null, false or 0.
     */
    private static PullRequest pullRequest(JsonValue item) {
        return new PullRequest(
            JsonData.integer(item, "number", 0),
            JsonData.string(item, "title", null),
            JsonData.string(JsonData.member(item, "author"), "login", null),
            JsonData.string(item, "headRefName", null),
            JsonData.string(item, "baseRefName", null),
            JsonData.bool(item, "isDraft", false),
            JsonData.string(item, "state", null),
            JsonData.string(item, "url", null),
            JsonData.bool(item, "isCrossRepository", false)
        );
    }

    /**
     * What gh printed, as JSON. Throws when it is not JSON, which gh prints for --json.
     */
    private static JsonValue json(String output) throws GitException {
        try {
            return JsonData.parse(output);
        } catch (IllegalArgumentException e) {
            throw new GitException("gh printed something that is not JSON: " + e.getMessage(), null);
        }
    }

    private Git.Result check(Repository repository, String... args) throws GitException {
        return Git.checked(run(repository, args));
    }

    private Git.Result run(Repository repository, String... args) throws GitException {
        var command = new ArrayList<String>();
        command.add(executable);
        command.addAll(List.of(args));
        var shown = new ArrayList<String>();
        shown.add("gh");
        shown.addAll(List.of(args));
        var env = new HashMap<String, String>();
        env.put("GH_PROMPT_DISABLED", "1");
        env.put("GH_NO_UPDATE_NOTIFIER", "1");
        env.put("GH_PAGER", "cat");
        env.put("NO_COLOR", "1");
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GIT_EDITOR", "true");
        env.putAll(environment);
        var name = String.join(" ", shown);
        try {
            var result = Processes.run(name, command, repository.workTree(), null, Git.NETWORK_TIMEOUT, env, null);
            return new Git.Result(List.copyOf(shown), result.exitCode(), result.output(), result.errors());
        } catch (IOException e) {
            throw new GitException(e.getMessage(), null);
        }
    }
}
