package p.studio.compiler.synth;

import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.utilities.structures.ReadOnlySet;

public final class SyntheticFrontendProvider implements FrontendProvider {
    public static final String LANGUAGE_ID = "synth";

    private final FrontendSpec specification =
            FrontendSpec.builder()
                    .languageId(LANGUAGE_ID)
                    .allowedExtensions(ReadOnlySet.from("synth"))
                    .sourceRoots(ReadOnlySet.from("src"))
                    .build();
    private final SyntheticFrontendPhaseService compiler;

    public SyntheticFrontendProvider() {
        this(false);
    }

    public SyntheticFrontendProvider(boolean invalidRet) {
        compiler = new SyntheticFrontendPhaseService(invalidRet);
    }

    @Override
    public FrontendSpec specification() {
        return specification;
    }

    @Override
    public FrontendPhaseService compiler() {
        return compiler;
    }

    public SyntheticFrontendPhaseService syntheticCompiler() {
        return compiler;
    }
}
