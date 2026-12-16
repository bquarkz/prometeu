package p.studio.app.runtime.studio;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import p.studio.app.runtime.HeadlessWire;
import p.studio.api.execution.*;
import java.math.BigInteger;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.core.runtime.*;
import java.io.*;
import java.net.Socket;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import static p.studio.app.runtime.studio.StudioWire.*;
import p.studio.app.runtime.studio.StudioWire.Reader;
import p.studio.app.runtime.studio.StudioWire.Writer;

final class StudioRuntimeConnection implements RuntimeConnection {
    private final Process process;
    private final Socket control,video;
    private final Reader controlReader,videoReader;
    private final Writer writer;
    private final byte[] session;
    private final String programSha256;
    private final boolean debugWireAvailable;
    private final boolean debugWriteAvailable;
    private final Map<String, String> runtimeLogContext;
    private final Consumer<RuntimeDiagnostic> diagnostics;
    private final CompletableFuture<Void> terminalControl=new CompletableFuture<>();
    private final CompletableFuture<Void> terminalLogPublication = new CompletableFuture<>();
    private final AtomicLong terminalObservationDeadline = new AtomicLong();
    private volatile CompletableFuture<Void> terminalDiagnostics = CompletableFuture.completedFuture(null);
    private final int width,height;
    private final LatestFramePool frames;
    private final Consumer<RuntimeLogEntry> logs;
    private final ExecutorService executor;
    private final CompletableFuture<Integer> completion=new CompletableFuture<>();
    private final CompletableFuture<Void> stopped=new CompletableFuture<>();
    private final CompletableFuture<Integer> stopOutcome = new CompletableFuture<>();
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor(r->{
        Thread t=new Thread(r,"studio-play-heartbeat");t.setDaemon(true);return t;
    });
    private final ArrayBlockingQueue<Packet> outgoing=new ArrayBlockingQueue<>(256);
    private final ConcurrentMap<Long,Pending> pending=new ConcurrentHashMap<>();
    private final ConcurrentMap<Long,PendingDebug> pendingDebug=new ConcurrentHashMap<>();
    private final AtomicBoolean closing=new AtomicBoolean(),failed=new AtomicBoolean();
    private final AtomicBoolean pauseAcknowledgementPending = new AtomicBoolean();
    private final AtomicLong epoch=new AtomicLong(1);
    private final AtomicInteger state=new AtomicInteger();
    private volatile Consumer<RuntimeConnection.DebugStop> debugStop = ignored -> { };
    private volatile boolean debugStepping;
    private volatile long lastControl=System.nanoTime();
    private volatile Throwable failure;
    private volatile boolean expectedEnd;
    private volatile long stopRequest;
    private CompletableFuture<Void> stopResult;
    private static final long LOG_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    private static final long LOG_DRAIN_NANOS = TimeUnit.MILLISECONDS.toNanos(500);
    private static final com.fasterxml.jackson.databind.ObjectReader LOG_JSON = new ObjectMapper().reader()
            .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Object logMonitor = new Object();
    private final Object workerAdmission = new Object();
    private final AtomicLong requestSequence = new AtomicLong();
    private final AtomicReference<Packet> logOutgoing = new AtomicReference<>();
    private long logReadRequest, drainDeadline, nextLogRead;
    private BigInteger logEpoch, logCursor, finalWatermark;
    private boolean logGap, logFinished, logResponseQueued, logAdmitting;
    private boolean postSealRead, sealedHealthRead;
    private LogHealth logHealth = LogHealth.EMPTY;
    private record Packet(int kind,long request,byte[] payload) { }
    private record Pending(int kind,long deadline,CompletableFuture<Void> result) { }
    private record PendingDebug(long epoch,long deadline,boolean step,CompletableFuture<byte[]> result) { }

    StudioRuntimeConnection(Process process,Socket control,Socket video,Reader controlReader,Reader videoReader,
            byte[] session,int width,int height,String programSha256,String runtimeVersion,Consumer<RuntimeDiagnostic> diagnostics,Consumer<RuntimeLogEntry> logs,ExecutorService executor)throws IOException {
        this.process=process;this.control=control;this.video=video;this.controlReader=controlReader;this.videoReader=videoReader;
        this.session=session.clone();this.width=width;this.height=height;this.logs=logs;this.executor=executor;
        this.programSha256=programSha256;this.diagnostics=diagnostics;
        this.debugWireAvailable=runtimeVersion.endsWith("+studio-debug-wire-v1");
        this.debugWriteAvailable=runtimeVersion.contains("+studio-debug-write-v1") && debugWireAvailable;
        runtimeLogContext = Map.of("runtimeVersion", runtimeVersion);
        writer=new Writer(control.getOutputStream());frames=new LatestFramePool(width,height);
        executor.execute(this::writeLoop);
        executor.execute(this::controlLoop);
        executor.execute(this::videoLoop);
        timer.scheduleAtFixedRate(this::heartbeat, 1, 1, TimeUnit.SECONDS);
        nextLogRead = System.nanoTime();
        timer.scheduleAtFixedRate(this::pollLogs, 0, 10, TimeUnit.MILLISECONDS);
        Thread.ofVirtual().name("studio-play-exit-observer").start(this::observeExit);
    }

