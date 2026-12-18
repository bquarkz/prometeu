package p.studio.api.project;

import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Read-only metadata about the files in an open project. */
@FunctionalInterface
public interface ProjectFiles {
    enum Kind {
        DIRECTORY,
        FILE,
        UNKNOWN
    }

    /** File action eligibility is a discovery hint. The mutation service revalidates the entry. */
    record Entry(
            String name,
            String relativePath,
            Kind kind,
            boolean unreadable,
            boolean studioManaged,
            boolean fileActionsAllowed,
            List<Entry> children) {
        public Entry {
            children = List.copyOf(children);
        }

        public Entry(
                String name,
                String relativePath,
                Kind kind,
                boolean unreadable,
                boolean studioManaged,
                List<Entry> children) {
            this(
                    name,
                    relativePath,
                    kind,
                    unreadable,
                    studioManaged,
                    !unreadable && !studioManaged && kind != Kind.UNKNOWN,
                    children);
        }
    }

    List<Entry> scan(BooleanSupplier cancelled) throws IOException;
}
