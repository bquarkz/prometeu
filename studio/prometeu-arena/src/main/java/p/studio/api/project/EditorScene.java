package p.studio.api.project;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** One Scene available for inspection in the open project. */
public interface EditorScene extends GameObjectDocument {
    String name();

    /** Tilemaps authored as part of this Scene, independent of runtime bank bindings. */
    default List<SceneTilemap> authoredTilemaps() {
        return List.of();
    }

    /** Replace one Scene's tilemaps, rejecting edits based on stale content. */
    default List<GameObject> replaceTilemaps(
            List<SceneTilemap> expected, List<SceneTilemap> replacement) {
        throw new UnsupportedOperationException();
    }

    /** Whether a captured change contains exactly the requested tilemap replacement. */
    default boolean isTilemapTransition(
            RecordedChange change, List<SceneTilemap> expected, List<SceneTilemap> replacement) {
        return false;
    }

    /** Whether a captured change contains exactly the requested position updates. */
    default boolean isPositionTransition(RecordedChange change, List<PositionChange> positions) {
        return false;
    }

    default boolean autoEnter() {
        return true;
    }

    default void setAutoEnter(boolean value) {
        throw new UnsupportedOperationException();
    }

    record Composition(
            Arena arena,
            Map<String, ArenaBehaviourProvider.Schema> catalog,
            boolean autoEnter,
            List<Bank> banks,
            List<GameObjectUI> ui,
            List<TilemapBinding> tilemaps) {
        public Composition(
                Arena arena,
                Map<String, ArenaBehaviourProvider.Schema> catalog,
                boolean autoEnter,
                List<Bank> banks,
                List<GameObjectUI> ui) {
            this(arena, catalog, autoEnter, banks, ui, List.of());
        }

        public Composition(
                Arena arena,
                Map<String, ArenaBehaviourProvider.Schema> catalog,
                boolean autoEnter,
                List<Bank> banks) {
            this(arena, catalog, autoEnter, banks, List.of());
        }

        public Composition {
            java.util.Objects.requireNonNull(arena);
            ui = List.copyOf(ui);
            tilemaps = List.copyOf(tilemaps);
            if (tilemaps.stream().map(TilemapBinding::layer).distinct().count() != tilemaps.size())
                throw new IllegalArgumentException("Duplicate tilemap layer");
        }
    }

    /** A compositor layer bound to a tilemap bank installed in an Arena bank slot. */
    record TilemapBinding(int slot, int layer, int x, int y) {
        public TilemapBinding {
            if (slot < 0 || layer < 0 || layer >= 8)
                throw new IllegalArgumentException("Invalid tilemap slot or layer");
        }
    }

    /** Nine independent anchor and pivot positions, with the end edge exclusive. */
    enum UIPoint {
        TOP_LEFT(0, 0),
        TOP(1, 0),
        TOP_RIGHT(2, 0),
        LEFT(0, 1),
        CENTER(1, 1),
        RIGHT(2, 1),
        BOTTOM_LEFT(0, 2),
        BOTTOM(1, 2),
        BOTTOM_RIGHT(2, 2);

        private final int horizontal;
        private final int vertical;

        UIPoint(int horizontal, int vertical) {
            this.horizontal = horizontal;
            this.vertical = vertical;
        }

        public int x(int width) {
            return coordinate(horizontal, width);
        }

        public int y(int height) {
            return coordinate(vertical, height);
        }

        private static int coordinate(int position, int size) {
            if (size < 0) throw new IllegalArgumentException("Negative UI size");
            return switch (position) {
                case 0 -> 0;
                case 1 -> size / 2;
                default -> size;
            };
        }
    }

    record GlyphUI(java.util.UUID bank, String tile, String palette) {
        public GlyphUI {
            java.util.Objects.requireNonNull(bank);
            if (tile == null || tile.isBlank() || palette == null || palette.isBlank())
                throw new IllegalArgumentException("Expected tile and palette references");
        }
    }

    /** One ordered BehaviourUI attachment, identified independently of its type. */
    record BehaviourUI(
            String id,
            String type,
            GlyphUI glyph,
            Map<String, Integer> properties,
            Map<String, BehaviourReferenceTarget> references,
            Map<String, Vector2> vectors) {
        public BehaviourUI(
                String id,
                String type,
                GlyphUI glyph,
                Map<String, Integer> properties,
                Map<String, BehaviourReferenceTarget> references) {
            this(id, type, glyph, properties, references, Map.of());
        }

        public BehaviourUI {
            if (id == null || id.isBlank() || type == null || type.isBlank())
                throw new IllegalArgumentException("Expected BehaviourUI identity and type");
            if ("GlyphUI".equals(type) != (glyph != null))
                throw new IllegalArgumentException("Invalid GlyphUI configuration");
            properties = properties == null ? Map.of() : Map.copyOf(properties);
            references = references == null ? Map.of() : Map.copyOf(references);
            vectors = vectors == null ? Map.of() : Map.copyOf(vectors);
        }
    }

