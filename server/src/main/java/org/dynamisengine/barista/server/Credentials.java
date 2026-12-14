package org.dynamisengine.barista.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;

record Credentials(String inference, String operator) {
    static Credentials load(Path home) throws IOException {
        return new Credentials(token(home, "inference.token"), token(home, "operator.token"));
    }
    private static String token(Path home, String name) throws IOException {
        Path dest = home.resolve(name);
        if (!Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
            byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
            Path tmp = Files.createTempFile(home, "credential-", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try {
                Files.writeString(tmp, HexFormat.of().formatHex(random));
                Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(tmp); }
        }
        if (!Files.isRegularFile(dest, LinkOption.NOFOLLOW_LINKS) ||
            !Files.getPosixFilePermissions(dest).equals(PosixFilePermissions.fromString("rw-------")))
            throw new IOException("Invalid credential file permissions");
        String secret = Files.readString(dest);
        if (!secret.matches("[0-9a-f]{64}")) throw new IOException("Invalid credential file");
        return secret;
    }
    String caller(String bearer) {
        if (bearer == null || !bearer.startsWith("Bearer ")) return "";
        byte[] bytes = bearer.substring(7).getBytes(StandardCharsets.UTF_8);
        if (MessageDigest.isEqual(bytes, operator.getBytes(StandardCharsets.US_ASCII))) return "operator";
        if (MessageDigest.isEqual(bytes, inference.getBytes(StandardCharsets.US_ASCII))) return "inference";
        return "";
    }
}
