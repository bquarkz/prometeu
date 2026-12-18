package p.studio.compiler.services;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import p.animation.*;

/** PBS-only deterministic projection; canonical persistence remains the JSON sidecar. */
public final class PbsAnimationProjection {
    public static final String VERSION = "1";

    public record Generated(
            String moduleName,
            Path path,
            String source,
            String barrel,
            String revision,
            List<FrontendSourceDocument.OriginSpan> origins) {
        public Generated {
            origins = List.copyOf(origins);
        }
    }

    public static Generated generate(AnimationSource source) {
        var text =
                new StringBuilder(
                        "import { Animator, AnimationError, PlaybackMode, animator_builder } from @core:animation;\n\n");
        var barrel = new StringBuilder();
        var origins = new ArrayList<FrontendSourceDocument.OriginSpan>();
        var binding = new HashMap<String, AnimationDocument.Binding>();
        source.bank()
                .published(source.document())
                .bindings()
                .forEach(b -> binding.put(b.artifactId(), b));
        var definitions = new ArrayList<>(source.document().animators());
        definitions.sort(Comparator.comparing(AnimationDocument.Animator::id));
        for (var animator : definitions) {
            int index = source.document().animators().indexOf(animator);
            String pointer = "/animators/" + index;
            String name = "create_" + animator.id();
            String signature = name + "(bank_id: int) -> result<AnimationError> Animator";
            barrel.append("pub fn ").append(signature).append(";\n");
            int begin = bytes(text);
            text.append("fn ").append(signature).append(" {\n");
            origins.add(
                    new FrontendSourceDocument.OriginSpan(
                            begin,
                            bytes(text),
                            source.definitionPath(),
                            pointer + "/id",
                            source.bank().assetUuid().toString()));
            line(
                    text,
                    origins,
                    source.definitionPath(),
                    pointer + "/initial_clip",
                    "    let builder = animator_builder(bank_id, "
                            + quote(animator.initialClip())
                            + ")!;\n");
            for (int c = 0; c < animator.clips().size(); c++) {
                var clip = animator.clips().get(c);
                String cp = pointer + "/clips/" + c;
                line(
                        text,
                        origins,
                        source.definitionPath(),
                        cp,
                        "    builder.begin_clip("
                                + quote(clip.name())
                                + ", PlaybackMode."
                                + (clip.mode().equals("once") ? "Once" : "Loop")
                                + ")!;\n");
                for (int f = 0; f < clip.frames().size(); f++) {
                    var frame = clip.frames().get(f);
                    var glyph = binding.get(frame.artifactId());
                    if (glyph == null)
                        throw new IllegalArgumentException("Unvalidated animation frame");
                    line(
                            text,
                            origins,
                            source.definitionPath(),
                            cp + "/frames/" + f,
                            "    builder.add_frame("
                                    + glyph.glyphId()
                                    + ", "
                                    + frame.durationTicks()
                                    + ")!;\n");
                }
                text.append("    builder.end_clip()!;\n");
            }
            text.append("    return ok(builder.build()!);\n}\n\n");
        }
        String revision =
                AnimationRevision.of(
                        VERSION
                                + "\n"
                                + source.documentRevision()
                                + "\n"
                                + source.bank().revision()
                                + "\n"
                                + text);
        String module = "b_" + source.bank().assetUuid().toString().replace("-", "");
        var path =
                Path.of("/virtual/generated/animations")
                        .resolve(source.projectName())
                        .resolve(module)
                        .resolve(revision)
                        .resolve("main.pbs");
        return new Generated(
                module,
                path,
                text.toString(),
                barrel.toString(),
                revision,
                origins.stream()
                        .map(o ->
                                new FrontendSourceDocument.OriginSpan(
                                        o.startOffset(),
                                        o.endOffset(),
                                        o.definitionPath(),
                                        o.jsonPointer(),
                                        source.bank().assetUuid().toString()))
                        .toList());
    }

    private static int bytes(StringBuilder s) {
        return s.toString().getBytes(StandardCharsets.UTF_8).length;
    }

    private static void line(
            StringBuilder out,
            List<FrontendSourceDocument.OriginSpan> spans,
            Path path,
            String pointer,
            String line) {
        int start = bytes(out);
        out.append(line);
        spans.add(new FrontendSourceDocument.OriginSpan(start, bytes(out), path, pointer));
    }

    public static String quote(String value) {
        var out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
