package com.chaatbar.dashboard.ingest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;

/** Small hashing helpers used to detect unchanged rows (md5) and duplicate files (sha-256). Not used for security. */
public final class Hashing {
    private Hashing() {}

    public static String md5(Object... parts) { return hex("MD5", join(parts).getBytes(StandardCharsets.UTF_8)); }
    public static String sha256(byte[] bytes) { return hex("SHA-256", bytes); }

    private static String join(Object[] parts) {
        StringBuilder b = new StringBuilder();
        for (Object o : parts) b.append(Objects.toString(o, "∅")).append('\u001f');
        return b.toString();
    }
    private static String hex(String alg, byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance(alg).digest(data)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
