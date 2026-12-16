package p.studio.compiler.source.diagnostics;

public enum Severity {
    Error,
    Warning,
    ;

    public boolean isError() {
        return this == Error;
    }
}
