package decaf4j;

import decaf4j.mcp.McpBridge;
import decaf4j.views.DiffTool;
import decaf4j.views.IdeFrame;
import decaf4j.views.MergeFrame;
import decaf4j.views.Startup;
import decaf4j.views.Version;
import java.awt.Desktop;
import java.awt.desktop.QuitStrategy;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * Starts decaf4j. Arguments are folders to open as the project, or files to open in tabs; without any, the projects
 * that were open when decaf4j last ended are opened again, with the files they had open. Alternatively, it runs as a
 * standalone diff or merge tool, as git's difftool and mergetool use it:
 *
 * <pre>
 *   --diff LEFT RIGHT                           (RIGHT can be edited and saved)
 *   --merge BASE OURS THEIRS [--output FILE]    (the result goes to OURS unless --output names a file)
 * </pre>
 *
 * A merge exits with status 0 when the result was saved and 1 when it was not, so git can tell whether it was done.
 * {@code --mcp} is decaf4j's MCP server for an agent in one of its terminals ({@link McpBridge}).
 */
public final class Main {

    private static final String USAGE = """
        usage: decaf4j [folder-or-file ...]
               decaf4j --diff LEFT RIGHT
               decaf4j --changes FOLDER REVISION
               decaf4j --merge BASE OURS THEIRS [--output FILE]
               decaf4j --mcp""";

    private Main() {
    }

    public static void main(String[] args) {
        if ((args.length > 0) && args[0].equals("--mcp")) {
            // An agent's MCP server, joining it to the decaf4j whose terminal it runs in; no window.
            McpBridge.main(args);
            return;
        }
        // Must be set before AWT starts. Pass -Dsun.java2d.opengl=false to use the default pipeline instead.
        if (System.getProperty("sun.java2d.opengl") == null) {
            System.setProperty("sun.java2d.opengl", "true");
        }
        // The name macOS shows in the menu bar, the Dock and the app switcher, which is "java" otherwise. Must also be
        // set before AWT starts; other systems ignore it.
        System.setProperty("apple.awt.application.name", "decaf4j");
        // Before AWT lists the fonts.
        Startup.registerFonts();
        if ((args.length == 3) && args[0].equals("--changes")) {
            // The project, and a window of the files that differ between REVISION and its working tree
            SwingUtilities.invokeLater(() -> start(new String[] {args[1]}).showChangesSince(args[2]));
            return;
        }
        if ((args.length > 0) && args[0].startsWith("--")) {
            SwingUtilities.invokeLater(() -> startTool(args));
            return;
        }
        SwingUtilities.invokeLater(() -> start(args));
    }

    private static IdeFrame start(String[] args) {
        Startup.setAppIcon();
        var problems = Startup.applySettings();
        var frame = new IdeFrame();
        frame.setVisible(true);
        for (var problem : problems) {
            System.err.println("decaf4j: " + problem);
        }
        if (!problems.isEmpty()) {
            frame.showMessage(String.join("; ", problems));
        }
        if (args.length == 0) {
            IdeFrame.restoreSession(frame);
            return frame;
        }
        var missing = new ArrayList<String>();
        for (var arg : args) {
            var path = Path.of(arg).toAbsolutePath().normalize();
            if (Files.isDirectory(path)) {
                frame.openProject(path);
            } else if (Files.isRegularFile(path)) {
                if (frame.project().root() == null) {
                    frame.openProject(path.getParent());
                }
                frame.openFile(path);
            } else {
                missing.add(path.toString());
                System.err.println("decaf4j: no such file or folder: " + path);
            }
        }
        if (!missing.isEmpty()) {
            JOptionPane.showMessageDialog(
                frame,
                "No such file or folder:\n" + String.join("\n", missing),
                "decaf4j",
                JOptionPane.WARNING_MESSAGE
            );
        }
        return frame;
    }

    private static void startTool(String[] args) {
        Startup.setAppIcon();
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_QUIT_STRATEGY)) {
            // On macOS, Quit closes the window, which asks about changes not saved, rather than ending at once.
            Desktop.getDesktop().setQuitStrategy(QuitStrategy.CLOSE_ALL_WINDOWS);
        }
        for (var problem : Startup.applySettings()) {
            System.err.println("decaf4j: " + problem);
        }
        try {
            if (args[0].equals("--diff") && (args.length == 3)) {
                var frame = new DiffTool(path(args[1]), path(args[2])).frame();
                frame.addWindowListener(new WindowAdapter() {
                    @Override
                    public void windowClosed(WindowEvent event) {
                        System.exit(0);
                    }
                });
                frame.setVisible(true);
                return;
            }
            var withOutput = (args.length == 6) && args[4].equals("--output");
            if (args[0].equals("--merge") && ((args.length == 4) || withOutput)) {
                var ours = path(args[2]);
                var output = withOutput ? path(args[5]) : ours;
                var frame = new AtomicReference<MergeFrame>();
                frame.set(new MergeFrame(
                    Version.read("Base", path(args[1])),
                    Version.read("Ours", ours),
                    Version.read("Theirs", path(args[3])),
                    output,
                    _ -> { },
                    () -> System.exit(frame.get().wasSaved() ? 0 : 1)
                ));
                frame.get().setVisible(true);
                return;
            }
        } catch (IOException e) {
            System.err.println("decaf4j: " + e.getMessage());
            System.exit(2);
        }
        System.err.println(USAGE);
        System.exit(2);
    }

    private static Path path(String argument) {
        return Path.of(argument).toAbsolutePath().normalize();
    }
}
