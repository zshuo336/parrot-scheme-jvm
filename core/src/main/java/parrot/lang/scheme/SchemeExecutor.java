package parrot.lang.scheme;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Bounded admission and cooperative round-robin execution on one dedicated VM owner. */
public final class SchemeExecutor implements AutoCloseable {
    /** Trusted, bounded owner-side enrollment after compilation and before runtime code; caller owns partial setup on failure. */
    @FunctionalInterface public interface FiberSetup {
        AutoCloseable open(Engine.Fiber fiber) throws Exception;
    }
    private final Object monitor=new Object();
    private final Deque<Execution> queued=new ArrayDeque<>();
    private final Set<Execution> outstanding=new LinkedHashSet<>();
    private final Consumer<String> output;
    private final HostIO io;
    private final Map<String,String> libraries;
    private final List<NativeLibrary> nativeLibraries;
    private final ResourceLimits resourceLimits;
    private final int capacity,parallelism;
    private final long slice;
    private final Thread owner;
    private long notification;
    private boolean closing,terminated;
    private Throwable terminationFailure;

    public SchemeExecutor(Consumer<String> output,Map<String,String> libraries,List<NativeLibrary> nativeLibraries) {
        this(output,libraries,nativeLibraries,16,4,4096);
    }
    public SchemeExecutor(Consumer<String> output,Map<String,String> libraries,List<NativeLibrary> nativeLibraries,ResourceLimits limits) {
        this(Objects.requireNonNull(output),null,libraries,nativeLibraries,16,4,4096,limits);
    }

    public SchemeExecutor(Consumer<String> output,Map<String,String> libraries,List<NativeLibrary> nativeLibraries,
                          int capacity,int parallelism,long slice) {
        this(Objects.requireNonNull(output),null,libraries,nativeLibraries,capacity,parallelism,slice,ResourceLimits.DEFAULT);
    }

    public SchemeExecutor(HostIO io,Map<String,String> libraries,List<NativeLibrary> nativeLibraries) {
        this(io,libraries,nativeLibraries,16,4,4096);
    }
    public SchemeExecutor(HostIO io,Map<String,String> libraries,List<NativeLibrary> nativeLibraries,ResourceLimits limits) {
        this(null,Objects.requireNonNull(io),libraries,nativeLibraries,16,4,4096,limits);
    }

    public SchemeExecutor(HostIO io,Map<String,String> libraries,List<NativeLibrary> nativeLibraries,
                          int capacity,int parallelism,long slice) {
        this(null,Objects.requireNonNull(io),libraries,nativeLibraries,capacity,parallelism,slice,ResourceLimits.DEFAULT);
    }
    public SchemeExecutor(Consumer<String> output,Map<String,String> libraries,List<NativeLibrary> nativeLibraries,
                          int capacity,int parallelism,long slice,ResourceLimits limits) {
        this(Objects.requireNonNull(output),null,libraries,nativeLibraries,capacity,parallelism,slice,limits);
    }
    public SchemeExecutor(HostIO io,Map<String,String> libraries,List<NativeLibrary> nativeLibraries,
                          int capacity,int parallelism,long slice,ResourceLimits limits) {
        this(null,Objects.requireNonNull(io),libraries,nativeLibraries,capacity,parallelism,slice,limits);
    }

    private SchemeExecutor(Consumer<String> output,HostIO io,Map<String,String> libraries,List<NativeLibrary> nativeLibraries,
                           int capacity,int parallelism,long slice,ResourceLimits limits) {
        this.resourceLimits=Objects.requireNonNull(limits);
        if(capacity<1||capacity>256||parallelism<1||parallelism>4||parallelism>capacity||slice<1||slice>1_000_000)
            throw new IllegalArgumentException("Invalid executor capacity, parallelism or slice");
        this.output=output; this.io=io; this.libraries=Map.copyOf(libraries);
        this.nativeLibraries=NativeLibrary.checked(nativeLibraries);
        this.capacity=capacity; this.parallelism=parallelism; this.slice=slice;
        owner=new Thread(this::dispatch,"parrot-scheme-owner");
        owner.setDaemon(true); owner.start();
    }

    public Execution submit(String name,String source) {
        return submit(name,source,10_000_000,List.of(name));
    }

    public Execution submit(String name,String source,long budget,List<String> commandLine) {
        return enqueue(name,source,budget,commandLine,null);
    }

    public Execution submit(String name,String source,FiberSetup setup) {
        return submit(name,source,10_000_000,List.of(name),setup);
    }

    public Execution submit(String name,String source,long budget,List<String> commandLine,FiberSetup setup) {
        return enqueue(name,source,budget,commandLine,Objects.requireNonNull(setup));
    }

