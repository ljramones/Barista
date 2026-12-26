package org.dynamisengine.barista.core;

import java.nio.file.Path;

public interface Models {
    record Revision(String alias, long version, Engine.Profile profile) {}
    interface Pin extends AutoCloseable {
        Revision revision();
        Path path();
        default void authorize(String engine, boolean chat) {}
        @Override void close();
    }
    /** Resolve catalog metadata for management operations such as unload. */
    default Revision lookup(String alias) {
        try (Pin pin = pin(alias)) { return pin.revision(); }
    }
    Pin pin(String alias);
}
