package p.studio.ui.javafx.code

import java.nio.file.Path
import java.util.function.BooleanSupplier
import p.studio.api.session.*

class HoverTestContext implements ProjectHighlightContext {
	volatile Runnable changed
	Optional<ProjectHighlightView> capture(ProjectDocuments.Document document, BooleanSupplier cancelled) {
		def source = new ProjectHighlightSource(Path.of('/fixture/main.pbs'), document.text(), 'PROJECT', 'main.pbs', 'fake', false, 'fixture', [], ProjectHighlightSourceRole.SOURCE)
		Optional.of([target: {
				document
			}, targetSource: {
				source
			}, sources: {
				[source]
			}] as ProjectHighlightView)
	}
	boolean isCurrent(ProjectHighlightView view) {
		true
	}
	boolean dependenciesCurrent(ProjectHighlightView view) {
		true
	}
	AutoCloseable observe(Runnable listener) {
		changed = listener; return {} as AutoCloseable
	}
	void close() {}
}
