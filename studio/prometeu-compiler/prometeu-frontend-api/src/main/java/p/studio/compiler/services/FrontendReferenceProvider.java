package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;
import p.studio.AppMode;

/** Owner-maintained, installed reference texts. This is not a filesystem or network reader. */
public interface FrontendReferenceProvider {
    List<Reference> references(int stdlibVersion, AppMode target);

    enum Kind {
        QUICKSTART,
        SYNTAX,
        SEMANTICS,
        EXAMPLE,
        SDK,
        LIBRARY
    }

    record Reference(
            String id, String title, Kind kind, String version, String versionSource, String text) {
        public Reference {
            Objects.requireNonNull(id);
            Objects.requireNonNull(title);
            Objects.requireNonNull(kind);
            Objects.requireNonNull(versionSource);
            Objects.requireNonNull(text);
            if (id.isBlank()
                    || title.isBlank()
                    || versionSource.isBlank()
                    || version != null && version.isBlank())
                throw new IllegalArgumentException("Blank reference metadata");
        }
    }
}
