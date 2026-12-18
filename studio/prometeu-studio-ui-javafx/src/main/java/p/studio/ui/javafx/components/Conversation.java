package p.studio.ui.javafx.components;

import java.util.*;

/** Transient, toolkit-free conversation reducer. Access only from its owning thread. */
public final class Conversation {
    public enum Role {
        USER,
        ASSISTANT,
        TOOL,
        RESULT
    }

    public record Item(
            long id,
            long turn,
            Role role,
            String toolId,
            String title,
            String category,
            String state,
            String text,
            String input,
            String output,
            boolean truncated) {
        public boolean streaming() {
            return role == Role.ASSISTANT && state.equals("streaming");
        }
    }

    public static final int TURN_CHAR_LIMIT = 200_000;
    public static final int ITEM_CHAR_LIMIT = 64_000;
    public static final int TURN_ITEM_LIMIT = 256;
    private final List<Item> items = new ArrayList<>();
    private long sequence, turn, active, user;
    private int turnChars, turnItems, discarded;
    private boolean open, overflow;
    private long revision;

    public List<Item> items() {
        return List.copyOf(items);
    }

    public long revision() {
        return revision;
    }

    public int discarded() {
        return discarded;
    }

    public boolean limited() {
        return overflow;
    }

    public void begin(String prompt) {
        if (open) throw new IllegalStateException("A turn is already open");
        trim();
        turn++;
        turnChars = 0;
        turnItems = 0;
        open = true;
        user = ++sequence;
        String value = bounded(prompt, ITEM_CHAR_LIMIT);
        add(
                new Item(
                        user,
                        turn,
                        Role.USER,
                        "",
                        "",
                        "",
                        "sending",
                        value,
                        "",
                        "",
                        value.length() < prompt.length()));
    }

    public void delivered() {
        int index = index(user);
        if (index >= 0 && items.get(index).state().equals("sending")) state(index, "sent");
    }

    public void text(String delta) {
        if (!open || delta.isEmpty()) return;
        int index = index(active);
        if (index < 0) {
            if (turnChars >= TURN_CHAR_LIMIT) {
                overflow = true;
                revision++;
                return;
            }
            if (!room()) return;
            active = ++sequence;
            add(new Item(active, turn, Role.ASSISTANT, "", "", "", "streaming", "", "", "", false));
            index = items.size() - 1;
        }
        var before = items.get(index);
        String suffix =
                bounded(
                        delta,
                        Math.min(
                                ITEM_CHAR_LIMIT - before.text().length(),
                                TURN_CHAR_LIMIT - turnChars));
        if (suffix.length() < delta.length()) overflow = true;
        replace(
                index,
                new Item(
                        before.id(),
                        turn,
                        before.role(),
                        "",
                        "",
                        "",
                        "streaming",
                        before.text() + suffix,
                        "",
                        "",
                        before.truncated() || suffix.length() < delta.length()));
    }