    private void observeExit() {
        int code = waitForProcessExit();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        // Terminal control and pipe EOF arrive on independent channels.
        if (!failed.get()) {
            try {
                if (code == 0 && stopRequest != 0) {
                    awaitUntil(stopped, deadline);
                } else {
                    awaitUntil(terminalControl, deadline);
                    if (expectedEnd) awaitUntil(stopped, deadline);
                }
            } catch (ExecutionException | TimeoutException missing) {
                fail(new IOException("Runtime exited without terminal confirmation", missing));
            }
        }
        try {
            awaitUntil(CompletableFuture.allOf(terminalDiagnostics, terminalLogPublication), deadline);
        } catch (ExecutionException | TimeoutException ignored) {
            // Terminal publication remains owned by the worker that accepted it.
        }

        synchronized (workerAdmission) {
            closing.set(true);
            state.set(4);
            timer.shutdownNow();
            closeSockets();
            frames.close();
            var abandoned = List.copyOf(pending.values());
            pending.clear();
            var abandonedDebug = List.copyOf(pendingDebug.values());
            pendingDebug.clear();
            executor.execute(() -> {
                var exited = new IOException("Runtime exited");
                for (Pending command : abandoned) command.result().completeExceptionally(exited);
                for (PendingDebug command : abandonedDebug) command.result().completeExceptionally(exited);
                logs.accept(RuntimeLogEntry.named(code == 0 ? ExecutionLogSeverity.INFO : ExecutionLogSeverity.ERROR,
                        code == 0 ? "runtime.stopped" : "runtime.exited",
                        code == 0 ? "Runtime stopped." : "Runtime exit code {code}",
                        Map.of("code", new LogValue("int32", code))));
            });
            executor.shutdown();
        }
        if (!awaitWorkers(deadline)) {
            var unconfirmed = new IOException("Runtime worker cleanup is not confirmed", failure);
            if (failure == null) failure = unconfirmed;
            stopOutcome.completeExceptionally(unconfirmed);
            logs.accept(RuntimeLogEntry.named(ExecutionLogSeverity.ERROR, "runtime.cleanup_unconfirmed",
                    unconfirmed.getMessage(), Map.of()));
            while (!awaitWorkers(Long.MAX_VALUE)) {
                // Keep the execution lease until the owned worker threads return.
            }
        }
        Throwable why = failure;
        if (why == null) {
            completion.complete(code);
            stopOutcome.complete(code);
        } else {
            completion.completeExceptionally(why);
            stopOutcome.completeExceptionally(why);
        }
        stopped.completeExceptionally(why == null ? new IOException("Runtime exited before STOPPED") : why);
    }

    private int waitForProcessExit() {
        while (true) {
            try { return process.waitFor(); }
            catch (InterruptedException interrupted) { /* Continue observing the owned child. */ }
        }
    }

    private boolean awaitWorkers(long deadline) {
        while (true) {
            try {
                long remaining = deadline == Long.MAX_VALUE ? Long.MAX_VALUE : remainingNanos(deadline);
                return executor.awaitTermination(remaining, TimeUnit.NANOSECONDS)
                        && timer.awaitTermination(deadline == Long.MAX_VALUE ? Long.MAX_VALUE : remainingNanos(deadline),
                                TimeUnit.NANOSECONDS);
            } catch (InterruptedException interrupted) { /* Continue observing worker termination. */ }
        }
    }

