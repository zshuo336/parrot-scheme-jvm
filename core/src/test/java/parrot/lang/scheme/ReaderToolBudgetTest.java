package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReaderToolBudgetTest {
    @Test void readOnlyToolsCanBoundReaderAllocationAndWorkOutsideAnEngine() {
        Source.Error allocation = assertThrows(Source.Error.class, () -> Reader.readAll("x", "(a b c)", new ResourceLimits(128, 128, 0)));
        assertEquals("resource", allocation.code);
        Source.Error work = assertThrows(Source.Error.class, () -> Reader.readAll("x", ";" + " ".repeat(1000), new ResourceLimits(1 << 20, 1 << 20, 0, 100)));
        assertEquals("resource", work.code);
        assertEquals(1, Reader.readAll("next", "42", ResourceLimits.DEFAULT).size());
    }
}
