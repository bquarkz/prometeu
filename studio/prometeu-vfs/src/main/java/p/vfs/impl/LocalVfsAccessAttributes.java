package p.vfs.impl;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;

final class LocalVfsAccessAttributes {
    static boolean copyAccessAttributes(Path source, Path target) {
        try {
            var sourcePosix =
                    Files.getFileAttributeView(
                            source, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            var targetPosix =
                    Files.getFileAttributeView(
                            target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (sourcePosix != null && targetPosix != null) {
                var original = sourcePosix.readAttributes();
                var staged = targetPosix.readAttributes();
                targetPosix.setPermissions(original.permissions());
                if (!original.owner().equals(staged.owner()))
                    targetPosix.setOwner(original.owner());
                if (!original.group().equals(staged.group()))
                    targetPosix.setGroup(original.group());
            }
            var sourceAcl =
                    Files.getFileAttributeView(
                            source, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            var targetAcl =
                    Files.getFileAttributeView(
                            target, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (sourceAcl != null && targetAcl != null) {
                if (!sourceAcl.getOwner().equals(targetAcl.getOwner()))
                    targetAcl.setOwner(sourceAcl.getOwner());
                targetAcl.setAcl(sourceAcl.getAcl());
            }
            var sourceDos =
                    Files.getFileAttributeView(
                            source, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            var targetDos =
                    Files.getFileAttributeView(
                            target, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (sourceDos != null && targetDos != null) {
                var flags = sourceDos.readAttributes();
                targetDos.setArchive(flags.isArchive());
                targetDos.setHidden(flags.isHidden());
                targetDos.setSystem(flags.isSystem());
                targetDos.setReadOnly(flags.isReadOnly());
            }
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException error) {
            return false;
        }
    }
}