    record GameObjectUI(
            String id,
            String name,
            int x,
            int y,
            int width,
            int height,
            UIPoint anchor,
            UIPoint pivot,
            List<BehaviourUI> behaviours,
            List<GameObjectUI> children) {
        public GameObjectUI {
            if (id == null
                    || id.isBlank()
                    || name == null
                    || name.isBlank()
                    || width < 0
                    || height < 0) throw new IllegalArgumentException("Invalid UI component");
            java.util.Objects.requireNonNull(anchor);
            java.util.Objects.requireNonNull(pivot);
            behaviours = List.copyOf(behaviours);
            if (behaviours.stream().map(BehaviourUI::id).distinct().count() != behaviours.size())
                throw new IllegalArgumentException("Duplicate BehaviourUI attachment id");
            children = List.copyOf(children);
        }

        public UIRect bounds(UIRect parent) {
            return align(parent, x, y, width, height, anchor, pivot);
        }

        public UIRect glyphBounds(UIRect component, int tileWidth, int tileHeight) {
            return align(component, 0, 0, tileWidth, tileHeight, anchor, pivot);
        }
    }

    record UIRect(int x, int y, int width, int height) {
        public UIRect {
            if (width < 0 || height < 0) throw new IllegalArgumentException("Negative UI size");
        }
    }

    private static UIRect align(
            UIRect parent, int x, int y, int width, int height, UIPoint anchor, UIPoint pivot) {
        int left =
                Math.subtractExact(
                        Math.addExact(Math.addExact(parent.x(), anchor.x(parent.width())), x),
                        pivot.x(width));
        int top =
                Math.subtractExact(
                        Math.addExact(Math.addExact(parent.y(), anchor.y(parent.height())), y),
                        pivot.y(height));
        return new UIRect(left, top, width, height);
    }

    default void setUI(List<GameObjectUI> components) {
        throw new UnsupportedOperationException();
    }

    default Map<String, ArenaBehaviourProvider.Schema> uiBehaviourCatalog() {
        return behaviourCatalog().entrySet().stream()
                .filter(entry -> entry.getValue().domain() == ArenaBehaviourProvider.Domain.UI)
                .collect(
                        java.util.stream.Collectors.toUnmodifiableMap(
                                Map.Entry::getKey, Map.Entry::getValue));
    }

    /** Structural gameplay branch. It has no object identity, Transform or ROM slot. */
    record Arena(List<GameObject> gameObjects) {
        public Arena {
            gameObjects = List.copyOf(gameObjects);
        }
    }

    record Bank(String asset, java.util.UUID tilemapUuid, java.util.UUID bankUuid, int slot) {
        public Bank(String asset, int slot) {
            this(asset, null, null, slot);
        }

        public Bank(String asset, java.util.UUID tilemapUuid, int slot) {
            this(asset, tilemapUuid, null, slot);
        }

        public Bank {
            if ((asset == null ? 0 : 1) + (tilemapUuid == null ? 0 : 1) + (bankUuid == null ? 0 : 1)
                    != 1) throw new IllegalArgumentException("Expected one Arena bank reference");
            if (asset != null && !asset.startsWith("assets."))
                throw new IllegalArgumentException("Invalid Arena bank address " + asset);
            if (slot < 0) throw new IllegalArgumentException("Invalid Arena bank slot " + slot);
        }
    }

    Composition composition();

    record Prefab(java.util.UUID id, String name) {
        @Override
        public String toString() {
            return name;
        }
    }

    record PrefabLink(Prefab asset, String sourceId, String instanceId, boolean root) {}

    List<Prefab> prefabs();

    List<GameObject> createPrefab(String objectId, String name);

    List<GameObject> instantiatePrefab(String parentId, String instanceId, Prefab prefab);

    GameObject loadPrefab(Prefab prefab);

    void editPrefab(
            Prefab prefab,
            GameObject previous,
            String name,
            Transform transform,
            Map<PropertyKey, Integer> changes);

    GameObject attachToPrefab(Prefab prefab, String sourceId, String behaviour);

    List<GameObject> add(String parentId, String id, String name);

    List<GameObject> move(String id, String targetId, Placement placement);

