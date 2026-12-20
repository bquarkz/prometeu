package p.vfs.api;

public record VfsEvent(VfsEventKind kind, VfsSnapshot snapshot, String detail) {}
