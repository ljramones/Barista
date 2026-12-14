package org.dynamisengine.barista.core;

import java.nio.file.Path;

public interface Models {
    record Revision(String alias, long version, Engine.Profile profile) {}
    interface Pin extends AutoCloseable {
        Revision revision();
        Path path();
        @Override void close();
    }
    Pin pin(String alias);
}
