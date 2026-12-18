package p.studio.ui.javafx.assets;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.layout.BorderPane;
import p.assets.AssetNamespace;
import p.studio.api.assets.SoundBanks;
import p.studio.api.assets.WavLibrary;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class WavAssetWorkarea implements AssetWorkarea {
    private final AssetsTab browser;
    private final WavLibrary library;
    private final SoundBanks banks;
    private final WavDetailsPane details;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final BorderPane pane = new BorderPane();
    private final AssetToolbar<SoundBanks.Bank> tools;
    private final WavPlayer player;
    private final AssetUsesPane<SoundBanks.Bank> uses;
    private Item current;
    private long choicesVersion;

    WavAssetWorkarea(
            AssetsTab browser,
            WavLibrary library,
            SoundBanks banks,
            AppearanceContext context,
            Executor worker,
            Consumer<Throwable> report) {
        this.browser = browser;
        this.library = library;
        this.banks = banks;
        details = new WavDetailsPane(context);
        this.worker = worker;
        this.report = report;
        tools =
                new AssetToolbar<>(
                        context,
                        SoundBanks.Bank::address,
                        bank -> {
                            if (current == null || browser.writing()) return;
                            String id = current.id();
                            mutate(() -> banks.append(bank.id(), id));
                        });
        player = new WavPlayer(context, worker, report);
        pane.setId("assets-wav-preview");
        pane.setMinWidth(0);
        pane.setTop(tools);
        uses =
                new AssetUsesPane<>(
                        browser, context, SoundBanks.Bank::address, browser::openSoundBank);
        var audio = new BorderPane(player);
        audio.setMinWidth(0);
        audio.setBottom(details);
        BorderPane.setMargin(details, new Insets(8, 0, 0, 0));
        var content = new BorderPane(audio);
        content.setMinWidth(0);
        BorderPane.setMargin(audio, new Insets(0, 12, 0, 0));
        content.setRight(uses);
        pane.setCenter(content);
        pane.setPadding(new Insets(0, 0, 0, 8));
        tools.create.setDisable(banks == null);
        tools.create.setOnAction(e -> {
            var entry = current;
            tools.bankName(AssetNamespace.SOUND_BANK)
                    .ifPresent(address -> mutate(() -> banks.create(address, entry.id())));
        });
        tools.refresh.setOnAction(e -> {
            var entry = current;
            stop();
            browser.run(
                    () -> library.reimportPreview(entry.id()),
                    refreshed -> {
                        if (entry == current) show(entry, refreshed);
                    });
        });
        context.onClose(this::clear);
    }

    private void mutate(Runnable operation) {
        browser.appendToBank(
                operation,
                () -> {
                    browser.invalidateBanks();
                    refreshBanks();
                });
    }

    void refreshBanks() {
        long version = ++choicesVersion;
        tools.clearDestinations();
        if (current == null || banks == null) return;
        String id = current.id();
        CompletableFuture.supplyAsync(() -> banks.choices(id), worker)
                .whenComplete((choices, failure) ->
                        Platform.runLater(() -> {
                            if (version != choicesVersion) return;
                            if (failure != null) {
                                report.accept(failure);
                                return;
                            }
                            uses.banks.getItems().setAll(choices.uses());
                            tools.showDestinations(choices.destinations());
                        }));
    }

    @Override
    public Catalog openCatalog() {
        return new Catalog(
                library.ids(), ids -> library.entries(ids).stream().map(this::item).toList());
    }

    private Item item(WavLibrary.Entry source) {
        return new Item(this, source.id(), source.path());
    }

    void importFile(Path file) {
        browser.run(
                () -> library.importWav(file),
                entry -> {
                    var selected = item(entry);
                    browser.showConfirmed(selected, () -> prepare(selected));
                });
    }

    @Override
    public BorderPane view() {
        return pane;
    }

    @Override
    public Runnable prepare(Item item) {
        var entry =
                item.path() == null ? item(library.entries(List.of(item.id())).getFirst()) : item;
        var loaded = library.preview(entry.id());
        return () -> {
            show(entry, loaded);
            refreshBanks();
        };
    }

    private void show(Item entry, WavLibrary.Preview loaded) {
        current = entry;
        details.show(loaded);
        player.load(loaded.waveform(), () -> library.openAudition(entry.id()));
        browser.setFooterInformation(entry.path());
    }

    @Override
    public void clear() {
        choicesVersion++;
        tools.clearDestinations();
        uses.banks.getItems().clear();
        current = null;
        details.show(null);
        player.clear();
    }

    void stop() {
        player.stop();
    }
}
