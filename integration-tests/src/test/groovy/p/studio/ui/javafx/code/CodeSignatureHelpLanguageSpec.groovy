package p.studio.ui.javafx.code

import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.await
import static p.studio.ui.javafx.code.CodeSignatureHelpRetrySpec.fx

import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier
import javafx.scene.Scene
import javafx.scene.control.Label
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import javafx.stage.Window
import org.fxmisc.richtext.CodeArea
import p.studio.api.session.*
import p.studio.compiler.services.*
import p.studio.integration.DesktopTestPlatform
import p.studio.language.api.LanguageCatalog
import p.studio.language.internal.FrontendLanguageProvider
import p.studio.ui.javafx.appearance.*
import p.studio.ui.javafx.i18n.*
import spock.lang.*

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class CodeSignatureHelpLanguageSpec extends Specification {
	@Shared ExecutorService executor = Executors.newSingleThreadExecutor()

	def setupSpec() {
		DesktopTestPlatform.start()
	}

	def cleanupSpec() {
		executor.shutdownNow()
	}

	def 'editor follows the trigger and retrigger declared by another frontend'() {
		given:
		def requests = new LinkedBlockingQueue()
		def ui = openEditor('brackets', requests)

		when:
		fx {
			['(', ',', ';'].each { type(ui.editor, it) }
		}
		drain()

		then:
		fx { ui.editor.text == 'lookup(,;' && popupText().empty }
		ui.context.captures.get() == 0
		requests.empty

		when:
		fx {
			ui.editor.replaceText('lookup')
			ui.editor.moveTo(ui.editor.length)
			type(ui.editor, '[')
		}
		await { fx { popupText().any { it.endsWith('→ value: int') } } }
		drain()

		then:
		requests.any { it.text == 'lookup[' && it.offset == 7 }
		fx { ui.editor.text == 'lookup[' }

		when:
		requests.clear()
		fx {
			// Suppress the edit to exercise the retrigger without a caret or document event.
			def consume = { KeyEvent event ->
				event.consume()
			} as javafx.event.EventHandler
			ui.editor.addEventFilter(KeyEvent.KEY_TYPED, consume)
			try {
				type(ui.editor, ';')
			} finally {
				ui.editor.removeEventFilter(KeyEvent.KEY_TYPED, consume)
			}
		}
		drain()

		then:
		requests.any {
			it.text == 'lookup[' && it.offset == 7 && it.reason == FrontendSignatureHelpReason.UPDATE
		}
		fx { ui.editor.text == 'lookup[' }

		when:
		fx { type(ui.editor, ';') }
		await { fx { popupText().any { it.endsWith('→ step: int') } } }

		then:
		requests.any { it.text == 'lookup[;' && it.offset == 8 }
		fx { ui.editor.text == 'lookup[;' }

		cleanup:
		closeEditor(ui)
	}

	def 'a language without signature help still accepts edits and submits no signature requests'() {
		given:
		def requests = new LinkedBlockingQueue()
		def ui = openEditor('plain-test', requests)

		when:
		fx {
			['[', ';', '(', ','].each { type(ui.editor, it) }
		}
		drain()

		then:
		fx { ui.editor.text == 'lookup[;(,' && popupText().empty }
		ui.context.captures.get() == 0
		requests.empty

		when:
		fx {
			boolean mac = System.getProperty('os.name').toLowerCase(Locale.ROOT).contains('mac')
			ui.editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.SPACE, true, !mac, false, mac))
			type(ui.editor, 'x')
		}
		drain()

		then:
		fx {
			ui.editor.text == 'lookup[;(,x' &&
					ui.editor.caretPosition == ui.editor.length && popupText().empty
		}
		ui.context.captures.get() == 0
		requests.empty

		cleanup:
		closeEditor(ui)
	}

	private def openEditor(String languageId, BlockingQueue requests) {
		def frontend = [
			triggerCharacters: { Set.of('[') },
			retriggerCharacters: { Set.of(';') },
			resolve: { request, reason, cancelled ->
				def text = request.sources().document().text()
				requests.add([text: text, offset: request.offsetUtf16(), reason: reason])
				def signature = new FrontendSignature('lookup[value: int; step: int]', ['value: int', 'step: int'], '')
				new FrontendSignatureHelpResult([signature], OptionalInt.empty(), text.endsWith(';') ? 1 : 0, true, true)
			},
			resolveDocumentation: { result, inputs, locale, cancelled -> result }
		] as FrontendSignatureHelpProvider
		def languages = [
			new FrontendLanguageProvider('brackets', Optional.empty()).withSignatureHelp(Optional.of(frontend)),
			new FrontendLanguageProvider('plain-test', Optional.empty())
		]
		def current = new AtomicReference(new ProjectDocuments.Document(
						'one', 'main.alt', languageId, UUID.randomUUID(), 1, 'lookup', false, true))
		def context = new CountingContext(current)
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({} as java.util.function.Consumer), FontResources.load({} as java.util.function.Consumer), {} as java.util.function.Consumer)
			def editor = new CodeArea('lookup')
			def stage = new Stage(scene: new Scene(editor, 500, 300))
			def help = new CodeSignatureHelp(appearance)
			def target = new CodeHoverTarget(editor, {
				current.get()
			}, null, languageId, {
				true
			})
			help.configure(executor)
			help.catalog(new LanguageCatalog(languages))
			help.context(context)
			help.activate(target)
			def edits = editor.plainTextChanges().subscribe {
				def before = current.get()
				current.set(new ProjectDocuments.Document(
								before.id(), before.path(), languageId, before.binding(),
								before.revision() + 1, editor.text, false, true))
				help.changed(target)
			}
			stage.show()
			stage.toFront()
			stage.requestFocus()
			editor.requestFocus()
			editor.moveTo(editor.length)
			[stage: stage, editor: editor, help: help, appearance: appearance, edits: edits, context: context]
		}
		await { fx { ui.stage.focused && ui.editor.focused } }
		ui
	}

	private void drain() {
		fx {}
		fx {}
		executor.submit({} as Runnable).get(5, TimeUnit.SECONDS)
		fx {}
	}

	private static void type(CodeArea editor, String text) {
		editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, text, text, KeyCode.UNDEFINED, false, false, false, false))
	}

	private static List<String> popupText() {
		Window.windows.findAll { it.showing }.collectMany { window ->
			def popup = window.scene?.lookup('#editor-signature-help')
			popup?.lookupAll('.label')?.findAll {
				it instanceof Label
			}?.collect {
				it.text
			} ?: []
		}
	}

	private static void closeEditor(def ui) {
		if (ui != null) fx {
			ui.edits.unsubscribe()
			ui.help.close()
			ui.stage.close()
			ui.appearance.close()
		}
	}

	private static class CountingContext implements ProjectHighlightContext {
		final AtomicInteger captures = new AtomicInteger()
		final AtomicReference<ProjectDocuments.Document> current

		CountingContext(AtomicReference<ProjectDocuments.Document> current) {
			this.current = current
		}

		Optional<ProjectHighlightView> capture(ProjectDocuments.Document document, BooleanSupplier cancelled) {
			captures.incrementAndGet()
			if (cancelled.getAsBoolean()) return Optional.empty()
			def source = new ProjectHighlightSource(Path.of('/fixture/main.alt'), document.text(), 'PROJECT', 'main.alt', document.languageId(), false, 'fixture', [], ProjectHighlightSourceRole.SOURCE)
			Optional.of([
				target: { document },
				targetSource: { source },
				sources: { [source] },
				projectInputs: { Optional.empty() },
				installedResources: { [] },
				dependencyIndices: { [] },
				availability: { new ProjectHighlightAvailability(true, [:], []) }
			] as ProjectHighlightView)
		}

		boolean isCurrent(ProjectHighlightView view) {
			view.target() == current.get()
		}

		AutoCloseable observe(Runnable listener) {
			{} as AutoCloseable
		}

		void close() {}
	}
}