    private void awaitUntil(CompletableFuture<Void> result, long deadline) throws ExecutionException, TimeoutException {
        while (true) {
            try { result.get(remainingNanos(deadline), TimeUnit.NANOSECONDS); return; }
            catch (InterruptedException interrupted) { /* The same deadline still applies. */ }
        }
    }
    @Override public CompletableFuture<Integer> completion(){return completion;}
    @Override public String verifiedProgramSha256(){return programSha256;}
    @Override public boolean supportsDebugWire(){return debugWireAvailable;}
    @Override public boolean supportsDebugWrite(){return debugWriteAvailable;}
    @Override public void onDebugStop(Consumer<RuntimeConnection.DebugStop> listener){debugStop=Objects.requireNonNull(listener);}
    @Override public CompletableFuture<byte[]> debugMappings(long start,int count){return debugRequest(e->StudioDebugWire.mappings(e,start,count));}
    @Override public CompletableFuture<byte[]> debugBreakpoints(long start,int count){return debugRequest(e->StudioDebugWire.breakpoints(e,start,count));}
    @Override public CompletableFuture<byte[]> debugBreakpoint(long pc,boolean enabled){return debugRequest(e->StudioDebugWire.breakpoint(e,pc,enabled));}
    @Override public CompletableFuture<byte[]> debugFrames(long start,int count){return debugRequest(e->StudioDebugWire.frames(e,start,count));}
    @Override public CompletableFuture<byte[]> debugGlobals(long start,int count){return debugRequest(e->StudioDebugWire.globals(e,start,count));}
    @Override public CompletableFuture<byte[]> debugLocals(long frame,long start,int count){return debugRequest(e->StudioDebugWire.locals(e,frame,start,count));}
    @Override public CompletableFuture<byte[]> debugWrite(boolean local,long frame,long slot,String type,String value){
        if(!debugWriteAvailable)return CompletableFuture.failedFuture(new UnsupportedOperationException("Runtime debug write unavailable"));
        return debugRequest(e->StudioDebugWire.write(e,local,frame,slot,type,value));
    }
    @Override public CompletableFuture<byte[]> debugStepFrame(){return debugRequest(StudioDebugWire::stepFrame,true);}
    @Override public CompletableFuture<byte[]> debugStepSource(DebugInspection.Step step){return debugRequest(e->StudioDebugWire.stepSource(e,step),true);}

