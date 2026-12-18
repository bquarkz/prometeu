package p.studio.identity;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class TitleIdentityTest {
    private static JsonNode vectors() throws Exception {
        for (Path root = Path.of("").toAbsolutePath(); root != null; root = root.getParent()) {
            Path file = root.resolve("docs/specs/cartridge/fixtures/title-identity-v1.json");
            if (Files.isRegularFile(file)) return new ObjectMapper().readTree(file.toFile());
        }
        throw new IllegalStateException(
                "Shared runtime title identity vectors require the workspace checkout");
    }

    @Test
    void sharedWireVectorsAndExactUtf8Hash() throws Exception {
        var v = vectors();
        assertEquals(TitleIdentity.VERSION, v.get("identityVersion").intValue());
        var generated = TitleIdentity.create(v.get("phrase").textValue());
        assertEquals(v.get("sha256").textValue(), generated.sha256());
        assertEquals(
                v.get("phraseUtf8Hex").textValue(),
                HexFormat.of()
                        .formatHex(v.get("phrase").textValue().getBytes(StandardCharsets.UTF_8)));
        for (int i = 0; i < v.get("uuids").size(); i++) {
            var id = new TitleIdentity(v.get("uuids").get(i).textValue(), generated.sha256());
            assertEquals(
                    v.get("uuidBytesHex").get(i).textValue(),
                    HexFormat.of().formatHex(id.uuidBytes()));
            assertEquals(32, id.digestBytes().length);
        }
        for (var bad : v.get("invalidUuids"))
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            new TitleIdentity(
                                    bad.isTextual() ? bad.textValue() : null, generated.sha256()));
        for (var bad : v.get("invalidDigests"))
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            new TitleIdentity(
                                    generated.appId(), bad.isTextual() ? bad.textValue() : null));
        assertNotEquals(
                new TitleIdentity(v.get("uuids").get(0).textValue(), generated.sha256()),
                new TitleIdentity(v.get("uuids").get(1).textValue(), generated.sha256()));
    }

    @Test
    void creationIsOfflineAndOnlyExactEmptyInputUsesRandomSeed() {
        var first = TitleIdentity.create("");
        var second = TitleIdentity.create("");
        assertNotEquals(first.appId(), second.appId());
        assertNotEquals(first.sha256(), second.sha256());
        assertEquals(TitleIdentity.create(" ").sha256(), TitleIdentity.create(" ").sha256());
        assertNotEquals(TitleIdentity.create("a").sha256(), TitleIdentity.create("a\n").sha256());
        assertNotEquals(
                TitleIdentity.create("é").sha256(), TitleIdentity.create("e\u0301").sha256());
    }
}
