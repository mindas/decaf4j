package decaf4j.syntax;

import com.google.common.io.MoreFiles;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What the lexer and the declaration finder need to know about a language: its keywords, comment syntax and string
 * forms. Chosen by file extension.
 */
public value record Language(String name, Set<String> keywords, String lineComment, int flags) {

    public static final int NO_HIGHLIGHTING = 1;
    public static final int BLOCK_COMMENTS = 1 << 1;
    public static final int DOC_COMMENTS = 1 << 2;
    public static final int TEXT_BLOCKS = 1 << 3;
    public static final int BACKTICK_STRINGS = 1 << 4;
    public static final int IGNORE_CASE = 1 << 5;
    public static final int ASSIGNMENT_DECLARES = 1 << 6;

    public static final Language PLAIN_TEXT = new Language("Plain text", Set.of(), null, NO_HIGHLIGHTING);

    private static final Language JAVA = new Language(
        "Java",
        words(
            "abstract assert boolean break byte case catch char class const continue default do double else enum extends " +
                "final finally float for goto if implements import instanceof int interface long native new package private " +
                "protected public return short static strictfp super switch synchronized this throw throws transient try " +
                "void volatile while var record yield sealed permits true false null"
        ),
        "//",
        BLOCK_COMMENTS | DOC_COMMENTS | TEXT_BLOCKS
    );

    private static final Language KOTLIN = new Language(
        "Kotlin",
        words(
            "as break class continue do else false for fun if in interface is null object package return super this throw " +
                "true try typealias typeof val var when while by catch constructor finally get import init set where " +
                "abstract annotation companion const data enum external final infix inline inner internal lateinit open " +
                "operator out override private protected public reified sealed suspend tailrec vararg"
        ),
        "//",
        BLOCK_COMMENTS | DOC_COMMENTS | TEXT_BLOCKS
    );

    private static final Language SCALA = new Language(
        "Scala",
        words(
            "abstract case catch class def do else extends false final finally for forSome if implicit import lazy match new " +
                "null object override package private protected return sealed super this throw trait try true type val var " +
                "while with yield given using enum then export extension"
        ),
        "//",
        BLOCK_COMMENTS | DOC_COMMENTS | TEXT_BLOCKS
    );

    private static final Language JAVASCRIPT = new Language(
        "JavaScript/TypeScript",
        words(
            "break case catch class const continue debugger default delete do else export extends false finally for function " +
                "if import in instanceof new null return super switch this throw true try typeof var void while with yield let " +
                "static enum await async implements interface package private protected public as from of type namespace " +
                "declare readonly abstract undefined keyof"
        ),
        "//",
        BLOCK_COMMENTS | DOC_COMMENTS | BACKTICK_STRINGS
    );

    private static final Language C = new Language(
        "C/C++",
        words(
            "auto break case char const continue default do double else enum extern float for goto if inline int long register " +
                "return short signed sizeof static struct switch typedef union unsigned void volatile while bool true false " +
                "nullptr class namespace template typename public private protected virtual override new delete this using " +
                "operator friend try catch throw explicit mutable constexpr noexcept include define ifdef ifndef endif pragma"
        ),
        "//",
        BLOCK_COMMENTS | DOC_COMMENTS
    );

    private static final Language GO = new Language(
        "Go",
        words(
            "break case chan const continue default defer else fallthrough for func go goto if import interface map package " +
                "range return select struct switch type var true false nil iota string int int64 bool error byte rune float64 any"
        ),
        "//",
        BLOCK_COMMENTS | BACKTICK_STRINGS
    );

    private static final Language RUST = new Language(
        "Rust",
        words(
            "as break const continue crate else enum extern false fn for if impl in let loop match mod move mut pub ref return " +
                "self Self static struct super trait true type unsafe use where while async await dyn"
        ),
        "//",
        BLOCK_COMMENTS | DOC_COMMENTS
    );

    private static final Language PYTHON = new Language(
        "Python",
        words(
            "False None True and as assert async await break class continue def del elif else except finally for from global " +
                "if import in is lambda nonlocal not or pass raise return try while with yield self"
        ),
        "#",
        TEXT_BLOCKS | ASSIGNMENT_DECLARES
    );

    private static final Language SHELL = new Language(
        "Shell",
        words(
            "if then else elif fi for while until do done case esac function in return export local readonly declare echo exit " +
                "set unset shift source alias"
        ),
        "#",
        0
    );

    private static final Language SQL = new Language(
        "SQL",
        words(
            "select from where and or not insert into values update set delete create table alter drop index join left right " +
                "inner outer on group by order having limit offset as distinct union all null is in like between case when " +
                "then else end primary key foreign references default exists"
        ),
        "--",
        BLOCK_COMMENTS | IGNORE_CASE
    );

    private static final Language JSON = new Language("JSON", words("true false null"), null, 0);

    private static final Language CONFIG = new Language("Config", words("true false null yes no on off"), "#", 0);

    private static final Map<String, Language> BY_EXTENSION = Map.ofEntries(
        Map.entry("java", JAVA),
        Map.entry("groovy", JAVA),
        Map.entry("gradle", JAVA),
        Map.entry("kt", KOTLIN),
        Map.entry("kts", KOTLIN),
        Map.entry("scala", SCALA),
        Map.entry("sc", SCALA),
        Map.entry("sbt", SCALA),
        Map.entry("js", JAVASCRIPT),
        Map.entry("mjs", JAVASCRIPT),
        Map.entry("cjs", JAVASCRIPT),
        Map.entry("jsx", JAVASCRIPT),
        Map.entry("ts", JAVASCRIPT),
        Map.entry("tsx", JAVASCRIPT),
        Map.entry("c", C),
        Map.entry("h", C),
        Map.entry("cc", C),
        Map.entry("cpp", C),
        Map.entry("cxx", C),
        Map.entry("hpp", C),
        Map.entry("hh", C),
        Map.entry("go", GO),
        Map.entry("rs", RUST),
        Map.entry("py", PYTHON),
        Map.entry("sh", SHELL),
        Map.entry("bash", SHELL),
        Map.entry("zsh", SHELL),
        Map.entry("sql", SQL),
        Map.entry("json", JSON),
        Map.entry("yml", CONFIG),
        Map.entry("yaml", CONFIG),
        Map.entry("toml", CONFIG),
        Map.entry("properties", CONFIG),
        Map.entry("ini", CONFIG),
        Map.entry("conf", CONFIG),
        Map.entry("cfg", CONFIG)
    );

    public boolean has(int flag) {
        return (flags & flag) != 0;
    }

    /**
     * Whether this is JavaScript or TypeScript, whose top-level functions Go to Class lists with the classes.
     */
    public boolean isJavaScript() {
        return equals(JAVASCRIPT);
    }

    public boolean isPlain() {
        return has(NO_HIGHLIGHTING);
    }

    public static Language forFile(Path file) {
        var fileName = file.getFileName();
        if (fileName == null) {
            return PLAIN_TEXT;
        }
        var name = fileName.toString().toLowerCase(Locale.ROOT);
        if (name.equals("dockerfile") || name.equals("makefile") || (name.startsWith(".") && name.endsWith("rc"))) {
            return SHELL;
        }
        return BY_EXTENSION.getOrDefault(MoreFiles.getFileExtension(fileName).toLowerCase(Locale.ROOT), PLAIN_TEXT);
    }

    private static Set<String> words(String text) {
        return Set.copyOf(List.of(text.split(" ")));
    }
}
