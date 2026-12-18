package p.studio.ui.javafx.ai;

import java.util.*;

/** Transient state for one project view. No JavaFX, storage or agent session ownership. */
final class LocalChats implements AutoCloseable {
    record Chat(long id, String title) {}

    private static final class Entry {
        Chat chat;
        String draft = "";

        Entry(Chat chat) {
            this.chat = chat;
        }
    }

    private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>();
    private Long selected;
    private long sequence;
    private boolean closed;

    List<Chat> chats() {
        return entries.values().stream().map(entry -> entry.chat).toList();
    }

    Chat active() {
        return selected == null ? null : entries.get(selected).chat;
    }

    String draft() {
        return selected == null ? "" : entries.get(selected).draft;
    }

    String draft(long id) {
        return entry(id).draft;
    }

    void write(long id, String text) {
        entry(id).draft = Objects.requireNonNull(text);
    }

    Chat create() {
        requireOpen();
        long id = ++sequence;
        var chat = new Chat(id, "Chat " + id);
        entries.put(id, new Entry(chat));
        selected = id;
        return chat;
    }

    void select(long id) {
        entry(id);
        selected = id;
    }

    void write(String text) {
        requireOpen();
        if (selected == null) throw new IllegalStateException("No active chat");
        entries.get(selected).draft = Objects.requireNonNull(text);
    }

    void rename(long id, String title) {
        var entry = entry(id);
        String normalized = Objects.requireNonNull(title).strip();
        if (normalized.isEmpty()) throw new IllegalArgumentException("Chat title is required");
        entry.chat = new Chat(id, normalized);
    }

    void delete(long id) {
        entry(id);
        var order = new ArrayList<>(entries.keySet());
        int index = order.indexOf(id);
        entries.remove(id);
        if (Objects.equals(selected, id)) {
            selected =
                    index + 1 < order.size()
                            ? order.get(index + 1)
                            : index > 0 ? order.get(index - 1) : null;
        }
    }

    private Entry entry(long id) {
        requireOpen();
        var entry = entries.get(id);
        if (entry == null) throw new IllegalArgumentException("Unknown local chat");
        return entry;
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("Project view is closed");
    }

    @Override
    public void close() {
        closed = true;
        entries.clear();
        selected = null;
    }
}
