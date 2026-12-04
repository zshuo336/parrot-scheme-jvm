package parrot.lang.scheme;

/** Cumulative logical allocation limits, independent of JVM heap layout and garbage collection. */
public final class ResourceLimits {
    public static final long DEFAULT_WORK_UNITS = 1_000_000_000L;
    public static final ResourceLimits DEFAULT = new ResourceLimits(256L << 20, 16L << 20, 32L << 20);
    public final long allocationBytes, sourceBytes, snapshotBytes, workUnits;
    public ResourceLimits(long allocationBytes, long sourceBytes, long snapshotBytes) {
        this(allocationBytes, sourceBytes, snapshotBytes, DEFAULT_WORK_UNITS);
    }
    public ResourceLimits(long allocationBytes, long sourceBytes, long snapshotBytes, long workUnits) {
        if (allocationBytes < 1 || sourceBytes < 0 || snapshotBytes < 0
                || sourceBytes > allocationBytes || snapshotBytes > allocationBytes || workUnits < 1)
            throw new IllegalArgumentException("Invalid allocation, source or continuation limits");
        this.allocationBytes = allocationBytes; this.sourceBytes = sourceBytes; this.snapshotBytes = snapshotBytes;
        this.workUnits = workUnits;
    }
    public static final class Usage {
        public final long allocationBytes, sourceBytes, snapshotBytes, workUnits;
        Usage(long allocationBytes, long sourceBytes, long snapshotBytes, long workUnits) {
            this.allocationBytes = allocationBytes; this.sourceBytes = sourceBytes; this.snapshotBytes = snapshotBytes;
            this.workUnits = workUnits;
        }
    }
}
