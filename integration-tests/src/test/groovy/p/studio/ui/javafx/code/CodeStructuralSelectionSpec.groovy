package p.studio.ui.javafx.code

import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.await
import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.fx

import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import javafx.scene.Node
import javafx.scene.Scene
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef
import p.studio.api.project.ProjectSourceReader
import p.studio.api.session.ProjectDocuments
import p.studio.api.session.ProjectHighlightContext
import p.studio.api.session.ProjectHighlightSource
import p.studio.api.session.ProjectHighlightSourceRole
import p.studio.api.session.ProjectHighlightView
import p.studio.integration.DesktopTestPlatform
import p.studio.language.api.LanguageCatalog
import p.studio.language.api.LanguageProvider
import p.studio.language.api.LexicalLanguage
import p.studio.language.api.StructuralSelectionLanguage
import p.studio.language.api.StructuralSelectionRange
import p.studio.language.api.StructureResult
import p.studio.language.api.StructureStatus
import p.studio.ui.javafx.appearance.AppearanceContext
import p.studio.ui.javafx.appearance.FontResources
import p.studio.ui.javafx.appearance.PresentationSettings
import p.studio.ui.javafx.i18n.Messages
import spock.lang.Requires
import spock.lang.Specification

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class CodeStructuralSelectionSpec extends Specification {
	def setupSpec() {
		DesktopTestPlatform.start()
	}

	def 'editor shortcuts restore an inverted selection and ignore an obsolete request'() {
		given:
		String text = 'oneTwo + thirdWord'
		def workers = Executors.newFixedThreadPool(2)
		def oldStarted = new CountDownLatch(1)
		def releaseOld = new CountDownLatch(1)
		def oldDone = new CountDownLatch(1)
		def oldWorker = new AtomicReference<Thread>()
		Executor executor = { Runnable action ->
			workers.execute {
				try {
					action.run()
				} finally {
					if (oldWorker.compareAndSet(Thread.currentThread(), null)) oldDone.countDown()
				}
			}
		}
		StructuralSelectionLanguage provider = { document, anchor, caret, cancelled ->
			assert document.text() == text
			if (caret == 1) {
				oldWorker.set(Thread.currentThread())
				oldStarted.countDown()
				assert releaseOld.await(10, TimeUnit.SECONDS)
				assert cancelled.getAsBoolean()
			}
			new StructureResult(StructureStatus.COMPLETE, [
				new StructuralSelectionRange(0, text.length())
			])
		}
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({} as Consumer), FontResources.load({} as Consumer), {} as Consumer)
			def workspace = new CodeWorkspace(appearance)
			appearance.attach(workspace)
			def stage = new Stage(scene: new Scene(workspace, 1100, 700))
			workspace.setLanguageCatalog(new LanguageCatalog([
				new LanguageProvider() {
					@Override
					String id() {
						'fixture'
					}

					@Override
					Optional<LexicalLanguage> lexical() {
						Optional.empty()
					}

					@Override
					Optional<StructuralSelectionLanguage> structuralSelection() {
						Optional.of(provider)
					}
				}
			]))
			workspace.configureHighlightContext(new InstalledContext(text))
			workspace.configureLanguagePresentation(executor)
			stage.show()
			def source = new ProjectSourceReader.Snapshot('fixture', 'fixture.pbs', ProjectSourceReader.Origin.SDK, 'fixture', text,
					new ProjectSourceReader.Format(false, ProjectSourceReader.LineEndings.LF, false, 'fixture', text.length()))
			workspace.installSourceDocument(CodeWorkspace.prepareSource(source, Optional.empty()), new CodeDocumentRef(CodeDocumentRef.Kind.INSTALLED, 'fixture'), [],
			new ProjectSourceReader.InstalledSource('fixture'))
			workspace.selectRestoredDocument('fixture')
			workspace.updateDocumentManualAccess(false)
			def editor = workspace.lookup('#code-editor-fixture')
			workspace.lookup('#code-show-right-bottom').selected = true
			[stage: stage, workspace: workspace, appearance: appearance, editor: editor]
		}

		when:
		fx {
			ui.editor.moveTo(1)
			key(ui.editor, KeyCode.UP)
		}
		assert oldStarted.await(10, TimeUnit.SECONDS)
		fx {
			ui.editor.selectRange(17, 15)
			key(ui.editor, KeyCode.UP)
			key(ui.editor, KeyCode.UP)
		}
		await { fx { ui.editor.anchor == 18 && ui.editor.caretPosition == 9 } }

		then:
		fx { ui.editor.selectedText == 'thirdWord' && !ui.editor.editable }

		when:
		releaseOld.countDown()
		assert oldDone.await(10, TimeUnit.SECONDS)

		then:
		fx { ui.editor.anchor == 18 && ui.editor.caretPosition == 9 }

		when:
		fx { key(ui.editor, KeyCode.DOWN) }

		then:
		fx {
			ui.editor.anchor == 18 && ui.editor.caretPosition == 14 && ui.editor.selectedText == 'Word'
		}

		when:
		fx { key(ui.editor, KeyCode.DOWN) }

		then:
		fx {
			ui.editor.anchor == 17 && ui.editor.caretPosition == 15 && ui.editor.text == text
		}

		when:
		fx {
			key(ui.workspace.lookup('#code-document-symbols-panel-query'), KeyCode.UP)
		}

		then:
		fx { ui.editor.anchor == 17 && ui.editor.caretPosition == 15 }

		cleanup:
		releaseOld?.countDown()
		if (ui != null) fx { ui.stage.hide(); ui.appearance.close() }
		workers?.shutdownNow()
	}

	private static void key(Node target, KeyCode code) {
		target.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', code, true, false, true, false))
	}

	private static class InstalledContext implements ProjectHighlightContext {
		final String text

		InstalledContext(String text) {
			this.text = text
		}

		@Override
		Optional<ProjectHighlightView> capture(ProjectDocuments.Document document, BooleanSupplier cancelled) {
			Optional.empty()
		}

		@Override
		Optional<ProjectHighlightView> captureInstalled(ProjectSourceReader.Request request, BooleanSupplier cancelled) {
			def source = new ProjectHighlightSource(Path.of('/fixture/fixture.pbs'), text, 'SDK',
					'fixture.pbs', 'fixture', true, 'fixture', [], ProjectHighlightSourceRole.SOURCE)
			Optional.of([
				target: { null },
				targetSource: { source },
				sources: { [source] }
			] as ProjectHighlightView)
		}

		@Override
		boolean isCurrent(ProjectHighlightView view) {
			true
		}

		@Override
		boolean isCurrentOnDisk(ProjectHighlightView view, BooleanSupplier cancelled) {
			true
		}

		@Override
		AutoCloseable observe(Runnable changed) {
			{} as AutoCloseable
		}

		@Override
		void close() {}
	}
}
