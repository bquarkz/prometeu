package p.studio.app;

import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.OperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;

/** Optional resource sampling. Minimal action/focus/capture records always remain on. */
final class BenchmarkResourceProbe implements AutoCloseable {
    private final Path output;
    private final List<String> rows = new ArrayList<>();
    private final List<Runnable> removals = new ArrayList<>();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "benchmark-resources");
        thread.setDaemon(true);
        return thread;
    });
    private long dropped;
    private final long origin = System.nanoTime();
    private long sampleIndex;

    BenchmarkResourceProbe(Path output) {
        this.output = output;
        for (var collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (collector instanceof NotificationEmitter emitter) {
                NotificationListener listener = (notification, handback) -> {
                    if (!notification.getType().equals(GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION)) return;
                    var info = GarbageCollectionNotificationInfo.from((CompositeData) notification.getUserData());
                    long before = System.nanoTime();
                    long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
                    long after = System.nanoTime();
                    // Uptime resolution contributes a further 1ms; notification arrival is not pause time.
                    add("gc\t" + before + "\t" + after + "\t" + System.currentTimeMillis() + "\t" + uptime
                            + "\t" + info.getGcInfo().getStartTime() + "\t" + info.getGcInfo().getEndTime()
                            + "\t" + info.getGcInfo().getDuration() + "\t" + info.getGcName());
                };
                emitter.addNotificationListener(listener, null, null);
                removals.add(() -> { try { emitter.removeNotificationListener(listener); } catch (Exception ignored) {} });
            }
        }
        clock("start");
        sample(); // Runner thread, before the protected action window.
        executor.scheduleAtFixedRate(this::sample, 100, 100, TimeUnit.MILLISECONDS);
    }

    private synchronized void add(String row) {
        if (rows.size() < 100_000) rows.add(row); else dropped++;
    }

    private void clock(String label) {
        long before = System.nanoTime();
        long epoch = System.currentTimeMillis();
        long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
        long after = System.nanoTime();
        add("clock\t" + before + "\t" + after + "\t" + epoch + "\t" + uptime + "\t" + label);
    }

    private void sample() {
        long start = System.nanoTime();
        long deadline = origin + sampleIndex++ * 100_000_000L;
        long threadCpuBefore = ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
        try {
            var os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
            var memory = ManagementFactory.getMemoryMXBean();
            var heap = memory.getHeapMemoryUsage();
            var nonheap = memory.getNonHeapMemoryUsage();
            clock("sample");
            long cpu = os.getProcessCpuTime();
            double load = os.getCpuLoad();
            long free = os.getFreeMemorySize(), total = os.getTotalMemorySize();
            var processes = new StringBuilder();
            int[] counts = new int[2];
            try (var handles = ProcessHandle.allProcesses()) {
                handles.forEach(handle -> {
                    counts[0]++;
                    var duration = handle.info().totalCpuDuration();
                    if (duration.isPresent()) {
                        if (!processes.isEmpty()) processes.append(',');
                        processes.append(handle.pid()).append(':').append(duration.get().toNanos());
                    } else counts[1]++;
                });
            }
            long end = System.nanoTime();
            long threadCpuAfter = ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
            add("resource\t" + start + "\t" + end + "\t" + deadline + "\t" + cpu + "\t" + load
                    + "\t" + heap.getUsed() + "\t" + heap.getCommitted() + "\t" + nonheap.getUsed()
                    + "\t" + nonheap.getCommitted() + "\t" + free + "\t" + total + "\t"
                    + (threadCpuBefore < 0 || threadCpuAfter < 0 ? -1 : threadCpuAfter - threadCpuBefore));
            add("process_cpu\t" + start + "\t" + end + "\t" + counts[0] + "\t" + counts[1] + "\t" + processes);
        } catch (Throwable failure) {
            add("sample_error\t" + start + "\t" + System.nanoTime() + "\t" + failure.getClass().getName());
        }
    }

    @Override public void close() throws Exception {
        executor.shutdown();
        if (!executor.awaitTermination(2, TimeUnit.SECONDS)) executor.shutdownNow();
        removals.forEach(Runnable::run);
        clock("end");
        synchronized (this) {
            Files.write(output, rows);
            Files.writeString(output.resolveSibling(output.getFileName() + ".coverage.txt"),
                    "periodNs=100000000\ndropped=" + dropped
                    + "\nresource=kind,startNs,endNs,deadlineNs,processCpuNs,hostCpuLoad,heapUsed,heapCommitted,nonheapUsed,nonheapCommitted,freePhysical,totalPhysical,samplerThreadCpuNs"
                    + "\ngc=kind,notificationBeforeNs,notificationAfterNs,epochMs,uptimeMs,gcStartUptimeMs,gcEndUptimeMs,gcDurationMs,collector"
                    + "\nalignmentErrorNs=(after-before)/2+1000000; exclude associations above protocol limit"
                    + "\nclock=kind,beforeNs,afterNs,epochMs,uptimeMs,label\nprocess_cpu=kind,beforeNs,afterNs,processesSeen,missingCpu,pid:cpuNs pairs; cumulative not instantaneous\npressure=unavailable;free physical memory is not memory pressure\n");
        }
    }
}
