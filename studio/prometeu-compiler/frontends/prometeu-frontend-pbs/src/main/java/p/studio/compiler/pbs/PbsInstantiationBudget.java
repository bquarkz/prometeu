package p.studio.compiler.pbs;

import p.studio.compiler.pbs.ast.PbsAst.ApplicationOrigin;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;

/**
 * One budget for the interacting type, callable and coherence graphs. Provider limits remain
 * unchanged.
 */
public final class PbsInstantiationBudget {
    public static final int MAX_DEPTH = 256;
    public static final int MAX_INSTANCES = 65_536;
    private static final int MAX_WORK = 1_048_576;
    private static final long MAX_STORAGE = 64L * 1024 * 1024;
    private final DiagnosticSink diagnostics;
    private long storage;
    private int work;
    private int instances;
    private ApplicationOrigin origin;

    public PbsInstantiationBudget(DiagnosticSink diagnostics) {
        this.diagnostics = diagnostics;
    }

    public void origin(ApplicationOrigin origin) {
        this.origin = origin;
    }

    public void visit(Span span, int depth) {
        if (depth > MAX_DEPTH || ++work > MAX_WORK)
            fail(span, "Generic expansion exceeds bounded analysis depth/work");
    }

    public void instance(Span span) {
        visit(span, 0);
        if (++instances > MAX_INSTANCES)
            fail(span, "Generic application graph exceeds the type/callable budget");
    }

    public void store(Span span, long size) {
        if (size < 0 || size > MAX_STORAGE - storage)
            fail(span, "Generic identity/substitution storage budget exceeded");
        storage += size;
    }

    private void fail(Span span, String message) {
        Diagnostics.error(
                PbsGenericDiagnostics.forOrigin(origin, diagnostics),
                "E_SEM_GENERIC_EXPANSION",
                message,
                span);
        throw new Exhausted();
    }

    public static final class Exhausted extends RuntimeException {
        public Exhausted() {
            super(null, null, false, false);
        }
    }
}
