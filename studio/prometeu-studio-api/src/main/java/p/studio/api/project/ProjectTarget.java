package p.studio.api.project;

public enum ProjectTarget {
    Game("Game"),
    Shell("Shell");

    private final String reference;

    ProjectTarget(String reference) {
        this.reference = reference;
    }

    public String exportReferenceName() {
        return reference;
    }
}
