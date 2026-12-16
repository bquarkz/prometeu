package p.studio.lsp.messages;

import java.util.List;

public record BaselineDocumentLinks(List<BaselineDocumentLink> links) {
    public BaselineDocumentLinks {
        links = links == null ? List.of() : List.copyOf(links);
    }

    public static BaselineDocumentLinks empty() {
        return new BaselineDocumentLinks(List.of());
    }
}
