package p.integration

import com.fasterxml.jackson.databind.ObjectMapper
import p.packer.Packer
import p.studio.app.assets.AssetBudgetInspection
import p.studio.app.assets.AssetCapacityProfiles
import p.studio.app.compiler.CompilerBuildGatewayAdapter
import p.studio.app.operation.ExecutorOperationExecutor
import p.studio.app.packer.NativePackExecution
import p.studio.app.shipper.NativeManifestExecution
import p.studio.api.preferences.RuntimeSettingsStore
import p.studio.api.project.ProjectLocalStudioSetup
import p.studio.api.project.ScenePlayComposition

import p.studio.api.execution.PlayOptions
import p.studio.app.runtime.studio.StudioRuntimeGateway
import p.studio.core.project.*
import p.studio.core.shipper.StudioShipperService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ScenePlaySpec extends Specification {
    @TempDir Path root

    def 'scene play boots its own published cartridge without writing generated sources'() {
        given:
        Files.createDirectories(root.resolve('src'))
        Files.writeString(root.resolve('prometeu.json'), '{"name":"board","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"00000000-0000-4000-8000-00000000002a","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","dependencies":[]}')
        ProjectSceneFiles.create(root, 'Board')
        ScenePlayCompositionFiles.save(root, new ScenePlayComposition([new ScenePlayComposition.Row('Board', true)]))
        def mapper = new ObjectMapper()
        def store = new ProjectLocalStudioSetupStore(mapper)
        def project = new ProjectCatalogService(root.parent, mapper, store).openProject(root)
        def setup = new ProjectLocalStudioSetup(System.getProperty('prometeu.runtime'), null)
        store.save(project, setup)
        def workers = Executors.newSingleThreadExecutor()
        def packer = Packer.bootstrap(mapper, { ignored -> })
        def settings = [load: { System.getProperty('prometeu.runtime') }, save: { String ignored -> throw new UnsupportedOperationException() }] as RuntimeSettingsStore
        def shipper = new StudioShipperService(new CompilerBuildGatewayAdapter(), packer.workspaceService(), mapper, new ExecutorOperationExecutor(workers))
                .withPackExecution(new NativePackExecution(settings, mapper, packer.workspaceService()))
                .withManifestExecution(new NativeManifestExecution(settings))
                .withAssetPreflight(new AssetBudgetInspection(mapper, packer.workspaceService(), store.&load))
                .withNativeSceneTarget(new AssetCapacityProfiles(mapper).&nativeSceneTarget)
        def build = shipper.preparePlay(project, setup, { ignored -> }).completion().toCompletableFuture().get(30, TimeUnit.SECONDS)

        expect:
        assert build.success(): build.diagnostics().toString()
        build.manifestPath() == root.resolve('.studio/arena-play/build/manifest.json')
        build.context().get('diskSourceSha256') == [:]
        build.executionSources().sources().values().any { it.kind() == 'generated' }
        Files.list(root.resolve('src')).withCloseable { !it.findAny().isPresent() }
        !Files.exists(root.resolve('build/program.pbx'))

        when:
        def connection = new StudioRuntimeGateway(mapper).startCartridge(build.manifestPath().parent, project, setup,
                { ignored -> }, PlayOptions.PERSISTENT, UUID.randomUUID().toString().replace('-', ''), build.executionSources(), { ignored -> })
        connection.startExecution().get(5, TimeUnit.SECONDS)
        def frame = null
        def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (frame == null && System.nanoTime() < deadline) {
            frame = connection.acquireLatestFrame()
            if (frame == null) Thread.sleep(10)
        }

        then:
        frame != null
        (frame.pixels().get(0) & 255) == 0
        (frame.pixels().get(1) & 255) == 0
        (frame.pixels().get(2) & 255) == 0

        cleanup:
        frame?.close()
        if (connection != null) { connection.stopAsync().get(5, TimeUnit.SECONDS); connection.close() }
        packer?.close()
        workers?.shutdownNow()
    }
}
