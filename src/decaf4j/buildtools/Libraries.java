package decaf4j.buildtools;

import decaf4j.models.Library;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Merges the libraries several modules or configurations use into one list: a library used in several places is listed
 * once, with the widest scope it has, and with its sources wherever one of them found them.
 */
final class Libraries {

    private final LinkedHashMap<String, Library> merged = new LinkedHashMap<>();

    void add(Library library) {
        var key = library.coordinates();
        var known = merged.get(key);
        if (known == null) {
            merged.put(key, library);
            return;
        }
        var widest = known.withScope(known.scope().widest(library.scope()));
        merged.put(key, widest.hasSources() ? widest : widest.withSources(library.sources()));
    }

    List<Library> list() {
        return new ArrayList<>(merged.values());
    }
}
