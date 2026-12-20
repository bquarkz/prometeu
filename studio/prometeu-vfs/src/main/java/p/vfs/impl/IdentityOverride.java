package p.vfs.impl;

import java.util.UUID;
import p.vfs.api.VfsEntryKind;

record IdentityOverride(UUID id, VfsEntryKind kind, String key) {}
