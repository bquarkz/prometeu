package p.vfs.impl;

import p.vfs.api.VfsEntryKind;

record ScannedEntry(VfsEntryKind kind, long size, long modified, String key, byte[] digest) {}
