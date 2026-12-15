package decaf4j.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What decaf4j looks for in a Java file besides javac's errors, each of which a project can turn on or off in its
 * settings: javac's own lint warnings, by their {@code -Xlint} keys, and decaf4j's inspections of javac's syntax trees,
 * most with a fix that Alt+Enter offers. {@code id} names an inspection in the project's settings and never changes,
 * and is a compiler warning's {@code -Xlint} key; {@code since} is the oldest release whose code the inspection's fix
 * can be written in (a pattern variable needs 16), so the inspection is left out for older language levels.
 */
public enum Inspection {

    DEPRECATION(
        Group.COMPILER,
        "deprecation",
        "Use of a deprecated API",
        true,
        Level.WARNING,
        0,
        "Warns at each use of a class, method or field marked @Deprecated. javac's -Xlint:deprecation.",
        "compiler.warn.has.been.deprecated"
    ),

    REMOVAL(
        Group.COMPILER,
        "removal",
        "Use of an API marked for removal",
        true,
        Level.WARNING,
        0,
        "Warns at each use of an API marked @Deprecated(forRemoval = true). javac's -Xlint:removal.",
        "compiler.warn.has.been.deprecated.for.removal"
    ),

    UNCHECKED(
        Group.COMPILER,
        "unchecked",
        "Unchecked conversion or call",
        true,
        Level.WARNING,
        0,
        "Warns where generic types are used in a way javac cannot check, such as a raw List assigned to a List<String>. javac's -Xlint:unchecked.",
        "compiler.warn.unchecked.",
        "compiler.warn.prob.found.req"
    ),

    RAW_TYPES(
        Group.COMPILER,
        "rawtypes",
        "Raw type",
        false,
        Level.WARNING,
        0,
        "Warns where a generic class is used without type arguments, as List rather than List<String>. javac's -Xlint:rawtypes.",
        "compiler.warn.raw.class.use"
    ),

    REDUNDANT_CAST(
        Group.COMPILER,
        "cast",
        "Redundant cast",
        true,
        Level.WARNING,
        0,
        "Warns at a cast to the type the expression already has. Fix: remove the cast. javac's -Xlint:cast.",
        "compiler.warn.redundant.cast"
    ),

    EMPTY_IF(
        Group.COMPILER,
        "empty",
        "Empty statement after if",
        true,
        Level.WARNING,
        0,
        "Warns at if (...); whose body is an empty statement. javac's -Xlint:empty.",
        "compiler.warn.empty.if"
    ),

    DIVISION_BY_ZERO(
        Group.COMPILER,
        "divzero",
        "Division by zero",
        true,
        Level.WARNING,
        0,
        "Warns at an integer division or remainder by the constant 0. javac's -Xlint:divzero.",
        "compiler.warn.div.zero"
    ),

    FALLTHROUGH(
        Group.COMPILER,
        "fallthrough",
        "Fall-through into the next case",
        false,
        Level.WARNING,
        0,
        "Warns where a switch case falls through into the next one without a break. javac's -Xlint:fallthrough.",
        "compiler.warn.possible.fall-through.into.case"
    ),

    FINALLY(
        Group.COMPILER,
        "finally",
        "finally that cannot complete",
        true,
        Level.WARNING,
        0,
        "Warns at a finally block that returns or throws, hiding what the try block did. javac's -Xlint:finally.",
        "compiler.warn.finally.cannot.complete"
    ),

    STATIC_VIA_INSTANCE(
        Group.COMPILER,
        "static",
        "Static member reached through an instance",
        true,
        Level.WARNING,
        0,
        "Warns where a static field or method is reached through an expression rather than its class. javac's -Xlint:static.",
        "compiler.warn.static.not.qualified.by.type"
    ),

    OVERRIDES(
        Group.COMPILER,
        "overrides",
        "equals without hashCode, and other override problems",
        true,
        Level.WARNING,
        0,
        "Warns at a class that overrides equals but not hashCode, and at other suspect overrides. javac's -Xlint:overrides.",
        "compiler.warn.override."
    ),

    IDENTITY(
        Group.COMPILER,
        "identity",
        "Value-based class used for its identity",
        true,
        Level.WARNING,
        0,
        "Warns at synchronized on an Integer, a LocalDate or another value-based class. javac's -Xlint:identity.",
        "compiler.warn.attempt.to."
    ),

