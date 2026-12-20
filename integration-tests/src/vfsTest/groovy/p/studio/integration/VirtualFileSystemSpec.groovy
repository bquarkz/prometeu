package p.studio.integration

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import p.vfs.api.VfsEntryKind
import p.vfs.api.VfsEvent
import p.vfs.api.VfsEventKind
import p.vfs.api.VfsSnapshot
import p.vfs.api.VfsStatus
import p.vfs.impl.LocalVfs
import p.vfs.impl.LocalVfsOptions
import spock.lang.Specification
import spock.lang.TempDir

class VirtualFileSystemSpec extends Specification {
	@TempDir
	Path root

	def 'exposes an immutable initial observation and protects cached binary content'() {
		given:
		def file = root.resolve('source.bin')
		Files.write(file, [0, 1, -1, 42] as byte[])
		def vfs = LocalVfs.open(root)
		def events = new CopyOnWriteArrayList<VfsEvent>()

		when:
		def observation = vfs.observe { events.add(it) }
		def entry = observation.snapshot().entries().get(Path.of('source.bin'))
		def bytes = vfs.read(Path.of('source.bin'))
		bytes[0] = 77

		then:
		entry.kind() == VfsEntryKind.FILE
		vfs.read(Path.of('source.bin')) == ([0, 1, -1, 42] as byte[])
		observation.snapshot().entries().size() == 1

		cleanup:
		observation?.subscription()?.close()
		vfs?.close()
	}

	def 'reconciles an external update even when size and timestamp are unchanged'() {
		given:
		def file = root.resolve('source.pbs')
		Files.writeString(file, 'first')
		def vfs = LocalVfs.open(root)
		def path = Path.of('source.pbs')
		def before = vfs.snapshot().entries().get(path)
		assert new String(vfs.read(path), 'UTF-8') == 'first'
		def originalTime = Files.getLastModifiedTime(file)

		when:
		Files.writeString(file, 'other')
		Files.setLastModifiedTime(file, originalTime)
		def refreshed = vfs.refresh()
		def current = refreshed.entries().get(path)

		then:
		new String(vfs.read(path), 'UTF-8') == 'other'
		current.revision() != before.revision()

		cleanup:
		vfs?.close()
	}

