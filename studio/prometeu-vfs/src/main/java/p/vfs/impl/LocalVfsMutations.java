package p.vfs.impl;

import java.io.IOException;
import java.nio.file.*;
import java.util.Objects;
import p.vfs.api.*;

/** Mutation protocols run while the owning LocalVfs monitor is held. */
final class LocalVfsMutations {
    private final LocalVfs owner;

    LocalVfsMutations(LocalVfs owner) {
        this.owner = owner;
    }

    VfsResult writeGuarded(
            Path path, long expectedRevision, byte[] bytes, VfsGuardedWrite publisher)
            throws IOException {
        owner.ensureOpen();
        Objects.requireNonNull(bytes);
        Objects.requireNonNull(publisher);
        Path relative = owner.paths.relative(path);
        owner.refresh();
        VfsResult invalid = owner.validate(relative, expectedRevision, VfsEntryKind.FILE);
        if (invalid != null) return invalid;
        var original = owner.current.entries().get(relative);
        var publishedKey = publisher.publish(bytes.clone());
        if (publishedKey == null)
            return owner.uncertain(new IOException("Published identity is unavailable"));
        owner.identityOverrides.put(
                relative, new IdentityOverride(original.id(), VfsEntryKind.FILE, publishedKey));
        try {
            return owner.confirmed(() -> {
                var published = owner.current.entries().get(relative);
                return published != null
                        && publishedKey.equals(published.fileKey())
                        && original.id().equals(published.id())
                        && owner.contentMatches(relative, bytes);
            });
        } catch (RuntimeException failure) {
            return owner.uncertain(new IOException("Publication verification failed", failure));
        } finally {
            owner.identityOverrides.remove(relative);
        }
    }

