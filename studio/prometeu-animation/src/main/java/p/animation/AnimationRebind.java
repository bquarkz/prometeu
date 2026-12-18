package p.animation;

import static p.animation.AnimationDocument.*;

import java.util.*;

/** Binding-only proposal, correlated with the exact source and bank revisions. */
public final class AnimationRebind {
    public record Difference(Binding before, Binding after, List<String> affectedFrames) {
        public Difference {
            affectedFrames = List.copyOf(affectedFrames);
        }
    }

    public record Proposal(
            AnimationDocument document,
            List<Difference> differences,
            String proposalHash,
            String bankRevision) {
        public Proposal {
            differences = List.copyOf(differences);
        }
    }

    public Proposal prepare(AnimationDocument document, String revision, GlyphBankLayout bank) {
        var current = new HashMap<String, GlyphBankLayout.Glyph>();
        bank.glyphs().forEach(g -> current.put(g.artifactId(), g));
        var bindings = new ArrayList<Binding>();
        var differences = new ArrayList<Difference>();
        for (var binding : document.bindings()) {
            var glyph = current.get(binding.artifactId());
            Binding updated =
                    glyph == null
                            ? binding
                            : new Binding(
                                    glyph.artifactId(), glyph.authoredIndex(), glyph.fingerprint());
            bindings.add(updated);
            if (!updated.equals(binding) || glyph == null) {
                var affected = new ArrayList<String>();
                for (int a = 0; a < document.animators().size(); a++)
                    for (int c = 0; c < document.animators().get(a).clips().size(); c++) {
                        var frames = document.animators().get(a).clips().get(c).frames();
                        for (int f = 0; f < frames.size(); f++)
                            if (frames.get(f).artifactId().equals(binding.artifactId()))
                                affected.add("/animators/" + a + "/clips/" + c + "/frames/" + f);
                    }
                differences.add(new Difference(binding, glyph == null ? null : updated, affected));
            }
        }
        var candidate =
                new AnimationDocument(
                        document.schemaVersion(),
                        document.bankAssetUuid(),
                        bindings,
                        document.animators());
        String hash =
                AnimationRevision.of(
                        revision
                                + "\n"
                                + bank.revision()
                                + "\n"
                                + new AnimationCodec().encode(candidate));
        return new Proposal(candidate, differences, hash, bank.revision());
    }
}
