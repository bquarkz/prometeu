package p.studio.compiler.models;

import java.util.Objects;
import p.studio.utilities.structures.ReadOnlyList;

/** Language-encoded bytes of one included asset, before cartridge placement. */
public record IRRomAsset(int assetId, byte[] bytes, ReadOnlyList<StringField> stringFields) {
    public record StringField(int offset, String text) {
        public StringField {
            Objects.requireNonNull(text);
        }
    }

    public IRRomAsset(int assetId, byte[] bytes) {
        this(assetId, bytes, ReadOnlyList.empty());
    }

    public IRRomAsset {
        if (assetId <= 0) throw new IllegalArgumentException("ROM asset IDs must be positive");
        bytes = Objects.requireNonNull(bytes).clone();
        stringFields = ReadOnlyList.wrap(stringFields.asList());
        int previous = -1;
        for (var field : stringFields) {
            int offset = field.offset();
            if (offset <= previous
                    || offset % Integer.BYTES != 0
                    || offset > bytes.length - Integer.BYTES)
                throw new IllegalArgumentException("Invalid ROM string field offset " + offset);
            previous = offset;
        }
    }

    public int byteSize() {
        return bytes.length;
    }

    @Override
    public byte[] bytes() {
        return bytes.clone();
    }
}
