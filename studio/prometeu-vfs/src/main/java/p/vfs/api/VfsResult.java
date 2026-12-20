package p.vfs.api;

public record VfsResult(VfsStatus status, VfsSnapshot snapshot, String message) {}
