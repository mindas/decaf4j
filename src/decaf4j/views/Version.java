package decaf4j.views;

import decaf4j.models.Document;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * One version of a file in a diff or merge: a label for its pane, its text, and the path that picks its language.
 */
public value record Version(String label, Document.Text text, Path path) {

    /**
     * Reads a file; a file that does not exist reads as empty, as git passes for a base that never existed.
     */
    public static Version read(String label, Path path) throws IOException {
        if (!Files.exists(path)) {
            return new Version(label, new Document.Text("", StandardCharsets.UTF_8, false), path);
        }
        return new Version(label, Document.readText(path), path);
    }

    /**
     * A text that is no file's, named as one for its language.
     */
    static Version of(String label, String name, String text) {
        return new Version(label, new Document.Text(text, StandardCharsets.UTF_8, false), Path.of(name));
    }

    /**
     * The label followed by the file's name, for a pane's title.
     */
    String title() {
        return label + " — " + path.getFileName();
    }
}
