package p.studio.app.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import p.studio.api.automation.AutomationOutcome;

/** Test-only protocol access: deliberately does not claim managed capacity qualification. */
public final class UnqualifiedHeadlessTestSession {
    private UnqualifiedHeadlessTestSession() {}

    public static byte[] capture(ObjectMapper json, Path install, Path cartridge, Path project)
            throws Exception {
        return captureRepeated(json, install, cartridge, project)[1];
    }

    public static byte[] captureAfter(
            ObjectMapper json, Path install, Path cartridge, Path project, int frames)
            throws Exception {
        var limits = HeadlessLimits.defaults();
        var command = new ArrayList<String>();
        command.add(install.resolve("prometeu").toString());
        command.addAll(limits.arguments());
        var process = new ProcessBuilder(command).directory(project.toFile()).start();
        var session = new HeadlessProcessSession(process, json, limits, "integration");
        try {
            session.initializeAndBoot(cartridge, project, false, Map.of());
            var result = session.advance(frames, ignored -> {});
            if (result.kind() != AutomationOutcome.Kind.SUCCEEDED || result.capture() == null)
                throw new AssertionError("Headless execution failed: " + result);
            return result.capture().png();
        } finally {
            session.shutdown().toCompletableFuture().get(7, TimeUnit.SECONDS);
        }
    }

    public static byte[][] captureRepeated(
            ObjectMapper json, Path install, Path cartridge, Path project) throws Exception {
        var limits = HeadlessLimits.defaults();
        var command = new ArrayList<String>();
        command.add(install.resolve("prometeu").toString());
        command.addAll(limits.arguments());
        var process = new ProcessBuilder(command).directory(project.toFile()).start();
        var session = new HeadlessProcessSession(process, json, limits, "integration");
        try {
            session.initializeAndBoot(cartridge, project, false, Map.of());
            byte[][] frames = new byte[2][];
            for (int i = 0; i < frames.length; i++) {
                var result = session.advance(i == 0 ? 1 : 4, ignored -> {});
                if (result.kind() != AutomationOutcome.Kind.SUCCEEDED || result.capture() == null)
                    throw new AssertionError("Headless execution failed: " + result);
                frames[i] = result.capture().png();
            }
            return frames;
        } finally {
            session.shutdown().toCompletableFuture().get(7, TimeUnit.SECONDS);
        }
    }
}
