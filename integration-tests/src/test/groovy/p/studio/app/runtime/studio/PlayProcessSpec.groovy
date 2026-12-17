package p.studio.app.runtime.studio

import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import java.nio.file.Path

class PlayProcessSpec extends Specification {
    @TempDir Path root

    @Unroll
    def 'real runtime process: #scenario'() {
        given:
        def cases = new PlayProcessCases()

        when:
        if (usesRoot) cases."$method"(root.resolve('case'))
        else cases."$method"()

        then:
        noExceptionThrown()

        where:
        scenario                              | method                                                     | usesRoot
        'stale debug epoch'                   | 'typedDebugRejectsStaleEpoch'                             | false
        'nested source steps'                 | 'sourceStepsFollowNestedCallsInTheOwnedPlayVm'             | true
        'debug writes'                        | 'writesOnlyMatchingPrimitivesInThePausedOwnedVm'          | true
        'breakpoints and inspection'          | 'debugWireInstallsBreakpointBeforeStartAndReadsTheStoppedVm' | true
        'sprite metrics'                      | 'spriteMetricsCrossTheActualFrameChannel'                  | true
        'program digest mismatch'             | 'differentLoadedProgramIsRejectedBeforeReadyOrStart'      | false
        'frame ownership and stop'            | 'liveFramesRemainStableDuringSlowPresentationAndStopIsConfirmed' | false
        'pause before start'                  | 'pauseBeforeStartWaitsForExplicitResume'                  | false
        'broken video and control'            | 'brokenVideoAndControlKillTheOwnedProcessAndKeepLogs'     | false
    }
}
