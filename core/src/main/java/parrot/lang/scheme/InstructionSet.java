package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.List;

/** Immutable description of the private, in-memory instruction set; not a bytecode import API. */
public final class InstructionSet {
    public static final int VERSION = 1;
    private InstructionSet() {}

    public static final class Entry {
        public final String opcode, operand, input, output, control, runtimeChecks, capability;
        private Entry(Compiler.Op op, String operand, String input, String output, String control,
                      String runtimeChecks, String capability) {
            opcode = op.name(); this.operand = operand; this.input = input; this.output = output;
            this.control = control; this.runtimeChecks = runtimeChecks; this.capability = capability;
        }
    }

    public static List<Entry> entries() {
        List<Entry> result = new ArrayList<>();
        for (Compiler.Op op : Compiler.Op.values()) result.add(describe(op));
        return List.copyOf(result);
    }

    private static Entry describe(Compiler.Op op) {
        String operand = "none", input = "S", output = "S", control = "next", checks = "none", capability = "none";
        switch (op) {
            case CONST: operand = "Value"; output = "S single"; break;
            case LOAD: operand = "String|Binding"; output = "S single"; checks = "bound,initialized"; break;
            case LOCAL: operand = "Address"; output = "S single"; checks = "initialized"; break;
            case DEFINE: case SET: case INIT_LOCAL: case STORE_LOCAL:
                operand = op == Compiler.Op.DEFINE || op == Compiler.Op.SET ? "String|Binding" : "Address";
                input = "S bundle"; output = "S single";
                checks = op == Compiler.Op.INIT_LOCAL ? "single,uninitialized" : op == Compiler.Op.DEFINE
                    ? "single,strict-initializer-once" : "single,bound,initialized";
                break;
            case POP: input = "S bundle"; break;
            case DUP: input = "S a"; output = "S a a"; break;
            case SWAP: input = "S a b"; output = "S b a"; break;
            case BRANCH_FALSE:
                operand = "pc"; input = "S bundle"; control = "next|target"; checks = "single"; break;
            case JUMP: operand = "pc"; control = "target"; break;
            case CLOSURE: operand = "Code"; output = "S closure"; break;
            case CASE_LAMBDA: operand = "n"; input = "S closure*n"; output = "S procedure"; break;
            case CALL: case TAILCALL:
                operand = "n"; input = op == Compiler.Op.CALL ? "S bundle*(n+1)" : "bundle*(n+1)";
                output = op == Compiler.Op.CALL ? "S bundle" : "delivered bundle";
                control = op == Compiler.Op.CALL ? "call-return" : "tail-transfer";
                checks = "single,procedure,arity"; capability = "dynamic-target-at-host-boundary"; break;
            case RETURN: input = "bundle"; output = "delivered bundle"; control = "return-target"; break;
            default: throw new IllegalStateException("Missing instruction contract: " + op);
        }
        return new Entry(op, operand, input, output, control, checks, capability);
    }
}
