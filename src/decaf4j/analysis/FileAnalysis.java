package decaf4j.analysis;

import com.google.common.collect.ImmutableListMultimap;
import com.google.common.collect.ListMultimap;
import decaf4j.models.Pos;
import java.nio.file.Path;
import java.util.List;

/**
 * What javac made of one Java file: its errors and warnings, every name in it with the declaration it refers to, the
 * types and methods it declares with those they extend, implement or override, and what of it can be run. Plain data, so
 * the window can ask about it while javac works on something else.
 */
public value record FileAnalysis(List<Problem> problems, List<Reference> references, List<Member> members, List<RunPoint> runPoints) {

    /**
     * An error or warning, from {@code start} up to {@code end} (equal when javac gave a single position). {@code code}
     * is javac's diagnostic code ({@code compiler.err.cant.resolve.location}), or null for an inspection of decaf4j's;
     * {@code inspection} is the inspection the warning comes from, which the project can turn off, or null for an error;
     * {@code fixes} are what Alt+Enter offers to put it right.
     */
    public value record Problem(Pos start,
                                Pos end,
                                boolean error,
                                String message,
                                String code,
                                Inspection inspection,
                                List<Fix> fixes) {

        public Problem {
            fixes = List.copyOf(fixes);
        }

        /**
         * A problem of javac's with no fix and no inspection.
         */
        public Problem(Pos start, Pos end, boolean error, String message) {
            this(start, end, error, message, null, null, List.of());
        }

        /**
         * Whether the problem is at {@code at}: within it, or at either end.
         */
        public boolean covers(Pos at) {
            return (start.compareTo(at) <= 0) && (at.compareTo(end) <= 0);
        }
    }

    /**
     * A fix for a problem, as Alt+Enter offers it: what it is called and the changes it makes, as one undoable edit.
     */
    public value record Fix(String title, List<Edit> edits) {

        public Fix {
            edits = List.copyOf(edits);
        }
    }

    /**
     * A change a fix makes: the text from {@code start} up to {@code end}, in the text that was analysed, replaced by
     * {@code text}, whose lines are separated by line feeds. The edits of one fix do not overlap.
     */
    public value record Edit(Pos start, Pos end, String text) {
    }

    /**
     * A name, from {@code start} up to {@code end}, and what it refers to; {@code declaring} when the name is where that
     * is declared, as a class's name in its declaration. {@code dataFlowTo} when where its value comes from can be
     * followed (a variable or method declared in the sources), {@code dataFlowFrom} when where it goes can (any variable
     * or method); see {@link DataFlow}.
     */
    public value record Reference(Pos start,
                                  Pos end,
                                  Declaration declaration,
                                  boolean declaring,
                                  boolean dataFlowTo,
                                  boolean dataFlowFrom) {
    }

    /**
     * A use of a declaration, with the text of its line.
     */
    public value record Usage(Path file, Pos start, Pos end, String line) {
    }

    /**
     * What Find Usages found: the declaration, its usages in order, and how many files javac read for them.
     */
    public value record Usages(String description, List<Usage> usages, int filesAnalyzed) {
    }

    /**
     * A type or method the file declares, from {@code start} up to {@code end}, its name at {@code name}. {@code key}
     * names it the same way from one analysis to the next ({@code app.Shop}, {@code app.Shop#price(int)}), to match it
     * with the {@link Inheritors} found for it. {@code supers} are the types it extends or implements (not
     * {@code Object}), or the methods it overrides or implements, the nearest on each path up. {@code inheritable} when
     * something could extend, implement or override it; {@code isAbstract} when it is an interface, an abstract class or
     * an abstract method, which are implemented rather than overridden; {@code implementsOnly} when it is a method and
     * all its {@code supers} are abstract, so that it implements them rather than overrides them.
     */
    public value record Member(String key,
                               Kind kind,
                               Pos name,
                               Pos start,
                               Pos end,
                               boolean inheritable,
                               boolean isAbstract,
                               boolean implementsOnly,
                               List<Declaration> supers) {

        public enum Kind {
            TYPE,
            METHOD
        }

        public Member {
            supers = List.copyOf(supers);
        }

        /**
         * Whether a position is in it, from the start of its declaration to its end.
         */
        public boolean contains(Pos pos) {
            return (compare(start, pos) <= 0) && (compare(pos, end) <= 0);
        }

        private static int compare(Pos a, Pos b) {
            return (a.line() != b.line()) ? Integer.compare(a.line(), b.line()) : Integer.compare(a.column(), b.column());
        }
    }

    /**
     * Something of the file that can be run, from {@code start} up to {@code end}, its name at {@code name}: a program's
     * {@code main} method, a JUnit test method, or a class of tests. {@code className} is the class as the JVM names it;
     * {@code parameters} are a test method's parameters' erased types, separated by commas; null for the others.
     */
    public value record RunPoint(Kind kind, Pos name, Pos start, Pos end, String className, String method, String parameters) {

        public enum Kind {
            MAIN,
            TEST_CLASS,
            TEST_METHOD
        }
    }

    /**
     * What extends, implements or overrides the types and methods of a file, in the project: by {@link Member#key}, the
     * subtypes of each type (anonymous classes included) and the methods that override each method, each in order of
     * file and position; a member nothing inherits from is not there. {@code filesAnalyzed} is how many files javac
     * read for it.
     */
    public value record Inheritors(ListMultimap<String, Declaration.InSource> byKey, int filesAnalyzed) {

        public static final Inheritors NONE = new Inheritors(ImmutableListMultimap.of(), 0);

        public Inheritors {
            byKey = ImmutableListMultimap.copyOf(byKey);
        }

        public List<Declaration.InSource> of(String key) {
            return byKey.get(key);
        }
    }

    /**
     * What Go to Implementation found for the type or method {@code description} names: what extends, implements or
     * overrides it in the project, in order of file and position.
     */
    public value record Implementations(String description, List<Declaration.InSource> found) {

        public Implementations {
            found = List.copyOf(found);
        }
    }

    public FileAnalysis {
        problems = List.copyOf(problems);
        references = List.copyOf(references);
        members = List.copyOf(members);
        runPoints = List.copyOf(runPoints);
    }

    /**
     * The innermost {@code main} method, test method or test class around a position, or null.
     */
    public RunPoint runPointAt(Pos pos) {
        RunPoint found = null;
        for (var point : runPoints) {
            if ((point.start().compareTo(pos) <= 0) && (pos.compareTo(point.end()) <= 0)) {
                found = point;
            }
        }
        return found;
    }

    /**
     * The innermost type or method declared around a position, or null.
     */
    public Member memberAt(Pos pos) {
        Member found = null;
        for (var member : members) {
            if (member.contains(pos) && ((found == null) || found.contains(member.start()))) {
                found = member;
            }
        }
        return found;
    }

    /**
     * The type or method whose name is at a line, the first when there are several; null when none is.
     */
    public Member memberNamedAt(int line) {
        for (var member : members) {
            if (member.name().line() == line) {
                return member;
            }
        }
        return null;
    }

    public long errorCount() {
        return problems.stream().filter(Problem::error).count();
    }

    /**
     * The warnings: javac's, and those of inspections at the warning level, not weak warnings and hints.
     */
    public long warningCount() {
        return problems.stream()
            .filter(problem -> !problem.error())
            .filter(problem -> (problem.inspection() == null) || (problem.inspection().level() == Inspection.Level.WARNING))
            .count();
    }

    /**
     * The name at a position (a caret just after a name counts), or null.
     */
    public Reference referenceAt(Pos pos) {
        Reference touching = null;
        for (var reference : references) {
            var start = reference.start();
            var end = reference.end();
            if ((pos.line() != start.line()) || (pos.column() < start.column()) || (pos.column() > end.column())) {
                continue;
            }
            if (pos.column() < end.column()) {
                return reference;
            }
            touching = reference;
        }
        return touching;
    }
}
