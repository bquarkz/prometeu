package p.studio.api.assets;

import java.util.List;
import java.util.Map;
import p.assets.DataModel;

public interface ProjectData {
    record Entry(String address, String uuid, int id, String root, String model) {
        @Override
        public String toString() {
            return address;
        }
    }

    record Catalog(List<DataModel> models, List<Entry> entries) {
        public Catalog {
            models = List.copyOf(models);
            entries = List.copyOf(entries);
        }
    }

    record Document(Entry entry, String revision, Map<String, Object> values) {
        public Document {
            values = Map.copyOf(values);
        }
    }

    Catalog catalog();

    Document open(Entry entry);

    Document save(Document expected, DataModel model, Map<String, Object> values);

    Document create(String name, DataModel model, Map<String, Object> values);

    List<String> uses(Entry entry);
}
