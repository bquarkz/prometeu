package p.studio.core.session

import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.await
import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.fx

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier
import javafx.scene.control.Label
import javafx.scene.control.TabPane
import javafx.scene.control.TextField
import javafx.scene.control.ToggleButton
import javafx.scene.control.TreeCell
import javafx.scene.control.TreeView
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import javafx.stage.Window
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import p.studio.api.project.ProjectBundledSources
import p.studio.api.project.ProjectCatalog
import p.studio.api.project.ProjectCreationRequest
import p.studio.api.project.ProjectSourceReader
import p.studio.api.project.ProjectTarget
import p.studio.api.project.SourceRevision
import p.studio.api.session.ProjectDocuments
import p.studio.api.session.ProjectHighlightContext
import p.studio.api.session.ProjectHighlightView
import p.studio.app.StudioApplicationConfiguration
import p.studio.app.StudioUiFactory
import p.studio.integration.DesktopTestPlatform
import p.studio.language.api.DeclarationSnapshot
import p.studio.language.api.LanguageCatalog
import p.studio.language.api.LanguageProvider
import p.studio.language.api.SignatureHelpCandidate
import p.studio.language.api.SignatureHelpLanguage
import p.studio.language.api.SignatureHelpReason
import p.studio.language.api.SignatureHelpResult
import p.studio.ui.javafx.code.CodeWorkspace
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class StudioSignatureAuthoritySpec extends Specification {
	private static final String BEFORE = 'fn step(before: int) -> void {}'
	private static final String AFTER = 'fn step(after: int) -> void {}'
	private static final String SURFACE = 'pub fn step(value: int) -> void;'

	@TempDir Path home

	def 'pending signature ignores its own cancellation and is superseded after #boundary'() {
		given:
		def oldHome = System.getProperty('user.home')
		def oldLocale = Locale.default
		def task = null
		def automation = null
		def returned = false
		def app = null
		def ui = null
		def installedContext = null
		def worker = Executors.newSingleThreadExecutor()
		def sdkChange = boundary == 'SDK change'
		def gate = new SignatureGate(sdkChange ? 'probe.pbs': 'step.pbs')
		def stale = new HeldSignature()
		def fresh = new HeldSignature()
		Locale.setDefault(Locale.ENGLISH)
		System.setProperty('user.home', home.toString())
		app = new SpringApplicationBuilder(StudioApplicationConfiguration).web(WebApplicationType.NONE).headless(false).run()
		DesktopTestPlatform.start()
		def project = app.getBean(ProjectCatalog).createProject(new ProjectCreationRequest('Signature', home.toRealPath(), 'pbs', 1, ProjectTarget.Game, 'src', 4, null))
		def source = project.rootPath().resolve('src/main.pbs')
		def module = sdkChange ? '@sdk:probe' : '@Signature:math'
		def original = "import { step } from ${module};\nfn run() { step(); }\n".toString()
		Files.writeString(source, original)
		Files.writeString(source.resolveSibling('mod.barrel'), '')
		def directory = Files.createDirectories(source.resolveSibling('math'))
		def dependency = directory.resolve('step.pbs')
		Files.writeString(dependency, BEFORE)
		Files.writeString(directory.resolve('mod.barrel'), SURFACE)
		ui = openProject(app, project.rootPath(), gate)
		def session = ui.window.projectSession()
		def coreContext = session.highlightContext().orElseThrow()
		def installed = new InstalledSdkReader(session.sourceReader().orElseThrow())
		if (sdkChange) {
			installedContext = new DefaultProjectHighlightContext(project, (ProjectDocumentAdapter) session.documents().orElseThrow(),
					session.solution().orElseThrow(), sdkCatalogue(), installed)
			coreContext = installedContext
		}
		def recording = new RecordingContext(coreContext, gate.capture)
		def editor = openMain(ui.stage)
		fx {
			def workspace = (CodeWorkspace) ui.stage.scene.lookup('#code-workspace')
			workspace.configureHighlightContext(recording)
			workspace.configureLanguagePresentation(worker)
			ui.stage.toFront()
			ui.stage.requestFocus()
			editor.requestFocus()
			editor.moveTo(original.indexOf('step()') + 'step('.length())
		}
		await { fx { ui.stage.focused && editor.focused } }
		fx { invoke(editor) }
		await { fx { popupText().any { it.contains('before: int') } } }
		fx {
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ESCAPE, false, false, false, false))
		}

		when:
		assert gate.next.compareAndSet(null, stale)
		fx { invoke(editor) }
		assert stale.entered.await(10, TimeUnit.SECONDS)
		assert stale.parameters == ['before: int']
		assert stale.view != null && recording.isCurrent(stale.view)
		assert gate.next.compareAndSet(null, fresh)
		if (boundary == 'dependency change') {
			Files.writeString(dependency, AFTER)
		} else if (sdkChange) {
			installed.replace()
		} else {
			automation = session.automation()
			assert automation.prepareIntegratedServices().success()
			task = automation.beginIntegratedActivity().toCompletableFuture().get(15, TimeUnit.SECONDS)
			assert task.success()
			def acquired = automation.acquire()
			assert acquired.success() && acquired.task() == task.task()
			await { fx { !editor.editable } }
			assert !automation.snapshot().manualAllowed()
			fx {
				editor.requestFocus()
				invoke(editor)
				editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, '(', '', KeyCode.UNDEFINED, false, false, false, false))
			}
		}
		await { stale.cancelled.getAsBoolean() }
		if (automation == null) {
			assert !recording.isCurrent(stale.view)
		}
		stale.release.countDown()

		if (automation != null) {
			fx {}
			worker.submit({} as Runnable).get(10, TimeUnit.SECONDS)
			assert fx { popupText().empty && editor.text == original }
			assert gate.next.get().is(fresh)
			assert automation.finishIntegratedActivity(task.task(), false).toCompletableFuture().get(15, TimeUnit.SECONDS).success()
			returned = true
			await { fx { editor.editable } }
			fx {
				editor.requestFocus()
				invoke(editor)
			}
		}
		assert fresh.entered.await(10, TimeUnit.SECONDS)

		then:
		fresh.parameters == [
			automation == null ? 'after: int' : 'before: int'
		]
		fx { popupText().empty && editor.text == original }

		when:
		fresh.release.countDown()
		await { fx { popupText().any { it.contains(fresh.parameters.first()) } } }

		then:
		fx { editor.editable && editor.text == original }

		cleanup:
		stale?.release?.countDown()
		fresh?.release?.countDown()
		if (task?.success() && !returned) {
			automation.finishIntegratedActivity(task.task(), true).toCompletableFuture().get(30, TimeUnit.SECONDS)
		}
		try {
			if (ui != null) fx {
				ui.window.closeAsync()
			}.toCompletableFuture().get(30, TimeUnit.SECONDS)
		} finally {
			worker?.shutdownNow()
			installedContext?.close()
			app?.close()
			Locale.setDefault(oldLocale)
			System.setProperty('user.home', oldHome)
		}

		where:
		boundary << [
			'dependency change',
			'SDK change',
			'AI takes and returns control'
		]
	}

	private static Map openProject(app, Path project, SignatureGate gate) {
		def provider = app.getBean(LanguageCatalog).find('pbs').orElseThrow()
		def wrapped = [
			id: { 'pbs' },
			lexical: { provider.lexical() },
			signatureHelp: { Optional.of(gate) }
		] as LanguageProvider
		def ui = fx {
			def stage = new Stage()
			def factory = app.getBean(StudioUiFactory)
			factory.setEditorLanguages(new LanguageCatalog([wrapped]))
			factory.prepareInteractive()
			def window = factory.createInteractive(stage)
			window.showLauncher()
			window.openProject(project)
			[stage: stage, window: window]
		}
		await {
			fx {
				ui.window.projectSession() != null && ui.stage.scene.lookup('#project-tabs') != null
			}
		}
		ui
	}

	private static def openMain(Stage stage) {
		fx {
			stage.width = 1250
			stage.height = 900
			def tabs = (TabPane) stage.scene.lookup('#project-tabs')
			tabs.selectionModel.select(tabs.tabs.find { it.id == 'code-tab' })
			def toggle = (ToggleButton) stage.scene.lookup('#code-show-sources')
			if (!toggle.selected) toggle.fire()
		}
		await {
			fx {
				((TreeView) stage.scene.lookup('#code-sources-tree'))?.root?.children?.size() > 0
			}
		}
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-sources-tree')
			((TextField) tree.parent.lookup('.text-field')).text = 'main.pbs'
			tree.scrollTo(0)
		}
		await { fx { sourceRow(stage) != null } }
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-sources-tree')
			tree.selectionModel.select(sourceRow(stage).index)
			tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
		}
		await { fx { activeEditor(stage)?.editable } }
		fx { activeEditor(stage) }
	}

	private static def sourceRow(Stage stage) {
		def tree = (TreeView) stage.scene.lookup('#code-sources-tree')
		tree.scene.root.applyCss()
		tree.scene.root.layout()
		tree.lookupAll('.tree-cell').find {
			it instanceof TreeCell && !it.empty && (it.text == 'main.pbs' || it.text?.endsWith('/main.pbs'))
		}
	}

	private static def activeEditor(Stage stage) {
		((TabPane) stage.scene.lookup('#code-document-tabs'))?.selectionModel?.selectedItem?.content?.lookup('.code-editor')
	}

	private static void invoke(editor) {
		boolean mac = System.getProperty('os.name').startsWith('Mac')
		editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, ' ', ' ', KeyCode.SPACE, true, !mac, false, mac))
	}

	private static List<String> popupText() {
		Window.windows.findAll { it.showing }.collectMany { window ->
			window.scene?.lookup('#editor-signature-help')?.lookupAll('.label')?.findAll {
				it instanceof Label
			}?.collect {
				it.text
			} ?: []
		}
	}

	private static ProjectBundledSources sdkCatalogue() {
		def selection = new ProjectBundledSources.Selection('pbs', 1, ProjectTarget.Game)
		def module = new ProjectBundledSources.Module('probe', ['probe'], [
			new ProjectBundledSources.Source('probe-source', 'probe.pbs', ProjectBundledSources.Role.SOURCE),
			new ProjectBundledSources.Source('probe-barrel', 'mod.barrel', ProjectBundledSources.Role.MODULE_SURFACE)
		])
		def root = new ProjectBundledSources.Root(ProjectBundledSources.Family.SDK, ProjectBundledSources.State.AVAILABLE, [module], Optional.empty())
		return { BooleanSupplier unused ->
			new ProjectBundledSources.Snapshot(selection, [root])
		} as ProjectBundledSources
	}

	private static class InstalledSdkReader implements ProjectSourceReader {
		private final ProjectSourceReader projectReader
		private final UUID identity = UUID.randomUUID()
		private final AtomicInteger version = new AtomicInteger(1)
		private final AtomicReference<Runnable> changed = new AtomicReference<>()

		InstalledSdkReader(ProjectSourceReader projectReader) {
			this.projectReader = projectReader
		}

		@Override
		Result read(Request request, BooleanSupplier cancelled) {
			int revision = version.get()
			if (!(request instanceof InstalledSource)) return projectReader.read(request, cancelled)
			switch (request.sourceId()) {
				case 'probe-source':
					return snapshot('probe-source', 'probe.pbs', revision == 1 ? BEFORE : AFTER, revision)
				case 'probe-barrel':
					return snapshot('probe-barrel', 'mod.barrel', SURFACE, 1)
				default:
					return new Problem(Issue.NOT_ADMITTED)
			}
		}

		@Override
		AutoCloseable observeInstalled(InstalledSource source, Runnable listener) {
			if (source.sourceId() == 'probe-source') {
				changed.set(listener)
				return { changed.compareAndSet(listener, null) } as AutoCloseable
			}
			{} as AutoCloseable
		}

		void replace() {
			version.incrementAndGet()
			changed.get().run()
		}

		private Snapshot snapshot(String id, String path, String content, int revision) {
			def format = new Format(false, LineEndings.NONE, false, '', content.getBytes('UTF-8').length)
			new Snapshot(id, path, Origin.SDK, 'pbs', content, format, Optional.of(new SourceRevision(identity, revision)))
		}
	}

	private static class RecordingContext implements ProjectHighlightContext {
		private final ProjectHighlightContext delegate
		private final ThreadLocal<ProjectHighlightView> captured

		RecordingContext(ProjectHighlightContext delegate, ThreadLocal<ProjectHighlightView> captured) {
			this.delegate = delegate
			this.captured = captured
		}

		@Override
		Optional<ProjectHighlightView> capture(ProjectDocuments.Document target, BooleanSupplier cancelled) {
			def result = delegate.capture(target, cancelled)
			captured.set(result.orElse(null))
			result
		}

		@Override
		boolean isCurrent(ProjectHighlightView view) {
			delegate.isCurrent(view)
		}

		@Override
		boolean isCurrentOnDisk(ProjectHighlightView view, BooleanSupplier cancelled) {
			delegate.isCurrentOnDisk(view, cancelled)
		}

		@Override
		AutoCloseable observe(Runnable changed) {
			delegate.observe(changed)
		}

		@Override
		void close() {
		}
	}

	private static class HeldSignature {
		final CountDownLatch entered = new CountDownLatch(1)
		final CountDownLatch release = new CountDownLatch(1)
		BooleanSupplier cancelled
		ProjectHighlightView view
		List<String> parameters
	}

	private static class SignatureGate implements SignatureHelpLanguage {
		final AtomicReference<HeldSignature> next = new AtomicReference<>()
		final ThreadLocal<ProjectHighlightView> capture = new ThreadLocal<>()
		private final String sourceName

		SignatureGate(String sourceName) {
			this.sourceName = sourceName
		}

		@Override
		Set<String> triggerCharacters() {
			Set.of('(')
		}

		@Override
		Set<String> retriggerCharacters() {
			Set.of(',')
		}

		@Override
		SignatureHelpResult resolve(DeclarationSnapshot snapshot, SignatureHelpReason reason, BooleanSupplier cancelled) {
			def source = snapshot.sources().sources().find { it.name() == sourceName }
			assert source != null
			def parameter = source.text() == BEFORE ? 'before: int' : 'after: int'
			assert source.text() == BEFORE || source.text() == AFTER
			HeldSignature hold = next.getAndSet(null)
			if (hold != null) {
				hold.view = capture.get()
				hold.cancelled = cancelled
				hold.parameters = [parameter]
				hold.entered.countDown()
				assert hold.release.await(30, TimeUnit.SECONDS)
			}
			new SignatureHelpResult([
				new SignatureHelpCandidate("step(${parameter})".toString(), [parameter], '')
			], OptionalInt.empty(), 0, true, true)
		}
	}
}
