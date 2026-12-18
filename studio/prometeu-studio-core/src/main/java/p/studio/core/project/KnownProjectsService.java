package p.studio.core.project;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import p.studio.api.project.KnownProjects;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectReference;

public final class KnownProjectsService implements KnownProjects {
    private final Path storageFile;
    private final ProjectCatalog catalog;

    public KnownProjectsService(Path storageFile, ProjectCatalog catalog) {
        this.storageFile =
                Objects.requireNonNull(storageFile, "storageFile").toAbsolutePath().normalize();
        this.catalog = Objects.requireNonNull(catalog, "catalog");
    }

    @Override
    public List<ProjectReference> listKnownProjects() {
        final boolean exists = Files.isRegularFile(storageFile);
        final Set<Path> paths = readStoredPaths();
        if (!exists && paths.isEmpty()) {
            final List<ProjectReference> discovered = catalog.listProjects();
            writeStoredPaths(discovered.stream().map(ProjectReference::rootPath).toList());
            return discovered;
        }
        final List<ProjectReference> projects = new ArrayList<>();
        final Set<Path> retained = new LinkedHashSet<>();
        boolean mutated = false;
        for (Path path : paths) {
            if (!Files.isDirectory(path)) {
                mutated = true;
            } else {
                retained.add(path);
                try {
                    projects.add(catalog.openProject(path));
                } catch (IllegalArgumentException | UncheckedIOException invalidProject) {
                    // Keep the entry so a repaired or migrated project reappears later.
                }
            }
        }
        projects.sort(Comparator.comparing(ProjectReference::name, String.CASE_INSENSITIVE_ORDER));
        if (mutated) {
            writeStoredPaths(retained);
        }
        return List.copyOf(projects);
    }

    @Override
    public void remember(ProjectReference project) {
        final Set<Path> paths = readStoredPaths();
        paths.add(normalize(project.rootPath()));
        writeStoredPaths(paths);
    }

    @Override
    public void forget(ProjectReference project) {
        final Set<Path> paths = readStoredPaths();
        paths.remove(normalize(project.rootPath()));
        writeStoredPaths(paths);
    }

    private Set<Path> readStoredPaths() {
        if (!Files.isRegularFile(storageFile)) {
            return new LinkedHashSet<>();
        }
        try {
            final Set<Path> paths = new LinkedHashSet<>();
            for (String line : Files.readAllLines(storageFile, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    paths.add(normalize(Path.of(line.trim())));
                }
            }
            return paths;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private void writeStoredPaths(Iterable<Path> paths) {
        try {
            Files.createDirectories(storageFile.getParent());
            final List<String> lines = new ArrayList<>();
            paths.forEach(path -> lines.add(normalize(path).toString()));
            Files.write(storageFile, lines, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private Path normalize(Path path) {
        return Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
    }
}
