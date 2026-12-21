package p.vfs.impl;

import java.nio.file.Path;
import java.util.Map;

record CatalogVfsLoaded(
        Map<Path, CatalogVfsSource> sources,
        Map<Path, byte[]> contents,
        Map<Path, Integer> lengths) {}
