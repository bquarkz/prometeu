package p.studio.ui.javafx.code

import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javafx.application.Platform
import javafx.scene.Scene
import javafx.scene.control.Label
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.stage.Stage
import javafx.stage.Window
import org.fxmisc.richtext.CodeArea
import p.studio.api.session.*
import p.studio.integration.DesktopTestPlatform
import p.studio.language.api.*
import p.studio.ui.javafx.appearance.*
import p.studio.ui.javafx.i18n.*
import spock.lang.*

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class CodeSignatureHelpRetrySpec extends Specification {
	@Shared ExecutorService executor = Executors.newSingleThreadExecutor()

	def setupSpec() {
		DesktopTestPlatform.start()
	}

	def cleanupSpec() {
		executor.shutdownNow()
	}

	static def fx(Closure action) {
		def task = new FutureTask(action as Callable)
		Platform.runLater(task)
		task.get(5, TimeUnit.SECONDS)
	}

	static void await(Closure condition) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
		while (System.nanoTime() <deadline) {
			if (condition()) return
				Thread.sleep(20)
		}
		throw new AssertionError('Timed out waiting for signature help')
	}

	def 'signature help recovers after a transient failure: #scenario'() {
		given:
		def project = UUID.randomUUID()
		def currentDocument = new AtomicReference(document(project, 1, 'f('))
		def context = new FakeContext(ready: providerFails || movedAway, failFirstCapture: movedAway)
		def resolutions = new LinkedBlockingQueue()
		def provider = [
			triggerCharacters: { ['('] as Set },
			retriggerCharacters: { [','] as Set },
			resolve: { request, reason, cancelled ->
				def text = request.sources().document().text()
				resolutions.add([
					text,
					request.offsetUtf16(),
					reason
				])
				if (providerFails && context.captures.get() == 1) {
					// The project invalidates the accepted view before notifying listeners.
					context.currentView = null
					throw new IllegalStateException('Provider failed')
				}
				boolean available = text == 'f(' && !movedAway
				def candidates = available ? [
					new SignatureHelpCandidate('f(value: int)', ['value: int'], '')
				] : []
				new SignatureHelpResult(candidates, OptionalInt.empty(), 0, true, available)
			},
			resolveDocumentation: { result, inputs, locale, cancelled -> result }
		] as SignatureHelpLanguage
		def language = [id: {
				'fake'
			}, lexical: {
				Optional.empty()
			}, signatureHelp: {
				Optional.of(provider)
			}] as LanguageProvider
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({} as java.util.function.Consumer), FontResources.load({} as java.util.function.Consumer), {} as java.util.function.Consumer)
			def editor = new CodeArea('f(')
			def stage = new Stage(scene: new Scene(editor, 500, 300))
			def help = new CodeSignatureHelp(appearance)
			help.configure(executor)
			help.catalog(new LanguageCatalog([language]))
			help.context(context)
			def target = new CodeHoverTarget(editor, {
				currentDocument.get()
			}, null, 'fake', {
				true
			})
			help.activate(target)
			stage.show()
			stage.toFront()
			stage.requestFocus()
			editor.requestFocus()
			editor.moveTo(2)
			[stage: stage, editor: editor, help: help, appearance: appearance, target: target]
		}

		try {
			await { fx { ui.stage.focused && ui.editor.focused } }
			when:
			fx {
				ui.editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.SPACE, true, true, false, false))
			}
			assert context.firstCapture.await(5, TimeUnit.SECONDS)
			// The capture is blocked on the worker. The editor must still process JavaFX work.
			assert fx { ui.editor.caretPosition == 2 && signatureText().isEmpty() }
			if (movedAway) {
				fx {
					ui.editor.moveTo(0)
					ui.editor.moveTo(2)
				}
				await { context.firstCancelled.getAsBoolean() }
			}
			context.releaseFirst.countDown()
			if (movedAway) {
				assert context.secondCapture.await(5, TimeUnit.SECONDS)
				assert fx { signatureText().isEmpty() }
				context.releaseSecond.countDown()
			}
			if (providerFails) {
				assert resolutions.poll(5, TimeUnit.SECONDS) == [
					'f(',
					2,
					SignatureHelpReason.EXPLICIT
				]
				await {
					fx {
						signatureText().contains('Could not retrieve signature help')
					}
				}
			} else if (!movedAway) {
				await { fx { ui.help.@waitingForContext } }
			}

			if (edited) {
				fx {
					currentDocument.set(document(project, 2, 'g('))
					ui.editor.replaceText('g(')
					ui.editor.moveTo(2)
					ui.help.changed(ui.target)
					context.publish()
				}
			} else if (!movedAway) {
				context.publish()
			}

			then:
			resolutions.poll(5, TimeUnit.SECONDS) == [
				edited ? 'g(' : 'f(',
				2,
				edited || movedAway ? SignatureHelpReason.UPDATE : SignatureHelpReason.EXPLICIT
			]
			if (edited || movedAway) {
				// Wait for the unavailable result to be handled before checking for stale feedback.
				await { fx { !ui.help.@tracking } }
				assert fx { signatureText().isEmpty() }
			} else {
				await { fx { signatureText().any { it.startsWith('f(value: int)') } } }
				assert fx {
					!signatureText().contains('Signature help is unavailable') &&
							!signatureText().contains('Could not retrieve signature help')
				}
			}
			assert context.captures.get() == 2
			assert resolutions.isEmpty()
		} finally {
			context.releaseFirst.countDown()
			context.releaseSecond.countDown()
			fx {
				ui.help.close()
				ui.stage.close()
				ui.appearance.close()
			}
		}

		where:
		scenario                     | edited | providerFails | movedAway
		'unchanged invocation'       | false  | false         | false
		'edit at the same caret'      | true   | false         | false
		'explicit provider exception' | false  | true          | false
		'caret moves away and back'   | false  | false         | true
	}

	def 'language trigger and accepted completion request signature help: #scenario'() {
		given:
		def project = UUID.randomUUID()
		def original = typed ? 'f(1)' : 'f'
		def currentDocument = new AtomicReference(document(project, 1, original))
		def context = new FakeContext(ready: true)
		context.releaseFirst.countDown()
		def resolutions = new LinkedBlockingQueue()
		def signatureProvider = [
			triggerCharacters: { [','] as Set },
			retriggerCharacters: { [] as Set },
			resolve: { request, reason, cancelled ->
				def text = request.sources().document().text()
				resolutions.add([text, request.offsetUtf16()])
				def candidates = request.offsetUtf16() <text.length() ? [
					new SignatureHelpCandidate('f(value: int, low: int)', ['value: int', 'low: int'], '')
				] : []
				new SignatureHelpResult(candidates, OptionalInt.empty(), typed ? 1 : 0, true, true)
			},
			resolveDocumentation: { result, inputs, locale, cancelled -> result }
		] as SignatureHelpLanguage
		def language = [id: {
				'fake'
			}, lexical: {
				Optional.empty()
			}, signatureHelp: {
				Optional.of(signatureProvider)
			}, completion: {
				Optional.of({ request, cancelled ->
					def edit = new CompletionEdit(0, 1, 'f()', inside ? 2 : 3)
					new CompletionResult(CompletionStatus.COMPLETE, 0, 1, [
						new CompletionItem('f', 'f', '', edit, edit)
					])
				} as CompletionLanguage)
			}] as LanguageProvider
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({} as java.util.function.Consumer), FontResources.load({} as java.util.function.Consumer), {} as java.util.function.Consumer)
			def editor = new CodeArea(original)
			def stage = new Stage(scene: new Scene(editor, 500, 300))
			def help = new CodeSignatureHelp(appearance)
			def completion = new CodeCompletion(appearance)
			def catalog = new LanguageCatalog([language])
			def current = { currentDocument.get() }
			def signatureTarget = new CodeHoverTarget(editor, current, null, 'fake', {
				true
			})
			def completionTarget = new CodeEditorTarget(editor, current, { true })
			help.configure(executor)
			help.catalog(catalog)
			help.context(context)
			completion.configure(executor)
			completion.setLanguageCatalog(catalog)
			completion.configureHighlightContext(context)
			completion.onItemAccepted { help.completionAccepted(signatureTarget) }
			completion.observe(completionTarget)
			completion.activate(completionTarget)
			help.activate(signatureTarget)
			def edits = editor.plainTextChanges().subscribe {
				currentDocument.set(document(project, 2, editor.text))
				help.changed(signatureTarget)
			}
			stage.show()
			stage.toFront()
			stage.requestFocus()
			editor.requestFocus()
			editor.moveTo(typed ? 3 : 1)
			[stage: stage, editor: editor, help: help, completion: completion, appearance: appearance, edits: edits]
		}
		await { fx { ui.stage.focused && ui.editor.focused } }

		when:
		if (typed) {
			fx {
				ui.editor.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, ',', ',', KeyCode.UNDEFINED, false, false, false, false))
			}
		} else {
			fx {
				ui.editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.SPACE, false, true, false, false))
			}
			await {
				fx {
					Window.windows.any {
						it.showing && it.scene?.lookup('#code-completion')?.items?.size() == 1
					}
				}
			}
			fx {
				ui.editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.ENTER, false, false, false, false))
			}
		}

		then:
		resolutions.poll(5, TimeUnit.SECONDS) == [
			typed ? 'f(1,)' : 'f()',
			typed ? 4 : inside ? 2 : 3
		]
		if (inside) {
			await {
				fx {
					signatureText().any {
						it.endsWith(typed ? '→ low: int' : '→ value: int')
					}
				}
			}
		} else {
			await { fx { !ui.help.@tracking } }
			assert fx { signatureText().isEmpty() }
		}

		cleanup:
		if (ui != null) fx {
			ui.edits.unsubscribe()
			ui.completion.close()
			ui.help.close()
			ui.stage.close()
			ui.appearance.close()
		}

		where:
		scenario                                     | typed | inside
		'comma without an open tooltip'              | true  | true
		'completion leaves caret inside a call'      | false | true
		'completion leaves caret outside a call'     | false | false
	}

	private static ProjectDocuments.Document document(UUID key, int revision, String text) {
		new ProjectDocuments.Document('one', 'main.pbs', 'fake', key, revision, text, false, true)
	}

	private static List<String> signatureText() {
		Window.windows.findAll { it.showing }.collectMany { window ->
			def content = window.scene?.lookup('#editor-signature-help')
			content?.lookupAll('.label')?.findAll {
				it instanceof Label
			}?.collect {
				it.text
			} ?: []
		}
	}

	private static class FakeContext implements ProjectHighlightContext {
		final AtomicInteger captures = new AtomicInteger()
		final CountDownLatch firstCapture = new CountDownLatch(1)
		final CountDownLatch releaseFirst = new CountDownLatch(1)
		final CountDownLatch secondCapture = new CountDownLatch(1)
		final CountDownLatch releaseSecond = new CountDownLatch(1)
		volatile java.util.function.BooleanSupplier firstCancelled
		boolean failFirstCapture
		volatile Runnable changed
		volatile boolean ready
		volatile ProjectHighlightView currentView

		void publish() {
			ready = true
			changed.run()
		}

		Optional<ProjectHighlightView> capture(ProjectDocuments.Document document, java.util.function.BooleanSupplier cancelled) {
			if (captures.incrementAndGet() == 1) {
				firstCancelled = cancelled
				firstCapture.countDown()
				assert releaseFirst.await(10, TimeUnit.SECONDS)
				if (failFirstCapture) throw new IllegalStateException('Retired capture failed')
			} else if (failFirstCapture) {
				secondCapture.countDown()
				assert releaseSecond.await(10, TimeUnit.SECONDS)
			}
			if (!ready) return Optional.empty()
			def source = new ProjectHighlightSource(Path.of('/fixture/main.pbs'), document.text(), 'PROJECT', 'main.pbs', 'fake', false, 'fixture', [], ProjectHighlightSourceRole.SOURCE)
			def view = [
				target: { document },
				targetSource: { source },
				sources: { [source] },
				projectInputs: { Optional.empty() },
				installedResources: { [] },
				dependencyIndices: { [] },
				availability: { new ProjectHighlightAvailability(false, [:], []) }
			] as ProjectHighlightView
			currentView = view
			Optional.of(view)
		}

		boolean isCurrent(ProjectHighlightView view) {
			view.is(currentView)
		}

		boolean dependenciesCurrent(ProjectHighlightView view) {
			true
		}

		AutoCloseable observe(Runnable listener) {
			changed = listener
			return {} as AutoCloseable
		}

		void close() {}
	}
}
