package decaf4j.models;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The {@code .decaf4j} folder decaf4j keeps in each project it opens, as IntelliJ IDEA keeps {@code .idea}: the
 * project's settings ({@code project.json}), its run configurations, its breakpoints and the files it has open
 * ({@code workspace.json}), each a JSON file. It is created when the project is opened, with a {@code .gitignore} that
 * leaves the breakpoints and the open files, which are one person's, out of version control; the rest can be shared
 * with the project.
 */
public final class ProjectFolder {

    public static final String NAME = ".decaf4j";

    private static final String GITIGNORE = """
        # Written by decaf4j. Breakpoints, open files, database connections, consoles, query history, worktrees and
        # terminals are one person's; the other files can be shared with the project.
        /breakpoints.json
        /workspace.json
        /databases.json
        /database-history.json
        /consoles/
        /worktrees.json
        /terminals.json
        """;

    /**
     * The {@code .gitignore} files earlier decaf4j versions wrote, before they kept the open files, before the database
     * client, before agents, before terminals and before worktrees; they are replaced by the one above.
     */
    private static final List<String> EARLIER_GITIGNORES = List.of(
        """
        # Written by decaf4j. Breakpoints are one person's; the other files can be shared with the project.
        /breakpoints.json
        """,
        """
        # Written by decaf4j. Breakpoints and open files are one person's; the other files can be shared with the project.
        /breakpoints.json
        /workspace.json
        """,
        """
        # Written by decaf4j. Breakpoints, open files, database connections, consoles and query history are one person's;
        # the other files can be shared with the project.
        /breakpoints.json
        /workspace.json
        /databases.json
        /database-history.json
        /consoles/
        """,
        """
        # Written by decaf4j. Breakpoints, open files, database connections, consoles, query history and agents are one
        # person's; the other files can be shared with the project.
        /breakpoints.json
        /workspace.json
        /databases.json
        /database-history.json
        /consoles/
        /agents.json
        """,
        """
        # Written by decaf4j. Breakpoints, open files, database connections, consoles, query history, agents and terminals
        # are one person's; the other files can be shared with the project.
        /breakpoints.json
        /workspace.json
        /databases.json
        /database-history.json
        /consoles/
        /agents.json
        /terminals.json
        """
    );

    private ProjectFolder() {
    }

    /**
     * The {@code .decaf4j} folder of a project, which may not exist yet.
     */
    public static Path of(Path project) {
        return project.resolve(NAME);
    }

    /**
     * A file in a project's {@code .decaf4j} folder.
     */
    public static Path file(Path project, String name) {
        return of(project).resolve(name);
    }

    /**
     * Creates a project's {@code .decaf4j} folder, with its {@code .gitignore}, unless it is there already; a
     * {@code .gitignore} the user changed or removed in a folder that exists is left as it is, and one an earlier
     * decaf4j wrote is brought up to date. Throws when the folder cannot be written, as in a read-only project.
     */
    public static Path create(Path project) throws IOException {
        var folder = of(project);
        if (Files.isDirectory(folder)) {
            var ignore = folder.resolve(".gitignore");
            if (Files.isRegularFile(ignore) && EARLIER_GITIGNORES.contains(Files.readString(ignore))) {
                Files.writeString(ignore, GITIGNORE);
            }
            return folder;
        }
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(".gitignore"), GITIGNORE);
        return folder;
    }
}