    default List<GameObject> edit(GameObject previous, String name, Transform transform) {
        return edit(previous, name, transform, Map.of());
    }

    default List<GameObject> edit(
            GameObject previous,
            String name,
            Transform transform,
            Map<PropertyKey, Integer> changes) {
        return edit(previous, name, transform, changes, Set.of());
    }

    List<GameObject> remove(String id);

    /** Returns false if the stored Arena still contains GameObjects. */
    boolean deleteIfEmpty();

    enum Placement {
        BEFORE,
        CHILD,
        AFTER
    }

    record Vector2(int x, int y) {}

    record Vector2Field(
            int minimum,
            int maximum,
            Vector2 defaultValue,
            Map<String, String> labels,
            String labelText) {
        public Vector2Field(int minimum, int maximum, Vector2 defaultValue) {
            this(minimum, maximum, defaultValue, Map.of(), null);
        }

        public Vector2Field {
            java.util.Objects.requireNonNull(defaultValue);
            labels = Map.copyOf(labels);
            if (minimum > maximum
                    || defaultValue.x() < minimum
                    || defaultValue.x() > maximum
                    || defaultValue.y() < minimum
                    || defaultValue.y() > maximum)
                throw new IllegalArgumentException("Invalid vector range or default");
        }

        public String label(java.util.Locale locale, String fallback) {
            return labels.getOrDefault(
                    locale.toLanguageTag(),
                    labels.getOrDefault(
                            locale.getLanguage(),
                            labels.getOrDefault("en", labelText == null ? fallback : labelText)));
        }

        public Vector2 checked(Vector2 value) {
            if (value.x() < minimum
                    || value.x() > maximum
                    || value.y() < minimum
                    || value.y() > maximum)
                throw new IllegalArgumentException("Vector components outside field range");
            return value;
        }
    }

    record Vector2Property(
            Vector2Field field, Vector2 value, Vector2 inheritedValue, boolean overridden) {
        public Vector2Property(Vector2Field field, Vector2 value) {
            this(field, value, field.defaultValue(), false);
        }

        public Vector2Property {
            field.checked(value);
            field.checked(inheritedValue);
        }

        public Vector2Property resolve(Vector2 local) {
            return new Vector2Property(field, local == null ? value : local, value, local != null);
        }
    }

    record Transform(Vector2 position) {
        public Transform(int x, int y) {
            this(new Vector2(x, y));
        }

        public int x() {
            return position.x();
        }

        public int y() {
            return position.y();
        }

        public static final Transform IDENTITY = new Transform(0, 0);

        public Transform {
            java.util.Objects.requireNonNull(position);
        }
    }

    record PropertyKey(String behaviour, String field) {}

    enum BankRoute {
        SFX("Sfx", "sound_bank", "sound"),
        TILE("Glyph", "glyph_bank", "tile"),
        PALETTE("Glyph", "glyph_bank", "palette"),
        DATA("Data", "rom", "data");
        public final String type, family, route;

        BankRoute(String type, String family, String route) {
            this.type = type;
            this.family = family;
            this.route = route;
        }

        public static BankRoute require(String type, String route) {
            for (var value : values())
                if (value.type.equals(type) && value.route.equals(route)) return value;
            throw new IllegalArgumentException("Invalid bank type/route: " + type + "/" + route);
        }
    }

    record BehaviourReferenceField(
            String targetType, boolean optional, String labelText, BankRoute bankRoute) {
        public BehaviourReferenceField(String targetType, boolean optional, String labelText) {
            this(targetType, optional, labelText, null);
        }

        public BehaviourReferenceField {
            if (bankRoute == null && (targetType == null || targetType.isBlank())
                    || bankRoute != null && bankRoute != BankRoute.DATA && targetType != null
                    || bankRoute == BankRoute.DATA && (targetType == null || targetType.isBlank()))
                throw new IllegalArgumentException("Expected a concrete behaviour type");
        }
    }

    /** An empty selection, a composition object ID, or a stable bank and member identity pair. */
    record BehaviourReferenceTarget(String objectId, java.util.UUID bankId, String memberId) {
        public BehaviourReferenceTarget(String objectId) {
            this(objectId, null, null);
        }

        public static BehaviourReferenceTarget member(java.util.UUID bank, String member) {
            return new BehaviourReferenceTarget(
                    null, java.util.Objects.requireNonNull(bank), member);
        }

        public BehaviourReferenceTarget {
            if ((bankId == null) != (memberId == null)
                    || bankId != null && (objectId != null || memberId.isBlank()))
                throw new IllegalArgumentException("Invalid bank member reference");
            if (objectId != null && objectId.isBlank())
                throw new IllegalArgumentException("Expected a nonblank target object ID");
        }
    }