    private CompletableFuture<byte[]> debugRequest(java.util.function.LongFunction<byte[]> encode) {
        return debugRequest(encode,false);
    }
    private CompletableFuture<byte[]> debugRequest(java.util.function.LongFunction<byte[]> encode,boolean step) {
        synchronized(workerAdmission){
            if(closing.get()||failed.get())return CompletableFuture.failedFuture(new IOException("Runtime connection closed"));
            if(!debugWireAvailable)return CompletableFuture.failedFuture(new UnsupportedOperationException("Runtime debug protocol unavailable"));
            if(step&&state.get()!=2)return CompletableFuture.failedFuture(new IllegalStateException("Runtime is not paused"));
            long expected=epoch.get();byte[] payload=encode.apply(expected);
            long id=requestSequence.incrementAndGet();var future=new CompletableFuture<byte[]>();
            pendingDebug.put(id,new PendingDebug(expected,System.nanoTime()+TimeUnit.SECONDS.toNanos(5),step,future));
            enqueue(new Packet(DEBUG_REQUEST,id,payload));return future;
        }
    }
    @Override public CompletableFuture<Void> startExecution(){return command(START);}
    @Override public CompletableFuture<Void> pause(){return command(PAUSE);}
    @Override public CompletableFuture<Void> resume(){return command(RESUME);}
    @Override public synchronized CompletableFuture<Void> stopAsync(){
        if(completion.isDone())return completion.thenApply(code->{if(code!=0)throw new CompletionException(new IOException("Runtime exit "+code));return null;});
        if(stopResult!=null)return stopResult;
        CompletableFuture<Void> accepted=command(STOP);
        stopResult=accepted.thenCompose(v->stopped).thenCompose(v->stopOutcome).thenApply(code->{
            if(code!=0)throw new CompletionException(new IOException("Runtime exit "+code));return (Void)null;
        }).orTimeout(5,TimeUnit.SECONDS);
        CompletableFuture<Void> result=stopResult;
        stopOutcome.whenComplete((code, error) -> {
            if (error != null) result.completeExceptionally(error);
        });
        result.whenComplete((v,e)->{
            Throwable why=root(e);
            if(why instanceof RuntimeStopRefusedException){synchronized(this){if(stopResult==result)stopResult=null;}}
            else if(e!=null)fail(why);
        });
        return result;
    }
    @Override public void close(){try{stopAsync().join();}catch(CompletionException e){
        if(root(e) instanceof RuntimeException runtime)throw runtime;throw e;}}
    @Override public ExecutionFrame acquireLatestFrame(){return frames.acquire();}
    @Override public GameplayTimingSummary gameplayTimingSummary(){return frames.timingSummary(System.nanoTime());}
    @Override public void input(ExecutionInput input){
        if(state.get()!=1||debugStepping||closing.get()||failed.get())return;
        if((input.buttons()&4096)!=0&&(input.touchX()<0||input.touchY()<0||input.touchX()>=width||input.touchY()>=height))
            throw new IllegalArgumentException("Touch outside game image");
        enqueue(new Packet(INPUT,0,little(20).putLong(epoch.get()).putShort((short)input.buttons()).putShort((short)0)
                .putInt(input.touchX()).putInt(input.touchY()).array()));
    }
    private CompletableFuture<Void> command(int kind) {
        synchronized (workerAdmission) {
            if (closing.get() || failed.get()) return CompletableFuture.failedFuture(new IOException("Runtime connection closed"));
            long id = requestSequence.incrementAndGet();
            if (kind == STOP) stopRequest = id;
            var future = new CompletableFuture<Void>();
            pending.put(id, new Pending(kind, System.nanoTime() + TimeUnit.SECONDS.toNanos(5), future));
            enqueue(new Packet(kind, id, new byte[0]));
            return future;
        }
    }
    private void enqueue(Packet packet){if(!outgoing.offer(packet))fail(new IOException("Runtime control queue saturated"));}
    private void writeLoop(){
        try{while(!closing.get()&&!failed.get()){
            Packet p=outgoing.poll(10,TimeUnit.MILLISECONDS);
            if(p==null) p=logOutgoing.getAndSet(null);
            if(p!=null)writer.send(p.kind(),p.request(),p.payload());
        }}catch(InterruptedException e){Thread.currentThread().interrupt();if(!closing.get())fail(e);}
        catch(IOException e){if(!closing.get()&&!expectedEnd)fail(e);}
    }
    private void controlLoop(){
        try{while(!closing.get()){
            Message m=controlReader.receive();lastControl=System.nanoTime();
            switch(m.header().kind()){
                case RESULT->result(m);
                case DEBUG_RESPONSE->debugResponse(m);
                case DEBUG_STOPPED, DEBUG_FRAME_STOPPED, DEBUG_STEP_FAILED, DEBUG_SOURCE_STOPPED->{
                    int kind=m.header().kind();boolean failedStep=kind==DEBUG_STEP_FAILED;
                    if(m.header().request()!=0||m.payload().length!=(failedStep?8:16)||state.get()!=1
                            ||(kind!=DEBUG_STOPPED&&!debugStepping))
                        throw new IOException("Invalid debugger stop notification");
                    var b=ByteBuffer.wrap(m.payload()).order(ByteOrder.LITTLE_ENDIAN);
                    long next=b.getLong(), pc=failedStep?-1:b.getLong();
                    if(next==0||Long.compareUnsigned(next,epoch.get())<=0||(!failedStep&&pc<0))
                        throw new IOException("Invalid debugger stop identity");
                    epoch.set(next);state.set(2);debugStepping=false;
                    var reason=failedStep?RuntimeConnection.DebugStopReason.STEP_FAILED
                            :kind==DEBUG_FRAME_STOPPED?RuntimeConnection.DebugStopReason.FRAME_COMPLETE
                            :kind==DEBUG_SOURCE_STOPPED?RuntimeConnection.DebugStopReason.SOURCE_COMPLETE:RuntimeConnection.DebugStopReason.BREAKPOINT;
                    debugStop.accept(new RuntimeConnection.DebugStop(next,pc,reason));
                }
                case PONG->{
                    if(m.payload().length!=20||m.header().request()!=0)throw new IOException("Invalid PONG");
                    var p=ByteBuffer.wrap(m.payload()).order(ByteOrder.LITTLE_ENDIAN);
                    long e=p.getLong();p.getLong();int s=p.getInt();
                    if(e==0||s<0||s>2)throw new IOException("Invalid PONG state");
                }
                case ERROR->{
                    if(m.header().request()!=0)throw new IOException("Unsolicited error has request correlation");
                    var diagnostic=StudioFaults.decodeHost(m.payload(),session,programSha256);
                    fail(new IOException(diagnostic.message()), diagnostic.kind(), diagnostic);
                    terminalControl.complete(null);return;
                }
                case FAULT->{
                    if(m.header().request()!=0)throw new IOException("Unsolicited fault has request correlation");
                    var diagnostic=StudioFaults.decode(m.payload(),session,programSha256);
                    if (diagnostic.facts().get("finalLogSequence") instanceof String watermark) {
                        terminalDiagnostics = CompletableFuture.runAsync(() -> publishTerminalDiagnostic(diagnostic), executor);
                        failure = new IOException(diagnostic.message());
                        state.set(4);
                        sealLogs(watermark.isEmpty() ? null : new BigInteger(watermark));
                    } else {
                        fail(new IOException(diagnostic.message()), diagnostic.kind(), diagnostic);
                        terminalControl.complete(null);return;
                    }
                }
                case STOPPED->{
                    if(m.payload().length!=9||m.header().request()!=stopRequest||stopRequest==0)
                        throw new IOException("Unexpected STOPPED");
                    sealLogs(decodeCursor(ByteBuffer.wrap(m.payload()).order(ByteOrder.LITTLE_ENDIAN)));
                }
                case LOG_PAGE->{
                    synchronized (logMonitor) {
                        if (logFinished) continue;
                        if (logReadRequest == 0 || logReadRequest != m.header().request() || logResponseQueued)
                            throw new IOException("Uncorrelated LOG_PAGE");
                        logResponseQueued = true;
                    }
                    executor.execute(() -> receiveLogPage(m));
                }
                default->throw new IOException("Unexpected runtime control message");
            }
        }} catch (IOException | RuntimeException e) {
            if (!closing.get() && !(expectedEnd && e instanceof EOFException)) fail(e);
            terminalControl.complete(null);
        }
    }

