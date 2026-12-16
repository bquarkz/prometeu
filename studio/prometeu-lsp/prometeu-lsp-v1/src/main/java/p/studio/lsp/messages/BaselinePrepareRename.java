package p.studio.lsp.messages;

import java.util.Optional;

public record BaselinePrepareRename(Optional<BaselineDefinitionLocation> placeholder) {

    public BaselinePrepareRename {
        placeholder = placeholder == null ? Optional.empty() : placeholder;
    }

    public static BaselinePrepareRename none() {
        return new BaselinePrepareRename(Optional.empty());
    }

    public static BaselinePrepareRename of(final BaselineDefinitionLocation location) {
        return new BaselinePrepareRename(Optional.of(location));
    }

    public boolean renameable() {
        return placeholder.isPresent();
    }
}
