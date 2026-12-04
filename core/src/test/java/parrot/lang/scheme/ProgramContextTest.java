package parrot.lang.scheme;

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProgramContextTest {
    @Test void defaultCommandLineContainsTheSourceName() {
        assertEquals("(\"embedded.ss\")",new Engine().evaluate("embedded.ss","(import (rnrs programs)) (command-line)").value.toString());
    }
    @Test void explicitArgumentsPreserveUnicodeEmptyStringsAndOptionSyntax() {
        assertEquals("(\"main.ss\" \"\" \"中文\" \"--library\")",new Engine().evaluate("main.ss",
            "(import (rnrs programs)) (command-line)",List.of("main.ss","","中文","--library")).value.toString());
    }
    @Test void returnedArgumentListsAndStringsAreIndependentSnapshots() {
        String code="(import (rnrs) (rnrs mutable-pairs) (rnrs mutable-strings)) "
            + "(define first (command-line)) (string-set! (car first) 0 #\\z) (set-cdr! first '()) (command-line)";
        assertEquals("(\"a.ss\" \"b\")",new Engine().evaluate("test",code,List.of("a.ss","b")).value.toString());
    }
    @Test void evalSeesTheSameExplicitProgramContext() {
        assertEquals("(\"main\" \"arg\")",new Engine().evaluate("test","(import (rnrs) (rnrs eval)) "
            + "(eval '(command-line) (environment '(rnrs programs)))",List.of("main","arg")).value.toString());
    }
    @Test void invalidContextsAreRejectedAtTheHostBoundary() {
        Engine engine=new Engine();
        assertThrows(IllegalArgumentException.class,()->engine.evaluate("test","1",List.of()));
        assertThrows(IllegalArgumentException.class,()->engine.evaluate("test","1",Collections.nCopies(4097,"x")));
        assertThrows(IllegalArgumentException.class,()->engine.evaluate("test","1",List.of("x".repeat(1_048_577))));
        assertThrows(IllegalArgumentException.class,()->engine.evaluate("test","1",List.of("\ud800")));
    }
}
