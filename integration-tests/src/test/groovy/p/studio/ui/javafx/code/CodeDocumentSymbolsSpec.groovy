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
import javafx.scene.Scene
import javafx.scene.control.TreeView
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import javafx.stage.Window
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef
import p.studio.api.project.ProjectSourceReader
import p.studio.api.session.ProjectDocuments
import p.studio.api.session.ProjectHighlightContext
import p.studio.api.session.ProjectHighlightSource
import p.studio.api.session.ProjectHighlightSourceRole
import p.studio.api.session.ProjectHighlightView
import p.studio.integration.DesktopTestPlatform
import p.studio.language.api.DocumentSymbol
import p.studio.language.api.DocumentSymbolsLanguage
import p.studio.language.api.LanguageCatalog
import p.studio.language.api.LanguageProvider
import p.studio.language.api.LexicalLanguage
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
class CodeDocumentSymbolsSpec extends Specification {
	def setupSpec() {
		DesktopTestPlatform.start()
	}

	def 'lower right and picker stay current and navigate without write authority'() {
		given:
		def executor = Executors.newFixedThreadPool(2)
		def firstStarted = new CountDownLatch(1)
		def releaseFirst = new CountDownLatch(1)
		def firstDone = new CountDownLatch(1)
		def firstWorker = new AtomicReference<Thread>()
		Executor worker = { Runnable task ->
			executor.execute {
				try {
					task.run()
				} finally {
					if (firstWorker.compareAndSet(Thread.currentThread(), null)) firstDone.countDown()
				}
			}
		}
		DocumentSymbolsLanguage provider = { document, cancelled ->
			assert document.moduleSurface()
			assert document.text().startsWith('Box\n')
			boolean first = document.path().endsWith('first.pbs')
			if (first) {
				firstWorker.set(Thread.currentThread())
				firstStarted.countDown()
				assert releaseFirst.await(10, TimeUnit.SECONDS)
				// Return a valid old tree even after the UI cancels this request.
				assert cancelled.getAsBoolean()
			}
			String name = first ? 'obsolete' : 'target'
			def method = new DocumentSymbol(name, 'METHOD', '(one: int, two: int) -> int', 4, 4 + name.length(), 4, 4 + name.length(), [], false)
			int fieldStart = document.text().indexOf('value')
			def field = new DocumentSymbol('value', 'FIELD', 'int', fieldStart, fieldStart + 5, fieldStart, fieldStart + 5, [], true)
			def owner = new DocumentSymbol('Box', "STRUCT", '', 0, document.text().length(), 0, 3, [method, field], false)
			new StructureResult(StructureStatus.COMPLETE, [owner])
		}
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({} as Consumer), FontResources.load({} as Consumer), {} as Consumer)
			def workspace = new CodeWorkspace(appearance)
			appearance.attach(workspace)
			def stage = new Stage(scene: new Scene(workspace, 1100, 700))
			workspace.configureSymbolNavigation(stage, appearance::child)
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
					Optional<DocumentSymbolsLanguage> documentSymbols() {
						Optional.of(provider)
					}
				}
			]))
			workspace.configureHighlightContext(new InstalledContext())
			workspace.configureLanguagePresentation(worker)
			stage.show()
			openInstalled(workspace, 'first', 'Box\r\nobsolete\r\nvalue')
			workspace.lookup('#code-show-right-bottom').selected = true
			[stage: stage, workspace: workspace, appearance: appearance]
		}

		when:
		assert firstStarted.await(5, TimeUnit.SECONDS)
		fx {
			openInstalled(ui.workspace, 'second', 'Box\r\ntarget\r\nvalue')
		}
		await {
			fx {
				memberName(ui.workspace.lookup('#code-document-symbols-panel-tree')) == 'target'
			}
		}
		releaseFirst.countDown()
		assert firstDone.await(5, TimeUnit.SECONDS)
		fx {}
		fx {}

		then:
		fx {
			def tree = ui.workspace.lookup('#code-document-symbols-panel-tree')
			def cells = tree.lookupAll('.tree-cell').findAll { it.item != null }
			def field = cells.find { it.item.name() == 'value' }
			def method = cells.find { it.item.name() == 'target' }
			def owner = cells.find { it.item.name() == 'Box' }
			memberName(tree) == 'target' && ui.workspace.lookup('#code-right-bottom') != null &&
					field != null && method != null && owner != null &&
					field.graphic.children.collect {
						it.text
					} == ['field', 'mut', 'value: int'] &&
					method.graphic.children.collect {
						it.text
					} == [
						'method',
						'target (one: int, two: int) -> int'
					] &&
					owner.graphic.children.collect { it.text } == ['struct', 'Box']
		}

		when:
		fx {
			var workspace = ui.workspace
			workspace.updateDocumentManualAccess(false)
		}
		await {
			fx {
				memberName(ui.workspace.lookup('#code-document-symbols-panel-tree')) == 'target'
			}
		}
		fx {
			ui.workspace.lookup('#code-structure-menu').items.find {
				it.id == 'code-structure-fileSymbols'
			}.fire()
		}
		await { fx { memberName(pickerTree()) == 'target' } }
		fx {
			def tree = pickerTree()
			tree.scene.lookup('#code-document-symbols-picker-query').text = 'target'
			tree.selectionModel.select(tree.root.children[0].children[0])
			tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
		}

		then:
		fx {
			def editor = ui.workspace.lookup('#code-editor-second')
			editor.selectedText == 'target' && editor.text == 'Box\ntarget\nvalue' && !editor.editable
		}

		when:
		fx {
			assert ui.workspace.@canvas.navigation().canBackProperty().get()
			ui.workspace.@canvas.navigation().back()
		}

		then:
		fx {
			def editor = ui.workspace.lookup('#code-editor-second')
			editor.caretPosition == 0 && !editor.editable
		}

		when:
		fx {
			assert ui.workspace.@canvas.navigation().canForwardProperty().get()
			ui.workspace.@canvas.navigation().forward()
		}

		then:
		fx { ui.workspace.lookup('#code-editor-second').selectedText == 'target' }

		cleanup:
		releaseFirst?.countDown()
		if (ui != null) fx { ui.stage.hide(); ui.appearance.close() }
		executor?.shutdownNow()
	}

	private static void openInstalled(CodeWorkspace workspace, String id, String text) {
		def source = new ProjectSourceReader.Snapshot(id, id + '.pbs', ProjectSourceReader.Origin.SDK, 'fixture', text,
				new ProjectSourceReader.Format(false, ProjectSourceReader.LineEndings.CRLF, false, 'fixture', text.length()))
		workspace.installSourceDocument(CodeWorkspace.prepareSource(source, Optional.empty()), new CodeDocumentRef(CodeDocumentRef.Kind.INSTALLED, id), [],
		new ProjectSourceReader.InstalledSource(id))
		workspace.selectRestoredDocument(id)
	}

	private static class InstalledContext implements ProjectHighlightContext {
		@Override
		Optional<ProjectHighlightView> capture(ProjectDocuments.Document document, BooleanSupplier cancelled) {
			Optional.empty()
		}

		@Override
		Optional<ProjectHighlightView> captureInstalled(ProjectSourceReader.Request request, BooleanSupplier cancelled) {
			def id = request.sourceId()
			String text = id == 'first' ? 'Box\r\nobsolete\r\nvalue' : 'Box\r\ntarget\r\nvalue'
			def source = new ProjectHighlightSource(Path.of('/fixture', id + '.pbs'), text, 'SDK',
					id + '.pbs', 'fixture', true, 'fixture', [], ProjectHighlightSourceRole.MODULE_SURFACE)
			def view = [
				target: { null },
				targetSource: { source },
				sources: { [source] }
			] as ProjectHighlightView
			Optional.of(view)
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


	private static String memberName(TreeView tree) {
		tree?.root?.children?.find {
			true
		}?.children?.find {
			true
		}?.value?.name()
	}

	private static TreeView pickerTree() {
		Window.windows.findResult { window ->
			window.showing ? window.scene?.lookup('#code-document-symbols-picker-tree') : null
		} as TreeView
	}
}
