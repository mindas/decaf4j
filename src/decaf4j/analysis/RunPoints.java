package decaf4j.analysis;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import decaf4j.analysis.FileAnalysis.RunPoint;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

/**
 * Finds what of a file can be run: its {@code main} method, and its JUnit tests. A test method has JUnit 4's
 * {@code @Test}, or an annotation that is JUnit 5's {@code @Testable} or is annotated with it, as all of JUnit 5's test
 * annotations are and a project's own made of them; or is a {@code test…} method of a JUnit 3 {@code TestCase}. A class
 * is a test when it has or inherits one, holds nested ones, or has JUnit 4's {@code @RunWith} or a suite's annotation.
 */
final class RunPoints {

    private static final String JUNIT_4 = "org.junit.Test";
    private static final String TESTABLE = "org.junit.platform.commons.annotation.Testable";
    private static final String RUN_WITH = "org.junit.runner.RunWith";
    private static final String NESTED = "org.junit.jupiter.api.Nested";
    private static final String TEST_CASE = "junit.framework.TestCase";

    private final JavaAnalyzer.Context context;
    private final Trees trees;
    private final Elements elements;
    private final Types types;
    private final CompilationUnitTree unit;
    private final List<RunPoint> found = new ArrayList<>();

    private RunPoints(JavaAnalyzer.Context context, CompilationUnitTree unit) {
        this.context = context;
        trees = context.trees;
        elements = context.elements;
        types = context.types;
        this.unit = unit;
    }

    /**
     * What of a file javac has analysed can be run, in the order it is declared.
     */
    static List<RunPoint> of(JavaAnalyzer.Context context, CompilationUnitTree unit) {
        var points = new RunPoints(context, unit);
        points.scan();
        return points.found;
    }

    private void scan() {
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                if ((trees.getElement(getCurrentPath()) instanceof TypeElement type) && isTest(type)) {
                    add(RunPoint.Kind.TEST_CLASS, tree, type, type, null, null);
                }
                return super.visitClass(tree, unused);
            }

