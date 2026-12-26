package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import p.studio.AppMode;
import p.studio.compiler.pbs.stdlib.PbsBundledSources;
import p.studio.compiler.services.FrontendCompletionRequest;
import p.studio.compiler.services.FrontendCompletionStatus;
import p.studio.compiler.services.FrontendCompletionTrigger;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;

class PongCompletionStatusTest {
    private static final Path GAME = Path.of("pong/src/game");
    private static final Path BALL = GAME.resolve("ball.pbs");
    private static final String BALL_SOURCE =
            """
            import { Color } from @core:color;

            declare struct BallActor(pub mut vx: int) {
                fn color() -> Color {
                    let speed = clamp(abs_i(this.vx), 6, 10);
                    return Color.rgb(speed, 255, 255);
                }
            }
            """;

    @ParameterizedTest
    @CsvSource({"'clam;', COMPLETE", "clam, PARTIAL"})
    void reportsIncompleteSyntaxWhileKeepingTheConfirmedClampCandidate(
            String draft, FrontendCompletionStatus expected) throws IOException {
        int start = BALL_SOURCE.indexOf("let speed");
        var edited =
                BALL_SOURCE.substring(0, start)
                        + draft
                        + "\n        "
                        + BALL_SOURCE.substring(start);
        var target = projectSource(BALL, edited);
        var sources = new ArrayList<FrontendSourceDocument>();
        sources.add(target);
        sources.add(
                projectSource(
                        GAME.resolve("main.pbs"),
                        """
                        fn clamp(value: int, low: int, high: int) -> int {
                            if value < low { return low; }
                            if value > high { return high; }
                            return value;
                        }
                        fn abs_i(value: int) -> int { if value < 0 { -value } else { value } }
                        """));
        sources.add(
                projectSource(
                        GAME.resolve("mod.barrel"),
                        """
                        pub struct BallActor;
                        mod fn clamp(value: int, low: int, high: int) -> int;
                        mod fn abs_i(value: int) -> int;
                        """));
        for (var module : new PbsBundledSources().modules(1, AppMode.Game, () -> {})) {
            var origin = module.family().name();
            var owner = origin.toLowerCase(Locale.ROOT);
            var directory = Path.of(owner, String.join("/", module.pathSegments()));
            for (var member : module.sources()) {
                try (var stream = member.opener().orElseThrow().open()) {
                    sources.add(
                            source(
                                    directory.resolve(member.name()),
                                    new String(stream.readAllBytes(), StandardCharsets.UTF_8),
                                    origin,
                                    true,
                                    owner,
                                    module.pathSegments(),
                                    FrontendSourceRole.valueOf(member.role().name())));
                }
            }
        }

        int caret = start + "clam".length();
        var result =
                new PbsFrontendCompletionProvider()
                        .complete(
                                new FrontendCompletionRequest(
                                        new FrontendHighlightSnapshot(target, sources, "pong"),
                                        caret,
                                        caret,
                                        FrontendCompletionTrigger.EXPLICIT,
                                        true),
                                () -> false);

        assertEquals(expected, result.status());
        var clamp =
                result.items().stream()
                        .filter(item -> item.label().equals("clamp"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("clamp(value: int, low: int, high: int) -> int", clamp.detail());
    }

    private static FrontendSourceDocument projectSource(Path path, String text) {
        return source(
                path,
                text,
                "PROJECT",
                false,
                "pong",
                List.of("game"),
                path.getFileName().toString().equals("mod.barrel")
                        ? FrontendSourceRole.MODULE_SURFACE
                        : FrontendSourceRole.SOURCE);
    }

    private static FrontendSourceDocument source(
            Path path,
            String text,
            String origin,
            boolean readOnly,
            String owner,
            List<String> module,
            FrontendSourceRole role) {
        return new FrontendSourceDocument(
                path,
                text,
                origin,
                path.getFileName().toString(),
                "pbs",
                readOnly,
                new FrontendEditorialContext(null, null, null),
                List.of(),
                "",
                owner,
                module,
                role);
    }
}
