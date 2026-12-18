package p.studio.core.assets.animation;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import p.animation.*;
import p.studio.api.assets.*;
import p.studio.api.assets.animation.AnimationService;

/** Shared application service. Manual/task adapters supply existing authority before entry. */
public final class DefaultAnimationService implements p.studio.core.assets.AnimationOperations {
    private final GlyphBankLayoutSource layouts;
    private final AssetCatalog assets;
    private final AnimationCodec codec = new AnimationCodec();
    private final AnimationValidator validator = new AnimationValidator();
    private final AnimationPreviewRenderer renderer = new AnimationPreviewRenderer();

    public DefaultAnimationService(GlyphBankLayoutSource layouts, AssetCatalog assets) {
        this.layouts = Objects.requireNonNull(layouts);
        this.assets = Objects.requireNonNull(assets);
    }

    public AnimationService.Response getForAsset(
            p.studio.api.project.ProjectReference project,
            AssetReference reference,
            Runnable authority,
            Consumer<Runnable> publication) {
        authority.run();
        var matches =
                assets.list(project, false).stream()
                        .filter(a ->
                                a.family() == AssetFamily.GLYPH_BANK
                                        && a.registrationState()
                                                == AssetRegistrationState.REGISTERED
                                        && a.matches(
                                                reference, project.rootPath().resolve("assets")))
                        .toList();
        if (matches.size() != 1 || matches.getFirst().assetUuid() == null)
            throw new IllegalArgumentException(
                    "Animation bank has no unique registered identity: " + reference.value());
        return execute(
                AnimationService.Request.get(
                        project, UUID.fromString(matches.getFirst().assetUuid())),
                authority,
                publication);
    }

    public AnimationService.Response execute(
            AnimationService.Request request, Runnable authority, Consumer<Runnable> publication) {
        authority.run();
        checkCancellation();
        if (request.operation() == AnimationService.Operation.LIST) {
            var views = new ArrayList<AnimationService.View>();
            for (var asset : assets.list(request.project(), false)) {
                if (asset.family() != AssetFamily.GLYPH_BANK
                        || asset.registrationState() != AssetRegistrationState.REGISTERED) continue;
                try {
                    var node =
                            new com.fasterxml.jackson.databind.ObjectMapper()
                                    .readTree(asset.root().resolve("asset.json").toFile());
                    var uuid = UUID.fromString(node.path("asset_uuid").asText());
                    if (request.assetUuid() == null || request.assetUuid().equals(uuid))
                        views.add(
                                execute(
                                                AnimationService.Request.get(
                                                        request.project(), uuid),
                                                authority,
                                                publication)
                                        .view());
                } catch (java.io.IOException | IllegalArgumentException failure) {
                    // Report malformed registered definitions rather than returning a stale cached
                    // catalog.
                    views.add(
                            new AnimationService.View(
                                    null,
                                    null,
                                    "",
                                    null,
                                    List.of(),
                                    "",
                                    List.of(
                                            new AnimationDiagnostic(
                                                    "bank_read", "", failure.getMessage()))));
                }
            }
            authority.run();
            return new AnimationService.Response(
                    null,
                    views,
                    null,
                    null,
                    views.stream().flatMap(v -> v.diagnostics().stream()).toList());
        }
        Objects.requireNonNull(request.assetUuid(), "assetUuid");
        return layouts.withLayout(
                request.project().rootPath(),
                request.assetUuid(),
                bank -> {
                    authority.run();
                    checkCancellation();
                    Path file = definitionPath(request, bank);
                    var current = read(file, bank);
                    var candidate =
                            request.document() == null ? current.document() : request.document();
                    return switch (request.operation()) {
                        case GET -> AnimationService.Response.of(current);
                        case VALIDATE ->
                                candidate == null
                                        ? AnimationService.Response.of(current)
                                        : AnimationService.Response.of(
                                                view(
                                                        bank,
                                                        current.revision(),
                                                        codec.encode(candidate),
                                                        candidate));
                        case PREVIEW -> {
                            if (candidate == null)
                                throw new IllegalArgumentException("No valid animation document");
                            validator.requireValid(candidate, bank);
                            if (request.elapsedTicks() == null || request.paletteId() == null)
                                throw new IllegalArgumentException(
                                        "elapsedTicks and paletteId are required");
                            var observation =
                                    AnimationTimeline.sample(
                                            bank.published(candidate),
                                            Objects.requireNonNull(request.animatorId()),
                                            Objects.requireNonNull(request.clipName()),
                                            request.elapsedTicks());
                            String revision =
                                    request.document() == null
                                            ? current.revision()
                                            : AnimationRevision.of(codec.encode(candidate));
                            var preview =
                                    new AnimationService.Preview(
                                            bank.assetUuid(),
                                            revision,
                                            observation,
                                            request.elapsedTicks(),
                                            request.paletteId(),
                                            renderer.render(
                                                    bank,
                                                    observation,
                                                    request.paletteId(),
                                                    revision));
                            authority.run();
                            yield new AnimationService.Response(
                                    current, List.of(), preview, null, List.of());
                        }
                        case SAVE -> {
                            Objects.requireNonNull(request.document(), "document");
                            validator.requireValid(request.document(), bank);
                            write(
                                    file,
                                    request.expectedRevision(),
                                    request.document(),
                                    publication);
                            yield AnimationService.Response.of(read(file, bank));
                        }
                        case DELETE -> {
                            requireRevision(request.expectedRevision(), current.revision());
                            if (current.document() == null)
                                throw new IllegalArgumentException(
                                        "Repair the malformed document before deleting a definition");
                            var remaining =
                                    current.document().animators().stream()
                                            .filter(a -> !a.id().equals(request.animatorId()))
                                            .toList();
                            if (remaining.size() == current.document().animators().size())
                                throw new IllegalArgumentException("unknown_animator");
                            var next =
                                    new AnimationDocument(
                                            1,
                                            current.document().bankAssetUuid(),
                                            current.document().bindings(),
                                            remaining);
                            validator.requireValid(next, bank);
                            write(file, request.expectedRevision(), next, publication);
                            yield AnimationService.Response.of(read(file, bank));
                        }
                        case PREPARE_REBIND -> {
                            requireRevision(request.expectedRevision(), current.revision());
                            if (current.document() == null)
                                throw new IllegalArgumentException(
                                        "Repair malformed JSON before rebind");
                            var proposal =
                                    new AnimationRebind()
                                            .prepare(current.document(), current.revision(), bank);
                            yield new AnimationService.Response(
                                    current,
                                    List.of(),
                                    null,
                                    proposal,
                                    validator.validate(proposal.document(), bank));
                        }
                        case APPLY_REBIND -> {
                            requireRevision(request.expectedRevision(), current.revision());
                            if (current.document() == null)
                                throw new IllegalArgumentException(
                                        "Repair malformed JSON before rebind");
                            var proposal =
                                    new AnimationRebind()
                                            .prepare(current.document(), current.revision(), bank);
                            if (!Objects.equals(bank.revision(), request.expectedBankRevision())
                                    || !Objects.equals(
                                            proposal.proposalHash(), request.proposalHash())
                                    || !Objects.equals(proposal.document(), request.document()))
                                throw new IllegalStateException(
                                        "Animation rebind conflict: proposal or bank revision changed");
                            validator.requireValid(proposal.document(), bank);
                            write(
                                    file,
                                    request.expectedRevision(),
                                    proposal.document(),
                                    publication);
                            yield AnimationService.Response.of(read(file, bank));
                        }
                        case LIST -> throw new AssertionError();
                    };
                });
    }

