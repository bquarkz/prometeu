package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsDocumentFormatter;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsEditorialSupportServiceTest {
    private final PbsEditorialSupportService service = new PbsEditorialSupportService();

    @Test
    void completesKeywordsForAnEmptyAstWithoutASpan() {
        var empty = ReadOnlyList.<PbsAst.TopDecl>empty();
        var ast = new PbsAst.File(ReadOnlyList.empty(), empty, null);

        assertTrue(
                service.completion("", ast, empty, 0).stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("fn")
                                        && candidate.kind() == PbsEditorialSymbolKind.KEYWORD));
    }

    @Test
    void completesFamiliesMembersAndDeclaredDataFields() {
        var path = "enemies.octorok";
        var sound =
                new Addressable(
                        "assets.sfx." + path,
                        1,
                        null,
                        Map.of(),
                        Map.of(),
                        "sound_bank",
                        true,
                        Map.of("sound:hit", 0));
        var glyph = new Addressable("assets.glyph." + path, 2);
        var data = new Addressable("assets.data." + path, 3, "Enemy", Map.of());
        var surface = new FESurfaceContext(ReadOnlyList.from(sound, glyph, data));
        String source =
                "rom Enemy { hp: int } fn read() -> int { return @@assets.data.enemies.octorok.hp; }";
        var ast = parseOrdinary(source);
        for (var entry :
                Map.of(
                                "@@assets.",
                                List.of("data", "glyph", "sfx"),
                                "@@assets.sfx.",
                                List.of("enemies"),
                                "@@assets.data." + path + ".",
                                List.of("hp"),
                                "@@assets.sfx." + path + "/sound:",
                                List.of("hit"))
                        .entrySet()) {
            String text = source.replace("@@assets.data.enemies.octorok.hp", entry.getKey());
            var result =
                    service.completionWithRange(
                            text, ast, ReadOnlyList.empty(), surface, text.indexOf(";"));
            assertEquals(
                    entry.getValue(),
                    result.candidates().stream()
                            .map(PbsEditorialCompletionCandidate::label)
                            .toList());
        }
    }

    @Test
    void bankRelocationPreservesMemberSelectorsAndIgnoresText() {
        String source =
                """
                fn frame() {
                    let bank = assets.sfx.drums;
                    let other = @@assets.sfx.drums;
                    let kick = @@assets.sfx.drums/sound:kick;
                    let text = "@@assets.sfx.drums/sound:kick";
                    // @@assets.sfx.drums
                }
                """;
        var bank =
                new Addressable(
                        "assets.sfx.drums",
                        8,
                        null,
                        Map.of(),
                        Map.of(),
                        "sound_bank",
                        true,
                        Map.of("sound:kick", 4));
        var document =
                new PbsEditorialSupportService.EditorialDocument(
                        source,
                        parseOrdinary(source),
                        ReadOnlyList.empty(),
                        new FESurfaceContext(ReadOnlyList.from(bank)));
        var uses = service.assetReferences(document, 8);
        var rewritten = new StringBuilder(source);
        uses.stream()
                .sorted(Comparator.comparingLong(use -> -use.span().getStart()))
                .forEach(use ->
                        rewritten.replace(
                                (int) use.span().getStart(),
                                (int) use.span().getEnd(),
                                (use.prefixed() ? "@@" : "") + "assets.sfx.kit"));
        assertEquals(3, uses.size());
        assertTrue(rewritten.toString().contains("let kick = @@assets.sfx.kit/sound:kick;"));
        assertTrue(rewritten.toString().contains("let bank = assets.sfx.kit;"));
        assertTrue(rewritten.toString().contains("let other = @@assets.sfx.kit;"));
    }

    @Test
    void serviceConstantsHaveCompletionHoverAndDefinition() {
        String source =
                "declare service Settings { declare const answer: int = 42; } fn main() -> int { return Settings.answer; }";
        var ast = parseOrdinary(source);
        int use = source.indexOf("Settings.answer");
        assertTrue(
                service.completion(source, ast, ReadOnlyList.empty(), use + 9).stream()
                        .anyMatch(c ->
                                c.label().equals("answer")
                                        && c.kind() == PbsEditorialSymbolKind.CONST));
        assertTrue(service.hover(source, ast, ReadOnlyList.empty(), use + 10).isPresent());
        assertFalse(service.definition(source, ast, ReadOnlyList.empty(), use + 10).isEmpty());
    }

    @Test
    void closuresExposeCapturedObjectsAndOwnParameters() {
        String source =
                """
                declare struct Counter(pub mut value: int);
                fn main() {
                    let counter = new Counter(40);
                    let f = fn [counter](delta: int) -> int {
                        counter.value += delta;
                        return counter.value;
                    };
                    let answer = f(2);
                }
                """;
        var ast = parseOrdinary(source);
        int use = source.indexOf("counter.value");
        assertTrue(service.hover(source, ast, ReadOnlyList.empty(), use).isPresent());
        assertTrue(
                service.completion(source, ast, ReadOnlyList.empty(), use + 8).stream()
                        .anyMatch(c -> c.label().equals("value")));
        assertFalse(
                service.definition(source, ast, ReadOnlyList.empty(), source.indexOf("delta;"))
                        .isEmpty());
        var rename = service.rename(source, ast, ReadOnlyList.empty(), use, "state");
        assertTrue(rename.allowed(), rename.refusal());
        assertEquals(4, rename.sites().size(), rename.sites().toString());
        var parameter =
                service.rename(
                        source, ast, ReadOnlyList.empty(), source.indexOf("delta;"), "amount");
        assertTrue(parameter.allowed(), parameter.refusal());
        assertEquals(2, parameter.sites().size(), parameter.sites().toString());
    }

    @Test
    void iterateElementHasCompletionAndDefinition() {
        String source =
                """
                declare struct Enemy(pub hp: int);
                fn main() {
                    let enemies = new array<Enemy>(2);
                    iterate enemies using enemy { let value = enemy.hp; }
                }
                """;
        var ast = parseOrdinary(source);
        int use = source.indexOf("enemy.hp");
        var completions =
                service.completion(source, ast, ReadOnlyList.empty(), use + "enemy.".length());
        assertTrue(
                completions.stream().anyMatch(candidate -> candidate.label().equals("hp")),
                completions::toString);
        assertFalse(service.definition(source, ast, ReadOnlyList.empty(), use).isEmpty());
        var locals = service.completion(source, ast, ReadOnlyList.empty(), use);
        assertTrue(locals.stream().anyMatch(candidate -> candidate.label().equals("enemy")));
        assertTrue(
                locals.stream().noneMatch(candidate -> candidate.label().startsWith("$iterate_")));
    }

    @Test
    void arrayAndOptionalBindingShareEditorialScope() {
        String source =
                """
                declare struct Enemy(pub hp: int) { fn health() -> int { return this.hp; } }
                fn main() {
                  let enemies = new array<Enemy>(2);
                  if let enemy = enemies[0] { let hp = enemy.health(); }
                  enemies.clear(0);
                }
                """;
        var ast = parseOrdinary(source);
        int argumentType = source.indexOf("<Enemy>") + 1;
        assertFalse(service.definition(source, ast, ReadOnlyList.empty(), argumentType).isEmpty());
        assertTrue(service.hover(source, ast, ReadOnlyList.empty(), argumentType).isPresent());
        var typeRename =
                service.rename(source, ast, ReadOnlyList.empty(), argumentType, "Opponent");
        assertTrue(typeRename.allowed(), typeRename.refusal());
        assertEquals(2, typeRename.sites().size());
        var formatted = PbsDocumentFormatter.format(source);
        assertEquals(formatted, PbsDocumentFormatter.format(formatted));
        parseOrdinary(formatted);
        int use = source.indexOf("enemy.health");
        assertFalse(service.definition(source, ast, ReadOnlyList.empty(), use).isEmpty());
        assertTrue(service.hover(source, ast, ReadOnlyList.empty(), use).isPresent());
        assertTrue(
                service
                        .completion(source, ast, ReadOnlyList.empty(), use + "enemy.".length())
                        .stream()
                        .anyMatch(item -> item.label().equals("health")));
        var rename = service.rename(source, ast, ReadOnlyList.empty(), use, "selected");
        assertTrue(rename.allowed(), rename.refusal());
        assertEquals(2, rename.sites().size(), rename.sites().toString());
        var declarationRename =
                service.rename(
                        source, ast, ReadOnlyList.empty(), source.indexOf("enemy ="), "selected");
        assertTrue(declarationRename.allowed(), declarationRename.refusal());
        assertEquals(2, declarationRename.sites().size());
        int clear = source.indexOf("enemies.clear") + "enemies.".length();
        assertTrue(
                service.completion(source, ast, ReadOnlyList.empty(), clear).stream()
                        .anyMatch(item -> item.label().equals("length")));
        assertTrue(service.hover(source, ast, ReadOnlyList.empty(), clear).isPresent());
    }

    @Test
    void receiverMatrixHandlesNestedCallsVariablesParenthesesAndRecovery() {
        final String declarations =
                """
                declare struct Button() { fn down(value: int) -> bool { return true; } }
                declare struct Pad() { fn left() -> Button { return new Button(); } }
                fn pad(value: int) -> Pad { return new Pad(); }
                fn number() -> int { return 1; }
                """;
        for (final String receiver :
                List.of("pad(number()).left()", "(pad(1).left())", "typed", "inferred")) {
            for (final String suffix : List.of("down(1);", "down(", "")) {
                final String source =
                        declarations
                                + """
                                fn main() -> void {
                                  let typed: Button = new Button();
                                  let inferred = pad(1).left();
                                """
                                + receiver
                                + "."
                                + suffix
                                + "\n}\ndeclare ;";
                final var ast = parseAllowingErrors(source);
                final int member = source.lastIndexOf(receiver + ".") + receiver.length() + 1;
                assertTrue(
                        service.completion(source, ast, ReadOnlyList.empty(), member).stream()
                                .anyMatch(item -> item.label().equals("down")),
                        receiver + "/" + suffix);
                if (!suffix.isEmpty()) {
                    assertTrue(
                            service.hover(source, ast, ReadOnlyList.empty(), member).isPresent(),
                            receiver);
                    assertFalse(
                            service.definition(source, ast, ReadOnlyList.empty(), member).isEmpty(),
                            receiver);
                    assertTrue(
                            service.signatureHelp(source, ast, ReadOnlyList.empty(), member + 5)
                                    .isPresent(),
                            receiver);
                }
            }
        }
    }

    @Test
    void ambiguousAndUnknownReceiverDoNotInventMembers() {
        final String source =
                """
                declare struct A() { fn onlyA() -> int { return 1; } }
                declare struct B() { fn onlyB() -> int { return 2; } }
                fn choose(value: int) -> A { return new A(); }
                fn choose(value: int) -> B { return new B(); }
                fn main() -> void { choose(1).onlyA(); missing().onlyA(); }
                """;
        final var ast = parseOrdinary(source);
        for (final String receiver : List.of("choose(1).", "missing().")) {
            final int offset = source.indexOf(receiver) + receiver.length();
            assertTrue(service.hover(source, ast, ReadOnlyList.empty(), offset).isEmpty());
            assertTrue(service.definition(source, ast, ReadOnlyList.empty(), offset).isEmpty());
            assertTrue(service.completion(source, ast, ReadOnlyList.empty(), offset).isEmpty());
            assertTrue(
                    service.signatureHelp(source, ast, ReadOnlyList.empty(), offset + 6).isEmpty());
        }
    }

    @Test
    void chainedReceiversShareTypeResolutionAcrossEditorialQueries() {
        final String source =
                """
                import { Input } from @sdk:input;
                fn main() -> void {
                  Input.pad().left().down();
                }
                """;
        final var ast = parseOrdinary(source);
        final var supplemental =
                supplementalTopDecls(
                        """
                        declare host Input { fn pad() -> Pad; }
                        declare builtin type Pad(pub id: int) { fn left() -> Button; }
                        declare builtin type Button(pub id: int) { fn down() -> bool; }
                        """);
        final int offset = source.indexOf("down");
        assertAll(
                () ->
                        assertEquals(
                                "Button",
                                service.hover(source, ast, supplemental, offset)
                                        .orElseThrow()
                                        .origin()),
                () ->
                        assertEquals(
                                100,
                                service.definition(source, ast, supplemental, offset)
                                        .getFirst()
                                        .span()
                                        .getFileId()
                                        .getId()),
                () ->
                        assertTrue(
                                service.completion(source, ast, supplemental, offset).stream()
                                        .anyMatch(candidate -> candidate.label().equals("down"))),
                () ->
                        assertEquals(
                                "down() -> bool",
                                service.signatureHelp(source, ast, supplemental, offset + 5)
                                        .orElseThrow()
                                        .signatures()
                                        .getFirst()
                                        .label()));
    }

    @Test
    void shouldResolveGeneralCompletionAndHoverAcrossLocalAndImportedSymbols() {
        final var source =
                """
                import { Log } from @sdk:log;

                fn helper(value: int) -> int {
                  let total = value;
                  Log.info("hello");
                  return total;
                }
                """;
        final var ast = parseOrdinary(source);
        final var supplementalTopDecls =
                supplementalTopDecls(
                        """
                        declare service Log {
                          fn info(message: str) -> void {
                            return;
                          }
                        }
                        """);

        final var completions =
                service.completion(
                        source, ast, supplementalTopDecls, source.indexOf("return total"));

        assertTrue(
                completions.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("fn")
                                        && candidate.kind() == PbsEditorialSymbolKind.KEYWORD));
        assertTrue(
                completions.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("from")
                                        && candidate.kind() == PbsEditorialSymbolKind.KEYWORD));
        assertTrue(
                completions.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("for")
                                        && candidate.detail().contains("until")));
        assertTrue(
                completions.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("value")
                                        && candidate.kind() == PbsEditorialSymbolKind.PARAMETER));
        assertTrue(
                completions.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("total")
                                        && candidate.kind() == PbsEditorialSymbolKind.LOCAL));
        assertTrue(
                completions.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("Log")
                                        && candidate.kind() == PbsEditorialSymbolKind.SERVICE));
        assertTrue(
                completions.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("helper")
                                        && candidate.kind() == PbsEditorialSymbolKind.FUNCTION));

        final var parameterHover = requireHover(source, ast, supplementalTopDecls, "value;");
        assertEquals(PbsEditorialSymbolKind.PARAMETER, parameterHover.kind());
        assertEquals("int", parameterHover.detail());

        final var importedHover = requireHover(source, ast, supplementalTopDecls, "Log.info");
        assertEquals(PbsEditorialSymbolKind.SERVICE, importedHover.kind());
        assertEquals("@sdk:log", importedHover.origin());
    }

    @Test
    void shouldResolveMemberCompletionAndHoverForImportedHostAndBuiltinTypes() {
        final var source =
                """
                import { Input } from @sdk:input;

                fn main() -> void {
                  let touch: InputTouch = Input.touch();
                  Input.touch();
                  touch.x_axis();
                }
                """;
        final var ast = parseOrdinary(source);
        final var supplementalTopDecls =
                supplementalTopDecls(
                        """
                        declare builtin type InputTouch(
                          pub x: int
                        ) {
                          fn x_axis() -> int;
                        }

                        declare host Input {
                          fn touch() -> InputTouch;
                          fn pad() -> InputPad;
                        }

                        declare builtin type InputPad(
                          pub id: int
                        ) {
                          fn strength() -> int;
                        }
                        """);

        final var hostMembers =
                service.completion(source, ast, supplementalTopDecls, source.indexOf("touch();"));

        assertTrue(
                hostMembers.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("touch")
                                        && candidate.kind() == PbsEditorialSymbolKind.METHOD));
        assertTrue(
                hostMembers.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("pad")
                                        && candidate.kind() == PbsEditorialSymbolKind.METHOD));

        final var builtinMembers =
                service.completion(source, ast, supplementalTopDecls, source.indexOf("x_axis();"));

        assertTrue(
                builtinMembers.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("x")
                                        && candidate.kind() == PbsEditorialSymbolKind.FIELD));
        assertTrue(
                builtinMembers.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("x_axis")
                                        && candidate.kind() == PbsEditorialSymbolKind.METHOD));

        final var builtinTypeHover = requireHover(source, ast, supplementalTopDecls, "InputTouch");
        assertEquals(PbsEditorialSymbolKind.BUILTIN_TYPE, builtinTypeHover.kind());

        final var hostMethodHover = requireHover(source, ast, supplementalTopDecls, "touch();");
        assertEquals(PbsEditorialSymbolKind.METHOD, hostMethodHover.kind());
        assertEquals("Input", hostMethodHover.origin());
    }

    @Test
    void shouldExposeDocMetadataOnTopLevelSymbolHover() {
        final var source =
                """
                [Doc(markdown = \"""
                Runs the program.

                - no parameters
                \""")]
                fn run() -> void { return; }
                """;
        final var ast = parseOrdinary(source);

        final var hover = requireHover(source, ast, ReadOnlyList.empty(), "run");

        assertEquals(PbsEditorialSymbolKind.FUNCTION, hover.kind());
        assertEquals("Runs the program.\n\n- no parameters", hover.documentation());
    }

    @Test
    void shouldExposeDocMetadataOnMemberHover() {
        final var source =
                """
                import { Gfx } from @sdk:gfx;

                fn main() -> void {
                  Gfx.draw_pixel(1, 2, 3);
                }
                """;
        final var ast = parseOrdinary(source);
        final var supplementalTopDecls =
                supplementalTopDecls(
                        """
                        declare host Gfx {
                          [Doc(markdown = \"""
                          Draws a single pixel.
                          \""")]
                          fn draw_pixel(x: int, y: int, color: int) -> void;
                        }
                        """);

        final var hover = requireHover(source, ast, supplementalTopDecls, "draw_pixel");

        assertEquals(PbsEditorialSymbolKind.METHOD, hover.kind());
        assertEquals("Draws a single pixel.", hover.documentation());
    }

    @Test
    void shouldResolveSignatureHelpForFunctionMethodAndConstructorCalls() {
        final var source =
                """
                declare struct Vec() {
                  fn blend(dx: int, dy: int) -> int { return dx; }
                }

                fn mix(left: int, right: int) -> int { return left; }

                fn main(vec: Vec) -> void {
                  mix(1, 2);
                  vec.blend(1, 2);
                  new Vec();
                }
                """;
        final var ast = parseOrdinary(source);

        final var functionHelp =
                service.signatureHelp(source, ast, ReadOnlyList.empty(), source.indexOf("2);"));
        assertTrue(functionHelp.isPresent());
        assertEquals(
                "mix(left: int, right: int) -> int",
                functionHelp.orElseThrow().signatures().getFirst().label());
        assertEquals(1, functionHelp.orElseThrow().activeParameter());

        final var methodHelp =
                service.signatureHelp(source, ast, ReadOnlyList.empty(), source.lastIndexOf("2);"));
        assertTrue(methodHelp.isPresent());
        assertEquals(
                "blend(dx: int, dy: int) -> int",
                methodHelp.orElseThrow().signatures().getFirst().label());
        assertEquals(1, methodHelp.orElseThrow().activeParameter());

        final var constructorHelp =
                service.signatureHelp(
                        source, ast, ReadOnlyList.empty(), source.indexOf("Vec();") + 4);
        assertTrue(constructorHelp.isPresent());
        assertEquals("Vec()", constructorHelp.orElseThrow().signatures().getFirst().label());

        final var constructorHover = requireHover(source, ast, ReadOnlyList.empty(), "Vec();");
        assertEquals(PbsEditorialSymbolKind.CONSTRUCTOR, constructorHover.kind());
        assertEquals("Vec()", constructorHover.signatures().getFirst().label());
    }

    @Test
    void showsTheDefaultConstructorOnlyWhenEveryFieldHasAnInitialValue() {
        var source =
                """
                declare struct Ready pub mut (count: int = 0, active: bool = false);
                declare struct Required(pub id: int, pub mut active: bool = false);
                declare struct ReadOnly(pub id: int = 1);
                fn main() { let a = new Ready(); let b = new Required(1, false); let c = new ReadOnly(1); }
                """;
        var ast = parseOrdinary(source);
        var empty = ReadOnlyList.<PbsAst.TopDecl>empty();
        var ready =
                service
                        .signatureHelp(
                                source,
                                ast,
                                empty,
                                source.indexOf("new Ready(") + "new Ready(".length())
                        .orElseThrow()
                        .signatures()
                        .stream()
                        .map(PbsEditorialSignature::label)
                        .toList();
        assertEquals(List.of("Ready()", "Ready(count: int, active: bool)"), ready);
        var required =
                service
                        .signatureHelp(
                                source,
                                ast,
                                empty,
                                source.indexOf("new Required(") + "new Required(".length())
                        .orElseThrow()
                        .signatures()
                        .stream()
                        .map(PbsEditorialSignature::label)
                        .toList();
        assertEquals(List.of("Required(id: int, active: bool)"), required);
        var readOnly =
                service
                        .signatureHelp(
                                source,
                                ast,
                                empty,
                                source.indexOf("new ReadOnly(") + "new ReadOnly(".length())
                        .orElseThrow()
                        .signatures()
                        .stream()
                        .map(PbsEditorialSignature::label)
                        .toList();
        assertEquals(List.of("ReadOnly(id: int)"), readOnly);
    }

    @Test
    void distinguishesPositionalAndNamedConstructorsWithDefaultedFields() {
        var source =
                """
                declare struct Private(value: int = 0) { ctor make() {} }
                declare struct Ready(pub mut value: int = 0) { ctor make(n: int) { this.value = n; } }
                declare struct Generic<T>(pub mut value: int = 0) { ctor make(n: int) { this.value = n; } }
                fn main() {
                    let a = new Private(1); let b = new Private.make();
                    let c = new Ready(); let d = new Ready.make(2); let e = new Generic<int>.make(2);
                }
                """;
        var ast = parseOrdinary(source);
        var empty = ReadOnlyList.<PbsAst.TopDecl>empty();
        for (var entry :
                Map.of(
                                "new Private(", List.of("Private(value: int)"),
                                "new Private.make(", List.of("Private.make()"),
                                "new Ready(", List.of("Ready()", "Ready(value: int)"),
                                "new Ready.make(", List.of("Ready.make(n: int)"),
                                "new Generic<int>.make(", List.of("Generic<int>.make(n: int)"))
                        .entrySet()) {
            var labels =
                    service
                            .signatureHelp(
                                    source,
                                    ast,
                                    empty,
                                    source.indexOf(entry.getKey()) + entry.getKey().length())
                            .orElseThrow()
                            .signatures()
                            .stream()
                            .map(PbsEditorialSignature::label)
                            .toList();
            assertEquals(entry.getValue(), labels, entry.getKey());
        }
    }

    @Test
    void shouldPreserveSemanticParameterNamesForHostAndBuiltinCallables() {
        final var source =
                """
                import { Gfx, Sprite } from @sdk:gfx;

                fn main(sprite: Sprite) -> void {
                  Gfx.draw_pixel(1, 2, 3);
                  sprite.blit(4, 5);
                }
                """;
        final var ast = parseOrdinary(source);
        final var supplementalTopDecls =
                supplementalTopDecls(
                        """
                        declare host Gfx {
                          fn draw_pixel(x: int, y: int, color: int) -> void;
                        }

                        declare builtin type Sprite(
                          pub id: int
                        ) {
                          fn blit(x: int, y: int) -> void;
                        }
                        """);

        final var hostHelp =
                service.signatureHelp(source, ast, supplementalTopDecls, source.indexOf("2, 3"));
        assertTrue(hostHelp.isPresent());
        assertEquals(
                "draw_pixel(x: int, y: int, color: int) -> void",
                hostHelp.orElseThrow().signatures().getFirst().label());
        assertFalse(hostHelp.orElseThrow().signatures().getFirst().label().contains("arg"));

        final var builtinHelp =
                service.signatureHelp(source, ast, supplementalTopDecls, source.indexOf("5);"));
        assertTrue(builtinHelp.isPresent());
        assertEquals(
                "blit(x: int, y: int) -> void",
                builtinHelp.orElseThrow().signatures().getFirst().label());
        assertFalse(builtinHelp.orElseThrow().signatures().getFirst().label().contains("arg"));

        final var hostCompletion =
                service.completion(source, ast, supplementalTopDecls, source.indexOf("draw_pixel"));
        assertTrue(
                hostCompletion.stream()
                        .anyMatch(candidate ->
                                candidate.label().equals("draw_pixel")
                                        && candidate
                                                .detail()
                                                .equals(
                                                        "draw_pixel(x: int, y: int, color: int) -> void")));
    }

    @Test
    void shouldResolveDefinitionForLocalsParametersMembersAndCanonicalImports() {
        final var source =
                """
                import { Log as Logger } from @sdk:log;

                fn helper(value: int) -> int {
                  let total = value;
                  Logger.info("hello");
                  missingName;
                  return total;
                }
                """;
        final var ast = parseOrdinary(source);
        final var supplementalTopDecls =
                supplementalTopDecls(
                        """
                        declare service Log {
                          fn info(message: str) -> void {
                            return;
                          }
                        }
                        """);

        final var parameter = requireDefinition(source, ast, supplementalTopDecls, "value;");
        assertEquals(1, parameter.size());
        assertEquals(0, parameter.getFirst().span().getFileId().getId());
        assertTrue(parameter.getFirst().span().contains(source.indexOf("value: int")));

        final var local = requireDefinition(source, ast, supplementalTopDecls, "total;");
        assertEquals(1, local.size());
        assertEquals(0, local.getFirst().span().getFileId().getId());
        assertTrue(local.getFirst().span().contains(source.indexOf("total = value")));

        final var function = requireDefinition(source, ast, supplementalTopDecls, "helper(value");
        assertEquals(1, function.size());
        assertEquals(0, function.getFirst().span().getFileId().getId());
        assertTrue(function.getFirst().span().getStart() <= source.indexOf("fn helper"));

        final var imported = requireDefinition(source, ast, supplementalTopDecls, "Logger.info");
        assertEquals(1, imported.size());
        assertEquals(100, imported.getFirst().span().getFileId().getId());
        assertNotEquals(
                ast.span().getFileId().getId(), imported.getFirst().span().getFileId().getId());

        final var member = requireDefinition(source, ast, supplementalTopDecls, "info(");
        assertEquals(1, member.size());
        assertEquals(100, member.getFirst().span().getFileId().getId());

        assertTrue(
                service.definition(source, ast, supplementalTopDecls, source.indexOf("fn helper"))
                        .isEmpty());
        assertTrue(
                service.definition(source, ast, supplementalTopDecls, source.indexOf("int"))
                        .isEmpty());
        assertTrue(
                service.definition(source, ast, supplementalTopDecls, source.indexOf("missingName"))
                        .isEmpty());
    }

    @Test
    void shouldReturnEveryMatchingDeclarationLocationForOverloadedMembers() {
        final var source =
                """
                declare struct Vec() {
                  fn blend(dx: int) -> int { return dx; }
                  fn blend(dx: int, dy: int) -> int { return dx; }
                }

                fn main(vec: Vec) -> void {
                  vec.blend(1, 2);
                }
                """;
        final var ast = parseOrdinary(source);
        final var locations = requireDefinition(source, ast, ReadOnlyList.empty(), "blend(1");
        assertEquals(2, locations.size());
        assertTrue(locations.getFirst().span().contains(source.indexOf("fn blend(dx: int)")));
        assertTrue(locations.get(1).span().contains(source.indexOf("fn blend(dx: int, dy: int)")));
    }

    @Test
    void referenceSelectionInCallChainKeepsOnlySelectedCallee() {
        var source =
                "declare struct Box() { fn value() -> int { return 1; } } fn make() -> Box { return new Box(); } fn test() { let x = make().value(); }";
        var ast = parseOrdinary(source);
        var resolve =
                service.referenceDefinitions(
                        source,
                        ast,
                        ReadOnlyList.empty(),
                        FESurfaceContext.empty(),
                        () -> {},
                        new PbsSourceBindings(Map.of()));
        var make = resolve.apply(source.lastIndexOf("make()"));
        var value = resolve.apply(source.lastIndexOf("value()"));
        assertEquals(1, make.size());
        assertTrue(make.getFirst().span().contains(source.indexOf("fn make()")));
        assertEquals(1, value.size());
        assertTrue(value.getFirst().span().contains(source.indexOf("fn value()")));
    }

    @Test
    void enclosingStatementProvidesExpectedTypeToNestedCallAndCondition() {
        var source =
                "fn val() -> int { return 1; } fn val() -> bool { return true; } fn consume(i: int) {} fn test() { consume(val()); if val() { return; } }";
        var ast = parseOrdinary(source);
        var resolve =
                service.referenceDefinitions(
                        source,
                        ast,
                        ReadOnlyList.empty(),
                        FESurfaceContext.empty(),
                        () -> {},
                        new PbsSourceBindings(Map.of()));
        var argument = resolve.apply(source.indexOf("val());"));
        var condition = resolve.apply(source.indexOf("val() {"));
        assertEquals(1, argument.size());
        assertTrue(argument.getFirst().span().contains(source.indexOf("fn val() -> int")));
        assertEquals(1, condition.size());
        assertTrue(condition.getFirst().span().contains(source.indexOf("fn val() -> bool")));
    }

    @Test
    void assignmentTargetTypeSelectsReferenceOverload() {
        var source =
                "declare global g: int = 0; fn val() -> int { return 1; } fn val() -> bool { return true; } fn test() { g = val(); let b: bool = true; b = val(); }";
        var ast = parseOrdinary(source);
        var resolve =
                service.referenceDefinitions(
                        source,
                        ast,
                        ReadOnlyList.empty(),
                        FESurfaceContext.empty(),
                        () -> {},
                        new PbsSourceBindings(Map.of()));
        var globalCall = resolve.apply(source.indexOf("val();"));
        var localCall = resolve.apply(source.lastIndexOf("val();"));
        assertEquals(1, globalCall.size());
        assertTrue(globalCall.getFirst().span().contains(source.indexOf("fn val() -> int")));
        assertEquals(1, localCall.size());
        assertTrue(localCall.getFirst().span().contains(source.indexOf("fn val() -> bool")));
    }

    @Test
    void ambiguousReferenceCandidatesAreFilteredByArgumentAndScope() {
        var source =
                "fn val(x: int) -> int { return 1; } fn val(x: int) -> bool { return true; } fn val(x: bool) -> int { return 2; } fn test() { let x = val(1); }";
        var ast = parseOrdinary(source);
        var bindings = new PbsSourceBindings(Map.of());
        var exact =
                service.referenceDefinitions(
                        source,
                        ast,
                        ReadOnlyList.empty(),
                        FESurfaceContext.empty(),
                        () -> {},
                        bindings);
        var candidates =
                service.referenceDefinitions(
                        source,
                        ast,
                        ReadOnlyList.empty(),
                        FESurfaceContext.empty(),
                        () -> {},
                        bindings,
                        true);
        var offset = source.lastIndexOf("val(1)");
        assertTrue(exact.apply(offset).isEmpty());
        var choices = candidates.apply(offset);
        assertEquals(2, choices.size());
        assertTrue(
                choices.stream()
                        .noneMatch(c -> c.span().contains(source.indexOf("fn val(x: bool)"))));
    }

    @Test
    void referenceDeclarationsRecognizeRomAndItsFields() {
        var source = "rom Record { value: int; } fn read(x: Record) {}";
        var ast = parseOrdinary(source);
        var names =
                service.referenceDeclarations(
                        source, ast, ReadOnlyList.empty(), FESurfaceContext.empty(), () -> {});
        var rom = names.apply(source.indexOf("Record"));
        var field = names.apply(source.indexOf("value"));
        assertNotNull(rom);
        assertNotNull(field);
        assertNull(names.apply(source.lastIndexOf("Record")));
        assertTrue(rom.contains(source.indexOf("rom Record")));
        assertTrue(field.contains(source.indexOf("value")));
    }

    @Test
    void boundReferenceDefinitionsShareIdentityForDeclarationAndUse() {
        var source =
                "fn helper(value: int) -> int { return value; } fn frame() -> void { helper(1); }";
        var ast = parseOrdinary(source);
        var resolve =
                service.referenceDefinitions(
                        source,
                        ast,
                        ReadOnlyList.empty(),
                        FESurfaceContext.empty(),
                        () -> {},
                        new PbsSourceBindings(Map.of()));
        var declaration = resolve.apply(source.indexOf("helper(value"));
        var use = resolve.apply(source.indexOf("helper(1)"));
        assertEquals(1, declaration.size());
        assertEquals(declaration, use);
        var names =
                service.referenceDeclarations(
                        source, ast, ReadOnlyList.empty(), FESurfaceContext.empty(), () -> {});
        assertNotNull(names.apply(source.indexOf("helper(value")));
        assertNull(names.apply(source.indexOf("helper(1)")));
    }

    @Test
    void shouldCollectSameFileReferencesForPhysicalSymbolsAndSkipTrivia() {
        final var source =
                """
                fn helper(value: int) -> int {
                  let total = value;
                  return total;
                }

                fn frame() -> void {
                  helper(1);
                  helper(2);
                  // helper
                  let text = "helper";
                  missingName;
                }
                """;
        final var ast = parseOrdinary(source);

        final var helperRefs =
                service.references(source, ast, ReadOnlyList.empty(), source.indexOf("helper(1)"));
        assertEquals(3, helperRefs.size(), helperRefs.toString());
        assertTrue(
                helperRefs.stream()
                        .anyMatch(location ->
                                location.span().contains(source.indexOf("helper(value"))));
        assertTrue(
                helperRefs.stream()
                        .anyMatch(
                                location -> location.span().contains(source.indexOf("helper(1)"))));
        assertTrue(
                helperRefs.stream()
                        .anyMatch(
                                location -> location.span().contains(source.indexOf("helper(2)"))));
        assertTrue(
                helperRefs.stream()
                        .noneMatch(
                                location -> location.span().contains(source.indexOf("// helper"))));
        assertTrue(
                helperRefs.stream()
                        .noneMatch(location ->
                                location.span().contains(source.indexOf("\"helper\""))));

        final var parameterRefs =
                service.references(source, ast, ReadOnlyList.empty(), source.indexOf("value;"));
        assertEquals(2, parameterRefs.size());
        assertTrue(
                parameterRefs.stream()
                        .anyMatch(location ->
                                location.span().contains(source.indexOf("value: int"))));
        assertTrue(
                parameterRefs.stream()
                        .anyMatch(location -> location.span().contains(source.indexOf("value;"))));

        final var localRefs =
                service.references(source, ast, ReadOnlyList.empty(), source.indexOf("total;"));
        assertEquals(1, localRefs.size());
        assertTrue(localRefs.getFirst().span().contains(source.indexOf("total;")));
        assertTrue(
                service.definition(
                                source, ast, ReadOnlyList.empty(), source.indexOf("total = value"))
                        .isEmpty());

        assertTrue(
                service.references(source, ast, ReadOnlyList.empty(), source.indexOf("fn helper"))
                        .isEmpty());
        assertTrue(
                service.references(source, ast, ReadOnlyList.empty(), source.indexOf("int"))
                        .isEmpty());
        assertTrue(
                service.references(source, ast, ReadOnlyList.empty(), source.indexOf("missingName"))
                        .isEmpty());
    }

    @Test
    void declarationUsageLookupKeepsRecursionAndUsesExactBindingNames() {
        final var source =
                """
                declare struct Counter() {
                    fn advance(next: int) -> int {
                        return this.advance(next);
                    }
                }
                fn helper(value: int) -> int {
                    let total = value;
                    return helper(total);
                }
                fn unused() -> void {}
                """;
        final var cursor =
                new PbsEditorialSupportService.EditorialDocument(
                        source, parseOrdinary(source), ReadOnlyList.empty(), null);
        assertEquals(
                List.of((long) source.indexOf("helper(total")),
                usageStarts(cursor, source.indexOf("helper(value")));
        assertEquals(
                List.of((long) source.indexOf("advance(next);")),
                usageStarts(cursor, source.indexOf("advance(next:")));
        assertEquals(
                List.of((long) source.indexOf("value;")),
                usageStarts(cursor, source.indexOf("value: int")));
        assertEquals(
                List.of((long) source.indexOf("total);")),
                usageStarts(cursor, source.indexOf("total =")));
        assertTrue(usageStarts(cursor, source.indexOf("unused")).isEmpty());
        assertTrue(
                service.usagesAtDeclaration(cursor, source.indexOf("helper(total"), List::of)
                        .isEmpty());
        assertTrue(
                service.usagesAtDeclaration(cursor, source.indexOf("advance(next);"), List::of)
                        .isEmpty());
    }

    @Test
    void declarationUsageLookupKeepsScopedInitializerAndIteratorReferencesSeparate() {
        final var source =
                """
                declare struct Point();
                declare contract Sample { fn update(item: Point) -> void; }
                implements Sample for Point using receiver {
                    fn update(item: Point) -> void { let copied = item; }
                }
                fn check(value: int) -> int {
                    if true { let value = value; return value; }
                    for index: int from 0 until 1 { let copied = index; }
                    return value;
                }
                """;
        final var cursor =
                new PbsEditorialSupportService.EditorialDocument(
                        source, parseOrdinary(source), ReadOnlyList.empty(), null);
        assertEquals(
                List.of((long) source.indexOf("value;"), (long) source.lastIndexOf("value;")),
                usageStarts(cursor, source.indexOf("value: int")));
        assertEquals(
                List.of((long) source.indexOf("return value;") + "return ".length()),
                usageStarts(cursor, source.indexOf("value =")));
        assertEquals(
                List.of((long) source.indexOf("index;")),
                usageStarts(cursor, source.indexOf("index: int")));
        assertTrue(usageStarts(cursor, source.indexOf("item: Point")).isEmpty());
        assertEquals(
                List.of((long) source.indexOf("item;")),
                usageStarts(cursor, source.lastIndexOf("item: Point")));
    }

    private List<Long> usageStarts(
            PbsEditorialSupportService.EditorialDocument cursor, int offset) {
        return service.usagesAtDeclaration(cursor, offset, List::of).orElseThrow().stream()
                .map(usage -> usage.span().getStart())
                .toList();
    }

    @Test
    void shouldCollectImportedAndOverloadedReferencesByDefinitionIntersection() {
        final var importedSource =
                """
                declare service Log {
                  fn info(message: str) -> void {
                    return;
                  }
                }
                """;
        final var importedAst = parseInterface(importedSource, new FileId(100));
        final var source =
                """
                import { Log as Logger } from @sdk:log;

                declare struct Vec() {
                  fn blend(dx: int) -> int { return dx; }
                  fn blend(dx: int, dy: int) -> int { return dx; }
                }

                fn frame(vec: Vec) -> void {
                  Logger.info("a");
                  Logger.info("b");
                  vec.blend(1, 2);
                }
                """;
        final var ast = parseOrdinary(source);
        final var supplementalTopDecls = importedAst.topDecls();

        final var infoRefs =
                service.references(
                        new PbsEditorialSupportService.EditorialDocument(
                                source, ast, supplementalTopDecls, null),
                        source.indexOf("info(\"a\")"),
                        List.of(
                                new PbsEditorialSupportService.EditorialDocument(
                                        source, ast, supplementalTopDecls, null),
                                new PbsEditorialSupportService.EditorialDocument(
                                        importedSource, importedAst, ReadOnlyList.empty(), null)));
        assertEquals(
                2,
                infoRefs.stream()
                        .filter(location -> location.span().getFileId().getId() == 0)
                        .count());
        assertTrue(
                infoRefs.stream()
                        .anyMatch(location ->
                                location.span().contains(source.indexOf("info(\"a\")"))));
        assertTrue(
                infoRefs.stream()
                        .anyMatch(location ->
                                location.span().contains(source.indexOf("info(\"b\")"))));

        final var blendRefs =
                service.references(source, ast, supplementalTopDecls, source.indexOf("blend(1"));
        assertTrue(
                blendRefs.stream()
                        .anyMatch(location -> location.span().contains(source.indexOf("blend(1"))));
        final var blendIdentity =
                service.definition(source, ast, supplementalTopDecls, source.indexOf("blend(1"));
        assertEquals(2, blendIdentity.size());
    }

    private List<PbsEditorialLocation> requireDefinition(
            final String source,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final String needle) {
        final int offset = source.indexOf(needle);
        assertTrue(offset >= 0, "Expected to find needle: " + needle);
        final var locations = service.definition(source, ast, supplementalTopDecls, offset);
        assertFalse(locations.isEmpty(), "Expected definition for needle: " + needle);
        return locations;
    }

    @Test
    void shouldBuildAstBackedOutlineHierarchyAndKeepOverloadsAsSiblings() {
        final var source =
                """
                import { Log } from @sdk:log;

                [Init]
                fn init() -> void { return; }
                fn helper(a: int) -> int { return a; }
                fn helper(a: int, b: int) -> int { return a; }
                declare struct Point(x: int, pub y: int) {
                  ctor make(x: int) { return; }
                  fn run() -> void { return; }
                }
                declare contract TickLike { fn tick(dt: int) -> void; }
                declare service Physics { fn tick() -> void { return; } }
                declare error Io { NotFound; Busy; }
                declare enum Mode(Idle = 0, Run = 1);
                fn OnClick(x: int) -> result<Io> int { return ok(x); }
                declare global STATE: int = 10;
                declare const LIMIT: int = 10;
                implements TickLike for Point using s { fn tick(dt: int) -> void { return; } }

                fn frame() -> void {
                  let local = 1;
                  helper(local);
                }
                """;
        final var ast = parseOrdinary(source);
        final var symbols = service.documentSymbols(ast);

        assertEquals(
                List.of(
                        "init",
                        "helper",
                        "helper",
                        "Point",
                        "TickLike",
                        "Physics",
                        "Io",
                        "Mode",
                        "OnClick",
                        "STATE",
                        "LIMIT",
                        "TickLike",
                        "frame"),
                names(symbols));
        assertTrue(
                symbols.stream()
                        .noneMatch(symbol ->
                                symbol.name().equals("Log") || symbol.name().equals("local")));
        assertTrue(symbols.getFirst().name().equals("init"));
        assertFalse(symbols.getFirst().name().contains("Init"));
        assertEquals("(a: int) -> int", symbols.get(1).detail());
        assertEquals("(a: int, b: int) -> int", symbols.get(2).detail());

        final var point = requireNamed(symbols, "Point");
        assertEquals(PbsEditorialSymbolKind.STRUCT, point.kind());
        assertEquals(List.of("x", "y", "make", "run"), names(point.children()));
        assertEquals(PbsEditorialSymbolKind.FIELD, point.children().getFirst().kind());
        assertEquals("int", point.children().getFirst().detail());
        assertEquals(PbsEditorialSymbolKind.CONSTRUCTOR, point.children().get(2).kind());
        assertEquals("(x: int)", point.children().get(2).detail());
        assertEquals(PbsEditorialSymbolKind.METHOD, point.children().get(3).kind());

        final var contract = symbols.get(4);
        assertEquals(PbsEditorialSymbolKind.CONTRACT, contract.kind());
        assertEquals(List.of("tick"), names(contract.children()));
        assertEquals("(dt: int) -> void", contract.children().getFirst().detail());

        final var physics = requireNamed(symbols, "Physics");
        assertEquals(PbsEditorialSymbolKind.SERVICE, physics.kind());
        assertEquals(List.of("tick"), names(physics.children()));

        final var error = requireNamed(symbols, "Io");
        assertEquals(PbsEditorialSymbolKind.ERROR, error.kind());
        assertEquals(List.of("NotFound", "Busy"), names(error.children()));

        final var mode = requireNamed(symbols, "Mode");
        assertEquals(PbsEditorialSymbolKind.ENUM, mode.kind());
        assertEquals(List.of("Idle", "Run"), names(mode.children()));
        assertEquals("0", mode.children().getFirst().detail());

        final var callback = requireNamed(symbols, "OnClick");
        assertEquals(PbsEditorialSymbolKind.FUNCTION, callback.kind());
        assertEquals("(x: int) -> result<Io> int", callback.detail());

        assertEquals(PbsEditorialSymbolKind.GLOBAL, requireNamed(symbols, "STATE").kind());
        assertEquals("int", requireNamed(symbols, "STATE").detail());
        assertEquals(PbsEditorialSymbolKind.CONST, requireNamed(symbols, "LIMIT").kind());

        final var implementsSymbol = symbols.get(11);
        assertEquals("TickLike", implementsSymbol.name());
        assertEquals("Point", implementsSymbol.detail());
        assertEquals(PbsEditorialSymbolKind.CONTRACT, implementsSymbol.kind());
        assertEquals(List.of("tick"), names(implementsSymbol.children()));
    }

    @Test
    void shouldFlattenOutlineMembersForWorkspaceSearchAndFilterByName() {
        final var source =
                """
                import { Log } from @sdk:log;

                declare struct Vec(x: int) {
                  ctor make(x: int) { return; }
                  fn blend(dx: int, dy: int) -> int { return dx; }
                }

                fn helper() -> int { return 42; }
                fn helper(value: int) -> int { return value; }

                fn frame() -> void {
                  let local = 1;
                  helper(local);
                }
                """;
        final var ast = parseOrdinary(source);
        final var all = service.workspaceSymbols(ast, "");
        assertEquals(
                List.of("Vec", "x", "make", "blend", "helper", "helper", "frame"),
                all.stream().map(PbsEditorialWorkspaceSymbol::name).toList());
        assertEquals("", all.getFirst().containerName());
        assertEquals(
                "Vec",
                all.stream()
                        .filter(symbol -> symbol.name().equals("blend"))
                        .findFirst()
                        .orElseThrow()
                        .containerName());
        assertEquals(
                "Vec",
                all.stream()
                        .filter(symbol -> symbol.name().equals("x"))
                        .findFirst()
                        .orElseThrow()
                        .containerName());
        assertTrue(
                all.stream()
                        .noneMatch(symbol ->
                                symbol.name().equals("Log") || symbol.name().equals("local")));

        final var blendHits = service.workspaceSymbols(ast, "BLEND");
        assertEquals(
                List.of("blend"),
                blendHits.stream().map(PbsEditorialWorkspaceSymbol::name).toList());
        assertEquals("Vec", blendHits.getFirst().containerName());

        final var helperHits = service.workspaceSymbols(ast, "helper");
        assertEquals(2, helperHits.size());
        assertNotEquals(helperHits.getFirst().detail(), helperHits.get(1).detail());

        final var qualifiedMiss = service.workspaceSymbols(ast, "Vec.blend");
        assertTrue(qualifiedMiss.isEmpty());
    }

    @Test
    void shouldOmitInvalidDeclarationsAndKeepNamedDeclsFromRecoveredAst() {
        final var source =
                """
                declare ;
                fn ok() -> int { return 1; }
                """;
        final var ast = parseAllowingErrors(source);
        final var symbols = service.documentSymbols(ast);
        assertEquals(List.of("ok"), names(symbols));
        assertEquals(PbsEditorialSymbolKind.FUNCTION, symbols.getFirst().kind());
        final var workspaceSymbols = service.workspaceSymbols(ast, "");
        assertEquals(
                List.of("ok"),
                workspaceSymbols.stream().map(PbsEditorialWorkspaceSymbol::name).toList());
    }

    @Test
    void shouldOutlineHostAndBuiltinTypeDeclarationsFromInterfaceModules() {
        final var source =
                """
                declare host Gfx {
                  fn clear(color: int) -> void;
                }
                declare builtin type Color(
                  pub r: int
                ) {
                  fn pack() -> int;
                }
                """;
        final var ast = parseInterface(source, new FileId(0));
        final var symbols = service.documentSymbols(ast);
        assertEquals(List.of("Gfx", "Color"), names(symbols));
        assertEquals(PbsEditorialSymbolKind.HOST, symbols.getFirst().kind());
        assertEquals(List.of("clear"), names(symbols.getFirst().children()));
        assertEquals(PbsEditorialSymbolKind.BUILTIN_TYPE, symbols.get(1).kind());
        assertEquals(List.of("r", "pack"), names(symbols.get(1).children()));
    }

    @Test
    void renameRejectsNominalNameCollisionAndReferenceScopeCapture() {
        final String source =
                """
                declare struct Alpha();
                declare struct Beta();
                declare const value: int = 2;
                fn example() -> int {
                  let replacement = 3;
                  return value + replacement;
                }
                """;
        final var ast = parseOrdinary(source);
        final var nominal =
                service.rename(source, ast, ReadOnlyList.empty(), source.indexOf("Alpha"), "Beta");
        assertFalse(nominal.allowed());
        assertEquals("name collision", nominal.refusal());
        final var binding =
                service.rename(
                        source, ast, ReadOnlyList.empty(), source.indexOf("value"), "replacement");
        assertFalse(binding.allowed());
        assertEquals("name collision", binding.refusal());
    }

    @Test
    void renameRewritesPhysicalFunctionSitesAndSkipsCommentsStringsAndCollisions() {
        final var source =
                """
                fn helper() -> int { return 1; }

                fn helper(value: int) -> int { return value; }

                fn frame() -> void {
                  helper();
                  helper(2);
                  // helper
                  let text = "helper";
                }
                """;
        final var ast = parseOrdinary(source);
        final var renamed =
                service.rename(
                        source, ast, ReadOnlyList.empty(), source.indexOf("helper();"), "aid");
        assertTrue(renamed.allowed(), renamed.refusal());
        assertEquals(4, renamed.sites().size(), renamed.sites().toString());
        assertTrue(
                service.prepareRename(
                                source, ast, ReadOnlyList.empty(), source.indexOf("helper();"))
                        .isPresent());

        final var keyword =
                service.rename(
                        source, ast, ReadOnlyList.empty(), source.indexOf("helper();"), "fn");
        assertFalse(keyword.allowed());
        assertEquals("invalid identifier", keyword.refusal());

        final var collision =
                service.rename(
                        source, ast, ReadOnlyList.empty(), source.indexOf("helper();"), "frame");
        assertFalse(collision.allowed());
        assertEquals("name collision", collision.refusal());
    }

    @Test
    void renameAllowsLocalNameSpanAndRefusesAliasBuiltinAndErrorLabel() {
        final var source =
                """
                import { Log as Logger } from @sdk:log;

                declare error Boom {
                  Missing;
                }

                fn frame() -> void {
                  let total = 1;
                  Logger.info("x");
                  let n: int = total;
                  n;
                }
                """;
        final var ast = parseOrdinary(source);
        final var supplemental =
                supplementalTopDecls(
                        """
                        declare service Log {
                          fn info(message: str) -> void {
                            return;
                          }
                        }
                        """);

        final var local =
                service.rename(source, ast, supplemental, source.indexOf("total ="), "sum");
        assertTrue(local.allowed(), local.refusal());
        assertEquals(2, local.sites().size(), local.sites().toString());

        final var alias =
                service.prepareRename(source, ast, supplemental, source.indexOf("Logger.info"));
        assertTrue(alias.isEmpty());

        final var builtin =
                service.prepareRename(source, ast, supplemental, source.indexOf("int = total"));
        assertTrue(builtin.isEmpty());

        final var errorLabel =
                service.prepareRename(source, ast, supplemental, source.indexOf("Missing"));
        assertTrue(errorLabel.isEmpty());
    }

    @Test
    void renameOfExportDoesNotRewriteDifferingAlias() {
        final var exporter =
                """
                fn helper() -> int { return 1; }
                """;
        final var importer =
                """
                import { helper as aid } from @sdk:log;

                fn frame() -> void {
                  aid();
                }
                """;
        final var exporterAst = parse(exporter, new FileId(1), PbsParser.ParseMode.ORDINARY);
        final var importerAst = parseOrdinary(importer);
        final var exporterDoc =
                new PbsEditorialSupportService.EditorialDocument(
                        exporter, exporterAst, ReadOnlyList.empty(), FESurfaceContext.empty());
        final var importerDoc =
                new PbsEditorialSupportService.EditorialDocument(
                        importer, importerAst, exporterAst.topDecls(), FESurfaceContext.empty());
        final var renamed =
                service.rename(
                        exporterDoc,
                        exporter.indexOf("helper"),
                        "renamed",
                        List.of(exporterDoc, importerDoc));
        assertTrue(renamed.allowed(), renamed.refusal());
        assertEquals(2, renamed.sites().size(), renamed.sites().toString());
        assertTrue(
                renamed.sites().stream()
                        .anyMatch(site ->
                                site.span().getFileId().equals(exporterAst.span().getFileId())));
        assertTrue(
                renamed.sites().stream()
                        .anyMatch(site ->
                                site.span().getFileId().equals(importerAst.span().getFileId())));
        final int aliasUse = importer.indexOf("aid();");
        assertTrue(
                renamed.sites().stream()
                        .noneMatch(site ->
                                site.span().getFileId().equals(importerAst.span().getFileId())
                                        && site.span().getStart() == aliasUse));
    }

    @Test
    void renameKeepsTheCursorSiteFirstAndDeduplicatesRepeatedDocuments() {
        var source =
                """
                fn helper() -> int { return 1; }
                fn caller() -> int { return helper(); }
                """;
        var document =
                new PbsEditorialSupportService.EditorialDocument(
                        source,
                        parseOrdinary(source),
                        ReadOnlyList.empty(),
                        FESurfaceContext.empty());
        int cursor = source.lastIndexOf("helper");
        var documents = List.of(document, document);

        var prepared = service.prepareRename(document, cursor, documents).orElseThrow();
        var rename = service.rename(document, cursor, "renamed", documents);

        assertTrue(rename.allowed(), rename.refusal());
        assertEquals(prepared.span().getStart(), rename.placeholder().span().getStart());
        assertEquals(prepared.span().getEnd(), rename.placeholder().span().getEnd());
        assertEquals(
                List.of((long) cursor, (long) source.indexOf("helper")),
                rename.sites().stream().map(site -> site.span().getStart()).toList());
    }

    @Test
    void fieldRenameChecksCollisionsWithinTheOwningStruct() {
        var source =
                """
                declare struct Holder(pub first: int, pub second: int);
                declare struct Other(pub unrelated: int);
                fn read(value: Holder) -> int { return value.first; }
                """;
        var ast = parseOrdinary(source);
        int cursor = source.lastIndexOf("first");

        var collision = service.rename(source, ast, ReadOnlyList.empty(), cursor, "second");
        var unrelated = service.rename(source, ast, ReadOnlyList.empty(), cursor, "unrelated");

        assertFalse(collision.allowed());
        assertEquals("name collision", collision.refusal());
        assertTrue(unrelated.allowed(), unrelated.refusal());
    }

    private PbsEditorialResolvedSymbol requireHover(
            final String source,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final String needle) {
        final int offset = source.indexOf(needle);
        assertTrue(offset >= 0, "Expected to find needle: " + needle);
        return service.hover(source, ast, supplementalTopDecls, offset).orElseThrow();
    }

    private ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls(
            final String... interfaceModuleSources) {
        final ArrayList<PbsAst.TopDecl> topDecls = new ArrayList<>();
        int fileNumber = 100;
        for (final var source : interfaceModuleSources) {
            topDecls.addAll(parseInterface(source, new FileId(fileNumber)).topDecls().asList());
            fileNumber += 1;
        }
        return ReadOnlyList.wrap(topDecls);
    }

    private List<String> names(final List<PbsEditorialDocumentSymbol> symbols) {
        return symbols.stream().map(PbsEditorialDocumentSymbol::name).toList();
    }

    private PbsEditorialDocumentSymbol requireNamed(
            final List<PbsEditorialDocumentSymbol> symbols, final String name) {
        return symbols.stream()
                .filter(symbol -> symbol.name().equals(name))
                .findFirst()
                .orElseThrow(() ->
                        new AssertionError("missing symbol: " + name + " in " + names(symbols)));
    }

    private PbsAst.File parseAllowingErrors(final String source) {
        final var diagnostics = DiagnosticSink.empty();
        final var fileId = new FileId(0);
        final var tokens = PbsLexer.lex(source, fileId, diagnostics);
        return PbsParser.parse(tokens, fileId, diagnostics, PbsParser.ParseMode.ORDINARY);
    }

    private PbsAst.File parseOrdinary(final String source) {
        return parse(source, new FileId(0), PbsParser.ParseMode.ORDINARY);
    }

    private PbsAst.File parseInterface(final String source, final FileId fileId) {
        return parse(source, fileId, PbsParser.ParseMode.INTERFACE_MODULE);
    }

    private PbsAst.File parse(
            final String source, final FileId fileId, final PbsParser.ParseMode parseMode) {
        final var diagnostics = DiagnosticSink.empty();
        final var tokens = PbsLexer.lex(source, fileId, diagnostics);
        final var ast = PbsParser.parse(tokens, fileId, diagnostics, parseMode);
        assertFalse(
                diagnostics.hasErrors(),
                () -> "Unexpected parse errors: " + diagnostics.stream().toList());
        return ast;
    }
}
