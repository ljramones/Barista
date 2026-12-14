package org.dynamisengine.barista.core;

public final class Problem extends RuntimeException {
    private final String code;
    public Problem(String code, String message) { super(message); this.code = code; }
    public String code() { return code; }
    public static Problem invalid(String message) { return new Problem("invalid_request", message); }
    public static Problem unsupported(String name) { return new Problem("unsupported_capability", name + " is unavailable on this engine build"); }
}
