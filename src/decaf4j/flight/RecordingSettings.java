package decaf4j.flight;

import com.google.common.xml.XmlEscapers;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a recording has in it, written as Flight Recorder's own settings file. The events are few and cheap, so that a
 * server under load is hardly slowed. Those that hold environment variables, system properties and command lines are
 * turned off, as passwords are often there.
 *
 * @param java         the feature release of the JVM to record, such as 11
 * @param allocations  whether to record what is allocated on a JVM older than 16 too, which costs more there
 */
public value record RecordingSettings(int java, boolean allocations) {

    /**
     * The release whose sampling of allocations has a bound on how much it records.
     */
    public static final int CHEAP_ALLOCATIONS = 16;

    /**
     * Waits shorter than this are not recorded.
     */
    private static final String THRESHOLD = "10 ms";

    public boolean hasAllocations() {
        return allocations || (java >= CHEAP_ALLOCATIONS);
    }

    String text() {
        var events = new LinkedHashMap<String, Map<String, String>>();
        events.put("ExecutionSample", Map.of("period", "20 ms"));
        events.put("CPULoad", Map.of("period", "1 s"));
        events.put("JavaThreadStatistics", Map.of("period", "1 s"));
        events.put("ExceptionStatistics", Map.of("period", "1 s"));
        events.put("GCHeapSummary", Map.of());
        events.put("GarbageCollection", Map.of("threshold", "0 ms"));
        for (var wait : WaitKind.values()) {
            for (var event : wait.events()) {
                events.put(event, Map.of("threshold", THRESHOLD, "stackTrace", "true"));
            }
        }
        events.put("JavaErrorThrow", Map.of("stackTrace", "true"));
        events.put("DataLoss", Map.of());
        if (java >= CHEAP_ALLOCATIONS) {
            events.put("ObjectAllocationSample", Map.of("throttle", "150/s", "stackTrace", "true"));
        } else if (allocations) {
            events.put("ObjectAllocationInNewTLAB", Map.of("stackTrace", "true"));
            events.put("ObjectAllocationOutsideTLAB", Map.of("stackTrace", "true"));
        }
        var text = new StringBuilder("""
            <?xml version="1.0" encoding="UTF-8"?>
            <configuration version="2.0" label="decaf4j" description="decaf4j" provider="decaf4j">
            """);
        events.forEach((name, settings) -> {
            text.append("  <event name=\"jdk.").append(name).append("\"><setting name=\"enabled\">true</setting>");
            settings.forEach((setting, value) -> text.append("<setting name=\"")
                .append(setting)
                .append("\">")
                .append(XmlEscapers.xmlContentEscaper().escape(value))
                .append("</setting>"));
            text.append("</event>\n");
        });
        for (var name : new String[] {
            "InitialEnvironmentVariable",
            "InitialSystemProperty",
            "InitialSecurityProperty",
            "JVMInformation",
            "SystemProcess",
            "NativeMethodSample",
            "JavaExceptionThrow"
        }) {
            text.append("  <event name=\"jdk.").append(name).append("\"><setting name=\"enabled\">false</setting></event>\n");
        }
        return text.append("</configuration>").toString();
    }
}
