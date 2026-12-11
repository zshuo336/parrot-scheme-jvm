package parrot.lang.scheme;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Compile-time bytecode verifier enforcing {@link EngineSecurityPolicy} opcode whitelists before
 * the VM executes a single instruction. Macro expansion and identifier renaming cannot bypass it.
 */
final class BytecodeVerifier {
    private BytecodeVerifier() {}

    static void verify(Compiler.Code root, EngineSecurityPolicy policy) {
        if (root == null || policy == null || policy.isUnrestricted()) return;
        Set<Compiler.Code> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        walk(root, policy, visited);
    }

    static void verifyAll(List<Compiler.Code> units, EngineSecurityPolicy policy) {
        if (units == null || policy == null || policy.isUnrestricted()) return;
        Set<Compiler.Code> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Compiler.Code unit : units) walk(unit, policy, visited);
    }

    private static void walk(Compiler.Code code, EngineSecurityPolicy policy, Set<Compiler.Code> visited) {
        if (code == null || !visited.add(code)) return;
        for (Compiler.Instruction instr : code.instructions) {
            policy.checkOpcode(instr.op, instr.span);
            if (instr.arg instanceof Compiler.Code) {
                walk((Compiler.Code) instr.arg, policy, visited);
            } else if (instr.arg instanceof List<?>) {
                for (Object item : (List<?>) instr.arg) {
                    if (item instanceof Compiler.Code) walk((Compiler.Code) item, policy, visited);
                }
            }
        }
        for (Compiler.Code dep : code.dependencies) {
            walk(dep, policy, visited);
        }
    }
}
