package parrot.lang.scheme.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReplInterruptIT {
    @TempDir Path directory;
    @Test void sigintCancelsRunningCodeAndTheSameProcessAcceptsAnotherExpression() throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/bin/kill")),"POSIX signal test");
        Path output=directory.resolve("stdout.txt"), errors=directory.resolve("stderr.txt");
        Process child=new ProcessBuilder(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
            "-Xmx128m","-jar",Path.of(System.getProperty("cli.jar")).toAbsolutePath().toString(),"--repl"))
            .redirectOutput(output.toFile()).redirectError(errors.toFile()).start();
        try {
            java.io.OutputStream input=child.getOutputStream();
            input.write((":budget 1000000000\n(define count 0)\n"
                +"(let loop () (set! count (+ count 1)) "
                +"(if (= count 1) (begin (display \"RUNNING\") (newline)) #f) (loop))\n").getBytes(StandardCharsets.UTF_8)); input.flush();
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(!Files.readString(output).contains("RUNNING") && child.isAlive() && System.nanoTime()<deadline)Thread.sleep(10);
            assertTrue(Files.readString(output).contains("RUNNING"),Files.readString(errors));
            Process signal=new ProcessBuilder("/bin/kill","-INT",Long.toString(child.pid())).start();
            try { assertTrue(signal.waitFor(5,TimeUnit.SECONDS)); assertEquals(0,signal.exitValue()); }
            finally { if(signal.isAlive()) { signal.destroyForcibly(); assertTrue(signal.waitFor(5,TimeUnit.SECONDS)); } }
            input.write("(+ 20 22)\n(> count 0)\n:quit\n".getBytes(StandardCharsets.UTF_8)); input.close();
            assertTrue(child.waitFor(15,TimeUnit.SECONDS),"REPL did not recover after SIGINT");
            assertEquals(0,child.exitValue(),Files.readString(errors));
            assertTrue(Files.readString(errors).contains("[cancelled]"),Files.readString(errors));
            assertTrue(Files.readString(output).contains("42\n"),Files.readString(output));
            assertTrue(Files.readString(output).contains("#t\n"),Files.readString(output));
        } finally { if(child.isAlive()) { child.destroyForcibly(); assertTrue(child.waitFor(5,TimeUnit.SECONDS)); } }
    }
}
