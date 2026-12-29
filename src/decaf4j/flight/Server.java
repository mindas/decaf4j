package decaf4j.flight;

/**
 * Where the JVMs to record run: this computer when {@code destination} is blank, else a server reached with the user's own
 * {@code ssh}, by a name of its configuration, {@code user@host} or {@code ssh://user@host:port}.
 *
 * @param jump  a host to go through, as {@code ssh -J} takes it; blank for what ssh's configuration says
 * @param sudo  whether to become root there, for JVMs other users run and those in containers
 */
public value record Server(String destination, String jump, boolean sudo) {

    public static final Server LOCAL = new Server("", "", false);

    public Server {
        destination = (destination == null) ? "" : destination.strip();
        jump = (jump == null) ? "" : jump.strip();
    }

    public boolean isLocal() {
        return destination.isEmpty();
    }

    public String name() {
        return isLocal() ? "This computer" : destination;
    }
}