    private Execution enqueue(String name,String source,long budget,List<String> commandLine,FiberSetup setup) {
        Objects.requireNonNull(name); Objects.requireNonNull(source);
        if(budget<1)throw new IllegalArgumentException("Instruction budget must be positive");
        List<String> arguments=List.copyOf(commandLine);
        if(arguments.isEmpty()||arguments.size()>4096)throw new IllegalArgumentException("Invalid command line");
        synchronized(monitor) {
            if(closing||terminated)throw new RejectedExecutionException("Scheme executor is closed");
            if(outstanding.size()>=capacity)throw new RejectedExecutionException("Scheme executor capacity exceeded");
            Execution execution=new Execution(name,source,budget,arguments,setup);
            outstanding.add(execution); queued.addLast(execution); signal(); return execution;
        }
    }

    /** Cancellation is a request. Completion becomes observable only after owner-side cleanup. */
    public final class Execution {
        private String name,source;
        private final long budget;
        private List<String> commandLine;
        private final AtomicBoolean cancelled=new AtomicBoolean();
        private final CompletableFuture<Engine.Result> completion=new CompletableFuture<>();
        private Engine.Fiber fiber;
        private FiberSetup setup;
        private AutoCloseable scope;
        private Pause pause;
        private Execution(String name,String source,long budget,List<String> commandLine,FiberSetup setup) {
            this.name=name; this.source=source; this.budget=budget; this.commandLine=commandLine;
            this.setup=setup;
        }
        public boolean cancel() {
            synchronized(monitor) {
                if(completion.isDone()||!cancelled.compareAndSet(false,true))return false;
                signal(); return true;
            }
        }
        public boolean isFinished() { return completion.isDone(); }
        public boolean isCancellationRequested() { return cancelled.get(); }
        /** Repeated requests share a receipt until resume. The current slice or host call may still be running. */
        public Pause requestPause() {
            synchronized(monitor) {
                if(closing || cancelled.get() || completion.isDone())
                    throw new IllegalStateException("Execution is closing, cancelled or finished");
                if(pause==null) {
                    pause=new Pause();
                    pause.acknowledged=queued.contains(this);
                    signal();
                }
                return pause;
            }
        }
        public final class Pause {
            private boolean acknowledged;
            private Pause() {}
            private boolean active() {
                return pause==this && !closing && !cancelled.get();
            }
            /** A timeout leaves the request active. Cancellation, completion or resume wakes every waiter. */
            public boolean awaitPaused(Duration timeout) throws InterruptedException {
                if(Thread.currentThread()==owner)throw new IllegalStateException("VM owner cannot wait for a pause");
                long deadline=System.nanoTime()+nanos(timeout);
                synchronized(monitor) {
                    while(active() && !acknowledged) {
                        long remaining=deadline-System.nanoTime();
                        if(remaining<=0)return false;
                        TimeUnit.NANOSECONDS.timedWait(monitor,remaining);
                    }
                    return active() && acknowledged;
                }
            }
            /** Withdraw this request, including one that has not yet reached a safe point. */
            public boolean resume() {
                synchronized(monitor) {
                    if(!active())return false;
                    pause=null;
                    signal();
                    return true;
                }
            }
        }
        public Engine.Result await(Duration timeout) throws InterruptedException,ExecutionException,TimeoutException {
            if(Thread.currentThread()==owner)throw new IllegalStateException("VM owner cannot wait for an execution");
            return completion.get(nanos(timeout),TimeUnit.NANOSECONDS);
        }
    }

    private static long nanos(Duration timeout) {
        long value=Objects.requireNonNull(timeout).toNanos();
        if(value<0||value>Long.MAX_VALUE/4)throw new IllegalArgumentException("Timeout is outside the monotonic range");
        return value;
    }

    private void signal() {
        synchronized(monitor) { notification++; monitor.notifyAll(); }
    }

    private Execution pollRunnable() {
        for(var it=queued.iterator();it.hasNext();) {
            Execution execution=it.next();
            if(execution.pause==null || execution.cancelled.get()) {
                it.remove();
                return execution;
            }
        }
        return null;
    }

    private Throwable complete(Execution execution,Engine.Result result,Throwable failure) {
        AutoCloseable scope=execution.scope;
        execution.scope=null; execution.setup=null;
        if(scope!=null)try { scope.close(); }
        catch(Exception|Error cleanup) { failure=Engine.mergeFailure(failure,cleanup); }
        synchronized(monitor) {
            if(failure instanceof Error)closing=true;
            execution.fiber=null; execution.name=null; execution.source=null; execution.commandLine=null;
            outstanding.remove(execution);
            execution.pause=null;
            if(failure==null)execution.completion.complete(result);
            else execution.completion.completeExceptionally(failure);
            signal();
        }
        return failure;
    }