    record BehaviourReferenceProperty(
            BehaviourReferenceField field,
            BehaviourReferenceTarget value,
            BehaviourReferenceTarget inheritedValue,
            boolean overridden) {
        public BehaviourReferenceProperty(
                BehaviourReferenceField field, BehaviourReferenceTarget value) {
            this(field, value, new BehaviourReferenceTarget(null), false);
        }

        public BehaviourReferenceProperty resolve(BehaviourReferenceTarget local) {
            return new BehaviourReferenceProperty(
                    field, local == null ? value : local, value, local != null);
        }
    }

    enum IntegerControl {
        INPUT,
        STEPPER,
        SLIDER
    }

    record IntegerField(
            Map<String, String> labels,
            String labelCode,
            String labelText,
            int minimum,
            Integer upperBound,
            int defaultValue,
            boolean stepper,
            Map<String, String> tips,
            String tipCode,
            String tipText) {
        public IntegerField(
                Map<String, String> labels,
                String labelCode,
                String labelText,
                int minimum,
                Integer upperBound,
                int defaultValue,
                boolean stepper) {
            this(
                    labels,
                    labelCode,
                    labelText,
                    minimum,
                    upperBound,
                    defaultValue,
                    stepper,
                    Map.of(),
                    null,
                    null);
        }

        public IntegerField(Map<String, String> labels, int minimum, int defaultValue) {
            this(labels, null, null, minimum, null, defaultValue, false);
        }

        public IntegerField {
            labels = Map.copyOf(labels);
            tips = Map.copyOf(tips);
            if (defaultValue < minimum || (upperBound != null && defaultValue > upperBound))
                throw new IllegalArgumentException("Invalid integer field range or default");
        }

        public int maximum() {
            return upperBound == null ? Integer.MAX_VALUE : upperBound;
        }

        public IntegerControl control() {
            if (upperBound != null) return IntegerControl.SLIDER;
            return stepper ? IntegerControl.STEPPER : IntegerControl.INPUT;
        }

        public int checked(int value) {
            if (value < minimum || value > maximum())
                throw new IllegalArgumentException("Value outside field range");
            return value;
        }

        public String label(Locale locale, String fallback) {
            String missing = labelText != null ? labelText : fallback;
            if (labelCode == null) missing = labels.getOrDefault("en", missing);
            return labels.getOrDefault(
                    locale.toLanguageTag(), labels.getOrDefault(locale.getLanguage(), missing));
        }

        public String tip(Locale locale) {
            return tips.getOrDefault(
                    locale.toLanguageTag(),
                    tips.getOrDefault(locale.getLanguage(), tipText == null ? "" : tipText));
        }
    }

    record IntegerProperty(IntegerField field, int value, int inheritedValue, boolean overridden) {
        public IntegerProperty(IntegerField field, int value) {
            this(field, value, field.defaultValue(), false);
        }

        public IntegerProperty {
            field.checked(value);
            field.checked(inheritedValue);
        }

        /**
         * Resolve one layer against this property's effective value. An absent local value follows
         * its source.
         */
        public IntegerProperty resolve(Integer local) {
            return new IntegerProperty(field, local == null ? value : local, value, local != null);
        }
    }

    /** Saved value incompatible with the current behaviour declaration. */
    record FieldIssue(
            PropertyKey key, String savedJson, String expected, String message, boolean override) {}

    /** Source position and whether a prefab descendant has a local position override. */
    record PositionInheritance(Transform source, boolean overridden) {}

