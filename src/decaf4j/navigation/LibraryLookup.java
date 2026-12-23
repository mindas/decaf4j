package decaf4j.navigation;

import decaf4j.models.Location;
import decaf4j.models.Pos;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Finds names in the project's libraries and JDK for {@link Resolver}. Like the rest of navigation it works on names: a
 * type is found from the file's imports (explicit, then the file's own package, then wildcards and {@code java.lang}),
 * or by its simple name when the project has no type of that name; a member after a dot is looked up in the type of
 * what is before the dot, when that is a type name or a variable declared with a type in the file. A type its module does
 * not export is found by its simple name only from a library's own file, as the project's code cannot use it by default.
 */
final class LibraryLookup {

    private static final int MAX_HEADER_LINES = 2000;
    private static final List<String> DECLARATION_STARTS = List.of(
        "public ",
        "class ",
        "final ",
        "abstract ",
        "interface ",
        "enum ",
        "record ",
        "sealed ",
        "@interface "
    );
    private static final Set<String> NOT_TYPES = Set.of("var", "val", "final", "return", "new", "else");

    /**
     * What the libraries say about a name: declarations to go to, or a note on why there are none (no sources).
     */
    value record Found(List<Resolver.Target> targets, String note) {
    }

    /**
     * A file's package and imports, read from its first lines.
     */
    private value record Header(String packageName, List<String> imports, List<String> wildcards) {
    }

    private final LibraryIndex libraries;
    private final SymbolIndex project;

    LibraryLookup(LibraryIndex libraries, SymbolIndex project) {
        this.libraries = libraries;
        this.project = project;
    }

    /**
     * A name in an import statement: the type it names, or a member of that type in a static import.
     */
    Found inImport(String line, int wordEnd, String name) {
        var text = line.strip();
        if (!text.startsWith("import ")) {
            return null;
        }
        var start = line.indexOf("import ") + "import ".length();
        var qualified = line.substring(start, wordEnd).strip();
        if (qualified.startsWith("static ")) {
            qualified = qualified.substring("static ".length()).strip();
        }
        var type = libraries.type(qualified);
        if (type != null) {
            return typeFound(type);
        }
        var dot = qualified.lastIndexOf('.');
        var owner = (dot < 0) ? null : libraries.type(qualified.substring(0, dot));
        return (owner == null) ? null : member(owner, name);
    }

    /**
     * A type name that is not declared in the file: found when the file imports it explicitly from a library, or, in a
     * library file, from the file's own package. Null when the libraries do not decide it.
     */
    Found importedType(SourceFile file, String name) {
        var header = header(file);
        for (var imported : header.imports()) {
            if (imported.endsWith("." + name) || imported.equals(name)) {
                var type = libraries.type(imported);
                return (type == null) ? null : typeFound(type);
            }
        }
        if (libraries.isLibraryFile(file.path())) {
            var type = libraries.type(qualify(header.packageName(), name));
            if (type != null) {
                return typeFound(type);
            }
        }
        return null;
    }

    /**
     * A type name nothing else found: through the file's wildcard imports, then by simple name in any library.
     */
    Found anyType(SourceFile file, String name) {
        if (!isTypeName(name)) {
            return null;
        }
        var type = typeFor(file, name);
        if (type != null) {
            return typeFound(type);
        }
        var named = typesNamed(file, name);
        if (named.isEmpty()) {
            return null;
        }
        var targets = new ArrayList<Resolver.Target>();
        String note = null;
        for (var candidate : named) {
            var found = typeFound(candidate);
            targets.addAll(found.targets());
            note = (note == null) ? found.note() : note;
        }
        return new Found(targets, targets.isEmpty() ? note : null);
    }

    /**
     * A name after a dot: a member of the library type that what is before the dot stands for. Null when that is not a
     * library type, or the type declares no member of that name itself (it may inherit one).
     */
    Found member(SourceFile file, String receiver, Pos at, String name) {
        // A variable first: a constant such as LOG is capitalized too.
        var typeName = typeOfVariable(file, receiver, at);
        if ((typeName == null) && isTypeName(receiver)) {
            typeName = receiver;
        }
        if (typeName == null) {
            return null;
        }
        var type = typeFor(file, typeName);
        return (type == null) ? null : member(type, name);
    }

    private Found member(LibraryIndex.Type type, String name) {
        var path = open(type);
        if (path == null) {
            return new Found(List.of(), cannotOpen(type));
        }
        var members = libraries.members(path, name).stream()
            .map(symbol -> new Resolver.Target(new Location(path, new Pos(symbol.line(), symbol.column())), symbol.kind()))
            .toList();
        return members.isEmpty() ? null : new Found(members, null);
    }

