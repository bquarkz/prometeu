package p.studio.compiler.services;

import java.util.function.BooleanSupplier;

public interface FrontendHoverProvider {
    FrontendHoverResult hover(FrontendDeclarationSnapshot snapshot, BooleanSupplier cancelled);
}