    LOSSY_CONVERSIONS(
        Group.COMPILER,
        "lossy-conversions",
        "Lossy conversion in a compound assignment",
        false,
        Level.WARNING,
        0,
        "Warns at i += 1.5 and other compound assignments that silently narrow. javac's -Xlint:lossy-conversions.",
        "compiler.warn.possible.loss.of.precision"
    ),

    SERIAL(
        Group.COMPILER,
        "serial",
        "Serializable class without serialVersionUID",
        false,
        Level.WARNING,
        0,
        "Warns at a Serializable class with no serialVersionUID, and other suspect serialization members. javac's -Xlint:serial.",
        "compiler.warn.missing.SVUID",
        "compiler.warn.improper.SVUID",
        "compiler.warn.serial",
        "compiler.warn.ineffectual.serial",
        "compiler.warn.non.serializable"
    ),

    TRY(
        Group.COMPILER,
        "try",
        "try-with-resources problems",
        false,
        Level.WARNING,
        0,
        "Warns at a resource of try-with-resources that is never used, and similar. javac's -Xlint:try.",
        "compiler.warn.try."
    ),

    THIS_ESCAPE(
        Group.COMPILER,
        "this-escape",
        "this escaping a constructor",
        false,
        Level.WARNING,
        0,
        "Warns where a constructor calls a method a subclass could override, before the subclass is set up. javac's -Xlint:this-escape.",
        "compiler.warn.possible.this.escape"
    ),

    DEP_ANN(
        Group.COMPILER,
        "dep-ann",
        "@deprecated without @Deprecated",
        true,
        Level.WARNING,
        0,
        "Warns where Javadoc says @deprecated but the declaration lacks the @Deprecated annotation. javac's -Xlint:dep-ann.",
        "compiler.warn.missing.deprecated.annotation"
    ),

    TEXT_BLOCKS(
        Group.COMPILER,
        "text-blocks",
        "Inconsistent white space in a text block",
        true,
        Level.WARNING,
        0,
        "Warns at a text block that mixes tabs and spaces in its indentation, or whose lines end in spaces. javac's -Xlint:text-blocks.",
        "compiler.warn.inconsistent.white.space.indentation",
        "compiler.warn.trailing.white.space.will.be.removed"
    ),

    DANGLING_DOC_COMMENTS(
        Group.COMPILER,
        "dangling-doc-comments",
        "Dangling documentation comment",
        false,
        Level.WARNING,
        0,
        "Warns at a /** comment that documents nothing. javac's -Xlint:dangling-doc-comments.",
        "compiler.warn.dangling.doc.comment"
    ),

    PREVIEW(
        Group.COMPILER,
        "preview",
        "Use of a preview language feature",
        false,
        Level.WARNING,
        0,
        "Warns at each use of a preview feature, when preview features are on. javac's -Xlint:preview.",
        "compiler.warn.preview."
    ),

    STRING_EQUALITY(
        Group.BUGS,
        "stringEquality",
        "String compared with == or !=",
        true,
        Level.WARNING,
        0,
        "== compares whether two strings are the same object, not whether they hold the same text. Fix: use equals()."
    ),

    ARRAY_EQUALS(
        Group.BUGS,
        "arrayEquals",
        "equals() on arrays",
        true,
        Level.WARNING,
        0,
        "a.equals(b) on arrays compares whether they are the same array, not their elements. Fix: Arrays.equals(a, b)."
    ),

    ARRAY_HASH_CODE(
        Group.BUGS,
        "arrayHashCode",
        "hashCode() on an array",
        true,
        Level.WARNING,
        0,
        "An array's hashCode() comes from its identity, not its elements. Fix: Arrays.hashCode(a)."
    ),

    ARRAY_TO_STRING(
        Group.BUGS,
        "arrayToString",
        "Array turned into a string",
        true,
        Level.WARNING,
        0,
        "An array's toString(), and an array added to a string or printed, give its type and identity ([I@1b6d3586), not its elements. Fix: Arrays.toString(a)."
    ),

    VALUE_EQUALITY(
        Group.BUGS,
        "valueEquality",
        "Boxed numbers, Optionals or big numbers compared with ==",
        true,
        Level.WARNING,
        0,
        "== on Integer, Long, Optional, BigDecimal and the like compares whether they are the same object (Integer caches only small values), not their values. Fix: Objects.equals(a, b)."
    ),

    NAN_COMPARISON(
        Group.BUGS,
        "nanComparison",
        "Comparison with NaN",
        true,
        Level.WARNING,
        0,
        "x == Double.NaN is always false, and x != Double.NaN always true. Fix: Double.isNaN(x)."
    ),

