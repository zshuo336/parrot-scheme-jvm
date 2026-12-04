package parrot.lang.scheme;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Owner-thread debugger. Pausing never executes a Scheme callback or replays an instruction. */
public final class Debugger {
    public enum Mode { CONTINUE, INSTRUCTION, STEP, NEXT, FINISH }
    public enum Trace { OFF, CALLS, INSTRUCTIONS }
    public static final class Event {
        public final long instructions;
        public final Source.Span source;
        public final int depth, pc;
        public final String operation, procedure;
        public final boolean tailCall;
        Event(long instructions, Source.Span source, int depth, int pc, String operation, String procedure,boolean tailCall) {
            this.instructions=instructions; this.source=source; this.depth=depth; this.pc=pc;
            this.operation=operation; this.procedure=procedure;
            this.tailCall=tailCall;
        }
        public String location() { return source.toString(); }
        String key() { return source.name+":"+source.startByte+":"+source.endByte+":"+depth; }
        @Override public String toString() {
            return instructions+" depth="+depth+" "+location()+" pc="+pc+" "+operation;
        }
    }
    public static final class Frame {
        public final int index, pc;
        public final String procedure;
        public final Source.Span source;
        public final List<Map<String,String>> environments;
        public final List<String> operands;
        Frame(int index,int pc,String procedure,Source.Span source,List<Map<String,String>> environments,List<String> operands) {
            this.index=index; this.pc=pc; this.procedure=procedure; this.source=source;
            this.environments=List.copyOf(environments); this.operands=List.copyOf(operands);
        }
    }
    public static final class Snapshot {
        public final String engine, fiber, state, pending, failure, scheduledProcedure;
        public final List<String> arguments;
        public final boolean truncated;
        public final long instructions, budgetRemaining, operations;
        public final int maxFrames, handlers, winds, units, cleanupFailures;
        public final Event event;
        public final List<Frame> frames;
        public final Map<String,String> globals;
        Snapshot(String engine,String fiber,String state,String pending,String failure,long instructions,
                long budgetRemaining,long operations,int maxFrames,int handlers,int winds,int units,int cleanupFailures,
                Event event,List<Frame> frames,Map<String,String> globals,String scheduledProcedure,List<String> arguments,boolean truncated) {
            this.engine=engine; this.fiber=fiber; this.state=state; this.pending=pending; this.failure=failure;
            this.instructions=instructions; this.budgetRemaining=budgetRemaining; this.operations=operations;
            this.maxFrames=maxFrames; this.handlers=handlers; this.winds=winds; this.units=units;
            this.cleanupFailures=cleanupFailures; this.event=event; this.frames=List.copyOf(frames);
            this.scheduledProcedure=scheduledProcedure; this.arguments=List.copyOf(arguments); this.truncated=truncated;
            this.globals=java.util.Collections.unmodifiableMap(new LinkedHashMap<>(globals));
        }
    }
    public static final class Breakpoint {
        public final int id;
        public final String source, procedure;
        public final int line;
        Breakpoint(int id,String source,int line,String procedure) {
            this.id=id; this.source=source; this.line=line; this.procedure=procedure;
        }
        boolean matches(Event event) {
            return procedure!=null ? procedure.equals(event.procedure) && event.operation.startsWith("CALL ")
                : event.source.line==line && (source.equals(event.source.name) || source.equals("*"));
        }
        @Override public String toString() { return id+" "+(procedure==null ? source+":"+line : procedure); }
    }
    private final Map<Integer,Breakpoint> breakpoints=new LinkedHashMap<>();
    private final Deque<Event> history=new ArrayDeque<>();
    private Mode mode=Mode.CONTINUE;
    private Trace trace=Trace.OFF;
    private Event origin;
    private long resumedAt=-1, lastStop=-1, lastTrace=-1;
    private int sequence;
    private String breakpointLocation="", reason="";
    private boolean paused;
    private Snapshot failureSnapshot;

    public int breakAt(String source,int line) {
        if(line<1)throw new IllegalArgumentException("Line must be positive");
        int id=++sequence; breakpoints.put(id,new Breakpoint(id,Objects.requireNonNull(source),line,null)); return id;
    }
    public int breakProcedure(String procedure) {
        if(Objects.requireNonNull(procedure).isEmpty())throw new IllegalArgumentException("Procedure name is empty");
        int id=++sequence; breakpoints.put(id,new Breakpoint(id,null,0,procedure)); return id;
    }
    public List<Breakpoint> breakpoints() { return List.copyOf(breakpoints.values()); }
    public boolean delete(int id) { return breakpoints.remove(id)!=null; }
    public void clearBreakpoints() { breakpoints.clear(); breakpointLocation=""; }
    public void trace(Trace value) { trace=Objects.requireNonNull(value); }
    public Trace trace() { return trace; }
    public List<Event> history() { return List.copyOf(history); }
    public void clearHistory() { history.clear(); }
    public boolean paused() { return paused; }
    public String reason() { return reason; }
    public Snapshot failureSnapshot() { return failureSnapshot; }
    public void pause() { paused=true; reason="entry"; }
    public void resume(Mode requested,Event event) {
        mode=Objects.requireNonNull(requested); origin=Objects.requireNonNull(event);
        resumedAt=event.instructions; paused=false; reason="";
    }
    boolean before(Engine.Fiber fiber) {
        if(paused)return true;
        if(mode==Mode.CONTINUE && trace==Trace.OFF && breakpoints.isEmpty())return false;
        Event event=fiber.debugEvent();
        if(trace!=Trace.OFF && lastTrace!=event.instructions
                && (trace==Trace.INSTRUCTIONS || event.operation.startsWith("CALL "))) {
            if(history.size()==1024)history.removeFirst(); history.addLast(event); lastTrace=event.instructions;
        }
        String location=event.source.name+":"+event.source.line+":"+event.depth;
        if(!location.equals(breakpointLocation))breakpointLocation="";
        if(lastStop!=event.instructions)for(Breakpoint breakpoint:breakpoints.values())if((breakpoint.matches(event)
                || breakpoint.procedure!=null && fiber.debugProcedureMatches(breakpoint.procedure))
                && (breakpoint.procedure!=null || !location.equals(breakpointLocation))) {
            breakpointLocation=location; return stop("breakpoint "+breakpoint.id,event);
        }
        if(origin!=null && event.instructions>resumedAt) {
            boolean changed=!event.key().equals(origin.key());
            if(mode==Mode.INSTRUCTION || mode==Mode.STEP && changed
                    || mode==Mode.NEXT && (origin.tailCall ? event.depth<origin.depth : event.depth<=origin.depth) && changed
                    || mode==Mode.FINISH && event.depth<origin.depth)return stop(mode.name().toLowerCase(),event);
        }
        return false;
    }
    private boolean stop(String message,Event event) {
        paused=true; reason=message; lastStop=event.instructions; return true;
    }
    void failed(Engine.Fiber fiber,Throwable error) {
        failureSnapshot=fiber.debugSnapshot(error); paused=false; mode=Mode.CONTINUE;
    }
    void submitted() { failureSnapshot=null; origin=null; lastStop=-1; breakpointLocation=""; }
    static String render(Value value) {
        return DebugPreview.render(value);
    }
}
