package p.studio.integration

import java.nio.charset.StandardCharsets
import java.nio.file.Path
import p.vfs.api.VfsEventKind
import p.vfs.api.VfsStatus
import p.vfs.impl.CatalogVfs
import p.vfs.impl.CatalogVfsSource
import spock.lang.Specification

class CatalogVfsSpec extends Specification {
	def 'tracks opened catalogue streams and reports removal without opening unrelated sources'() {
		given:
		def path = Path.of('sdk', 'one.pbs')
		def other = Path.of('sdk', 'two.pbs')
		def text = 'first'
		def opens = 0
		def catalogue = [:]
		catalogue[path] = [id: {
				'opaque-1'
			}, open: {
				opens++; new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))
			}] as CatalogVfsSource
		catalogue[other] = [id: {
				'opaque-2'
			}, open: {
				throw new AssertionError('unopened member')
			}] as CatalogVfsSource
		def vfs = new CatalogVfs({
			-> catalogue
		} as p.vfs.impl.CatalogVfsLoader)
		def events = []

		when:
		vfs.refresh()
		def observation = vfs.observe { events << it }
		def id = observation.snapshot().entries().get(path).id()
		def original = vfs.read(path)
		events.clear()
		text = 'second'
		vfs.refresh()

		then:
		new String(original, StandardCharsets.UTF_8) == 'first'
		events*.kind() == [VfsEventKind.CHANGED]
		events.last().snapshot().entries().get(path).id() == id
		new String(vfs.read(path), StandardCharsets.UTF_8) == 'second'
		vfs.write(path, 0, new byte[0]).status() == VfsStatus.UNSUPPORTED
		opens == 3

		when:
		catalogue.remove(path)
		vfs.refresh()

		then:
		!events.last().snapshot().entries().containsKey(path)
		events.size() == 2

		cleanup:
		observation?.subscription()?.close()
		vfs?.close()
	}
	def 'a direct reread publishes changed content and tracking survives disappearance'() {
		given:
		def path = Path.of('source')
		def text = 'before'
		def catalogue = [(path): [id: {
					'id'
				}, open: {
					new ByteArrayInputStream(text.bytes)
				}] as CatalogVfsSource]
		def vfs = new CatalogVfs({
			-> catalogue
		} as p.vfs.impl.CatalogVfsLoader)
		vfs.refresh()
		vfs.read(path)
		def events = []
		def observation = vfs.observe { events << it }
		def revision = observation.snapshot().entries()[path].revision()

		when:
		text = 'after'
		vfs.read(path)

		then:
		events.size() == 1
		events[0].snapshot().entries()[path].revision() > revision

		when:
		def source = catalogue.remove(path)
		vfs.refresh()
		catalogue[path] = source
		text = 'restored'
		vfs.refresh()
		text = 'changed again'
		vfs.refresh()

		then:
		events.size() == 4
		new String(vfs.read(path)) == 'changed again'

		cleanup:
		observation?.subscription()?.close()
		vfs?.close()
	}
	def 'returned bytes retain their captured entry when a listener refreshes the catalogue'() {
		given:
		def path = Path.of('source')
		def text = 'first'
		def source = [id: {
				'id'
			}, open: {
				new ByteArrayInputStream(text.bytes)
			}] as CatalogVfsSource
		def vfs = new CatalogVfs({
			-> [(path): source]
		} as p.vfs.impl.CatalogVfsLoader)
		vfs.refresh()
		vfs.read(path)
		def observation = vfs.observe {
			if (text == 'second') {
				text = 'third'
				vfs.refresh()
			}
		}

		when:
		text = 'second'
		def result = vfs.readWithEntry(path)
		def bytes = result.bytes()
		bytes[0] = 0

		then:
		new String(result.bytes()) == 'second'
		result.entry().size() == 6
		result.entry().revision() <vfs.snapshot().entries()[path].revision()
		new String(vfs.read(path)) == 'third'

		cleanup:
		observation?.subscription()?.close()
		vfs?.close()
	}

	def 'stale publication is rejected and a current publication excludes concurrent reads'() {
		given:
		def path = Path.of('source')
		def text = new java.util.concurrent.atomic.AtomicReference('first')
		def source = [id: {
				'id'
			}, open: {
				new ByteArrayInputStream(text.get().bytes)
			}] as CatalogVfsSource
		def vfs = new CatalogVfs({
			-> [(path): source]
		} as p.vfs.impl.CatalogVfsLoader)
		vfs.refresh()
		def old = vfs.readWithEntry(path)
		text.set('second')
		def current = vfs.readWithEntry(path)
		def entered = new java.util.concurrent.CountDownLatch(1)
		def release = new java.util.concurrent.CountDownLatch(1)
		def attempted = new java.util.concurrent.CountDownLatch(1)
		def pool = java.util.concurrent.Executors.newFixedThreadPool(2)

		when:
		def stale = vfs.publishIfCurrent(path, old.entry().id(), old.entry().revision(), {
			throw new AssertionError('stale')
		})
		def publication = pool.submit({
			->
			vfs.publishIfCurrent(path, current.entry().id(), current.entry().revision(), {
				entered.countDown()
				assert release.await(5, java.util.concurrent.TimeUnit.SECONDS)
			})
		} as java.util.concurrent.Callable<Boolean>)
		assert entered.await(5, java.util.concurrent.TimeUnit.SECONDS)
		text.set('third')
		def reader = pool.submit({
			-> attempted.countDown(); vfs.readWithEntry(path)
		} as java.util.concurrent.Callable)
		assert attempted.await(5, java.util.concurrent.TimeUnit.SECONDS)

		then:
		!stale
		!reader.isDone()

		when:
		release.countDown()

		then:
		publication.get(5, java.util.concurrent.TimeUnit.SECONDS)
		new String(reader.get(5, java.util.concurrent.TimeUnit.SECONDS).bytes()) == 'third'
		!vfs.publishIfCurrent(path, current.entry().id(), current.entry().revision(), {})

		cleanup:
		release?.countDown()
		pool?.shutdownNow()
		vfs?.close()
	}

	def 'publication does not wait for a blocked catalogue stream'() {
		given:
		def path = Path.of('source')
		def blocked = new java.util.concurrent.atomic.AtomicBoolean(false)
		def entered = new java.util.concurrent.CountDownLatch(1)
		def release = new java.util.concurrent.CountDownLatch(1)
		def source = [id: { 'id' }, open: {
				if (blocked.get()) {
					entered.countDown()
					assert release.await(5, java.util.concurrent.TimeUnit.SECONDS)
				}
				new ByteArrayInputStream('first'.bytes)
			}] as CatalogVfsSource
		def vfs = new CatalogVfs({
			-> [(path): source]
		} as p.vfs.impl.CatalogVfsLoader)
		vfs.refresh()
		def current = vfs.readWithEntry(path)
		def pool = java.util.concurrent.Executors.newFixedThreadPool(2)

		when:
		blocked.set(true)
		def read = pool.submit({
			-> vfs.readWithEntry(path)
		} as java.util.concurrent.Callable)
		assert entered.await(5, java.util.concurrent.TimeUnit.SECONDS)
		def publication = pool.submit({
			->
			vfs.publishIfCurrent(path, current.entry().id(), current.entry().revision(), {})
		} as java.util.concurrent.Callable<Boolean>)

		then:
		publication.get(2, java.util.concurrent.TimeUnit.SECONDS)

		cleanup:
		release?.countDown()
		pool?.shutdownNow()
		vfs?.close()
	}

	def 'release during a blocked read does not restart tracking'() {
		given:
		def path = Path.of('source')
		def blocked = new java.util.concurrent.atomic.AtomicBoolean(false)
		def opens = new java.util.concurrent.atomic.AtomicInteger()
		def entered = new java.util.concurrent.CountDownLatch(1)
		def release = new java.util.concurrent.CountDownLatch(1)
		def source = [id: { 'id' }, open: {
				opens.incrementAndGet()
				if (blocked.get()) {
					entered.countDown()
					assert release.await(5, java.util.concurrent.TimeUnit.SECONDS)
				}
				new ByteArrayInputStream('first'.bytes)
			}] as CatalogVfsSource
		def vfs = new CatalogVfs({
			-> [(path): source]
		} as p.vfs.impl.CatalogVfsLoader)
		vfs.refresh()
		vfs.read(path)
		def pool = java.util.concurrent.Executors.newSingleThreadExecutor()

		when:
		blocked.set(true)
		def read = pool.submit({ -> vfs.read(path) } as java.util.concurrent.Callable)
		assert entered.await(5, java.util.concurrent.TimeUnit.SECONDS)
		vfs.release(path)
		release.countDown()
		read.get(5, java.util.concurrent.TimeUnit.SECONDS)
		def revision = vfs.snapshot().entries()[path].revision()
		blocked.set(false)
		vfs.refresh()

		then:
		opens.get() == 2

		when:
		vfs.read(path)

		then:
		vfs.snapshot().entries()[path].revision() > revision

		cleanup:
		release?.countDown()
		pool?.shutdownNow()
		vfs?.close()
	}

	def 'release during a blocked refresh does not restore tracking'() {
		given:
		def path = Path.of('source')
		def content = new java.util.concurrent.atomic.AtomicReference('first')
		def blocked = new java.util.concurrent.atomic.AtomicBoolean(false)
		def opens = new java.util.concurrent.atomic.AtomicInteger()
		def entered = new java.util.concurrent.CountDownLatch(1)
		def release = new java.util.concurrent.CountDownLatch(1)
		def source = [id: { 'id' }, open: {
				opens.incrementAndGet()
				if (blocked.get()) {
					entered.countDown()
					assert release.await(5, java.util.concurrent.TimeUnit.SECONDS)
				}
				new ByteArrayInputStream(content.get().bytes)
			}] as CatalogVfsSource
		def vfs = new CatalogVfs({
			-> [(path): source]
		} as p.vfs.impl.CatalogVfsLoader)
		vfs.refresh()
		vfs.read(path)
		def pool = java.util.concurrent.Executors.newSingleThreadExecutor()

		when:
		blocked.set(true)
		def refresh = pool.submit({
			-> vfs.refresh()
		} as java.util.concurrent.Callable)
		assert entered.await(5, java.util.concurrent.TimeUnit.SECONDS)
		vfs.release(path)
		release.countDown()
		refresh.get(5, java.util.concurrent.TimeUnit.SECONDS)
		blocked.set(false)
		content.set('other')
		vfs.refresh()
		def revision = vfs.snapshot().entries()[path].revision()

		then:
		opens.get() == 2

		when:
		content.set('first')
		vfs.read(path)

		then:
		vfs.snapshot().entries()[path].revision() > revision

		cleanup:
		release?.countDown()
		pool?.shutdownNow()
		vfs?.close()
	}

	def 'reopening same size content after release gives it a new revision'() {
		given:
		def path = Path.of('source')
		def content = new java.util.concurrent.atomic.AtomicReference('first')
		def source = [id: {
				'id'
			}, open: {
				new ByteArrayInputStream(content.get().bytes)
			}] as CatalogVfsSource
		def vfs = new CatalogVfs({
			-> [(path): source]
		} as p.vfs.impl.CatalogVfsLoader)
		vfs.refresh()
		def first = vfs.readWithEntry(path)
		vfs.release(path)

		when:
		content.set('other')
		def second = vfs.readWithEntry(path)

		then:
		new String(second.bytes()) == 'other'
		second.entry().revision() > first.entry().revision()
		!vfs.publishIfCurrent(path, first.entry().id(), first.entry().revision(), {})

		cleanup:
		vfs?.close()
	}
}
