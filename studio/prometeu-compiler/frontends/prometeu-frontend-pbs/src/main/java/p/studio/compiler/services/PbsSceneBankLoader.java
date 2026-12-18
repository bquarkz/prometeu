package p.studio.compiler.services;

import java.util.Arrays;
import java.util.HashSet;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.stdlib.StdlibModuleSource;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** Resolves the Scene's published bank IDs to typed PBS addressables for the host. */
final class PbsSceneBankLoader {
    static final ReadOnlyList<String> PATH = ReadOnlyList.from("scene", "bank_loader");

    static StdlibModuleSource generate(FESurfaceContext surface) {
        var banks = new HashSet<Integer>();
        for (var asset : surface.assets()) {
            if ("SceneBankDef".equals(asset.romModel()))
                banks.add((Integer) asset.romValues().get("assetId"));
        }
        var code =
                new StringBuilder(
                        """
                        import { bankPool, BankLoader } from @core:scene;
                        import { Assets } from @sdk:asset;
                        declare struct PlayBankLoader();
                        implements BankLoader for PlayBankLoader using loader {
                            fn start(assetId: int, slot: int) -> (status: int, loading_handle: int) {
                        """);
        for (var asset : surface.assets()) {
            if (banks.contains(asset.assetId()))
                code.append(
                        "if assetId == %d { let acquired = Assets.acquire(%s, slot); return (status: acquired.status, loading_handle: acquired.lease); }\n"
                                .formatted(asset.assetId(), reference(asset)));
        }
        code.append(
                """
                    return (status: -1, loading_handle: 0);
                    }
                    fn poll(lease: int) -> (status: int, state: int, position: int, progress: int) {
                        return Assets.lease_status(lease);
                    }
                    fn commit(lease: int) -> int { return Assets.lease_commit(lease); }
                    fn release(lease: int) -> int { return Assets.release(lease); }
                }
                fn install_scene_bank_loader() {
                    let loader: BankLoader = new PlayBankLoader();
                    bankPool.install(loader);
                }
                """);
        return new StdlibModuleSource(
                "core",
                PATH,
                ReadOnlyList.from(new StdlibModuleSource.SourceFile("main.pbs", code.toString())),
                "pub fn install_scene_bank_loader();");
    }

    private static String reference(Addressable asset) {
        var address = asset.address();
        var issues = DiagnosticSink.empty();
        var tokens = PbsLexer.lex("@@" + address, FileId.none(), issues);
        if (issues.hasErrors()
                || tokens.size() != 2
                || !tokens.getFirst().lexeme().equals("@@" + address))
            throw new IllegalArgumentException(
                    "Invalid PBS Scene Play asset reference: " + address);
        return Arrays.stream(address.split("\\.")).allMatch(PbsLexer::isIdentifierLexeme)
                ? address
                : "@@" + address;
    }
}
