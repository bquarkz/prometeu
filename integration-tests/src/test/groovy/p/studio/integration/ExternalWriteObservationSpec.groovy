package p.studio.integration

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javafx.application.Platform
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
import p.studio.api.operation.OperationExecutor
import p.studio.api.preferences.RuntimeSettingsStore
import p.studio.api.preferences.WindowStateStore
import p.studio.api.project.KnownProjects
import p.studio.api.project.ProjectCatalog
import p.studio.api.project.ProjectCreationRequest
import p.studio.api.project.ProjectLanguageCatalog
import p.studio.api.project.ProjectSourceReader
import p.studio.api.project.ProjectTarget
import p.studio.api.session.ProjectSessionFactory
import p.studio.api.shipper.Shipper
import p.studio.app.StudioApplicationConfiguration
import p.studio.app.runtime.studio.StudioRuntimeGateway
import p.studio.core.execution.DefaultExecutionControllerFactory
import p.studio.core.project.ProjectAccessRegistry
import p.studio.core.project.ProjectLocalStudioSetupStore
import p.studio.ui.javafx.appearance.PresentationSettings
import p.studio.ui.javafx.preferences.SettingsStore
import p.studio.ui.javafx.window.StudioWindowCoordinator
import p.studio.ui.javafx.window.WindowResources
import spock.lang.Requires
import spock.lang.Specification

/**
 * TEMPORARY (FINDINGS-04): remove this entire opt-in probe when the editor implementation is complete.
 * Its samples characterize the old editor; the selected refresh policy needs its own acceptance criteria.
 */
