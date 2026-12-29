package decaf4j.flight;

import java.util.List;

/**
 * What a thread waited for, by the events of Flight Recorder that tell of it.
 */
public enum WaitKind {
    LOCK("Lock", "JavaMonitorEnter"),
    PARK("Lock or queue", "ThreadPark"),
    MONITOR("Object.wait", "JavaMonitorWait"),
    SOCKET("Network", "SocketRead", "SocketWrite"),
    FILE("File", "FileRead", "FileWrite", "FileForce"),
    SLEEP("Sleep", "ThreadSleep");

    private final String label;
    private final List<String> events;

    WaitKind(String label, String... events) {
        this.label = label;
        this.events = List.of(events);
    }

    public String label() {
        return label;
    }

    List<String> events() {
        return events;
    }
}
