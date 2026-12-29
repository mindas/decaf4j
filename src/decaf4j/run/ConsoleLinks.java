package decaf4j.run;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The places in a line of a program's output that can be opened in the editor: the frames of a stack trace
 * ({@code at app.Main.run(Main.java:12)}, the {@code Main.java:12} part), and files with a line as compilers report
 * them ({@code src/app/Main.java:12: error: …} from javac, {@code /…/Main.java:[12,5]} from Maven).
 */
public final class ConsoleLinks {

    /**
     * What a link opens: a line of the file a class was compiled from, a line of a file named by its path, or a
     * difference.
     */
    public sealed interface Target {

        /**
         * The line, counted from 1; 0 for what is no line of a file.
         */
        int line();
    }

    /**
     * A stack frame's line: {@code className} as the JVM names it ({@code app.Main$Inner}), {@code fileName} the source
     * file's name without folders.
     */
    public value record ClassLine(String className, String fileName, int line) implements Target {

        /**
         * The source file below the folder its packages start in, as {@code app/Main.java}.
         */
        public String sourcePath() {
            var dot = className.lastIndexOf('.');
            return (dot < 0) ? fileName : className.substring(0, dot).replace('.', '/') + "/" + fileName;
        }
    }

    /**
     * A line of a file named as the output names it: absolute, or relative to where the tool ran.
     */
    public value record FileLine(String path, int line) implements Target {
    }

    /**
     * The two values a failed assertion compared, shown side by side.
     */
    public value record Difference(String test, String expected, String actual) implements Target {

        @Override
        public int line() {
            return 0;
        }
    }

    /**
     * A link: the characters from {@code start} to {@code end} of the line, and what they open.
     */
    public value record Link(int start, int end, Target target) {
    }

    /**
     * A frame, after a module or class loader ({@code java.base/}, {@code app//}) when there is one: the class, the
     * method, and the file and line in parentheses.
     */
    private static final Pattern FRAME = Pattern.compile(
        "\\bat\\s+(?:[^\\s(/]*/)*([^\\s(/]+)\\.([^\\s(./]+)\\(([^\\s():/\\\\]+\\.[A-Za-z]+):(\\d{1,9})\\)"
    );

    /**
     * A source file with a line, after a colon ({@code Main.java:12}) or in brackets with a column
     * ({@code Main.java:[12,5]}); not one in a frame's parentheses, which {@link #FRAME} reads.
     */
    private static final Pattern FILE = Pattern.compile("(?<![(\\w/\\\\.])((?:[A-Za-z]:)?[^\\s:()\\[\\]\"']*\\.java)(?::(\\d{1,9})|:\\[(\\d{1,9}),\\d+])");

    private ConsoleLinks() {
    }

    /**
     * The links in a line of output, in the order they appear.
     */
    public static List<Link> find(String line) {
        var links = new ArrayList<Link>();
        var frames = FRAME.matcher(line);
        while (frames.find()) {
            var target = new ClassLine(frames.group(1), frames.group(3), Integer.parseInt(frames.group(4)));
            links.add(new Link(frames.start(3), frames.end(4), target));
        }
        if (!links.isEmpty()) {
            return links;
        }
        var files = FILE.matcher(line);
        while (files.find()) {
            var number = (files.group(2) != null) ? files.group(2) : files.group(3);
            var end = (files.group(2) != null) ? files.end(2) : files.end();
            links.add(new Link(files.start(1), end, new FileLine(files.group(1), Integer.parseInt(number))));
        }
        return links;
    }
}