@Requires({
	System.getenv("PROMETEU_DESKTOP_OBSERVATION") == "1" && System.getProperty("os.name").startsWith("Mac")
})
class ExternalWriteObservationSpec extends Specification {
	def 'observe clean and dirty open editor after external in-place writes'() {
		given:
		def root = Files.createTempDirectory('studio-external-observation')
		def original = 'fn original() -> void {}\n[Frame] fn frame() -> void {}\n'
		def externalClean = original.replace('original', 'externalClean')
		def dirtyOriginal = 'fn dirtyOriginal() -> void {}\n'
		def local = dirtyOriginal.replace('dirtyOriginal', 'localDirty')
		def externalDirty = dirtyOriginal.replace('dirtyOriginal', 'externalDirty')
		def oldHome = System.getProperty('user.home')
		System.setProperty('user.home', root.toString())
		def context = new SpringApplicationBuilder(StudioApplicationConfiguration).web(WebApplicationType.NONE).headless(false).run()
		Platform.startup({ Platform.setImplicitExit(false) } as Runnable)
		def catalog = context.getBean(ProjectCatalog)
		def project = catalog.createProject(new ProjectCreationRequest('Observation', root, 'pbs', 1, ProjectTarget.Game, 'src', 4, null))
		Path source = project.rootPath().resolve('src/main.pbs')
		Files.writeString(source, original)
		Path dirtySource = project.rootPath().resolve('src/dirty.pbs')
		Files.writeString(dirtySource, dirtyOriginal)
		def pair = fx {
			def newStage = new Stage()
			def settings = PresentationSettings.defaults(Locale.ENGLISH)
			def store = [load: {
					settings
				}, save: { ignored -> }] as SettingsStore
			def runtime = context.getBean(RuntimeSettingsStore)
			def execution = new DefaultExecutionControllerFactory(context.getBean(Shipper), new StudioRuntimeGateway(context.getBean(ObjectMapper)), context.getBean(OperationExecutor), context.getBean(ProjectAccessRegistry))
			def newWindow = new StudioWindowCoordinator(newStage, catalog, context.getBean(KnownProjects), context.getBean(ProjectSessionFactory), execution, context.getBean(ProjectLocalStudioSetupStore).&save, context.getBean(ExecutorService), new WindowResources(settings, store), context.getBean(ProjectLanguageCatalog), context.getBean(WindowStateStore), runtime, runtime.load())
			newWindow.showLauncher()
			newWindow.openProject(project.rootPath())
			[newStage, newWindow]
		}
		def stage = pair[0]
		def window = pair[1]
		await {
			fx {
				window.projectSession() != null && stage.scene.lookup('#project-tabs') != null
			}
		}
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
				def tree = (TreeView) stage.scene.lookup('#code-sources-tree'); tree?.root && !tree.root.children.empty
			}
		}
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-sources-tree'); ((TextField) tree.parent.lookup('.text-field')).text = 'main.pbs'; tree.scrollTo(0)
		}
		await { fx { row(stage) != null } }
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-sources-tree')
			tree.selectionModel.select(row(stage).index)
			tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
		}
		await {
			fx {
				activeTab(stage)?.tooltip?.text?.contains('src/main.pbs') && activeTab(stage)?.content?.lookup('.code-editor')?.editable
			}
		}
		def tab = fx { activeTab(stage) }
		def widget = fx { tab.content.lookup('.code-editor') }
		def session = fx { window.projectSession() }
		def docs = session.documents().orElseThrow()
		def file = new ProjectSourceReader.FileEntry('src/main.pbs')
		def read = session.sourceReader().orElseThrow().read(file, { false })
		def buffer = docs.open(docs.prepare(file, read, { false }))
		assert fx {
			widget.text == original && widget.editable && activeTab(stage).is(tab)
		} && buffer.snapshot().text() == original && !buffer.snapshot().dirty()

		when:
		writeExternal(source, externalClean)
		def clean = observe('clean', stage, tab, widget, buffer, source)
		fx {
			((TextField) ((TreeView) stage.scene.lookup('#code-sources-tree')).parent.lookup('.text-field')).text = 'dirty.pbs'
		}
		await { fx { row(stage, 'dirty.pbs') != null } }
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-sources-tree')
			tree.selectionModel.select(row(stage, 'dirty.pbs').index)
			tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
		}
		await {
			fx {
				activeTab(stage) != tab && activeTab(stage)?.tooltip?.text?.contains('src/dirty.pbs') && activeTab(stage)?.content?.lookup('.code-editor')?.editable
			}
		}
		tab = fx { activeTab(stage) }
		widget = fx { tab.content.lookup('.code-editor') }
		file = new ProjectSourceReader.FileEntry('src/dirty.pbs')
		read = session.sourceReader().orElseThrow().read(file, { false })
		buffer = docs.open(docs.prepare(file, read, { false }))
		assert Files.readString(dirtySource) == dirtyOriginal && fx {
			widget.text == dirtyOriginal && widget.editable && activeTab(stage).is(tab)
		}
		assert buffer.snapshot().text() == dirtyOriginal && !buffer.snapshot().dirty()
		fx { widget.replaceText(0, widget.text.length(), local) }
		assert fx {
			widget.text == local
		} && buffer.snapshot().text() == local && buffer.snapshot().dirty()
		writeExternal(dirtySource, externalDirty)
		def dirty = observe('dirty', stage, tab, widget, buffer, dirtySource)

		then:
		clean.size() == 6
		dirty.size() == 6
		clean.every { it.disk == externalClean }
		dirty.every { it.disk == externalDirty }

		cleanup:
		try {
			if (window != null) {
				def close = fx { window.closeAsync() }
				def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
				while (!close.toCompletableFuture().isDone() && System.nanoTime() <deadline) {
					fx {
						Window.windows.find {
							it.showing && it.scene?.lookup('#code-document-close-discard') != null
						}?.scene?.lookup('#code-document-close-discard')?.fire()
					}
					Thread.sleep(25)
				}
				close.toCompletableFuture().get(5, TimeUnit.SECONDS)
			}
		} finally {
			context?.close()
			Platform.exit()
			if (oldHome != null) System.setProperty('user.home', oldHome)
			if (root != null) {
				def paths = Files.walk(root)
				try {
					paths.sorted(Comparator.reverseOrder()).forEach {
						Files.deleteIfExists(it)
					}
				} finally {
					paths.close()
				}
			}
		}
	}

	static def observe(String phase, stage, tab, widget, buffer, Path source) {
		def start = System.nanoTime()
		(0..5).collect { n ->
			def deadline = start + TimeUnit.SECONDS.toNanos(n * 2L)
			while (System.nanoTime() <deadline) Thread.sleep(25)
			def state = fx {
				def document = buffer.snapshot()
				[seconds: n * 2, widget: widget.text, buffer: document.text(), dirty: document.dirty(), revision: document.revision(), conflict: buffer.recoveryConflict().toString(), tab: tab.text, selected: activeTab(stage).is(tab), saveDisabled: stage.scene.lookup('#code-command-save')?.disabled, visibleWindows: Window.windows.count {
						it.showing
					}, disk: Files.readString(source)]
			}
			println("OBSERVATION ${phase} ${state}")
			state
		}
	}

	static void writeExternal(Path source, String value) {
		def process = new ProcessBuilder('/usr/bin/tee', source.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
		process.outputStream.withCloseable { it.write(value.getBytes('UTF-8')) }
		assert process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0
	}

	static def activeTab(stage) {
		((TabPane) stage.scene.lookup('#code-document-tabs'))?.selectionModel?.selectedItem
	}
	static def row(stage, String filename = 'main.pbs') {
		def tree = (TreeView) stage.scene.lookup('#code-sources-tree')
		tree.scene.root.applyCss()
		tree.scene.root.layout()
		tree.lookupAll('.tree-cell').find {
			it instanceof TreeCell && !it.empty && (it.text == filename || it.text?.endsWith('/' + filename))
		}
	}
	static def fx(Closure action) {
		def task = new FutureTask(action as Callable)
		Platform.runLater(task)
		task.get(15, TimeUnit.SECONDS)
	}
	static void await(Closure condition) {
		def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
		while (System.nanoTime() <deadline) {
			if (condition()) return
				Thread.sleep(25)
		}
		throw new AssertionError('Timed out waiting for Studio UI')
	}
}