    private void sealLogs(BigInteger watermark) throws IOException {
        synchronized (logMonitor) {
            if (drainDeadline != 0) throw new IOException("Duplicate execution seal");
            if (logCursor != null && (watermark == null || watermark.compareTo(logCursor) < 0))
                throw new IOException("Final watermark precedes admitted log cursor");
            finalWatermark = watermark;
            long sealedAt = System.nanoTime();
            drainDeadline = sealedAt + LOG_DRAIN_NANOS;
            startTerminalDeadline(sealedAt);
        }
        expectedEnd = true;
        terminalControl.complete(null);
        executor.execute(this::pollLogs);
    }

    private static BigInteger decodeCursor(ByteBuffer bytes) throws IOException {
        int present = bytes.get();
        long value = bytes.getLong();
        if (present == 1) return new BigInteger(Long.toUnsignedString(value));
        if (present == 0 && value == 0) return null;
        throw new IOException("Invalid final log cursor");
    }

    private static ByteBuffer encodeCursor(int size, BigInteger cursor) {
        return little(size).put((byte) (cursor == null ? 0 : 1)).putLong(cursor == null ? 0 : cursor.longValue());
    }

    private void pollLogs() {
        LogHealth finalHealth = null;
        synchronized (logMonitor) {
            if (logFinished || logAdmitting) return;
            boolean disconnected = failed.get();
            if (closing.get() && drainDeadline == 0 && !disconnected) return;
            long now = System.nanoTime();
            boolean drained = sealedHealthRead && Objects.equals(logCursor, finalWatermark);
            if (disconnected || drainDeadline != 0 && (drained || now >= drainDeadline)) {
                var tail = disconnected || !drained ? LogHealth.Tail.UNKNOWN_TAIL
                        : logGap ? LogHealth.Tail.KNOWN_LOSS : LogHealth.Tail.COMPLETE;
                finalHealth = finishLogHealth(tail);
                if (!disconnected) {
                    byte outcome = (byte) switch (tail) {
                        case COMPLETE -> 0;
                        case KNOWN_LOSS -> 1;
                        default -> 2;
                    };
                    logOutgoing.set(new Packet(LOG_DRAINED, requestSequence.incrementAndGet(),
                            encodeCursor(10, logCursor).put(outcome).array()));
                }
            } else if (!closing.get() && logReadRequest == 0 && logOutgoing.get() == null && now >= nextLogRead) {
                nextLogRead += LOG_POLL_NANOS;
                if (nextLogRead <= now) nextLogRead = now + LOG_POLL_NANOS;
                logReadRequest = requestSequence.incrementAndGet();
                postSealRead = drainDeadline != 0;
                logOutgoing.set(new Packet(LOG_READ, logReadRequest, encodeCursor(9, logCursor).array()));
            }
        }
        if (finalHealth != null) {
            var health = finalHealth;
            Runnable publish = () -> {
                try {
                    logs.accept(RuntimeLogEntry.health(health));
                    terminalLogPublication.complete(null);
                    if (!failed.get()) stopped.complete(null);
                } catch (RuntimeException error) {
                    terminalLogPublication.completeExceptionally(error);
                    stopped.completeExceptionally(error);
                }
            };
            try { executor.execute(publish); }
            catch (RejectedExecutionException closed) { publish.run(); }
        }
    }

