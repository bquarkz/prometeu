package p.studio.compiler.services;

import p.studio.api.localization.ModuleResources;
import java.util.Locale;

/** Localized authoring content supplied by the selected frontend. */
@FunctionalInterface
public interface FrontendAuthoringResources {
    String resolve(ModuleResources.ResourceId resource, Locale locale, String original);
    default java.util.List<ModuleResources.Helper> helpers() { return java.util.List.of(); }
}
