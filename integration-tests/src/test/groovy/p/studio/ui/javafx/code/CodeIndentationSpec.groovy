package p.studio.ui.javafx.code

import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.await
import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.fx

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import javafx.scene.Scene
import javafx.scene.control.Label
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup
import p.studio.api.project.ProjectSourceReader
import p.studio.api.session.ProjectDocuments
import p.studio.app.StudioApplicationConfiguration
import p.studio.integration.DesktopTestPlatform
import p.studio.ui.javafx.appearance.AppearanceContext
import p.studio.ui.javafx.appearance.FontResources
import p.studio.ui.javafx.appearance.PresentationSettings
import p.studio.ui.javafx.i18n.Messages
import spock.lang.Requires
import spock.lang.Specification

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class CodeIndentationSpec extends Specification {
	def setupSpec() {
		DesktopTestPlatform.start()
	}

	def 'PBS Enter uses the current layout immediately after an opening brace in #context'() {
		given:
		String padding = '// padding line\n' * 3000
		int caret = padding.length() + marked.indexOf('|')
		String text = padding + marked.replace('|', '')
		def id = UUID.randomUUID()
		def state = new AtomicReference(new ProjectDocuments.Document('main', 'main.pbs', 'pbs', id, 1, text, false, true))
		def binding = Stub(ProjectDocuments.Editor) {
			snapshot() >> { state.get() }
			replace(_, _, _, _) >> { revision, start, end, inserted ->
				def before = state.get()
				assert revision == before.revision()
				def next = new ProjectDocuments.Document('main', 'main.pbs', 'pbs', id, revision + 1,
						before.text().substring(0, start) + inserted + before.text().substring(end), true, true)
				state.set(next)
				next
			}
		}
		def executor = Executors.newSingleThreadExecutor()
		def catalog = new StudioApplicationConfiguration().editorLanguageCatalog()
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({}), FontResources.load({}), {})
			def canvas = new CodeDocuments(appearance, new Label(), new Label(), {})
			def stage = new Stage()
			stage.setScene(new Scene(canvas, 800, 600))
			stage.show()
			canvas.configureEditing(executor, stage, { null }, {})
			canvas.configureLanguagePresentation(executor)
			canvas.configureIndentation(new EditorIndentationSetup('spaces', 2))
			canvas.setLanguageCatalog(catalog)
			canvas.install(new CodeDocuments.Document('main', 'main.pbs', null, 'pbs', text, false, ProjectSourceReader.Origin.PROJECT),
					null, [], false, new ProjectSourceReader.FileEntry('main.pbs'), null, {
						binding
					})
			canvas.showOpenDocuments()
			canvas.setLanguageVisible(true)
			[stage: stage, appearance: appearance, editor: stage.scene.lookup('#code-editor-main')]
		}
		def keyword = 'code-token-' + UUID.nameUUIDFromBytes('key:pbs-keyword'.getBytes('UTF-8'))
		await {
			fx {
				// The production lexical pass publishes both this style and the layout snapshot.
				ui.editor.getStyleOfChar(padding.length()).contains(keyword)
			}
		}

		when:
		def actual = fx {
			ui.editor.moveTo(caret)
			ui.editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, '{', '{', KeyCode.UNDEFINED, false, false, false, false))
			ui.editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
			[
				ui.editor.text,
				ui.editor.caretPosition
			]
		}

		then:
		actual == [
			text.substring(0, caret) + '{\n' + indent + text.substring(caret),
			caret + 2 + indent.length()
		]

		when:
		def undone = fx {
			ui.editor.undo()
			ui.editor.text
		}

		then:
		undone == text.substring(0, caret) + '{' + text.substring(caret)

		cleanup:
		if (ui != null) fx {
			ui.stage.close()
			ui.appearance.close()
		}
		executor?.shutdownNow()

		where:
		context         | marked                                          | indent
		'code'          | 'fn f() {\n  if true |}\n'                     | '    '
		'a string'      | 'fn f() {\n  let label = "brace|";\n}\n'       | '  '
		'a comment'     | 'fn f() {\n  // brace |\n}\n'                  | '  '
	}
}
