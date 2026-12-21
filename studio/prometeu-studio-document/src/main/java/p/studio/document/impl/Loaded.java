package p.studio.document.impl;

import p.vfs.api.VfsEntry;

record Loaded(VfsEntry entry, byte[] bytes) {}
