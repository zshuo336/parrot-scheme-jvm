package parrot.lang.scheme;

import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable, configurable execution security policy for {@link Engine}.
 *
 * <p>Supports four tiered modes ({@link Mode#DATA_ONLY}, {@link Mode#RESTRICTED_PURE},
 * {@link Mode#CAPABILITY_SANDBOX}, {@link Mode#TRUSTED_HOST}) plus fine-grained opcode, library,
 * binding, and resource whitelists enforced at both compile time and runtime.
 */
public final class EngineSecurityPolicy {

    /** Tiered security levels from zero-eval data parsing to trusted host execution. */
    public enum Mode {
        DATA_ONLY,
        RESTRICTED_PURE,
        CAPABILITY_SANDBOX,
        TRUSTED_HOST
    }

    /** Public mirror of the VM bytecode instruction set for explicit opcode whitelisting. */
    public enum Opcode {
        CONST,
        LOAD,
        DEFINE,
        SET,
        LOCAL,
        INIT_LOCAL,
        STORE_LOCAL,
        POP,
        DUP,
        SWAP,
        BRANCH_FALSE,
        JUMP,
        CLOSURE,
        CASE_LAMBDA,
        CALL,
        TAILCALL,
        RETURN;

        static Opcode fromInternal(Compiler.Op op) {
            return Opcode.valueOf(op.name());
        }
    }

    private static final Set<List<String>> PURE_STANDARD_LIBRARIES = Set.of(
            List.of("rnrs", "base"),
            List.of("rnrs", "lists"),
            List.of("rnrs", "control"),
            List.of("rnrs", "unicode"),
            List.of("rnrs", "bytevectors"),
            List.of("rnrs", "arithmetic", "fixnums"),
            List.of("rnrs", "arithmetic", "flonums"),
            List.of("rnrs", "arithmetic", "bitwise"),
            List.of("rnrs", "sorting"),
            List.of("rnrs", "hashtables"),
            List.of("rnrs", "exceptions"),
            List.of("rnrs", "conditions"),
            List.of("rnrs", "records", "syntactic"),
            List.of("rnrs", "records", "procedural"),
            List.of("rnrs", "records", "inspection")
    );

    private static final Set<String> RESTRICTED_BASE_FORBIDDEN_BINDINGS = Set.of(
            "call/cc",
            "call-with-current-continuation",
            "dynamic-wind",
            "set!"
    );

    private static final EngineSecurityPolicy TRUSTED_HOST_INSTANCE = builder(Mode.TRUSTED_HOST).build();

    private static final EngineSecurityPolicy DATA_ONLY_INSTANCE = builder(Mode.DATA_ONLY)
            .allowedOpcodes(EnumSet.noneOf(Opcode.class))
            .allowedLibraries(Set.of())
            .allowDynamicEval(false)
            .allowCallCC(false)
            .allowTopLevelMutation(false)
            .allowUserLibraries(false)
            .allowHostIO(false)
            .requirePureDataResult(true)
            .resourceLimits(new ResourceLimits(4L << 20, 1L << 20, 0L, 1_000_000L))
            .maxInstructionBudget(1L)
            .maxWallTime(Duration.ofMillis(200))
            .maxAstDepth(64)
            .maxCallDepth(1)
            .build();

    private static final EngineSecurityPolicy RESTRICTED_PURE_INSTANCE = builder(Mode.RESTRICTED_PURE)
            .allowedOpcodes(EnumSet.of(
                    Opcode.CONST, Opcode.LOAD, Opcode.DEFINE, Opcode.LOCAL, Opcode.INIT_LOCAL,
                    Opcode.POP, Opcode.DUP, Opcode.SWAP, Opcode.BRANCH_FALSE, Opcode.JUMP,
                    Opcode.CLOSURE, Opcode.CASE_LAMBDA, Opcode.CALL, Opcode.TAILCALL, Opcode.RETURN))
            .allowedLibraries(PURE_STANDARD_LIBRARIES)
            .forbiddenBindings(List.of("rnrs", "base"), RESTRICTED_BASE_FORBIDDEN_BINDINGS)
            .allowDynamicEval(false)
            .allowCallCC(false)
            .allowTopLevelMutation(false)
            .allowUserLibraries(false)
            .allowHostIO(false)
            .requirePureDataResult(true)
            .resourceLimits(new ResourceLimits(4L << 20, 64L << 10, 0L, 2_000_000L))
            .maxInstructionBudget(100_000L)
            .maxWallTime(Duration.ofMillis(200))
            .maxAstDepth(64)
            .maxCallDepth(128)
            .build();

    private static final EngineSecurityPolicy RESTRICTED_EXPR_INSTANCE = builder(Mode.RESTRICTED_PURE)
            .allowedOpcodes(EnumSet.of(
                    Opcode.CONST, Opcode.LOAD, Opcode.DEFINE, Opcode.LOCAL, Opcode.INIT_LOCAL,
                    Opcode.POP, Opcode.DUP, Opcode.SWAP, Opcode.BRANCH_FALSE, Opcode.JUMP,
                    Opcode.CALL, Opcode.TAILCALL, Opcode.RETURN))
            .allowedLibraries(Set.of(
                    List.of("rnrs", "base"),
                    List.of("rnrs", "lists"),
                    List.of("rnrs", "unicode"),
                    List.of("rnrs", "arithmetic", "fixnums")))
            .forbiddenBindings(List.of("rnrs", "base"), RESTRICTED_BASE_FORBIDDEN_BINDINGS)
            .allowDynamicEval(false)
            .allowCallCC(false)
            .allowTopLevelMutation(false)
            .allowUserLibraries(false)
            .allowHostIO(false)
            .requirePureDataResult(true)
            .resourceLimits(new ResourceLimits(2L << 20, 32L << 10, 0L, 500_000L))
            .maxInstructionBudget(25_000L)
            .maxWallTime(Duration.ofMillis(100))
            .maxAstDepth(48)
            .maxCallDepth(64)
            .build();

    private final Mode mode;
    private final Set<Opcode> allowedOpcodes; // null => unrestricted
    private final Set<List<String>> allowedLibraries; // null => unrestricted
    private final Map<List<String>, Set<String>> allowedBindings;
    private final Map<List<String>, Set<String>> forbiddenBindings;
    private final boolean allowDynamicEval;
    private final boolean allowCallCC;
    private final boolean allowTopLevelMutation;
    private final boolean allowUserLibraries;
    private final boolean allowHostIO;
    private final boolean requirePureDataResult;
    private final ResourceLimits resourceLimits;
    private final long maxInstructionBudget;
    private final Duration maxWallTime;
    private final int maxAstDepth;
    private final int maxCallDepth;

    private EngineSecurityPolicy(Builder b) {
        this.mode = b.mode;
        this.allowedOpcodes = b.allowedOpcodes == null
                ? null
                : Collections.unmodifiableSet(b.allowedOpcodes.isEmpty()
                        ? EnumSet.noneOf(Opcode.class)
                        : EnumSet.copyOf(b.allowedOpcodes));
        this.allowedLibraries = b.allowedLibraries == null
                ? null
                : Collections.unmodifiableSet(new LinkedHashSet<>(b.allowedLibraries));
        Map<List<String>, Set<String>> ab = new LinkedHashMap<>();
        b.allowedBindings.forEach((k, v) -> ab.put(List.copyOf(k), Set.copyOf(v)));
        this.allowedBindings = Collections.unmodifiableMap(ab);
        Map<List<String>, Set<String>> fb = new LinkedHashMap<>();
        b.forbiddenBindings.forEach((k, v) -> fb.put(List.copyOf(k), Set.copyOf(v)));
        this.forbiddenBindings = Collections.unmodifiableMap(fb);
        this.allowDynamicEval = b.allowDynamicEval;
        this.allowCallCC = b.allowCallCC;
        this.allowTopLevelMutation = b.allowTopLevelMutation;
        this.allowUserLibraries = b.allowUserLibraries;
        this.allowHostIO = b.allowHostIO;
        this.requirePureDataResult = b.requirePureDataResult;
        this.resourceLimits = Objects.requireNonNull(b.resourceLimits, "resourceLimits");
        if (b.maxInstructionBudget < 1 || b.maxInstructionBudget > 1_000_000_000L)
            throw new IllegalArgumentException("maxInstructionBudget must be 1..1000000000");
        this.maxInstructionBudget = b.maxInstructionBudget;
        if (b.maxWallTime == null || b.maxWallTime.isZero() || b.maxWallTime.isNegative())
            throw new IllegalArgumentException("maxWallTime must be positive");
        this.maxWallTime = b.maxWallTime;
        if (b.maxAstDepth < 1 || b.maxAstDepth > 128)
            throw new IllegalArgumentException("maxAstDepth must be 1..128");
        this.maxAstDepth = b.maxAstDepth;
        if (b.maxCallDepth < 1 || b.maxCallDepth > 65_536)
            throw new IllegalArgumentException("maxCallDepth must be 1..65536");
        this.maxCallDepth = b.maxCallDepth;
    }

    /** L3: Trusted host default (backward-compatible with existing Engine constructors). */
    public static EngineSecurityPolicy trustedHost() { return TRUSTED_HOST_INSTANCE; }

    /** L0: Pure datum parsing only; VM evaluation is completely disallowed. */
    public static EngineSecurityPolicy dataOnly() { return DATA_ONLY_INSTANCE; }

    /** L1-COMPUTE: Strong whitelist sandbox for remote Scheme program evaluation and config DSLs. */
    public static EngineSecurityPolicy restrictedPure() { return RESTRICTED_PURE_INSTANCE; }

    /** L1-EXPR: Ultra-strict non-closure rule expression profile (disallows CLOSURE/SET/STORE_LOCAL). */
    public static EngineSecurityPolicy restrictedExpr() { return RESTRICTED_EXPR_INSTANCE; }

    /** L2: Capability sandbox allowing pure standard libraries plus explicitly granted capability libs. */
    public static EngineSecurityPolicy capabilitySandbox(Set<List<String>> extraCapabilityLibraries) {
        Set<List<String>> libs = new LinkedHashSet<>(PURE_STANDARD_LIBRARIES);
        if (extraCapabilityLibraries != null) {
            for (List<String> lib : extraCapabilityLibraries) libs.add(List.copyOf(lib));
        }
        return builder(Mode.CAPABILITY_SANDBOX)
                .allowedOpcodes(EnumSet.allOf(Opcode.class))
                .allowedLibraries(libs)
                .allowDynamicEval(false)
                .allowCallCC(true)
                .allowTopLevelMutation(true)
                .allowUserLibraries(false)
                .allowHostIO(false)
                .requirePureDataResult(false)
                .resourceLimits(new ResourceLimits(32L << 20, 1L << 20, 4L << 20, 100_000_000L))
                .maxInstructionBudget(10_000_000L)
                .maxWallTime(Duration.ofSeconds(10))
                .maxAstDepth(96)
                .maxCallDepth(1024)
                .build();
    }

    public static Builder builder(Mode mode) { return new Builder(mode); }

    public Builder toBuilder() { return new Builder(this); }

    public Mode mode() { return mode; }
    public Set<Opcode> allowedOpcodes() { return allowedOpcodes; }
    public Set<List<String>> allowedLibraries() { return allowedLibraries; }
    public Map<List<String>, Set<String>> allowedBindings() { return allowedBindings; }
    public Map<List<String>, Set<String>> forbiddenBindings() { return forbiddenBindings; }
    public boolean allowDynamicEval() { return allowDynamicEval; }
    public boolean allowCallCC() { return allowCallCC; }
    public boolean allowTopLevelMutation() { return allowTopLevelMutation; }
    public boolean allowUserLibraries() { return allowUserLibraries; }
    public boolean allowHostIO() { return allowHostIO; }
    public boolean requirePureDataResult() { return requirePureDataResult; }
    public ResourceLimits resourceLimits() { return resourceLimits; }
    public long maxInstructionBudget() { return maxInstructionBudget; }
    public Duration maxWallTime() { return maxWallTime; }
    public int maxAstDepth() { return maxAstDepth; }
    public int maxCallDepth() { return maxCallDepth; }

    public boolean isUnrestricted() {
        return mode == Mode.TRUSTED_HOST
                && allowedOpcodes == null
                && allowedLibraries == null
                && allowedBindings.isEmpty()
                && forbiddenBindings.isEmpty()
                && allowDynamicEval
                && allowCallCC
                && allowTopLevelMutation
                && allowUserLibraries
                && allowHostIO
                && !requirePureDataResult;
    }

    void checkLibraryAllowed(List<String> name, Source.Span span) {
        if (allowedLibraries != null && !allowedLibraries.contains(name)) {
            throw new Source.Error("security:library-denied",
                    "Import of library (" + String.join(" ", name) + ") is denied by security policy " + mode, span);
        }
    }

    Map<String, Binding> filterExports(List<String> name, Map<String, Binding> original) {
        Set<String> allowed = allowedBindings.get(name);
        Set<String> forbidden = forbiddenBindings.get(name);
        if (allowed == null && forbidden == null) return original;
        Map<String, Binding> filtered = new LinkedHashMap<>();
        for (Map.Entry<String, Binding> entry : original.entrySet()) {
            String sym = entry.getKey();
            if (allowed != null && !allowed.contains(sym)) continue;
            if (forbidden != null && forbidden.contains(sym)) continue;
            filtered.put(sym, entry.getValue());
        }
        return filtered;
    }

    void checkOpcode(Compiler.Op op, Source.Span span) {
        if (op == Compiler.Op.SET && !allowTopLevelMutation) {
            throw new Source.Error("security:opcode-denied",
                    "Top-level mutation opcode SET is denied by security policy " + mode, span);
        }
        if (allowedOpcodes != null && !allowedOpcodes.contains(Opcode.fromInternal(op))) {
            throw new Source.Error("security:opcode-denied",
                    "Bytecode opcode " + op + " is not in the security policy whitelist (" + mode + ")", span);
        }
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof EngineSecurityPolicy)) return false;
        EngineSecurityPolicy that = (EngineSecurityPolicy) other;
        return mode == that.mode
                && Objects.equals(allowedOpcodes, that.allowedOpcodes)
                && Objects.equals(allowedLibraries, that.allowedLibraries)
                && allowedBindings.equals(that.allowedBindings)
                && forbiddenBindings.equals(that.forbiddenBindings)
                && allowDynamicEval == that.allowDynamicEval
                && allowCallCC == that.allowCallCC
                && allowTopLevelMutation == that.allowTopLevelMutation
                && allowUserLibraries == that.allowUserLibraries
                && allowHostIO == that.allowHostIO
                && requirePureDataResult == that.requirePureDataResult
                && maxInstructionBudget == that.maxInstructionBudget
                && maxAstDepth == that.maxAstDepth
                && maxCallDepth == that.maxCallDepth;
    }

    @Override
    public int hashCode() {
        return Objects.hash(mode, allowedOpcodes, allowedLibraries, allowedBindings, forbiddenBindings,
                allowDynamicEval, allowCallCC, allowTopLevelMutation, allowUserLibraries,
                allowHostIO, requirePureDataResult, maxInstructionBudget, maxAstDepth, maxCallDepth);
    }

    public static final class Builder {
        private final Mode mode;
        private Set<Opcode> allowedOpcodes;
        private Set<List<String>> allowedLibraries;
        private final Map<List<String>, Set<String>> allowedBindings = new LinkedHashMap<>();
        private final Map<List<String>, Set<String>> forbiddenBindings = new LinkedHashMap<>();
        private boolean allowDynamicEval = true;
        private boolean allowCallCC = true;
        private boolean allowTopLevelMutation = true;
        private boolean allowUserLibraries = true;
        private boolean allowHostIO = true;
        private boolean requirePureDataResult = false;
        private ResourceLimits resourceLimits = ResourceLimits.DEFAULT;
        private long maxInstructionBudget = 10_000_000L;
        private Duration maxWallTime = Duration.ofSeconds(30);
        private int maxAstDepth = 128;
        private int maxCallDepth = 8192;

        Builder(Mode mode) {
            this.mode = Objects.requireNonNull(mode, "mode");
        }

        Builder(EngineSecurityPolicy source) {
            this.mode = source.mode;
            this.allowedOpcodes = source.allowedOpcodes == null ? null : new LinkedHashSet<>(source.allowedOpcodes);
            this.allowedLibraries = source.allowedLibraries == null ? null : new LinkedHashSet<>(source.allowedLibraries);
            source.allowedBindings.forEach((k, v) -> this.allowedBindings.put(k, new LinkedHashSet<>(v)));
            source.forbiddenBindings.forEach((k, v) -> this.forbiddenBindings.put(k, new LinkedHashSet<>(v)));
            this.allowDynamicEval = source.allowDynamicEval;
            this.allowCallCC = source.allowCallCC;
            this.allowTopLevelMutation = source.allowTopLevelMutation;
            this.allowUserLibraries = source.allowUserLibraries;
            this.allowHostIO = source.allowHostIO;
            this.requirePureDataResult = source.requirePureDataResult;
            this.resourceLimits = source.resourceLimits;
            this.maxInstructionBudget = source.maxInstructionBudget;
            this.maxWallTime = source.maxWallTime;
            this.maxAstDepth = source.maxAstDepth;
            this.maxCallDepth = source.maxCallDepth;
        }

        public Builder allowedOpcodes(Set<Opcode> opcodes) {
            this.allowedOpcodes = opcodes == null ? null : new LinkedHashSet<>(opcodes);
            return this;
        }

        public Builder allowedLibraries(Set<List<String>> libraries) {
            this.allowedLibraries = libraries == null ? null : new LinkedHashSet<>(libraries);
            return this;
        }

        public Builder allowLibrary(List<String> library) {
            if (this.allowedLibraries == null) this.allowedLibraries = new LinkedHashSet<>();
            this.allowedLibraries.add(List.copyOf(library));
            return this;
        }

        public Builder allowedBindings(List<String> library, Set<String> bindings) {
            this.allowedBindings.put(List.copyOf(library), new LinkedHashSet<>(bindings));
            return this;
        }

        public Builder forbiddenBindings(List<String> library, Set<String> bindings) {
            this.forbiddenBindings.put(List.copyOf(library), new LinkedHashSet<>(bindings));
            return this;
        }

        public Builder allowDynamicEval(boolean allow) { this.allowDynamicEval = allow; return this; }
        public Builder allowCallCC(boolean allow) { this.allowCallCC = allow; return this; }
        public Builder allowTopLevelMutation(boolean allow) { this.allowTopLevelMutation = allow; return this; }
        public Builder allowUserLibraries(boolean allow) { this.allowUserLibraries = allow; return this; }
        public Builder allowHostIO(boolean allow) { this.allowHostIO = allow; return this; }
        public Builder requirePureDataResult(boolean require) { this.requirePureDataResult = require; return this; }
        public Builder resourceLimits(ResourceLimits limits) { this.resourceLimits = limits; return this; }
        public Builder maxInstructionBudget(long budget) { this.maxInstructionBudget = budget; return this; }
        public Builder maxWallTime(Duration wallTime) { this.maxWallTime = wallTime; return this; }
        public Builder maxAstDepth(int depth) { this.maxAstDepth = depth; return this; }
        public Builder maxCallDepth(int depth) { this.maxCallDepth = depth; return this; }

        public EngineSecurityPolicy build() { return new EngineSecurityPolicy(this); }
    }
}
