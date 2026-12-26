package p.studio.ui.javafx.code

import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import javafx.application.Platform
import javafx.scene.Scene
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
class CodeCompletionRetrySpec extends Specification {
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
		task.get(15, TimeUnit.SECONDS)
	}

	static void await(Closure condition) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
		while (System.nanoTime() <deadline) {
			if (condition()) return
				Thread.sleep(20)
		}
		throw new AssertionError('Timed out waiting for completion')
	}

	def 'explicit completion handles unavailable capture: #timing'() {
		given:
		def context = new FakeContext(timing == 'during capture')
		def calls = new AtomicInteger()
		def document = new ProjectDocuments.Document('one', 'main.pbs', 'fake', UUID.randomUUID(), 1, 'f', false, true)
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({} as java.util.function.Consumer), FontResources.load({} as java.util.function.Consumer), {} as java.util.function.Consumer)
			def area = new CodeArea('f')
			def stage = new Stage(scene: new Scene(area, 500, 300))
			def completion = new CodeCompletion(appearance)
			def language = [id: {
					'fake'
				}, lexical: {
					Optional.empty()
				}, completion: {
					Optional.of({ request, cancelled ->
						calls.incrementAndGet()
						def edit = new CompletionEdit(0, 1, 'foo', 3)
						def status = timing == 'after capture' ? CompletionStatus.PARTIAL : CompletionStatus.COMPLETE
						new CompletionResult(status, 0, 1, [
							new CompletionItem('foo', 'foo', '', edit, edit)
						])
					} as CompletionLanguage)
				}] as LanguageProvider
			completion.configure(executor)
			completion.setLanguageCatalog(new LanguageCatalog([language]))
			completion.configureHighlightContext(context)
			def target = new CodeEditorTarget(area, { document }, { true })
			completion.observe(target)
			completion.activate(target)
			stage.show(); stage.toFront(); stage.requestFocus(); area.requestFocus(); area.moveTo(1)
			[
				stage,
				area,
				completion,
				appearance,
				target
			]
		}
		try {
			await { fx { ui[0].focused && ui[1].focused } }
			when:
			fx {
				ui[1].fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.SPACE, false, true, false, false))
			}
			assert context.first.await(5, TimeUnit.SECONDS)
			if (timing != 'during capture') {
				await { fx { ui[2].@state.@waitingForGeneration != null } }
				if (timing == 'after capture') context.changed.run()
				if (timing == 'cancelled') {
					assert fx { ui[2].dismissPending(ui[4]) }
					context.changed.run()
				}
			}
			then:
			if (timing == 'cancelled') {
				fx { }
				assert calls.get() == 0
				assert context.captures.get() == 1
			} else if (timing == 'expired') {
				await {
					fx {
						Window.windows.any {
							it.showing && it.scene?.root?.lookupAll('.code-completion-status')?.any {
								it.text == 'Suggestions are temporarily unavailable'
							}
						}
					}
				}
				assert calls.get() == 0
				assert context.captures.get() == 1
			} else {
				await {
					calls.get() == 1 && fx {
						Window.windows.any { window ->
							def list = window.showing ? window.scene?.lookup('#code-completion') : null
							list != null && list.items.size() == 1 && list.items[0].toString().contains('label=foo') &&
									!window.scene.root.lookupAll('.code-completion-status').any {
										it.visible
									}
						}
					}
				}
				assert context.captures.get() == 2
				fx {
					ui[1].fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.TAB, false, false, false, false))
				}
				assert fx { ui[1].text == 'foo' }
			}
		} finally {
			fx { ui[2].close(); ui[0].close(); ui[3].close() }
		}
		where:
		timing << [
			'during capture',
			'after capture',
			'cancelled',
			'expired'
		]
	}

	private static class FakeContext implements ProjectHighlightContext {
		final boolean notifyDuringCapture
		final AtomicInteger captures = new AtomicInteger()
		final CountDownLatch first = new CountDownLatch(1)
		volatile Runnable changed
		FakeContext(boolean notifyDuringCapture) {
			this.notifyDuringCapture = notifyDuringCapture
		}
		Optional<ProjectHighlightView> capture(ProjectDocuments.Document document, java.util.function.BooleanSupplier cancelled) {
			if (captures.incrementAndGet() == 1) {
				if (notifyDuringCapture) changed.run()
				first.countDown()
				return Optional.empty()
			}
			def source = new ProjectHighlightSource(Path.of('/fixture/main.pbs'), document.text(), 'PROJECT', 'main.pbs', 'fake', false, 'fixture', [], ProjectHighlightSourceRole.SOURCE)
			Optional.of([target: {
					document
				}, targetSource: {
					source
				}, sources: {
					[source]
				}] as ProjectHighlightView)
		}
		boolean isCurrent(ProjectHighlightView view) {
			true
		}
		boolean dependenciesCurrent(ProjectHighlightView view) {
			true
		}
		AutoCloseable observe(Runnable listener) {
			changed = listener; return {} as AutoCloseable
		}
		void close() {}
	}
}
