package org.dynamisengine.barista.expresso;

import org.dynamisengine.barista.core.Engine;

public final class Binding {
    private Binding() {}
    public static Engine load() {
        try {
            return (Engine) Class.forName("org.dynamisengine.barista.expresso.metal.MetalEngine")
                .getConstructor().newInstance();
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalStateException("ExpressoInference 0.2.0 binding unavailable. Install verified runtime bundles and build with -Pengine.", e);
        }
    }
}
