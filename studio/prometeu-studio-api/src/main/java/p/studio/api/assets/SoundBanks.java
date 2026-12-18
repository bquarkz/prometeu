package p.studio.api.assets;

import java.util.List;
import p.assets.AssetNamespace;

public interface SoundBanks extends BankRemoval {
    long MAX_DECODED_BYTES = 1024L * 1024L;

    record Bank(String id, String relativeRoot, boolean included, boolean preload, boolean music) {
        public String address() {
            return (music ? AssetNamespace.MUSIC_BANK : AssetNamespace.SOUND_BANK)
                    .address(relativeRoot);
        }

        @Override
        public String toString() {
            return address();
        }
    }

    record Choices(List<Bank> destinations, List<Bank> uses) {}

    record Layer(
            String id,
            String publicName,
            int index,
            String sourceId,
            String path,
            String codec,
            long loopStart,
            long loopEnd) {
        public Layer withIndex(int index) {
            return new Layer(id, publicName, index, sourceId, path, codec, loopStart, loopEnd);
        }

        public boolean included() {
            return index >= 0;
        }
    }

    record Contents(List<Layer> layers, Long decodedBytes) {}

    List<Bank> list();

    Contents contents(String bankId);

    default List<Layer> layers(String bankId) {
        return contents(bankId).layers();
    }

    void reorder(String bankId, List<String> expectedOrder, List<String> order);

    void setIncluded(String bankId, String sampleId, boolean included);

    Choices choices(String sourceId);

    default List<Bank> destinations(String sourceId) {
        return choices(sourceId).destinations();
    }

    void append(String bankId, String sourceId);

    void create(String address, String sourceId);
}
