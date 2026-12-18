package p.studio.app.compiler.fixture;

import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.utilities.structures.ReadOnlySet;

public final class ControlledIrFrontend implements FrontendProvider {
    public static final String LANGUAGE_ID = "controlled-ir";

    private final FrontendSpec specification =
            FrontendSpec.builder()
                    .languageId(LANGUAGE_ID)
                    .allowedExtensions(ReadOnlySet.from("synth"))
                    .sourceRoots(ReadOnlySet.from("src"))
                    .build();
    private final ControlledIrPhase compiler;

    public ControlledIrFrontend() {
        this(false);
    }

    public ControlledIrFrontend(boolean invalidRet) {
        this(invalidRet, false);
    }

    public ControlledIrFrontend(boolean invalidRet, boolean noInstructionOrigin) {
        compiler = new ControlledIrPhase(invalidRet, noInstructionOrigin);
    }

    @Override
    public FrontendSpec specification() {
        return specification;
    }

    @Override
    public FrontendPhaseService compiler() {
        return compiler;
    }

    public ControlledIrPhase syntheticCompiler() {
        return compiler;
    }
}