    SELF_ASSIGNMENT(
        Group.BUGS,
        "selfAssignment",
        "Variable assigned to itself",
        true,
        Level.WARNING,
        0,
        "x = x does nothing; in a constructor or setter it is usually a field meant to take the parameter of the same name. Fix: this.x = x, or remove it."
    ),

    IDENTICAL_OPERANDS(
        Group.BUGS,
        "identicalOperands",
        "The same expression on both sides of an operator",
        true,
        Level.WARNING,
        0,
        "a == a, a - a, a && a: always the same result, most likely a typo for another variable."
    ),

    RESULT_IGNORED(
        Group.BUGS,
        "resultIgnored",
        "Result of a method on an immutable value ignored",
        true,
        Level.WARNING,
        0,
        "s.trim(), amount.add(tax) and date.plusDays(1) return a new value and leave the old one as it was, and a stream's map() does nothing on its own, so calling them as a statement is lost. Fix: assign the result back."
    ),

    EXCEPTION_NOT_THROWN(
        Group.BUGS,
        "exceptionNotThrown",
        "Exception created but not thrown",
        true,
        Level.WARNING,
        0,
        "new IllegalStateException(...) as a statement creates the exception and drops it. Fix: throw it."
    ),

    LOST_CAUSE(
        Group.BUGS,
        "lostCause",
        "Exception thrown from a catch without its cause",
        true,
        Level.WARNING,
        0,
        "throw new X(\"failed\") in a catch block loses the caught exception and its stack trace. Fix: pass it as the cause, where X has a constructor for that."
    ),

    EMPTY_CATCH(
        Group.BUGS,
        "emptyCatch",
        "Empty catch block",
        true,
        Level.WARNING,
        0,
        "A catch block with no code and no comment swallows the exception silently. Fix (Java 22): name the exception _ to say it is ignored on purpose."
    ),

    NON_SHORT_CIRCUIT(
        Group.BUGS,
        "nonShortCircuit",
        "& or | between booleans",
        true,
        Level.WARNING,
        0,
        "a & b and a | b on booleans evaluate both sides; && and || stop early, which is almost always what is meant. Fix: use && or ||, when the right side has no side effects."
    ),

    ASSIGNMENT_IN_CONDITION(
        Group.BUGS,
        "assignmentInCondition",
        "Assignment used as a condition",
        true,
        Level.WARNING,
        0,
        "if (done = true) assigns rather than compares. Fix: use ==."
    ),

    STRING_BUILDER_CHAR(
        Group.BUGS,
        "stringBuilderChar",
        "new StringBuilder('c')",
        true,
        Level.WARNING,
        0,
        "A char argument is taken as the builder's capacity, so the builder starts empty. Fix: pass a string."
    ),

    THREAD_RUN(
        Group.BUGS,
        "threadRun",
        "Thread.run() called",
        true,
        Level.WARNING,
        0,
        "run() runs the thread's code on the calling thread; start() runs it on the new one. Fix: call start()."
    ),

    INT_OVERFLOW(
        Group.BUGS,
        "intOverflow",
        "int arithmetic stored as long",
        true,
        Level.WARNING,
        0,
        "long millis = days * 24 * 60 * 60 * 1000 multiplies ints, which overflow before the result is widened. Fix: make the first operand a long."
    ),

    INTEGER_DIVISION(
        Group.BUGS,
        "integerDivision",
        "Integer division stored as floating point",
        true,
        Level.WARNING,
        0,
        "double half = count / 2 divides integers and drops the fraction before the result is widened. Fix: make the dividend a double."
    ),

    EQUALS_NOT_OVERRIDING(
        Group.BUGS,
        "equalsNotOverriding",
        "equals() that does not override Object's",
        true,
        Level.WARNING,
        0,
        "equals(Shop other) overloads equals rather than overriding equals(Object), so collections and Objects.equals never call it."
    ),

    BIDI_CHARACTERS(
        Group.BUGS,
        "bidiCharacters",
        "Invisible text-direction characters",
        true,
        Level.WARNING,
        0,
        "Unicode direction controls can make code read differently from how it compiles (Trojan Source). Fix: write them as \\u escapes."
    ),

    UNUSED_IMPORT(
        Group.UNUSED,
        "unusedImport",
        "Unused import",
        true,
        Level.WEAK,
        0,
        "An import that supplies nothing the file uses, Javadoc references included. Fix: remove it, or optimize the imports."
    ),