    private void receiveLogPage(Message message) {
        final BigInteger after;
        synchronized (logMonitor) {
            if (logFinished || logReadRequest != message.header().request()) return;
            after = logCursor;
        }
        try {
            var page = HeadlessWire.logs(LOG_JSON.readTree(text(message.payload(), 0)),
                    HexFormat.of().formatHex(session), after, 32, runtimeLogContext);
            synchronized (logMonitor) {
                if (logFinished || logReadRequest != message.header().request()) return;
                if (logEpoch != null && !logEpoch.equals(page.logEpoch()))
                    throw new IOException("Runtime log epoch changed");
                if (drainDeadline != 0 && page.newestSequence() != null
                        && (finalWatermark == null || page.newestSequence().compareTo(finalWatermark) > 0))
                    throw new IOException("Log page extends beyond the sealed watermark");
                logEpoch = page.logEpoch();
            }
            var entries = page.events().stream().map(event -> new RuntimeLogEntry(
                    ExecutionLogSeverity.valueOf(event.level().toUpperCase(Locale.ROOT)), event.message(),
                    java.time.Instant.now(), event.event(), null)).toList();
            var update = page.health();
            LogHealth health = null;
            boolean deliver = false;
            synchronized (logMonitor) {
                if (logFinished || logReadRequest != message.header().request()) return;
                if (!failed.get() && (drainDeadline == 0 || System.nanoTime() < drainDeadline)) {
                    health = new LogHealth(update.filtered(), update.rejectedPayload(), update.quota(), update.eviction(),
                            update.transport(), 0, logGap || page.gap(), update.overflow(), LogHealth.Tail.OPEN,
                            finalWatermark, page.nextAfterSequence());
                    deliver = !entries.isEmpty() || !health.equals(logHealth);
                    // Claim the batch before admission. Final publication must observe its commit
                    // or its failure, but never waits for the sink on the control reader.
                    logAdmitting = true;
                }
            }
            if (health == null) {
                pollLogs();
                return;
            }
            boolean admitted = false;
            BigInteger acknowledgedPrefix = null;
            try {
                if (deliver && logs instanceof RuntimeLogSink sink) {
                    sink.acceptPage(entries, health);
                } else if (deliver) {
                    for (var entry : entries) {
                        logs.accept(entry);
                        acknowledgedPrefix = entry.event().nativeContext().sequence();
                    }
                    logs.accept(RuntimeLogEntry.health(health));
                }
                admitted = true;
            } catch (RuntimeException rejected) {
                // A failed consumer leaves an unknown tail. Its last successful
                // per-row acknowledgement still establishes a lower bound.
                fail(rejected);
            } finally {
                synchronized (logMonitor) {
                    if (admitted || acknowledgedPrefix != null) {
                        logGap = health.gap();
                        logHealth = health;
                        logCursor = admitted ? page.nextAfterSequence() : acknowledgedPrefix;
                    }
                    if (admitted) {
                        // Timing for the current cursor comes from the page that advanced it.
                        sealedHealthRead = postSealRead && System.nanoTime() < drainDeadline;
                        logReadRequest = 0;
                        logResponseQueued = false;
                    }
                    logAdmitting = false;
                }
            }
            pollLogs();
        } catch (IOException | RuntimeException invalid) {
            fail(invalid);
        }
    }

    private LogHealth finishLogHealth(LogHealth.Tail tail) {
        logFinished = true;
        return new LogHealth(logHealth.filtered(), logHealth.rejectedPayload(), logHealth.quota(), logHealth.eviction(),
                logHealth.transport(), 0, logGap, logHealth.overflow(), tail, finalWatermark, logCursor);
    }

