package decaf4j.analysis;

/**
 * The documentation of a declaration, as quick documentation shows it. {@code html} is the body of a page: where it is
 * declared, its signature, and what its Javadoc says, with links whose address is {@link #LINK} and the key of what they
 * go to; what the page's classes ({@code keyword}, {@code type}…) look like is up to who shows it. {@code key} names what
 * it is of, or is null for a variable of a method; {@code declaration} is where that is declared, or null.
 */
public value record Documentation(String title, String key, String html, Declaration declaration) {

    /**
     * What the address of a link to other documentation starts with, before its key.
     */
    public static final String LINK = "decaf4j:";
}
