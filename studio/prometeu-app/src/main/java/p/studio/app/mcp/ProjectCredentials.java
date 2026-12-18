package p.studio.app.mcp;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Memory-only authentication; never a substitute for the Core grant/task checks. */
public final class ProjectCredentials {
    private final Map<String, Credential> credentials = new ConcurrentHashMap<>();

    public Credential prepare(Path root) {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        var credential =
                new Credential(root, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
        credentials.put(credential.secret, credential);
        return credential;
    }

    public Credential authenticate(String header) {
        if (header == null || !header.startsWith("Bearer ")) return null;
        String token = header.substring(7);
        var found = credentials.get(token);
        return found != null
                        && found.active
                        && MessageDigest.isEqual(
                                token.getBytes(StandardCharsets.UTF_8),
                                found.secret.getBytes(StandardCharsets.UTF_8))
                ? found
                : null;
    }

    public void clear() {
        credentials.values().forEach(Credential::invalidate);
        credentials.clear();
    }

    public final class Credential {
        private final Path root;
        private final String secret;
        private volatile boolean active;
        private boolean invalidated;

        private Credential(Path root, String secret) {
            this.root = root;
            this.secret = secret;
        }

        public Path root() {
            return root;
        }

        public String secret() {
            return secret;
        }

        public synchronized void activate() {
            if (invalidated) throw new IllegalStateException("Credential invalidated");
            active = true;
        }

        public synchronized void invalidate() {
            active = false;
            invalidated = true;
            credentials.remove(secret, this);
        }

        public boolean active() {
            return active;
        }

        @Override
        public String toString() {
            return "ProjectCredential[REDACTED]";
        }
    }
}
