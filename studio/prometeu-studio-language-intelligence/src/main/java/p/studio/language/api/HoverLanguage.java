package p.studio.language.api;

import java.util.function.BooleanSupplier;

public interface HoverLanguage {
    HoverResult resolve(DeclarationSnapshot snapshot, BooleanSupplier cancelled);
}