    private void dispatch() {
        List<Execution> active=new ArrayList<>();
        Engine engine=null;
        Throwable failure=null;
        try {
            engine=io==null ? new Engine(output,libraries,nativeLibraries,resourceLimits) : new Engine(io,libraries,nativeLibraries,resourceLimits);
            engine.setWorkSignal(this::signal);
            while(true) {
                long observed;
                synchronized(monitor) {
                    if(closing)break;
                    observed=notification;
                    for(Execution execution:List.copyOf(queued))if(execution.cancelled.get()) {
                        queued.remove(execution);
                        complete(execution,null,new CancellationException("Scheme execution cancelled before compilation"));
                    }
                }
                while(active.size()<parallelism) {
                    Execution execution;
                    synchronized(monitor) {
                        if(closing)break;
                        execution=pollRunnable();
                    }
                    if(execution==null)break;
                    if(execution.cancelled.get()) {
                        complete(execution,null,new CancellationException("Scheme execution cancelled before compilation"));
                        continue;
                    }
                    try {
                        execution.fiber=engine.start(execution.name,execution.source,execution.budget,execution.cancelled,execution.commandLine);
                        if(execution.setup!=null)execution.scope=Objects.requireNonNull(execution.setup.open(execution.fiber),"Fiber setup returned no scope");
                        execution.setup=null;
                        execution.source=null; execution.commandLine=null;
                        active.add(execution);
                    } catch(Exception error) {
                        Throwable problem=error;
                        if(execution.fiber!=null)try { execution.fiber.close(); }
                        catch(RuntimeException|Error cleanup) { problem=Engine.mergeFailure(problem,cleanup); }
                        problem=complete(execution,null,problem);
                        if(problem instanceof Error)throw (Error)problem;
                    }
                }
                boolean ready=false;
                long wait=Long.MAX_VALUE/4;
                for(Execution execution:List.copyOf(active)) {
                    Engine.Fiber fiber=execution.fiber;
                    long quantum=slice;
                    synchronized(monitor) {
                        if(closing)break;
                        if(execution.pause!=null && !execution.cancelled.get()) {
                            if(!fiber.hasPendingOperation()) {
                                if(!execution.pause.acknowledged) {
                                    execution.pause.acknowledged=true;
                                    monitor.notifyAll();
                                }
                                continue;
                            }
                            // Deliver or expire the outstanding operation and retire it on the owner.
                            quantum=1;
                        }
                    }
                    fiber.runSlice(quantum);
                    if(fiber.isTerminal()) {
                        Engine.Result result=null; Throwable error=null;
                        try { result=fiber.result(); } catch(RuntimeException problem) { error=problem; }
                        active.remove(execution);
                        Throwable problem=complete(execution,result,error);
                        if(problem instanceof Error)throw (Error)problem;
                    } else if(fiber.state()==Engine.FiberState.READY)ready=true;
                    else wait=Math.min(wait,fiber.pendingNanos());
                }
                synchronized(monitor) {
                    if(closing)break;
                    if(ready||notification!=observed)continue;
                    if(active.isEmpty())monitor.wait();
                    else if(wait>0)TimeUnit.NANOSECONDS.timedWait(monitor,wait);
                }
            }
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt(); failure=interrupted;
        } catch(RuntimeException|Error error) { failure=error; }
        finally {
            List<Execution> retiring;
            synchronized(monitor) {
                closing=true;
                for(Execution execution:outstanding)execution.cancelled.set(true);
                retiring=List.copyOf(outstanding);
            }
            if(engine!=null)try { engine.close(); }
            catch(RuntimeException|Error cleanup) {
                failure=Engine.mergeFailure(failure,cleanup);
            }
            for(Execution execution:retiring) {
                Throwable error=failure;
                if(execution.fiber!=null)try { execution.fiber.result(); }
                catch(RuntimeException|Error problem) { error=Engine.mergeFailure(error,problem); }
                if(error==null)error=new CancellationException("Scheme executor closed");
                Throwable result=complete(execution,null,error);
                if(result instanceof Error)failure=Engine.mergeFailure(failure,result);
            }
            synchronized(monitor) {
                queued.clear(); active.clear(); terminationFailure=failure; terminated=true; monitor.notifyAll();
            }
        }
    }

    /** Nonblocking shutdown request; awaitTermination confirms owner-side resource retirement. */
    @Override public void close() {
        synchronized(monitor) {
            closing=true;
            for(Execution execution:outstanding)execution.cancelled.set(true);
            signal();
        }
    }

    public boolean awaitTermination(Duration timeout) throws InterruptedException {
        if(Thread.currentThread()==owner)throw new IllegalStateException("VM owner cannot wait for itself");
        long duration=nanos(timeout),deadline=System.nanoTime()+duration;
        synchronized(monitor) {
            while(!terminated) {
                long remaining=deadline-System.nanoTime();
                if(remaining<=0)return false;
                TimeUnit.NANOSECONDS.timedWait(monitor,remaining);
            }
            return true;
        }
    }

    public Throwable terminationFailure() { synchronized(monitor) { return terminationFailure; } }
}
