package parrot.lang.scheme.cli;

import parrot.lang.scheme.Engine;
import parrot.lang.scheme.HostIO;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Main {
    private Main() {}
    public static void main(String[] args) {
        int status = run(args,System.in,System.out,System.err);
        if (status != 0) System.exit(status);
    }
    static int run(String[] args, PrintStream output, PrintStream errors) {
        return run(args,InputStream.nullInputStream(),output,errors);
    }
    static int run(String[] args,InputStream input,PrintStream output,PrintStream errors) {
        try {
            if (args.length == 1 && args[0].equals("--lsp")) return new LanguageServer(input, checked(output)).run();
            if (args.length == 1 && args[0].equals("--api-json")) { output.println(JsonIO.GSON.toJson(new ApiCatalog().json())); return output.checkError() ? 1 : 0; }
            if (args.length == 1 && args[0].equals("--instructions-json")) {
                com.google.gson.JsonObject contract = new com.google.gson.JsonObject();
                contract.addProperty("version", parrot.lang.scheme.InstructionSet.VERSION);
                contract.addProperty("externalBytecodeLoading", false);
                contract.addProperty("capabilityPolicy", "dynamic-target-at-host-boundary");
                contract.add("instructions", JsonIO.GSON.toJsonTree(parrot.lang.scheme.InstructionSet.entries()));
                output.println(JsonIO.GSON.toJson(contract)); return output.checkError() ? 1 : 0;
            }
            List<Path> libraries = new ArrayList<>(); List<String> commandLine=new ArrayList<>(); Path path = null; boolean options = true;
            boolean repl=false, prompts=true;
            String tool=null;
            long instructionBudget=10_000_000;
            long workBudget=ResourceLimits.DEFAULT_WORK_UNITS;
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                if(path!=null)commandLine.add(arg);
                else if (options && arg.equals("--")) options = false;
                else if (options && arg.equals("--repl")) repl=true;
                else if (options && arg.equals("--no-prompt")) { repl=true; prompts=false; }
                else if (options && arg.equals("--help")) { usage(output); return 0; }
                else if (options && (arg.equals("--format") || arg.equals("--check-format") || arg.equals("--check") || arg.equals("--macroexpand") || arg.equals("--disassemble"))) {
                    if (tool != null) throw new Usage(); tool=arg;
                }
                else if (options && arg.equals("--instruction-budget")) {
                    if (++i == args.length) throw new Usage();
                    try { instructionBudget=Long.parseLong(args[i]); }
                    catch (NumberFormatException error) { throw new Usage(); }
                    if(instructionBudget<=0)throw new Usage();
                }
                else if (options && arg.equals("--work-budget")) {
                    if (++i == args.length) throw new Usage();
                    try { workBudget=Long.parseLong(args[i]); }
                    catch (NumberFormatException error) { throw new Usage(); }
                    if(workBudget<=0)throw new Usage();
                }
                else if (options && arg.equals("--library")) {
                    if (++i == args.length || libraries.size() >= 256) throw new Usage();
                    libraries.add(Path.of(args[i]));
                } else if (!options || !arg.startsWith("--")) { path = Path.of(arg); commandLine.add(arg); }
                else throw new Usage();
            }
            if(repl && path!=null)throw new Usage();
            if(tool!=null && (repl || path==null || commandLine.size()!=1))throw new Usage();
            String source = path==null ? "" : read(path); long total = source.length();
            Map<String,String> sources = new LinkedHashMap<>();
            for (Path library : libraries) {
                Path canonical = library.toRealPath();
                if (sources.containsKey(canonical.toString())) throw new IOException("Duplicate library source: "+canonical);
                String text = read(canonical); total += text.length();
                if (total > 16_777_216) throw new IOException("Total source size limit exceeded");
                sources.put(canonical.toString(),text);
            }
            ResourceLimits defaults=ResourceLimits.DEFAULT;
            ResourceLimits limits=new ResourceLimits(defaults.allocationBytes,defaults.sourceBytes,defaults.snapshotBytes,workBudget);
            if(tool!=null) {
                if(tool.equals("--format") || tool.equals("--check-format")) {
                    String formatted=SchemeFormatter.format(path.toString(),source);
                    if(tool.equals("--check-format"))return formatted.equals(source)?0:1;
                    output.print(formatted);
                } else {
                    parrot.lang.scheme.CompilationInspector.Result inspected=tool.equals("--disassemble")
                        ? parrot.lang.scheme.CompilationInspector.disassemble(path.toString(),source,sources,limits,instructionBudget,new java.util.concurrent.atomic.AtomicBoolean())
                        : parrot.lang.scheme.CompilationInspector.inspect(path.toString(),source,sources,limits,instructionBudget,new java.util.concurrent.atomic.AtomicBoolean());
                    if(tool.equals("--macroexpand"))output.println(JsonIO.GSON.toJson(expansion(inspected)));
                    else if(tool.equals("--disassemble")) {
                        for(String line:inspected.bytecode)output.println(line);
                        if(inspected.truncated)throw new IOException("反汇编输出超过限制，未生成完整结果");
                        if(!inspected.transformerOutput.isEmpty())errors.print(inspected.transformerOutput);
                    }
                    else { output.println("编译检查通过；程序正文未运行，转换器可能已执行"); if(!inspected.transformerOutput.isEmpty())output.print(inspected.transformerOutput); }
                }
                return output.checkError()||errors.checkError()?1:0;
            }
            if(path==null) {
                try(Repl interactive=new Repl(input,output,errors,sources,prompts,limits)) {
                    interactive.budget(instructionBudget); return interactive.run();
                }
            }
            Engine.Result result;
            try(Engine engine=new Engine(new HostIO(input,checked(output),checked(errors)),sources,List.of(),limits)) {
                result=engine.evaluate(path.toString(),source,instructionBudget,new java.util.concurrent.atomic.AtomicBoolean(),commandLine);
            }
            if (result.exitStatus != null) return result.exitStatus;
            for (Value value : result.values)
                if (!Engine.isUnspecified(value)) output.println(Engine.write(value));
            return output.checkError()||errors.checkError() ? 1 : 0;
        } catch (Usage error) {
            usage(errors);
            return 2;
        } catch (Source.Error | IOException | IllegalArgumentException error) {
            report(error,errors);
            return 1;
        }
    }
    private static com.google.gson.JsonObject expansion(parrot.lang.scheme.CompilationInspector.Result result) {
        com.google.gson.JsonObject json=new com.google.gson.JsonObject(); json.addProperty("sourceSha256",result.sourceSha256);
        json.addProperty("truncated",result.truncated); json.addProperty("transformerOutput",result.transformerOutput);
        json.addProperty("representation","expansion-observation-with-hygiene-identities");
        com.google.gson.JsonArray steps=new com.google.gson.JsonArray();
        for(parrot.lang.scheme.CompilationInspector.Step step:result.steps) {
            com.google.gson.JsonObject item=new com.google.gson.JsonObject(); item.addProperty("keyword",step.keyword);
            item.addProperty("input",step.input); item.addProperty("output",step.output);
            item.add("invocation",span(step.invocation)); item.add("definition",span(step.definition));
            item.add("identifiers",JsonIO.GSON.toJsonTree(step.identifiers)); steps.add(item);
        }
        json.add("steps",steps); return json;
    }
    private static com.google.gson.JsonObject span(Source.Span span) {
        com.google.gson.JsonObject result=new com.google.gson.JsonObject(); result.addProperty("name",span.name);
        result.addProperty("startByte",span.startByte); result.addProperty("endByte",span.endByte);
        result.addProperty("line",span.line); result.addProperty("column",span.column);
        span.source.ifPresent(source->result.addProperty("sourceSha256",source.sha256)); return result;
    }
    static void report(Exception error,PrintStream errors) {
        errors.println(error.getMessage());
        if(error instanceof Source.Error) {
            Source.Error failure=(Source.Error)error;
            errors.println("源码 "+revision(failure.span));
            expansions(failure.span,errors);
            Source.CallTrace trace=failure.callTrace();
            for(int index=0;index<trace.frames.size();index++) {
                Source.CallFrame frame=trace.frames.get(index);
                errors.println("调用 #"+index+" "+frame.procedure+" "+revision(frame.span));
            }
            if(trace.truncated)errors.println("调用显示已截断；最多显示64个保留调用帧");
        }
    }
    static void expansions(Source.Span span,PrintStream output) {
        List<Source.Expansion> trace=Source.expansionTrace(span,65);
        for(int index=0;index<Math.min(64,trace.size());index++) {
            Source.Expansion event=trace.get(index);
            output.println("展开 "+event.keyword+" 调用 "+revision(event.invocation)+" 定义 "+revision(event.definition));
        }
        if(trace.size()>64)output.println("展开显示已截断；嵌入接口可继续读取完整来源图");
    }
    private static String revision(Source.Span span) {
        return span+span.source.map(source->"@sha256:"+source.sha256).orElse("");
    }
    private static void usage(PrintStream stream) {
        stream.println("用法: java -jar parrot-scheme-jvm-cli.jar [--repl] [--no-prompt] [--library <库文件.sls>]...");
        stream.println("      java -jar parrot-scheme-jvm-cli.jar [--library <库文件.sls>]... [--] <程序.ss> [程序参数...]");
        stream.println("      --instruction-budget <正整数>  设置程序或 REPL 的指令预算，默认 10000000");
        stream.println("      --work-budget <正整数>  设置编译与原语共享工作额度，默认 1000000000");
        stream.println("      --format <文件> | --check-format <文件>  保留词元/注释的缩进格式化或检查");
        stream.println("      --check <文件> | --macroexpand <文件>  显式编译检查/JSON宏展开观察；转换器可有副作用");
        stream.println("      --disassemble <文件>  编译验证并显示全部闭包/库初始化代码；不运行程序正文");
        stream.println("      --instructions-json  输出内部指令及运行时检查契约；不支持导入字节码");
        stream.println("      --api-json  输出标准库导出和规范声明元数据");
        stream.println("      --lsp  启动stdio LSP；静态Reader诊断/词法跳转/补全，不执行宏");
    }
    static OutputStream checked(PrintStream stream) {
        return new OutputStream() {
            public void write(int unit) throws IOException {
                stream.write(unit);
                if(stream.checkError())throw new IOException("Standard stream write failed");
            }
            public void flush() throws IOException {
                stream.flush();
                if(stream.checkError())throw new IOException("Standard stream flush failed");
            }
        };
    }
    static String read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("Expected regular source file: "+path);
        byte[] bytes;
        try (InputStream input = Files.newInputStream(path)) { bytes = input.readNBytes(1_048_577); }
        if (bytes.length > 1_048_576) throw new IOException("Source exceeds byte limit: "+path);
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }
    private static final class Usage extends RuntimeException { private static final long serialVersionUID = 1L; }
}
