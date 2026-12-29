# decaf4j's test runner

`decaf4j/testrunner` runs in the JVM of a project's tests, not in decaf4j's: it runs them with the JUnit on their
classpath and tells decaf4j how they go over a loopback socket, a JSON object a line. `build.sh` compiles it for Java 8,
so tests on any newer JDK can use it, into `out/testrunner`.

`stubs` declares the few JUnit classes and methods it calls, without code, so decaf4j needs no JUnit to be built. They are
only compiled against: neither their class files nor JUnit come with decaf4j.
