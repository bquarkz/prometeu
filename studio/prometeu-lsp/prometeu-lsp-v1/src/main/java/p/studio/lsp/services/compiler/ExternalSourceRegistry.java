package p.studio.lsp.services.compiler;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import p.studio.compiler.services.FrontendSourceDocument;

/** Owned by one project host, never by the shared compiler bridge. */
public final class ExternalSourceRegistry implements AutoCloseable {
    /** Wire metadata must contain URI/text values, never filesystem implementation objects. */
    public record Origin(
            int startOffset,
            int endOffset,
            String definitionPath,
            String jsonPointer,
            String assetUuid) {
        private static Origin from(FrontendSourceDocument.OriginSpan span) {
            return new Origin(
                    span.startOffset(),
                    span.endOffset(),
                    span.definitionPath().toUri().toString(),
                    span.jsonPointer(),
                    span.assetUuid());
        }
    }

    public record Descriptor(
            String uri,
            String revision,
            String origin,
            String name,
            String languageId,
            boolean readOnly,
            List<Origin> origins) {}

    public record Content(Descriptor descriptor, String text) {}

    private static final class Entry {
        final Descriptor descriptor;
        final Path path;
        FrontendSourceDocument source;
        final Set<String> readers = new HashSet<>();

        Entry(Descriptor descriptor, FrontendSourceDocument source) {
            this.descriptor = descriptor;
            this.path = source.path();
            this.source = source;
        }
    }

    private static final class Consumer {
        final boolean persistent;
        final Set<String> grants = new HashSet<>();
        final Set<String> retained = new HashSet<>();
        final Set<String> validated = new HashSet<>();
        boolean connected = true;

        Consumer(boolean persistent) {
            this.persistent = persistent;
        }
    }

    private final String session = UUID.randomUUID().toString();
    private final Map<String, Consumer> consumers = new HashMap<>();
    private final Map<String, Entry> entries = new HashMap<>();
    private boolean closed;

    public synchronized String connect(String existing, boolean persistent) {
        if (closed) throw unavailable();
        if (existing != null && !existing.isBlank()) {
            consumer(existing).connected = true;
            return existing;
        }
        final String id = UUID.randomUUID().toString();
        consumers.put(id, new Consumer(persistent));
        return id;
    }

    public synchronized String register(String consumerId, FrontendSourceDocument source) {
        final var consumer = activeConsumer(consumerId);
        if (!source.readOnly())
            throw new IllegalArgumentException("external source must be read-only");
        Entry entry =
                entries.values().stream()
                        .filter(e -> sameSnapshot(e.source, source))
                        .findFirst()
                        .orElse(null);
        if (entry == null) {
            // Keep the opaque identity stable when URI serializers normalize escaped characters.
            final String uri =
                    "prometeu-source://"
                            + session
                            + "/"
                            + UUID.randomUUID()
                            + "/"
                            + source.revision()
                            + "/"
                            + source.name().replaceAll("[^A-Za-z0-9._-]", "-");
            entry =
                    new Entry(
                            new Descriptor(
                                    uri,
                                    source.revision(),
                                    source.origin(),
                                    source.name(),
                                    source.languageId(),
                                    true,
                                    source.origins().stream().map(Origin::from).toList()),
                            source);
            entries.put(uri, entry);
        }
        consumer.grants.add(entry.descriptor.uri());
        consumer.validated.add(entry.descriptor.uri());
        entry.readers.add(consumerId);
        return entry.descriptor.uri();
    }

    private static boolean sameSnapshot(FrontendSourceDocument left, FrontendSourceDocument right) {
        return left == right
                || left != null
                        && left.path().equals(right.path())
                        && left.context().projectSurface() != null
                        && left.context().projectSurface() == right.context().projectSurface()
                        && left.text().equals(right.text())
                        && left.revision().equals(right.revision());
    }

    public synchronized FrontendSourceDocument source(String consumerId, String uri) {
        final Entry entry = admitted(consumerId, uri);
        if (entry.source == null
                || !entry.readers.contains(consumerId)
                || !activeConsumer(consumerId).validated.contains(uri)) throw unavailable();
        return entry.source;
    }

    public synchronized Content read(String consumerId, String uri) {
        final var source = source(consumerId, uri);
        activeConsumer(consumerId).retained.add(uri);
        return new Content(entries.get(uri).descriptor, source.text());
    }

    public synchronized Content retain(String consumerId, String uri) {
        return read(consumerId, uri); // Navigation already grants a coalesced consumer use.
    }

    public synchronized void release(String consumerId, String uri) {
        final Consumer consumer = activeConsumer(consumerId);
        if (uri == null) {
            for (String granted : List.copyOf(consumer.grants)) release(consumerId, granted);
            consumers.remove(consumerId);
            return;
        }
        if (!consumer.grants.remove(uri)) return;
        consumer.retained.remove(uri);
        consumer.validated.remove(uri);
        final Entry entry = entries.get(uri);
        if (entry != null) {
            entry.readers.remove(consumerId);
            if (entry.readers.isEmpty()) entry.source = null;
            if (consumers.values().stream().noneMatch(c -> c.grants.contains(uri)))
                entries.remove(uri);
        }
    }

    public synchronized void disconnect(String consumerId) {
        final Consumer consumer = consumers.get(consumerId);
        if (consumer == null) return;
        consumer.connected = false;
        consumer.validated.clear();
        for (String uri : List.copyOf(consumer.grants)) {
            final Entry entry = entries.get(uri);
            if (consumer.persistent && consumer.retained.contains(uri)) continue;
            if (!consumer.retained.contains(uri)) consumer.grants.remove(uri);
            if (entry != null) {
                entry.readers.remove(consumerId);
                if (entry.readers.isEmpty()) entry.source = null;
                if (consumers.values().stream().noneMatch(c -> c.grants.contains(uri)))
                    entries.remove(uri);
            }
        }
    }

    public synchronized Content revalidate(
            String consumerId,
            String uri,
            Function<Path, Optional<FrontendSourceDocument>> resolve) {
        final Entry entry = admitted(consumerId, uri);
        activeConsumer(consumerId).validated.remove(uri);
        final var current =
                resolve.apply(entry.path).orElseThrow(ExternalSourceRegistry::unavailable);
        if (!current.readOnly()
                || !current.revision().equals(entry.descriptor.revision())
                || !current.origin().equals(entry.descriptor.origin())) throw unavailable();
        // Existing readers keep their original semantic snapshot. Otherwise bind a
        // newly validated snapshot of identical content, never replacement text.
        if (entry.source == null) entry.source = current;
        entry.readers.add(consumerId);
        activeConsumer(consumerId).validated.add(uri);
        return read(consumerId, uri);
    }

    private Entry admitted(String consumerId, String uri) {
        if (!activeConsumer(consumerId).grants.contains(uri)) throw unavailable();
        final Entry entry = entries.get(uri);
        if (entry == null) throw unavailable();
        return entry;
    }

    private Consumer consumer(String id) {
        final Consumer result = consumers.get(id);
        if (closed || result == null) throw unavailable();
        return result;
    }

    private Consumer activeConsumer(String id) {
        final Consumer result = consumer(id);
        if (!result.connected) throw unavailable();
        return result;
    }

    public static IllegalStateException unavailable() {
        return new IllegalStateException(
                "External source unavailable; navigate again after reconnecting.");
    }

    @Override
    public synchronized void close() {
        closed = true;
        entries.clear();
        consumers.clear();
    }
}
