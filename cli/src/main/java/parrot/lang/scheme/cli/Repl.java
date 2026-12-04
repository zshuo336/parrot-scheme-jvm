package parrot.lang.scheme.cli;

import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import parrot.lang.scheme.Debugger;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostIO;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** Commands and evaluation run on the VM owner; signal handlers can only request cancellation. */
final class Repl implements AutoCloseable {
    private final Engine engine;
    private Engine.Interaction session;
    private final PrintStream output, errors;
    private final boolean prompts;
    private final Deque<String> history=new ArrayDeque<>();
    private final StringBuilder buffered=new StringBuilder();
    private volatile Engine.Interaction cancellable;
    private int ordinal, selectedFrame, failures;
    private Integer exitStatus;
    private long lastTrace=-1;
    private boolean quit;
    private String inputName;

    Repl(InputStream input,PrintStream output,PrintStream errors,Map<String,String> libraries,boolean prompts) {
        this(input,output,errors,libraries,prompts,ResourceLimits.DEFAULT);
    }
    Repl(InputStream input,PrintStream output,PrintStream errors,Map<String,String> libraries,boolean prompts,ResourceLimits limits) {
        this.output=output; this.errors=errors; this.prompts=prompts;
        engine=new Engine(new HostIO(input,Main.checked(output),Main.checked(errors)),libraries,List.of(),limits);
        session=engine.interaction(); cancellable=session;
    }
    void budget(long limit) { session.budget(limit); }
    int run() {
        if(prompts)output.println("parrot-scheme-jvm REPL  (:help)");
        try(Interrupts interrupt=new Interrupts(()-> { Engine.Interaction current=cancellable; if(current!=null)current.cancel(); })) {
            while(!quit) {
                if(prompts) { output.print(buffered.length()>0 ? "...> " : session.debugger().paused() ? "debug> " : "scheme> "); output.flush(); }
                if(output.checkError() || errors.checkError())return 1;
                String line=session.readLine();
                if(line==null) {
                    if(buffered.length()>0)report(new IllegalArgumentException("输入结束，但表达式尚未闭合"));
                    break;
                }
                try {
                    if(line.strip().equals(":abort") || buffered.length()==0 && line.stripLeading().startsWith(":"))command(line.stripLeading().substring(1));
                    else expression(line);
                } catch(Source.Error | IllegalArgumentException | IllegalStateException | java.io.IOException error) { report(error); }
                if(output.checkError() || errors.checkError())return 1;
            }
        }
        return exitStatus!=null ? exitStatus : prompts ? 0 : failures==0 ? 0 : 1;
    }
    private void report(Exception error) { failures++; Main.report(error,errors); }
    private void expression(String line) {
        if(!session.isTerminal())throw new IllegalStateException("当前表达式已暂停；使用 :continue、:step 或 :cancel");
        if(buffered.length()==0)inputName="<repl-"+(++ordinal)+">";
        buffered.append(line).append('\n');
        if(buffered.length()>1_048_576) { buffered.setLength(0); throw new IllegalArgumentException("表达式超过1MiB字符上限"); }
        Engine.InputStatus status;
        try { status=session.inspectInput(inputName,buffered.toString()); }
        catch(Source.Error error) {
            buffered.setLength(0); throw error;
        }
        if(status==Engine.InputStatus.INCOMPLETE)return;
        String source=buffered.toString(); buffered.setLength(0);
        if(status==Engine.InputStatus.EMPTY)return;
        evaluate(inputName,source,false);
    }
    private void evaluate(String name,String source,boolean debug) {
        if(!session.isTerminal())throw new IllegalStateException("先完成或取消当前表达式");
        if(history.size()==256)history.removeFirst(); history.addLast(name+" "+source.strip());
        selectedFrame=0;
        session.start(name,source);
        if(debug)session.debugger().pause();
        pump();
    }
    private void pump() {
        while(!session.isTerminal() && !session.debugger().paused()) {
            Engine.FiberState state=session.pump(4096);
            if(state==Engine.FiberState.WAITING) {
                try { engine.awaitWork(java.time.Duration.ofMillis(100)); }
                catch(InterruptedException interrupted) { session.cancel(); Thread.currentThread().interrupt(); }
            }
        }
        traceOutput();
        if(session.debugger().paused())output.println("暂停: "+session.debugger().reason()+" "+session.event());
        else {
            Engine.Result result=session.result();
            if(result.exitStatus!=null) { exitStatus=result.exitStatus; quit=true; }
            for(Value value:result.values)if(!Engine.isUnspecified(value))output.println(Engine.write(value));
        }
    }
    private void resume(Debugger.Mode mode) {
        if(session.isTerminal())throw new IllegalStateException("没有暂停的表达式");
        selectedFrame=0; session.debugger().resume(mode,session.event()); pump();
    }
    private void traceOutput() {
        for(Debugger.Event event:session.debugger().history())if(event.instructions>lastTrace) {
            output.println("trace "+event); lastTrace=event.instructions;
        }
    }
    private void command(String text) throws java.io.IOException {
        int split=0; while(split<text.length() && !Character.isWhitespace(text.charAt(split)))split++;
        String command=text.substring(0,split), argument=text.substring(split).strip();
        switch(command) {
            case "q": case "quit": quit=true; break;
            case "help": help(); break;
            case "abort": buffered.setLength(0); break;
            case "reset": {
                long budget=session.budget(); session.close(); session=engine.interaction(); cancellable=session;
                session.budget(budget); selectedFrame=0; buffered.setLength(0); lastTrace=-1;
                output.println("会话已重置"); break;
            }
            case "load": {
                require(argument,"文件路径"); Path path=Path.of(argument).toRealPath();
                evaluate(path.toString(),Main.read(path),false); break;
            }
            case "debug": require(argument,"Scheme表达式"); evaluate("<repl-"+(++ordinal)+">",argument,true); break;
            case "c": case "continue": resume(Debugger.Mode.CONTINUE); break;
            case "s": case "step": resume(Debugger.Mode.STEP); break;
            case "n": case "next": resume(Debugger.Mode.NEXT); break;
            case "finish": resume(Debugger.Mode.FINISH); break;
            case "istep": resume(Debugger.Mode.INSTRUCTION); break;
            case "cancel": {
                if(!session.isTerminal()) {
                    session.cancel(); session.debugger().resume(Debugger.Mode.CONTINUE,session.event()); pump();
                }
                buffered.setLength(0); break;
            }
            case "b": case "break": {
                require(argument,"过程名或文件:行号");
                int separator=argument.lastIndexOf(':'); int id;
                if(separator>=0)id=session.debugger().breakAt(argument.substring(0,separator),Integer.parseInt(argument.substring(separator+1)));
                else if(argument.matches("[0-9]+"))id=session.debugger().breakAt(session.event().source.name,Integer.parseInt(argument));
                else id=session.debugger().breakProcedure(argument);
                output.println("断点 "+id); break;
            }
            case "breakpoints": for(Debugger.Breakpoint breakpoint:session.debugger().breakpoints())output.println(breakpoint); break;
            case "delete":
                require(argument,"断点编号或all");
                if(argument.equals("all"))session.debugger().clearBreakpoints();
                else if(!session.debugger().delete(Integer.parseInt(argument)))throw new IllegalArgumentException("断点不存在");
                break;
            case "bt": case "backtrace": backtrace(snapshot()); break;
            case "frame": {
                int candidate=Integer.parseInt(argument);
                if(candidate<0 || candidate>=snapshot().frames.size())throw new IllegalArgumentException("没有对应调用帧，使用 :bt");
                selectedFrame=candidate; output.println("frame="+selectedFrame); break;
            }
            case "locals": {
                Debugger.Frame frame=frame(snapshot());
                for(int depth=0;depth<frame.environments.size();depth++) {
                    output.println("scope="+depth);
                    frame.environments.get(depth).forEach((key,value)->output.println("  "+key+" = "+value));
                }
                break;
            }
            case "p": case "print": {
                require(argument,"变量名"); Debugger.Snapshot snapshot=snapshot(); String found=null;
                if(!snapshot.frames.isEmpty())for(Map<String,String> scope:frame(snapshot).environments)
                    if(scope.containsKey(argument)) { found=scope.get(argument); break; }
                if(found==null)found=snapshot.globals.get(argument);
                if(found==null)throw new IllegalArgumentException("变量不存在: "+argument);
                output.println(argument+" = "+found); break;
            }
            case "inspect": require(argument,"变量名"); output.print(session.inspect(argument,selectedFrame)); break;
            case "args": {
                Debugger.Snapshot snapshot=snapshot(); output.println("scheduled="+snapshot.scheduledProcedure);
                for(int index=0;index<snapshot.arguments.size();index++)output.println(index+" = "+snapshot.arguments.get(index));
                break;
            }
            case "globals": snapshot().globals.forEach((key,value)-> {
                if(key.contains(argument))output.println(key+" = "+value);
            }); break;
            case "macros": for(String name:session.syntaxBindings())if(name.contains(argument))output.println(name); break;
            case "stack": {
                Debugger.Frame frame=frame(snapshot());
                for(int index=0;index<frame.operands.size();index++)output.println(index+" "+frame.operands.get(index));
                break;
            }
            case "state": case "stats": state(); break;
            case "bytecode": for(String row:session.disassemble(argument))output.println(row); break;
            case "source": source(); break;
            case "expansion": Main.expansions(sourceSpan(),output); break;
            case "error": {
                Debugger.Snapshot failure=session.debugger().failureSnapshot();
                if(failure==null)output.println("没有未捕获错误");
                else { output.println(failure.failure); backtrace(failure); }
                break;
            }
            case "trace": {
                switch(argument) {
                    case "on": case "calls": session.debugger().trace(Debugger.Trace.CALLS); break;
                    case "instructions": session.debugger().trace(Debugger.Trace.INSTRUCTIONS); break;
                    case "off": session.debugger().trace(Debugger.Trace.OFF); break;
                    case "clear": session.debugger().clearHistory(); lastTrace=-1; break;
                    case "show": for(Debugger.Event event:session.debugger().history())output.println(event); break;
                    default: throw new IllegalArgumentException(":trace calls|instructions|off|show|clear");
                }
                break;
            }
            case "history": for(String entry:history)output.println(entry); break;
            case "budget":
                if(!argument.isEmpty())session.budget(Long.parseLong(argument));
                output.println("instruction-budget="+session.budget()); break;
            default: throw new IllegalArgumentException("未知命令: :"+command+"，使用 :help");
        }
    }
    private Debugger.Snapshot snapshot() { return session.snapshot(); }
    private Debugger.Frame frame(Debugger.Snapshot snapshot) {
        if(selectedFrame<0 || selectedFrame>=snapshot.frames.size())throw new IllegalArgumentException("没有对应调用帧，使用 :bt");
        return snapshot.frames.get(selectedFrame);
    }
    private void backtrace(Debugger.Snapshot snapshot) {
        for(Debugger.Frame frame:snapshot.frames)output.println("#"+frame.index+" "+frame.procedure+" "+frame.source+" pc="+frame.pc);
        if(snapshot.frames.isEmpty())output.println("调用栈为空");
    }
    private void state() {
        Debugger.Snapshot snapshot=snapshot();
        output.println("engine="+snapshot.engine+" fiber="+snapshot.fiber+" state="+session.state()+" paused="+session.debugger().paused());
        output.println("instructions="+snapshot.instructions+" budget-remaining="+snapshot.budgetRemaining+" max-frames="+snapshot.maxFrames);
        output.println("frames="+snapshot.frames.size()+" handlers="+snapshot.handlers+" dynamic-winds="+snapshot.winds
            +" units="+snapshot.units+" host-operations="+snapshot.operations+" pending="+snapshot.pending+" cleanup-failures="+snapshot.cleanupFailures);
        output.println(snapshot.event);
        output.println("scheduled="+snapshot.scheduledProcedure+" arguments="+snapshot.arguments+" snapshot-truncated="+snapshot.truncated);
    }
    private void source() {
        Source.Span span=sourceSpan();
        Source.Identity source=span.source.orElseThrow(()->new IllegalArgumentException("此位置没有完整源码修订: "+span.name));
        for(int line=Math.max(1,span.line-3);line<=span.line+3;line++) {
            java.util.Optional<String> text=source.line(line);
            if(text.isEmpty())break;
            output.println((line==span.line ? "> " : "  ")+line+" "+text.get());
        }
    }
    private Source.Span sourceSpan() {
        Debugger.Snapshot snapshot=snapshot();
        return selectedFrame==0 || snapshot.frames.isEmpty() ? snapshot.event.source : frame(snapshot).source;
    }
    private static void require(String text,String description) {
        if(text.isEmpty())throw new IllegalArgumentException("缺少"+description);
    }
    private void help() {
        output.println("输入Scheme表达式；支持多行，定义/宏/对象在当前会话保留。");
        output.println(":load 路径  :debug 表达式  :continue/:c  :step/:s  :next/:n  :finish  :istep  :cancel");
        output.println(":break/:b 过程名|文件:行号  :breakpoints  :delete 编号|all");
        output.println(":bt  :frame 编号  :locals  :print/:p 变量  :inspect 变量  :globals [过滤词]  :macros [过滤词]");
        output.println(":state/:stats  :args  :stack  :bytecode [过程]  :source  :expansion  :error");
        output.println(":trace calls|instructions|off|show|clear  :budget [指令数]  :history  :abort  :reset  :quit/:q");
    }
    @Override public void close() { cancellable=null; engine.close(); }
}
