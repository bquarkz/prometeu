package p.studio.integration

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import p.studio.api.project.ProjectReference
import p.studio.api.project.ProjectTarget
import p.studio.app.compiler.CompilerInstalledSourceVfs
import p.studio.app.compiler.CompilerProjectBundledSources
import p.studio.compiler.FrontendRegistryService
import p.studio.compiler.models.FrontendBundledSources
import p.studio.compiler.models.FrontendSpec
import p.studio.compiler.services.FrontendProvider
import spock.lang.Specification

class InstalledCatalogVfsSpec extends Specification {
	def 'observes mutable installed catalogue through streams'() {
		given:
		def root = Files.createTempDirectory('catalog-vfs')
		def language = 'catalog-vfs-fixture'
		def content = new AtomicReference<String>('initial')
		def present = new AtomicBoolean(true)
		def source = new FrontendBundledSources.Source('main.fixture', FrontendBundledSources.Role.SOURCE,
				Optional.of({
					-> new ByteArrayInputStream(content.get().getBytes(StandardCharsets.UTF_8))
				} as FrontendBundledSources.Opener))
		def spec = FrontendSpec.builder().languageId(language).bundledSources(Optional.of({ major, target, cancellation ->
			present.get() ? [
				new FrontendBundledSources.Module(FrontendBundledSources.Family.SDK, ['fixture'], [source])
			] : []
		} as FrontendBundledSources)).build()
		FrontendRegistryService.register([specification: {
				spec
			}, compiler: {
				throw new UnsupportedOperationException()
			}] as FrontendProvider)
		def project = new ProjectReference('Fixture', '1', language, 1, ProjectTarget.Game, root)
		def id = new CompilerProjectBundledSources(project).scan({
			false
		}).roots().first().modules().first().sources().first().id()
		def installed = new CompilerInstalledSourceVfs(project)
		def path = installed.register(id)
		installed.refresh()
		def events = []
		def observation = installed.vfs().observe { events << it }

		expect:
		new String(installed.vfs().read(path), StandardCharsets.UTF_8) == 'initial'

		when:
		events.clear()
		content.set('updated')
		installed.refresh()

		then:
		new String(installed.vfs().read(path), StandardCharsets.UTF_8) == 'updated'
		events.size() == 1

		when:
		present.set(false)
		installed.refresh()

		then:
		!installed.vfs().snapshot().entries().containsKey(path)
		events.size() == 2

		cleanup:
		observation?.subscription()?.close()
		installed?.close()
		FrontendRegistryService.unregister(language)
		Files.deleteIfExists(root)
	}
	def 'installed snapshots carry their captured revision and reject an older publication'() {
		given:
		def root = Files.createTempDirectory('catalog-reader')
		def language = 'catalog-reader-fixture'
		def content = new AtomicReference<String>('first')
		def source = new FrontendBundledSources.Source('main.fixture', FrontendBundledSources.Role.SOURCE,
				Optional.of({
					-> new ByteArrayInputStream(content.get().getBytes(StandardCharsets.UTF_8))
				} as FrontendBundledSources.Opener))
		def spec = FrontendSpec.builder().languageId(language).bundledSources(Optional.of({ major, target, cancellation ->
			[
				new FrontendBundledSources.Module(FrontendBundledSources.Family.SDK, ['fixture'], [source])
			]
		} as FrontendBundledSources)).build()
		FrontendRegistryService.register([specification: {
				spec
			}, compiler: {
				throw new UnsupportedOperationException()
			}] as FrontendProvider)
		def project = new ProjectReference('Fixture', '1', language, 1, ProjectTarget.Game, root)
		def id = new CompilerProjectBundledSources(project).scan({
			false
		}).roots().first().modules().first().sources().first().id()
		def reader = new p.studio.app.compiler.CompilerProjectSourceReader(project)
		def request = new p.studio.api.project.ProjectSourceReader.InstalledSource(id)
		def first = reader.read(request, { false })
		def published = []

		when:
		content.set('other')
		def second = reader.read(request, { false })

		then:
		first.text() == 'first'
		second.text() == 'other'
		first.revision().present
		second.revision().present
		!reader.publishCurrentInstalled(request, first.revision().get(), {
			published << first.text()
		})
		reader.publishCurrentInstalled(request, second.revision().get(), {
			published << second.text()
		})
		published == ['other']

		cleanup:
		reader?.close()
		FrontendRegistryService.unregister(language)
		Files.deleteIfExists(root)
	}

	def 'legacy readers decline token publication by default'() {
		given:
		def reader = { request, cancelled ->
			new p.studio.api.project.ProjectSourceReader.Problem(p.studio.api.project.ProjectSourceReader.Issue.UNAVAILABLE)
		} as p.studio.api.project.ProjectSourceReader
		def request = new p.studio.api.project.ProjectSourceReader.InstalledSource('id')
		def revision = new p.studio.api.project.SourceRevision(UUID.randomUUID(), 1)
		def published = false

		expect:
		!reader.isCurrentInstalled(request, revision)
		!reader.publishCurrentInstalled(request, revision, { published = true })
		!published
	}
}
