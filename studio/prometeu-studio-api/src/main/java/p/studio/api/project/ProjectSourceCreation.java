package p.studio.api.project;

import java.util.List;

/** Source templates offered by the language selected for this project. */
public interface ProjectSourceCreation {
    record Kind(
            String id,
            String label,
            String suggestedBasename,
            String extension,
            boolean fixedBasename) {}

    List<Kind> kinds();

    /**
     * Produces starter text from a filename stem. The project document service owns publication.
     */
    String render(String kindId, String basename);
}
