package p.studio.compiler.source.diagnostics;

/** Coordinates belong to one checked program, not to an executed instruction. */
public record VerificationContext(
        String validationPoint,
        String passName,
        String pcSpace,
        String pcUnit,
        int functionIndex,
        int pc,
        String functionName,
        String moduleName) {
    public VerificationContext at(String point, String pass) {
        return new VerificationContext(
                point, pass, pcSpace, pcUnit, functionIndex, pc, functionName, moduleName);
    }
}
