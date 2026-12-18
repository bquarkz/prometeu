package p.studio.compiler;

import java.util.List;
import java.util.Optional;
import p.studio.compiler.models.FrontendSemanticPresentationSpec;
import p.studio.compiler.models.FrontendSourceTemplate;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.pbs.PbsDocumentFormatter;
import p.studio.compiler.pbs.stdlib.PbsBundledSources;
import p.studio.compiler.services.PbsProjectPolicy;
import p.studio.utilities.structures.ReadOnlySet;

public class PBSDefinitions {
    public static final FrontendSpec PBS =
            FrontendSpec.builder()
                    .languageId("pbs")
                    .allowedExtensions(ReadOnlySet.from("pbs", "barrel"))
                    .sourceRoots(ReadOnlySet.from("src"))
                    .stdlibVersions(List.of(FrontendSpec.Stdlib.asDefault(1)))
                    .semanticPresentation(
                            new FrontendSemanticPresentationSpec(
                                    List.of(
                                            PBSFrontendThemes.DEFAULT_PBS,
                                            PBSFrontendThemes.LIGHT_PBS),
                                    "pbs-default",
                                    List.of()))
                    .semanticTokenProvider(new PBSSemanticTokenProvider())
                    .documentLayout(Optional.of(PbsDocumentFormatter::prepare))
                    .projectPolicy(Optional.of(new PbsProjectPolicy()))
                    .bundledSources(Optional.of(new PbsBundledSources()))
                    .sourceTemplates(
                            List.of(
                                    new FrontendSourceTemplate(
                                            "source",
                                            "PBS Source",
                                            "source",
                                            "pbs",
                                            false,
                                            name ->
                                                    "fn source_"
                                                            + identifierPart(name)
                                                            + "() -> int { return 0; }\n"),
                                    new FrontendSourceTemplate(
                                            "module",
                                            "PBS Module Surface",
                                            "mod",
                                            "barrel",
                                            true,
                                            name ->
                                                    "// Declare this module's exported symbols here.\n"),
                                    new FrontendSourceTemplate(
                                            "struct",
                                            "PBS Struct",
                                            "value",
                                            "pbs",
                                            false,
                                            name ->
                                                    "declare struct Struct_"
                                                            + identifierPart(name)
                                                            + "(pub value: int) {}\n"),
                                    new FrontendSourceTemplate(
                                            "service",
                                            "PBS Service",
                                            "service",
                                            "pbs",
                                            false,
                                            name ->
                                                    "declare service Service_"
                                                            + identifierPart(name)
                                                            + " { fn value() -> int { return 0; } }\n")))
                    .build();

    private static String identifierPart(String basename) {
        return basename.replaceAll("[^A-Za-z0-9_]", "_");
    }
}
