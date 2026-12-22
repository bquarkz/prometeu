package p.studio.ui.javafx.code

import java.nio.file.Files
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicReference
import javafx.application.Platform
import javafx.scene.Scene
import javafx.scene.control.Button
import javafx.scene.control.ContextMenu
import javafx.scene.control.Label
import javafx.scene.control.TextField
import javafx.scene.input.ContextMenuEvent
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import javafx.stage.Window
import p.studio.api.project.ProjectSourceReader
import p.studio.api.session.*
import p.studio.integration.DesktopTestPlatform
import p.studio.ui.javafx.appearance.*
import p.studio.ui.javafx.i18n.*
import spock.lang.Requires
import spock.lang.Specification

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class SemanticRenameUiSpec extends Specification {
	def 'F2 starts a captured rename and control transfer cancels its late result'() {
		given:
		DesktopTestPlatform.start()
		def entered = new CountDownLatch(1)
		def release = new CountDownLatch(1)
		def observed = new AtomicReference<Boolean>()
		def candidate = [label: {
				'main.pbs:1'
			}, placeholder: {
				'old'
			}] as SemanticRenameCandidate
		def service = Stub(ProjectSemanticRename) {
			identify(_, _, _) >> { document, position, cancelled ->
				entered.countDown()
				release.await(10, TimeUnit.SECONDS)
				observed.set(cancelled.getAsBoolean())
				new SemanticRenameIdentification(SemanticRenameStatus.READY, '', [candidate])
			}
		}
		def state = new ProjectDocuments.Document('main', 'main.pbs', 'pbs', UUID.randomUUID(), 1, 'old', false, true)
		def binding = Stub(ProjectDocuments.Editor) {
			snapshot() >> state
		}
		def documents = Stub(ProjectDocuments) {
			supportsWorkspaceEdits() >> true
			semanticRename() >> Optional.of(service)
		}
		def executor = Executors.newSingleThreadExecutor()
		def fixture = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH),
					Messages.load({
						throw new AssertionError(it)
					}), FontResources.load({
						throw new AssertionError(it)
					}), { })
			def canvas = new CodeDocuments(appearance, new Label(), new Label(), { })
			def stage = new Stage()
			stage.scene = new Scene(canvas, 800, 600)
			stage.show()
			canvas.configureEditing(executor, stage, { null }, { })
			canvas.configureLanguagePresentation(executor, {
				Stub(ProjectLanguageService)
			})
			canvas.configureWorkspaceEdits(documents, { })
			canvas.install(new CodeDocuments.Document('main', 'main.pbs', null, 'pbs', 'old', false, ProjectSourceReader.Origin.PROJECT),
					null, [], false, new ProjectSourceReader.FileEntry('main.pbs'), null, {
						binding
					})
			canvas.showOpenDocuments()
			canvas.setLanguageVisible(true)
			[canvas: canvas, stage: stage, appearance: appearance]
		}

		when:
		fx {
			def area = fixture.stage.scene.lookup('#code-editor-main')
			area.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.F2, false, false, false, false))
		}
		assert entered.await(10, TimeUnit.SECONDS)
		fx { fixture.canvas.updateManualAccess(false) }
		fx { fixture.canvas.updateManualAccess(true) }
		release.countDown()
		def until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
		while (observed.get() == null && System.nanoTime() <until) Thread.sleep(10)
		executor.submit({} as Runnable).get(10, TimeUnit.SECONDS)

		then:
		observed.get() == true
		fx {
			!Window.windows.any {
				it.showing && it.scene?.lookup('#code-rename-name-dialog') != null
			}
		}

		cleanup:
		release?.countDown()
		if (fixture) fx { fixture.stage.close(); fixture.appearance.close() }
		executor?.shutdownNow()
	}

	def 'F2 checks the selected occurrence'() {
		given:
		DesktopTestPlatform.start()
		def candidate = [label: {
				'main.pbs:1'
			}, placeholder: {
				'old'
			}] as SemanticRenameCandidate
		def service = Stub(ProjectSemanticRename) {
			identify(_, _, _) >> new SemanticRenameIdentification(SemanticRenameStatus.READY, '', [candidate], 0, 3)
		}
		def state = new ProjectDocuments.Document('main', 'main.pbs', 'pbs', UUID.randomUUID(), 1, 'old other', false, true)
		def binding = Stub(ProjectDocuments.Editor) {
			snapshot() >> state
		}
		def documents = Stub(ProjectDocuments) {
			supportsWorkspaceEdits() >> true
			semanticRename() >> Optional.of(service)
		}
		def executor = Executors.newSingleThreadExecutor()
		def fixture = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH),
					Messages.load({
						throw new AssertionError(it)
					}), FontResources.load({
						throw new AssertionError(it)
					}), { })
			def canvas = new CodeDocuments(appearance, new Label(), new Label(), { })
			def stage = new Stage()
			stage.scene = new Scene(canvas, 800, 600)
			stage.show()
			canvas.configureEditing(executor, stage, { null }, { })
			canvas.configureLanguagePresentation(executor, {
				Stub(ProjectLanguageService)
			})
			canvas.configureWorkspaceEdits(documents, { })
			canvas.install(new CodeDocuments.Document('main', 'main.pbs', null, 'pbs', 'old other', false, ProjectSourceReader.Origin.PROJECT),
					null, [], false, new ProjectSourceReader.FileEntry('main.pbs'), null, {
						binding
					})
			canvas.showOpenDocuments()
			canvas.setLanguageVisible(true)
			[canvas: canvas, stage: stage, appearance: appearance]
		}


		when:
		[2, 9].each { end ->
			fx {
				def area = fixture.stage.scene.lookup('#code-editor-main')
				area.selectRange(0, end)
				area.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.F2, false, false, false, false))
			}
			executor.submit({} as Runnable).get(10, TimeUnit.SECONDS)
			fx { }
			assert fx { dialog('#code-rename-name-dialog') == null }
		}
		fx {
			def area = fixture.stage.scene.lookup('#code-editor-main')
			area.selectRange(0, 3)
			area.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.F2, false, false, false, false))
		}

		then:
		awaitFx { dialog('#code-rename-name-dialog') != null }

		cleanup:
		if (fixture) fx {
			Window.windows.findAll {
				it.showing && it != fixture.stage
			}.each {
				it.hide()
			}
			fixture.stage.close()
			fixture.appearance.close()
		}
		executor?.shutdownNow()
	}

	def 'uncertain rename publication reports possible changes in visible status'() {
		given:
		DesktopTestPlatform.start()
		def state = new ProjectDocuments.Document('main', 'main.pbs', 'pbs', UUID.randomUUID(), 1, 'old', false, true)
		def binding = Stub(ProjectDocuments.Editor) { snapshot() >> state }
		def edit = new ProjectDocuments.WorkspaceTextEdit(0, 3, 'new')
		def preview = Stub(ProjectDocuments.WorkspaceEditPreview) {
			files() >> [
				new ProjectDocuments.WorkspaceFileEdit('main.pbs', 'old', [edit])
			]
		}
		def candidate = [label: {
				'main.pbs:1'
			}, placeholder: {
				'old'
			}] as SemanticRenameCandidate
		def service = Stub(ProjectSemanticRename) {
			identify(_, _, _) >> new SemanticRenameIdentification(SemanticRenameStatus.READY, '', [candidate])
			analyze(_, _, _) >> new SemanticRenameReview(SemanticRenameStatus.READY, '', preview)
			apply(_, _) >> new ProjectDocuments.WorkspaceEditResult(ProjectDocuments.WorkspaceEditStatus.UNCERTAIN, 'detail', [])
		}
		def documents = Stub(ProjectDocuments) {
			supportsWorkspaceEdits() >> true
			semanticRename() >> Optional.of(service)
		}
		def executor = Executors.newSingleThreadExecutor()
		def fixture = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH),
					Messages.load({
						throw new AssertionError(it)
					}), FontResources.load({
						throw new AssertionError(it)
					}), { })
			def canvas = new CodeDocuments(appearance, new Label(), new Label(), { })
			def stage = new Stage(scene: new Scene(canvas, 800, 600))
			stage.show()
			canvas.configureEditing(executor, stage, { null }, { })
			canvas.configureLanguagePresentation(executor, {
				Stub(ProjectLanguageService)
			})
			canvas.configureWorkspaceEdits(documents, { })
			canvas.install(new CodeDocuments.Document('main', 'main.pbs', null, 'pbs', 'old', false, ProjectSourceReader.Origin.PROJECT),
					null, [], false, new ProjectSourceReader.FileEntry('main.pbs'), null, {
						binding
					})
			canvas.showOpenDocuments()
			canvas.setLanguageVisible(true)
			[stage: stage, appearance: appearance]
		}

		when:
		fx {
			def area = fixture.stage.scene.lookup('#code-editor-main')
			area.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.F2, false, false, false, false))
		}
		awaitFx { dialog('#code-rename-name-dialog') != null }
		fx {
			def pane = dialog('#code-rename-name-dialog')
			((TextField) pane.lookup('.text-field')).text = 'new'
			((Button) pane.lookup('#code-rename-review')).fire()
		}
		awaitFx { dialog('#code-rename-preview-dialog') != null }
		fx {
			((Button) dialog('#code-rename-preview-dialog').lookup('#code-rename-apply')).fire()
		}

		then:
		awaitFx {
			fixture.stage.scene.lookup('#code-document-access').text.contains('Changes may have occurred. Check the affected documents before continuing.')
		}

		cleanup:
		if (fixture) fx {
			Window.windows.findAll {
				it.showing && it != fixture.stage
			}.each {
				it.hide()
			}
			fixture.stage.close()
			fixture.appearance.close()
		}
		executor?.shutdownNow()
	}

	def 'context menu requires preview before applying rename'() {
		given:
		DesktopTestPlatform.start()
		def closedFile = Files.createTempFile('rename-closed-', '.pbs')
		Files.writeString(closedFile, 'old')
		def identity = UUID.randomUUID()
		def before = new ProjectDocuments.Document('main', 'main.pbs', 'pbs', identity, 1, 'old', false, true)
		def after = new ProjectDocuments.Document('main', 'main.pbs', 'pbs', identity, 2, 'new', true, true)
		def undone = new ProjectDocuments.Document('main', 'main.pbs', 'pbs', identity, 3, 'old', true, true)
		def redone = new ProjectDocuments.Document('main', 'main.pbs', 'pbs', identity, 4, 'new', true, true)
		def state = new AtomicReference(before)
		def binding = Stub(ProjectDocuments.Editor) {
			snapshot() >> {
				state.get()
			}
		}
		def closedBefore = new ProjectDocuments.Document('closed', 'closed.pbs', 'pbs', UUID.randomUUID(), 1, 'old', false, true)
		def closedAfter = new ProjectDocuments.Document('closed', 'closed.pbs', 'pbs', closedBefore.binding(), 2, 'new', true, true)
		def closedUndone = new ProjectDocuments.Document('closed', 'closed.pbs', 'pbs', closedBefore.binding(), 3, 'old', false, true)
		def closedRedone = new ProjectDocuments.Document('closed', 'closed.pbs', 'pbs', closedBefore.binding(), 4, 'new', true, true)
		def closedState = new AtomicReference(closedBefore)
		def closedBinding = Stub(ProjectDocuments.Editor) {
			snapshot() >> { closedState.get() }
			save(_, _, _) >> {
				Files.writeString(closedFile, closedState.get().text())
				closedState.set(new ProjectDocuments.Document('closed', 'closed.pbs', 'pbs', closedBefore.binding(), 5, 'new', false, true))
				new ProjectDocuments.SaveResult(ProjectDocuments.SaveStatus.SAVED, '')
			}
		}
		def source = new ProjectSourceReader.Snapshot('closed', 'closed.pbs', ProjectSourceReader.Origin.PROJECT,
				'pbs', 'old', new ProjectSourceReader.Format(false, ProjectSourceReader.LineEndings.NONE, false, '', 3))
		def edit = new ProjectDocuments.WorkspaceTextEdit(0, 3, 'new')
		def preview = Stub(ProjectDocuments.WorkspaceEditPreview) {
			files() >> [
				new ProjectDocuments.WorkspaceFileEdit('main.pbs', 'old', [edit]),
				new ProjectDocuments.WorkspaceFileEdit(closedFile.toString(), 'old', [edit])
			]
		}
		def candidate = [label: {
				'main.pbs:1'
			}, placeholder: {
				'old'
			}] as SemanticRenameCandidate
		def other = [label: {
				'other.pbs:2'
			}, placeholder: {
				'old'
			}] as SemanticRenameCandidate
		def uncertainReplay = new AtomicReference(false)
		def selected = new AtomicReference()
		def applied = new CountDownLatch(1)
		def service = Stub(ProjectSemanticRename) {
			identify(_, _, _) >> new SemanticRenameIdentification(SemanticRenameStatus.READY, '', [candidate, other])
			analyze(_, _, _) >> { choice, name, cancelled ->
				selected.set(choice)
				new SemanticRenameReview(SemanticRenameStatus.READY, '', preview)
			}
			history(_) >> {
				Optional.of(new SemanticRenameHistory('rename-1', [
					state.get(),
					closedState.get()
				]))
			}
			historyAction(_, _) >> SemanticRenameHistoryAction.SHARED
			undo(_) >> {
				if (uncertainReplay.get()) return new ProjectDocuments.WorkspaceEditResult(
					ProjectDocuments.WorkspaceEditStatus.UNCERTAIN, 'detail', [])
				closedState.set(closedUndone)
				state.set(undone)
				new ProjectDocuments.WorkspaceEditResult(ProjectDocuments.WorkspaceEditStatus.APPLIED, '',
						[
							new ProjectDocuments.AppliedWorkspaceFile(binding, after, undone,
							[
								new ProjectDocuments.WorkspaceTextEdit(0, 3, 'old')
							], null),
							new ProjectDocuments.AppliedWorkspaceFile(closedBinding, closedAfter, closedUndone, [
								new ProjectDocuments.WorkspaceTextEdit(0, 3, 'old')
							], source)
						])
			}
			redo(_) >> {
				closedState.set(closedRedone)
				state.set(redone)
				new ProjectDocuments.WorkspaceEditResult(ProjectDocuments.WorkspaceEditStatus.APPLIED, '',
						[
							new ProjectDocuments.AppliedWorkspaceFile(binding, undone, redone, [edit], null),
							new ProjectDocuments.AppliedWorkspaceFile(closedBinding, closedUndone, closedRedone, [edit], source)
						])
			}
			apply(_, _) >> {
				closedState.set(closedAfter)
				state.set(after)
				applied.countDown()
				new ProjectDocuments.WorkspaceEditResult(ProjectDocuments.WorkspaceEditStatus.APPLIED, '',
						[
							new ProjectDocuments.AppliedWorkspaceFile(binding, before, after, [edit], null),
							new ProjectDocuments.AppliedWorkspaceFile(closedBinding, closedBefore, closedAfter, [edit], source)
						])
			}
		}
		def documents = Stub(ProjectDocuments) {
			supportsWorkspaceEdits() >> true
			semanticRename() >> Optional.of(service)
		}
		def executor = Executors.newSingleThreadExecutor()
		def fixture = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH),
					Messages.load({
						throw new AssertionError(it)
					}), FontResources.load({
						throw new AssertionError(it)
					}), { })
			def canvas = new CodeDocuments(appearance, new Label(), new Label(), { })
			def stage = new Stage(scene: new Scene(canvas, 800, 600))
			stage.show()
			canvas.configureEditing(executor, stage, { null }, { })
			canvas.configureLanguagePresentation(executor, {
				Stub(ProjectLanguageService)
			})
			canvas.configureWorkspaceEdits(documents, { })
			canvas.install(new CodeDocuments.Document('main', 'main.pbs', null, 'pbs', 'old', false, ProjectSourceReader.Origin.PROJECT),
					null, [], false, new ProjectSourceReader.FileEntry('main.pbs'), null, {
						binding
					})
			canvas.showOpenDocuments()
			canvas.setLanguageVisible(true)
			[canvas: canvas, stage: stage, appearance: appearance]
		}

		when:
		fx {
			def area = fixture.stage.scene.lookup('#code-editor-main')
			area.fireEvent(new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED,
					2, 2, fixture.stage.x + 20, fixture.stage.y + 20, true, null))
			def menu = Window.windows.find {
				it instanceof ContextMenu && it.showing && it.items.any { item ->
					item.id == 'code-rename-context'
				}
			}
			assert menu != null
			menu.items.find { it.id == 'code-rename-context' }.fire()
		}
		awaitFx { dialog('#code-rename-choices-dialog') != null }
		fx {
			def pane = dialog('#code-rename-choices-dialog')
			def button = pane.buttonTypes.find { it.text == 'other.pbs:2' }
			((Button) pane.lookupButton(button)).fire()
		}
		awaitFx { dialog('#code-rename-name-dialog') != null }
		fx {
			def pane = dialog('#code-rename-name-dialog')
			((TextField) pane.lookup('.text-field')).text = 'new'
			((Button) pane.lookup('#code-rename-review')).fire()
		}
		awaitFx { dialog('#code-rename-preview-dialog') != null }

		then:
		applied.count == 1
		Files.readString(closedFile) == 'old'
		selected.get().is(other)
		fx { fixture.stage.scene.lookup('#code-editor-main').text == 'old' }

		when:
		fx {
			((Button) dialog('#code-rename-preview-dialog').lookup('#code-rename-apply')).fire()
		}
		assert applied.await(10, TimeUnit.SECONDS)
		awaitFx {
			fixture.stage.scene.lookup('#code-editor-main').text == 'new'
		}

		then:
		Files.readString(closedFile) == 'old'
		fx {
			fixture.stage.scene.lookup('#code-editor-main').undoManager.undoAvailable
		}
		fx {
			fixture.stage.scene.lookup('#code-document-tabs').tabs.size() == 2
		}

		when:
		fx {
			def area = fixture.stage.scene.lookup('#code-editor-main')
			area.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.Z, false, false, false, true))
		}
		awaitFx {
			fixture.stage.scene.lookup('#code-editor-main').text == 'old'
		}
		assert Files.readString(closedFile) == 'old'
		fx {
			def area = fixture.stage.scene.lookup('#code-editor-main')
			area.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.Z, true, false, false, true))
		}
		awaitFx {
			fixture.stage.scene.lookup('#code-editor-main').text == 'new'
		}

		then:
		state.get() == redone
		Files.readString(closedFile) == 'old'

		when: 'the newly opened document is saved'
		fx {
			def tabs = fixture.stage.scene.lookup('#code-document-tabs')
			tabs.selectionModel.select(1)
			fixture.canvas.saveActive()
		}
		awaitFx { Files.readString(closedFile) == 'new' }

		then:
		!closedState.get().dirty()

		when: 'an undo has an uncertain publication result'
		fx {
			fixture.stage.scene.lookup('#code-document-tabs').selectionModel.select(0)
		}

		uncertainReplay.set(true)
		fx {
			def area = fixture.stage.scene.lookup('#code-editor-main')
			area.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.Z, false, false, false, true))
		}

		then:
		awaitFx {
			fixture.stage.scene.lookup('#code-document-access').text.contains('Changes may have occurred. Check the affected documents before continuing.')
		}

		cleanup:
		if (fixture) fx { fixture.stage.close(); fixture.appearance.close() }
		executor?.shutdownNow()
		if (closedFile) Files.deleteIfExists(closedFile)
	}

	def 'out of order rename markers cannot replay native history'() {
		given:
		DesktopTestPlatform.start()
		def closed = Files.createTempFile('rename-order-', '.pbs')
		Files.writeString(closed, 'new-a')
		def states = ['x', 'y'].collectEntries { id ->
			[(id): new ProjectDocuments.Document(id, "${id}.pbs", 'pbs', UUID.randomUUID(), 1, "old-${id}", false, true)]
		}
		def bindings = states.collectEntries { id, state ->
			[(id): Stub(ProjectDocuments.Editor) { snapshot() >> state }]
		}
		def language = Stub(ProjectLanguageService)
		def top = new AtomicReference('b')
		def service = Stub(ProjectSemanticRename) {
			history(_) >> {
				Optional.of(new SemanticRenameHistory(top.get(), []))
			}
			historyAction(_, _) >> SemanticRenameHistoryAction.NATIVE
		}
		def documents = Stub(ProjectDocuments) {
			supportsWorkspaceEdits() >> true
			semanticRename() >> Optional.of(service)
		}
		def executor = Executors.newSingleThreadExecutor()
		def fixture = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH),
					Messages.load({
						throw new AssertionError(it)
					}), FontResources.load({
						throw new AssertionError(it)
					}), { })
			def canvas = new CodeDocuments(appearance, new Label(), new Label(), { })
			def stage = new Stage(scene: new Scene(canvas, 800, 600))
			stage.show()
			canvas.configureEditing(executor, stage, { null }, { })
			canvas.configureLanguagePresentation(executor, { language })
			canvas.configureWorkspaceEdits(documents, { })
			states.each { id, state ->
				def binding = bindings[id]
				canvas.install(new CodeDocuments.Document(id, "${id}.pbs", null, 'pbs', state.text(), false, ProjectSourceReader.Origin.PROJECT),
						null, [], false, new ProjectSourceReader.FileEntry("${id}.pbs"), null, {
							binding
						})
			}
			canvas.showOpenDocuments()
			def editorsField = CodeDocuments.getDeclaredField('editors')
			editorsField.accessible = true
			def editors = editorsField.get(canvas)
			def markersField = CodeDocuments.getDeclaredField('semanticHistoryChanges')
			markersField.accessible = true
			def markers = markersField.get(canvas)
			def areas = [:]
			editors.each { id, editor ->
				def areaField = editor.class.getDeclaredField('area')
				areaField.accessible = true
				def area = areaField.get(editor)
				def rendering = editor.class.getDeclaredField('rendering')
				rendering.accessible = true
				rendering.setBoolean(editor, true)
				area.undoManager.preventMerge()
				area.replaceText("new-${id}")
				rendering.setBoolean(editor, false)
				area.undoManager.preventMerge()
				markers[id == 'x' ? 'a' : 'b'] = [(editor): area.undoManager.nextUndo]
				areas[id] = area
			}
			[canvas: canvas, stage: stage, appearance: appearance, areas: areas, editors: editors]
		}

		when: 'the older command is the next native undo'
		fx {
			fixture.stage.scene.lookup('#code-document-tabs').selectionModel.select(0)
			def area = fixture.areas.x
			area.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.Z, false, false, false, true))
		}

		then:
		fx {
			fixture.areas.x.text == 'new-x' && fixture.areas.y.text == 'new-y'
		}
		Files.readAllBytes(closed) == 'new-a'.bytes

		when: 'both commands have been undone and the newer redo is out of order'
		fx {
			fixture.editors.each { id, editor ->
				def rendering = editor.class.getDeclaredField('rendering')
				rendering.accessible = true
				rendering.setBoolean(editor, true)
				fixture.areas[id].undoManager.undo()
				rendering.setBoolean(editor, false)
			}
			Files.writeString(closed, 'old-a')
			top.set('a')
			fixture.stage.scene.lookup('#code-document-tabs').selectionModel.select(1)
			fixture.areas.y.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.Z, true, false, false, true))
		}

		then:
		fx {
			fixture.areas.x.text == 'old-x' && fixture.areas.y.text == 'old-y'
		}
		Files.readAllBytes(closed) == 'old-a'.bytes

		cleanup:
		if (fixture) fx { fixture.stage.close(); fixture.appearance.close() }
		executor?.shutdownNow()
		if (closed) Files.deleteIfExists(closed)
	}

	private static def dialog(String id) {
		Window.windows.findResult { it.showing ? it.scene?.lookup(id) : null }
	}

	private static void awaitFx(Closure condition) {
		def until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
		while (System.nanoTime() <until) {
			if (fx(condition)) return
				Thread.sleep(10)
		}
		throw new AssertionError('Timed out waiting for JavaFX state')
	}

	private static <T> T fx(Closure<T> action) {
		def task = new FutureTask<T>(action as Callable<T>)
		Platform.runLater(task)
		task.get(15, TimeUnit.SECONDS)
	}
}
