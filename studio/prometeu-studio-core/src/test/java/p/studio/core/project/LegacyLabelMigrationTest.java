package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.EditorScene;
import p.studio.api.project.LegacyLabelMigration;

class LegacyLabelMigrationTest {
    @TempDir Path project;

    @Test
    void proposesOnlyUnambiguousLocalOwnersAndShowsConflicts() throws Exception {
        var i18n = Files.createDirectory(project.resolve("i18n"));
        Files.writeString(
                i18n.resolve("pt.properties"), "local=Legado\nshared=Comum\norphan=Órfão\n");
        var local =
                new EditorScene.IntegerField(
                        Map.of("pt", "Atual"), "local", "Original", 0, null, 0, false);
        var shared =
                new EditorScene.IntegerField(Map.of(), "shared", "Original", 0, null, 0, false);
        var schemas =
                Map.of(
                        "First",
                                new ArenaBehaviourProvider.Schema(
                                        "First",
                                        Map.of("a", local, "b", shared),
                                        Map.of(),
                                        "",
                                        "@app:one"),
                        "External",
                                new ArenaBehaviourProvider.Schema(
                                        "External", Map.of("b", shared), Map.of(), "", "@lib:two"));
        var rows = LegacyLabelMigration.preview(project, "app", schemas);
        var localRow = rows.stream().filter(r -> r.key().equals("local")).findFirst().orElseThrow();
        assertEquals("@app:one", localRow.suggestedModule());
        assertTrue(localRow.uses().getFirst().conflict());
        assertEquals("Atual", localRow.uses().getFirst().before());
        assertEquals("Atual", localRow.uses().getFirst().after());
        assertNull(
                rows.stream()
                        .filter(r -> r.key().equals("shared"))
                        .findFirst()
                        .orElseThrow()
                        .suggestedModule());
        assertTrue(
                rows.stream()
                        .filter(r -> r.key().equals("orphan"))
                        .findFirst()
                        .orElseThrow()
                        .uses()
                        .isEmpty());
        assertEquals(
                "local=Legado\nshared=Comum\norphan=Órfão\n",
                Files.readString(i18n.resolve("pt.properties")));
    }

    @Test
    void stagingKeepsLegacyUntilReviewedAndRejectsChangedInputs() throws Exception {
        var i18n = Files.createDirectory(project.resolve("i18n"));
        var legacy = i18n.resolve("pt.properties");
        Files.writeString(legacy, "# heading\nlocal=Legado\n# keep\nother=Outro\n");
        var target =
                Files.createDirectories(project.resolve("src/lights/i18n"))
                        .resolve("pt.properties");
        Files.writeString(target, "# producer comment\nexisting=Valor\n");
        var choice = new LegacyLabelMigration.Choice("local", "pt", "@app:lights", false, "Legado");
        LegacyLabelMigration.stage(project, "app", List.of(choice));
        assertTrue(Files.readString(target).contains("local=Legado"));
        assertTrue(Files.readString(target).contains("# producer comment\nexisting=Valor\n"));
        assertEquals("# heading\nlocal=Legado\n# keep\nother=Outro\n", Files.readString(legacy));
        Files.writeString(target, "local=Mudou\n");
        assertThrows(
                IllegalStateException.class,
                () -> LegacyLabelMigration.finish(project, "app", List.of(choice)));
        assertTrue(Files.readString(legacy).contains("local=Legado"));
        Files.writeString(target, "local=Legado\n");
        LegacyLabelMigration.finish(project, "app", List.of(choice));
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(legacy)) {
            properties.load(reader);
        }
        assertNull(properties.getProperty("local"));
        assertEquals("Outro", properties.getProperty("other"));
        assertTrue(Files.readString(legacy).contains("# heading\n# keep\nother=Outro\n"));
    }

    @Test
    void rootSourceOwnershipPreventsLegacyLeakageWithoutDeletingSharedFile() throws Exception {
        var directory = Files.createDirectory(project.resolve("i18n"));
        var file = directory.resolve("pt.properties");
        Files.writeString(file, "same=Raiz\n");
        var choice = new LegacyLabelMigration.Choice("same", "pt", "@app:", false, "Raiz", ".");
        LegacyLabelMigration.stage(project, "app", List.of(choice));
        assertTrue(
                LegacyLabelMigration.preview(project, "app", Map.of()).stream()
                        .anyMatch(row -> row.key().equals("same")));
        LegacyLabelMigration.finish(project, "app", List.of(choice));
        assertTrue(LegacyLabelMigration.preview(project, "app", Map.of()).isEmpty());
        assertEquals("same=Raiz\n", Files.readString(file));
        var field = new EditorScene.IntegerField(Map.of(), "same", "Original", 0, null, 0, false);
        var unrelated =
                Map.of(
                        "Other",
                        new ArenaBehaviourProvider.Schema(
                                "Other", Map.of("value", field), Map.of(), "", "@lib:module"));
        assertEquals(
                "Original",
                ProjectFieldLabels.resolve(project, unrelated)
                        .get("Other")
                        .fields()
                        .get("value")
                        .label(Locale.forLanguageTag("pt"), "value"));
    }
}