            @Override
            public Void visitMethod(MethodTree tree, Void unused) {
                if (trees.getElement(getCurrentPath()) instanceof ExecutableElement method) {
                    var type = (TypeElement) method.getEnclosingElement();
                    if (isMain(type, method)) {
                        add(RunPoint.Kind.MAIN, tree, method, type, "main", null);
                    } else if (isTestMethod(type, method) && isTest(type)) {
                        add(RunPoint.Kind.TEST_METHOD, tree, method, type, method.getSimpleName().toString(), parameters(method));
                    }
                }
                // Classes inside a method cannot be run.
                return null;
            }
        }.scan(unit, null);
    }

    private void add(RunPoint.Kind kind, Tree tree, Element element, TypeElement type, String method, String parameters) {
        if (!(context.declaration(element) instanceof Declaration.InSource(_, var name, _))) {
            return;
        }
        var lines = context.lines(unit);
        var start = lines.pos(context.positions.getStartPosition(tree));
        var end = lines.pos(context.positions.getEndPosition(tree));
        found.add(
            new RunPoint(
                kind,
                name,
                start,
                end,
                elements.getBinaryName(type).toString(),
                method,
                parameters
            )
        );
    }

    /**
     * Whether a method starts a program as decaf4j runs files: {@code main} of the class named as its file, static with
     * the arguments, or as Java 25 has it, without either.
     */
    private boolean isMain(TypeElement type, ExecutableElement method) {
        if (!method.getSimpleName().contentEquals("main") || (method.getReturnType().getKind() != TypeKind.VOID)) {
            return false;
        }
        var file = unit.getSourceFile().getName();
        var fileName = file.substring(Math.max(file.lastIndexOf('/'), file.lastIndexOf('\\')) + 1).replaceFirst("\\.java$", "");
        var top = type.getEnclosingElement().getKind() == ElementKind.PACKAGE;
        if (!top || !type.getSimpleName().contentEquals(fileName) || method.getModifiers().contains(Modifier.PRIVATE)) {
            return false;
        }
        var parameters = method.getParameters();
        var plain = method.getModifiers().containsAll(Set.of(Modifier.PUBLIC, Modifier.STATIC));
        var modern = elements.getTypeElement("java.lang.IO") != null;
        if (parameters.isEmpty()) {
            return modern;
        }
        var first = parameters.getFirst().asType().toString().replace("...", "[]");
        var arguments = (parameters.size() == 1) && first.equals("java.lang.String[]");
        return arguments && (plain || modern);
    }

    private boolean isTest(TypeElement type) {
        return isTest(type, new HashSet<>());
    }

    private boolean isTest(TypeElement type, Set<TypeElement> seen) {
        var isClass = (type.getKind() == ElementKind.CLASS) || (type.getKind() == ElementKind.RECORD);
        if (!isClass || !seen.add(type)) {
            return false;
        }
        if (type.getModifiers().contains(Modifier.ABSTRACT) || type.getSimpleName().isEmpty()) {
            return false;
        }
        for (var each : elements.getAllAnnotationMirrors(type)) {
            var annotation = (TypeElement) each.getAnnotationType().asElement();
            if (annotation.getQualifiedName().contentEquals(RUN_WITH) || isTestable(annotation, new HashSet<>())) {
                return true;
            }
        }
        for (var method : ElementFilter.methodsIn(elements.getAllMembers(type))) {
            if (isTestMethod(type, method)) {
                return true;
            }
        }
        for (var nested : ElementFilter.typesIn(type.getEnclosedElements())) {
            if (has(nested, NESTED) && isTest(nested, seen)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a method {@code type} has, or inherits, is a test.
     */
    private boolean isTestMethod(TypeElement type, ExecutableElement method) {
        var modifiers = method.getModifiers();
        if (modifiers.contains(Modifier.PRIVATE) || modifiers.contains(Modifier.STATIC) || modifiers.contains(Modifier.ABSTRACT)) {
            return false;
        }
        for (var each : method.getAnnotationMirrors()) {
            var annotation = (TypeElement) each.getAnnotationType().asElement();
            if (annotation.getQualifiedName().contentEquals(JUNIT_4) || isTestable(annotation, new HashSet<>())) {
                return true;
            }
        }
        var ancient = method.getSimpleName().toString().startsWith("test") &&
            method.getParameters().isEmpty() &&
            modifiers.contains(Modifier.PUBLIC);
        var testCase = ancient ? elements.getTypeElement(TEST_CASE) : null;
        return (testCase != null) && types.isSubtype(type.asType(), testCase.asType());
    }

    /**
     * Whether an annotation is JUnit 5's {@code @Testable}, or annotated with it at any remove.
     */
    private static boolean isTestable(TypeElement annotation, Set<TypeElement> seen) {
        if (annotation.getQualifiedName().contentEquals(TESTABLE)) {
            return true;
        }
        if (!seen.add(annotation) || annotation.getQualifiedName().toString().startsWith("java.lang.")) {
            return false;
        }
        for (var each : annotation.getAnnotationMirrors()) {
            if (isTestable((TypeElement) each.getAnnotationType().asElement(), seen)) {
                return true;
            }
        }
        return false;
    }

    private static boolean has(Element element, String annotation) {
        return element.getAnnotationMirrors().stream()
            .map(each -> (TypeElement) each.getAnnotationType().asElement())
            .anyMatch(each -> each.getQualifiedName().contentEquals(annotation));
    }

    /**
     * A method's parameter types as the test runner tells overloads apart: without type arguments.
     */
    private String parameters(ExecutableElement method) {
        return method.getParameters().stream()
            .map(parameter -> types.erasure(parameter.asType()).toString())
            .collect(Collectors.joining(","));
    }
}