    public void tool(
            String id,
            String title,
            String category,
            String status,
            String input,
            String output,
            String content) {
        if (!open || id == null || id.isBlank() || id.length() > 512) return;
        int index = -1;
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            if (item.turn() == turn && item.role() == Role.TOOL && item.toolId().equals(id)) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            seal();
            if (!room()) return;
            add(
                    new Item(
                            ++sequence,
                            turn,
                            Role.TOOL,
                            id,
                            "",
                            "other",
                            "pending",
                            "",
                            "",
                            "",
                            false));
            index = items.size() - 1;
        }
        var before = items.get(index);
        // Replacing snapshots releases their old budget; omitted fields retain their value.
        int[] budget = {TURN_CHAR_LIMIT - turnChars};
        String nextTitle = patch(title, before.title(), 1000, budget);
        String nextInput = patch(input, before.input(), 16_000, budget);
        String nextContent = patch(content, before.text(), ITEM_CHAR_LIMIT, budget);
        String nextOutput = patch(output, before.output(), ITEM_CHAR_LIMIT, budget);
        boolean truncated =
                nextTitle.length() < Objects.requireNonNullElse(title, before.title()).length()
                        || nextInput.length()
                                < Objects.requireNonNullElse(input, before.input()).length()
                        || nextContent.length()
                                < Objects.requireNonNullElse(content, before.text()).length()
                        || nextOutput.length()
                                < Objects.requireNonNullElse(output, before.output()).length();
        overflow |= truncated;
        replace(
                index,
                new Item(
                        before.id(),
                        turn,
                        Role.TOOL,
                        id,
                        nextTitle,
                        category == null ? before.category() : cap(category, 80),
                        status == null ? before.state() : cap(status, 80),
                        nextContent,
                        nextInput,
                        nextOutput,
                        before.truncated() || truncated));
    }

    public void finish(String outcome, String detail) {
        if (!open) return;
        seal();
        int index = index(user);
        if (index >= 0 && items.get(index).state().equals("sending"))
            state(index, outcome.equals("cancelled") ? "cancelled" : "failed");
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            if (item.turn() == turn
                    && item.role() == Role.TOOL
                    && !Set.of("completed", "failed").contains(item.state()))
                state(i, "interrupted");
        }
        // Reserve one terminal item even when the active turn exceeded its item budget.
        add(
                new Item(
                        ++sequence,
                        turn,
                        Role.RESULT,
                        "",
                        "",
                        "",
                        outcome,
                        cap(detail, 1000),
                        "",
                        "",
                        false));
        open = false;
        trim();
    }

    private void seal() {
        int index = index(active);
        if (index >= 0) state(index, "complete");
        active = 0;
    }

    private boolean room() {
        if (turnItems < TURN_ITEM_LIMIT) return true;
        overflow = true;
        revision++;
        return false;
    }

    private String bounded(String value, int max) {
        return cap(value, max);
    }

    private static String patch(String incoming, String previous, int limit, int[] budget) {
        if (incoming == null) return previous;
        String next = cap(incoming, Math.min(limit, Math.max(0, previous.length() + budget[0])));
        budget[0] += previous.length() - next.length();
        return next;
    }

    private static String cap(String value, int max) {
        int end = Math.max(0, Math.min(value.length(), max));
        if (end > 0 && end < value.length() && Character.isHighSurrogate(value.charAt(end - 1)))
            end--;
        return value.substring(0, end);
    }

    private int index(long id) {
        for (int i = 0; i < items.size(); i++) if (items.get(i).id() == id) return i;
        return -1;
    }

    private void state(int index, String state) {
        var item = items.get(index);
        replace(
                index,
                new Item(
                        item.id(),
                        item.turn(),
                        item.role(),
                        item.toolId(),
                        item.title(),
                        item.category(),
                        state,
                        item.text(),
                        item.input(),
                        item.output(),
                        item.truncated()));
    }

    private void add(Item item) {
        items.add(item);
        turnItems++;
        turnChars += weight(item);
        revision++;
    }

    private void replace(int index, Item item) {
        if (!items.get(index).equals(item)) {
            turnChars += weight(item) - weight(items.set(index, item));
            revision++;
        }
    }

    private static int weight(Item item) {
        return item.text().length()
                + item.title().length()
                + item.input().length()
                + item.output().length();
    }

    private void trim() {
        int chars = items.stream().mapToInt(Conversation::weight).sum();
        while (!items.isEmpty()
                && items.getFirst().turn() < turn
                && (chars > TURN_CHAR_LIMIT
                        || items.size() > 512
                        || turn - items.getFirst().turn() >= 20)) {
            long oldest = items.getFirst().turn();
            while (!items.isEmpty() && items.getFirst().turn() == oldest) {
                chars -= weight(items.removeFirst());
                discarded++;
            }
            revision++;
        }
    }
}
