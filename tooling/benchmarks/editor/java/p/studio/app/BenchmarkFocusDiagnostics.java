package p.studio.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Passive post-stop diagnostics. Never runs while input is permitted; never activates an app. */
final class BenchmarkFocusDiagnostics {
    static CompletableFuture<String> afterStop(BenchmarkFocusGuard guard, String windows) {
        return afterStop(guard, windows, BenchmarkFocusDiagnostics::frontApplication);
    }

    static CompletableFuture<String> afterStop(BenchmarkFocusGuard guard, String windows, Callable<String> reader) {
        if (!guard.stopped()) throw new IllegalStateException("Focus must already be irreversibly stopped");
        long loss = guard.stoppedAt();
        return CompletableFuture.supplyAsync(() -> {
            long before = System.nanoTime();
            String result;
            try { result = reader.call(); }
            catch (Exception failure) { result = "unavailable=" + failure.getClass().getName(); }
            long after = System.nanoTime();
            return "benchmarkPid=" + ProcessHandle.current().pid() + "\nlossNs=" + loss + "\nqueryBeforeNs=" + before + "\nqueryAfterNs=" + after
                    + "\nwindowsAtLoss=\n" + windows + "\nfrontApplicationAfterLoss=\n" + result
                    + "\ninterpretation=post-latch observation before teardown, not proof of cause; no refocus or input\n";
        });
    }

    private static String command(String... args) throws Exception {
        var process = new ProcessBuilder(args).redirectErrorStream(true).start();
        if (!process.waitFor(1, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            return "unavailable=timeout";
        }
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
    }

    private static String frontApplication() throws Exception {
        String tool = "/usr/bin/lsappinfo";
        if (!Files.isExecutable(Path.of(tool))) return "unavailable=platform";
        String asn = command(tool, "front");
        if (!asn.matches("ASN:0x[0-9a-fA-F]+-0x[0-9a-fA-F]+:")) return "unavailable=front_application";
        // Only public application identity; no arguments, environment, windows or document content.
        String application = command(tool, "info", "-only", "name,pid,bundleid,parentasn", asn);
        var match = java.util.regex.Pattern.compile("pid\\s*=\\s*([0-9]+)").matcher(application);
        String identity = "processIdentity=unavailable";
        if (match.find()) {
            long pid = Long.parseLong(match.group(1));
            var process = ProcessHandle.of(pid);
            if (process.isPresent()) {
                var handle = process.get();
                identity = "actorPid=" + pid + "\nactorExecutable=" + handle.info().command().orElse("unavailable");
                var parent = handle.parent();
                if (parent.isPresent()) identity += "\nactorParentPid=" + parent.get().pid()
                        + "\nactorParentExecutable=" + parent.get().info().command().orElse("unavailable");
            }
        }
        return asn + "\n" + application + "\n" + identity;
    }
}
