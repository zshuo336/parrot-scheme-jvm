package parrot.lang.scheme;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;

/** Checks internal code before execution; this is not a serialized-code loader. */
final class Verifier {
    private Verifier() {}

    static void verify(Compiler.Code root) {
        Deque<Compiler.Code> pending = new ArrayDeque<>(); pending.add(root);
        Set<Compiler.Code> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        int instructions = 0;
        while (!pending.isEmpty()) {
            Compiler.Code code = pending.pop();
            if (!seen.contains(code)) ResourceBudget.allocate(96);
            if (!seen.add(code)) continue;
            instructions += code.instructions.size();
            if (instructions > 100_000) fail(code, "Compiled instruction limit exceeded");
            if (code.instructions.isEmpty()) fail(code, "Empty code");
            if (code.locals.size() < code.parameters.size() + (code.rest == null ? 0 : 1)) fail(code, "Invalid parameter slots");
            for (Compiler.Instruction instruction : code.instructions) {
                if (instruction == null || instruction.op == null || instruction.span == null) fail(code, "Invalid instruction metadata");
                Compiler.checkCancelled(code,instruction.span);
                Object arg = instruction.arg;
                switch (instruction.op) {
                    case CONST: if (!(arg instanceof Value)) fail(code, "Invalid constant"); break;
                    case LOAD: case SET: case DEFINE:
                        if (!(arg instanceof String) && !(arg instanceof Binding)) fail(code, "Invalid global binding");
                        if (arg instanceof Binding && (((Binding) arg).syntax != null || ((Binding) arg).transformer != null)) fail(code, "Syntax binding in variable instruction");
                        if ((instruction.op == Compiler.Op.DEFINE || instruction.op == Compiler.Op.SET) && arg instanceof Binding
                                && ((Binding) arg).owner != code.root()) fail(code, "Write to imported binding");
                        break;
                    case LOCAL: case INIT_LOCAL: case STORE_LOCAL: {
                        if (!(arg instanceof Compiler.Address)) fail(code, "Invalid lexical address");
                        Compiler.Address address = (Compiler.Address) arg;
                        Compiler.Code owner = code;
                        if (address.depth < 0 || address.depth > 1024) fail(code, "Invalid lexical depth");
                        for (int i = 0; i < address.depth && owner != null; i++) owner = owner.parent;
                        if (owner == null || address.slot < 0 || address.slot >= owner.locals.size()) fail(code, "Invalid lexical slot");
                        break;
                    }
                    case BRANCH_FALSE: case JUMP:
                        if (!(arg instanceof Integer) || (Integer) arg < 0 || (Integer) arg >= code.instructions.size()) fail(code, "Invalid branch target");
                        break;
                    case CALL: case TAILCALL: case CASE_LAMBDA:
                        if (!(arg instanceof Integer) || (Integer) arg < 0 || (Integer) arg > 65_536) fail(code, "Invalid argument count");
                        break;
                    case CLOSURE:
                        if (!(arg instanceof Compiler.Code) || ((Compiler.Code) arg).parent != code) fail(code, "Invalid closure parent");
                        pending.push((Compiler.Code) arg); break;
                    default: if (arg != null) fail(code, "Unexpected instruction operand");
                }
            }
            checkStack(code);
        }
    }

