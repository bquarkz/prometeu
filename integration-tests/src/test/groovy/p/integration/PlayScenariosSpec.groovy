package p.integration

import p.studio.app.runtime.PlayScenarios
import spock.lang.Specification
import spock.lang.TempDir
import java.nio.file.Path

class PlayScenariosSpec extends Specification {
    @TempDir Path root

    def 'Pong preloads and plays sound on the selected runtime'() {
        expect: new PlayScenarios(root).pongPreloadsAndPlaysSoundOnTheSelectedRuntime() == null
    }
    def 'generated scene uses only an explicitly paired native target'() {
        expect: new PlayScenarios(root).generatedScenePlayUsesOnlyAnExplicitlyPairedNativeTarget() == null
    }
    def 'UI-only scene draws the published glyph'() {
        expect: new PlayScenarios(root).uiOnlySceneDrawsPublishedGlyphFromItsCartridge() == null
    }
    def 'persistent dirty stop refuses until commit and disposable play preserves media'() {
        expect: new PlayScenarios(root).persistentDirtyStopRefusesThenGuestCommitsAndHeadlessReadsWhileDisposableNeverOverwrites() == null
    }
    def 'paused arena finishes pending cleanup before exit'() {
        expect: new PlayScenarios(root).pausedArenaPlayCompletesPendingCleanupBeforeItsProcessExits() == null
    }
    def 'failed first arena reports its cause without an active behaviour'() {
        expect: new PlayScenarios(root).failedFirstArenaReportsItsCauseWithoutAnActiveBehaviour() == null
    }
}
