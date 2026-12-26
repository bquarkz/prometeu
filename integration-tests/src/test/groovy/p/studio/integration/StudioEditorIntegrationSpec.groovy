package p.studio.integration

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javafx.application.Platform
import javafx.scene.control.ButtonBase
import javafx.scene.control.ContextMenu
import javafx.scene.control.Label
import javafx.scene.control.ListView
import javafx.scene.control.TabPane
import javafx.scene.control.TextField
import javafx.scene.control.ToggleButton
import javafx.scene.control.TreeCell
import javafx.scene.control.TreeView
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.input.MouseButton
import javafx.scene.input.MouseEvent
import javafx.scene.input.PickResult
import javafx.scene.paint.Color
import javafx.scene.text.Font
import javafx.scene.text.FontPosture
import javafx.scene.text.Text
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
import p.studio.api.project.ProjectTarget
import p.studio.api.session.ProjectHighlightContext
import p.studio.api.session.ProjectHighlightSource
import p.studio.api.session.ProjectHighlightSourceRole
import p.studio.api.session.ProjectHighlightView
import p.studio.api.session.ProjectSessionFactory
import p.studio.api.shipper.Shipper
import p.studio.app.StudioApplicationConfiguration
import p.studio.app.mcp.LocalMcpServer
import p.studio.app.mcp.stdio.StudioMcpStdio
import p.studio.app.runtime.studio.StudioRuntimeGateway
import p.studio.core.execution.DefaultExecutionControllerFactory
import p.studio.core.project.ProjectAccessRegistry
import p.studio.core.project.ProjectLocalStudioSetupStore
import p.studio.language.api.DiagnosticLanguage
import p.studio.language.api.HighlightLanguage
import p.studio.language.api.LanguageCatalog
import p.studio.language.api.LanguageProvider
import p.studio.language.api.LexicalDocument
import p.studio.language.api.LexicalLanguage
import p.studio.language.api.LexicalSegment
import p.studio.ui.javafx.appearance.PresentationSettings
import p.studio.ui.javafx.appearance.Theme
import p.studio.ui.javafx.code.CodeWorkspace
import p.studio.ui.javafx.preferences.SettingsStore
import p.studio.ui.javafx.window.StudioWindowCoordinator
import p.studio.ui.javafx.window.WindowResources
import spock.lang.Requires
import spock.lang.Specification

/**
 * Exercises the new editor in the real Studio window.
 * Requires a graphical desktop session.
 */
