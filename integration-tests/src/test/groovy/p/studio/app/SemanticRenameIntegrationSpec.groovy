package p.studio.app

import java.nio.file.Files
import java.nio.file.Path
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import p.studio.api.project.ProjectCatalog
import p.studio.api.project.ProjectCreationRequest
import p.studio.api.project.ProjectSourceReader
import p.studio.api.project.ProjectTarget
import p.studio.api.session.ProjectLanguageService.Position
import p.studio.api.session.ProjectSessionFactory
import p.studio.api.session.SemanticRenameStatus
import p.studio.core.session.DefaultProjectSessionFactory
import p.studio.language.api.LanguageCatalog
import spock.lang.Specification
import spock.lang.TempDir

class SemanticRenameIntegrationSpec extends Specification {
	@TempDir Path temp

	def 'real project renames a declaration and undoes it'() {
		given:
		def parent = temp.toRealPath()
		def context = new SpringApplicationBuilder(StudioApplicationConfiguration).web(WebApplicationType.NONE).headless(true).run()
		def project = context.getBean(ProjectCatalog).createProject(new ProjectCreationRequest('Fixture', parent, 'pbs', 1, ProjectTarget.Game, 'src', 4, null))
		def root = project.rootPath()
		Files.writeString(root.resolve('src/main.pbs'), 'fn main() {}\n')
		Files.writeString(root.resolve('src/mod.barrel'), 'pub fn main();\n')
		def factory = context.getBean(ProjectSessionFactory) as DefaultProjectSessionFactory
		factory.setDocumentStorage(parent.resolve('recovery'))
		def session = factory.open(project)
		def docs = session.documents().orElseThrow()
		def reader = session.sourceReader().orElseThrow()
		def request = new ProjectSourceReader.FileEntry('src/main.pbs')
		def snapshot = reader.read(request, { false })
		def editor = docs.open(docs.prepare(request, snapshot, { false }))
		editor.replace(editor.snapshot().revision(), editor.snapshot().text().length(), editor.snapshot().text().length(), '// draft\n')
		def rename = docs.semanticRename().orElseThrow()

		when:
		def identification = awaitIdentification(rename, editor)
		def review = rename.analyze(identification.candidates().first(), 'other', {
			false
		})
		def result = rename.apply(review.preview(), { false })

		then:
		identification.status() == SemanticRenameStatus.READY
		review.status() == SemanticRenameStatus.READY
		result.success()
		editor.snapshot().text() == 'fn other() {}\n// draft\n'
		Files.readString(root.resolve('src/mod.barrel')) == 'pub fn main();\n'
		def barrel = result.files().find {
			it.before().path() == 'src/mod.barrel'
		}.editor()
		barrel.snapshot().text() == 'pub fn other();\n'
		barrel.snapshot().dirty()

		when:
		def second = awaitIdentification(rename, editor)
		def secondReview = rename.analyze(second.candidates().first(), 'last', {
			false
		})
		def secondResult = rename.apply(secondReview.preview(), { false })

		then:
		secondReview.status() == SemanticRenameStatus.READY
		secondResult.success()
		editor.snapshot().text() == 'fn last() {}\n// draft\n'
		barrel.snapshot().text() == 'pub fn last();\n'
		Files.readString(root.resolve('src/mod.barrel')) == 'pub fn main();\n'
		def firstUndo = java.util.concurrent.CompletableFuture.supplyAsync {
			rename.undo({
				false
			})
		}
		def secondUndo = java.util.concurrent.CompletableFuture.supplyAsync {
			rename.undo({
				false
			})
		}
		firstUndo.join().success()
		secondUndo.join().success()
		editor.snapshot().text() == 'fn main() {}\n// draft\n'
		barrel.snapshot().text() == 'pub fn main();\n'
		rename.redo({ false }).success()
		rename.redo({ false }).success()
		editor.snapshot().text() == 'fn last() {}\n// draft\n'
		barrel.snapshot().text() == 'pub fn last();\n'
		rename.undo({ false }).success()
		editor.snapshot().text() == 'fn other() {}\n// draft\n'
		barrel.snapshot().text() == 'pub fn other();\n'
		rename.undo({ false }).success()
		editor.snapshot().text() == 'fn main() {}\n// draft\n'
		editor.snapshot().dirty()
		barrel.snapshot().text() == 'pub fn main();\n'
		Files.readString(root.resolve('src/mod.barrel')) == 'pub fn main();\n'
		rename.redo({ false }).success()
		editor.snapshot().text() == 'fn other() {}\n// draft\n'
		barrel.snapshot().text() == 'pub fn other();\n'
		rename.redo({ false }).success()
		editor.snapshot().text() == 'fn last() {}\n// draft\n'
		barrel.snapshot().text() == 'pub fn last();\n'
		Files.readString(root.resolve('src/mod.barrel')) == 'pub fn main();\n'

		when:
		def saved = barrel.save(barrel.snapshot().revision(), { false })

		then:
		saved.success()
		!barrel.snapshot().dirty()
		Files.readString(root.resolve('src/mod.barrel')) == 'pub fn last();\n'

		cleanup:
		session?.close()
		context?.close()
	}
	private static def awaitIdentification(rename, editor) {
		def deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
		def result
		while (System.nanoTime() <deadline) {
			result = rename.identify(editor.snapshot(), new Position(0, 3), { false })
			if (result.status() != SemanticRenameStatus.STALE) break
				Thread.sleep(25)
		}
		assert result.status() == SemanticRenameStatus.READY : result
		assert !result.candidates().isEmpty()
		result
	}
}
