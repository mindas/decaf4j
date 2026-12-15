package decaf4j.views;

import decaf4j.models.IdeSettings;
import decaf4j.models.ImportStyle;
import decaf4j.models.JavaCodeStyle;

/**
 * The code style and the import style in use, which Reformat Code and Optimize Imports follow: those of the IDE's
 * settings, put in use when decaf4j starts and when the Settings dialog applies new ones.
 */
final class CodeStyles {

    private static volatile JavaCodeStyle java = JavaCodeStyle.DEFAULT;
    private static volatile ImportStyle imports = ImportStyle.DEFAULT;

    private CodeStyles() {
    }

    static void setUp(IdeSettings settings) {
        use(settings.javaStyle(), settings.importStyle());
    }

    static void use(JavaCodeStyle javaStyle, ImportStyle importStyle) {
        java = javaStyle;
        imports = importStyle;
    }

    static JavaCodeStyle java() {
        return java;
    }

    static ImportStyle imports() {
        return imports;
    }
}
