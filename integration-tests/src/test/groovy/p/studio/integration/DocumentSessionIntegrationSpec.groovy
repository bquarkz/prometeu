package p.studio.integration

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import p.studio.document.api.DocumentKey
import p.studio.document.api.DocumentOrigin
import p.studio.document.api.DocumentPublisher
import p.studio.document.api.Publication
import p.studio.document.api.PublicationStatus
import p.studio.document.api.SaveResult
import p.studio.document.impl.DefaultDocumentSession
import p.studio.document.impl.FileDraftStore
import p.vfs.impl.LocalVfs
import spock.lang.Specification
import spock.lang.TempDir

class DocumentSessionIntegrationSpec extends Specification {
	@TempDir
	Path root

	def setup() {
		root = root.toRealPath()
	}

	def 'opens one authority, warns before converting line endings, and saves LF bytes'() {
		given:
		def source = Files.createDirectory(root.resolve('project'))
		def file = source.resolve('main.pbs')
		Files.writeString(file, 'one\r\ntwo\rthree\n')
		def vfs = LocalVfs.open(source)
		def writes = []
		def publisher = publisher(file, writes)
		def session = session(vfs, publisher)
		def key = new DocumentKey('project', Path.of('main.pbs'))
		def doc = session.open(key)
		def initial = doc.snapshot()

		when:
		doc.replace(doc.snapshot().revision(), 'edited\ntext\n')
		def cancelled = doc.save(doc.snapshot().revision(), false)

		then:
		session.open(key).is(doc)
		initial.text() == 'one\ntwo\nthree\n'
		doc.snapshot().revision() > initial.revision()
		doc.snapshot().dirty()
		cancelled == SaveResult.CONVERSION_REQUIRED
		Files.readString(file) == 'one\r\ntwo\rthree\n'
		writes.empty

		when:
		def saved = doc.save(doc.snapshot().revision(), true)

		then:
		saved == SaveResult.SAVED
		Files.readString(file) == 'edited\ntext\n'
		!doc.snapshot().dirty()
		!doc.snapshot().conversionRequired()

		cleanup:
		session?.close()
		vfs?.close()
	}


	def 'read-only source follows external changes and rejects edits and saves'() {
		given:
		def source = Files.createDirectory(root.resolve('sdk'))
		def file = source.resolve('core.pbs')
		Files.writeString(file, 'first\n')
		def vfs = LocalVfs.open(source)
		await { !vfs.snapshot().degraded() }
		def origin = new DocumentOrigin(vfs, true, null, { ignored -> } as java.util.function.Consumer)
		def session = new DefaultDocumentSession(['sdk': origin], new FileDraftStore(root.resolve('drafts')))
		def doc = session.open(new DocumentKey('sdk', Path.of('core.pbs')))
		def changes = new java.util.concurrent.CopyOnWriteArrayList()
		def observation = doc.observeChangesWithSnapshot({
			changes.add(it)
		} as java.util.function.Consumer)

		expect:
		doc.snapshot().readOnly()
		doc.save(doc.snapshot().revision(), true) == SaveResult.READ_ONLY

		when:
		doc.replace(doc.snapshot().revision(), 'edit\n')

		then:
		thrown(IllegalStateException)

		when:
		Files.writeString(file, 'second\n')
		vfs.refresh()
		await { doc.snapshot().text() == 'second\n' && !changes.empty }

		then:
		doc.snapshot().readOnly()
		!doc.snapshot().dirty()
		changes.size() == 1
		changes[0].previousRevision() == observation.snapshot().revision()
		changes[0].revision() == doc.snapshot().revision()
		changes[0].insertedText() == 'second'

		when:
		Files.delete(file)
		vfs.refresh()
		await { doc.snapshot().unavailable() }

		then:
		doc.snapshot().unavailable()
		doc.snapshot().readOnly()

		cleanup:
		observation?.subscription()?.close()
		session?.close()
		vfs?.close()
	}


	private DefaultDocumentSession session(vfs, publisher) {
		await { !vfs.snapshot().degraded() }
		new DefaultDocumentSession(['project': new DocumentOrigin(vfs, false, publisher, { ignored -> } as java.util.function.Consumer)], new FileDraftStore(root.resolve('drafts')))
	}

	private static DocumentPublisher publisher(Path file, List writes) {
		[
			prepare: { documentKey, expected, base, bytes -> [1] as byte[] },
			publish: { documentKey, expected, base, bytes, receipt, journal ->
				journal.record(receipt)
				writes.add(bytes.clone())
				Files.write(file, bytes)
				new Publication(PublicationStatus.APPLIED)
			},
			reconcile: { documentKey, receipt ->
				new Publication(PublicationStatus.FAILED)
			}
		] as DocumentPublisher
	}

	private static void await(Closure condition) {
		def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
		while (System.nanoTime() <deadline) {
			if (condition()) return
				Thread.sleep(25)
		}
		throw new AssertionError('Timed out waiting for document reconciliation')
	}
}
