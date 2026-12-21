package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.session.ResourceEditContext;
import p.studio.api.session.ResourceEditDescription;

final class ResourceEditContextTest {
    @Test
    void capturesRelativeResourcePathsAndRejectsTraversal() {
        var paths = new ArrayList<>(List.of("assets/bank", "assets/new-bank"));
        var context = new ResourceEditContext("Move bank", paths);
        paths.clear();
        assertEquals(List.of("assets/bank", "assets/new-bank"), context.resourcePaths());
        assertThrows(
                IllegalArgumentException.class,
                () -> new ResourceEditContext("Move", List.of("../outside")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ResourceEditContext("Move", List.of("assets/../outside")));
        assertThrows(
                IllegalArgumentException.class, () -> new ResourceEditContext("Move", List.of()));
    }

    @Test
    void descriptionRoundTripsUnambiguousPathsAndRejectsTrailingData() throws Exception {
        var description =
                new ResourceEditDescription(
                        new ResourceEditContext(
                                "Move\nbank", List.of("assets/old\nname", "assets/new")),
                        List.of("src/a\nfile.pbs"));
        var encoded = description.encode();
        assertEquals(description, ResourceEditDescription.decode(encoded));
        var trailing = Arrays.copyOf(encoded, encoded.length + 1);
        assertThrows(IOException.class, () -> ResourceEditDescription.decode(trailing));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ResourceEditDescription(
                                description.context(), List.of("../outside.pbs")));
    }
}
