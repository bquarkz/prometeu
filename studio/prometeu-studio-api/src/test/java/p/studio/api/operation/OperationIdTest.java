package p.studio.api.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class OperationIdTest {
    @Test
    void rejectsBlankValues() {
        assertThrows(IllegalArgumentException.class, () -> new OperationId(" "));
    }

    @Test
    void preservesStableValue() {
        assertEquals("build-42", new OperationId("build-42").value());
    }
}
