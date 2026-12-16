package p.studio.compiler.integration;

final class RuntimeCompatibilityAdapters {
    private RuntimeCompatibilityAdapters() {
    }

    static RuntimeCompatibilityAdapter createDefault() {
        return new RuntimeBackedCompatibilityAdapter(new LocalRuntimeCompatibilityAdapter());
    }
}
