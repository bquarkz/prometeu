package p.studio.api.automation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.studio.api.values.ValueMaps;

/** Stable domain failure codes, independent of HTTP status and JSON-RPC errors. */
public record AutomationFailure(
        Code code,
        String message,
        Map<String, Object> runtimeError,
        Map<String, Object> details,
        RuntimeObservation observation) {
    public AutomationFailure(
            Code code,
            String message,
            Map<String, Object> runtimeError,
            Map<String, Object> details) {
        this(code, message, runtimeError, details, null);
    }

    public AutomationFailure(Code code, String message) {
        this(code, message, Map.of());
    }

    public AutomationFailure(Code code, String message, Map<String, Object> runtimeError) {
        this(code, message, runtimeError, Map.of());
    }

    public enum Code {
        PROJECT_NOT_OPEN,
        NOT_GRANTED,
        INVALID_TASK,
        BUSY,
        CLOSED,
        CLEANUP_FAILED,
        UNSUPPORTED_LANGUAGE,
        UNSUPPORTED_CAPABILITY,
        REFERENCE_NOT_FOUND,
        DOCUMENTATION_UNAVAILABLE,
        OUTSIDE_PROJECT_SCOPE,
        READ_ONLY_SCOPE,
        OPERATION_NOT_FOUND,
        CLIENT_REQUEST_CONFLICT,
        RUNTIME_UNAVAILABLE,
        RUNTIME_INCOMPATIBLE,
        SESSION_NOT_FOUND,
        BUILD_NOT_FOUND,
        ANIMATION_INVALID,
        ANIMATION_CONFLICT,
        IMAGE_INVALID,
        IMAGE_CONFLICT,
        NO_FRAME_AVAILABLE,
        LIMIT_EXCEEDED,
        NOT_CANCELABLE,
        MEMCARD_ERROR,
        INFRASTRUCTURE_FAILURE,
        LANGUAGE_QUERY_TIMEOUT,
        LANGUAGE_QUERY_CANCELLED,
        LANGUAGE_SERVER_UNAVAILABLE,
        LANGUAGE_QUERY_PROTOCOL_FAILURE,
        LANGUAGE_QUERY_INTERNAL_FAILURE,
        LANGUAGE_QUERY_CLEANUP_FAILED,
        LANGUAGE_QUERY_REVISION_MISMATCH
    }

    public AutomationFailure {
        Objects.requireNonNull(code);
        Objects.requireNonNull(message);
        var copy = new LinkedHashMap<String, Object>();
        if (runtimeError != null)
            runtimeError.forEach((key, value) -> copy.put(key, freeze(value)));
        runtimeError = Collections.unmodifiableMap(copy);
        details = ValueMaps.object(details);
    }

    private static Object freeze(Object value) {
        if (value instanceof Map<?, ?> map) {
            var copy = new LinkedHashMap<Object, Object>();
            map.forEach((key, item) -> copy.put(key, freeze(item)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list)
            return list.stream().map(AutomationFailure::freeze).toList();
        return value;
    }
}