@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class StudioEditorIntegrationSpec extends Specification {
	def 'new editor saves and follows external changes while MCP controls the project'() {
		given:
		def input = null
		def inputReader = null
		def output = null
		def outputReader = null
		def server = null
		def activity = null
		def automation = null
		def returnedControl = false
		def gate = new LexicalGate()
		def highlightGate = new HighlightGate()
		def realHighlightGate = new HighlightGate()
		def diagnosticGate = new DiagnosticGate()
		def root = Files.createTempDirectory('studio-editor-integration').toRealPath()
		def original = 'fn sample(value: int) -> int { return value + missing; }\nfn original() -> void {}\nfn one() -> void {}\nfn two() -> void {}\nfn three() -> void {}\n[Frame] fn frame() -> void {}\n'
		def changed = original.replace('original', 'edited')
		def r2 = '// externalR2\n' + original
		def r3 = original.replace('original', 'externalR3')
		def oldHome = System.getProperty('user.home')
		def oldLocale = Locale.default
		Locale.setDefault(Locale.ENGLISH)
		System.setProperty('user.home', root.toString())
		def context = new SpringApplicationBuilder(StudioApplicationConfiguration).web(WebApplicationType.NONE).headless(false).run()
		DesktopTestPlatform.start()
		def catalog = context.getBean(ProjectCatalog)
		def project = catalog.createProject(new ProjectCreationRequest('Editor', root, 'pbs', 1, ProjectTarget.Game, 'src', 4, null))
		Path source = project.rootPath().resolve('src/main.pbs')
		Files.writeString(source, original)
		Files.writeString(project.rootPath().resolve('src/mod.barrel'), '')
		def mathDir = Files.createDirectories(project.rootPath().resolve('src/math'))
		def dependency = mathDir.resolve('types.pbs')
		Files.writeString(dependency, 'declare struct Point(x: int);\nfn target() -> int { return 1; }\n')
		Files.writeString(mathDir.resolve('mod.barrel'), 'pub struct Point;\npub fn target() -> int;\n')
		def firstClosed = project.rootPath().resolve('src/first.pbs')
		def secondClosed = project.rootPath().resolve('src/second.pbs')
		def thirdClosed = project.rootPath().resolve('src/third.pbs')
		Files.writeString(firstClosed, 'import { target } from @Editor:math;\nfn firstUse() -> int { return target(); }\n')
		Files.writeString(secondClosed, 'import { target } from @Editor:math;\nfn secondUse() -> int { return target(); }\n')
		Files.writeString(thirdClosed, 'import { target } from @Editor:math;\nfn thirdUse() -> int { return target(); }\n')
		Files.writeString(project.rootPath().resolve('src/focus.pbs'), 'import { target } from @Editor:math;\nfn focusUse() -> int { return target(); }\n')
		def pair = fx {
			def newStage = new Stage()
			def factory = context.getBean(p.studio.app.StudioUiFactory)
			def provider = context.getBean(LanguageCatalog).find('pbs').orElseThrow()
			def language = provider.lexical().orElseThrow()
			def wrapped = [id: {
					'pbs'
				}, lexical: {
					Optional.of(gate.wrap(language))
				}, highlight: {
					Optional.of(highlightGate.wrap(realHighlightGate.wrap(provider.highlight().orElseThrow())))
				}, diagnostics: {
					provider.diagnostics().map { diagnosticGate.wrap(it) }
				}, completion: {
					provider.completion()
				}, signatureHelp: {
					provider.signatureHelp()
				}, hover: {
					provider.hover()
				}, declaration: {
					provider.declaration()
				}, references: {
					provider.references()
				}, highlightThemes: {
					provider.highlightThemes()
				}] as LanguageProvider
			factory.setEditorLanguages(new LanguageCatalog([wrapped]))
			factory.prepareInteractive()
			def newWindow = factory.createInteractive(newStage)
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
				((TreeView) stage.scene.lookup('#code-sources-tree'))?.root?.children?.size() > 0
			}
		}
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-sources-tree')
			((TextField) tree.parent.lookup('.text-field')).text = 'main.pbs'
			tree.scrollTo(0)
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
		def editor = fx { tab.content.lookup('.code-editor') }
		// Signature help follows an outer call after an unresolved nested call.
		def signatureDraft = 'fn outer(value: int) {} fn test() { outer(); }'
		def insertionOffset = signatureDraft.lastIndexOf('outer(') + 'outer('.length()
		def nestedCall = 'missing()'
		def nestedDraft = signatureDraft.substring(0, insertionOffset) + nestedCall + signatureDraft.substring(insertionOffset)
		def nestedCaret = insertionOffset + 'missing('.length()
		def outerCallEnd = insertionOffset + nestedCall.length()
		fx {
			editor.replaceText(signatureDraft)
			stage.toFront()
			stage.requestFocus()
			editor.requestFocus()
			editor.moveTo(insertionOffset)
		}
		await { fx { editor.focused && stage.focused } }
		fx {
			def consume = { KeyEvent event ->
				event.consume()
			} as javafx.event.EventHandler
			editor.addEventFilter(KeyEvent.KEY_TYPED, consume)
			try {
				editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, '(', '(', KeyCode.UNDEFINED, false, false, false, false))
			} finally {
				editor.removeEventFilter(KeyEvent.KEY_TYPED, consume)
			}
		}
		await {
			fx {
				Window.windows.any {
					it.showing && it.scene?.lookup('#editor-signature-help')?.lookup('.label')?.text?.contains('outer(')
				}
			}
		}
		fx {
			editor.insertText(insertionOffset, nestedCall)
			editor.moveTo(nestedCaret)
		}
		await {
			fx {
				// The edit hides the popup immediately. The empty-result callback arms the return.
				def signatureHelp = stage.scene.lookup('#code-canvas').@signatureHelp
				editor.text == nestedDraft && editor.caretPosition == nestedCaret &&
						!signatureHelp.@tracking && signatureHelp.@state.@pendingReturn
			}
		}
		fx {
			assert !Window.windows.any {
				it.showing && it.scene?.lookup('#editor-signature-help') != null
			}
			editor.moveTo(outerCallEnd)
		}
		await {
			fx {
				Window.windows.any {
					it.showing && it.scene?.lookup('#editor-signature-help')?.lookup('.label')?.text?.contains('outer(')
				}
			}
		}
		// Completion and parameter help remain visible together without covering each other.
		fx {
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.SPACE, false, true, false, false))
		}
		await {
			fx {
				def completionWindow = Window.windows.find {
					it.showing && it.scene?.lookup('#code-completion') != null
				}
				def signatureWindow = Window.windows.find {
					it.showing && it.scene?.lookup('#editor-signature-help') != null
				}
				completionWindow != null && signatureWindow != null &&
						(completionWindow.x + completionWindow.width <= signatureWindow.x ||
						signatureWindow.x + signatureWindow.width <= completionWindow.x ||
						completionWindow.y + completionWindow.height <= signatureWindow.y ||
						signatureWindow.y + signatureWindow.height <= completionWindow.y)
			}
		}
		fx {
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ESCAPE, false, false, false, false))
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ESCAPE, false, false, false, false))
		}
		// PBS declares the dot trigger for member completion.
		def memberDraft = 'import { Pad } from @sdk:input;\nfn main() { Pad; }\n'
		fx {
			editor.replaceText(memberDraft)
			editor.moveTo(memberDraft.lastIndexOf('Pad') + 'Pad'.length())
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, '.', '.', KeyCode.UNDEFINED, false, false, false, false))
		}
		await {
			fx {
				editor.text == memberDraft.replace('Pad;', 'Pad.;') && Window.windows.any { popup ->
					def list = popup.showing ? popup.scene?.lookup('#code-completion') : null
					list?.items?.any { it.toString().contains('label=down') }
				}
			}
		}
		// The document differs from disk, and the caret is inside the incomplete member.
		def completionDraft = 'import { Pad, Button } from @sdk:input;\nfn main() -> bool { return Pad.draft(Button.Right); }\n'
		fx {
			editor.replaceText(completionDraft)
			editor.moveTo(completionDraft.indexOf('draft') + 1)
			stage.toFront()
			stage.requestFocus()
			editor.requestFocus()
		}
		// Completion requires both editor and window focus on the desktop.
		await { fx { editor.focused && stage.focused } }
		assert Files.readString(source) == original
		fx {
			// Synthetic key events exercise the editor's shortcut and acceptance handlers.
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.SPACE, false, true, false, false))
		}
		await {
			fx {
				Window.windows.any {
					it.showing && it.scene?.lookup('#code-completion') instanceof ListView
				}
			}
		}
		def initialChoice = fx {
			((ListView) Window.windows.find {
				it.showing && it.scene?.lookup('#code-completion') != null
			}.scene.lookup('#code-completion')).items[0]
		}
		fx {
			// Consume the synthetic event after the completion filter, then apply its edit explicitly.
			def consume = { KeyEvent event ->
				event.consume()
			} as javafx.event.EventHandler
			editor.addEventFilter(KeyEvent.KEY_TYPED, consume)
			try {
				editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, 'o', 'o', KeyCode.UNDEFINED, false, false, false, false))
				editor.replaceSelection('o')
			} finally {
				editor.removeEventFilter(KeyEvent.KEY_TYPED, consume)
			}
			assert editor.text == completionDraft.replace('draft', 'doraft')
			assert Window.windows.any {
				it.showing && it.scene?.lookup('#code-completion') instanceof ListView
			}
		}
		await {
			fx {
				def popup = Window.windows.find {
					it.showing && it.scene?.lookup('#code-completion') instanceof ListView
				}
				def list = popup?.scene?.lookup('#code-completion') as ListView
				list != null && !list.items.empty && !list.items[0].is(initialChoice)
			}
		}
		fx {
			def list = (ListView) Window.windows.find {
				it.showing && it.scene?.lookup('#code-completion') != null
			}.scene.lookup('#code-completion')
			assert list.items.size() == 1
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.TAB, false, false, false, false))
			assert editor.text == completionDraft.replace('draft', 'down')
			editor.undo()
			assert editor.text == completionDraft.replace('draft', 'doraft')
			editor.moveTo(editor.text.indexOf('doraft') + 2)
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.SPACE, false, true, false, false))
		}
		await {
			fx {
				Window.windows.any {
					it.showing && it.scene?.lookup('#code-completion') instanceof ListView
				}
			}
		}
		fx {
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
			assert editor.text == completionDraft.replace('draft', 'downraft')
			editor.undo()
			assert editor.text == completionDraft.replace('draft', 'doraft')
			editor.moveTo(editor.text.indexOf('doraft') + 2)
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.SPACE, false, true, false, false))
		}
		await {
			fx {
				Window.windows.any {
					it.showing && it.scene?.lookup('#code-completion')?.items?.size() == 1
				}
			}
		}
		def beforeDeletion = fx {
			Window.windows.find {
				it.showing && it.scene?.lookup('#code-completion') != null
			}.scene.lookup('#code-completion').items[0]
		}
		fx {
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.BACK_SPACE, false, false, false, false))
		}
		await {
			fx {
				editor.text == completionDraft && Window.windows.any { popup ->
					def list = popup.showing ? popup.scene?.lookup('#code-completion') : null
					list?.items?.any {
						!it.is(beforeDeletion) && it.toString().contains('label=down')
					}
				}
			}
		}
		fx {
			editor.replaceText(original)
		}
		assert Files.readString(source) == original
		def keywordClass = 'code-token-' + UUID.nameUUIDFromBytes('key:pbs-keyword'.getBytes('UTF-8'))
		def commentClass = 'code-token-' + UUID.nameUUIDFromBytes('key:pbs-comment'.getBytes('UTF-8'))
		def semanticClass = { String key ->
			'code-token-' + UUID.nameUUIDFromBytes(('key:' + key).getBytes('UTF-8'))
		}
		def session = fx { window.projectSession() }
		def navigateWithStaleRetry = { int position, Closure arrived ->
			boolean done = false
			for (int attempt = 0; attempt < 3 && !done; attempt++) {
				fx {
					editor.moveTo(position)
					def mac = System.getProperty('os.name').toLowerCase(Locale.ROOT).contains('mac')
					editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.B, false, !mac, false, mac))
				}
				await {
					fx {
						arrived() || stage.scene.root.lookupAll('.label').any {
							it.text in [
								'The source changed. Please try navigation again.',
								'O código mudou. Tente navegar novamente.'
							]
						}
					}
				}
				done = fx { arrived() }
			}
			assert done
		}
		// Navigate from an unsaved buffer to a declaration in another source.
		def navigationText = 'import { target } from @Editor:math;\nfn navigate() -> int { return target(); }\n'
		fx { editor.replaceText(navigationText) }
		await {
			fx {
				editor.text == navigationText && editor.getStyleOfChar(navigationText.lastIndexOf('target')).contains(semanticClass('pbs-function'))
			}
		}
		navigateWithStaleRetry(navigationText.lastIndexOf('target') + 1) {
			activeTab(stage)?.tooltip?.text?.contains('src/math/types.pbs')
		}
		def promotionGate = new PromotionGate(session.highlightContext().orElseThrow(), thirdClosed)
		fx {
			((CodeWorkspace) stage.scene.lookup('#code-workspace')).configureHighlightContext(promotionGate)
		}
		// Both documents have unsaved edits; the imported alias resolves to the same declaration.
		def dependencyTab = fx { activeTab(stage) }
		def dependencyEditor = fx { dependencyTab.content.lookup('.code-editor') }
		def dependencyDisk = Files.readString(dependency)
		def dependencyDraft = dependencyDisk + 'fn localUse() -> int { return target(); }\n'
		def aliasDraft = 'import { target as Alias } from @Editor:math;\nfn aliasUse() -> int { return Alias(); }\n'
		fx {
			dependencyEditor.replaceText(dependencyDraft)
			((TabPane) tab.tabPane).selectionModel.select(tab)
			editor.replaceText(aliasDraft)
		}
		await { fx { activeTab(stage).is(tab) && editor.text == aliasDraft } }
		fx {
			editor.moveTo(aliasDraft.lastIndexOf('Alias') + 1)
			// Synthetic keyboard event, not a native macOS key gesture.
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.F12, true, false, false, false))
		}
		await {
			fx {
				def status = (Label) stage.scene.lookup('#code-references-status')
				status != null && !(status.text in [
					'Searching references…',
					'Buscando referências…'
				])
			}
		}
		def aliasResults = fx {
			def tree = (TreeView) stage.scene.lookup('#code-references-tree')
			def uses = tree?.root?.children?.find {
				it.value.toString() in ['Usages', 'Usos']
			}
			[status: ((Label) stage.scene.lookup('#code-references-status')).text,
				groups: uses?.children?.collect { group ->
					[path: group.value.toString(), rows: group.children.collect {
							it.value.toString()
						}]
				} ?: []]
		}
		assert aliasResults.groups.any {
			it.rows.any { row ->
				row.contains('aliasUse')
			}
		}: aliasResults
		assert aliasResults.groups.any {
			it.rows.any { row ->
				row.contains('localUse')
			}
		}: aliasResults
		assert Files.readString(source) == original
		assert Files.readString(dependency) == dependencyDisk
		assert aliasResults.groups.any {
			it.rows.any { row ->
				row.contains('firstUse')
			}
		}: aliasResults
		assert aliasResults.groups.any {
			it.rows.any { row ->
				row.contains('secondUse')
			}
		}: aliasResults
		assert fx {
			!((TabPane) stage.scene.lookup('#code-document-tabs')).tabs.any {
				it.tooltip?.text?.contains('src/first.pbs') || it.tooltip?.text?.contains('src/second.pbs')
			}
		}
		// Two synthetic Enter events open different closed results from the same search.
		for (def destination : [
					[name: 'firstUse', path: 'src/first.pbs'],
					[name: 'secondUse', path: 'src/second.pbs']
				]) {
			fx {
				def status = ((Label) stage.scene.lookup('#code-references-status')).text
				assert !(status in [
					'Results are out of date',
					'Resultados desatualizados'
				]): status
				def tree = (TreeView) stage.scene.lookup('#code-references-tree')
				def uses = tree.root.children.find {
					it.value.toString() in ['Usages', 'Usos']
				}
				def result = uses.children.collectMany {
					it.children
				}.find {
					it.value.toString().contains(destination.name)
				}
				assert result != null
				tree.selectionModel.select(result)
				tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
			}
			await { fx { activeTab(stage)?.tooltip?.text?.contains(destination.path) } }
		}
		// Hold promotion after the replacement view was captured, then invalidate another buffer.
		fx { ((TabPane) tab.tabPane).selectionModel.select(tab) }
		def originalCaret = fx { editor.caretPosition }
		promotionGate.armed = true
		try {
			fx {
				def tree = (TreeView) stage.scene.lookup('#code-references-tree')
				def uses = tree.root.children.find {
					it.value.toString() in ['Usages', 'Usos']
				}
				def result = uses.children.collectMany {
					it.children
				}.find {
					it.value.toString().contains('thirdUse')
				}
				assert result != null
				tree.selectionModel.select(result)
				tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
			}
			assert promotionGate.reached.await(15, TimeUnit.SECONDS)
			assert promotionGate.replacementSeen
			fx { dependencyEditor.replaceText(dependencyDraft + '// promotion race\n') }
		} finally {
			promotionGate.release.countDown()
		}
		await {
			fx {
				stage.scene.root.lookupAll('.label').any {
					it.text in [
						'The source changed. Please try navigation again.',
						'O código mudou. Tente navegar novamente.'
					]
				}
			}
		}
		assert fx {
			((Label) stage.scene.lookup('#code-references-status')).text in [
				'Results are out of date',
				'Resultados desatualizados'
			]
		}
		assert fx {
			activeTab(stage).is(tab) && editor.caretPosition == originalCaret
		}
		fx { ((ButtonBase) stage.scene.lookup('#code-references-refresh')).fire() }
		await {
			fx {
				!(((Label) stage.scene.lookup('#code-references-status')).text in [
					'Results are out of date',
					'Resultados desatualizados',
					'Searching references…',
					'Buscando referências…'
				])
			}
		}
		fx { dependencyEditor.replaceText(dependencyDraft) }
		await {
			fx {
				((Label) stage.scene.lookup('#code-references-status')).text in [
					'Results are out of date',
					'Resultados desatualizados'
				]
			}
		}
		fx { ((ButtonBase) stage.scene.lookup('#code-references-refresh')).fire() }
		await {
			fx {
				!(((Label) stage.scene.lookup('#code-references-status')).text in [
					'Results are out of date',
					'Resultados desatualizados',
					'Searching references…',
					'Buscando referências…'
				])
			}
		}
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-references-tree')
			def uses = tree.root.children.find {
				it.value.toString() in ['Usages', 'Usos']
			}
			def result = uses.children.collectMany {
				it.children
			}.find {
				it.value.toString().contains('localUse')
			}
			tree.selectionModel.select(result)
			tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
		}
		await {
			fx {
				activeTab(stage).is(dependencyTab) && dependencyEditor.caretPosition == dependencyDraft.lastIndexOf('target')
			}
		}
		fx { ((TabPane) tab.tabPane).selectionModel.select(tab) }
		await { fx { activeTab(stage).is(tab) } }
		// Navigate to a real installed CORE source using its source identity.
		def sdkNavigationText = 'import { Color } from @core:color; fn navigate() -> Color { return Color.rgb(1, 2, 3); }\n'
		fx { editor.replaceText(sdkNavigationText) }
		await {
			fx {
				editor.getStyleOfChar(sdkNavigationText.lastIndexOf('Color')).contains(semanticClass('pbs-struct')) || editor.getStyleOfChar(sdkNavigationText.lastIndexOf('Color')).contains(semanticClass('pbs-builtin-type'))
			}
		}
		assert fx {
			!((TabPane) stage.scene.lookup('#code-document-tabs')).tabs.any {
				it.tooltip?.text?.startsWith('Core / color/main.pbs ·')
			}
		}
		// Synthetic Shift+F12 searches the unsaved buffer against the installed CORE declaration.
		fx {
			editor.moveTo(sdkNavigationText.lastIndexOf('Color') + 1)
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.F12, true, false, false, false))
		}
		await {
			fx {
				def tree = (TreeView) stage.scene.lookup('#code-references-tree')
				tree != null && tree.root.children.any {
					it.value.toString() in ['Declaration', 'Declaração'] && !it.children.empty
				} &&
				tree.root.children.any {
					it.value.toString() in ['Usages', 'Usos'] && !it.children.empty
				}
			}
		}
		assert Files.readString(source) == original
		// Open the declaration via the results panel while the CORE tab is initially closed.
		fx { editor.requestFocus() }
		await { fx { stage.focused && editor.focused } }
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-references-tree')
			def declaration = tree.root.children.find {
				it.value.toString() in ['Declaration', 'Declaração']
			}.children.first()
			def status = ((Label) stage.scene.lookup('#code-references-status')).text
			assert !(status in [
				'Results are out of date',
				'Resultados desatualizados'
			]): status
			assert declaration.value.toString().contains('declare builtin type Color'): declaration.value.toString()
			tree.selectionModel.select(declaration)
			tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
			tree.requestFocus()
			assert tree.focused
		}
		await {
			fx {
				def t = activeTab(stage); def e = t?.content?.lookup('.code-editor')
				t?.tooltip?.text?.startsWith('Core / color/main.pbs ·') && e != null && !e.editable && e.text.contains('declare builtin type Color') && e.caretPosition == e.text.indexOf('Color')
			}
		}
		// A different unsaved document changes after opening the destination. Refresh explicitly.
		fx {
			dependencyEditor.replaceText(dependencyDraft + '// changed after opening\n')
		}
		await {
			fx {
				((Label) stage.scene.lookup('#code-references-status')).text in [
					'Results are out of date',
					'Resultados desatualizados'
				]
			}
		}
		fx { ((ButtonBase) stage.scene.lookup('#code-references-refresh')).fire() }
		await {
			fx {
				def tree = (TreeView) stage.scene.lookup('#code-references-tree')
				tree.root.children.any {
					it.value.toString() in ['Declaration', 'Declaração'] && !it.children.empty
				} &&
				!(((Label) stage.scene.lookup('#code-references-status')).text in [
					'Results are out of date',
					'Resultados desatualizados',
					'Searching references…',
					'Buscando referências…'
				])
			}
		}
		fx { ((TabPane) tab.tabPane).selectionModel.select(tab) }
		await { fx { activeTab(stage).is(tab) } }
		fx { editor.replaceText(sdkNavigationText + '// changed after search\n') }
		await {
			fx {
				((Label) stage.scene.lookup('#code-references-status')).text in [
					'Results are out of date',
					'Resultados desatualizados'
				]
			}
		}
		assert fx {
			!((ButtonBase) stage.scene.lookup('#code-references-refresh')).disabled
		}
		fx {
			editor.replaceText(sdkNavigationText)
			dependencyEditor.replaceText(dependencyDisk)
		}
		// A real SDK target reached by the platform shortcut mouse gesture.
		def gfxText = 'import { Gfx } from @sdk:gfx; fn navigate() { Gfx.clear(0); }\n'
		fx { editor.replaceText(gfxText) }
		await {
			fx {
				editor.getStyleOfChar(gfxText.lastIndexOf('Gfx')).contains(semanticClass('pbs-service'))
			}
		}
		fx {
			def observed = []
			def observer = { MouseEvent event ->
				observed << [event.button, event.consumed]
			} as javafx.event.EventHandler<MouseEvent>
			editor.addEventFilter(MouseEvent.ANY, observer)
			def sendPress = { target, bounds, MouseButton button ->
				double sx = (bounds.minX + bounds.maxX) / 2
				double sy = (bounds.minY + bounds.maxY) / 2
				def scene = target.screenToLocal(sx, sy).with { target.localToScene(it) }
				def mac = System.getProperty('os.name').toLowerCase(Locale.ROOT).contains('mac')
				target.fireEvent(new MouseEvent(MouseEvent.MOUSE_PRESSED, scene.x, scene.y, sx, sy,
						button, 1, false, !mac, false, mac, button == MouseButton.PRIMARY, false,
						button == MouseButton.SECONDARY, false, false, true, new PickResult(target, scene.x, scene.y)))
			}
			def glyph = editor.getCharacterBoundsOnScreen(gfxText.lastIndexOf('Gfx'), gfxText.lastIndexOf('Gfx') + 1).orElseThrow()
			sendPress(editor, glyph, MouseButton.SECONDARY)
			def gutter = editor.lookup('.lineno')
			assert gutter != null
			sendPress(gutter, gutter.localToScreen(gutter.boundsInLocal), MouseButton.PRIMARY)
			editor.removeEventFilter(MouseEvent.ANY, observer)
			assert observed == [
				[MouseButton.SECONDARY, false],
				[MouseButton.PRIMARY, false]
			]
			assert activeTab(stage).is(tab)
		}
		fx {
			int offset = gfxText.lastIndexOf('Gfx')
			def bounds = editor.getCharacterBoundsOnScreen(offset, offset + 1).orElseThrow()
			double sx = (bounds.minX + bounds.maxX) / 2
			double sy = (bounds.minY + bounds.maxY) / 2
			def scene = editor.localToScene(editor.screenToLocal(sx, sy))
			def mac = System.getProperty('os.name').toLowerCase(Locale.ROOT).contains('mac')
			def propagated = []
			def observer = { MouseEvent event ->
				propagated << event.consumed
			} as javafx.event.EventHandler<MouseEvent>
			editor.addEventFilter(MouseEvent.ANY, observer)
			editor.fireEvent(new MouseEvent(MouseEvent.MOUSE_PRESSED, scene.x, scene.y, sx, sy,
					MouseButton.PRIMARY, 1, false, !mac, false, mac, true, false, false,
					false, false, true, new PickResult(editor, scene.x, scene.y)))
			editor.removeEventFilter(MouseEvent.ANY, observer)
			assert propagated == [true]
		}
		await {
			fx {
				def destination = activeTab(stage); def targetEditor = destination?.content?.lookup('.code-editor')
				destination?.tooltip?.text?.startsWith('SDK / gfx/main.pbs ·') && targetEditor != null && !targetEditor.editable && targetEditor.text.contains('declare service Gfx') && targetEditor.caretPosition == targetEditor.text.indexOf('Gfx', targetEditor.text.indexOf('declare service'))
			}
		}
		// Hover a declaration in the installed, read-only SDK source.
		fx {
			def sdkEditor = activeTab(stage).content.lookup('.code-editor')
			sdkEditor.requestFollowCaret()
		}
		await {
			fx {
				def sdkEditor = activeTab(stage).content.lookup('.code-editor')
				def offset = sdkEditor.text.indexOf('Gfx', sdkEditor.text.indexOf('declare service')) + 1
				sdkEditor.getCharacterBoundsOnScreen(offset, offset + 1).isPresent()
			}
		}
		fx {
			def sdkEditor = activeTab(stage).content.lookup('.code-editor')
			def offset = sdkEditor.text.indexOf('Gfx', sdkEditor.text.indexOf('declare service')) + 1
			def bounds = sdkEditor.getCharacterBoundsOnScreen(offset, offset + 1).orElseThrow()
			double sx = (bounds.minX + bounds.maxX) / 2
			double sy = (bounds.minY + bounds.maxY) / 2
			def scenePoint = sdkEditor.localToScene(sdkEditor.screenToLocal(sx, sy))
			sdkEditor.fireEvent(new MouseEvent(MouseEvent.MOUSE_MOVED, scenePoint.x, scenePoint.y, sx, sy,
					MouseButton.NONE, 0, false, false, false, false, false, false, false,
					false, false, true, new PickResult(sdkEditor, scenePoint.x, scenePoint.y)))
		}
		await {
			fx {
				Window.windows.any {
					it.showing && it.scene?.lookup('#editor-hover')?.accessibleHelp?.contains('clear(color: Color)')
				}
			}
		}
		fx {
			def sdkEditor = activeTab(stage).content.lookup('.code-editor')
			sdkEditor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ESCAPE, false, false, false, false))
		}
		fx {
			def sdkEditor = activeTab(stage).content.lookup('.code-editor')
			sdkEditor.requestFocus()
			sdkEditor.moveTo(sdkEditor.text.indexOf('Gfx', sdkEditor.text.indexOf('declare service')) + 1)
			sdkEditor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.F1, false, false, false, false))
		}
		await {
			fx {
				stage.scene.lookup('#code-show-right-top')?.selected &&
						stage.scene.lookup('#code-right-top')?.lookupAll('.markdown-text')?.any {
							it.text?.contains('clear(color: Color)')
						}
			}
		}
		fx { ((TabPane) tab.tabPane).selectionModel.select(tab) }
		await { fx { activeTab(stage).is(tab) } }
		def aliasText = 'import { target as chosen } from @Editor:math; fn navigate() -> int { return chosen(); }\n'
		fx { editor.replaceText(aliasText) }
		await {
			fx {
				editor.getStyleOfChar(aliasText.lastIndexOf('chosen')).contains(semanticClass('pbs-function'))
			}
		}
		navigateWithStaleRetry(aliasText.lastIndexOf('chosen') + 1) {
			Window.windows.any {
				it instanceof ContextMenu && it.showing && it.id == 'code-definition-targets' && it.items.size() == 2
			}
		}
		fx {
			((ContextMenu) Window.windows.find {
				it instanceof ContextMenu && it.showing && it.id == 'code-definition-targets'
			}).hide()
		}
		fx { editor.replaceText(original) }
		assert session.documents().orElseThrow().class.name == 'p.studio.core.session.ProjectDocumentAdapter'
		await {
			fx {
				editor.text == original && editor.getStyleOfChar(0).contains(keywordClass)
			}
		}
		// Use the installed PBS sources through the actual project context.
		def bundledReferences = 'import { RED, Color } from @core:color; import { Gfx } from @sdk:gfx; rom Sample {} fn f() -> Color { return Color.rgb(1, 2, 3); }\n'
		fx { editor.replaceText(bundledReferences) }
		await {
			fx {
				editor.getStyleOfChar(bundledReferences.indexOf('RED')).contains(semanticClass('pbs-const')) &&
						editor.getStyleOfChar(bundledReferences.indexOf('Gfx')).contains(semanticClass('pbs-service')) &&
						editor.getStyleOfChar(bundledReferences.indexOf('rom Sample')).contains(keywordClass) &&
						editor.getStyleOfChar(bundledReferences.indexOf('rgb')).contains(semanticClass('pbs-method'))
			}
		}
		// Vec2 must be imported explicitly even when GameObject's signatures refer to it.
		def typesAndFields = '''import { GameObject } from @core:scene/arena;
import { Vec2 } from @core:math;
fn project(x: float, y: float) -> Vec2 {
  let count: int = 1;
  let label: str = "test";
  let ss: Vec2 = new Vec2(x, y);
  let left = ss.x;
  let top = ss.y;
  return ss;
}
'''
		fx { editor.replaceText(typesAndFields) }
		await {
			fx {
				def typeStyle = semanticClass('pbs-builtin-type')
				def parameterStyle = semanticClass('pbs-parameter')
				def fieldStyle = semanticClass('pbs-field')
				['float', 'int', 'str', 'Vec2'].every {
					editor.getStyleOfChar(typesAndFields.indexOf(it)).contains(typeStyle)
				} &&
				[
					'x: float',
					'y: float',
					'x, y'
				].every {
					editor.getStyleOfChar(typesAndFields.indexOf(it)).contains(parameterStyle)
				} &&
				editor.getStyleOfChar(typesAndFields.indexOf('x, y') + 3).contains(parameterStyle) &&
				editor.getStyleOfChar(typesAndFields.indexOf('ss.x') + 3).contains(fieldStyle) &&
				editor.getStyleOfChar(typesAndFields.indexOf('ss.y') + 3).contains(fieldStyle)
			}
		}
		fx { editor.replaceText(original) }
		// The real diagnostics provider underlines the unexpected token during partial analysis.
		def syntaxError = 'fn broken() { clamp(1,1,1)); }'
		def unexpectedParen = syntaxError.indexOf('));') + 1
		fx {
			((ToggleButton) stage.scene.lookup('#code-show-problems')).fire()
			editor.replaceText(syntaxError)
		}
		try {
			await {
				fx {
					def list = (ListView) stage.scene.lookup('#code-problems-list')
					list != null && !list.items.empty &&
							partialState(((Label) stage.scene.lookup('#code-problems-context')).text) &&
							editor.pseudoClassStates*.pseudoClassName.contains('diagnostics-current') &&
							editor.getStyleOfChar(unexpectedParen).contains('code-diagnostic-error')
				}
			}
		} catch (AssertionError failure) {
			def observed = fx {
				[context: ((Label) stage.scene.lookup('#code-problems-context')).text, items: ((ListView) stage.scene.lookup('#code-problems-list')).items.toString(), calls: diagnosticGate.calls.get()]
			}
			throw new AssertionError("Diagnostics did not arrive: ${observed}", failure)
		}
		fx { editor.replaceText('fn repaired() {}\n') }
		try {
			await {
				fx {
					def state = ((Label) stage.scene.lookup('#code-problems-status')).text.toLowerCase()
					((ListView) stage.scene.lookup('#code-problems-list')).items.empty &&
							(partialState(state) || state.contains('no problems reported') || state.contains('nenhum problema relatado'))
				}
			}
		} catch (AssertionError failure) {
			def observed = fx {
				[context: ((Label) stage.scene.lookup('#code-problems-context')).text, status: ((Label) stage.scene.lookup('#code-problems-status')).text, items: ((ListView) stage.scene.lookup('#code-problems-list')).items.toString(), calls: diagnosticGate.calls.get()]
			}
			throw new AssertionError("Repair diagnostics did not arrive: ${observed}", failure)
		}
		def missingImports = 'import { RED } from @core:color; import { GameObject } from @core:scene/arena; fn f(p: Vec2) -> Color { return Color.rgb(1, 2, 3); }\n'
		fx { editor.replaceText(missingImports) }
		await {
			fx {
				def list = (ListView) stage.scene.lookup('#code-problems-list')
				list.items.any {
					it.toString().contains('E_SEM_UNRESOLVED_TYPE') && it.toString().contains('Vec2')
				} &&
				list.items.any {
					it.toString().contains('E_SEM_UNRESOLVED_TYPE') && it.toString().contains('Color')
				} &&
				!editor.getStyleOfChar(missingImports.indexOf('Vec2')).contains(semanticClass('pbs-builtin-type')) &&
				!editor.getStyleOfChar(missingImports.indexOf('Color')).contains(semanticClass('pbs-builtin-type'))
			}
		}
		def explicitImports = 'import { RED, Color } from @core:color; import { GameObject } from @core:scene/arena; import { Vec2 } from @core:math; fn f(p: Vec2) -> Color { return Color.rgb(1, 2, 3); }\n'
		fx { editor.replaceText(explicitImports) }
		await {
			fx {
				def list = (ListView) stage.scene.lookup('#code-problems-list')
				!list.items.any { it.toString().contains('E_SEM_UNRESOLVED_TYPE') } &&
				editor.getStyleOfChar(explicitImports.lastIndexOf('Vec2')).contains(semanticClass('pbs-builtin-type')) &&
				editor.getStyleOfChar(explicitImports.lastIndexOf('Color')).contains(semanticClass('pbs-builtin-type')) &&
				editor.getStyleOfChar(explicitImports.indexOf('rgb')).contains(semanticClass('pbs-method'))
			}
		}
		// A type error must reach the real editor through the PBS semantic analysis.
		fx { editor.replaceText('fn wrong() -> int { return true; }\n') }
		await {
			fx {
				((ListView) stage.scene.lookup('#code-problems-list')).items.any {
					it.toString().contains('E_SEM_RETURN_TYPE_MISMATCH')
				}
			}
		}
		fx { editor.replaceText('fn wrong() -> int { return 1; }\n') }
		await {
			fx {
				((ListView) stage.scene.lookup('#code-problems-list')).items.empty
			}
		}
		// Resolve the return type from a different source module in the real project.
		fx {
			editor.replaceText('import { target } from @Editor:math; fn wrong() -> bool { return target(); }\n')
		}
		await {
			fx {
				((ListView) stage.scene.lookup('#code-problems-list')).items.any {
					it.toString().contains('E_SEM_RETURN_TYPE_MISMATCH')
				}
			}
		}
		fx {
			editor.replaceText('import { target } from @Editor:math; fn wrong() -> int { return target(); }\n')
		}
		await {
			fx {
				((ListView) stage.scene.lookup('#code-problems-list')).items.empty
			}
		}
		diagnosticGate.arm()
		fx { editor.replaceText('fn broken(') }
		assert diagnosticGate.oldReady.await(15, TimeUnit.SECONDS)
		fx { editor.replaceText('fn repaired() {}\n') }
		diagnosticGate.releaseOld.countDown()
		assert diagnosticGate.latestReady.await(15, TimeUnit.SECONDS)
		assert fx {
			((ListView) stage.scene.lookup('#code-problems-list')).items.empty
		}
		diagnosticGate.releaseLatest.countDown()
		await {
			fx {
				def state = ((Label) stage.scene.lookup('#code-problems-context')).text.toLowerCase()
				((ListView) stage.scene.lookup('#code-problems-list')).items.empty && !state.contains('analyzing') && !state.contains('analisando')
			}
		}
		fx { editor.replaceText(original) }
		// Verify the actual JavaFX text and selection after CSS/layout, including a live theme change.
		def paletteSource = 'fn f() { missing; 42; "hello"; } // comment\n'
		fx { editor.replaceText(paletteSource) }
		await {
			fx {
				editor.getStyleOfChar(paletteSource.indexOf('//')).contains(commentClass)
			}
		}
		def contextField = window.class.getDeclaredField('context')
		contextField.accessible = true
		def appearance = contextField.get(window)
		def italicFamily = fx {
			Font.families.find {
				Font.font(it, FontPosture.ITALIC, 14).style.toLowerCase().contains('italic')
			}
		}
		assert italicFamily != null
		for (def palette : [
					[
						Theme.DARK,
						'#7fb8ff',
						'#d8b86a',
						'#ff8cc6',
						'#8b949e',
						'#d9e2ec',
						'#2f3f5b',
						'#6b7f99',
						'#7ee787'
					],
					[
						Theme.LIGHT,
						'#155c9e',
						'#6e4b10',
						'#8a2456',
						'#56606d',
						'#302a3b',
						'#e6dbed',
						'#5f536a',
						'#23613b'
					]
				]) {
			fx {
				appearance.update(appearance.settings().withTheme(palette[0]))
				editor.selectRange(0, 2)
				stage.scene.root.applyCss()
				stage.scene.root.layout()
			}
			await {
				fx {
					renderedText(editor, 'fn')?.fill == Color.web(palette[1]) && renderedText(editor, 'f')?.fill == Color.web(palette[8])
				}
			}
			fx {
				// Check CSS using an italic-capable font in one FX turn: the Studio's
				// asynchronous font configuration can otherwise overwrite this test style.
				def previousStyle = editor.style
				editor.style = "-fx-font-family: '${italicFamily.replace("'", "\\'")}';"
				stage.scene.root.applyCss()
				stage.scene.root.layout()
				assert activeTab(stage).is(tab)
				assert renderedText(editor, 'fn').fill == Color.web(palette[1])
				assert renderedText(editor, 'f').fill == Color.web(palette[8])
				assert renderedText(editor, '"hello"').fill == Color.web(palette[2])
				assert renderedText(editor, '42').fill == Color.web(palette[3])
				assert renderedText(editor, '// comment').fill == Color.web(palette[4])
				assert renderedText(editor, '// comment').font.style.toLowerCase().contains('italic')
				assert renderedText(editor, 'missing').fill == Color.web(palette[5])
				assert editor.lookupAll('.selection').any {
					it.fill == Color.web(palette[6])
				}
				assert editor.lookupAll('.lineno').any {
					it instanceof Label && it.textFill == Color.web(palette[7])
				}
				editor.style = previousStyle
			}
		}
		fx { editor.replaceText(original) }
		await { fx { editor.getStyleOfChar(0).contains(keywordClass) } }

		// The real opened document receives confirmed syntax and local-reference styling.
		def parameterClass = semanticClass('pbs-parameter')
		def functionClass = semanticClass('pbs-function')
		await {
			fx {
				editor.getStyleOfChar(original.indexOf('sample')).contains(functionClass) &&
						editor.getStyleOfChar(original.indexOf('value')).contains(parameterClass)
						&& editor.getStyleOfChar(original.lastIndexOf('value')).contains(parameterClass)
			}
		}
		assert fx {
			def unresolved = editor.getStyleOfChar(original.indexOf('missing'))
			!unresolved.contains(parameterClass) && !unresolved.contains(functionClass)
		}
		fx { editor.replaceText(editor.length, editor.length, '// pendingOld\n') }
		assert gate.oldReady.await(15, TimeUnit.SECONDS)
		fx { editor.replaceText(0, 0, '// latest\n') }
		def pendingStyles = fx {
			(0..<editor.length).collect {
				editor.getStyleOfChar(it).toSet()
			}
		}
		gate.releaseOld.countDown()
		assert gate.latestReady.await(15, TimeUnit.SECONDS)
		// Drain the FX queue while the latest result is held: the old result must not paint.
		assert fx {
			(0..<editor.length).collect {
				editor.getStyleOfChar(it).toSet()
			} == pendingStyles
		}
		gate.releaseLatest.countDown()
		await {
			fx {
				editor.text.startsWith('// latest\n') && editor.getStyleOfChar(0).contains(commentClass)
			}
		}
		fx {
			editor.replaceText(0, '// latest\n'.length(), '')
			editor.replaceText(editor.length - '// pendingOld\n'.length(), editor.length, '')
		}
		await {
			fx {
				editor.text == original && editor.getStyleOfChar(0).contains(keywordClass)
			}
		}


		// Exercise the session's real solution inventory and external source observation.
		assert session.highlightContext().isPresent()
		def realImport = 'import { Point } from @Editor:math; fn f(p: Point) {}\n'
		def realStructClass = semanticClass('pbs-struct')
		fx { editor.replaceText(realImport) }
		await {
			fx {
				editor.getStyleOfChar(realImport.lastIndexOf('Point')).contains(realStructClass)
			}
		}
		realHighlightGate.arm()
		fx { editor.replaceText(editor.length, editor.length, ' ') }
		assert realHighlightGate.oldReady.await(15, TimeUnit.SECONDS)
		def dependencyChanged = new CountDownLatch(1)
		def observation = session.highlightContext().orElseThrow().observe({
			dependencyChanged.countDown()
		} as Runnable)
		Files.writeString(dependency, 'declare struct Other(x: int);\nfn target() -> int { return 1; }\n')
		assert dependencyChanged.await(15, TimeUnit.SECONDS)
		observation.close()
		await {
			fx {
				((ListView) stage.scene.lookup('#code-problems-list')).items.any {
					it.toString().contains('E_LINK_IMPORT_SYMBOL_UNRESOLVED')
				}
			}
		}
		realHighlightGate.releaseOld.countDown()
		assert realHighlightGate.latestReady.await(15, TimeUnit.SECONDS)
		assert fx {
			editor.getStyleOfChar(realImport.lastIndexOf('Point')).contains(realStructClass)
		}
		realHighlightGate.releaseLatest.countDown()
		await {
			fx {
				!editor.getStyleOfChar(realImport.lastIndexOf('Point')).contains(realStructClass) && editor.getStyleOfChar(realImport.indexOf('f(p')).contains(functionClass)
			}
		}
		fx { editor.replaceText(original) }
		await {
			fx {
				editor.text == original && editor.getStyleOfChar(0).contains(keywordClass)
			}
		}

		// Control the context independently of filesystem observation so stale analysis is deterministic.
		def highlightContext = new ControlledHighlightContext()
		def imported = 'import { Point } from @editor:math; fn f(p: Point) {}\n'
		fx {
			((CodeWorkspace) stage.scene.lookup('#code-workspace')).configureHighlightContext(highlightContext)
			editor.replaceText(imported)
		}
		await { fx { editor.text == imported } }
		await { highlightContext.captures.get()> 0 }
		def structClass = semanticClass('pbs-struct')
		await {
			fx {
				editor.getStyleOfChar(imported.lastIndexOf('Point')).contains(structClass)
			}
		}
		// A temporarily unavailable project snapshot must not erase confirmed paint.
		highlightContext.unavailable = true
		def capturesBeforeUnavailable = highlightContext.captures.get()
		fx { highlightContext.notifyChanged() }
		await { highlightContext.captures.get()> capturesBeforeUnavailable }
		fx {
			assert editor.getStyleOfChar(imported.lastIndexOf('Point')).contains(structClass)
		}
		highlightContext.unavailable = false
		fx { highlightContext.notifyChanged() }
		// Availability is unknown in this controlled view; a missing import is not confirmed as an error.
		fx {
			editor.replaceText('import { Missing } from @editor:math; fn f(p: Missing) {}\n')
		}
		await {
			fx {
				def state = ((Label) stage.scene.lookup('#code-problems-context')).text.toLowerCase()
				partialState(state) && !((ListView) stage.scene.lookup('#code-problems-list')).items.any {
					it.toString().contains('E_LINK_IMPORT_')
				}
			}
		}
		fx { editor.replaceText(imported) }
		await {
			fx {
				editor.getStyleOfChar(imported.lastIndexOf('Point')).contains(structClass)
			}
		}
		def replacementContext = new ControlledHighlightContext()
		def oldNotifications = new ArrayList<>(highlightContext.listeners)
		fx {
			((CodeWorkspace) stage.scene.lookup('#code-workspace')).configureHighlightContext(replacementContext)
		}
		assert highlightContext.unsubscribed
		// Highlight and diagnostics each capture the replacement context once.
		await { replacementContext.captures.get() >= 2 }
		def baseline = replacementContext.captures.get()
		fx { oldNotifications.each { it.run() } }
		fx { } // Drain the obsolete notification before checking for another capture.
		assert replacementContext.captures.get() == baseline
		highlightContext = replacementContext
		highlightGate.arm()
		fx { editor.replaceText(editor.length, editor.length, ' ') }
		assert highlightGate.oldReady.await(15, TimeUnit.SECONDS)
		// Keep the confirmed paint visible and accept successive edits while analysis is blocked.
		fx {
			editor.moveTo(editor.length)
			editor.replaceSelection('xy')
			assert editor.text.endsWith(' xy')
			assert editor.caretPosition == editor.length
			assert editor.getStyleOfChar(imported.lastIndexOf('Point')).contains(structClass)
		}
		highlightContext.removePoint()
		highlightGate.releaseOld.countDown()
		assert highlightGate.latestReady.await(15, TimeUnit.SECONDS)
		assert fx {
			editor.getStyleOfChar(imported.lastIndexOf('Point')).contains(structClass)
		}
		highlightGate.releaseLatest.countDown()
		await {
			fx {
				!editor.getStyleOfChar(imported.lastIndexOf('Point')).contains(structClass) && editor.getStyleOfChar(imported.indexOf('f(p')).contains(functionClass)
			}
		}
		fx { editor.replaceText(original) }
		await {
			fx {
				editor.text == original && editor.getStyleOfChar(0).contains(keywordClass)
			}
		}

		when:
		fx {
			// With no safe prefix, the prior painting remains provisional.
			editor.replaceText(0, 1, 'x')
			assert editor.getStyleOfChar(1).contains(keywordClass)
			editor.replaceText(0, 1, 'f')
		}
		await {
			fx {
				editor.text == original && editor.getStyleOfChar(0).contains(keywordClass)
			}
		}
		fx {
			// The worker cannot publish on the FX thread until this turn completes.
			def frame = editor.text.indexOf('Frame')
			def secondKeyword = editor.text.indexOf('fn frame')
			assert editor.getStyleOfChar(secondKeyword).contains(keywordClass)
			editor.replaceText(frame, frame + 1, 'f')
			assert editor.getStyleOfChar(0).contains(keywordClass)
			assert editor.getStyleOfChar(secondKeyword).contains(keywordClass)
			editor.replaceText(frame, frame + 1, 'F')
		}
		await {
			fx {
				editor.text == original && editor.getStyleOfChar(editor.text.indexOf('fn frame')).contains(keywordClass)
			}
		}
		fx {
			// Exercise consecutive full replacements before either result can paint.
			editor.replaceText(0, editor.text.length(), '// intermediate\n')
			editor.replaceText(0, editor.text.length(), changed)
		}
		await {
			fx {
				editor.text == changed && editor.getStyleOfChar(0).contains(keywordClass)
			}
		}
		await { fx { !stage.scene.lookup('#code-command-save').disabled } }
		assert Files.readString(source) == original
		fx { ((ButtonBase) stage.scene.lookup('#code-command-save')).fire() }
		await {
			Files.readString(source) == changed && fx {
				stage.scene.lookup('#code-command-save').disabled
			}
		}
		automation = session.automation()
		assert automation.prepareIntegratedServices().success()
		await {
			activity = automation.beginIntegratedActivity().toCompletableFuture().get(15, TimeUnit.SECONDS)
			activity.success() || activity.status().toString() != 'BUSY'
		}
		assert activity.success()
		input = new PipedOutputStream()
		inputReader = new PipedInputStream(input)
		outputReader = new PipedInputStream(65536)
		output = new PipedOutputStream(outputReader)
		server = Thread.startDaemon {
			StudioMcpStdio.run(project.rootPath().toRealPath(), inputReader, output)
		}
		def responseReader = outputReader.newReader('UTF-8')
		def mapper = new ObjectMapper()
		def call = { Map message ->
			input.write((mapper.writeValueAsString(message) + '\n').getBytes('UTF-8'))
			input.flush()
			mapper.readTree(responseReader.readLine())
		}
		def init = call([jsonrpc: '2.0', id: 1, method: 'initialize', params: [protocolVersion: LocalMcpServer.PROTOCOL_VERSION, capabilities: [:], clientInfo: [name: 'editor-integration', version: '1']]])
		assert !init.has('error')
		input.write((mapper.writeValueAsString([jsonrpc: '2.0', method: 'notifications/initialized']) + '\n').getBytes('UTF-8'))
		input.flush()
		def acquired = call([jsonrpc: '2.0', id: 2, method: 'tools/call', params: [name: 'studio_control_acquire', arguments: [projectRoot: project.rootPath().toRealPath().toString()]]])
		def taskId = acquired.path('result').path('structuredContent').path('value').path('taskId').asText()
		assert taskId == activity.task().value()
		await { fx { !editor.editable } }
		fx {
			editor.moveTo(changed.indexOf('value +') + 1)
			def mac = System.getProperty('os.name').toLowerCase(Locale.ROOT).contains('mac')
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.B, false, !mac, false, mac))
		}
		assert fx {
			activeTab(stage).is(tab) && editor.caretPosition == changed.indexOf('value +') + 1
		}
		fx {
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, 'x', 'x', KeyCode.UNDEFINED, false, false, false, false))
		}
		def blocked = fx {
			!editor.editable && activeTab(stage).is(tab) && editor.text == changed
		}
		Files.writeString(source, r2)
		await {
			fx {
				editor.text == r2 && !editor.editable && activeTab(stage).is(tab) &&
						editor.getStyleOfChar(0).contains(commentClass)
			}
		}
		Files.writeString(source, r3)
		await {
			fx {
				editor.text == r3 && !editor.editable && activeTab(stage).is(tab) &&
						editor.getStyleOfChar(0).contains(keywordClass)
			}
		}
		def release = call([jsonrpc: '2.0', id: 3, method: 'tools/call', params: [name: 'studio_control_release', arguments: [projectRoot: project.rootPath().toRealPath().toString(), taskId: taskId]]])
		assert !release.has('error') && !release.path('result').path('isError').asBoolean()
		assert fx {
			editor.text == r3 && !editor.editable && activeTab(stage).is(tab)
		}
		def returned = automation.finishIntegratedActivity(activity.task(), false).toCompletableFuture().get(30, TimeUnit.SECONDS)
		returnedControl = true
		await { fx { editor.editable } }

		then:
		editor.class.name == 'p.studio.ui.javafx.code.StudioEditorArea'
		blocked
		returned.success()
		fx {
			editor.text == r3 && activeTab(stage).is(tab) &&
					editor.styleClass.contains('code-editor') &&
					!editor.lookupAll('.code-editor-gutter').empty
		}
		Files.readString(source) == r3

		when: 'disk changes while the editor has an unsaved draft'
		def draft = r3.replace('externalR3', 'localDraft')
		def disk = r3.replace('externalR3', 'externalConflict')
		fx { editor.replaceText(0, editor.text.length(), draft) }
		assert fx { editor.undoAvailable }
		Files.writeString(source, disk)
		await { fx { stage.scene.lookup('#code-document-recovery-review')?.visible } }
		assert fx { editor.text == draft && editor.undoAvailable }
		fx {
			((ButtonBase) stage.scene.lookup('#code-document-recovery-review')).fire()
		}
		await {
			fx {
				Window.windows.any {
					it.showing && it.scene?.root?.lookupAll('.button')?.any { button ->
						button instanceof ButtonBase && button.text in [
							'Load disk version',
							'Carregar versão do disco'
						]
					}
				}
			}
		}
		// A decision made against one disk version must not discard the draft
		// after a second writer has changed that version.
		def newerDisk = r3.replace('externalR3', 'externalConflictAgain')
		Files.writeString(source, newerDisk)
		fx {
			def button = Window.windows.findAll {
				it.showing && it.scene != null
			}.collectMany {
				it.scene.root.lookupAll('.button')
			}.find {
				it instanceof ButtonBase && it.text in [
					'Load disk version',
					'Carregar versão do disco'
				]
			}
			((ButtonBase) button).fire()
		}
		await {
			fx {
				stage.scene.lookup('#code-document-recovery-review')?.visible &&
						!Window.windows.any {
							it.showing && it.scene?.root?.lookupAll('.button')?.any { button ->
								button instanceof ButtonBase && button.text in [
									'Load disk version',
									'Carregar versão do disco'
								]
							}
						}
			}
		}
		assert fx { editor.text == draft }
		assert Files.readString(source) == newerDisk
		await {
			fx {
				((ButtonBase) stage.scene.lookup('#code-document-recovery-review')).fire()
				def dialogWindow = Window.windows.find {
					it.showing && it.scene?.root?.lookupAll('.tab-pane')?.any { pane ->
						((TabPane) pane).tabs.any { it.id == 'code-recovery-disk' }
					}
				}
				if (dialogWindow == null) return false
				def pane = dialogWindow.scene.root.lookupAll('.tab-pane').find { candidate ->
					((TabPane) candidate).tabs.any { it.id == 'code-recovery-disk' }
				}
				def diskTab = ((TabPane) pane).tabs.find { it.id == 'code-recovery-disk' }
				if (((javafx.scene.control.TextArea) diskTab.content).text == newerDisk) return true
				dialogWindow.scene.root.lookupAll('.button').find {
					it instanceof ButtonBase && it.text in ['Cancel', 'Cancelar']
				}.fire()
				false
			}
		}
		fx {
			def button = Window.windows.findAll {
				it.showing && it.scene != null
			}.collectMany {
				it.scene.root.lookupAll('.button')
			}.find {
				it instanceof ButtonBase && it.text in [
					'Load disk version',
					'Carregar versão do disco'
				]
			}
			((ButtonBase) button).fire()
		}
		await {
			fx {
				editor.text == newerDisk && !stage.scene.lookup('#code-document-recovery-review').visible
			}
		}

		then:
		Files.readString(source) == newerDisk

		when: 'focus changes during a reference opening'
		fx {
			((CodeWorkspace) stage.scene.lookup('#code-workspace')).configureHighlightContext(session.highlightContext().orElseThrow())
		}
		def focusDraft = 'import { target } from @Editor:math;\nfn focusOrigin() -> int { return target(); }\n'
		fx {
			editor.replaceText(focusDraft)
			editor.moveTo(focusDraft.lastIndexOf('target') + 1)
			editor.requestFocus()
		}
		await {
			fx {
				editor.getStyleOfChar(focusDraft.lastIndexOf('target')).contains(semanticClass('pbs-function'))
			}
		}
		fx {
			editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.F12, true, false, false, false))
		}
		await {
			fx {
				def tree = (TreeView) stage.scene.lookup('#code-references-tree')
				tree?.root?.children?.find {
					it.value.toString() in ['Usages', 'Usos']
				}?.children?.collectMany {
					it.children
				}?.any {
					it.value.toString().contains('focusUse')
				}
			}
		}
		def opening = []
		fx {
			((CodeWorkspace) stage.scene.lookup('#code-workspace')).configureDefinitionOpening({ request, current, cancelled, accepts, complete ->
				opening << [current: current, cancelled: cancelled, complete: complete]
			} as CodeWorkspace.NavigationOpen)
			editor.requestFocus()
		}
		await { fx { stage.focused && editor.focused } }
		fx {
			def tree = (TreeView) stage.scene.lookup('#code-references-tree')
			def uses = tree.root.children.find {
				it.value.toString() in ['Usages', 'Usos']
			}
			tree.selectionModel.select(uses.children.collectMany {
				it.children
			}.find {
				it.value.toString().contains('focusUse')
			})
			tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
			assert opening.size() == 1
			assert opening[0].current.asBoolean && !opening[0].cancelled.asBoolean
			tree.requestFocus()
			assert tree.focused
			assert opening[0].current.asBoolean && !opening[0].cancelled.asBoolean
			((ToggleButton) stage.scene.lookup('#code-show-sources')).requestFocus()
			assert opening[0].cancelled.asBoolean && !opening[0].current.asBoolean
			def activeBeforeCallback = activeTab(stage)
			def labelsBeforeCallback = stage.scene.root.lookupAll('.label').collect {
				it.text
			}
			opening[0].complete.accept(p.studio.ui.javafx.code.DefinitionStatus.FOUND)
			assert activeTab(stage).is(activeBeforeCallback)
			assert stage.scene.root.lookupAll('.label').collect {
				it.text
			} == labelsBeforeCallback
		}
		assert fx {
			!((TabPane) stage.scene.lookup('#code-document-tabs')).tabs.any {
				it.tooltip?.text?.contains('src/focus.pbs')
			}
		}
		fx { editor.replaceText(newerDisk) }

		then:
		Files.readString(source) == newerDisk

		when: 'a writer outside the VFS replaces the clean file and then removes it'
		def replacement = source.resolveSibling('replacement.tmp')
		def r4 = original.replace('original', 'atomicR4')
		Files.writeString(replacement, r4)
		Files.move(replacement, source, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
		await { fx { editor.text == r4 && activeTab(stage).is(tab) } }
		Files.delete(source)
		await {
			fx {
				!((TabPane) stage.scene.lookup('#code-document-tabs'))?.tabs?.contains(tab)
			}
		}

		then:
		!Files.exists(source)

		cleanup:
		gate.releaseOld.countDown()
		gate.releaseLatest.countDown()
		highlightGate.releaseOld.countDown()
		highlightGate.releaseLatest.countDown()
		realHighlightGate.releaseOld.countDown()
		realHighlightGate.releaseLatest.countDown()
		try {
			input?.close()
			server?.join(5000)
			inputReader?.close()
			output?.close()
			outputReader?.close()
			if (activity?.task() != null && !returnedControl) automation.finishIntegratedActivity(activity.task(), true).toCompletableFuture().get(30, TimeUnit.SECONDS)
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

			Locale.setDefault(oldLocale)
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


	private static class DiagnosticGate {
		final oldReady = new CountDownLatch(1)
		final releaseOld = new CountDownLatch(1)
		final latestReady = new CountDownLatch(1)
		final releaseLatest = new CountDownLatch(1)
		final count = new java.util.concurrent.atomic.AtomicInteger()
		final calls = new java.util.concurrent.atomic.AtomicInteger()
		volatile boolean armed
		void arm() {
			armed = true
		}
		DiagnosticLanguage wrap(DiagnosticLanguage delegate) {
			[analyze: { snapshot, cancelled ->
					calls.incrementAndGet()
					def result = delegate.analyze(snapshot, cancelled)
					if (armed) {
						int order = count.incrementAndGet()
						if (order == 1) {
							oldReady.countDown()
							awaitRelease(releaseOld)
						} else if (order == 2) {
							latestReady.countDown()
							if (!releaseLatest.await(15, TimeUnit.SECONDS)) throw new AssertionError('Latest diagnostic held')
						}
					}
					result
				}] as DiagnosticLanguage
		}
		private static void awaitRelease(CountDownLatch latch) {
			def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
			boolean interrupted = false
			try {
				while (latch.count> 0) {
					def remaining = deadline - System.nanoTime()
					if (remaining <= 0) throw new AssertionError('Old diagnostic held')
					try {
						latch.await(remaining, TimeUnit.NANOSECONDS)
					}
					catch (InterruptedException ignored) {
						interrupted = true
					}
				}
			} finally {
				if (interrupted) Thread.currentThread().interrupt()
			}
		}
	}

	private static class HighlightGate {
		final oldReady = new CountDownLatch(1)
		final releaseOld = new CountDownLatch(1)
		final latestReady = new CountDownLatch(1)
		final releaseLatest = new CountDownLatch(1)
		final count = new java.util.concurrent.atomic.AtomicInteger()
		volatile boolean armed
		void arm() {
			armed = true
		}
		HighlightLanguage wrap(HighlightLanguage delegate) {
			[analyze: { snapshot, cancelled ->
					def result = delegate.analyze(snapshot, cancelled)
					if (armed) {
						int order = count.incrementAndGet()
						if (order == 1) {
							oldReady.countDown()
							if (!releaseOld.await(15, TimeUnit.SECONDS)) throw new AssertionError('Old highlight held')
						} else if (order == 2) {
							latestReady.countDown()
							if (!releaseLatest.await(15, TimeUnit.SECONDS)) throw new AssertionError('Latest highlight held')
						}
					}
					result
				}] as HighlightLanguage
		}
	}

	private static class PromotionGate implements ProjectHighlightContext {
		@Delegate ProjectHighlightContext delegate
		final Path destination
		final reached = new CountDownLatch(1)
		final release = new CountDownLatch(1)
		final ThreadLocal<ProjectHighlightView> captured = new ThreadLocal<>()
		volatile boolean armed
		volatile boolean replacementSeen

		PromotionGate(ProjectHighlightContext delegate, Path destination) {
			this.delegate = delegate
			this.destination = destination.toAbsolutePath().normalize()
		}

		Optional<ProjectHighlightView> capture(p.studio.api.session.ProjectDocuments.Document document, java.util.function.BooleanSupplier cancelled) {
			def captured = delegate.capture(document, cancelled)
			if (armed && !Platform.isFxApplicationThread() && captured.isPresent()) this.captured.set(captured.get())
			return captured
		}

		boolean isCurrentAfterOpening(ProjectHighlightView view, ProjectHighlightSource source, p.studio.api.session.ProjectDocuments.Document opened) {
			boolean current = delegate.isCurrentAfterOpening(view, source, opened)
			if (armed && !Platform.isFxApplicationThread() && source.path() == destination && source.sourceId().isPresent() && source.openDocument().isEmpty() && current) {
				def candidate = captured.get()
				replacementSeen = candidate != null && !candidate.is(view) && candidate.sources().any {
					it.path() == destination && it.openDocument().isPresent()
				}
				armed = false
				reached.countDown()
				if (!release.await(15, TimeUnit.SECONDS)) throw new AssertionError('Promotion held')
			}
			return current
		}
	}

	private static class ControlledHighlightContext implements ProjectHighlightContext {
		volatile boolean present = true
		volatile boolean unavailable
		final captures = new java.util.concurrent.atomic.AtomicInteger()
		final listeners = new java.util.concurrent.CopyOnWriteArrayList<Runnable>()
		volatile boolean unsubscribed
		Optional<ProjectHighlightView> capture(p.studio.api.session.ProjectDocuments.Document document, java.util.function.BooleanSupplier cancelled) {
			boolean state = present
			captures.incrementAndGet()
			if (unavailable) return Optional.empty()
			def target = new ProjectHighlightSource(Path.of('/fixture/main.pbs'), document.text(), 'PROJECT', 'main.pbs', 'pbs', false, 'editor', [], ProjectHighlightSourceRole.SOURCE)
			def module = new ProjectHighlightSource(Path.of('/fixture/math/types.pbs'), state ? 'declare struct Point(x: int);' : '', 'PROJECT', 'types.pbs', 'pbs', false, 'editor', ['math'], ProjectHighlightSourceRole.SOURCE)
			def barrel = new ProjectHighlightSource(Path.of('/fixture/math/mod.barrel'), state ? 'pub struct Point;' : '', 'PROJECT', 'mod.barrel', 'pbs', false, 'editor', ['math'], ProjectHighlightSourceRole.MODULE_SURFACE)
			Optional.of([target: {
					document
				}, targetSource: {
					target
				}, sources: {
					[module, barrel]
				}] as ProjectHighlightView)
		}
		boolean isCurrent(ProjectHighlightView view) {
			view.sources()[0].text().contains('Point') == present
		}
		AutoCloseable observe(Runnable callback) {
			listeners.add(callback); return {
				listeners.remove(callback); unsubscribed = listeners.empty
			} as AutoCloseable
		}
		void removePoint() {
			present = false; notifyChanged()
		}
		void notifyChanged() {
			listeners.each { it.run() }
		}
		void close() {}
	}

	private static class LexicalGate {
		final oldReady = new CountDownLatch(1)
		final releaseOld = new CountDownLatch(1)
		final latestReady = new CountDownLatch(1)
		final releaseLatest = new CountDownLatch(1)

		LexicalLanguage wrap(LexicalLanguage language) {
			def gate = this
			[
				create: {
					def document = language.create()
					[
						analyze: { String text, Runnable check -> document.analyze(text, check) },
						update: { String text, int offset, int removed, int inserted, Runnable check ->
							document.update(text, offset, removed, inserted, check)
						},
						analyzeResult: { String text, Runnable check ->
							gate.hold(text, document.analyzeResult(text, check))
						},
						updateResult: { String text, int offset, int removed, int inserted, Runnable check ->
							gate.hold(text, document.updateResult(text, offset, removed, inserted, check))
						},
						close: { document.close() }
					] as LexicalDocument
				},
				safeRestart: { String text, List<LexicalSegment> segments, int offset ->
					language.safeRestart(text, segments, offset)
				}
			] as LexicalLanguage
		}

		def hold(String text, def result) {
			if (text.startsWith('// latest\n')) {
				latestReady.countDown()
				if (!releaseLatest.await(15, TimeUnit.SECONDS)) throw new AssertionError('Latest lexical result was not released')
			} else if (text.endsWith('// pendingOld\n')) {
				oldReady.countDown()
				if (!releaseOld.await(15, TimeUnit.SECONDS)) throw new AssertionError('Old lexical result was not released')
			}
			result
		}
	}

	private static Text renderedText(editor, String fragment) {
		editor.lookupAll('.text').find {
			it instanceof Text && (it.text == fragment || (fragment != 'f' && it.text.contains(fragment)))
		} as Text
	}

	private static def activeTab(stage) {
		((TabPane) stage.scene.lookup('#code-document-tabs'))?.selectionModel?.selectedItem
	}

	private static def row(stage) {
		def tree = (TreeView) stage.scene.lookup('#code-sources-tree')
		tree.scene.root.applyCss()
		tree.scene.root.layout()
		tree.lookupAll('.tree-cell').find {
			it instanceof TreeCell && !it.empty && (it.text == 'main.pbs' || it.text?.endsWith('/main.pbs'))
		}
	}

	private static def fx(Closure action) {
		def task = new FutureTask(action as Callable)
		Platform.runLater(task)
		task.get(15, TimeUnit.SECONDS)
	}

	private static boolean partialState(String text) {
		def state = text.toLowerCase(Locale.ROOT)
		state.contains('partial') || state.contains('parciais')
	}

	private static void await(Closure condition) {
		def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
		while (System.nanoTime() <deadline) {
			if (condition()) return
				Thread.sleep(25)
		}
		throw new AssertionError('Timed out waiting for Studio UI')
	}
}