    record GameObject(
            String id,
            String name,
            Transform transform,
            List<String> behaviours,
            List<GameObject> children,
            Map<PropertyKey, IntegerProperty> properties,
            PrefabLink prefab,
            List<String> declaredBehaviours,
            List<String> instanceBehaviours,
            Map<PropertyKey, BehaviourReferenceProperty> references,
            Map<PropertyKey, Vector2Property> vectors,
            List<FieldIssue> issues,
            PositionInheritance positionInheritance) {
        public GameObject(
                String id,
                String name,
                Transform transform,
                List<String> behaviours,
                List<GameObject> children,
                Map<PropertyKey, IntegerProperty> properties,
                PrefabLink prefab,
                List<String> declaredBehaviours,
                List<String> instanceBehaviours,
                Map<PropertyKey, BehaviourReferenceProperty> references,
                Map<PropertyKey, Vector2Property> vectors,
                List<FieldIssue> issues) {
            this(
                    id,
                    name,
                    transform,
                    behaviours,
                    children,
                    properties,
                    prefab,
                    declaredBehaviours,
                    instanceBehaviours,
                    references,
                    vectors,
                    issues,
                    null);
        }

        public GameObject(
                String id,
                String name,
                Transform transform,
                List<String> behaviours,
                List<GameObject> children,
                Map<PropertyKey, IntegerProperty> properties,
                PrefabLink prefab,
                List<String> declaredBehaviours,
                List<String> instanceBehaviours,
                Map<PropertyKey, BehaviourReferenceProperty> references,
                Map<PropertyKey, Vector2Property> vectors) {
            this(
                    id,
                    name,
                    transform,
                    behaviours,
                    children,
                    properties,
                    prefab,
                    declaredBehaviours,
                    instanceBehaviours,
                    references,
                    vectors,
                    List.of());
        }

        public GameObject(
                String id,
                String name,
                Transform transform,
                List<String> behaviours,
                List<GameObject> children,
                Map<PropertyKey, IntegerProperty> properties,
                PrefabLink prefab,
                List<String> declaredBehaviours,
                List<String> instanceBehaviours,
                Map<PropertyKey, BehaviourReferenceProperty> references) {
            this(
                    id,
                    name,
                    transform,
                    behaviours,
                    children,
                    properties,
                    prefab,
                    declaredBehaviours,
                    instanceBehaviours,
                    references,
                    Map.of());
        }

        public GameObject(
                String id,
                String name,
                Transform transform,
                List<String> behaviours,
                List<GameObject> children,
                Map<PropertyKey, IntegerProperty> properties,
                PrefabLink prefab,
                List<String> declaredBehaviours,
                List<String> instanceBehaviours) {
            this(
                    id,
                    name,
                    transform,
                    behaviours,
                    children,
                    properties,
                    prefab,
                    declaredBehaviours,
                    instanceBehaviours,
                    Map.of());
        }

        public GameObject(
                String id,
                String name,
                Transform transform,
                List<String> behaviours,
                List<GameObject> children,
                Map<PropertyKey, IntegerProperty> properties,
                PrefabLink prefab,
                List<String> declaredBehaviours) {
            this(
                    id,
                    name,
                    transform,
                    behaviours,
                    children,
                    properties,
                    prefab,
                    declaredBehaviours,
                    List.of());
        }

        /**
         * A source declaration keeps priority even when that attachment is suppressed on the
         * instance.
         */
        public boolean instanceOwns(String type) {
            return instanceBehaviours.contains(type) && !declaredBehaviours.contains(type);
        }

        public boolean hasAttachment(String type) {
            return declaredBehaviours.contains(type) || instanceBehaviours.contains(type);
        }

        public GameObject(
                String id,
                String name,
                Transform transform,
                List<String> behaviours,
                List<GameObject> children,
                Map<PropertyKey, IntegerProperty> properties,
                PrefabLink prefab) {
            this(
                    id,
                    name,
                    transform,
                    behaviours,
                    children,
                    properties,
                    prefab,
                    behaviours,
                    List.of());
        }

        public GameObject(
                String id,
                String name,
                Transform transform,
                List<String> behaviours,
                List<GameObject> children,
                Map<PropertyKey, IntegerProperty> properties) {
            this(id, name, transform, behaviours, children, properties, null);
        }

        public GameObject(
                String id, String name, List<String> behaviours, List<GameObject> children) {
            this(id, name, Transform.IDENTITY, behaviours, children);
        }

        public GameObject(
                String id,
                String name,
                Transform transform,
                List<String> behaviours,
                List<GameObject> children) {
            this(id, name, transform, behaviours, children, Map.of());
        }

        public GameObject {
            java.util.Objects.requireNonNull(transform);
            if (id == null || id.isBlank() || name == null || name.isBlank())
                throw new IllegalArgumentException("GameObject id and name must be nonblank");
            behaviours = List.copyOf(behaviours);
            declaredBehaviours = List.copyOf(declaredBehaviours);
            instanceBehaviours = List.copyOf(instanceBehaviours);
            if (behaviours.stream().anyMatch(String::isBlank)
                    || new HashSet<>(behaviours).size() != behaviours.size())
                throw new IllegalArgumentException(
                        "Expected distinct, nonblank behaviour types on " + id);
            children = List.copyOf(children);
            properties = Collections.unmodifiableMap(new LinkedHashMap<>(properties));
            references = Collections.unmodifiableMap(new LinkedHashMap<>(references));
            vectors = Collections.unmodifiableMap(new LinkedHashMap<>(vectors));
            issues = List.copyOf(issues);
        }
    }
}
