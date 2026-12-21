package p.studio.integration

import static p.studio.integration.ExternalWriteObservationSpec.*

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import javafx.application.Platform
import javafx.scene.control.TabPane
import javafx.scene.control.TextField
import javafx.scene.control.ToggleButton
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
import p.studio.app.mcp.LocalMcpServer
import p.studio.app.mcp.stdio.StudioMcpStdio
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
 * TEMPORARY (FINDINGS-07): remove this entire opt-in probe when the editor implementation is complete.
 * Its samples characterize the old editor; the selected refresh policy needs its own acceptance criteria.
 */
@Requires({
	System.getenv("PROMETEU_INTEGRATED_OBSERVATION") == "1" && System.getProperty("os.name").startsWith("Mac")
})
class IntegratedExternalWriteObservationSpec extends Specification {
	def 'observe external writes during integrated control'() {
		given:
		def input = null
		def inputReader = null
		def output = null
		def outputReader = null
		def server = null
		def activity = null
		def automation = null
		def finishedActivity = false
		def root = Files.createTempDirectory('studio-external-observation')
		def original = 'fn original() -> void {}\n[Frame] fn frame() -> void {}\n'
		def r2 = original.replace('original', 'externalR2')
		def r3 = original.replace('original', 'externalR3')
		def oldHome = System.getProperty('user.home')
		System.setProperty('user.home', root.toString())
		def context = new SpringApplicationBuilder(StudioApplicationConfiguration).web(WebApplicationType.NONE).headless(false).run()
		Platform.startup({ Platform.setImplicitExit(false) } as Runnable)
		def catalog = context.getBean(ProjectCatalog)
		def project = catalog.createProject(new ProjectCreationRequest('Observation', root, 'pbs', 1, ProjectTarget.Game, 'src', 4, null))
		Path source = project.rootPath().resolve('src/main.pbs')
		Files.writeString(source, original)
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
		automation = session.automation()
		def r1 = fx {
			def snapshot = buffer.snapshot()
			[disk: Files.readString(source), widget: widget.text, buffer: snapshot.text(), revision: snapshot.revision(), dirty: snapshot.dirty(), editable: widget.editable, control: automation.snapshot().state().toString(), selected: activeTab(stage).is(tab)]
		}
		println("INTEGRATED R1 ${r1}")
		assert r1.disk == original && r1.buffer == original && r1.widget == original && r1.control == 'MANUAL' && r1.editable && r1.selected
		def preparedConnection = automation.prepareIntegratedServices()
		println("INTEGRATED connection=${preparedConnection.status()}")
		assert preparedConnection.success()
		activity = automation.beginIntegratedActivity().toCompletableFuture().get(15, TimeUnit.SECONDS)
		assert activity.success() && activity.task() != null
		println("INTEGRATED admitted=${activity.status()} control=${automation.snapshot().state()}")
		input = new PipedOutputStream()
		inputReader = new PipedInputStream(input)
		outputReader = new PipedInputStream(65536)
		output = new PipedOutputStream(outputReader)
		server = Thread.startDaemon {
			StudioMcpStdio.run(project.rootPath().toRealPath(), inputReader, output)
		}
		def reader = outputReader.newReader('UTF-8')
		def mapper = new ObjectMapper()
		def call = { Map message ->
			input.write((mapper.writeValueAsString(message) + '\n').getBytes('UTF-8'))
			input.flush()
			mapper.readTree(reader.readLine())
		}
		def init = call([jsonrpc: '2.0', id: 1, method: 'initialize', params: [protocolVersion: LocalMcpServer.PROTOCOL_VERSION, capabilities: [:], clientInfo: [name: 'observation', version: '1']]])
		assert !init.has('error')
		input.write((mapper.writeValueAsString([jsonrpc: '2.0', method: 'notifications/initialized']) + '\n').getBytes('UTF-8'))
		input.flush()
		def acquired = call([jsonrpc: '2.0', id: 2, method: 'tools/call', params: [name: 'studio_control_acquire', arguments: [projectRoot: project.rootPath().toRealPath().toString()]]])
		println("INTEGRATED acquireError=${acquired.path('error')} toolError=${acquired.path('result').path('isError')}")
		def taskId = acquired.path('result').path('structuredContent').path('value').path('taskId').asText()
		assert taskId == activity.task().value()
		await { fx { !widget.editable } }
		def rendezvous = System.getenv('PROMETEU_OBSERVATION_RENDEZVOUS')
		if (rendezvous) {
			Path signals = Path.of(rendezvous)
			Files.writeString(signals.resolve('source.txt'), source.toString())
			Files.writeString(signals.resolve('r2.txt'), r2)
			Files.writeString(signals.resolve('r3.txt'), r3)
			Files.writeString(signals.resolve('ready-r2'), 'write r2.txt bytes in place to source.txt')
			waitForDisk(source, r2)
		} else {
			writeExternal(source, r2)
		}
		def second = observeIntegrated('R2', stage, tab, widget, buffer, source, automation, activity.task())
		if (rendezvous) {
			Files.writeString(Path.of(rendezvous).resolve('ready-r3'), 'write r3.txt bytes in place to source.txt')
			waitForDisk(source, r3)
		} else {
			writeExternal(source, r3)
		}
		def third = observeIntegrated('R3', stage, tab, widget, buffer, source, automation, activity.task())
		def release = call([jsonrpc: '2.0', id: 3, method: 'tools/call', params: [name: 'studio_control_release', arguments: [projectRoot: project.rootPath().toRealPath().toString(), taskId: taskId]]])
		println("INTEGRATED releaseError=${release.path('error')} toolError=${release.path('result').path('isError')}")
		assert !release.has('error') && !release.path('result').path('isError').asBoolean()
		def afterRelease = observeIntegrated('release', stage, tab, widget, buffer, source, automation, activity.task())
		def finished = automation.finishIntegratedActivity(activity.task(), false).toCompletableFuture().get(30, TimeUnit.SECONDS)
		println("INTEGRATED finished=${finished.status()}")
		assert finished.status().toString() == 'RETURNED'
		finishedActivity = true
		await { fx { widget.editable } }
		def afterFinish = observeIntegrated('manual', stage, tab, widget, buffer, source, automation, activity.task())

		then:
		second.every { it.disk == r2 }
		third.every { it.disk == r3 }
		afterRelease.every { it.disk == r3 }
		afterFinish.every { it.disk == r3 }
		(second + third + afterRelease).every {
			it.selected && it.sameWidget && it.control == 'AGENT_WORKING' && it.sameTask && !it.editable
		}
		afterFinish.every {
			it.selected && it.sameWidget && it.control == 'MANUAL' && !it.sameTask && it.editable
		}

		cleanup:
		try {
			input?.close()
			server?.join(5000)
			inputReader?.close()
			output?.close()
			outputReader?.close()
			if (activity?.task() != null && !finishedActivity) {
				automation.finishIntegratedActivity(activity.task(), true).toCompletableFuture().get(30, TimeUnit.SECONDS)
			}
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

	static void waitForDisk(Path source, String expected) {
		def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
		while (System.nanoTime() <deadline) {
			if (Files.readString(source) == expected) return
				Thread.sleep(100)
		}
		throw new AssertionError('Timed out waiting for external agent write')
	}

	static def observeIntegrated(String phase, stage, tab, widget, buffer, Path source, automation, activityTask) {
		def start = System.nanoTime()
		(0..5).collect { n ->
			def deadline = start + TimeUnit.SECONDS.toNanos(n * 2L)
			while (System.nanoTime() <deadline) Thread.sleep(25)
			def state = fx {
				def document = buffer.snapshot()
				def controlSnapshot = automation.snapshot()
				[seconds: n * 2, widget: widget.text, buffer: document.text(), dirty: document.dirty(), revision: document.revision(), editable: widget.editable, conflict: buffer.recoveryConflict().toString(), tab: tab.text, selected: activeTab(stage).is(tab), sameWidget: tab.content?.lookup('.code-editor')?.is(widget), sameTask: controlSnapshot.task() == activityTask, disk: Files.readString(source), control: controlSnapshot.state().toString(), handoffPending: controlSnapshot.handoffPending()]
			}
			println("INTEGRATED ${phase} ${state}")
			state
		}
	}
}
