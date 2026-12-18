package p.studio.app.assets;

import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.AssetAuthoringService;
import p.studio.api.assets.ImageLibrary;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.session.ProjectSession;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.assets.DefaultAssetAuthoringService;
import p.studio.core.assets.FileImageLibrary;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.session.DefaultAutomationSession;

class GlyphBankAuthoringFixture {
    @TempDir Path temp;
    SmallAssetProject fixture;
    DefaultAutomationSession automation;
    ExecutorService workers;
    ImageLibrary images;
    ProjectGlyphBanks banks;
    AssetAuthoringService authoring;

    @BeforeEach
    void open() throws Exception {
        fixture = new SmallAssetProject(temp.resolve("game"));
        workers = Executors.newFixedThreadPool(3);
        var operations = new ExecutorOperationExecutor(workers);
        automation = new DefaultAutomationSession(fixture.root, operations);
        var access = new ProjectAccessRegistry();
        access.register(fixture.root, automation::enterManual, () -> true, automation);
        images = new FileImageLibrary(fixture.root, access);

        var workspace = fixture.packer.workspaceService();
        var budget =
                new AssetBudgetInspection(
                        fixture.json, workspace, ignored -> ProjectLocalStudioSetup.defaults());
        var disk = new FileAssetBatchWorkspace(fixture.json, workspace, budget::inspect);
        var catalog =
                new ProjectCatalogService(
                        temp, fixture.json, new ProjectLocalStudioSetupStore(fixture.json));
        authoring = new DefaultAssetAuthoringService(access, catalog, disk, operations);
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.project;
                                            case "automation" -> automation;
                                            case "images" -> Optional.of(images);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        banks = new ProjectGlyphBanks(session, authoring);
    }

    @AfterEach
    void close() {
        if (automation != null) automation.closeAsync().toCompletableFuture().join();
        if (workers != null) workers.shutdownNow();
        if (fixture != null) fixture.close();
    }

    ImageLibrary.Source source() throws Exception {
        var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                image.setRGB(x, y, x < 16 ? 0xff207040 : 0xffa07030);
            }
        }
        var path = temp.resolve("floresta.png");
        ImageIO.write(image, "png", path.toFile());
        var source = images.importPng(path, 16);
        var crops = new ArrayList<ImageLibrary.Crop>();
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                crops.add(new ImageLibrary.Crop(UUID.randomUUID().toString(), x, y));
            }
        }
        return images.saveCrops(source.id(), crops);
    }
}
