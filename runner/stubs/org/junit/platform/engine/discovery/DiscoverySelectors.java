package org.junit.platform.engine.discovery;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

public final class DiscoverySelectors {

    public static ClassSelector selectClass(Class<?> clazz) {
        return null;
    }

    public static MethodSelector selectMethod(Class<?> javaClass, Method method) {
        return null;
    }

    public static PackageSelector selectPackage(String packageName) {
        return null;
    }

    public static UniqueIdSelector selectUniqueId(String uniqueId) {
        return null;
    }

    public static List<ClasspathRootSelector> selectClasspathRoots(Set<Path> classpathRoots) {
        return null;
    }
}
