package org.dynamisengine.barista.protocol;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.*;
import java.nio.file.*;
import java.util.Map;

public final class Wire {
    private Wire() {}
    public static final ObjectMapper JSON = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    public static final String LOCAL = "/barista/v1";
    public static final int REQUEST_LIMIT = 256 * 1024;
    public static final int RESPONSE_LIMIT = 4 * 1024 * 1024;
    public static byte[] bounded(InputStream in, int limit) throws IOException {
        byte[] data = in.readNBytes(limit + 1);
        if (data.length > limit) throw new SizeLimit();
        return data;
    }
    public static final class SizeLimit extends IOException {
        public SizeLimit() { super("Payload exceeds its configured size limit"); }
    }
    public record Discovery(int version, int port, String instance) {}
    public static Path home() {
        String value = System.getenv("BARISTA_HOME");
        return value == null ? Path.of(System.getProperty("user.home"), ".barista") : Path.of(value);
    }
    public static Map<String,Object> error(String code, String message, String id) {
        return Map.of("error", Map.of("code", code, "message", message, "request_id", id));
    }
}
