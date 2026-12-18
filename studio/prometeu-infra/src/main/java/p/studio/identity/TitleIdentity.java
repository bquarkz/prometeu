package p.studio.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Title identity v1: offline UUIDv4 and persistent SHA-256. Generation belongs exclusively to
 * new-project creation.
 */
public record TitleIdentity(String appId, String sha256) {
    /** Scheme version; independent of project, cartridge, catalog and protocol versions. */
    public static final int VERSION = 1;

    private static final Pattern UUID_V4 =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    public TitleIdentity {
        requireAppId(appId);
        if (sha256 == null || !DIGEST.matcher(sha256).matches())
            throw new IllegalArgumentException(
                    "identity_sha256 must contain exactly 64 lowercase hex digits");
    }

    public static String requireAppId(String appId) {
        if (appId == null || !UUID_V4.matcher(appId).matches())
            throw new IllegalArgumentException(
                    "app_id must be a canonical lowercase UUIDv4 with RFC 4122 variant");
        return appId;
    }

    public static TitleIdentity create(String phrase) {
        byte[] input;
        if (phrase == null || phrase.isEmpty()) {
            input = new byte[32];
            new SecureRandom().nextBytes(input);
        } else {
            // Deliberately preserve whitespace, Unicode and line endings.
            input = phrase.getBytes(StandardCharsets.UTF_8);
        }
        try {
            return new TitleIdentity(
                    UUID.randomUUID().toString(),
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public byte[] uuidBytes() {
        return HexFormat.of().parseHex(appId.replace("-", ""));
    }

    public byte[] digestBytes() {
        return HexFormat.of().parseHex(sha256);
    }
}