    private Path definitionPath(AnimationService.Request request, GlyphBankLayout bank) {
        try {
            Path assets = request.project().rootPath().resolve("assets").toRealPath();
            Path root = bank.assetRoot().toRealPath();
            if (!root.startsWith(assets) || !bank.assetUuid().equals(request.assetUuid()))
                throw new IllegalArgumentException("Bank lies outside project asset scope");
            Path file = root.resolve(AnimationDocument.FILE_NAME);
            if (Files.isSymbolicLink(file))
                throw new IllegalArgumentException("Animation sidecar must not be a symbolic link");
            return file;
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Cannot resolve registered bank", failure);
        }
    }

    private AnimationService.View read(Path file, GlyphBankLayout bank) {
        try {
            if (!Files.exists(file)) return view(bank, null, "", null);
            String text = Files.readString(file, StandardCharsets.UTF_8);
            String revision = AnimationRevision.of(text);
            try {
                return view(bank, revision, text, codec.decode(text));
            } catch (IllegalArgumentException error) {
                return new AnimationService.View(
                        bank.assetUuid(),
                        revision,
                        text,
                        null,
                        available(bank),
                        bank.revision(),
                        List.of(new AnimationDiagnostic("invalid_json", "", error.getMessage())));
            }
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Cannot read animation definition", failure);
        }
    }

    private AnimationService.View view(
            GlyphBankLayout bank, String revision, String json, AnimationDocument doc) {
        return new AnimationService.View(
                bank.assetUuid(),
                revision,
                json,
                doc,
                available(bank),
                bank.revision(),
                doc == null ? List.of() : validator.validate(doc, bank));
    }

    private static List<AnimationDocument.Binding> available(GlyphBankLayout bank) {
        return bank.glyphs().stream()
                .map(g ->
                        new AnimationDocument.Binding(
                                g.artifactId(), g.authoredIndex(), g.fingerprint()))
                .toList();
    }

    private void write(
            Path file,
            String expected,
            AnimationDocument candidate,
            Consumer<Runnable> publication) {
        byte[] encoded = codec.encode(candidate).getBytes(StandardCharsets.UTF_8);
        publication.accept(() -> {
            checkCancellation();
            var lock = file.getParent().resolve("bank-lock.studio.json");
            if (Files.exists(lock, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    if (Files.isSymbolicLink(lock))
                        throw new IllegalStateException("Bank is locked");
                    var data =
                            new com.fasterxml.jackson.databind.ObjectMapper()
                                    .readTree(lock.toFile());
                    if (data.path("version").asInt() != 1
                            || !data.path("locked").isBoolean()
                            || data.path("locked").asBoolean())
                        throw new IllegalStateException("Bank is locked");
                } catch (java.io.IOException failure) {
                    throw new IllegalStateException("Cannot read bank lock", failure);
                }
            }
            try {
                String actual =
                        Files.exists(file) ? AnimationRevision.of(Files.readAllBytes(file)) : null;
                requireRevision(expected, actual);
                Path temporary = Files.createTempFile(file.getParent(), ".animation-", ".tmp");
                try {
                    Files.write(temporary, encoded);
                    checkCancellation();
                    Files.move(
                            temporary,
                            file,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temporary);
                }
            } catch (java.io.IOException failure) {
                throw new IllegalStateException("Atomic animation save failed", failure);
            }
        });
    }

    private static void requireRevision(String expected, String actual) {
        if (!Objects.equals(expected, actual))
            throw new IllegalStateException("Animation revision conflict");
    }

    private static void checkCancellation() {
        if (Thread.currentThread().isInterrupted())
            throw new java.util.concurrent.CancellationException("Animation operation cancelled");
    }
}
