package p.studio.compiler.source.tables;

import java.util.Optional;
import p.studio.compiler.source.identifiers.SourceIdentifier;

public interface InternTableReader<IDENTIFIER extends SourceIdentifier, VALUE>
        extends DenseTableReader<IDENTIFIER, VALUE> {
    Optional<IDENTIFIER> optional(VALUE value);

    boolean containsKey(VALUE value);
}
