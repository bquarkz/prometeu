package p.studio.core.session

import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.await
import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.fx

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javafx.scene.control.TabPane
import javafx.scene.control.TextField
import javafx.scene.control.TreeCell
import javafx.scene.control.TreeView
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import p.studio.api.project.ProjectCatalog
import p.studio.api.project.ProjectCreationRequest
import p.studio.api.project.ProjectTarget
import p.studio.app.StudioApplicationConfiguration
import p.studio.app.StudioUiFactory
import p.studio.integration.DesktopTestPlatform
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class StudioDocumentStructureAuthoritySpec extends Specification {
	@TempDir Path home

	def 'document symbols, folding and structural selection work while automation controls the project'() {
		given:
		def oldHome = System.getProperty('user.home')
		System.setProperty('user.home', home.toString())
		def app = new SpringApplicationBuilder(StudioApplicationConfiguration).web(WebApplicationType.NONE).headless(false).run()
		def task = null
		def automation = null
		def returned = false
		DesktopTestPlatform.start()
		def project = app.getBean(ProjectCatalog).createProject(new ProjectCreationRequest('Structure', home.toRealPath(), 'pbs', 1, ProjectTarget.Game, 'src', 4, null))
		def source = project.rootPath().resolve('src/main.pbs')
		def original = 'fn first() {\n    let value = 1;\n}\nfn second() {}\n'
		Files.writeString(source, original)
		Files.writeString(source.resolveSibling('mod.barrel'), '')
		def ui = fx {
			def stage = new Stage()
			def factory = app.getBean(StudioUiFactory)
			factory.prepareInteractive()
			def window = factory.createInteractive(stage)
			window.showLauncher()
			window.openProject(project.rootPath())
			[stage: stage, window: window]
		}
		await {
			fx {
				ui.window.projectSession() != null && ui.stage.scene.lookup('#project-tabs') != null
			}
		}
		fx {
			ui.stage.width = 1250
			ui.stage.height = 900
			def tabs = (TabPane) ui.stage.scene.lookup('#project-tabs')
			tabs.selectionModel.select(tabs.tabs.find { it.id == 'code-tab' })
			def toggle = ui.stage.scene.lookup('#code-show-sources')
			if (!toggle.selected) toggle.fire()
		}
		await { fx { sourceTree(ui.stage)?.root?.children?.size() > 0 } }
		fx {
			def tree = sourceTree(ui.stage)
			((TextField) tree.parent.lookup('.text-field')).text = 'main.pbs'
			tree.scrollTo(0)
		}
		await { fx { sourceRow(ui.stage) != null } }
		fx {
			def tree = sourceTree(ui.stage)
			tree.selectionModel.select(sourceRow(ui.stage).index)
			enter(tree)
		}
		await {
			fx {
				activeEditor(ui.stage)?.editable && activeEditor(ui.stage).text == original
			}
		}
		def secondStart = original.indexOf('second')
		def undoBefore = fx { activeEditor(ui.stage).undoAvailable }

		when:
		automation = ui.window.projectSession().automation()
		assert automation.prepareIntegratedServices().success()
		task = automation.beginIntegratedActivity().toCompletableFuture().get(15, TimeUnit.SECONDS)
		assert task.success()
		assert automation.acquire().success()
		await { fx { !activeEditor(ui.stage).editable } }
		fx {
			def toggle = ui.stage.scene.lookup('#code-show-right-bottom')
			if (!toggle.selected) toggle.fire()
		}
		await {
			fx {
				def tree = symbols(ui.stage)
				tree?.root?.children?.any { it.value.name() == 'second' } &&
				activeEditor(ui.stage).lookup('#code-fold-line-1') != null
			}
		}
		fx {
			def editor = activeEditor(ui.stage)
			editor.lookup('#code-fold-line-1').fire()
			assert editor.getParagraph(1).paragraphStyle.contains('collapse')
			def tree = symbols(ui.stage)
			tree.selectionModel.select(tree.root.children.find {
				it.value.name() == 'second'
			})
			enter(tree)
		}

		then:
		!automation.snapshot().manualAllowed()
		fx {
			def editor = activeEditor(ui.stage)
			assert !editor.editable
			assert editor.selectedText == 'second'
			assert editor.text == original
			assert editor.getParagraph(1).paragraphStyle.contains('collapse')
			true
		}

		when:
		fx {
			activeEditor(ui.stage).selectRange(secondStart + 6, secondStart + 3)
			structureAction(ui.stage, 'expandSelection').fire()
		}
		await { fx { activeEditor(ui.stage).selectedText == 'second' } }
		fx { structureAction(ui.stage, 'expandSelection').fire() }
		await { fx { activeEditor(ui.stage).selectedText == 'fn second() {}' } }

		then:
		fx {
			def editor = activeEditor(ui.stage)
			assert !editor.editable
			assert editor.anchor> editor.caretPosition
			assert editor.text == original
			assert editor.undoAvailable == undoBefore
			assert editor.getParagraph(1).paragraphStyle.contains('collapse')
			true
		}

		when:
		fx {
			structureAction(ui.stage, 'shrinkSelection').fire()
			assert activeEditor(ui.stage).selectedText == 'second'
			structureAction(ui.stage, 'shrinkSelection').fire()
		}

		then:
		fx {
			def editor = activeEditor(ui.stage)
			assert editor.anchor == secondStart + 6
			assert editor.caretPosition == secondStart + 3
			assert editor.text == original
			assert editor.undoAvailable == undoBefore
			true
		}

		when:
		assert automation.finishIntegratedActivity(task.task(), false).toCompletableFuture().get(15, TimeUnit.SECONDS).success()
		returned = true
		await {
			fx {
				def editor = activeEditor(ui.stage)
				editor?.editable && editor.lookup('#code-fold-line-1') != null &&
						symbols(ui.stage)?.root?.children?.size() == 2
			}
		}

		fx { structureAction(ui.stage, 'expandSelection').fire() }
		await { fx { activeEditor(ui.stage).selectedText == 'second' } }

		then:
		fx {
			def editor = activeEditor(ui.stage)
			editor.text == original && editor.undoAvailable == undoBefore &&
					symbols(ui.stage).root.children.size() == 2
		}

		cleanup:
		try {
			if (task?.success() && !returned) {
				automation.finishIntegratedActivity(task.task(), true).toCompletableFuture().get(30, TimeUnit.SECONDS)
			}
			if (ui != null) fx {
				ui.window.closeAsync()
			}.toCompletableFuture().get(30, TimeUnit.SECONDS)
		} finally {
			app?.close()
			System.setProperty('user.home', oldHome)
		}
	}

	private static TreeView sourceTree(Stage stage) {
		(TreeView) stage.scene.lookup('#code-sources-tree')
	}

	private static TreeView symbols(Stage stage) {
		(TreeView) stage.scene.lookup('#code-document-symbols-panel-tree')
	}

	private static def sourceRow(Stage stage) {
		def tree = sourceTree(stage)
		tree.scene.root.applyCss()
		tree.scene.root.layout()
		tree.lookupAll('.tree-cell').find {
			it instanceof TreeCell && !it.empty && it.text == 'main.pbs'
		}
	}

	private static def activeEditor(Stage stage) {
		((TabPane) stage.scene.lookup('#code-document-tabs'))?.selectionModel?.selectedItem?.content?.lookup('.code-editor')
	}

	private static def structureAction(Stage stage, String key) {
		stage.scene.lookup('#code-structure-menu').items.find {
			it.id == "code-structure-${key}"
		}
	}

	private static void enter(TreeView tree) {
		tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
	}
}
