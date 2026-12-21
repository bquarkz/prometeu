package p.studio.integration

import javafx.application.Platform

/** Shared JavaFX lifecycle for desktop specifications in the same test worker. */
final class DesktopTestPlatform {
	private static boolean started

	static synchronized void start() {
		if (started) return
			Platform.startup({ Platform.setImplicitExit(false) } as Runnable)
		started = true
	}
}
