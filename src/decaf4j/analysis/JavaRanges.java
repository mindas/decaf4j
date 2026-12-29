package decaf4j.analysis;

import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ErroneousTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import decaf4j.models.Pos;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/**
 * Where the parts of a Java file are, as javac's parser reads it, with nothing resolved: every expression, statement and
 * declaration, for Extend Selection, and which statements and members lie in which braces, for Move Statement. A file with
 * syntax errors has the parts the parser made out.
 */
public final class JavaRanges {

    /**
     * What a part is, as far as moving lines goes: a statement in braces or in a {@code case}, a member of a class, a
     * constant of an enum, or anything else.
     */
    public enum Kind {
        STATEMENT,
        MEMBER,
        CONSTANT,
        OTHER
    }

    /**
     * A part of the file, from {@code start} up to {@code end}.
     */
    public value record Part(Kind kind, Pos start, Pos end) {
    }

    /**
     * Something that holds statements or members, from its brace, or a {@code case}'s start, to its end; {@code edge} when
     * no statement may be moved in or out over its braces: a class's, a method's or a lambda's body, or that of a
     * {@code case} with an arrow.
     */
    public value record Container(Pos start, Pos end, boolean edge, List<Part> parts) {
    }

    private static final String RELEASE = Integer.toString(Runtime.version().feature());

    private final List<Part> parts = new ArrayList<>();
    private final List<Container> containers = new ArrayList<>();

    private JavaRanges() {
    }

    /**
     * Every part, those further out before those in them.
     */
    public List<Part> parts() {
        return parts;
    }

    public List<Container> containers() {
        return containers;
    }

    /**
     * The parts of a file whose lines are separated by line feeds.
     */
    public static JavaRanges of(String text) {
        var ranges = new JavaRanges();
        var file = new SimpleJavaFileObject(URI.create("string:///Ranges.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return text;
            }
        };
        var options = List.of("--enable-preview", "--release", RELEASE, "-proc:none");
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var files = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
            var task = (JavacTask) compiler.getTask(null, files, new DiagnosticCollector<>(), options, null, List.of(file));
            for (var unit : task.parse()) {
                ranges.new Scanner(text, Trees.instance(task).getSourcePositions()).scan(unit, null);
            }
        } catch (IOException | RuntimeException _) {
            // Text the parser cannot read at all has no parts.
        }
        return ranges;
    }

    private final class Scanner extends TreeScanner<Void, Void> {

        private final String text;
        private final SourcePositions positions;
        private final JavaAnalyzer.Lines lines;

        /**
         * The bodies of lambdas and of arrow cases met so far.
         */
        private final Set<Tree> bodies = Collections.newSetFromMap(new IdentityHashMap<>());

        Scanner(String text, SourcePositions positions) {
            this.text = text;
            this.positions = positions;
            lines = JavaAnalyzer.Lines.of(text);
        }

        @Override
        public Void scan(Tree tree, Void unused) {
            if (tree != null) {
                var part = part(Kind.OTHER, tree);
                if (part != null) {
                    parts.add(part);
                }
            }
            return super.scan(tree, unused);
        }

        /**
         * The file holds its classes as a class does its members, from a line before its first.
         */
        @Override
        public Void visitCompilationUnit(CompilationUnitTree tree, Void unused) {
            var types = new ArrayList<Part>();
            for (var type : tree.getTypeDecls()) {
                var part = part(Kind.MEMBER, type);
                if (part != null) {
                    types.add(part);
                }
            }
            containers.add(new Container(new Pos(-1, 0), new Pos(lines.pos(text.length()).line() + 1, 0), true, types));
            return super.visitCompilationUnit(tree, unused);
        }

        @Override
        public Void visitErroneous(ErroneousTree tree, Void unused) {
            return scan(tree.getErrorTrees(), unused);
        }

        @Override
        public Void visitClass(ClassTree tree, Void unused) {
            var members = new ArrayList<Part>();
            var from = Math.max(positions.getStartPosition(tree), positions.getEndPosition(tree.getModifiers()));
            var open = text.indexOf('{', (int) Math.max(0, from));
            for (var member : tree.getMembers()) {
                if (positions.getStartPosition(member) <= open) {
                    continue;
                }
                var part = part(isConstant(tree, member) ? Kind.CONSTANT : Kind.MEMBER, member);
                if (part != null) {
                    members.add(part);
                }
            }
            if (open >= 0) {
                containers.add(new Container(lines.pos(open), end(tree), true, members));
            }
            return super.visitClass(tree, unused);
        }

        /**
         * Whether a member is an enum's constant: javac makes it a field set to a {@code new}, all at the constant's place.
         */
        private boolean isConstant(ClassTree type, Tree member) {
            if ((type.getKind() != Tree.Kind.ENUM) || !(member instanceof VariableTree variable) || (variable.getInitializer() == null)) {
                return false;
            }
            var nameEnd = positions.getStartPosition(variable) + variable.getName().length();
            return positions.getStartPosition(variable.getInitializer()) <= nameEnd;
        }

        @Override
        public Void visitMethod(MethodTree tree, Void unused) {
            if (tree.getBody() != null) {
                statements(tree.getBody(), tree.getBody().getStatements(), true);
            }
            scan(tree.getModifiers(), unused);
            scan(tree.getReturnType(), unused);
            scan(tree.getTypeParameters(), unused);
            scan(tree.getParameters(), unused);
            scan(tree.getThrows(), unused);
            if (tree.getBody() != null) {
                var body = part(Kind.OTHER, tree.getBody());
                if (body != null) {
                    parts.add(body);
                }
                super.visitBlock(tree.getBody(), unused);
            }
            return null;
        }

        @Override
        public Void visitBlock(BlockTree tree, Void unused) {
            statements(tree, tree.getStatements(), bodies.contains(tree));
            return super.visitBlock(tree, unused);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree tree, Void unused) {
            bodies.add(tree.getBody());
            return super.visitLambdaExpression(tree, unused);
        }

        @Override
        public Void visitCase(CaseTree tree, Void unused) {
            if ((tree.getStatements() != null) && (tree.getBody() == null)) {
                statements(tree, tree.getStatements(), false);
            }
            if (tree.getBody() != null) {
                bodies.add(tree.getBody());
            }
            return super.visitCase(tree, unused);
        }

        private void statements(Tree holder, List<? extends StatementTree> held, boolean edge) {
            var found = new ArrayList<Part>();
            for (var statement : held) {
                var part = part(Kind.STATEMENT, statement);
                if (part != null) {
                    found.add(part);
                }
            }
            var start = positions.getStartPosition(holder);
            if (start >= 0) {
                containers.add(new Container(lines.pos(start), end(holder), edge, found));
            }
        }

        private Pos end(Tree tree) {
            return lines.pos(Math.max(positions.getStartPosition(tree), positions.getEndPosition(tree)));
        }

        private Part part(Kind kind, Tree tree) {
            var start = positions.getStartPosition(tree);
            var end = positions.getEndPosition(tree);
            return ((start < 0) || (end <= start)) ? null : new Part(kind, lines.pos(start), lines.pos(end));
        }
    }
}
