package parrot.lang.scheme.testkit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.ResourceLimits;

/** 使用旧 SDK 编译一次，三个独立 JVM 依次读写同一份业务状态。 */
public final class SdkUpgradeClient {
    public static void main(String[] args) throws Exception {
        Path expectedJar = Path.of(args[0]);
        Path actualJar = Path.of(Engine.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (!Files.isSameFile(actualJar, expectedJar)) throw new AssertionError(actualJar);
        Path data = Path.of(args[1]);
        int stage = Integer.parseInt(args[2]);
        String run = args[3];
        if (!run.matches("[A-Za-z0-9_-]+") || stage < 1 || stage > 3) throw new IllegalArgumentException();
        String input = stage == 1 ? "'()" : "(call-with-input-file \"state-" + (stage - 1) + ".ss\" read)";
        String program = "(import (rnrs)) (define previous " + input + ") "
            + "(define state (cons (list \"" + run + "\" " + stage + ") previous)) "
            + "(call-with-output-file \"state-" + stage + ".ss\" (lambda (port) (write state port))) "
            + "state";
        try (Engine engine = new Engine(System.out::print, Map.of(), List.of(), ResourceLimits.DEFAULT, data)) {
            String actual = Engine.write(engine.evaluate("upgrade.ss", program).value);
            StringBuilder expected = new StringBuilder("(");
            for (int i = stage; i >= 1; i--) {
                if (i < stage) expected.append(' ');
                expected.append("(\"").append(run).append("\" ").append(i).append(')');
            }
            expected.append(')');
            if (!expected.toString().equals(actual)) throw new AssertionError(actual);
            System.out.println(actual);
        }
    }
}
