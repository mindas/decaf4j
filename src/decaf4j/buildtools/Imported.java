package decaf4j.buildtools;

import decaf4j.models.Library;
import java.util.List;

/**
 * What importing a build found: its libraries, sorted, and anything that went wrong on the way without stopping it,
 * such as a library that could not be downloaded.
 */
public value record Imported(BuildTool tool, List<Library> libraries, List<String> problems) {

    public Imported {
        libraries = Library.sorted(libraries);
        problems = List.copyOf(problems);
    }
}
