package io.github.gaboron.spwsmtcfix;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Recycling is limited to plugin-created temporary files and verified empty directories. */
final class OwnedTemporaryFiles {
    static void delete(Path target, Path allowedParent) throws IOException {
        Path absolute = target.toAbsolutePath().normalize();
        Path parent = allowedParent.toAbsolutePath().normalize();
        if (!absolute.getParent().equals(parent) || absolute.equals(absolute.getRoot()) || Files.isSymbolicLink(absolute)) {
            throw new IOException("拒绝清理未确认的临时路径：" + absolute);
        }
        if (!Files.exists(absolute, LinkOption.NOFOLLOW_LINKS)) return;
        Path resolved = absolute.toRealPath();
        Path resolvedParent = parent.toRealPath();
        if (!resolved.equals(resolvedParent.resolve(absolute.getFileName()))) {
            throw new IOException("保留指向预期目录以外的路径：" + absolute);
        }
        if (Files.isDirectory(absolute)) {
            try (var children = Files.list(absolute)) {
                if (children.findAny().isPresent()) throw new IOException("保留非空目录：" + absolute);
            }
        }
        if (!java.awt.Desktop.getDesktop().moveToTrash(absolute.toFile())) {
            throw new IOException("Cannot recycle " + absolute);
        }
    }
    private OwnedTemporaryFiles() {}
}