    UNUSED_VARIABLE(
        Group.UNUSED,
        "unusedVariable",
        "Unused local variable",
        true,
        Level.WEAK,
        0,
        "A local variable that is never read or written after it is declared. Fix: remove it (when its initializer has no side effects), or rename it to _ (Java 22)."
    ),

    UNUSED_PRIVATE_FIELD(
        Group.UNUSED,
        "unusedPrivateField",
        "Unused private field",
        true,
        Level.WEAK,
        0,
        "A private field that nothing reads or writes. Fix: remove it, when its initializer has no side effects."
    ),

    UNUSED_PRIVATE_METHOD(
        Group.UNUSED,
        "unusedPrivateMethod",
        "Unused private method",
        true,
        Level.WEAK,
        0,
        "A private method that nothing calls. Fix: remove it. Methods with annotations, and the serialization ones, are left alone."
    ),

    BOOLEAN_LITERAL_COMPARISON(
        Group.SIMPLIFY,
        "booleanLiteralComparison",
        "Comparison with a boolean literal",
        true,
        Level.WEAK,
        0,
        "x == true is x, and x == false is !x. Fix: simplify."
    ),

    SIMPLIFIABLE_IF(
        Group.SIMPLIFY,
        "simplifiableIf",
        "if statement that returns true or false",
        true,
        Level.WEAK,
        0,
        "if (c) { return true; } else { return false; } is return c;. Fix: replace with a return."
    ),

    SIZE_COMPARED_TO_ZERO(
        Group.SIMPLIFY,
        "sizeComparedToZero",
        "size() or length() compared with 0",
        true,
        Level.WEAK,
        0,
        "list.size() == 0 says more plainly as list.isEmpty(); for collections, maps and strings. Fix: use isEmpty()."
    ),

    LAMBDA_CAN_BE_EXPRESSION(
        Group.SIMPLIFY,
        "lambdaCanBeExpression",
        "Lambda whose body only returns a value",
        true,
        Level.WEAK,
        0,
        "x -> { return f(x); } is x -> f(x). Fix: replace with an expression lambda."
    ),

    SIMPLIFIABLE_CONDITIONAL(
        Group.SIMPLIFY,
        "simplifiableConditional",
        "?: with a boolean literal",
        true,
        Level.WEAK,
        0,
        "c ? true : false is c, and c ? x : false is c && x. Fix: simplify."
    ),

    COLLAPSIBLE_IF(
        Group.SIMPLIFY,
        "collapsibleIf",
        "Nested if statements that can be one",
        true,
        Level.WEAK,
        0,
        "if (a) { if (b) { ... } } with no else is if (a && b) { ... }. Fix: merge them."
    ),

    REDUNDANT_JUMP(
        Group.SIMPLIFY,
        "redundantJump",
        "return or continue that changes nothing",
        true,
        Level.WEAK,
        0,
        "return; at the end of a void method or constructor, continue; at the end of a loop body. Fix: remove it."
    ),

    RETURNED_VARIABLE(
        Group.SIMPLIFY,
        "returnedVariable",
        "Variable returned right after it is set",
        true,
        Level.WEAK,
        0,
        "int total = a + b; return total; is return a + b;. Fix: return the expression."
    ),

    EQUALS_IGNORE_CASE(
        Group.SIMPLIFY,
        "equalsIgnoreCase",
        "Case changed to compare strings",
        true,
        Level.WEAK,
        0,
        "a.toLowerCase().equals(b.toLowerCase()) is a.equalsIgnoreCase(b). Fix: use equalsIgnoreCase."
    ),

    REDUNDANT_STRING_CALL(
        Group.SIMPLIFY,
        "redundantStringCall",
        "String call that can be simpler",
        true,
        Level.WEAK,
        0,
        "s.toString() and s.substring(0) are s, new String(s) is s, s.equals(\"\") is s.isEmpty(), and s.indexOf(\"c\") is s.indexOf('c'). Fix: simplify."
    ),

    OPTIONAL_OR_ELSE(
        Group.SIMPLIFY,
        "optionalOrElse",
        "isPresent() ? get() : other",
        true,
        Level.WEAK,
        0,
        "o.isPresent() ? o.get() : other is o.orElse(other). Fix: use orElse, or orElseGet when other is computed."
    ),