	def 'observes files created inside new directories and replacement in place'() {
		given:
		def vfs = LocalVfs.open(root)
		def events = new CopyOnWriteArrayList<VfsEvent>()
		def observation = vfs.observe { events.add(it) }
		def path = Path.of('nested', 'example.bin')
		def nested = root.resolve('nested')

		when:
		Files.createDirectory(nested)
		Files.write(nested.resolve('example.bin'), [1, 2, 3] as byte[])
		awaitCondition {
			vfs.snapshot().entries().containsKey(path)
		}
		def initial = vfs.snapshot().entries().get(path)
		def replacement = root.resolve('replacement.tmp')
		Files.write(replacement, [9, 8, 7] as byte[])
		Files.move(replacement, nested.resolve('example.bin'), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
		awaitCondition {
			vfs.snapshot().entries().get(path)?.revision() != initial.revision() && vfs.read(path) == ([9, 8, 7] as byte[])
		}

		then:
		events.any { it.kind() == VfsEventKind.CHANGED }
		new String(vfs.read(path), 'ISO-8859-1') == new String([9, 8, 7] as byte[], 'ISO-8859-1')

		cleanup:
		observation?.subscription()?.close()
		vfs?.close()
	}

	def 'enforces expected revisions for writes and reports file operations'() {
		given:
		def vfs = LocalVfs.open(root)
		def path = Path.of('one.bin')
		def moved = Path.of('two.bin')
		def created = vfs.create(path, [1, 2] as byte[])
		def first = created.snapshot().entries().get(path)

		when:
		def written = vfs.write(path, first.revision(), [3, 4] as byte[])
		def stale = vfs.write(path, first.revision(), [5, 6] as byte[])
		def changed = written.snapshot().entries().get(path)
		def renamed = vfs.move(path, moved, changed.revision())
		def movedEntry = renamed.snapshot().entries().get(moved)
		def deleted = vfs.delete(moved, movedEntry.revision())

		then:
		created.status() == VfsStatus.APPLIED
		written.status() == VfsStatus.APPLIED
		changed.fileKey() == null || changed.id() == first.id()
		stale.status() == VfsStatus.CONFLICT
		renamed.status() == VfsStatus.APPLIED
		movedEntry.fileKey() == null || movedEntry.id() == changed.id()
		deleted.status() == VfsStatus.APPLIED
		!Files.exists(root.resolve(path))
		!Files.exists(root.resolve(moved))

		cleanup:
		vfs?.close()
	}

	def 'isolates failing listeners and terminates cleanly'() {
		given:
		def vfs = LocalVfs.open(root)
		def received = new CopyOnWriteArrayList<VfsEvent>()
		def broken = vfs.observe {
			throw new IllegalStateException('listener failed')
		}
		def healthy = vfs.observe { received.add(it) }

		when:
		def result = vfs.create(Path.of('file.bin'), [1] as byte[])
		awaitCondition { !received.empty }
		broken.subscription().close()
		healthy.subscription().close()
		vfs.close()
		vfs.close()

		then:
		result.status() == VfsStatus.APPLIED
		received.any { it.kind() == VfsEventKind.CHANGED }

		cleanup:
		vfs?.close()
	}

	def 'serializes competing writes with the same expected revision'() {
		given:
		def file = root.resolve('source.bin')
		Files.write(file, [0] as byte[])
		def vfs = LocalVfs.open(root)
		def path = Path.of('source.bin')
		def revision = vfs.snapshot().entries().get(path).revision()
		def start = new CountDownLatch(1)
		def workers = Executors.newFixedThreadPool(2)

		when:
		def attempts = ([1, 2] as List).collect { value ->
			workers.submit({
				start.await()
				vfs.write(path, revision, [value] as byte[]).status()
			} as java.util.concurrent.Callable<VfsStatus>)
		}
		start.countDown()
		def results = attempts.collect { it.get(20, TimeUnit.SECONDS) }

		then:
		results.count(VfsStatus.APPLIED) == 1
		results.count(VfsStatus.CONFLICT) == 1
		Files.readAllBytes(file)[0].intValue() in [1, 2]

		cleanup:
		workers?.shutdownNow()
		vfs?.close()
	}

	def 'allows independent subscriptions using the same listener'() {
		given:
		def vfs = LocalVfs.open(root)
		def received = new CopyOnWriteArrayList<VfsEvent>()
		def listener = { VfsEvent event ->
			received.add(event)
		} as java.util.function.Consumer<VfsEvent>
		def first = vfs.observe(listener)
		def second = vfs.observe(listener)
		first.subscription().close()

		when:
		def result = vfs.create(Path.of('file.bin'), [1] as byte[])
		awaitCondition { !received.empty }

		then:
		result.status() == VfsStatus.APPLIED
		received.any { it.kind() == VfsEventKind.CHANGED }

		cleanup:
		first?.subscription()?.close()
		second?.subscription()?.close()
		vfs?.close()
	}

	def 'preserves the identities of a moved directory and its descendants'() {
		given:
		Files.createDirectory(root.resolve('before'))
		Files.write(root.resolve('before/child.bin'), [1, 2] as byte[])
		def vfs = LocalVfs.open(root)
		def before = Path.of('before')
		def after = Path.of('after')
		def initial = vfs.snapshot()
		def directory = initial.entries().get(before)
		def child = initial.entries().get(before.resolve('child.bin'))

		when:
		def result = vfs.move(before, after, directory.revision())

		then:
		result.status() == VfsStatus.APPLIED
		directory.fileKey() == null || result.snapshot().entries().get(after).id() == directory.id()
		child.fileKey() == null || result.snapshot().entries().get(after.resolve('child.bin')).id() == child.id()
		!result.snapshot().entries().containsKey(before)
		vfs.read(after.resolve('child.bin')) == ([1, 2] as byte[])

		cleanup:
		vfs?.close()
	}

	def 'creates a directory and an ordinary file within it'() {
		given:
		def vfs = LocalVfs.open(root)
		def directory = Path.of('created')
		def file = directory.resolve('file.bin')

		when:
		def createdDirectory = vfs.createDirectory(directory)
		def createdFile = vfs.create(file, [4, 5] as byte[])

		then:
		createdDirectory.status() == VfsStatus.APPLIED
		createdDirectory.snapshot().entries().get(directory).kind() == VfsEntryKind.DIRECTORY
		createdFile.status() == VfsStatus.APPLIED
		vfs.read(file) == ([4, 5] as byte[])
		vfs.createDirectory(directory).status() == VfsStatus.ALREADY_EXISTS

		cleanup:
		vfs?.close()
	}

	def 'reports observation loss and automatically reconciles after recovery'() {
		given:
		def file = root.resolve('source.bin')
		Files.write(file, [1] as byte[])
		def vfs = LocalVfs.open(root, new LocalVfsOptions(64, 100, 500))
		def events = new CopyOnWriteArrayList<VfsEvent>()
		def observation = vfs.observe { events.add(it) }
		def loseEvents = LocalVfs.getDeclaredMethod('markObservationLoss', String)
		loseEvents.accessible = true

		when:
		loseEvents.invoke(vfs, 'simulated overflow')
		Files.write(file, [2] as byte[])
		awaitCondition {
			events.findIndexOf { it.kind() == VfsEventKind.DEGRADED } >= 0 &&
			events.findLastIndexOf {
				it.kind() == VfsEventKind.RECOVERED
			} > events.findIndexOf {
				it.kind() == VfsEventKind.DEGRADED
			} &&
			!vfs.snapshot().degraded() && vfs.read(Path.of('source.bin')) == ([2] as byte[])
		}

		then:
		events.findIndexOf {
			it.kind() == VfsEventKind.DEGRADED
		} <events.findLastIndexOf {
			it.kind() == VfsEventKind.RECOVERED
		}

		cleanup:
		observation?.subscription()?.close()
		vfs?.close()
	}

	def 'does not publish its own temporary staging files'() {
		given:
		def path = Path.of('source.bin')
		Files.write(root.resolve(path), [1] as byte[])
		def vfs = LocalVfs.open(root)
		def snapshots = new CopyOnWriteArrayList<VfsSnapshot>()
		def observation = vfs.observe { snapshots.add(it.snapshot()) }
		def revision = observation.snapshot().entries().get(path).revision()

		when:
		def result = vfs.write(path, revision, [2] as byte[])
		awaitCondition { !snapshots.empty }

		then:
		result.status() == VfsStatus.APPLIED
		snapshots.every { snapshot ->
			snapshot.entries().keySet().every {
				!it.fileName.toString().startsWith('.vfs-')
			}
		}

		cleanup:
		observation?.subscription()?.close()
		vfs?.close()
	}

	def 'can close from a change listener without deadlocking'() {
		given:
		def vfs = LocalVfs.open(root)
		awaitCondition { !vfs.snapshot().degraded() }
		def closed = new CountDownLatch(1)
		def observation = vfs.observe {
			vfs.close()
			closed.countDown()
		}

		when:
		vfs.create(Path.of('file.bin'), [1] as byte[])

		then:
		closed.await(10, TimeUnit.SECONDS)

		when:
		vfs.snapshot()

		then:
		thrown(IllegalStateException)

		cleanup:
		observation?.subscription()?.close()
		vfs?.close()
	}

	def 'rejects paths outside the project root'() {
		given:
		def vfs = LocalVfs.open(root)

		when:
		vfs.create(Path.of('..', 'outside.bin'), [1] as byte[])

		then:
		thrown(Exception)

		cleanup:
		vfs?.close()
	}

	def 'represents a symbolic link without reading or writing through it'() {
		given:
		def target = Files.createTempDirectory('vfs-symlink-target')
		def outside = target.resolve('outside.bin')
		Files.write(outside, [7] as byte[])
		def link = root.resolve('link')
		try {
			Files.createSymbolicLink(link, target)
		} catch (UnsupportedOperationException | IOException | SecurityException unavailable) {
			org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic links unavailable: ${unavailable.message}")
		}
		def vfs = LocalVfs.open(root)

		expect:
		vfs.snapshot().entries().get(Path.of('link')).kind() == VfsEntryKind.SYMLINK
		!vfs.snapshot().entries().containsKey(Path.of('link', 'outside.bin'))

		when:
		def outcome = null
		try {
			outcome = vfs.write(Path.of('link', 'outside.bin'), 1L, [8] as byte[])
		} catch (IOException | IllegalArgumentException ignored) {
			// Rejecting the path before constructing a result is also valid.
		}

		then:
		outcome == null || outcome.status() != VfsStatus.APPLIED
		Files.readAllBytes(outside) == ([7] as byte[])

		cleanup:
		vfs?.close()
		Files.deleteIfExists(outside)
		Files.deleteIfExists(target)
	}

	private static void awaitCondition(Closure<Boolean> condition) {
		def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
		while (System.nanoTime() <deadline) {
			if (condition()) return
				Thread.sleep(25)
		}
		throw new AssertionError('Timed out waiting for VFS state')
	}
}
