package p.studio.ui.javafx.code

import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.await
import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.fx

import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import javafx.scene.Scene
import javafx.stage.Stage
import org.fxmisc.flowless.VirtualizedScrollPane
import p.studio.api.project.ProjectSourceReader
import p.studio.api.session.*
import p.studio.integration.DesktopTestPlatform
import p.studio.language.api.*
import p.studio.ui.javafx.appearance.*
import p.studio.ui.javafx.i18n.*
import spock.lang.*

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class CodeFoldingSpec extends Specification {
	def setupSpec() {
		DesktopTestPlatform.start()
	}

	def 'read-only folding follows the active #sourceKind revision and ignores a late analysis'() {
		given:
		def firstText = 'a\nb\nc\nd\n'
		def nextText = 'a\nchanged\nc\nd\n'
		def binding = UUID.randomUUID()
		def request = null
		if (sourceKind == 'installed') request = new ProjectSourceReader.InstalledSource('fixture')
		if (sourceKind in ['bound', 'consultation']) request = new ProjectSourceReader.FileEntry('fixture.txt')
		def path = sourceKind == 'draft' ? null : 'fixture.txt'
		def current = new AtomicReference(document(binding, path, 1, firstText))
		def oldStarted = new CountDownLatch(1)
		def releaseOld = new CountDownLatch(1)
		def oldPublished = new CountDownLatch(1)
		def submissions = new AtomicInteger()
		def showing = new AtomicBoolean(true)
		def workers = Executors.newFixedThreadPool(2)
		def executor = { Runnable action ->
			int ordinal = submissions.incrementAndGet()
			workers.execute {
				try {
					action.run()
				} finally {
					if (ordinal == 1) oldPublished.countDown()
				}
			}
		} as Executor
		def language = [
			id: { 'fixture' },
			lexical: { Optional.empty() },
			folding: {
				Optional.of({ source, cancelled ->
					boolean first = source.text() == firstText
					if (first) {
						oldStarted.countDown()
						assert releaseOld.await(10, TimeUnit.SECONDS)
					}
					new StructureResult(StructureStatus.COMPLETE,
							[
								new FoldingRegion(0, first ? firstText.length() : nextText.indexOf('\nc\n') + 1, Optional.of('body'))
							])
				} as FoldingLanguage)
			}
		] as LanguageProvider
		def context = new FixtureContext(current)
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({} as Consumer), FontResources.load({} as Consumer), {} as Consumer)
			def area = new StudioEditorArea(4)
			area.replaceText(firstText)
			area.moveTo(0)
			area.editable = false
			area.undoManager.forgetHistory()
			def stage = new Stage(scene: new Scene(new VirtualizedScrollPane(area), 500, 300))
			stage.show()
			def folding = new CodeFolding(area, appearance, {} as Runnable)
			def analysis = new CodeFoldingAnalysis({
				if (!showing.get()) return null
				new CodeFoldingAnalysis.Input(folding, request,
						sourceKind in ['installed', 'consultation'] ? null : current.get(), 'fixture',
						new StructureDocument(Path.of(path ?: ''), area.text, sourceKind == 'installed' ? 'SDK' : 'PROJECT', false), false)
			})
			analysis.executor(executor)
			analysis.catalog(new LanguageCatalog([language]))
			analysis.context(context)
			[area: area, stage: stage, folding: folding, analysis: analysis, appearance: appearance]
		}

		when:
		assert oldStarted.await(5, TimeUnit.SECONDS)
		fx {
			ui.analysis.edited(ui.folding)
			ui.area.replaceText(nextText)
			ui.area.moveTo(0)
			ui.area.undoManager.forgetHistory()
			current.set(document(binding, path, 2, nextText))
			ui.analysis.refresh()
		}
		await {
			fx {
				ui.folding.available() && ui.area.lookup('#code-fold-line-1') != null
			}
		}
		fx { ui.area.lookup('#code-fold-line-1').fire() }

		then:
		fx { ui.area.isFolded(1) && !ui.area.isFolded(2) }

		when:
		releaseOld.countDown()
		assert oldPublished.await(5, TimeUnit.SECONDS)
		fx {}

		then:
		fx { ui.area.isFolded(1) && !ui.area.isFolded(2) && ui.area.text == nextText }

		when:
		fx {
			showing.set(false)
			ui.analysis.refresh()
			showing.set(true)
			ui.analysis.refresh()
		}
		await { fx { ui.folding.available() } }

		then:
		fx { ui.area.isFolded(1) && !ui.area.isFolded(2) }


		when:
		fx {
			int destination = nextText.indexOf('changed')
			ui.area.revealFold(destination, destination)
			ui.area.moveTo(destination)
		}

		then:
		fx {
			!ui.area.isFolded(1) && ui.area.caretPosition == nextText.indexOf('changed')
					&& ui.area.text == nextText && !ui.area.undoManager.undoAvailable
		}

		cleanup:
		releaseOld.countDown()
		if (ui != null) fx {
			ui.analysis.close()
			ui.folding.close()
			ui.stage.close()
			ui.appearance.close()
		}
		workers.shutdownNow()

		where:
		sourceKind << [
			'bound',
			'draft',
			'installed',
			'consultation'
		]
	}

	private static ProjectDocuments.Document document(UUID binding, String path, int revision, String text) {
		new ProjectDocuments.Document('fixture', path, 'fixture', binding, revision, text, false, true)
	}

	private static class FixtureContext implements ProjectHighlightContext {
		final AtomicReference<ProjectDocuments.Document> current

		FixtureContext(AtomicReference<ProjectDocuments.Document> current) {
			this.current = current
		}

		Optional<ProjectHighlightView> capture(ProjectDocuments.Document document, java.util.function.BooleanSupplier cancelled) {
			view(document, document.text(), 'PROJECT')
		}

		@Override
		Optional<ProjectHighlightView> captureInstalled(ProjectSourceReader.Request request, java.util.function.BooleanSupplier cancelled) {
			def document = current.get()
			view(document, document.text().replace('\n', '\r\n'), 'SDK')
		}

		private static Optional<ProjectHighlightView> view(ProjectDocuments.Document document, String text, String origin) {
			def source = new ProjectHighlightSource(Path.of('/fixture/fixture.txt'), text, origin, 'fixture.txt', 'fixture', true, 'fixture', [], ProjectHighlightSourceRole.SOURCE)
			Optional.of([
				target: { document },
				targetSource: { source },
				sources: { [source] }
			] as ProjectHighlightView)
		}

		boolean isCurrent(ProjectHighlightView view) {
			view.target() == current.get()
		}

		AutoCloseable observe(Runnable listener) {
			{} as AutoCloseable
		}

		void close() {}
	}
}
