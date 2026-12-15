package decaf4j.models;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import jdk.incubator.json.JsonArray;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * How Optimize Imports lays out a Java file's imports, with IntelliJ IDEA's settings and defaults: whether classes are
 * imported one by one, how many classes of a package (or static members of a class) are imported with {@code *}
 * instead, the packages always imported with {@code *}, and the layout: groups of imports in order, matched by package,
 * with blank lines between them where the layout has them. Kept in the IDE settings as:
 *
 * <pre>
 * "imports": {
 *   "singleClassImports": true,
 *   "classCountForStar": 5,
 *   "namesCountForStaticStar": 3,
 *   "staticsSeparately": true,
 *   "starPackages": [{"name": "java.awt", "withSubpackages": false}],
 *   "layout": [
 *     {"package": "", "withSubpackages": true, "static": false},
 *     {"blankLine": true},
 *     {"package": "javax", "withSubpackages": true, "static": false},
 *     ...
 *   ]
 * }
 * </pre>
 *
 * In the layout, a group whose package is empty is "all other imports": what no other group takes.
 */
public value record ImportStyle(boolean singleClassImports,
                                int classCountForStar,
                                int namesCountForStaticStar,
                                boolean staticsSeparately,
                                List<StarPackage> starPackages,
                                List<Entry> layout) {

    public static final int MAX_COUNT = 999;

    /**
     * A package whose classes are always imported with {@code *}, and those of its subpackages when
     * {@code withSubpackages}.
     */
    public value record StarPackage(String name, boolean withSubpackages) {

        public StarPackage {
            name = clean(name);
        }

        public boolean matches(String packageName) {
            return packageName.equals(name) || (withSubpackages && packageName.startsWith(name + "."));
        }
    }

    /**
     * A line of the layout: a group of imports, or a blank line between groups.
     */
    public sealed interface Entry permits Group, BlankLine {
    }

    /**
     * The imports of a package, and of its subpackages when {@code withSubpackages}; static imports when
     * {@code isStatic} (which only matters when statics are laid out separately). An empty package is all the imports
     * no other group takes.
     */
    public value record Group(String packageName, boolean withSubpackages, boolean isStatic) implements Entry {

        public Group {
            packageName = clean(packageName);
        }

        public boolean isAllOthers() {
            return packageName.isEmpty();
        }

        /**
         * Whether an import of something in {@code packageName} belongs to this group by its package, all others
         * aside.
         */
        public boolean matches(String importedPackage) {
            return importedPackage.equals(packageName) || (withSubpackages && importedPackage.startsWith(packageName + "."));
        }

        @Override
        public String toString() {
            var kind = isStatic ? "import static " : "import ";
            if (isAllOthers()) {
                return kind + "all other imports";
            }
            return kind + packageName + (withSubpackages ? ".*" : "");
        }
    }

    public value record BlankLine() implements Entry {

        @Override
        public String toString() {
            return "<blank line>";
        }
    }

    public static final ImportStyle DEFAULT = new ImportStyle(
        true,
        5,
        3,
        true,
        List.of(new StarPackage("java.awt", false), new StarPackage("javax.swing", false)),
        List.of(
            new Group("", true, false),
            new BlankLine(),
            new Group("javax", true, false),
            new Group("java", true, false),
            new BlankLine(),
            new Group("", true, true)
        )
    );

    public ImportStyle {
        classCountForStar = Math.clamp(classCountForStar, 1, MAX_COUNT);
        namesCountForStaticStar = Math.clamp(namesCountForStaticStar, 1, MAX_COUNT);
        starPackages = List.copyOf(starPackages);
        layout = withAllOthers(layout);
    }

    public ImportStyle withSingleClassImports(boolean single) {
        return new ImportStyle(single, classCountForStar, namesCountForStaticStar, staticsSeparately, starPackages, layout);
    }

    public ImportStyle withClassCountForStar(int count) {
        return new ImportStyle(singleClassImports, count, namesCountForStaticStar, staticsSeparately, starPackages, layout);
    }

    public ImportStyle withNamesCountForStaticStar(int count) {
        return new ImportStyle(singleClassImports, classCountForStar, count, staticsSeparately, starPackages, layout);
    }

    public ImportStyle withStaticsSeparately(boolean separately) {
        return new ImportStyle(singleClassImports, classCountForStar, namesCountForStaticStar, separately, starPackages, layout);
    }

    public ImportStyle withStarPackages(List<StarPackage> packages) {
        return new ImportStyle(singleClassImports, classCountForStar, namesCountForStaticStar, staticsSeparately, packages, layout);
    }

    public ImportStyle withLayout(List<Entry> entries) {
        return new ImportStyle(singleClassImports, classCountForStar, namesCountForStaticStar, staticsSeparately, starPackages, entries);
    }

    /**
     * Whether the classes of a package are always imported with {@code *}.
     */
    public boolean isStarPackage(String packageName) {
        return starPackages.stream().anyMatch(star -> star.matches(packageName));
    }

    public JsonObject toJson() {
        var stars = new ArrayList<JsonValue>();
        for (var star : starPackages) {
            var json = new LinkedHashMap<String, JsonValue>();
            json.put("name", JsonString.of(star.name()));
            json.put("withSubpackages", JsonBoolean.of(star.withSubpackages()));
            stars.add(JsonObject.of(json));
        }
        var entries = new ArrayList<JsonValue>();
        for (var entry : layout) {
            var json = new LinkedHashMap<String, JsonValue>();
            switch (entry) {
                case Group group -> {
                    json.put("package", JsonString.of(group.packageName()));
                    json.put("withSubpackages", JsonBoolean.of(group.withSubpackages()));
                    json.put("static", JsonBoolean.of(group.isStatic()));
                }
                case BlankLine _ -> json.put("blankLine", JsonBoolean.of(true));
            }
            entries.add(JsonObject.of(json));
        }
        var json = new LinkedHashMap<String, JsonValue>();
        json.put("singleClassImports", JsonBoolean.of(singleClassImports));
        json.put("classCountForStar", JsonNumber.of(classCountForStar));
        json.put("namesCountForStaticStar", JsonNumber.of(namesCountForStaticStar));
        json.put("staticsSeparately", JsonBoolean.of(staticsSeparately));
        json.put("starPackages", JsonArray.of(stars));
        json.put("layout", JsonArray.of(entries));
        return JsonObject.of(json);
    }

    /**
     * A style as the settings file keeps it, each member missing or of another kind read as its default; a layout or a
     * list of packages that is missing is the default one, and an empty one stays empty.
     */
    public static ImportStyle fromJson(JsonValue json) {
        if (!(json instanceof JsonObject)) {
            return DEFAULT;
        }
        var stars = DEFAULT.starPackages();
        if (JsonData.member(json, "starPackages") instanceof JsonArray array) {
            var read = new ArrayList<StarPackage>();
            for (var item : array.asList()) {
                var name = JsonData.string(item, "name", "");
                if (!clean(name).isEmpty()) {
                    read.add(new StarPackage(name, JsonData.bool(item, "withSubpackages", false)));
                }
            }
            stars = read;
        }
        var layout = DEFAULT.layout();
        if (JsonData.member(json, "layout") instanceof JsonArray array) {
            var read = new ArrayList<Entry>();
            for (var item : array.asList()) {
                if (JsonData.bool(item, "blankLine", false)) {
                    read.add(new BlankLine());
                } else if (item instanceof JsonObject) {
                    read.add(new Group(
                        JsonData.string(item, "package", ""),
                        JsonData.bool(item, "withSubpackages", true),
                        JsonData.bool(item, "static", false)
                    ));
                }
            }
            layout = read;
        }
        return new ImportStyle(
            JsonData.bool(json, "singleClassImports", DEFAULT.singleClassImports()),
            JsonData.integer(json, "classCountForStar", DEFAULT.classCountForStar()),
            JsonData.integer(json, "namesCountForStaticStar", DEFAULT.namesCountForStaticStar()),
            JsonData.bool(json, "staticsSeparately", DEFAULT.staticsSeparately()),
            stars,
            layout
        );
    }

    /**
     * A layout with groups for all other imports, plain and static, where it has none, so every import has a place: at
     * the end, after a blank line.
     */
    private static List<Entry> withAllOthers(List<Entry> layout) {
        var entries = new ArrayList<Entry>(layout);
        for (var isStatic : List.of(false, true)) {
            var present = entries.stream()
                .anyMatch(
                    entry -> (entry instanceof Group group) && group.isAllOthers() && (group.isStatic() == isStatic)
                );
            if (!present) {
                if (!entries.isEmpty() && !(entries.getLast() instanceof BlankLine)) {
                    entries.add(new BlankLine());
                }
                entries.add(new Group("", true, isStatic));
            }
        }
        return List.copyOf(entries);
    }

    /**
     * A package name without spaces, and without a {@code .*} or a dot at its end.
     */
    private static String clean(String name) {
        var cleaned = (name == null) ? "" : name.strip();
        if (cleaned.endsWith(".*")) {
            cleaned = cleaned.substring(0, cleaned.length() - 2);
        }
        while (cleaned.endsWith(".")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        return cleaned;
    }
}
