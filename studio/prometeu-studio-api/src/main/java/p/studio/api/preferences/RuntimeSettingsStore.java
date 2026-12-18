package p.studio.api.preferences;

/** Machine-local Studio default, separate from frontend appearance and project overrides. */
public interface RuntimeSettingsStore {
    String load();

    void save(String installation);

    /**
     * Validate a nonempty installation without starting a runtime. Implementations perform IO off
     * the UI thread.
     */
    default void validate(String installation) {}

    default String resolve(String projectOverride) {
        String effective =
                projectOverride == null || projectOverride.isBlank()
                        ? load()
                        : projectOverride.trim();
        if (effective == null || effective.isBlank())
            throw new IllegalArgumentException("Runtime installation is missing");
        validate(effective);
        return effective;
    }
}
