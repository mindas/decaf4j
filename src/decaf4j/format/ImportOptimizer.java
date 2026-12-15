package decaf4j.format;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.MultimapBuilder;
import decaf4j.analysis.ImportNeeds;
import decaf4j.format.JavaFormatter.Change;
import decaf4j.format.JavaFormatter.Result;
import decaf4j.format.JavaTokens.Kind;
import decaf4j.format.JavaTokens.Token;
import decaf4j.models.ImportStyle;
import decaf4j.models.ImportStyle.BlankLine;
import decaf4j.models.ImportStyle.Group;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Optimize Imports for Java, as IntelliJ IDEA's does: drops the imports nothing uses, takes the classes of a package
 * with {@code *} or one by one as an {@link ImportStyle} says, and lays the imports out in its groups.
 *
 * <p>With {@link ImportNeeds}, from javac, it knows what each name the code uses refers to, so it can replace an import
 * with {@code *} by the classes it supplies, take many classes of a package with {@code *}, and import a class by its
 * name where {@code *} would make the name ambiguous. Without them it goes by the names the code has: an import is kept
 * when its simple name is used, and imports with {@code *} are kept as they are. Either way an import whose name a
 * Javadoc comment links to is kept, and while javac could not resolve a name, imports that may supply it stay.
 *
 * <p>Comments in among the imports are kept, before them; module imports come first.
 */
public final class ImportOptimizer {

    /**
     * The names a doc comment links to: {@code {@link Name}}, {@code @see Name}, {@code @throws Name} and so on.
     */
    private static final Pattern DOC_REFERENCE = Pattern.compile(
        "(?:\\{@link(?:plain)?|@see|@throws|@exception|\\{@value)\\s+([A-Za-z_$][\\w$]*)"
    );

    private ImportOptimizer() {
    }

    /**
     * An import as the file has it: what it names (without {@code .*}), and whether it is static, takes a package or
     * class with {@code *}, or imports a module; with a comment after it on its line, or null.
     */
    private value record Import(String name, boolean isStatic, boolean star, boolean module, String comment) {

        /**
         * The package or class of what it imports, by which it is grouped.
         */
        String container() {
            if (star || module) {
                return name;
            }
            var dot = name.lastIndexOf('.');
            return (dot < 0) ? "" : name.substring(0, dot);
        }

        String simpleName() {
            return name.substring(name.lastIndexOf('.') + 1);
        }

        /**
         * What it imports, as it is written after {@code import}: {@code static java.util.Objects.*}.
         */
        String target() {
            var prefix = "";
            if (module) {
                prefix = "module ";
            } else if (isStatic) {
                prefix = "static ";
            }
            return prefix + name + (star ? ".*" : "");
        }

        String line() {
            var text = "import " + target() + ";";
            return (comment == null) ? text : text + " " + comment;
        }
    }

    /**
     * The import block as the file has it: where it starts and ends, the imports, and the comments on lines of their own.
     */
    private value record Block(int start, int end, List<Import> imports, List<String> comments, String packageName) {
    }

    /**
     * Optimizes the imports of {@code source}; {@code needs} may be null, when javac could not analyse the file.
     */
    public static Result optimize(String source, ImportStyle style, ImportNeeds needs) {
        var tokens = JavaTokens.lex(source);
        var block = block(source, tokens);
        if ((block == null) || block.imports().isEmpty()) {
            return new Result(source, List.of(), "No imports to optimize");
        }
        var used = usedNames(tokens, block.end());
        var linked = docReferences(tokens);
        var kept = (needs == null) ? byNames(block, used, linked) : resolved(block, style, needs, linked);
        var text = layout(kept, block.comments(), style);
        var start = block.start();
        var end = block.end();
        if (text.isEmpty()) {
            // With no imports left, the blank lines after them go too.
            while ((end < source.length()) && Character.isWhitespace(source.charAt(end))) {
                end++;
            }
        }
        // Each import the file had is matched with one it keeps; a duplicate is one removed.
        var remaining = new ArrayList<String>();
        for (var each : block.imports()) {
            remaining.add(each.line());
        }
        var added = 0;
        for (var each : kept) {
            if (!remaining.remove(each.line())) {
                added++;
            }
        }
        var removed = remaining.size();
        if (source.substring(start, end).equals(text)) {
            return new Result(source, List.of(), "The imports are already optimized");
        }
        var change = new Change(start, end, text);
        var note = summary(removed, added);
        return new Result(JavaFormatter.apply(source, List.of(change)), List.of(change), note);
    }