    STREAM_FOR_EACH(
        Group.SIMPLIFY,
        "streamForEach",
        "stream().forEach() on a collection",
        true,
        Level.WEAK,
        0,
        "list.stream().forEach(f) is list.forEach(f). Fix: drop stream()."
    ),

    TO_ARRAY_SIZED(
        Group.SIMPLIFY,
        "toArraySized",
        "toArray(new T[size()])",
        true,
        Level.WEAK,
        0,
        "list.toArray(new String[list.size()]) is no faster than toArray(new String[0]), and says more. Fix: pass an empty array."
    ),

    LAMBDA_TO_METHOD_REFERENCE(
        Group.SIMPLIFY,
        "lambdaCanBeMethodReference",
        "Lambda that can be a method reference",
        true,
        Level.HINT,
        0,
        "s -> s.length() is String::length, and x -> System.out.println(x) is System.out::println. Fix: use the method reference."
    ),

    MISSING_OVERRIDE(
        Group.STYLE,
        "missingOverride",
        "Missing @Override",
        true,
        Level.WEAK,
        0,
        "A method that overrides or implements one of a supertype's, without @Override. Fix: add @Override."
    ),

    MISSING_BRACES(
        Group.STYLE,
        "missingBraces",
        "Statement without braces",
        false,
        Level.WARNING,
        0,
        "An if, else, for, while or do body that is a single statement rather than a block. Fix: add braces."
    ),

    NESTED_CONDITIONAL(
        Group.STYLE,
        "nestedConditional",
        "Nested conditional expression",
        false,
        Level.WARNING,
        0,
        "A ?: inside another ?:, which is hard to read; an if statement says the same more plainly."
    ),

    MIXED_OPERATORS(
        Group.STYLE,
        "mixedOperators",
        "&& and || mixed without parentheses",
        true,
        Level.WEAK,
        0,
        "a && b || c is read wrongly easily; parentheses say which goes first. Fix: put the && in parentheses."
    ),

    QUALIFIED_NAME(
        Group.STYLE,
        "unnecessaryQualifiedName",
        "Fully qualified name that can be imported",
        true,
        Level.WEAK,
        0,
        "java.util.List<String> in code, where an import lets it be List<String>. Fix: import it and use the simple name."
    ),

    FIELD_CAN_BE_FINAL(
        Group.STYLE,
        "fieldCanBeFinal",
        "Private field that can be final",
        true,
        Level.WEAK,
        0,
        "A private field given its value where it is declared and never assigned again. Fix: make it final."
    ),

    LOWERCASE_LONG(
        Group.STYLE,
        "lowercaseLongSuffix",
        "Long literal ending in l",
        true,
        Level.WEAK,
        0,
        "10l looks like 101. Fix: 10L."
    ),

    REDUNDANT_ELSE(
        Group.STYLE,
        "redundantElse",
        "else after return",
        false,
        Level.WEAK,
        0,
        "if (c) { return a; } else { ... }: the else is not needed, as the if returns (or throws, breaks or continues). Fix: remove the else and unindent its block."
    ),

    STRING_CONCAT_IN_LOOP(
        Group.STYLE,
        "stringConcatenationInLoop",
        "String built with += in a loop",
        false,
        Level.WEAK,
        0,
        "Each += copies the whole string, so a loop that builds one this way takes quadratic time; a StringBuilder does not."
    ),

    LOCAL_VARIABLE_CAN_BE_VAR(
        Group.LANGUAGE,
        "localVariableCanBeVar",
        "Local variable type can be var",
        false,
        Level.WEAK,
        10,
        "A local variable whose declared type is the type of its initializer (or of the elements of the loop it is in). Fix: replace the type with var (Java 10)."
    ),

    INSTANCEOF_PATTERN(
        Group.LANGUAGE,
        "instanceofPattern",
        "instanceof followed by a cast",
        true,
        Level.WEAK,
        16,
        "if (o instanceof Shop) { Shop shop = (Shop) o; ... } is if (o instanceof Shop shop) { ... }. Fix: use a pattern variable (Java 16)."
    ),

    STRING_BUFFER(
        Group.LANGUAGE,
        "stringBuffer",
        "StringBuffer as a local variable",
        true,
        Level.WEAK,
        0,
        "A StringBuffer used only inside a method needs none of its locking. Fix: use StringBuilder."
    ),

