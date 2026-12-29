package decaf4j.models;

import com.google.common.collect.ListMultimap;
import com.google.common.collect.MultimapBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Code to fill in: typed as its {@code abbreviation} and Tab, or put around what is selected. In its text, {@code $NAME:x$}
 * is a place to fill in that starts as {@code x}, the same everywhere {@code $NAME$} is; {@code $END$} is where the caret
 * goes at last, and {@code $SELECTION$} what was selected.
 */
public value record LiveTemplate(String abbreviation, String description, String text) {

    private static final Pattern PLACE = Pattern.compile("\\$([A-Z]+)(?::([^$]*))?\\$");

    /**
     * The name of a loop's index, which {@link #fill} gives the first of {@code i}, {@code j}, {@code k}… not in use.
     */
    private static final String INDEX = "INDEX";

    /**
     * Java's templates, by IntelliJ IDEA's abbreviations.
     */
    public static final List<LiveTemplate> JAVA = List.of(
        new LiveTemplate("main", "main() method", "public static void main(String[] args) {\n    $END$\n}"),
        new LiveTemplate("psvm", "main() method", "public static void main(String[] args) {\n    $END$\n}"),
        new LiveTemplate("sout", "Print to System.out", "System.out.println($END$);"),
        new LiveTemplate("soutv", "Print a value to System.out", "System.out.println(\"$VALUE:value$ = \" + $VALUE$);$END$"),
        new LiveTemplate("souf", "Print formatted to System.out", "System.out.printf(\"$END$\");"),
        new LiveTemplate("serr", "Print to System.err", "System.err.println($END$);"),
        new LiveTemplate(
            "fori",
            "Loop with an index",
            "for (int $INDEX:i$ = 0; $INDEX$ < $LIMIT:count$; $INDEX$++) {\n    $END$\n}"
        ),
        new LiveTemplate("iter", "Loop over a collection or array", "for (var $ITEM:item$ : $ITEMS:items$) {\n    $END$\n}"),
        new LiveTemplate(
            "itar",
            "Loop over an array with an index",
            "for (int $INDEX:i$ = 0; $INDEX$ < $ARRAY:array$.length; $INDEX$++) {\n    var $ITEM:item$ = $ARRAY$[$INDEX$];\n    $END$\n}"
        ),
        new LiveTemplate(
            "itli",
            "Loop over a list with an index",
            "for (int $INDEX:i$ = 0; $INDEX$ < $LIST:list$.size(); $INDEX$++) {\n    var $ITEM:item$ = $LIST$.get($INDEX$);\n    $END$\n}"
        ),
        new LiveTemplate(
            "ritar",
            "Loop over an array backwards",
            "for (int $INDEX:i$ = $ARRAY:array$.length - 1; $INDEX$ >= 0; $INDEX$--) {\n" +
                "    var $ITEM:item$ = $ARRAY$[$INDEX$];\n    $END$\n}"
        ),
        new LiveTemplate("ifn", "If null", "if ($VALUE:value$ == null) {\n    $END$\n}"),
        new LiveTemplate("inn", "If not null", "if ($VALUE:value$ != null) {\n    $END$\n}"),
        new LiveTemplate("inst", "If instance of", "if ($VALUE:value$ instanceof $TYPE:Object$ $NAME:object$) {\n    $END$\n}"),
        new LiveTemplate("lazy", "Set if null", "if ($VALUE:value$ == null) {\n    $VALUE$ = $END$;\n}"),
        new LiveTemplate("lst", "Last element of an array", "$ARRAY:array$[$ARRAY$.length - 1]$END$"),
        new LiveTemplate("mn", "Set to the smaller", "$LEAST:least$ = Math.min($LEAST$, $VALUE:value$);$END$"),
        new LiveTemplate("mx", "Set to the larger", "$MOST:most$ = Math.max($MOST$, $VALUE:value$);$END$"),
        new LiveTemplate("toar", "Collection to array", "$ITEMS:items$.toArray(new $TYPE:Object$[0])$END$"),
        new LiveTemplate("thr", "Throw", "throw new $END$"),
        new LiveTemplate("St", "String", "String $END$"),
        new LiveTemplate("psf", "public static final", "public static final $END$"),
        new LiveTemplate("psfi", "public static final int", "public static final int $END$"),
        new LiveTemplate("psfs", "public static final String", "public static final String $END$"),
        new LiveTemplate("prsf", "private static final", "private static final $END$")
    );

    /**
     * What statements are put in by Surround With.
     */
    public static final List<LiveTemplate> AROUND_STATEMENTS = List.of(
        new LiveTemplate("if", "if", "if ($CONDITION:condition$) {\n    $SELECTION$\n}$END$"),
        new LiveTemplate("if else", "if / else", "if ($CONDITION:condition$) {\n    $SELECTION$\n} else {\n    $END$\n}"),
        new LiveTemplate("while", "while", "while ($CONDITION:condition$) {\n    $SELECTION$\n}$END$"),
        new LiveTemplate("do", "do / while", "do {\n    $SELECTION$\n} while ($CONDITION:condition$);$END$"),
        new LiveTemplate("for", "for", "for (var $ITEM:item$ : $ITEMS:items$) {\n    $SELECTION$\n}$END$"),
        new LiveTemplate(
            "try",
            "try / catch",
            "try {\n    $SELECTION$\n} catch ($EXCEPTION:Exception$ e) {\n    throw new RuntimeException(e);$END$\n}"
        ),
        new LiveTemplate("finally", "try / finally", "try {\n    $SELECTION$\n} finally {\n    $END$\n}"),
        new LiveTemplate(
            "catch",
            "try / catch / finally",
            "try {\n    $SELECTION$\n} catch ($EXCEPTION:Exception$ e) {\n    throw new RuntimeException(e);\n} finally {\n    $END$\n}"
        ),
        new LiveTemplate("synchronized", "synchronized", "synchronized ($LOCK:this$) {\n    $SELECTION$\n}$END$"),
        new LiveTemplate("Runnable", "Runnable", "Runnable $NAME:runnable$ = () -> {\n    $SELECTION$\n};$END$"),
        new LiveTemplate("{}", "{ }", "{\n    $SELECTION$\n}$END$")
    );

    /**
     * What an expression is put in by Surround With.
     */
    public static final List<LiveTemplate> AROUND_EXPRESSION = List.of(
        new LiveTemplate("()", "(expression)", "($SELECTION$)$END$"),
        new LiveTemplate("(())", "((Type) expression)", "(($TYPE:Object$) $SELECTION$)$END$"),
        new LiveTemplate("!", "!(expression)", "!($SELECTION$)$END$")
    );

    /**
     * A stretch of the text filled in, from {@code start} up to {@code end}.
     */
    public value record Place(int start, int end) {
    }

    /**
     * A template's text with its places filled in as they start: where each is, by name, in the order they are gone
     * through, and where the caret goes at last.
     */
    public value record Filled(String text, List<List<Place>> places, int end) {
    }

    /**
     * The template's text, its lines after the first indented by {@code indent}, around {@code selection}; {@code before}
     * is the text it goes after, whose names in use an index avoids.
     */
    public Filled fill(String indent, String selection, String before) {
        var result = new StringBuilder();
        ListMultimap<String, Place> places = MultimapBuilder.linkedHashKeys().arrayListValues().build();
        ListMultimap<String, String> values = MultimapBuilder.linkedHashKeys().arrayListValues().build();
        var end = -1;
        var indented = text.replace("\n", "\n" + indent);
        var matcher = PLACE.matcher(indented);
        var at = 0;
        while (matcher.find()) {
            result.append(indented, at, matcher.start());
            at = matcher.end();
            var name = matcher.group(1);
            if (name.equals("END")) {
                end = result.length();
                continue;
            }
            if (name.equals("SELECTION")) {
                result.append(selection);
                continue;
            }
            if (matcher.group(2) != null) {
                values.put(name, name.equals(INDEX) ? index(before) : matcher.group(2));
            }
            var start = result.length();
            result.append(values.get(name).getFirst());
            places.put(name, new Place(start, result.length()));
        }
        result.append(indented, at, indented.length());
        var ordered = new ArrayList<List<Place>>();
        for (var name : places.keySet()) {
            ordered.add(List.copyOf(places.get(name)));
        }
        return new Filled(result.toString(), ordered, (end < 0) ? result.length() : end);
    }

    /**
     * The first index name no loop around uses: one named on a line above indented less than those after it.
     */
    private static String index(String before) {
        var lines = before.split("\n", -1);
        var least = Integer.MAX_VALUE;
        var around = new StringBuilder();
        for (var i = lines.length - 1; i >= 0; i--) {
            var line = lines[i];
            var indent = line.length() - line.stripLeading().length();
            if ((i == lines.length - 1) || (!line.isBlank() && (indent < least))) {
                least = indent;
                around.append(line).append('\n');
            }
        }
        for (var name : List.of("i", "j", "k", "m", "n")) {
            if (!Pattern.compile("\\b" + name + "\\s*=").matcher(around).find()) {
                return name;
            }
        }
        return "index";
    }
}
