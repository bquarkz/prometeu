package p.studio.core.project

import java.nio.file.Files
import java.nio.file.Path
import java.util.function.BooleanSupplier
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir

@Requires({
	System.getProperty('os.name') == 'Linux'
})
class LinuxSourceIdentitySpec extends Specification {
	@TempDir Path temporary

	def 'inspection rejects a file key from another device despite the matching inode argument'() {
		given:
		def file = Files.writeString(temporary.resolve('source.pbs'), 'base')
		def target = Files.readAttributes(file, 'unix:dev,ino,fileKey')
		def other = Files.readAttributes(Path.of('/proc/self/status'), 'unix:dev,ino,fileKey')
		if (target.dev == other.dev) throw new org.opentest4j.TestAbortedException('A second device is unavailable')
		BooleanSupplier notCancelled = { false } as BooleanSupplier

		when:
		LinuxSourceNative.inspect(file, other.fileKey, (target.ino as Number).longValue(), notCancelled)

		then:
		def failure = thrown(IOException)
		failure.message == 'Pinned path identity changed'
		Files.readString(file) == 'base'
	}
}
