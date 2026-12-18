package p.studio.compiler.pbs.semantics;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsRomModels;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService.Completion;

/**
 * Completes the segment at the caret, including routes that are still incomplete PBS expressions.
 */
final class PbsAssetCompletion {
    private PbsAssetCompletion() {}

    static Completion at(String source, int offset, FESurfaceContext surface, PbsRomModels models) {
        if (surface == null || source == null) return null;
        byte[] text = source.getBytes(StandardCharsets.UTF_8);
        if (offset < 0 || offset > text.length) return null;
        int start = offset;
        while (start > 0 && nameByte(text[start - 1])) start--;
        int end = offset;
        while (end < text.length && nameByte(text[end])) end++;
        int root = start;
        while (root > 0 && routeByte(text[root - 1])) root--;
        boolean explicit = root >= 2 && text[root - 1] == '@' && text[root - 2] == '@';
        String owner = new String(text, root, start - root, StandardCharsets.US_ASCII);
        String prefix = new String(text, start, offset - start, StandardCharsets.US_ASCII);
        if (!explicit && !owner.startsWith("assets.")) return null;

        var candidates = new TreeMap<String, PbsEditorialCompletionCandidate>();
        if (owner.isEmpty() && explicit) {
            add(candidates, "assets", prefix, "Project assets", "");
        } else if (owner.startsWith("assets.")) {
            int slash = owner.indexOf('/');
            if (slash < 0 && owner.endsWith(".")) {
                for (var bank : surface.assets()) {
                    if (!bank.visibleToSource()) continue;
                    if (bank.romModel() != null && owner.equals(bank.address() + ".")) {
                        var model = models.declared(bank.romModel());
                        if (model != null) {
                            for (var field : model.fields())
                                add(
                                        candidates,
                                        field.name(),
                                        prefix,
                                        field.typeRef().surface(),
                                        model.name());
                        }
                    }
                    if (!bank.address().startsWith(owner)) continue;
                    String rest = bank.address().substring(owner.length());
                    int dot = rest.indexOf('.');
                    String segment = dot < 0 ? rest : rest.substring(0, dot);
                    if (explicit || PbsLexer.isIdentifierLexeme(segment)) {
                        String type = bank.romModel() == null ? bank.bankFamily() : bank.romModel();
                        add(
                                candidates,
                                segment,
                                prefix,
                                dot < 0 ? type : "Asset namespace",
                                owner + segment);
                    }
                }
                if (!explicit && candidates.isEmpty()) return null;
            } else if (explicit && slash >= 0) {
                String address = owner.substring(0, slash);
                String selector = owner.substring(slash + 1);
                for (var bank : surface.assets()) {
                    if (!bank.visibleToSource() || !bank.sourceAddresses().contains(address))
                        continue;
                    for (String member : bank.integerMembers().keySet()) {
                        int colon = member.indexOf(':');
                        if (colon < 0) continue;
                        if (selector.isEmpty())
                            add(
                                    candidates,
                                    member.substring(0, colon),
                                    prefix,
                                    "Member type",
                                    address);
                        else if (selector.equals(member.substring(0, colon + 1)))
                            add(
                                    candidates,
                                    member.substring(colon + 1),
                                    prefix,
                                    member.substring(0, colon),
                                    address);
                    }
                    break;
                }
            }
        }
        return new Completion(start, end, prefix, List.copyOf(candidates.values()));
    }

    private static void add(
            Map<String, PbsEditorialCompletionCandidate> candidates,
            String label,
            String prefix,
            String detail,
            String origin) {
        if (!label.isEmpty() && label.startsWith(prefix))
            candidates.computeIfAbsent(
                    label,
                    key ->
                            new PbsEditorialCompletionCandidate(
                                    key, PbsEditorialSymbolKind.FIELD, detail, origin));
    }

    private static boolean nameByte(byte value) {
        return value >= 'a' && value <= 'z'
                || value >= 'A' && value <= 'Z'
                || value >= '0' && value <= '9'
                || value == '_'
                || value == '-';
    }

    private static boolean routeByte(byte value) {
        return nameByte(value) || value == '.' || value == '/' || value == ':';
    }
}