    /**
     * The library type a simple type name stands for in a file: by its explicit imports, its package (in a library
     * file), its wildcard imports, {@code java.lang}, and last by simple name when exactly one library type has it and
     * the project has none.
     */
    private LibraryIndex.Type typeFor(SourceFile file, String name) {
        var header = header(file);
        for (var imported : header.imports()) {
            if (imported.endsWith("." + name)) {
                return libraries.type(imported);
            }
        }
        var samePackage = libraries.type(qualify(header.packageName(), name));
        if (samePackage != null) {
            return samePackage;
        }
        for (var wildcard : header.wildcards()) {
            var type = libraries.type(qualify(wildcard, name));
            if (type != null) {
                return type;
            }
        }
        var implicit = libraries.type("java.lang." + name);
        if (implicit != null) {
            return implicit;
        }
        var inProject = project.lookup(name).stream().anyMatch(symbol -> symbol.kind() == Declarations.Kind.TYPE);
        var named = typesNamed(file, name);
        return (!inProject && (named.size() == 1)) ? named.getFirst() : null;
    }

    /**
     * The library types with a simple name that a file may mean without importing them: every one in a library's own file,
     * and in the project's code those their modules export.
     */
    private List<LibraryIndex.Type> typesNamed(SourceFile file, String name) {
        var named = libraries.typesNamed(name);
        if (libraries.isLibraryFile(file.path())) {
            return named;
        }
        return named.stream().filter(LibraryIndex.Type::exported).toList();
    }

    /**
     * The declared type of a variable visible at {@code at}, read from the words before its name where it is declared:
     * {@code Logger} for {@code private final Logger log}, {@code List} for {@code List<String> names}. Null for
     * {@code var} and anything that does not look like a type.
     */
    private static String typeOfVariable(SourceFile file, String variable, Pos at) {
        var declaration = file.declarations().resolve(variable, at);
        if ((declaration == null) || (declaration.kind != Declarations.Kind.VARIABLE)) {
            return null;
        }
        var line = file.document().line(declaration.line);
        var i = Math.min(declaration.column, line.length()) - 1;
        i = skipBack(line, i);
        while ((i >= 1) && (((line.charAt(i) == ']') && (line.charAt(i - 1) == '[')) || (line.charAt(i) == '.'))) {
            i = skipBack(line, (line.charAt(i) == ']') ? i - 2 : i - 1);
        }
        if ((i >= 0) && (line.charAt(i) == '>')) {
            var depth = 0;
            for (; i >= 0; i--) {
                if (line.charAt(i) == '>') {
                    depth++;
                } else if ((line.charAt(i) == '<') && (--depth == 0)) {
                    i--;
                    break;
                }
            }
            i = skipBack(line, i);
        }
        var end = i + 1;
        while ((i >= 0) && Character.isJavaIdentifierPart(line.charAt(i))) {
            i--;
        }
        var type = line.substring(i + 1, end);
        return (isTypeName(type) && !NOT_TYPES.contains(type)) ? type : null;
    }

    private static int skipBack(String line, int i) {
        var at = i;
        while ((at >= 0) && Character.isWhitespace(line.charAt(at))) {
            at--;
        }
        return at;
    }

    private Found typeFound(LibraryIndex.Type type) {
        try {
            return new Found(List.of(new Resolver.Target(libraries.location(type), Declarations.Kind.TYPE)), null);
        } catch (IOException _) {
            return new Found(List.of(), cannotOpen(type));
        }
    }

    private Path open(LibraryIndex.Type type) {
        try {
            return libraries.open(type);
        } catch (IOException _) {
            return null;
        }
    }

    private String cannotOpen(LibraryIndex.Type type) {
        var what = type.source() ? "its source" : "its class file";
        return type.qualifiedName() + " is in " + libraries.label(type.library()) + ", but " + what + " could not be read";
    }

    private static Header header(SourceFile file) {
        var document = file.document();
        var packageName = "";
        var imports = new ArrayList<String>();
        var wildcards = new ArrayList<String>();
        for (var i = 0; i < Math.min(document.lineCount(), MAX_HEADER_LINES); i++) {
            var line = document.line(i).strip();
            if (line.startsWith("package ")) {
                packageName = clean(line.substring("package ".length()));
            } else if (line.startsWith("import ")) {
                var name = clean(line.substring("import ".length()));
                if (name.startsWith("static ")) {
                    continue;
                }
                if (name.endsWith(".*")) {
                    wildcards.add(name.substring(0, name.length() - 2));
                } else {
                    imports.add(name);
                }
            } else if (DECLARATION_STARTS.stream().anyMatch(line::startsWith)) {
                // Imports come before the first type, so the rest of the file has none.
                break;
            }
        }
        return new Header(packageName, imports, wildcards);
    }

    private static String clean(String text) {
        var end = text.indexOf(';');
        return ((end < 0) ? text : text.substring(0, end)).strip();
    }

    private static String qualify(String packageName, String name) {
        return packageName.isEmpty() ? name : packageName + "." + name;
    }

    private static boolean isTypeName(String name) {
        return !name.isEmpty() && Character.isUpperCase(name.charAt(0));
    }
}