    FOR_EACH(
        Group.LANGUAGE,
        "forCanBeForEach",
        "Indexed loop that can be for-each",
        true,
        Level.WEAK,
        10,
        "for (int i = 0; i < names.length; i++) that only reads names[i] is for (var name : names). Fix: rewrite it (Java 10, as it uses var)."
    ),

    SWITCH_ARROWS(
        Group.LANGUAGE,
        "switchCanUseArrows",
        "switch with case: and break",
        true,
        Level.HINT,
        14,
        "A switch whose cases each end in break is clearer with case X -> (Java 14), which cannot fall through. Fix: rewrite it."
    );

    /**
     * How a finding is shown: a warning is underlined with a wavy line; a weak warning with a fainter one, for code that
     * works but could be simpler or is unused; a hint is not marked at all, and only Alt+Enter (and the light bulb on the
     * caret's line) offers its fix.
     */
    public enum Level {
        WARNING,
        WEAK,
        HINT
    }

    /**
     * The groups the settings list inspections in.
     */
    public enum Group {
        COMPILER("Compiler warnings (javac)"),
        BUGS("Probable bugs"),
        UNUSED("Unused code"),
        SIMPLIFY("Simplifications"),
        STYLE("Code style"),
        LANGUAGE("Newer Java");

        private final String title;

        Group(String title) {
            this.title = title;
        }

        public String title() {
            return title;
        }
    }

    private final Group group;
    private final String id;
    private final String title;
    private final boolean enabledByDefault;
    private final Level level;
    private final String description;
    private final String lint;
    private final int since;
    private final List<String> codes;

    Inspection(Group group,
               String id,
               String title,
               boolean enabledByDefault,
               Level level,
               int since,
               String description,
               String... codes) {
        this.group = group;
        this.id = id;
        this.title = title;
        this.enabledByDefault = enabledByDefault;
        this.level = level;
        this.since = since;
        this.description = description;
        this.lint = (group == Group.COMPILER) ? id : null;
        this.codes = List.of(codes);
    }

    public Group group() {
        return group;
    }

    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    public boolean enabledByDefault() {
        return enabledByDefault;
    }

    public Level level() {
        return level;
    }

    public String description() {
        return description;
    }

    /**
     * javac's {@code -Xlint} key for the warnings this inspection stands for, or null when it is decaf4j's own.
     */
    public String lint() {
        return lint;
    }

    public boolean isLint() {
        return lint != null;
    }

    /**
     * The oldest release the inspection is for, or 0 for every release.
     */
    public int since() {
        return since;
    }

    /**
     * Whether code for {@code release} can have what this inspection looks for fixed.
     */
    public boolean appliesTo(int release) {
        return release >= since;
    }

    /**
     * The inspection with this id, or null when none has it.
     */
    public static Inspection byId(String id) {
        for (var inspection : values()) {
            if (inspection.id.equals(id)) {
                return inspection;
            }
        }
        return null;
    }

    /**
     * The inspections on, given a project's choices: those it turns on or off by their ids, the rest as they are by
     * default. Ids no inspection has are ignored.
     */
    public static Set<Inspection> enabled(Map<String, Boolean> chosen) {
        var on = EnumSet.noneOf(Inspection.class);
        for (var inspection : values()) {
            if (chosen.getOrDefault(inspection.id, inspection.enabledByDefault)) {
                on.add(inspection);
            }
        }
        return on;
    }

    public static Set<Inspection> defaults() {
        return enabled(Map.of());
    }

    /**
     * javac's {@code -Xlint} option for the lint warnings on, each lint inspection turned on or off by name, so that
     * javac's own defaults (it warns about removal and others unasked) follow the settings too.
     */
    public static String lintOption(Set<Inspection> on) {
        var keys = new ArrayList<String>();
        for (var inspection : values()) {
            if (inspection.isLint()) {
                keys.add(on.contains(inspection) ? inspection.lint : "-" + inspection.lint);
            }
        }
        return "-Xlint:" + String.join(",", keys);
    }

    /**
     * The lint inspection a javac warning comes from, by its diagnostic code, or null when it is none of them: the one
     * with the longest code the warning's starts with, so that a removal warning is not taken for a deprecation one.
     */
    public static Inspection ofWarning(String code) {
        if (code == null) {
            return null;
        }
        Inspection found = null;
        var longest = 0;
        for (var inspection : values()) {
            for (var prefix : inspection.codes) {
                if (code.startsWith(prefix) && (prefix.length() > longest)) {
                    found = inspection;
                    longest = prefix.length();
                }
            }
        }
        return found;
    }
}
