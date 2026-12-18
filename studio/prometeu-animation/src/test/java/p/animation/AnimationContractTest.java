package p.animation;

import static org.junit.jupiter.api.Assertions.*;
import static p.animation.AnimationDocument.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class AnimationContractTest {
    static final UUID ID = UUID.fromString("12345678-1234-1234-1234-123456789abc");
    static final String HASH = "a".repeat(64);

    static AnimationDocument document(String mode) {
        return new AnimationDocument(
                1,
                ID.toString(),
                List.of(
                        new Binding("a", 7, HASH),
                        new Binding("b", 11, HASH),
                        new Binding("c", 4, HASH)),
                List.of(
                        new Animator(
                                "hero",
                                " idle ",
                                List.of(
                                        new Clip(
                                                " idle ",
                                                mode,
                                                List.of(
                                                        new Frame("a", 2),
                                                        new Frame("b", 3),
                                                        new Frame("c", 1)))))));
    }

    static GlyphBankLayout bank() {
        return new GlyphBankLayout(
                ID,
                "bank1",
                null,
                List.of(
                        new GlyphBankLayout.Glyph("a", 7, HASH, null),
                        new GlyphBankLayout.Glyph("b", 11, HASH, null),
                        new GlyphBankLayout.Glyph("c", 4, HASH, null)));
    }

    @Test
    void emptyClipDiagnosticRetainsItsEmitterAndLocation() {
        var doc =
                new AnimationDocument(
                        1,
                        ID.toString(),
                        List.of(),
                        List.of(
                                new Animator(
                                        "hero",
                                        "idle",
                                        List.of(new Clip("idle", "loop", List.of())))));
        var error =
                new AnimationValidator()
                        .validate(doc, bank()).stream()
                                .filter(d -> d.code().equals("empty_clip"))
                                .findFirst()
                                .orElseThrow();
        assertEquals("p.animation", error.module());
        assertEquals("/animators/0/clips/0/frames", error.pointer());
        assertEquals("Clip needs at least one frame", error.message());
    }

    @Test
    void strictCodecPreservesExactLongAndRejectsAmbiguousJson() {
        var codec = new AnimationCodec();
        var doc =
                new AnimationDocument(
                        1,
                        ID.toString(),
                        List.of(new Binding("a", 7, HASH)),
                        List.of(
                                new Animator(
                                        "hero",
                                        "idle",
                                        List.of(
                                                new Clip(
                                                        "idle",
                                                        "once",
                                                        List.of(
                                                                new Frame(
                                                                        "a",
                                                                        9007199254740993L)))))));
        String json = codec.encode(doc);
        assertEquals(doc, codec.decode(json));
        for (var invalid :
                List.of(
                        json.replace("9007199254740993", "9007199254740993.0"),
                        json.replace("9007199254740993", "9223372036854775808"),
                        json.replace(
                                "\"schema_version\" : 1",
                                "\"schema_version\" : 1, \"schema_version\" : 1"),
                        json.replace(
                                "\"schema_version\" : 1",
                                "\"unknown\" : 1, \"schema_version\" : 1"),
                        json + "{}"))
            assertThrows(IllegalArgumentException.class, () -> codec.decode(invalid), invalid);
    }

    @Test
    void compactingTheBankPublishesNewFrameIndicesWithoutEditingTheAnimation() {
        var doc = document("loop");
        var layout =
                new GlyphBankLayout(
                        ID,
                        "dense",
                        null,
                        List.of(
                                new GlyphBankLayout.Glyph("c", 0, 4, HASH, null, 0, 0, new byte[0]),
                                new GlyphBankLayout.Glyph("a", 1, 7, HASH, null, 0, 0, new byte[0]),
                                new GlyphBankLayout.Glyph(
                                        "b", 2, 11, HASH, null, 0, 0, new byte[0])));
        new AnimationValidator().requireValid(doc, layout);
        assertTrue(new AnimationRebind().prepare(doc, "revision", layout).differences().isEmpty());
        var published = layout.published(doc);
        assertEquals(2, AnimationTimeline.sample(published, "hero", " idle ", 2).glyphId());
        assertEquals(11, doc.bindings().get(1).glyphId());
    }

    @Test
    void identityDriftBlocksAndRebindIsAnExplicitImmutableProposal() {
        var doc = document("loop");
        var validator = new AnimationValidator();
        assertTrue(validator.validate(doc, bank()).isEmpty());
        var changed =
                new GlyphBankLayout(
                        ID,
                        "bank2",
                        null,
                        List.of(
                                new GlyphBankLayout.Glyph("a", 8, "b".repeat(64), null),
                                new GlyphBankLayout.Glyph("b", 11, HASH, null),
                                new GlyphBankLayout.Glyph("c", 4, HASH, null)));
        assertTrue(
                validator.validate(doc, changed).stream()
                        .anyMatch(d -> d.code().equals("binding_drift")));
        var proposal = new AnimationRebind().prepare(doc, "document1", changed);
        assertEquals(7, doc.bindings().getFirst().glyphId());
        assertEquals(8, proposal.document().bindings().getFirst().glyphId());
        assertTrue(validator.validate(proposal.document(), changed).isEmpty());
        assertFalse(proposal.differences().getFirst().affectedFrames().isEmpty());
        assertNotEquals(
                proposal.proposalHash(),
                new AnimationRebind().prepare(doc, "document2", changed).proposalHash());
    }

    @Test
    void timelineMatchesTheNativeBoundaryOracleAndPreservesFailures() {
        for (var mode : List.of("once", "loop")) {
            var doc = document(mode);
            long[] ticks = {0, 1, 2, 4, 5, 6, 601};
            int[] glyphs =
                    mode.equals("loop")
                            ? new int[] {7, 7, 11, 11, 4, 7, 7}
                            : new int[] {7, 7, 11, 11, 4, 4, 4};
            for (int i = 0; i < ticks.length; i++)
                assertEquals(
                        glyphs[i],
                        AnimationTimeline.sample(doc, "hero", " idle ", ticks[i]).glyphId());
            var timeline = new AnimationTimeline(doc, "hero");
            timeline.play(" idle ");
            timeline.advance(2);
            timeline.pause();
            var paused = timeline.observation();
            timeline.advance(100);
            assertEquals(paused, timeline.observation());
            assertThrows(IllegalArgumentException.class, () -> timeline.advance(-1));
            assertEquals(paused, timeline.observation());
            assertThrows(IllegalArgumentException.class, () -> timeline.select("idle"));
            assertEquals(paused, timeline.observation());
            timeline.resume();
            timeline.stop();
            assertEquals(7, timeline.observation().glyphId());
            timeline.restart();
            assertEquals(AnimationTimeline.State.Playing, timeline.observation().state());
        }
    }

    @Test
    void overflowAndInvalidReferencesAreBlockingDiagnostics() {
        var doc =
                new AnimationDocument(
                        1,
                        ID.toString(),
                        List.of(new Binding("a", 7, HASH)),
                        List.of(
                                new Animator(
                                        "hero",
                                        "idle",
                                        List.of(
                                                new Clip(
                                                        "idle",
                                                        "once",
                                                        List.of(
                                                                new Frame("a", Long.MAX_VALUE),
                                                                new Frame("missing", 1)))))));
        var errors = new AnimationValidator().validate(doc, bank());
        assertTrue(errors.stream().anyMatch(d -> d.code().equals("overflow")));
        assertTrue(errors.stream().anyMatch(d -> d.code().equals("unbound_frame")));
    }
}
