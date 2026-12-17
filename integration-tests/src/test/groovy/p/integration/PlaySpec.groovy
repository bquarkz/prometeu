package p.integration

import com.fasterxml.jackson.databind.ObjectMapper
import p.packer.Packer
import p.studio.app.compiler.CompilerBuildGatewayAdapter
import p.studio.app.assets.AssetBudgetInspection
import p.studio.app.operation.ExecutorOperationExecutor
import p.studio.app.packer.NativePackExecution
import p.studio.app.shipper.NativeManifestExecution
import p.studio.api.preferences.RuntimeSettingsStore
import p.studio.app.runtime.studio.StudioRuntimeGateway
import p.studio.api.project.ProjectLocalStudioSetup
import p.studio.core.project.ProjectCatalogService
import p.studio.core.project.ProjectLocalStudioSetupStore
import p.studio.core.shipper.StudioShipperService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PlaySpec extends Specification {
    @TempDir Path root

    def 'a built project can pause before play and resume frames'() {
        given:
        Files.createDirectories(root.resolve('src'))
        Files.writeString(root.resolve('prometeu.json'), '{"manifest_version":2,"app_id":"00000000-0000-4000-8000-00000000002a","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","name":"play-probe","version":"1","language":"pbs","stdlib":"1","target":"Game","dependencies":[]}')
        Files.writeString(root.resolve('src/mod.barrel'), 'pub fn frame() -> void;')
        Files.writeString(root.resolve('src/main.pbs'), '[Frame] fn frame() -> void {}')
        def mapper = new ObjectMapper()
        def setup = new ProjectLocalStudioSetup(System.getProperty('prometeu.runtime'), null)
        def project = new ProjectCatalogService(root, mapper, new ProjectLocalStudioSetupStore(mapper)).openProject(root)
        def workers = Executors.newFixedThreadPool(2)
        def packer = Packer.bootstrap(mapper, { ignored -> })
        def settings = [load: { System.getProperty('prometeu.runtime') }, save: { String ignored -> throw new UnsupportedOperationException() }] as RuntimeSettingsStore
        def shipper = new StudioShipperService(new CompilerBuildGatewayAdapter(), packer.workspaceService(), mapper, new ExecutorOperationExecutor(workers))
                .withAssetPreflight(new AssetBudgetInspection(mapper, packer.workspaceService(), { ignored -> setup }))
                .withPackExecution(new NativePackExecution(settings, mapper, packer.workspaceService()))
                .withManifestExecution(new NativeManifestExecution(settings))
                .withProjectSetup({ ignored -> setup })
        def build = shipper.prepare(project, { ignored -> }).completion().toCompletableFuture().get(30, TimeUnit.SECONDS)
        assert build.success(): build.diagnostics().toString()
        def connection = new StudioRuntimeGateway(mapper).start(project, setup, { ignored -> })

        when:
        connection.pause().get(3, TimeUnit.SECONDS)
        connection.startExecution().get(3, TimeUnit.SECONDS)
        Thread.sleep(80)
        def before = connection.acquireLatestFrame()

        then:
        before == null

        when:
        connection.resume().get(3, TimeUnit.SECONDS)
        def frame = null
        def deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (frame == null && System.nanoTime() < deadline) {
            frame = connection.acquireLatestFrame()
            if (frame == null) Thread.sleep(5)
        }

        then:
        frame != null
        frame.width() == 640

        when:
        frame.close()
        connection.stopAsync().get(5, TimeUnit.SECONDS)

        then:
        connection.completion().get(3, TimeUnit.SECONDS) == 0

        cleanup:
        if (connection != null && !connection.completion().isDone()) connection.stopAsync().get(5, TimeUnit.SECONDS)
        packer?.close()
        workers?.shutdownNow()
    }
}
