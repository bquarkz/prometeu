package p.studio.core.session;

import p.studio.document.impl.DefaultDocumentSession;
import p.vfs.impl.LocalVfs;

record ProjectDocumentOwned(
        DefaultDocumentSession documents,
        LocalVfs filesystem,
        p.studio.document.impl.TransactionalRecoveryStore recovery,
        p.studio.core.project.ProjectSourceFileReader files,
        String language)
        implements AutoCloseable {
    ProjectDocumentAdapter adapter(
            java.util.function.Supplier<p.studio.api.automation.ManualLease> manual,
            InstalledDocumentOrigins installed) {
        var adapter = new ProjectDocumentAdapter(documents, manual, installed);
        adapter.configureDraftPublication(recovery, files, language);
        adapter.onSessionClose(this::close);
        return adapter;
    }

    ProjectDocumentAdapter adapter(
            java.util.function.Supplier<p.studio.api.automation.ManualLease> manual,
            InstalledDocumentOrigins installed,
            p.studio.api.project.ProjectSourceReader reader) {
        var adapter = adapter(manual, installed);
        adapter.configureSourceReader(reader);
        return adapter;
    }

    @Override
    public void close() {
        try {
            documents.close();
        } finally {
            filesystem.close();
        }
    }
}
