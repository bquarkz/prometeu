package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.animation.GlyphBankLayout;
import p.packer.Packer;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.GlyphBanks.Bank;
import p.studio.api.automation.AutomationSession;
import p.studio.api.automation.AutomationSnapshot;
import p.studio.api.automation.ControlState;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectSession;

class ScenePublishedPixelsTest {
    @TempDir Path temporary;

    @Test
    void realPackerLayoutProjectsTheExampleGlyph() throws Exception {
        var source = Path.of("../test-projects/beacon-workshop").toAbsolutePath().normalize();
        var project = temporary.resolve("project");
        try (var paths = Files.walk(source)) {
            for (var path : paths.toList()) {
                var target = project.resolve(source.relativize(path));
                if (Files.isDirectory(path)) Files.createDirectories(target);
                else Files.copy(path, target);
            }
        }
        var uuid = UUID.fromString("baec0001-2026-4000-8000-000000000001");
        try (var packer = Packer.bootstrap(new ObjectMapper(), ignored -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), new ObjectMapper());
            var layout = layouts.resolve(project, uuid);
            for (var member :
                    List.of(
                            "robot_s_idle",
                            "drone_0",
                            "beacon_off",
                            "exit_closed",
                            "equipment_rack")) {
                var projected = ProjectGlyphBanks.layoutPixels(layout, member, 0);
                var original =
                        ImageIO.read(
                                project.resolve("assets/workshop/" + member + ".png").toFile());
                assertEquals(original.getWidth(), projected.width(), member);
                assertEquals(original.getHeight(), projected.height(), member);
                var pixels = projected.argb();
                for (int y = 0; y < projected.height(); y++)
                    for (int x = 0; x < projected.width(); x++) {
                        int expected = original.getRGB(x, y);
                        int actual = pixels[y * projected.width() + x];
                        if ((expected >>> 24) == 0) assertEquals(0, actual >>> 24, member);
                        else assertEquals(expected, actual, member + " pixel " + x + "," + y);
                    }
            }
        }
    }

    @Test
    void resolvesRealPublishedPaletteIdentityAndBankUuid() {
        var root = Path.of("../test-projects/beacon-workshop").toAbsolutePath().normalize();
        var bankRoot = root.resolve("assets/workshop");
        var uuid = UUID.fromString("baec0001-2026-4000-8000-000000000001");
        var bank =
                new Bank(
                        AssetReference.forAssetUuid(uuid.toString()),
                        "workshop",
                        bankRoot,
                        32,
                        1,
                        100,
                        true);
        var snapshot =
                new AutomationSnapshot(
                        root,
                        ControlState.MANUAL,
                        false,
                        false,
                        0,
                        null,
                        null,
                        null,
                        false,
                        List.of(),
                        List.of());
        var automation =
                (AutomationSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {AutomationSession.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("snapshot")) return snapshot;
                                    throw new AssertionError(method.getName());
                                });
        var project = new ProjectReference("test", "1.0.0", "pbs", 1, ProjectTarget.Game, root);
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "automation" -> automation;
                                            case "projectReference" -> project;
                                            default -> throw new AssertionError(method.getName());
                                        });
        byte[] palette = new byte[24 * 4];
        palette[4] = 0x11;
        palette[5] = 0x22;
        palette[6] = 0x33;
        palette[7] = (byte) 0xff;
        var layout =
                new GlyphBankLayout(
                        uuid,
                        "revision",
                        bankRoot,
                        List.of(
                                new GlyphBankLayout.Glyph(
                                        "equipment_rack",
                                        1,
                                        0,
                                        "hash",
                                        null,
                                        1,
                                        1,
                                        new byte[] {1})),
                        palette);
        var service =
                new ProjectGlyphBanks(
                        session,
                        null,
                        (path, requested) -> {
                            assertEquals(root, path);
                            assertEquals(uuid, requested);
                            return layout;
                        });
        assertArrayEquals(
                new int[] {0xff112233},
                service.publishedPixels(bank, "equipment_rack", "original:workshop").argb());
    }

    @Test
    void usesPackedIndicesAndSelectedPublishedPaletteIncludingAlpha() {
        byte[] palette = new byte[2 * 24 * 4];
        int base = 24 * 4;
        palette[base + 4] = 0x11;
        palette[base + 5] = 0x22;
        palette[base + 6] = 0x33;
        palette[base + 7] = (byte) 0x80;
        palette[base + 8] = (byte) 0xff;
        palette[base + 11] = (byte) 0xff;
        var glyph =
                new GlyphBankLayout.Glyph(
                        "tile", 5, 0, "hash", null, 2, 2, new byte[] {1, 2, 0, 1});
        var layout =
                new GlyphBankLayout(UUID.randomUUID(), "revision", null, List.of(glyph), palette);
        var tile = ProjectGlyphBanks.layoutPixels(layout, "tile", 1);
        assertArrayEquals(new int[] {0x80112233, 0xffff0000, 0, 0x80112233}, tile.argb());
        assertThrows(
                IllegalArgumentException.class,
                () -> ProjectGlyphBanks.layoutPixels(layout, "tile", 2));
    }
}
