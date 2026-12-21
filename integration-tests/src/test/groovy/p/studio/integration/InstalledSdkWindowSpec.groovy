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
class InstalledSdkWindowSpec extends Specification {
	def 'open installed source follows catalogue changes and reports disappearance'() {
		given:
		def root = Files.createTempDirectory('studio-sdk-window').toRealPath()
		def oldHome = System.getProperty('user.home')
		System.setProperty('user.home', root.toString())
		def language = 'sdk-window-fixture'
		def content = new java.util.concurrent.atomic.AtomicReference<String>('fn first() {}\n')
		def present = new java.util.concurrent.atomic.AtomicBoolean(true)
		def member = new FrontendBundledSources.Source('dynamic.pbs', FrontendBundledSources.Role.SOURCE,
				Optional.of({
					-> new ByteArrayInputStream(content.get().getBytes('UTF-8'))
				} as FrontendBundledSources.Opener))
		def baseProvider = FrontendRegistryService.listProviders().find {
			it.specification().languageId == 'pbs'
		}
		def base = baseProvider.specification()
		def fixture = FrontendSpec.builder().languageId(language).allowedExtensions(base.allowedExtensions)
				.sourceRoots(base.sourceRoots).stdlibVersions(base.stdlibVersions)
				.semanticPresentation(base.semanticPresentation).semanticTokenProvider(base.semanticTokenProvider)
				.documentLayout(base.documentLayout).projectPolicy(base.projectPolicy).sourceTemplates(base.sourceTemplates)
				.bundledSources(Optional.of({ major, target, cancellation ->
					present.get() ?
							[
								new FrontendBundledSources.Module(FrontendBundledSources.Family.SDK, ['fixture'], [member])
							] : []
				} as FrontendBundledSources)).build()
		FrontendRegistryService.register([specification: {
				fixture
			}, compiler: {
				baseProvider.compiler()
			}, lexicalScanner: {
				baseProvider.lexicalScanner()
			}] as FrontendProvider)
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
			((TextField) stage.scene.lookup('#code-bundled-sources-filter')).text = 'dynamic.pbs'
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
		await {
			fx {
				activeTab(stage)?.content?.lookup('.code-editor')?.with {
					text == 'fn first() {}\n' && getStyleOfChar(0).contains('code-token-keyword')
				}
			}
		}
		def tab = fx { activeTab(stage) }
		def editor = fx { tab.content.lookup('.code-editor') }

		when:
		content.set('// second\nfn next() {}\n')

		then:
		await {
			fx {
				editor.text == '// second\nfn next() {}\n' && !editor.editable && editor.getStyleOfChar(0).contains('code-token-comment') && editor.getStyleOfChar(10).contains('code-token-keyword')
			}
		}

		when:
		present.set(false)

		then:
		await {
			fx {
				def message = ((javafx.scene.control.Label) stage.scene.lookup('#code-document-access'))?.text
				message?.contains('no longer available') || message?.contains('não está mais disponível')
			}
		}
		fx { editor.text == '// second\nfn next() {}\n' }

		cleanup:
		if (window != null) fx {
			window.closeAsync()
		}.toCompletableFuture().get(15, TimeUnit.SECONDS)
		context?.close()
		FrontendRegistryService.unregister(language)

		System.setProperty('user.home', oldHome)
		if (root != null) Files.walk(root).withCloseable { paths ->
			paths.sorted(Comparator.reverseOrder()).forEach {
				Files.deleteIfExists(it)
			}
		}
	}

	private static def findItem(item) {
		if (item == null) return null
		if (item.children.empty && item.value?.toString()?.contains('dynamic.pbs')) return item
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
