package p.packer.messages;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Validated candidate files published under the same project lane as asset readers. */
public record PublishWorkspaceFilesRequest(
        PackerProjectContext project, String transactionId, List<Edit> edits, BankRename rename) {
    public PublishWorkspaceFilesRequest(
            PackerProjectContext project, String transactionId, List<Edit> edits) {
        this(project, transactionId, edits, null);
    }

    /**
     * Project-relative directories on the same parent. The manifest identifies a partially applied
     * rename on recovery.
     */
    public record BankRename(String from, String to, String manifestSha256) {
        public BankRename {
            var source = Path.of(from);
            var target = Path.of(to);
            if (!source.startsWith("assets")
                    || source.getNameCount() < 2
                    || !source.normalize().toString().equals(from)
                    || !target.normalize().toString().equals(to)
                    || !source.getParent().equals(target.getParent())
                    || source.equals(target)
                    || !manifestSha256.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid bank rename");
        }
    }

    public PublishWorkspaceFilesRequest {
        Objects.requireNonNull(project);
        UUID.fromString(transactionId);
        edits = List.copyOf(edits);
        if (edits.stream().map(Edit::path).distinct().count() != edits.size())
            throw new IllegalArgumentException("Duplicate publication path");
    }

    public record Edit(String path, String beforeSha256, byte[] content) {
        public Edit {
            var relative = Path.of(path);
            if (relative.isAbsolute()
                    || relative.normalize().startsWith("..")
                    || !relative.normalize().toString().equals(path)
                    || path.equals(".")
                    || path.contains("\\"))
                throw new IllegalArgumentException("Expected project-relative publication path");
            if (beforeSha256 != null && !beforeSha256.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Expected previous SHA-256");
            if (path.startsWith(".studio/asset-transactions/"))
                throw new IllegalArgumentException("Cannot publish a journal as an asset");
            content = content == null ? null : content.clone();
        }

        @Override
        public byte[] content() {
            return content == null ? null : content.clone();
        }
    }
}
