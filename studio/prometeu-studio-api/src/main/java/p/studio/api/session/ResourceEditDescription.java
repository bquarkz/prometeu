package p.studio.api.session;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Durable description for reviewing an interrupted resource publication. */
public record ResourceEditDescription(ResourceEditContext context, List<String> sourcePaths) {
    private static final int MAGIC = 0x52545831;

    public ResourceEditDescription {
        Objects.requireNonNull(context);
        sourcePaths = List.copyOf(sourcePaths);
        if (sourcePaths.size() > 1024) throw new IllegalArgumentException("Too many source paths");
        for (var path : sourcePaths) {
            var value = Path.of(path);
            if (path.isBlank()
                    || path.equals(".")
                    || path.length() > 4096
                    || value.isAbsolute()
                    || !value.normalize().equals(value)
                    || value.startsWith(".."))
                throw new IllegalArgumentException("Invalid source path");
        }
    }

    public byte[] encode() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeUTF(context.label());
            out.writeInt(context.resourcePaths().size());
            for (var path : context.resourcePaths()) out.writeUTF(path);
            out.writeInt(sourcePaths.size());
            for (var path : sourcePaths) out.writeUTF(path);
        }
        if (bytes.size() > 1024 * 1024 - 32)
            throw new IOException("Resource description too large");
        return bytes.toByteArray();
    }

    public static ResourceEditDescription decode(byte[] bytes) throws IOException {
        if (bytes.length > 1024 * 1024 - 32)
            throw new IOException("Resource description too large");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != MAGIC) throw new IOException("Invalid resource description");
            var label = in.readUTF();
            int resources = in.readInt();
            if (resources < 1 || resources > 1024) throw new IOException("Invalid resource count");
            var resourcePaths = new ArrayList<String>(resources);
            for (int i = 0; i < resources; i++) resourcePaths.add(in.readUTF());
            int sources = in.readInt();
            if (sources < 0 || sources > 1024) throw new IOException("Invalid source count");
            var sourcePaths = new ArrayList<String>(sources);
            for (int i = 0; i < sources; i++) sourcePaths.add(in.readUTF());
            if (in.read() != -1) throw new IOException("Trailing resource description data");
            return new ResourceEditDescription(
                    new ResourceEditContext(label, resourcePaths), sourcePaths);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid resource description", failure);
        }
    }
}
