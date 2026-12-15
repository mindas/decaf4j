package decaf4j.models;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jdk.incubator.json.JsonBoolean;
import jdk.incubator.json.JsonNumber;
import jdk.incubator.json.JsonObject;
import jdk.incubator.json.JsonString;
import jdk.incubator.json.JsonValue;

/**
 * How Reformat Code lays Java out: indents, spaces, braces, wrapping and blank lines, a value for each {@link Setting}.
 * The settings, their names and their defaults are IntelliJ IDEA's (its Java code style), so code reformatted here
 * looks as it would there. Kept in the IDE settings as an object of the settings whose values are not the defaults:
 *
 * <pre>
 * "java": {
 *   "continuationIndent": 4,
 *   "rightMargin": 140,
 *   "callArgumentsWrap": "chopIfLong"
 * }
 * </pre>
 */
public value record JavaCodeStyle(Map<Setting, Object> values) {

    /**
     * The kind of every on-off setting; declared before {@link #DEFAULT}, which needs the settings made with it.
     */
    private static final Flag FLAG = new Flag();

    public static final JavaCodeStyle DEFAULT = new JavaCodeStyle(Map.of());

    /**
     * The settings' pages, in the order the Settings dialog shows them.
     */
    public enum Section {
        TABS("Tabs and Indents"),
        SPACES("Spaces"),
        WRAPPING("Wrapping and Braces"),
        BLANK_LINES("Blank Lines");

        private final String label;

        Section(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * How a list (a method's parameters, a call's arguments) is wrapped when it does not fit within the right margin.
     */
    public enum Wrap {
        NEVER("Do not wrap", "never"),
        IF_LONG("Wrap if long", "ifLong"),
        CHOP_IF_LONG("Chop down if long", "chopIfLong");

        private final String label;
        private final String key;

        Wrap(String label, String key) {
            this.label = label;
            this.key = key;
        }

        @Override
        public String toString() {
            return label;
        }

        public String key() {
            return key;
        }
    }

    /**
     * Where a block's opening brace goes.
     */
    public enum Brace {
        END_OF_LINE("End of line", "endOfLine"),
        NEXT_LINE("Next line", "nextLine");

        private final String label;
        private final String key;

        Brace(String label, String key) {
            this.label = label;
            this.key = key;
        }

        @Override
        public String toString() {
            return label;
        }

        public String key() {
            return key;
        }
    }

    /**
     * What a setting holds: a yes or no, a number from {@code min} to {@code max}, or one of an enum's choices.
     */
    public sealed interface Kind permits Flag, Range, Choice {
    }

    public value record Flag() implements Kind {
    }

    public value record Range(int min, int max) implements Kind {
    }

    public value record Choice(List<? extends Enum<?>> options) implements Kind {
    }

    /**
     * One setting: its name in the settings file, the page and the group of that page it is shown in, its label, what
     * it holds and its default, IntelliJ IDEA's.
     */
    public enum Setting {
        USE_TAB_CHARACTER("useTabCharacter", Section.TABS, "", "Use tab character", FLAG, false),
        TAB_SIZE("tabSize", Section.TABS, "", "Tab size", new Range(1, 16), 4),
        INDENT("indent", Section.TABS, "", "Indent", new Range(0, 16), 4),
        CONTINUATION_INDENT("continuationIndent", Section.TABS, "", "Continuation indent", new Range(0, 32), 8),
        INDENT_CASE_BRANCHES("indentCaseBranches", Section.TABS, "", "Indent 'case' branches", FLAG, true),

        SPACE_BEFORE_METHOD_DECLARATION_PARENS(
            "spaceBeforeMethodDeclarationParentheses",
            Section.SPACES,
            "Before parentheses",
            "Method declaration parentheses",
            FLAG,
            false
        ),
        SPACE_BEFORE_METHOD_CALL_PARENS(
            "spaceBeforeMethodCallParentheses",
            Section.SPACES,
            "Before parentheses",
            "Method call parentheses",
            FLAG,
            false
        ),
        SPACE_BEFORE_IF_PARENS("spaceBeforeIfParentheses", Section.SPACES, "Before parentheses", "'if' parentheses", FLAG, true),
        SPACE_BEFORE_FOR_PARENS("spaceBeforeForParentheses", Section.SPACES, "Before parentheses", "'for' parentheses", FLAG, true),
        SPACE_BEFORE_WHILE_PARENS("spaceBeforeWhileParentheses", Section.SPACES, "Before parentheses", "'while' parentheses", FLAG, true),
        SPACE_BEFORE_SWITCH_PARENS(
            "spaceBeforeSwitchParentheses",
            Section.SPACES,
            "Before parentheses",
            "'switch' parentheses",
            FLAG,
            true
        ),
        SPACE_BEFORE_TRY_PARENS("spaceBeforeTryParentheses", Section.SPACES, "Before parentheses", "'try' parentheses", FLAG, true),
        SPACE_BEFORE_CATCH_PARENS("spaceBeforeCatchParentheses", Section.SPACES, "Before parentheses", "'catch' parentheses", FLAG, true),
        SPACE_BEFORE_SYNCHRONIZED_PARENS(
            "spaceBeforeSynchronizedParentheses",
            Section.SPACES,
            "Before parentheses",
            "'synchronized' parentheses",
            FLAG,
            true
        ),
        SPACE_BEFORE_ANNOTATION_PARENS(
            "spaceBeforeAnnotationParentheses",
            Section.SPACES,
            "Before parentheses",
            "Annotation parameters",
            FLAG,
            false
        ),

        SPACE_AROUND_ASSIGNMENT("spaceAroundAssignment", Section.SPACES, "Around operators", "Assignment operators (=, +=, …)", FLAG, true),
        SPACE_AROUND_LOGICAL("spaceAroundLogical", Section.SPACES, "Around operators", "Logical operators (&&, ||)", FLAG, true),
        SPACE_AROUND_EQUALITY("spaceAroundEquality", Section.SPACES, "Around operators", "Equality operators (==, !=)", FLAG, true),
        SPACE_AROUND_RELATIONAL(
            "spaceAroundRelational",
            Section.SPACES,
            "Around operators",
            "Relational operators (<, >, <=, >=)",
            FLAG,
            true
        ),
        SPACE_AROUND_BITWISE("spaceAroundBitwise", Section.SPACES, "Around operators", "Bitwise operators (&, |, ^)", FLAG, true),
        SPACE_AROUND_ADDITIVE("spaceAroundAdditive", Section.SPACES, "Around operators", "Additive operators (+, -)", FLAG, true),
        SPACE_AROUND_MULTIPLICATIVE(
            "spaceAroundMultiplicative",
            Section.SPACES,
            "Around operators",
            "Multiplicative operators (*, /, %)",
            FLAG,
            true
        ),
        SPACE_AROUND_SHIFT("spaceAroundShift", Section.SPACES, "Around operators", "Shift operators (<<, >>, >>>)", FLAG, true),
        SPACE_AROUND_UNARY("spaceAroundUnary", Section.SPACES, "Around operators", "Unary operators (!, -, +, ++, --)", FLAG, false),
        SPACE_AROUND_LAMBDA_ARROW("spaceAroundLambdaArrow", Section.SPACES, "Around operators", "Lambda arrow", FLAG, true),
        SPACE_AROUND_METHOD_REFERENCE(
            "spaceAroundMethodReference",
            Section.SPACES,
            "Around operators",
            "Method reference double colon",
            FLAG,
            false
        ),

        SPACE_BEFORE_CLASS_LBRACE("spaceBeforeClassLeftBrace", Section.SPACES, "Before left brace", "Class left brace", FLAG, true),
        SPACE_BEFORE_METHOD_LBRACE("spaceBeforeMethodLeftBrace", Section.SPACES, "Before left brace", "Method left brace", FLAG, true),
        SPACE_BEFORE_BLOCK_LBRACE(
            "spaceBeforeBlockLeftBrace",
            Section.SPACES,
            "Before left brace",
            "Statement left brace ('if', 'for', 'try', …)",
            FLAG,
            true
        ),
        SPACE_BEFORE_ARRAY_INITIALIZER_LBRACE(
            "spaceBeforeArrayInitializerLeftBrace",
            Section.SPACES,
            "Before left brace",
            "Array initializer left brace",
            FLAG,
            false
        ),

        SPACE_BEFORE_ELSE("spaceBeforeElse", Section.SPACES, "Before keywords", "'else' keyword", FLAG, true),
        SPACE_BEFORE_WHILE("spaceBeforeWhile", Section.SPACES, "Before keywords", "'while' keyword", FLAG, true),
        SPACE_BEFORE_CATCH("spaceBeforeCatch", Section.SPACES, "Before keywords", "'catch' keyword", FLAG, true),
        SPACE_BEFORE_FINALLY("spaceBeforeFinally", Section.SPACES, "Before keywords", "'finally' keyword", FLAG, true),

        SPACE_WITHIN_PARENS("spaceWithinParentheses", Section.SPACES, "Within", "Grouping parentheses", FLAG, false),
        SPACE_WITHIN_METHOD_CALL_PARENS(
            "spaceWithinMethodCallParentheses",
            Section.SPACES,
            "Within",
            "Method call parentheses",
            FLAG,
            false
        ),
        SPACE_WITHIN_EMPTY_METHOD_CALL_PARENS(
            "spaceWithinEmptyMethodCallParentheses",
            Section.SPACES,
            "Within",
            "Empty method call parentheses",
            FLAG,
            false
        ),
        SPACE_WITHIN_METHOD_DECLARATION_PARENS(
            "spaceWithinMethodDeclarationParentheses",
            Section.SPACES,
            "Within",
            "Method declaration parentheses",
            FLAG,
            false
        ),
        SPACE_WITHIN_CONTROL_PARENS(
            "spaceWithinControlParentheses",
            Section.SPACES,
            "Within",
            "'if', 'for', 'while', 'switch', 'try', 'catch', 'synchronized' parentheses",
            FLAG,
            false
        ),
        SPACE_WITHIN_CAST_PARENS("spaceWithinCastParentheses", Section.SPACES, "Within", "Type cast parentheses", FLAG, false),
        SPACE_WITHIN_ANNOTATION_PARENS("spaceWithinAnnotationParentheses", Section.SPACES, "Within", "Annotation parentheses", FLAG, false),
        SPACE_WITHIN_BRACKETS("spaceWithinBrackets", Section.SPACES, "Within", "Brackets", FLAG, false),
        SPACE_WITHIN_ARRAY_INITIALIZER_BRACES(
            "spaceWithinArrayInitializerBraces",
            Section.SPACES,
            "Within",
            "Array initializer braces",
            FLAG,
            false
        ),
        SPACE_WITHIN_EMPTY_ARRAY_INITIALIZER_BRACES(
            "spaceWithinEmptyArrayInitializerBraces",
            Section.SPACES,
            "Within",
            "Empty array initializer braces",
            FLAG,
            false
        ),
        SPACE_WITHIN_BRACES("spaceWithinBraces", Section.SPACES, "Within", "Code braces of a block kept in one line", FLAG, false),

        SPACE_AROUND_TERNARY_QUESTION("spaceAroundTernaryQuestion", Section.SPACES, "In ternary operator", "Around '?'", FLAG, true),
        SPACE_AROUND_TERNARY_COLON("spaceAroundTernaryColon", Section.SPACES, "In ternary operator", "Around ':'", FLAG, true),

        SPACE_AFTER_TYPE_ARGUMENT_COMMA("spaceAfterTypeArgumentComma", Section.SPACES, "Type arguments", "After comma", FLAG, true),

        SPACE_BEFORE_COMMA("spaceBeforeComma", Section.SPACES, "Other", "Before comma", FLAG, false),
        SPACE_AFTER_COMMA("spaceAfterComma", Section.SPACES, "Other", "After comma", FLAG, true),
        SPACE_AFTER_FOR_SEMICOLON("spaceAfterForSemicolon", Section.SPACES, "Other", "After 'for' semicolon", FLAG, true),
        SPACE_AFTER_TYPE_CAST("spaceAfterTypeCast", Section.SPACES, "Other", "After type cast", FLAG, true),
        SPACE_AROUND_FOREACH_COLON("spaceAroundForeachColon", Section.SPACES, "Other", "Around colon in for-each", FLAG, true),

        RIGHT_MARGIN("rightMargin", Section.WRAPPING, "", "Hard wrap at (right margin)", new Range(20, 1000), 120),

        KEEP_LINE_BREAKS("keepLineBreaks", Section.WRAPPING, "Keep when reformatting", "Line breaks", FLAG, true),
        KEEP_FIRST_COLUMN_COMMENTS(
            "keepFirstColumnComments",
            Section.WRAPPING,
            "Keep when reformatting",
            "Comments at first column",
            FLAG,
            true
        ),
        KEEP_SIMPLE_BLOCKS_IN_ONE_LINE(
            "keepSimpleBlocksInOneLine",
            Section.WRAPPING,
            "Keep when reformatting",
            "Simple blocks in one line",
            FLAG,
            false
        ),
        KEEP_SIMPLE_METHODS_IN_ONE_LINE(
            "keepSimpleMethodsInOneLine",
            Section.WRAPPING,
            "Keep when reformatting",
            "Simple methods in one line",
            FLAG,
            false
        ),
        KEEP_SIMPLE_LAMBDAS_IN_ONE_LINE(
            "keepSimpleLambdasInOneLine",
            Section.WRAPPING,
            "Keep when reformatting",
            "Simple lambdas in one line",
            FLAG,
            true
        ),
        KEEP_SIMPLE_CLASSES_IN_ONE_LINE(
            "keepSimpleClassesInOneLine",
            Section.WRAPPING,
            "Keep when reformatting",
            "Simple classes in one line",
            FLAG,
            false
        ),

        CLASS_BRACE(
            "classBrace",
            Section.WRAPPING,
            "Braces placement",
            "In class declaration",
            new Choice(List.of(Brace.values())),
            Brace.END_OF_LINE
        ),
        METHOD_BRACE(
            "methodBrace",
            Section.WRAPPING,
            "Braces placement",
            "In method declaration",
            new Choice(List.of(Brace.values())),
            Brace.END_OF_LINE
        ),
        OTHER_BRACE("otherBrace", Section.WRAPPING, "Braces placement", "Other", new Choice(List.of(Brace.values())), Brace.END_OF_LINE),

        ELSE_ON_NEW_LINE("elseOnNewLine", Section.WRAPPING, "Statements", "'else' on new line", FLAG, false),
        WHILE_ON_NEW_LINE("whileOnNewLine", Section.WRAPPING, "Statements", "'while' of 'do' on new line", FLAG, false),
        CATCH_ON_NEW_LINE("catchOnNewLine", Section.WRAPPING, "Statements", "'catch' on new line", FLAG, false),
        FINALLY_ON_NEW_LINE("finallyOnNewLine", Section.WRAPPING, "Statements", "'finally' on new line", FLAG, false),

        PARAMETERS_WRAP(
            "parametersWrap",
            Section.WRAPPING,
            "Method declaration parameters",
            "Wrapping",
            new Choice(List.of(Wrap.values())),
            Wrap.NEVER
        ),
        PARAMETERS_ALIGN("parametersAlign", Section.WRAPPING, "Method declaration parameters", "Align when multiline", FLAG, true),
        PARAMETERS_NEW_LINE_AFTER_PAREN(
            "parametersNewLineAfterParenthesis",
            Section.WRAPPING,
            "Method declaration parameters",
            "New line after '('",
            FLAG,
            false
        ),
        PARAMETERS_RPAREN_ON_NEW_LINE(
            "parametersRightParenthesisOnNewLine",
            Section.WRAPPING,
            "Method declaration parameters",
            "Place ')' on new line",
            FLAG,
            false
        ),

        CALL_ARGUMENTS_WRAP(
            "callArgumentsWrap",
            Section.WRAPPING,
            "Method call arguments",
            "Wrapping",
            new Choice(List.of(Wrap.values())),
            Wrap.NEVER
        ),
        CALL_ARGUMENTS_ALIGN("callArgumentsAlign", Section.WRAPPING, "Method call arguments", "Align when multiline", FLAG, false),
        CALL_ARGUMENTS_NEW_LINE_AFTER_PAREN(
            "callArgumentsNewLineAfterParenthesis",
            Section.WRAPPING,
            "Method call arguments",
            "New line after '('",
            FLAG,
            false
        ),
        CALL_ARGUMENTS_RPAREN_ON_NEW_LINE(
            "callArgumentsRightParenthesisOnNewLine",
            Section.WRAPPING,
            "Method call arguments",
            "Place ')' on new line",
            FLAG,
            false
        ),
        CALL_ARGUMENTS_CHAINED_CALL_ON_NEW_LINE(
            "callArgumentsChainedCallOnNewLine",
            Section.WRAPPING,
            "Method call arguments",
            "Chopped call in a chain starts a line",
            FLAG,
            false
        ),

        CLASS_ANNOTATIONS_ON_OWN_LINE(
            "classAnnotationsOnOwnLine",
            Section.WRAPPING,
            "Annotations",
            "Class annotations on their own lines",
            FLAG,
            true
        ),
        METHOD_ANNOTATIONS_ON_OWN_LINE(
            "methodAnnotationsOnOwnLine",
            Section.WRAPPING,
            "Annotations",
            "Method annotations on their own lines",
            FLAG,
            true
        ),
        FIELD_ANNOTATIONS_ON_OWN_LINE(
            "fieldAnnotationsOnOwnLine",
            Section.WRAPPING,
            "Annotations",
            "Field annotations on their own lines",
            FLAG,
            true
        ),

        KEEP_BLANK_LINES_IN_DECLARATIONS(
            "keepBlankLinesInDeclarations",
            Section.BLANK_LINES,
            "Keep maximum blank lines",
            "In declarations",
            new Range(0, 20),
            2
        ),
        KEEP_BLANK_LINES_IN_CODE("keepBlankLinesInCode", Section.BLANK_LINES, "Keep maximum blank lines", "In code", new Range(0, 20), 2),
        KEEP_BLANK_LINES_BEFORE_RBRACE(
            "keepBlankLinesBeforeRightBrace",
            Section.BLANK_LINES,
            "Keep maximum blank lines",
            "Before '}'",
            new Range(0, 20),
            2
        ),

        BLANK_LINES_AFTER_PACKAGE(
            "blankLinesAfterPackage",
            Section.BLANK_LINES,
            "Minimum blank lines",
            "After package statement",
            new Range(0, 20),
            1
        ),
        BLANK_LINES_BEFORE_IMPORTS(
            "blankLinesBeforeImports",
            Section.BLANK_LINES,
            "Minimum blank lines",
            "Before imports",
            new Range(0, 20),
            1
        ),
        BLANK_LINES_AFTER_IMPORTS(
            "blankLinesAfterImports",
            Section.BLANK_LINES,
            "Minimum blank lines",
            "After imports",
            new Range(0, 20),
            1
        ),
        BLANK_LINES_AROUND_CLASS("blankLinesAroundClass", Section.BLANK_LINES, "Minimum blank lines", "Around class", new Range(0, 20), 1),
        BLANK_LINES_AFTER_CLASS_HEADER(
            "blankLinesAfterClassHeader",
            Section.BLANK_LINES,
            "Minimum blank lines",
            "After class header",
            new Range(0, 20),
            0
        ),
        BLANK_LINES_BEFORE_CLASS_END(
            "blankLinesBeforeClassEnd",
            Section.BLANK_LINES,
            "Minimum blank lines",
            "Before class end",
            new Range(0, 20),
            0
        ),
        BLANK_LINES_AROUND_FIELD("blankLinesAroundField", Section.BLANK_LINES, "Minimum blank lines", "Around field", new Range(0, 20), 0),
        BLANK_LINES_AROUND_METHOD(
            "blankLinesAroundMethod",
            Section.BLANK_LINES,
            "Minimum blank lines",
            "Around method",
            new Range(0, 20),
            1
        ),
        BLANK_LINES_BEFORE_METHOD_BODY(
            "blankLinesBeforeMethodBody",
            Section.BLANK_LINES,
            "Minimum blank lines",
            "Before method body",
            new Range(0, 20),
            0
        );

        private final String key;
        private final Section section;
        private final String group;
        private final String label;
        private final Kind kind;
        private final Object defaultValue;

        Setting(String key, Section section, String group, String label, Kind kind, Object defaultValue) {
            this.key = key;
            this.section = section;
            this.group = group;
            this.label = label;
            this.kind = kind;
            this.defaultValue = defaultValue;
        }

        /**
         * Its name in the settings file.
         */
        public String key() {
            return key;
        }

        public Section section() {
            return section;
        }

        /**
         * The heading it is shown under on its page; empty for none.
         */
        public String group() {
            return group;
        }

        public String label() {
            return label;
        }

        public Kind kind() {
            return kind;
        }

        public Object defaultValue() {
            return defaultValue;
        }

        /**
         * The setting with that name in the settings file, or null when there is none.
         */
        public static Setting byKey(String key) {
            for (var setting : values()) {
                if (setting.key.equals(key)) {
                    return setting;
                }
            }
            return null;
        }

        /**
         * A value as this setting holds it: a number clamped to its range, an enum choice of its own; null when the value
         * is not one it can hold.
         */
        Object accept(Object value) {
            if (value == null) {
                return null;
            }
            return switch (kind) {
                case Flag _ -> (value instanceof Boolean flag) ? flag : null;
                case Range(var min, var max) -> (value instanceof Integer number) ? Math.clamp(number, min, max) : null;
                case Choice(var options) -> options.contains(value) ? value : null;
            };
        }
    }

    /**
     * Values for the settings named in {@code values}; the others take their defaults, and a value a setting cannot hold
     * is taken as its default too.
     */
    public JavaCodeStyle {
        var all = new EnumMap<Setting, Object>(Setting.class);
        for (var setting : Setting.values()) {
            var given = (values == null) ? null : setting.accept(values.get(setting));
            all.put(setting, (given == null) ? setting.defaultValue() : given);
        }
        values = Map.copyOf(all);
    }

    public boolean flag(Setting setting) {
        return (Boolean) values.get(setting);
    }

    public int number(Setting setting) {
        return (Integer) values.get(setting);
    }

    public Wrap wrap(Setting setting) {
        return (Wrap) values.get(setting);
    }

    public Brace brace(Setting setting) {
        return (Brace) values.get(setting);
    }

    public Object value(Setting setting) {
        return values.get(setting);
    }

    public JavaCodeStyle with(Setting setting, Object value) {
        var changed = new EnumMap<Setting, Object>(values);
        changed.put(setting, value);
        return new JavaCodeStyle(changed);
    }

    /**
     * The settings whose values are not the defaults, as the settings file keeps them.
     */
    public JsonObject toJson() {
        var json = new LinkedHashMap<String, JsonValue>();
        for (var setting : Setting.values()) {
            var value = values.get(setting);
            if (!value.equals(setting.defaultValue())) {
                json.put(setting.key(), switch (value) {
                    case Boolean flag -> JsonBoolean.of(flag);
                    case Integer number -> JsonNumber.of(number);
                    case Wrap wrap -> JsonString.of(wrap.key());
                    case Brace brace -> JsonString.of(brace.key());
                    default -> throw new IllegalStateException("A setting of an unknown kind: " + setting);
                });
            }
        }
        return JsonData.object(json);
    }

    /**
     * A style as the settings file keeps it: members it does not know, and values of another kind, are left out.
     */
    public static JavaCodeStyle fromJson(JsonValue json) {
        var values = new EnumMap<Setting, Object>(Setting.class);
        if (json instanceof JsonObject object) {
            for (var entry : object.asMap().entrySet()) {
                var setting = Setting.byKey(entry.getKey());
                if (setting == null) {
                    continue;
                }
                var value = switch (entry.getValue()) {
                    case JsonBoolean flag -> flag.asBoolean();
                    case JsonNumber number -> whole(number);
                    case JsonString text -> choice(setting, text.asString());
                    default -> null;
                };
                if (value != null) {
                    values.put(setting, value);
                }
            }
        }
        return new JavaCodeStyle(values);
    }

    private static Integer whole(JsonNumber number) {
        try {
            return number.asInt();
        } catch (RuntimeException _) {
            return null;
        }
    }

    private static Object choice(Setting setting, String key) {
        if (setting.kind() instanceof Choice(var options)) {
            for (var option : options) {
                var optionKey = switch (option) {
                    case Wrap wrap -> wrap.key();
                    case Brace brace -> brace.key();
                    default -> option.name();
                };
                if (optionKey.equals(key)) {
                    return option;
                }
            }
        }
        return null;
    }
}