    private void result(Message message)throws IOException {
        byte[] p=message.payload();if(p.length<20)throw new IOException("Invalid command result");
        var b=ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN);
        int kind=Short.toUnsignedInt(b.getShort()),status=Short.toUnsignedInt(b.getShort());
        long nextEpoch=b.getLong(), frame=b.getLong();String text=text(p,20);
        Pending request=pending.remove(message.header().request());
        if(request==null||request.kind()!=kind||status>2||nextEpoch==0)throw new IOException("Uncorrelated runtime result");
        epoch.set(nextEpoch);
        if(status==0){switch(kind){
            case START->state.compareAndSet(0,1);case RESUME->state.set(1);case PAUSE,STOP->state.set(2);default->{}}
            request.result().complete(null);
            if (kind == PAUSE) publishPauseAcknowledgement(message.header().request(), nextEpoch, frame);
        }else if(status==2&&kind==STOP){state.set(2);stopRequest=0;request.result().completeExceptionally(new RuntimeStopRefusedException(text));}
        else request.result().completeExceptionally(new IllegalStateException(text));
    }
    private void debugResponse(Message message)throws IOException {
        PendingDebug request=pendingDebug.get(message.header().request());
        if(request==null)throw new IOException("Uncorrelated debug response");
        var object=LOG_JSON.readTree(message.payload());
        var observed=object==null?null:object.get("epoch");
        if(object==null||!object.isObject()||observed==null||!observed.isIntegralNumber()
                ||observed.bigIntegerValue().signum()<=0||observed.bigIntegerValue().bitLength()>64)
            throw new IOException("Invalid debug response epoch");
        if(!pendingDebug.remove(message.header().request(),request))return;
        long responseEpoch=observed.bigIntegerValue().longValue();
        if(responseEpoch!=request.epoch()||epoch.get()!=request.epoch()){
            request.result().completeExceptionally(new IllegalStateException("Stale debug response"));return;
        }
        if(object.has("error"))request.result().completeExceptionally(new IllegalStateException(object.path("error").asText()));
        else if(request.step() && (!object.path("accepted").isBoolean() || !object.path("accepted").booleanValue()))
            request.result().completeExceptionally(new IllegalStateException("Invalid frame step acknowledgement"));
        else {
            if(request.step()){debugStepping=true;state.set(1);}
            request.result().complete(message.payload().clone());
        }
    }
    private void publishPauseAcknowledgement(long request, long epoch, long frame) {
        synchronized (workerAdmission) {
            if (closing.get() || !pauseAcknowledgementPending.compareAndSet(false, true)) return;
            executor.execute(() -> {
                try {
                    logs.accept(RuntimeLogEntry.named(ExecutionLogSeverity.DEBUG, "studio.play_control_acknowledged",
                            "Runtime acknowledged {command} at frame {frame}", Map.of(
                                    "command", LogValue.text("pause"),
                                    "request", unsignedLogValue(request), "epoch", unsignedLogValue(epoch),
                                    "frame", unsignedLogValue(frame))));
                } finally {
                    pauseAcknowledgementPending.set(false);
                }
            });
        }
    }

    private static LogValue unsignedLogValue(long bits) {
        return new LogValue("uint64", new BigInteger(Long.toUnsignedString(bits)));
    }

    private void videoLoop(){
        byte[] metadata=new byte[FRAME_METADATA_BYTES];
        byte[] timings=new byte[15 * Long.BYTES];
        try{while(!closing.get()){
            Header h=videoReader.nextHeader();
            if(h.kind()!=FRAME||h.length()<FRAME_METADATA_BYTES||h.request()!=0)throw new IOException("Invalid frame envelope");
            videoReader.readFully(metadata,0,metadata.length);
            if(!Arrays.equals(session,Arrays.copyOfRange(metadata,0,16)))throw new IOException("Frame belongs to another session");
            var b=ByteBuffer.wrap(metadata).order(ByteOrder.LITTLE_ENDIAN);b.position(16);
            long frameEpoch=b.getLong(),id=b.getLong();int w=b.getInt(),height=b.getInt(),stride=b.getInt(),format=b.getInt();
            int bytes=frameBytes(w,height,stride);
            int extra = h.length() - FRAME_METADATA_BYTES - bytes;
            boolean hasSprites = extra >= 64;
            int timingBytes = hasSprites ? extra - 64 : extra;
            if(w!=width||height!=this.height||format!=RGBA8||frameEpoch==0||(timingBytes!=0 && timingBytes!=3*Long.BYTES && timingBytes!=7*Long.BYTES))
                throw new IOException("Frame metadata changed or mismatches payload");
            byte[] pixels=frames.receive();boolean published=false;
            try{
                videoReader.readFully(pixels,0,pixels.length);
                GameplayFrameTiming timing = null;
                p.studio.api.execution.GameplaySpriteMetrics sprites = null;
                if (extra != 0) {
                    videoReader.readFully(timings,0,extra);
                    var sample = ByteBuffer.wrap(timings).order(ByteOrder.LITTLE_ENDIAN);
                    if (timingBytes != 0) {
                        long total = sample.getLong(), preparation = sample.getLong(), blit = sample.getLong();
                        var audio = timingBytes == 7 * Long.BYTES ? new GameplayFrameTiming.Audio(
                                sample.getLong(), sample.getLong(), sample.getLong(), sample.getLong()) : null;
                        timing = new GameplayFrameTiming(total, preparation, blit, audio);
                    }
                    if (hasSprites) {
                        byte[] tag = new byte[8]; sample.get(tag);
                        if (!Arrays.equals(tag, new byte[]{'S','P','R','M','E','T','0','1'}))
                            throw new IOException("Invalid sprite metrics tag");
                        sprites = new p.studio.api.execution.GameplaySpriteMetrics(sample.getLong(), sample.getLong(), sample.getLong(), sample.getLong(), sample.getLong(), sample.getLong(), sample.getLong());
                    }
                }
                if(Long.compareUnsigned(frameEpoch,epoch.get())>=0){
                    long receivedAt=frames.recordTiming(frameEpoch,timing);
                    LatestFramePool.rgbaToBgraPre(pixels);frames.publishRecorded(pixels,id,frameEpoch,receivedAt,timing,sprites);published=true;
                }
                enqueue(new Packet(FRAME_RECEIVED,0,little(16).putLong(frameEpoch).putLong(id).array()));
            }finally{if(!published)frames.recycle(pixels);}
        }}catch(IOException|RuntimeException e){
            if(!closing.get()&&!expectedEnd){
                if(stopRequest!=0){
                    try{stopped.get(2,TimeUnit.SECONDS);}catch(Exception incomplete){if(!closing.get()&&!expectedEnd)fail(e);}
                }else {
                    try{terminalControl.get(2,TimeUnit.SECONDS);}catch(Exception incomplete){if(!closing.get()&&!failed.get())fail(e);}
                }
            }
        }
    }
    private void heartbeat(){
        if(closing.get()||failed.get())return;
        long now=System.nanoTime();
        if(now-lastControl>TimeUnit.SECONDS.toNanos(5)){fail(new IOException("Runtime control heartbeat expired"),"watchdog");return;}
        for(Pending p:pending.values())if(now-p.deadline()>0){fail(new IOException("Runtime command timed out"),"watchdog");return;}
        for(PendingDebug p:pendingDebug.values())if(now-p.deadline()>0){fail(new IOException("Runtime debug command timed out"),"watchdog");return;}
        enqueue(new Packet(PING,0,new byte[0]));
    }
    private void fail(Throwable why){
        fail(why,"transport");
    }
    private void fail(Throwable why,String kind){
        fail(why, kind, null);
    }

    private void fail(Throwable why, String kind, RuntimeDiagnostic terminal) {
        synchronized (workerAdmission) {
            if (closing.get() || !failed.compareAndSet(false, true)) return;
            failure = why;
            state.set(4);
            startTerminalDeadline(System.nanoTime());
            var reason = Objects.requireNonNullElse(why.getMessage(), why.getClass().getSimpleName());
            var diagnostic = terminal == null ? RuntimeDiagnostic.failure(HexFormat.of().formatHex(session), kind, reason) : terminal;
            var priorDiagnostic = terminalDiagnostics;
            terminalDiagnostics = CompletableFuture.runAsync(() -> {
                priorDiagnostic.handle((ignored, priorFailure) -> null).join();
                publishTerminalDiagnostic(diagnostic);
                logs.accept(RuntimeLogEntry.named(ExecutionLogSeverity.ERROR, "runtime.connection_failed", "Runtime connection failed: {reason}",
                        Map.of("reason", LogValue.text(reason), "kind", LogValue.text(kind))));
            }, executor);
            var abandoned = List.copyOf(pending.values());
            pending.clear();
            var abandonedDebug = List.copyOf(pendingDebug.values());
            pendingDebug.clear();
            executor.execute(() -> {
                stopped.completeExceptionally(why);
                for (Pending command : abandoned) command.result().completeExceptionally(why);
                for (PendingDebug command : abandonedDebug) command.result().completeExceptionally(why);
            });
            closeSockets();
            frames.close();
            timer.shutdownNow();
            // The connection owns this process handle and its termination observation.
            executor.execute(() -> verifyTermination(why));
            executor.execute(this::pollLogs);
        }
    }

    private void verifyTermination(Throwable why) {
        StudioRuntimeGateway.destroyOwnedProcess(process);
        long deadline = terminalObservationDeadline.get();
        while (true) {
            try {
                if (!process.waitFor(remainingNanos(deadline), TimeUnit.NANOSECONDS)) {
                    var unconfirmed = new IOException("Runtime termination is not confirmed", why);
                    failure = unconfirmed;
                    logs.accept(RuntimeLogEntry.named(ExecutionLogSeverity.ERROR, "runtime.termination_unconfirmed",
                            unconfirmed.getMessage(), Map.of()));
                }
                return;
            } catch (InterruptedException stopped) { /* Observe against the same deadline. */ }
        }
    }

    private void publishTerminalDiagnostic(RuntimeDiagnostic diagnostic) {
        diagnostics.accept(diagnostic);
        logs.accept(RuntimeLogEntry.named(ExecutionLogSeverity.ERROR, "runtime.diagnostic", "{summary}",
                Map.of("kind", LogValue.text(diagnostic.kind()), "summary", LogValue.text(diagnostic.message()))));
    }

    private void startTerminalDeadline(long observedAt) {
        terminalObservationDeadline.compareAndSet(0, observedAt + TimeUnit.SECONDS.toNanos(2));
    }

    private long remainingNanos(long processDeadline) {
        long observationDeadline = terminalObservationDeadline.get();
        long deadline = observationDeadline == 0 ? processDeadline : Math.min(processDeadline, observationDeadline);
        return Math.max(0, deadline - System.nanoTime());
    }

    private void closeSockets(){StudioRuntimeGateway.close(control);StudioRuntimeGateway.close(video);}
    private static Throwable root(Throwable failure){
        while((failure instanceof CompletionException||failure instanceof ExecutionException)&&failure.getCause()!=null)failure=failure.getCause();return failure;
    }
}
