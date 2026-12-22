package p.studio.ui.javafx.code

import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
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
class CodeHoverConcurrencySpec extends Specification {
	def 'a late hover is discarded when project sources change'() {
		given:
		DesktopTestPlatform.start()
		def executor = Executors.newSingleThreadExecutor()
		def entered = new CountDownLatch(1)
		def release = new CountDownLatch(1)
		def document = new ProjectDocuments.Document('one', 'main.pbs', 'fake', UUID.randomUUID(), 1, 'f', false, true)
		def context = new HoverTestContext()
		def opened = new java.util.concurrent.CopyOnWriteArrayList<String>()
		def ui = fx {
			def appearance = new AppearanceContext(PresentationSettings.defaults(Locale.ENGLISH), Messages.load({} as java.util.function.Consumer), FontResources.load({} as java.util.function.Consumer), {} as java.util.function.Consumer)
			def area = new CodeArea('f')
			def stage = new Stage(scene: new Scene(area, 500, 300))
			def hover = new CodeHover(appearance)
			def language = [id: {
					'fake'
				}, lexical: {
					Optional.empty()
				}, hover: {
					Optional.of({ request, cancelled ->
						entered.countDown()
						release.await(5, TimeUnit.SECONDS)
						new HoverResult([
							new HoverCandidate('Late Symbol', 'FUNCTION', '', '', [], '', '')
						], true, true)
					} as HoverLanguage)
				}] as LanguageProvider
			hover.documentation({ text ->
				opened.add(text)
			} as java.util.function.Consumer<String>)
			hover.configure(executor)
			hover.catalog(new LanguageCatalog([language]))
			hover.context(context)
			hover.activate(new CodeHoverTarget(area, {
				document
			}, null, 'fake', {
				true
			}))
			stage.show(); stage.toFront(); stage.requestFocus(); area.requestFocus()
			[
				stage,
				area,
				hover,
				appearance
			]
		}
		try {
			when:
			fx {
				ui[1].fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, '', '', KeyCode.F1, false, false, false, false))
			}
			assert entered.await(5, TimeUnit.SECONDS)
			context.changed.run()
			fx { }
			release.countDown()
			executor.submit({} as Runnable).get(5, TimeUnit.SECONDS)
			fx { }
			then:
			opened.empty
		} finally {
			release.countDown()
			fx { ui[2].close(); ui[0].close(); ui[3].close() }
			executor.shutdownNow()
		}
	}

	static def fx(Closure action) {
		def task = new FutureTask(action as Callable)
		Platform.runLater(task)
		task.get(15, TimeUnit.SECONDS)
	}
}
