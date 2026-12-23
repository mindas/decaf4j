package decaf4j.views;

import decaf4j.models.DiskState;
import decaf4j.models.Document;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JOptionPane;

/**
 * The diff window without the IDE, as {@code --diff} opens it. The right side is the file itself and can be edited: Save
 * writes it, asking first when something else changed it meanwhile, and closing the window asks about an edit not saved,
 * as there is no editor tab to keep it. The left side is read-only, and so is a right side there is no use in editing: a
 * file that cannot be written, or a copy git made of a revision for its difftool.
 */
public final class DiffTool {

    /**
     * What the names of the temporary folders start with that git puts a revision's file in for its difftool.
     */
    private static final String GIT_COPY_FOLDER = "git-blob-";

    private final Path file;
    private final DiffFrame frame;

    /**
     * The right side's text, or null when it is read-only.
     */
    private final Document document;

    /**
     * The file as this window last read or wrote it, or null when it is read-only.
     */
    private DiskState diskState;

    private IdeFrame.Questions questions = this::askInDialog;

    public DiffTool(Path left, Path right) throws IOException {
        file = right;
        var leftSide = new DiffFrame.Fixed(Version.read("Left", left));
        if (!isEditable(right)) {
            document = null;
            frame = new DiffFrame(leftSide, new DiffFrame.Fixed(Version.read("Right", right)));
            return;
        }
        var contents = DiskState.read(right);
        diskState = contents.state();
        document = Document.fromText(contents.text());
        var tooltip = right + " — editable: Save writes the file";
        frame = new DiffFrame(leftSide, new DiffFrame.Editable("Right", right, document, this::save, tooltip));
        frame.askBeforeClosing(this::mayClose);
    }

    public DiffFrame frame() {
        return frame;
    }

    /**
     * Answers questions in place of the user, for tests.
     */
    void answerQuestionsWith(IdeFrame.Questions answers) {
        questions = answers;
    }

    private static boolean isEditable(Path path) {
        var folder = path.getParent();
        if ((folder != null) && (folder.getFileName() != null) && folder.getFileName().toString().startsWith(GIT_COPY_FOLDER)) {
            return false;
        }
        return Files.isRegularFile(path) && Files.isWritable(path);
    }

    private void save() {
        if (!mayOverwrite()) {
            return;
        }
        try {
            diskState = DiskState.written(file, document.save(file));
        } catch (IOException e) {
            JOptionPane.showMessageDialog(frame, "Cannot save " + file + ":\n" + e.getMessage(), "Save", JOptionPane.ERROR_MESSAGE);
        }
    }

    private boolean mayOverwrite() {
        if (!(DiskState.check(file, diskState) instanceof DiskState.Changed)) {
            return true;
        }
        var choice = questions.ask(
            "Save",
            file.getFileName() + " changed on disk since it was opened or saved here. Saving writes over that change.",
            List.of("Overwrite", "Cancel")
        );
        return choice == 0;
    }

    /**
     * Asks what to do with an edit not saved; the window stays open when the answer is to cancel, or when saving fails.
     */
    private boolean mayClose() {
        if (!document.isModified()) {
            return true;
        }
        var choice = questions.ask("Close", "Save changes to " + file.getFileName() + "?", List.of("Save", "Don't Save", "Cancel"));
        if (choice == 0) {
            save();
            return !document.isModified();
        }
        return choice == 1;
    }

    private int askInDialog(String title, String message, List<String> options) {
        var choice = JOptionPane.showOptionDialog(
            frame,
            message,
            title,
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null,
            options.toArray(),
            options.getFirst()
        );
        return (choice == JOptionPane.CLOSED_OPTION) ? -1 : choice;
    }
}
