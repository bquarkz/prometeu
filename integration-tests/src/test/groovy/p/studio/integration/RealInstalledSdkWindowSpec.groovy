package p.studio.integration

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javafx.application.Platform
import javafx.scene.control.TabPane
import javafx.scene.control.TextField
import javafx.scene.control.ToggleButton
import javafx.scene.control.TreeView
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import p.studio.api.operation.OperationExecutor
import p.studio.api.preferences.RuntimeSettingsStore
import p.studio.api.preferences.WindowStateStore
import p.studio.api.project.*
import p.studio.api.session.ProjectSessionFactory
import p.studio.api.shipper.Shipper
import p.studio.app.StudioApplicationConfiguration
import p.studio.app.runtime.studio.StudioRuntimeGateway
import p.studio.compiler.FrontendRegistryService
import p.studio.compiler.models.FrontendBundledSources
import p.studio.compiler.models.FrontendSpec
import p.studio.compiler.services.FrontendProvider
import p.studio.core.execution.DefaultExecutionControllerFactory
import p.studio.core.project.ProjectAccessRegistry
import p.studio.core.project.ProjectLocalStudioSetupStore
import p.studio.ui.javafx.appearance.PresentationSettings
import p.studio.ui.javafx.preferences.SettingsStore
import p.studio.ui.javafx.window.StudioWindowCoordinator
import p.studio.ui.javafx.window.WindowResources
import spock.lang.Requires
import spock.lang.Specification

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class RealInstalledSdkWindowSpec extends Specification {
	def 'opens the bundled PBS SDK source in the editor'() {
		given:
		def root = Files.createTempDirectory('studio-sdk-window').toRealPath()
		def oldHome = System.getProperty('user.home')
		System.setProperty('user.home', root.toString())
		def language = 'pbs'
		def expected = getClass().getResource('/game/stdlib/1/sdk/math/main.pbs').getText('UTF-8')
		def context = new SpringApplicationBuilder(StudioApplicationConfiguration).web(WebApplicationType.NONE).headless(false).run()
		DesktopTestPlatform.start()
		def catalog = context.getBean(ProjectCatalog)
		def project = catalog.createProject(new ProjectCreationRequest('SdkWindow', root, language, 1, ProjectTarget.Game, 'src', 4, null))
		def pair = fx {
			def createdStage = new Stage()
			def factory = context.getBean(p.studio.app.StudioUiFactory)
			factory.prepareInteractive()
			def createdWindow = factory.createInteractive(createdStage)
			createdWindow.showLauncher()
			createdWindow.openProject(project.rootPath())
			[createdStage, createdWindow]
		}
		def stage = pair[0]
		def window = pair[1]
		await {
			fx {
				window.projectSession() != null && stage.scene.lookup('#project-tabs') != null
			}
		}
		fx {
			stage.width = 1250; stage.height = 900
			def tabs = (TabPane) stage.scene.lookup('#project-tabs')
			tabs.selectionModel.select(tabs.tabs.find { it.id == 'code-tab' })
			def toggle = (ToggleButton) stage.scene.lookup('#code-show-dependencies')
			if (!toggle.selected) toggle.fire()
		}
		await {
			fx {
				stage.scene.lookup('#code-bundled-sources-tree') != null
			}
		}
		fx {
			((TextField) stage.scene.lookup('#code-bundled-sources-filter')).text = 'main.pbs'
		}
		await {
			fx {
				findItem(((TreeView) stage.scene.lookup('#code-bundled-sources-tree')).root) != null
			}
		}
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-bundled-sources-tree')
			def item = findItem(tree.root)
			def parent = item.parent
			while (parent != null) {
				parent.expanded = true; parent = parent.parent
			}
			tree.selectionModel.select(item)
			tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
		}
		def serviceClass = 'code-token-' + UUID.nameUUIDFromBytes('key:pbs-service'.getBytes('UTF-8'))
		expect:
		expected.contains('declare service math')
		await {
			fx {
				activeTab(stage)?.content?.lookup('.code-editor')?.text == expected
			}
		}
		def editor = fx { activeTab(stage).content.lookup('.code-editor') }
		!fx { editor.editable }
		await {
			fx {
				editor.getStyleOfChar(expected.indexOf('declare service')).contains('code-token-keyword')
			}
		}
		await {
			fx {
				editor.getStyleOfChar(expected.indexOf('declare service math') + 'declare service '.length()).contains(serviceClass)
			}
		}

		cleanup:
		if (window != null) fx {
			window.closeAsync()
		}.toCompletableFuture().get(15, TimeUnit.SECONDS)
		context?.close()

		System.setProperty('user.home', oldHome)
		if (root != null) Files.walk(root).withCloseable { paths ->
			paths.sorted(Comparator.reverseOrder()).forEach {
				Files.deleteIfExists(it)
			}
		}
	}

	private static def findItem(item) {
		if (item == null) return null
		if (item.children.empty && item.value?.toString()?.contains('path=SDK/math/main.pbs,')) return item
		for (def child : item.children) {
			def found = findItem(child); if (found != null) return found
		}
		null
	}
	private static def activeTab(stage) {
		((TabPane) stage.scene.lookup('#code-document-tabs'))?.selectionModel?.selectedItem
	}
	private static def fx(Closure action) {
		def task = new FutureTask(action as Callable); Platform.runLater(task); task.get(15, TimeUnit.SECONDS)
	}
	private static void await(Closure condition) {
		def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
		while (System.nanoTime() <deadline) {
			if (condition()) return; Thread.sleep(25)
		}
		throw new AssertionError('Timed out waiting for Studio UI')
	}
}
