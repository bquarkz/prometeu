package p.studio.integration

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicInteger
import p.vfs.api.VfsGuardedWrite
import p.vfs.api.VfsStatus
import p.vfs.impl.LocalVfs
import spock.lang.Specification
import spock.lang.TempDir

class GuardedVfsSpec extends Specification {
	@TempDir Path root

	def 'guarded publication preserves verified identity and rejects stale revision'() {
		given:
		def path = Path.of('guarded')
		Files.writeString(root.resolve(path), 'base')
		def vfs = LocalVfs.open(root)
		def before = vfs.refresh().entries().get(path)
		def calls = new AtomicInteger()

		when:
		def applied = vfs.writeGuarded(path, before.revision(), 'next'.bytes, { bytes ->
			calls.incrementAndGet()
			def temporary = Files.createTempFile(root, 'published', '.tmp')
			Files.write(temporary, bytes)
			Files.move(temporary, root.resolve(path), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
			Objects.toString(Files.readAttributes(root.resolve(path), BasicFileAttributes).fileKey(), null)
		} as VfsGuardedWrite)
		def stale = vfs.writeGuarded(path, before.revision(), 'bad'.bytes, { bytes ->
			calls.incrementAndGet()
			null
		} as VfsGuardedWrite)

		then:
		applied.status() == VfsStatus.APPLIED
		applied.snapshot().entries().get(path).id() == before.id()
		stale.status() == VfsStatus.CONFLICT
		calls.get() == 1
		Files.readString(root.resolve(path)) == 'next'

		cleanup:
		vfs?.close()
	}

	def 'unverified publication returns uncertain without retry'() {
		given:
		def path = Path.of('guarded-uncertain')
		Files.writeString(root.resolve(path), 'base')
		def vfs = LocalVfs.open(root)
		def before = vfs.refresh().entries().get(path)
		def calls = new AtomicInteger()

		when:
		def result = vfs.writeGuarded(path, before.revision(), 'next'.bytes, { bytes ->
			calls.incrementAndGet()
			Files.write(root.resolve(path), bytes)
			'unverifiable-key'
		} as VfsGuardedWrite)

		then:
		result.status() == VfsStatus.UNCERTAIN
		calls.get() == 1
		Files.readString(root.resolve(path)) == 'next'

		cleanup:
		vfs?.close()
	}
	def 'guarded creation checks vacancy and verifies published identity'() {
		given:
		def path = Path.of('created')
		def vfs = LocalVfs.open(root)
		def calls = new AtomicInteger()
		def publisher = { bytes ->
			calls.incrementAndGet()
			Files.write(root.resolve(path), bytes, java.nio.file.StandardOpenOption.CREATE_NEW)
			Objects.toString(Files.readAttributes(root.resolve(path), BasicFileAttributes).fileKey(), null)
		} as VfsGuardedWrite

		when:
		def first = vfs.createGuarded(path, 'new'.bytes, publisher)
		def second = vfs.createGuarded(path, 'other'.bytes, publisher)

		then:
		first.status() == VfsStatus.APPLIED
		second.status() == VfsStatus.ALREADY_EXISTS
		calls.get() == 1
		Files.readString(root.resolve(path)) == 'new'

		cleanup:
		vfs?.close()
	}

	def 'guarded move keeps UUID only with corroborated identity'() {
		given:
		def source = Path.of('source')
		def destination = Path.of('destination')
		Files.writeString(root.resolve(source), 'base')
		def vfs = LocalVfs.open(root)
		def before = vfs.refresh().entries().get(source)
		def calls = new AtomicInteger()

		when:
		def moved = vfs.moveGuarded(source, destination, before.revision(), {
			calls.incrementAndGet()
			Files.move(root.resolve(source), root.resolve(destination))
			Objects.toString(Files.readAttributes(root.resolve(destination), BasicFileAttributes).fileKey(), null)
		} as p.vfs.api.VfsGuardedMove)

		then:
		moved.status() == VfsStatus.APPLIED
		moved.snapshot().entries().get(destination).id() == before.id()
		!moved.snapshot().entries().containsKey(source)
		calls.get() == 1

		cleanup:
		vfs?.close()
	}

	def 'uncertain guarded creation never republishes over existing destination'() {
		given:
		def path = Path.of('uncertain-create')
		def vfs = LocalVfs.open(root)
		def calls = new AtomicInteger()
		def publish = { bytes ->
			calls.incrementAndGet()
			Files.write(root.resolve(path), bytes, java.nio.file.StandardOpenOption.CREATE_NEW)
			'unverifiable-key'
		} as VfsGuardedWrite

		when:
		def first = vfs.createGuarded(path, 'new'.bytes, publish)
		def second = vfs.createGuarded(path, 'new'.bytes, publish)

		then:
		first.status() == VfsStatus.UNCERTAIN
		second.status() == VfsStatus.ALREADY_EXISTS
		calls.get() == 1
		Files.readString(root.resolve(path)) == 'new'

		cleanup:
		vfs?.close()
	}
}
