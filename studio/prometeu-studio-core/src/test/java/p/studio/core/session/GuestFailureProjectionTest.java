package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.*;

class GuestFailureProjectionTest {
    @Test
    void nativeWatchdogAndGuestFaultStayExactAndSeparateFromObservationMetadata() {
        var error =
                Map.<String, Object>of(
                        "code",
                        "watchdog_expired",
                        "message",
                        "native message",
                        "details",
                        Map.of("hostTickLimit", 100000));
        var observation =
                RuntimeObservation.unknown("session", "build")
                        .transition(
                                RuntimeObservation.Lifecycle.BOOTED,
                                "advance",
                                Map.of("error", error, "runtimeVersion", "fixture"));
        var failure =
                DefaultGuestTestTools.nativeFailure(
                        new AutomationOutcome(
                                AutomationOutcome.Kind.INFRASTRUCTURE_FAILURE,
                                1,
                                0,
                                List.of(),
                                null,
                                Map.of(),
                                observation));
        assertEquals(error, failure.runtimeError());
        assertEquals("native message", failure.message());
        assertFalse(failure.runtimeError().containsKey("runtimeVersion"));
        assertSame(observation, failure.observation());
        var fault = Map.<String, Object>of("kind", "vm_panic", "summary", "native panic", "pc", 7);
        var failed =
                DefaultGuestTestTools.nativeFailure(
                        new AutomationOutcome(
                                AutomationOutcome.Kind.GUEST_FAULT,
                                1,
                                0,
                                List.of(),
                                null,
                                Map.of(),
                                observation.transition(
                                        RuntimeObservation.Lifecycle.GUEST_OBSERVED,
                                        "fault",
                                        Map.of("fault", fault))));
        assertEquals(fault, failed.runtimeError());
        assertEquals("native panic", failed.message());
    }
}
