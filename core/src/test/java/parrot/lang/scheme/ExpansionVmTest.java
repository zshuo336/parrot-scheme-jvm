package parrot.lang.scheme;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ExpansionVmTest {
    @TempDir Path directory;
    @Test void compilerOwnedVmKeepsPortsOpenBetweenApplicationsAndClosesThemAtTheEnd() throws Exception {
        Path file=directory.resolve("source.txt"); Files.writeString(file,"abc");
        String source="(let ((p (open-file-input-port \""+file+"\"))) (lambda (input) p))";
        Compiler.Code code=new Compiler().compile(new Reader("expansion.ss",source).readAll());
        Engine.Expansion vm=new Engine.Expansion(code);
        Value.Procedure procedure=(Value.Procedure)vm.initialize();
        Source.Span span=new Source.Span("call.ss",0,0,1,1);
        Ports.Port port=(Ports.Port)vm.apply(procedure,Value.FALSE,span);
        assertEquals(97,port.take(span));
        assertSame(port,vm.apply(procedure,Value.FALSE,span));
        vm.close(); assertEquals("i/o",assertThrows(Source.Error.class,()->port.take(span)).code); vm.close();
        assertThrows(IllegalStateException.class,()->vm.apply(procedure,Value.FALSE,span));
    }
    @Test void closingCompiledCodeReleasesAllRegisteredExpansionVmResources() throws Exception {
        Path file=directory.resolve("source.txt"); Files.writeString(file,"data");
        Compiler.Code code=new Compiler().compile(new Reader("port.ss","(open-file-input-port \""+file+"\")").readAll());
        Engine.Expansion vm=new Engine.Expansion(code);
        Ports.Port port=(Ports.Port)vm.initialize();
        Compiler.Code owner=new Compiler.Code(java.util.List.of()); owner.expansionVMs.add(vm);
        Source.Span span=new Source.Span("call.ss",0,0,1,1);
        assertEquals(100,port.take(span)); owner.closeExpansions();
        assertEquals("i/o",assertThrows(Source.Error.class,()->port.take(span)).code);
        owner.closeExpansions();
    }
}