    private static void checkStack(Compiler.Code code) {
        // Persistent stacks share their tails; straight-line code does not copy whole stacks.
        ResourceBudget.array(code.instructions.size(), 48);
        int[] heights = new int[code.instructions.size()]; Arrays.fill(heights, -1);
        Stack[] stacks = new Stack[code.instructions.size()];
        boolean[] queued = new boolean[code.instructions.size()];
        heights[0] = 0; Deque<Integer> pending = new ArrayDeque<>(); pending.add(0);
        queued[0] = true;
        while (!pending.isEmpty()) {
            int pc = pending.pop(), height = heights[pc];
            queued[pc] = false;
            Stack stack = stacks[pc];
            Compiler.Instruction instruction = code.instructions.get(pc);
            Compiler.checkCancelled(code,instruction.span);
            int need = 0, change = 0;
            switch (instruction.op) {
                case CONST: case LOAD: case LOCAL: case CLOSURE: change = 1; break;
                case DEFINE: case SET: case INIT_LOCAL: case STORE_LOCAL: need = 1; break;
                case POP: case BRANCH_FALSE: need = 1; change = -1; break;
                case DUP: need = 1; change = 1; break;
                case SWAP: need = 2; break;
                case CALL: case TAILCALL: need = (Integer) instruction.arg + 1; change = 1 - need; break;
                case CASE_LAMBDA: need = (Integer) instruction.arg; change = 1 - need; break;
                case RETURN: need = 1; break;
                default: break;
            }
            if (height < need) fail(code, "Operand stack underflow");
            if ((instruction.op == Compiler.Op.RETURN && height != 1)
                    || (instruction.op == Compiler.Op.TAILCALL && height != need)) fail(code, "Unbalanced return stack");
            if (instruction.op == Compiler.Op.RETURN || instruction.op == Compiler.Op.TAILCALL) continue;
            switch (instruction.op) {
                case CONST: stack = new Stack(SINGLE, stack); break;
                case LOAD: case LOCAL: stack = new Stack(SINGLE, stack); break;
                case CLOSURE: stack = new Stack(CLOSURE, stack); break;
                case DEFINE: case SET: case INIT_LOCAL: case STORE_LOCAL:
                    stack = new Stack(SINGLE, stack.tail); break;
                case POP: case BRANCH_FALSE: stack = stack.tail; break;
                case DUP: stack = new Stack(stack.type, stack); break;
                case SWAP:
                    stack = new Stack(stack.tail.type, new Stack(stack.type, stack.tail.tail)); break;
                case CASE_LAMBDA:
                    for (int i = 0; i < need; i++) {
                        Compiler.checkCancelled(code, instruction.span);
                        if (stack.type != CLOSURE) fail(code, "CASE_LAMBDA requires compiler-created closures");
                        stack = stack.tail;
                    }
                    stack = new Stack(PROCEDURE, stack); break;
                case CALL:
                    for (int i = 0; i < need; i++) {
                        Compiler.checkCancelled(code, instruction.span); stack = stack.tail;
                    }
                    stack = new Stack(BUNDLE, stack); break;
                default: break;
            }
            int next = height + change;
            if (next > 65_536) fail(code, "Operand stack limit exceeded");
            if (instruction.op == Compiler.Op.JUMP || instruction.op == Compiler.Op.BRANCH_FALSE)
                merge(code, heights, stacks, queued, pending, (Integer) instruction.arg, next, stack);
            if (instruction.op != Compiler.Op.JUMP) merge(code, heights, stacks, queued, pending, pc + 1, next, stack);
        }
    }

    // A call may return any number of values; its consumers still check cardinality at runtime.
    private static final byte CLOSURE = 0, PROCEDURE = 1, SINGLE = 2, BUNDLE = 3;
    private static final class Stack {
        final byte type;
        final Stack tail;
        Stack(byte type, Stack tail) { ResourceBudget.allocate(32); this.type = type; this.tail = tail; }
    }
    private static void merge(Compiler.Code code, int[] heights, Stack[] stacks, boolean[] queued,
                              Deque<Integer> pending, int pc, int height, Stack incoming) {
        if (pc >= heights.length) fail(code, "Execution falls outside code");
        boolean changed = heights[pc] == -1;
        if (changed) { heights[pc] = height; stacks[pc] = incoming; }
        else {
            if (heights[pc] != height) fail(code, "Inconsistent stack height at branch");
            Stack old = stacks[pc], a = old, b = incoming;
            int depth = 0;
            while (a != b) {
                Compiler.checkCancelled(code, code.instructions.get(pc).span);
                changed |= b.type > a.type;
                depth++; a = a.tail; b = b.tail;
            }
            if (changed) {
                ResourceBudget.array(depth, 1);
                byte[] joined = new byte[depth];
                a = old; b = incoming;
                for (int i = 0; i < depth; i++) {
                    Compiler.checkCancelled(code, code.instructions.get(pc).span);
                    joined[i] = (byte)Math.max(a.type, b.type); a = a.tail; b = b.tail;
                }
                for (int i = depth - 1; i >= 0; i--) {
                    Compiler.checkCancelled(code, code.instructions.get(pc).span);
                    a = new Stack(joined[i], a);
                }
                stacks[pc] = a;
            }
        }
        if (changed && !queued[pc]) { queued[pc] = true; pending.push(pc); }
    }
    private static void fail(Compiler.Code code, String message) {
        Compiler.Instruction first = code.instructions.isEmpty() ? null : code.instructions.get(0);
        Source.Span span = first == null || first.span == null ? new Source.Span("<code>", 0, 0, 1, 1) : first.span;
        throw new Source.Error("verify", message, span);
    }
}
