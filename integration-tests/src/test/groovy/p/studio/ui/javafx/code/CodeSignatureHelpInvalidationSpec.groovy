package p.studio.ui.javafx.code

import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.await
import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.fx

import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier
import javafx.collections.ListChangeListener
import javafx.scene.Scene
import javafx.scene.control.Tab
import javafx.scene.control.TabPane
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import org.fxmisc.richtext.CodeArea
import p.studio.api.session.*
import p.studio.integration.DesktopTestPlatform
import p.studio.language.api.*
import p.studio.ui.javafx.appearance.*
import p.studio.ui.javafx.i18n.*
import spock.lang.*

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class CodeSignatureHelpInvalidationSpec extends Specification {
	def setupSpec() {
		DesktopTestPlatform.start()
	}

	def 'late #blockedPhase success cannot replace signatures after changing #boundary'() {
		given:
		def workers = Executors.newFixedThreadPool(2)
		def jobs = new AtomicInteger()
		def calls = new AtomicInteger()
		def oldEntered = new CountDownLatch(1)
		def releaseOld = new CountDownLatch(1)
		def oldResultReady = new CountDownLatch(1)
		def oldWorkerFinished = new CountDownLatch(1)
		def oldCancellation = new AtomicReference<BooleanSupplier>()
		def publications = new LinkedBlockingQueue<List<String>>()
		def project = UUID.randomUUID()
		def currentDocument = new AtomicReference(document(project, 1, 'f(1)'))
		def otherDocument = document(project, 1, 'g(2)')
		def replacement = document(UUID.randomUUID(), 1, 'f(1)')
		def firstContext = new StableContext('first')
		def secondContext = new StableContext('replacement')
		def provider = [
			triggerCharacters: { Set.of('(') },
			retriggerCharacters: { Set.of(',') },
			resolve: { request, reason, cancelled ->
				boolean old = calls.getAndIncrement() == 0
				if (old) {
					oldCancellation.set(cancelled)
					if (blockedPhase == 'resolution') blockWithoutCancellation(oldEntered, releaseOld)
				}
				def source = request.sources().document()
				String label = old ? 'retired()' : "${source.moduleProject()}: ${source.text()} @ ${request.offsetUtf16()}"
				def candidate = new SignatureHelpCandidate(label, [], '')
				def result = new SignatureHelpResult([candidate], OptionalInt.empty(), 0, true, true)
				if (old && blockedPhase == 'resolution') oldResultReady.countDown()
				result
			},
			resolveDocumentation: { result, inputs, locale, cancelled ->
				def original = result.candidates().first()
				if (original.label() == 'retired()' && blockedPhase == 'documentation')
					blockWithoutCancellation(oldEntered, releaseOld)
				def documented = new SignatureHelpCandidate(original.label(), [], 'Resolved documentation')
				def response = new SignatureHelpResult([documented], OptionalInt.empty(), 0, true, true)
				if (original.label() == 'retired()' && blockedPhase == 'documentation') oldResultReady.countDown()
				response
			}
		] as SignatureHelpLanguage
		def language = [
			id: { 'fixture' },
			lexical: { Optional.empty() },
			signatureHelp: { Optional.of(provider) }
		] as LanguageProvider
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({} as java.util.function.Consumer), FontResources.load({} as java.util.function.Consumer), {} as java.util.function.Consumer)
			def editor = new CodeArea(currentDocument.get().text())
			def otherEditor = new CodeArea(otherDocument.text())
			def firstTab = new Tab('First', editor)
			def otherTab = new Tab('Other', otherEditor)
			def tabs = new TabPane(firstTab, otherTab)
			def stage = new Stage(scene: new Scene(tabs, 520, 360))
			def help = new CodeSignatureHelp(appearance)
			def first = new CodeHoverTarget(editor, {
				currentDocument.get()
			}, null, 'fixture', {
				true
			})
			def other = new CodeHoverTarget(otherEditor, {
				otherDocument
			}, null, 'fixture', {
				true
			})
			help.configure({ command ->
				boolean old = jobs.getAndIncrement() == 0
				workers.execute {
					try {
						command.run()
					} finally {
						if (old) oldWorkerFinished.countDown()
					}
				}
			} as Executor)
			help.catalog(new LanguageCatalog([language]))
			help.context(firstContext)
			help.activate(first)
			tabs.selectionModel.selectedItemProperty().addListener { observable, before, selected ->
				help.activate(selected == otherTab ? other : first)
			}
			help.@entries.children.addListener({ change ->
				publications.add(rows(help))
			} as ListChangeListener)
			stage.show()
			stage.toFront()
			stage.requestFocus()
			editor.requestFocus()
			editor.moveTo(2)
			[stage: stage, editor: editor, otherEditor: otherEditor, help: help, first: first,
				tabs: tabs, otherTab: otherTab, appearance: appearance]
		}
		await { fx { ui.stage.focused && ui.editor.focused } }

		when:
		fx { invoke(ui.editor) }
		assert oldEntered.await(5, TimeUnit.SECONDS)
		fx {
			switch (boundary) {
				case 'document':
					currentDocument.set(document(project, 2, 'g(1)'))
					ui.editor.replaceText('g(1)')
					ui.editor.moveTo(2)
					ui.help.changed(ui.first)
					break
				case 'caret':
					ui.editor.moveTo(3)
					break
				case 'tab':
					ui.tabs.selectionModel.select(ui.otherTab)
					ui.otherEditor.requestFocus()
					ui.otherEditor.moveTo(2)
					break
				case 'project':
					currentDocument.set(replacement)
					ui.help.context(secondContext)
					invoke(ui.editor)
					break
			}
		}
		if (boundary == 'tab') {
			await { fx { ui.otherEditor.focused } }
			fx { invoke(ui.otherEditor) }
		}
		def currentSource = [document: 'g(1)', caret: 'f(1)', tab: 'g(2)', project: 'f(1)'][boundary]
		def currentProject = boundary == 'project' ? 'replacement' : 'first'
		String expected = "${currentProject}: ${currentSource} @ ${boundary == 'caret' ? 3 : 2}\nResolved documentation"
		await { fx { ui.help.@popup.showing && rows(ui.help) == [expected] } }
		assert oldCancellation.get().getAsBoolean()
		releaseOld.countDown()
		assert oldResultReady.await(5, TimeUnit.SECONDS)
		// The worker dispatches its publication to JavaFX before returning from command.run().
		assert oldWorkerFinished.await(5, TimeUnit.SECONDS)

		then:
		fx { ui.help.@popup.showing && rows(ui.help) == [expected] }
		!publications.empty
		publications.every { it == [expected] }

		cleanup:
		releaseOld?.countDown()
		if (ui != null) fx {
			ui.help.close(); ui.stage.close(); ui.appearance.close()
		}
		workers?.shutdownNow()

		where:
		[boundary, blockedPhase] << [
			[
				'document',
				'caret',
				'tab',
				'project'
			],
			['resolution', 'documentation']
		].combinations()
	}

	private static void blockWithoutCancellation(CountDownLatch entered, CountDownLatch release) {
		entered.countDown()
		assert release.await(10, TimeUnit.SECONDS)
	}

	private static void invoke(CodeArea editor) {
		boolean mac = System.getProperty('os.name').toLowerCase(Locale.ROOT).contains('mac')
		editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.SPACE, true, !mac, false, mac))
	}

	private static List<String> rows(CodeSignatureHelp help) {
		help.@entries.children*.text
	}

	private static ProjectDocuments.Document document(UUID key, int revision, String text) {
		new ProjectDocuments.Document('one', 'main.pbs', 'fixture', key, revision, text, false, true)
	}

	private static class StableContext implements ProjectHighlightContext {
		final String moduleProject

		StableContext(String moduleProject) {
			this.moduleProject = moduleProject
		}

		Optional<ProjectHighlightView> capture(ProjectDocuments.Document document, BooleanSupplier cancelled) {
			def source = new ProjectHighlightSource(Path.of('/fixture/main.pbs'), document.text(), 'PROJECT', 'main.pbs', 'fixture', false, moduleProject, [], ProjectHighlightSourceRole.SOURCE)
			Optional.of([
				target: { document },
				targetSource: { source },
				sources: { [source] },
				projectInputs: { Optional.empty() },
				installedResources: { [] },
				dependencyIndices: { [] },
				availability: { new ProjectHighlightAvailability(false, [:], []) }
			] as ProjectHighlightView)
		}

		boolean isCurrent(ProjectHighlightView view) {
			true
		}

		boolean isCurrentOnDisk(ProjectHighlightView view, BooleanSupplier cancelled) {
			// Simulate a source provider that completes its work despite cancellation.
			true
		}

		AutoCloseable observe(Runnable listener) {
			{} as AutoCloseable
		}

		void close() {}
	}
}