    private static String summary(int removed, int added) {
        if ((removed == 0) && (added == 0)) {
            return "Rearranged the imports";
        }
        var parts = new ArrayList<String>();
        if (removed > 0) {
            parts.add("removed " + removed + " import" + ((removed == 1) ? "" : "s"));
        }
        if (added > 0) {
            parts.add("added " + added);
        }
        var text = String.join(", ", parts);
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    // ---- reading ----

    /**
     * The file's imports: from the first {@code import} to the end of the last one, or null when it has none.
     */
    private static Block block(String source, List<Token> tokens) {
        var packageName = "";
        var imports = new ArrayList<Import>();
        var comments = new ArrayList<String>();
        var start = -1;
        var end = -1;
        var i = 0;
        var pendingComments = new ArrayList<String>();
        while (i < tokens.size()) {
            var token = tokens.get(i);
            if (token.isComment()) {
                if (start >= 0) {
                    pendingComments.add(token.text());
                }
                i++;
                continue;
            }
            if (token.is("package") && (start < 0)) {
                var name = new StringBuilder();
                i++;
                while ((i < tokens.size()) && !tokens.get(i).is(";")) {
                    if (!tokens.get(i).isComment()) {
                        name.append(tokens.get(i).text());
                    }
                    i++;
                }
                packageName = name.toString();
                i++;
                continue;
            }
            if (token.is("@") && (start < 0)) {
                // An annotated package.
                i++;
                continue;
            }
            if (!token.is("import")) {
                if (token.is(";") && (start >= 0)) {
                    i++;
                    continue;
                }
                break;
            }
            var isStatic = false;
            var module = false;
            var name = new StringBuilder();
            var j = i + 1;
            while ((j < tokens.size()) && !tokens.get(j).is(";")) {
                var part = tokens.get(j);
                if (part.isComment()) {
                    pendingComments.add(part.text());
                } else if ((name.isEmpty()) && part.is("static")) {
                    isStatic = true;
                } else if ((name.isEmpty()) && part.is("module") && (j + 1 < tokens.size()) && !tokens.get(j + 1).is(";") &&
                    !tokens.get(j + 1).is(".")) {
                    module = true;
                } else {
                    name.append(part.text());
                }
                j++;
            }
            if (j >= tokens.size()) {
                break;
            }
            if (start < 0) {
                start = token.start();
            }
            comments.addAll(pendingComments);
            pendingComments.clear();
            end = tokens.get(j).end();
            String trailing = null;
            if ((j + 1 < tokens.size()) && (tokens.get(j + 1).kind() == Kind.LINE_COMMENT) &&
                !source.substring(end, tokens.get(j + 1).start()).contains("\n")) {
                trailing = tokens.get(j + 1).text();
                end = tokens.get(j + 1).end();
                j++;
            }
            var text = name.toString();
            var star = text.endsWith(".*");
            imports.add(new Import(star ? text.substring(0, text.length() - 2) : text, isStatic, star, module, trailing));
            i = j + 1;
        }
        // Comments after the last import belong to the code after it.
        return (start < 0) ? null : new Block(start, end, imports, comments, packageName);
    }

    /**
     * The simple names the code after the imports uses: identifiers that do not come after a dot.
     */
    private static Set<String> usedNames(List<Token> tokens, int from) {
        var names = new LinkedHashSet<String>();
        Token previous = null;
        for (var token : tokens) {
            if ((token.start() < from) || token.isComment()) {
                continue;
            }
            if ((token.kind() == Kind.IDENTIFIER) && ((previous == null) || !previous.is("."))) {
                names.add(token.text());
            }
            previous = token;
        }
        return names;
    }

    private static Set<String> docReferences(List<Token> tokens) {
        var names = new LinkedHashSet<String>();
        for (var token : tokens) {
            if (token.kind() == Kind.DOC_COMMENT) {
                var matcher = DOC_REFERENCE.matcher(token.text());
                while (matcher.find()) {
                    names.add(matcher.group(1));
                }
            }
        }
        return names;
    }

    // ---- choosing ----

    /**
     * The imports to keep when only the names the code has are known.
     */
    private static List<Import> byNames(Block block, Set<String> used, Set<String> linked) {
        var kept = new ArrayList<Import>();
        var seen = new LinkedHashSet<String>();
        for (var each : block.imports()) {
            if (!seen.add(each.line())) {
                continue;
            }
            if (each.star() || each.module()) {
                kept.add(each);
                continue;
            }
            if (!each.isStatic() && implicit(each.container(), block.packageName())) {
                continue;
            }
            var name = each.simpleName();
            if (used.contains(name) || linked.contains(name)) {
                kept.add(each);
            }
        }
        return kept;
    }

    /**
     * Whether a class of {@code container} needs no import: it is in {@code java.lang} or the file's own package.
     */
    private static boolean implicit(String container, String packageName) {
        return container.equals("java.lang") || container.equals(packageName);
    }

    /**
     * The imports to have when javac said what the names refer to.
     */
    private static List<Import> resolved(Block block, ImportStyle style, ImportNeeds needs, Set<String> linked) {
        var result = new ArrayList<Import>();
        var lines = new LinkedHashSet<String>();
        for (var each : block.imports()) {
            if (each.module()) {
                add(result, lines, each);
            }
        }
        // Types, by the package or class they are in.
        var byContainer = MultimapBuilder.linkedHashKeys().treeSetValues().<String, String>build();
        for (var name : needs.types()) {
            if (!implicit(name.container(), needs.packageName())) {
                byContainer.put(name.container(), name.simpleName());
            }
        }
        var stars = new LinkedHashSet<String>();
        for (var container : byContainer.keySet()) {
            var many = byContainer.get(container).size() >= style.classCountForStar();
            if (!style.singleClassImports() || style.isStarPackage(container) || many) {
                stars.add(container);
            }
        }
        if (!needs.unresolved().isEmpty()) {
            // A name javac could not resolve may come from any of them.
            for (var each : block.imports()) {
                if (each.star() && !each.isStatic() && !each.module()) {
                    stars.add(each.name());
                }
            }
        }
        for (var container : stars) {
            add(result, lines, new Import(container, false, true, false, null));
        }
        for (var entry : byContainer.entries()) {
            var container = entry.getKey();
            var simple = entry.getValue();
            if (!stars.contains(container) || ambiguous(simple, container, stars, needs)) {
                add(result, lines, new Import(container + "." + simple, false, false, false, null));
            }
        }
        for (var simple : needs.javaLang()) {
            for (var star : stars) {
                if (needs.containerTypes().containsEntry(star, simple)) {
                    add(result, lines, new Import("java.lang." + simple, false, false, false, null));
                    break;
                }
            }
        }
        // Static members, by their class.
        var byClass = MultimapBuilder.linkedHashKeys().treeSetValues().<String, String>build();
        for (var name : needs.statics()) {
            byClass.put(name.container(), name.simpleName());
        }
        var staticStars = new LinkedHashSet<String>();
        for (var owner : byClass.keySet()) {
            if (byClass.get(owner).size() >= style.namesCountForStaticStar()) {
                staticStars.add(owner);
            }
        }
        if (!needs.unresolved().isEmpty()) {
            for (var each : block.imports()) {
                if (each.star() && each.isStatic()) {
                    staticStars.add(each.name());
                }
            }
        }
        for (var owner : staticStars) {
            add(result, lines, new Import(owner, true, true, false, null));
        }
        for (var entry : byClass.entries()) {
            var owner = entry.getKey();
            var member = entry.getValue();
            if (!staticStars.contains(owner) || staticAmbiguous(member, owner, staticStars, needs)) {
                add(result, lines, new Import(owner + "." + member, true, false, false, null));
            }
        }
        // Imports kept for what javac could not tell: a doc comment's links, and names it could not resolve.
        for (var each : block.imports()) {
            if (each.star() || each.module()) {
                continue;
            }
            var simple = each.simpleName();
            var forDoc = !each.isStatic() && linked.contains(simple) && !implicit(each.container(), needs.packageName());
            if (forDoc || needs.unresolved().contains(simple)) {
                add(result, lines, each);
            }
        }
        // A comment after an import stays with it.
        for (var index = 0; index < result.size(); index++) {
            var made = result.get(index);
            for (var each : block.imports()) {
                if ((each.comment() != null) && each.name().equals(made.name()) && (each.isStatic() == made.isStatic()) &&
                    (each.star() == made.star())) {
                    result.set(index, new Import(made.name(), made.isStatic(), made.star(), made.module(), each.comment()));
                }
            }
        }
        return result;
    }

    private static void add(List<Import> result, Set<String> lines, Import each) {
        if (lines.add(each.target())) {
            result.add(each);
        }
    }

    /**
     * Whether importing {@code container} with {@code *} leaves {@code simple} ambiguous, so that it needs an import
     * of its own: another package or class taken with {@code *} has a type of that name, or {@code java.lang} does, or
     * the file's own package does (whose types come before those of an import with {@code *}).
     */
    private static boolean ambiguous(String simple, String container, Set<String> stars, ImportNeeds needs) {
        var others = new LinkedHashSet<String>(stars);
        others.add("java.lang");
        others.add(needs.packageName());
        others.remove(container);
        for (var other : others) {
            if (needs.containerTypes().containsEntry(other, simple)) {
                return true;
            }
        }
        return false;
    }

    private static boolean staticAmbiguous(String member, String owner, Set<String> staticStars, ImportNeeds needs) {
        for (var other : staticStars) {
            if (!other.equals(owner) && needs.classStatics().containsEntry(other, member)) {
                return true;
            }
        }
        return false;
    }

    // ---- laying out ----

    /**
     * The import block's new text: the comments that were in among the imports, the module imports, then the groups of
     * the layout in order, each sorted, with blank lines between groups where the layout has them.
     */
    private static String layout(List<Import> imports, List<String> comments, ImportStyle style) {
        var lines = new ArrayList<String>(comments);
        var modules = imports.stream().filter(Import::module).sorted(Comparator.comparing(Import::name)).toList();
        for (var each : modules) {
            lines.add(each.line());
        }
        var groups = new ArrayList<Group>();
        for (var entry : style.layout()) {
            if (entry instanceof Group group) {
                groups.add(group);
            }
        }
        var members = ArrayListMultimap.<Group, Import>create();
        for (var each : imports) {
            if (!each.module()) {
                members.put(groupOf(each, groups, style.staticsSeparately()), each);
            }
        }
        var order = Comparator.comparing((Import each) -> each.name() + (each.star() ? ".*" : ""))
            .thenComparing(Import::isStatic);
        var blank = !modules.isEmpty();
        for (var entry : style.layout()) {
            switch (entry) {
                case BlankLine _ -> blank = true;
                case Group group -> {
                    var list = members.get(group).stream().sorted(order).toList();
                    if (list.isEmpty()) {
                        continue;
                    }
                    if (blank && hasImport(lines)) {
                        lines.add("");
                    }
                    blank = false;
                    for (var each : list) {
                        lines.add(each.line());
                    }
                }
            }
        }
        return String.join("\n", lines);
    }

    private static boolean hasImport(List<String> lines) {
        for (var line : lines) {
            if (line.startsWith("import ")) {
                return true;
            }
        }
        return false;
    }

    /**
     * The group of the layout an import belongs to: the one with the longest package that takes it, of its kind (static
     * or not) when statics are laid out separately; otherwise the matching "all other imports" group.
     */
    private static Group groupOf(Import each, List<Group> groups, boolean staticsSeparately) {
        Group best = null;
        for (var group : groups) {
            var kindMatches = staticsSeparately ? (group.isStatic() == each.isStatic()) : !group.isStatic();
            if (!kindMatches) {
                continue;
            }
            var matches = group.isAllOthers() || group.matches(each.container()) || group.matches(each.name());
            if (matches && ((best == null) || (group.packageName().length() > best.packageName().length()))) {
                best = group;
            }
        }
        if (best == null) {
            // Statics with no group of their own when not laid out separately go with all other imports.
            for (var group : groups) {
                if (group.isAllOthers() && !group.isStatic()) {
                    return group;
                }
            }
            return groups.getFirst();
        }
        return best;
    }
}
