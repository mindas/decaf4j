package decaf4j.views;

import com.google.common.io.MoreFiles;
import decaf4j.controllers.ProfilerController;
import decaf4j.flight.FlightRecording;
import decaf4j.flight.RemoteRecording;
import decaf4j.profile.JavaProcess;
import decaf4j.profile.StackLine;
import decaf4j.profile.ThreadDump;
import java.io.File;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * The Profile menu's commands: watching the threads of a program that runs, taking a snapshot of its memory, recording one
 * on a server, and opening snapshots, recordings and thread dumps kept in files.
 */
final class ProfilerTool {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss");

    private final JFrame owner;
    private final HeapFrame.Host host;
    private final ProfilerController profiler = new ProfilerController();
    private Path folder;

    ProfilerTool(JFrame owner, HeapFrame.Host host) {
        this.owner = owner;
        this.host = host;
    }

    /**
     * Whether a file is a heap dump by its name, to be opened here rather than in an editor.
     */
    static boolean isHeapDump(Path file) {
        return MoreFiles.getFileExtension(file).toLowerCase(Locale.ROOT).equals("hprof");
    }

    ProcessDialog chooseForThreads() {
        return choose("Threads of a Running Program", "Watch what the program's threads do, second by second", "Watch", this::watchThreads);
    }

    ProcessDialog chooseForMemory() {
        return choose(
            "Memory Snapshot of a Running Program",
            "Write the program's heap to a file and show what is in it. The program stands still while it is written.",
            "Take Snapshot…",
            process -> takeSnapshot(process, owner)
        );
    }

    RecordDialog chooseForRecording() {
        var dialog = new RecordDialog(owner, profiler, this::showRecording);
        dialog.setVisible(true);
        return dialog;
    }

    private void showRecording(RemoteRecording recording) {
        FlightFrame.recording(recording, profiler, host).setVisible(true);
    }

    private ProcessDialog choose(String title, String about, String action, Consumer<JavaProcess> chosen) {
        var dialog = new ProcessDialog(owner, profiler, title, about, action, chosen);
        dialog.setVisible(true);
        return dialog;
    }

    void watchThreads(JavaProcess process) {
        // The button in the window needs the window, to ask over it where to write the snapshot.
        var frame = new ThreadsFrame[1];
        frame[0] = ThreadsFrame.watching(process, profiler, this::openLine, () -> takeSnapshot(process, frame[0]));
        frame[0].setVisible(true);
    }

    private void takeSnapshot(JavaProcess process, JFrame over) {
        var chooser = new JFileChooser(startFolder());
        chooser.setDialogTitle("Save the Memory Snapshot As");
        chooser.setSelectedFile(new File(startFolder(), process.shortName() + "-" + LocalDateTime.now().format(STAMP) + ".hprof"));
        if (chooser.showSaveDialog(over) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        var chosen = chooser.getSelectedFile().toPath();
        var file = isHeapDump(chosen) ? chosen : chosen.resolveSibling(chosen.getFileName() + ".hprof");
        folder = file.toAbsolutePath().getParent();
        takeSnapshot(process, file);
    }

    /**
     * Has the program write its heap to {@code file}, then opens it.
     */
    void takeSnapshot(JavaProcess process, Path file) {
        profiler.dumpHeap(process, file, new ProfilerController.Answer<>() {
            @Override
            public void done(Path written) {
                SwingUtilities.invokeLater(() -> openHeap(written));
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> tell("Cannot take the snapshot: " + problem));
            }
        });
    }

    void openHeap(Path file) {
        new HeapFrame(file, profiler, host).setVisible(true);
    }

    void chooseFile() {
        var chooser = new JFileChooser(startFolder());
        chooser.setDialogTitle("Open a Memory Snapshot (.hprof), a Recording (.jfr) or a File with Thread Dumps");
        if (chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION) {
            var file = chooser.getSelectedFile().toPath();
            folder = file.toAbsolutePath().getParent();
            open(file);
        }
    }

    /**
     * Opens a heap dump, a Flight Recorder file, or the thread dumps in a text file.
     */
    void open(Path file) {
        if (isHeapDump(file)) {
            openHeap(file);
            return;
        }
        if (FlightRecording.isRecording(file)) {
            FlightFrame.of(file, profiler, host).setVisible(true);
            return;
        }
        profiler.readThreads(file, new ProfilerController.Answer<>() {
            @Override
            public void done(List<ThreadDump> dumps) {
                SwingUtilities.invokeLater(() -> ThreadsFrame.of(file, dumps, ProfilerTool.this::openLine).setVisible(true));
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> tell(problem));
            }
        });
    }

    private void openLine(StackLine line) {
        host.openLine(line);
    }

    private File startFolder() {
        return ((folder == null) ? Path.of(System.getProperty("user.home")) : folder).toFile();
    }

    private void tell(String problem) {
        JOptionPane.showMessageDialog(owner, problem, "Profile", JOptionPane.WARNING_MESSAGE);
    }
}
