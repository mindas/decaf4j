package decaf4j.navigation;

import decaf4j.models.Document;
import decaf4j.syntax.Highlighter;
import java.nio.file.Path;

/**
 * A file open for editing, as navigation sees it: its path, text, tokens and declarations.
 */
public interface SourceFile {

    Path path();

    Document document();

    Highlighter highlighter();

    /**
     * The file's declarations, kept up to date with the document.
     */
    Declarations declarations();
}
