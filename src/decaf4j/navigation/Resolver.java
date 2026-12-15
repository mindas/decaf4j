package decaf4j.navigation;

import decaf4j.models.Location;
import decaf4j.models.Pos;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Works out where a name under the caret or mouse is declared: in the same file first, using scopes, then anywhere in
 * the project through the index, preferring types, and in the project's libraries (see {@link LibraryLookup}). It
 * works on names alone, without types, so a member name used in several classes offers a choice.
 */
public final class Resolver {

    /**
     * A place the name may be declared.
     */
    public value record Target(Location location, Declarations.Kind kind) {
    }

    /**
     * The name found at the position, and its candidate declarations. When the position is on the declaration itself,
     * there are no targets. {@code note} says why there are none when that is known, such as a library type whose
     * library publishes no sources; it is null otherwise.
     */
    public value record Result(String name, List<Target> targets, boolean atDeclaration, String note) {

        Result(String name, List<Target> targets, boolean atDeclaration) {
            this(name, targets, atDeclaration, null);
        }
    }

    private static final int MAX_TARGETS = 50;
    private static final Set<String> THIS_OR_SUPER = Set.of("this", "super", "self");
    private static final Comparator<SymbolIndex.Symbol> BY_FILE_AND_LINE = Comparator
        .comparing((SymbolIndex.Symbol symbol) -> symbol.file().toString())
        .thenComparingInt(SymbolIndex.Symbol::line);

    private final SymbolIndex index;
    private final Supplier<LibraryIndex> libraries;

    public Resolver(SymbolIndex index) {
        this(index, LibraryIndex::empty);
    }

    /**
     * A resolver that also looks in the project's libraries, as {@code libraries} gives them at the time.
     */
    public Resolver(SymbolIndex index, Supplier<LibraryIndex> libraries) {
        this.index = index;
        this.libraries = libraries;
    }

    /**
     * Returns what the name at this position resolves to, or null when there is no name there. A plain name is looked
     * up by scope in the file, then in the project. A name after a dot is a member, so locals are skipped: after
     * {@code this.} only this file's members count, after anything else also members anywhere in the project.
     */
    public Result resolve(SourceFile file, Pos pos) {
        var word = file.highlighter().nameAt(pos);
        if ((word == null) && (pos.column() > 0)) {
            word = file.highlighter().nameAt(new Pos(pos.line(), pos.column() - 1));
        }
        if (word == null) {
            return null;
        }
        var name = word.text();
        var start = new Pos(word.line(), word.start());
        var declarations = file.declarations();
        if (declarations.declarationAt(name, start) != null) {
            return new Result(name, List.of(), true);
        }
        var text = file.document().line(word.line());
        var receiver = receiverOf(text, word.start());
        var library = new LibraryLookup(libraries.get(), index);
        var inImport = library.inImport(text, word.end(), name);
        if (inImport != null) {
            return found(name, inImport);
        }
        if (receiver == null) {
            var local = declarations.resolve(name, start);
            if (local != null) {
                return new Result(name, List.of(target(file.path(), local)), false);
            }
            var imported = library.importedType(file, name);
            if (imported != null) {
                return found(name, imported);
            }
        } else if (!receiver.isEmpty() && !THIS_OR_SUPER.contains(receiver)) {
            var member = library.member(file, receiver, start, name);
            if (member != null) {
                return found(name, member);
            }
        }
        var members = declarations.all().stream()
            .filter(declaration -> declaration.name.equals(name) && declarations.isMember(declaration))
            .map(declaration -> target(file.path(), declaration))
            .toList();
        if ((receiver != null) && THIS_OR_SUPER.contains(receiver)) {
            return new Result(name, members, false);
        }
        var candidates = new ArrayList<Target>(members);
        index.lookup(name).stream()
            .filter(symbol -> !symbol.file().equals(file.path()))
            .sorted(BY_FILE_AND_LINE)
            .map(symbol -> new Target(new Location(symbol.file(), new Pos(symbol.line(), symbol.column())), symbol.kind()))
            .forEach(candidates::add);
        var call = isCall(file.document().line(word.line()), word.end());
        var chosen = preferKind(candidates, Declarations.Kind.TYPE);
        if (chosen == candidates) {
            chosen = preferKind(candidates, call ? Declarations.Kind.METHOD : Declarations.Kind.VARIABLE);
        }
        if (!chosen.isEmpty()) {
            return new Result(name, chosen.stream().limit(MAX_TARGETS).toList(), false);
        }
        if (receiver == null) {
            var nearest = declarations.nearest(name, start);
            if (nearest != null) {
                return new Result(name, List.of(target(file.path(), nearest)), false);
            }
            var anywhere = library.anyType(file, name);
            if (anywhere != null) {
                return found(name, anywhere);
            }
        }
        return new Result(name, List.of(), false);
    }

    private static Result found(String name, LibraryLookup.Found found) {
        return new Result(name, found.targets().stream().limit(MAX_TARGETS).toList(), false, found.note());
    }

    /**
     * Returns what comes before the dot in front of a name: a word such as {@code this}, an empty string when it is
     * not a plain word (a call, or the previous line), or null when there is no dot.
     */
    private static String receiverOf(String text, int start) {
        var i = start - 1;
        while ((i >= 0) && (text.charAt(i) == ' ')) {
            i--;
        }
        if ((i < 0) || (text.charAt(i) != '.')) {
            return null;
        }
        i--;
        while ((i >= 0) && (text.charAt(i) == ' ')) {
            i--;
        }
        var end = i + 1;
        while ((i >= 0) && Character.isJavaIdentifierPart(text.charAt(i))) {
            i--;
        }
        return text.substring(i + 1, end);
    }

    /**
     * Returns the candidates of the given kind, or all of them (the same list) when there are none of that kind.
     */
    private static List<Target> preferKind(List<Target> candidates, Declarations.Kind kind) {
        var ofKind = candidates.stream().filter(candidate -> candidate.kind() == kind).toList();
        return ofKind.isEmpty() ? candidates : ofKind;
    }

    private static boolean isCall(String text, int end) {
        var i = end;
        while ((i < text.length()) && (text.charAt(i) == ' ')) {
            i++;
        }
        return (i < text.length()) && (text.charAt(i) == '(');
    }

    private static Target target(Path file, Declarations.Declaration declaration) {
        return new Target(new Location(file, declaration.pos()), declaration.kind);
    }
}
