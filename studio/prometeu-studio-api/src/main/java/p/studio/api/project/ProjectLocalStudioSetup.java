package p.studio.api.project;

public record ProjectLocalStudioSetup(
        String prometeuRuntimePath,
        EditorIndentationSetup editorIndentation,
        AgentIntegrationSetup agentIntegration,
        String memcardPath) {
    public ProjectLocalStudioSetup(
            String runtimePath,
            EditorIndentationSetup indentation,
            AgentIntegrationSetup integration) {
        this(runtimePath, indentation, integration, null);
    }

    public ProjectLocalStudioSetup(String runtimePath, EditorIndentationSetup indentation) {
        this(runtimePath, indentation, AgentIntegrationSetup.defaults());
    }

    public ProjectLocalStudioSetup {
        agentIntegration =
                agentIntegration == null ? AgentIntegrationSetup.defaults() : agentIntegration;
        prometeuRuntimePath = normalizeText(prometeuRuntimePath);
        memcardPath = normalizeText(memcardPath);
        editorIndentation =
                editorIndentation == null
                        ? EditorIndentationSetup.defaults()
                        : editorIndentation.normalize();
    }

    public record AgentIntegrationSetup(int schemaVersion, boolean enabled, String clientProfile) {
        public static AgentIntegrationSetup defaults() {
            return new AgentIntegrationSetup(1, true, "codex");
        }
    }

    public static ProjectLocalStudioSetup defaults() {
        return new ProjectLocalStudioSetup(null, EditorIndentationSetup.defaults());
    }

    private static String normalizeText(String value) {
        if (value == null) {
            return null;
        }
        final String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public record EditorIndentationSetup(String mode, Integer width) {
        private static final String DEFAULT_MODE = "spaces";
        private static final int DEFAULT_WIDTH = 4;

        public EditorIndentationSetup {
            mode = normalizeMode(mode);
            width = width == null || width <= 0 ? DEFAULT_WIDTH : width;
        }

        public static EditorIndentationSetup defaults() {
            return new EditorIndentationSetup(DEFAULT_MODE, DEFAULT_WIDTH);
        }

        public EditorIndentationSetup normalize() {
            return new EditorIndentationSetup(mode, width);
        }

        public String statusLabel() {
            return usesTabs() ? "Tabs: " + width : "Spaces: " + width;
        }

        public boolean usesTabs() {
            return "tabs".equals(mode);
        }

        public String tabInsertion() {
            return usesTabs() ? "\t" : " ".repeat(width);
        }

        private static String normalizeMode(String value) {
            if (value == null) {
                return DEFAULT_MODE;
            }
            return switch (value.trim().toLowerCase()) {
                case "tabs" -> "tabs";
                default -> DEFAULT_MODE;
            };
        }
    }
}
