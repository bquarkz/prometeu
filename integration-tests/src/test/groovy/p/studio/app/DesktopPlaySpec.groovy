package p.studio.app

import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

@Requires({ System.getProperty('prometeu.desktop') == 'true' })
class DesktopPlaySpec extends Specification {
    @TempDir Path temporary

    def setupSpec() { DesktopPlayScenarios.toolkit() }
    def cleanupSpec() { DesktopPlayScenarios.stopToolkit() }

    def 'Beacon inspector edit is built and admitted to Play'() {
        when:
        scenarios().beaconInspectorChangeBuildsAndStartsTheCartridgeInPlay()

        then:
        noExceptionThrown()
    }

    def 'a real trap retains executed source after deletion and failed preparation'() {
        when:
        scenarios().realTrapShowsExecutedSourceAfterEditDeletionAndFailedPreparation()

        then:
        noExceptionThrown()
    }

    def 'Pong supports Play, zoom, pause, focus, stop and close'() {
        when:
        scenarios().realPongProjectPlayZoomPauseFocusStopAndClose()

        then:
        noExceptionThrown()
    }

    private DesktopPlayScenarios scenarios() {
        def fixture = new DesktopPlayScenarios()
        fixture.temporary = temporary
        fixture
    }
}
