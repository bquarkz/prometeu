package p.studio.compiler.services;

import java.util.List;
import java.util.Locale;
import p.studio.api.localization.ModuleResources;

/** Localized authoring content supplied by the selected frontend. */
@FunctionalInterface
public interface FrontendAuthoringResources {
    String resolve(ModuleResources.ResourceId resource, Locale locale, String original);

    default List<ModuleResources.Helper> helpers() {
        return List.of();
    }
}