    VfsResult write(Path path, long expectedRevision, byte[] bytes) throws IOException {
        owner.ensureOpen();
        Objects.requireNonNull(bytes);
        Path relative = owner.paths.relative(path);
        owner.refresh();
        VfsResult invalid = owner.validate(relative, expectedRevision, VfsEntryKind.FILE);
        if (invalid != null) return invalid;
        Path target = owner.paths.checked(relative, true);
        LocalVfsStaging temporary = new LocalVfsStaging(target, owner.staging, owner::degrade);
        boolean attempted = false;
        try {
            if (!temporary.prepare(target, bytes))
                return owner.result(VfsStatus.UNSUPPORTED, "Cannot preserve access attributes");
            owner.refresh();
            invalid = owner.validate(relative, expectedRevision, VfsEntryKind.FILE);
            if (invalid != null) return invalid;
            owner.paths.checked(relative, true);
            String stagedKey = temporary.key();
            attempted = true;
            Files.move(
                    temporary.path(),
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            owner.identityOverrides.put(
                    relative,
                    new IdentityOverride(
                            owner.current.entries().get(relative).id(),
                            VfsEntryKind.FILE,
                            stagedKey));
            try {
                return owner.confirmed(() -> owner.contentMatches(relative, bytes));
            } finally {
                owner.identityOverrides.clear();
            }
        } catch (AtomicMoveNotSupportedException unsupported) {
            return new VfsResult(
                    VfsStatus.UNSUPPORTED, owner.current, "Atomic replacement is not supported");
        } catch (IOException failure) {
            if (attempted) return owner.uncertain(failure);
            throw failure;
        } finally {
            temporary.close();
        }
    }

    VfsResult createGuarded(Path path, byte[] bytes, VfsGuardedWrite publisher) throws IOException {
        owner.ensureOpen();
        Objects.requireNonNull(bytes);
        Objects.requireNonNull(publisher);
        Path relative = owner.paths.relative(path);
        owner.refresh();
        if (owner.current.entries().containsKey(relative))
            return owner.result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        owner.paths.checked(relative, false);
        var publishedKey = publisher.publish(bytes.clone());
        if (publishedKey == null)
            return owner.uncertain(new IOException("Published identity is unavailable"));
        try {
            return owner.confirmed(() -> {
                var published = owner.current.entries().get(relative);
                return published != null
                        && publishedKey.equals(published.fileKey())
                        && owner.contentMatches(relative, bytes);
            });
        } catch (RuntimeException failure) {
            return owner.uncertain(new IOException("Publication verification failed", failure));
        }
    }

    VfsResult create(Path path, byte[] bytes) throws IOException {
        owner.ensureOpen();
        Objects.requireNonNull(bytes);
        Path relative = owner.paths.relative(path);
        owner.refresh();
        if (owner.current.entries().containsKey(relative))
            return owner.result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        Path target = owner.paths.checked(relative, false);
        boolean attempted = false;
        try {
            attempted = true;
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return owner.confirmed(() -> owner.contentMatches(relative, bytes));
        } catch (FileAlreadyExistsException exists) {
            return owner.result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        } catch (IOException failure) {
            if (attempted) return owner.uncertain(failure);
            throw failure;
        }
    }

    VfsResult createDirectory(Path path) throws IOException {
        owner.ensureOpen();
        Path relative = owner.paths.relative(path);
        owner.refresh();
        if (owner.current.entries().containsKey(relative)) {
            return owner.result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        }
        Path target = owner.paths.checked(relative, false);
        try {
            Files.createDirectory(target);
            return owner.confirmed(() -> {
                VfsEntry entry = owner.current.entries().get(relative);
                return entry != null && entry.kind() == VfsEntryKind.DIRECTORY;
            });
        } catch (FileAlreadyExistsException exists) {
            return owner.result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        } catch (IOException failure) {
            return owner.uncertain(failure);
        }
    }

    VfsResult moveGuarded(
            Path source, Path destination, long expectedRevision, VfsGuardedMove publisher)
            throws IOException {
        owner.ensureOpen();
        Objects.requireNonNull(publisher);
        Path from = owner.paths.relative(source), to = owner.paths.relative(destination);
        owner.refresh();
        VfsResult invalid = owner.validate(from, expectedRevision, VfsEntryKind.FILE);
        if (invalid != null) return invalid;
        if (owner.current.entries().containsKey(to))
            return owner.result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        owner.paths.checked(from, true);
        owner.paths.checked(to, false);
        var original = owner.current.entries().get(from);
        var expected = owner.scanned.get(from);
        var key = publisher.move();
        if (key == null || !key.equals(original.fileKey()))
            return owner.uncertain(new IOException("Moved identity is unavailable or changed"));
        owner.identityOverrides.put(
                to, new IdentityOverride(original.id(), VfsEntryKind.FILE, key));
        try {
            return owner.confirmed(() -> {
                var moved = owner.current.entries().get(to);
                return !owner.current.entries().containsKey(from)
                        && moved != null
                        && original.id().equals(moved.id())
                        && key.equals(moved.fileKey())
                        && LocalVfsScanner.same(expected, owner.scanned.get(to));
            });
        } catch (RuntimeException failure) {
            return owner.uncertain(new IOException("Move verification failed", failure));
        } finally {
            owner.identityOverrides.remove(to);
        }
    }

    VfsResult move(Path source, Path destination, long expectedRevision) throws IOException {
        owner.ensureOpen();
        Path from = owner.paths.relative(source), to = owner.paths.relative(destination);
        owner.refresh();
        VfsResult invalid = owner.validate(from, expectedRevision, null);
        if (invalid != null) return invalid;
        if (owner.current.entries().containsKey(to))
            return owner.result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        Path a = owner.paths.checked(from, true), b = owner.paths.checked(to, false);
        ScannedEntry expected = owner.scanned.get(from);
        try {
            Files.move(a, b);
            for (var entry : owner.current.entries().entrySet()) {
                if (entry.getKey().startsWith(from))
                    owner.identityOverrides.put(
                            to.resolve(from.relativize(entry.getKey())),
                            new IdentityOverride(
                                    entry.getValue().id(),
                                    entry.getValue().kind(),
                                    entry.getValue().fileKey()));
            }
            try {
                return owner.confirmed(() ->
                        !owner.current.entries().containsKey(from)
                                && LocalVfsScanner.same(expected, owner.scanned.get(to)));
            } finally {
                owner.identityOverrides.clear();
            }
        } catch (FileAlreadyExistsException exists) {
            return owner.result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        } catch (IOException failure) {
            return owner.uncertain(failure);
        }
    }

    VfsResult delete(Path path, long expectedRevision) throws IOException {
        owner.ensureOpen();
        Path relative = owner.paths.relative(path);
        owner.refresh();
        VfsResult invalid = owner.validate(relative, expectedRevision, null);
        if (invalid != null) return invalid;
        Path target = owner.paths.checked(relative, true);
        try {
            Files.delete(target);
            return owner.confirmed(() -> !owner.current.entries().containsKey(relative));
        } catch (IOException failure) {
            return owner.uncertain(failure);
        }
    }
}
