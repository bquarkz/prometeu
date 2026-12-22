package p.studio.integration

import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javafx.application.Platform
import org.fxmisc.richtext.CodeArea
import spock.lang.Requires
import spock.lang.Specification

@Requires({
	System.getenv('PROMETEU_EDITOR_DESKTOP_TEST') == '1'
})
class SemanticRenameHistorySpec extends Specification {
	def 'native editor history retains the rename boundary and prior edits'() {
		given:
		DesktopTestPlatform.start()
		def task = new FutureTask<Void>({
			def area = new CodeArea()
			area.replaceText('before')
			def manager = area.undoManager
			manager.preventMerge()
			area.replaceText('renamed')
			manager.preventMerge()
			def rename = manager.nextUndo
			assert rename != null
			area.replaceText('later')
			manager.preventMerge()
			assert !rename.is(manager.nextUndo)
			assert manager.undo()
			assert rename.is(manager.nextUndo)
			assert area.text == 'renamed'
			assert manager.undo()
			assert area.text == 'before'
			assert rename.is(manager.nextRedo)
			assert manager.redo()
			assert area.text == 'renamed'
			assert manager.undo()
			assert manager.undo()
			assert area.text == ''
			return null
		} as java.util.concurrent.Callable<Void>)

		when:
		Platform.runLater(task)
		task.get(15, TimeUnit.SECONDS)

		then:
		noExceptionThrown()
	}
}
