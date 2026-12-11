package parrot.lang.scheme;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.ReadOnlyFileSystemException;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class FilePorts {
    static final class Scope implements AutoCloseable {
        private final Map<SeekableByteChannel,FilePort> opened=new LinkedHashMap<>();
        private final Path workingDirectory;

        Scope(Path workingDirectory) {
            this.workingDirectory=workingDirectory;
        }

        private Path resolve(String name) throws NoSuchFileException {
            if(name.isEmpty())throw new NoSuchFileException(name);
            return workingDirectory==null ? Path.of(name) : workingDirectory.resolve(name);
        }
        private void reserve(Source.Span span) {
            if(opened.size()>=256)throw new Source.Error("restriction","Open file port limit exceeded",span);
        }
        public void close() {
            Source.Error failure=null;
            for(FilePort port:List.copyOf(opened.values())) {
                try { port.release(); }
                catch(Source.Error next) { if(failure==null)failure=next; else failure.addSuppressed(next); }
            }
            if(failure!=null)throw failure;
        }
    }
    private static final class FilePort extends Ports.Port {
        private final SeekableByteChannel channel;
        private final Scope scope;
        private final String filename,mode;
        private final Source.Span origin;
        private final ByteBuffer unit=ByteBuffer.allocate(1);
        FilePort(SeekableByteChannel channel,Scope scope,String filename,String mode,boolean input,boolean output,Source.Span origin) {
            super(input,output,false,null); this.channel=channel; this.scope=scope;
            this.filename=filename; this.mode=mode; this.origin=origin;
        }
        int peek(int ahead,Source.Span span) {
            open(span);
            try {
                long previous=channel.position();
                if(previous>Long.MAX_VALUE-ahead)return -1;
                try {
                    channel.position(previous+ahead); unit.clear();
                    return channel.read(unit)<0 ? -1 : unit.get(0)&255;
                } finally { channel.position(previous); }
            } catch(IOException|SecurityException cause) { throw io("&i/o-read",span,cause); }
        }
        int take(Source.Span span) {
            open(span);
            try { unit.clear(); return channel.read(unit)<0 ? -1 : unit.get(0)&255; }
            catch(IOException|SecurityException cause) { throw io("&i/o-read",span,cause); }
        }
        void put(int octet,Source.Span span) {
            open(span);
            try {
                unit.clear(); unit.put((byte)octet).flip();
                while(unit.hasRemaining())channel.write(unit);
            } catch(IOException|SecurityException cause) { throw io("&i/o-write",span,cause); }
        }
        boolean positioned() { return true; }
        long position() {
            try { return channel.position(); }
            catch(IOException|SecurityException cause) { throw io(input ? "&i/o-read" : "&i/o-write",origin,cause); }
        }
        void position(Value value,Source.Span span) {
            BigInteger index=Primitives.integer(value,span);
            if(index.signum()<0)throw new Source.Error("assertion","Port position must be nonnegative",span);
            if(index.bitLength()>63)throw invalidPosition(value,span,null);
            try { channel.position(index.longValue()); }
            catch(IOException|IllegalArgumentException cause) { throw invalidPosition(value,span,cause); }
        }
        String bufferMode() { return mode; }
        Ports.Port transfer(Source.Span span) {
            open(span); closed=true;
            return new FilePort(channel,scope,filename,mode,input,output,origin);
        }
        void close() { if(!closed) { closed=true; release(); } }
        private void release() {
            try { channel.close(); }
            catch(IOException cause) { throw io(output ? "&i/o-write" : "&i/o-read",origin,cause); }
            finally { scope.opened.remove(channel); }
        }
        private Source.Error invalidPosition(Value value,Source.Span span,Throwable cause) {
            Source.Error failure=new Source.Error("i/o","Unsupported file port position",span,
                new Value.Condition(List.of(Conditions.simple("&i/o-invalid-position",List.of(value)),
                    Conditions.simple("&i/o-port",List.of(this)))));
            if(cause!=null)failure.initCause(cause); return failure;
        }
        private Source.Error io(String kind,Source.Span span,Throwable cause) {
            Source.Error failure=TextCodecs.ioError(kind,this,Value.FALSE,"File port operation failed: "+filename,span);
            failure.initCause(cause); return failure;
        }
    }
    private FilePorts() {}
    private static String filename(Value value,Source.Span span) {
        if(!(value instanceof Value.Str))throw new Source.Error("assertion","Expected filename string",span);
        return ((Value.Str)value).text();
    }
    private static boolean requiresDirectory(String name) {
        return name.endsWith("/") || name.endsWith(java.io.File.separator);
    }
    private static boolean missing(Scope scope,String name,Throwable failure) {
        if(failure instanceof NoSuchFileException)return true;
        if(failure.getClass()!=FileSystemException.class && !(failure instanceof NotDirectoryException))return false;
        // Some providers report ENOTDIR as a generic FileSystemException. Keep ".." in the original lookup.
        try {
            for(Path parent=scope.resolve(name).getParent();parent!=null;parent=parent.getParent()) {
                try { return !Files.readAttributes(parent,BasicFileAttributes.class).isDirectory(); }
                catch(AccessDeniedException denied) { return false; }
                catch(FileSystemException unavailable) { continue; }
            }
        } catch(IOException|SecurityException|InvalidPathException unavailable) {
            // Preserve the original operation's error if the diagnostic lookup cannot distinguish its cause.
        }
        return false;
    }
    private static void delete(Scope scope,String name) throws IOException {
        Path path=scope.resolve(name);
        if(!requiresDirectory(name)) {
            Files.delete(path);
            return;
        }
        // Path strips the final separator. Keep deletion directory-only even across renames.
        Path absolute=path.toAbsolutePath();
        Path leaf=absolute.getFileName();
        if(leaf==null)throw new FileSystemException(name,null,"Cannot remove a filesystem root");
        try(DirectoryStream<Path> parent=Files.newDirectoryStream(absolute.getParent())) {
            if(!(parent instanceof SecureDirectoryStream))
                throw new FileSystemException(name,null,"Provider does not support directory-only deletion");
            ((SecureDirectoryStream<Path>)parent).deleteDirectory(leaf);
        }
    }
    private static Source.Error error(String filename,Throwable cause,Source.Span span,boolean missing) {
        String kind=cause instanceof FileAlreadyExistsException ? "&i/o-file-already-exists"
            : missing ? "&i/o-file-does-not-exist"
            : cause instanceof AccessDeniedException||cause instanceof SecurityException ? "&i/o-file-protection" : "&i/o-filename";
        return fileError(filename,cause,span,kind);
    }
    private static Source.Error fileError(String filename,Throwable cause,Source.Span span,String kind) {
        Source.Error failure=new Source.Error("i/o","File operation failed: "+filename,span,
            new Value.Condition(List.of(Conditions.simple(kind,List.of(new Value.Str(filename,false))),
                Conditions.simple("&message",List.of(new Value.Str(cause.toString(),false))))));
        failure.initCause(cause); return failure;
    }
    static void install(Map<String,Value.Procedure> bindings,Scope scope) {
        install(bindings, () -> scope);
    }
    static void install(Map<String,Value.Procedure> bindings,java.util.function.Supplier<Scope> scopeSupplier) {
        bindings.put("file-exists?",new Primitives.Native(1,1,(a,s)-> {
            Scope scope=scopeSupplier.get();
            String name=filename(a.get(0),s);
            try {
                BasicFileAttributes info=Files.readAttributes(scope.resolve(name),BasicFileAttributes.class);
                return Value.bool(!requiresDirectory(name)||info.isDirectory());
            }
            catch(IOException|InvalidPathException|SecurityException cause) {
                if(missing(scope,name,cause))return Value.FALSE;
                throw error(name,cause,s,false);
            }
        }));
        bindings.put("delete-file",new Primitives.Native(1,1,(a,s)-> {
            Scope scope=scopeSupplier.get();
            String name=filename(a.get(0),s);
            try { delete(scope,name); return Value.UNSPECIFIED; }
            catch(ReadOnlyFileSystemException cause) { throw fileError(name,cause,s,"&i/o-file-protection"); }
            catch(IOException|InvalidPathException|SecurityException cause) { throw error(name,cause,s,missing(scope,name,cause)); }
        }));
        for(String direction:List.of("input","output","input/output")) {
            boolean input=!direction.equals("output"), output=!direction.equals("input");
            bindings.put("open-file-"+direction+"-port",new Primitives.Native(1,4,(a,s)->
                open(scopeSupplier.get(),a,input,output,false,s)));
            if(!direction.equals("input/output"))bindings.put("open-"+direction+"-file",new Primitives.Native(1,1,(a,s)->
                open(scopeSupplier.get(),a,input,output,true,s)));
        }
    }
    private static Ports.Port open(Scope scope,List<Value> args,boolean input,boolean output,boolean simple,Source.Span span) {
        String name=filename(args.get(0),span);
        Value options=args.size()>1 ? args.get(1) : Enumerations.fileOptions(List.of());
        boolean noCreate=Enumerations.fileOption(options,"no-create",span), noFail=Enumerations.fileOption(options,"no-fail",span),
            noTruncate=Enumerations.fileOption(options,"no-truncate",span);
        Value mode=args.size()>2 ? args.get(2) : new Value.Sym("block");
        if(!(mode instanceof Value.Sym)||!List.of("none","line","block").contains(((Value.Sym)mode).name))
            throw new Source.Error("assertion","Expected buffer mode",span);
        Value transcoder=simple ? TextCodecs.NATIVE : args.size()>3 ? args.get(3) : Value.FALSE;
        if(transcoder!=Value.FALSE)TextCodecs.transcoder(transcoder,span);
        Set<OpenOption> flags=new HashSet<>();
        if(input)flags.add(StandardOpenOption.READ);
        if(output) {
            flags.add(StandardOpenOption.WRITE);
            if(!noCreate)flags.add(noFail ? StandardOpenOption.CREATE : StandardOpenOption.CREATE_NEW);
            if(!noTruncate)flags.add(StandardOpenOption.TRUNCATE_EXISTING);
        }
        scope.reserve(span);
        try {
            Path path=scope.resolve(name);
            if(requiresDirectory(name)) {
                if(!Files.readAttributes(path,BasicFileAttributes.class).isDirectory())
                    throw new NoSuchFileException(name);
                if(flags.contains(StandardOpenOption.CREATE_NEW))throw new FileAlreadyExistsException(name);
                throw new FileSystemException(name,null,"Cannot open a directory as a file port");
            }
            // The JDK ZIP provider's writable byte channel starts empty even without TRUNCATE_EXISTING.
            boolean preserveZipEntry=output && noTruncate && path.getFileSystem().provider().getScheme().equalsIgnoreCase("jar");
            SeekableByteChannel channel=preserveZipEntry ? FileChannel.open(path,flags) : Files.newByteChannel(path,flags);
            FilePort binary=new FilePort(channel,scope,name,((Value.Sym)mode).name,input,output,span);
            scope.opened.put(channel,binary);
            return Ports.converted(binary,transcoder,span);
        } catch(ReadOnlyFileSystemException cause) { throw fileError(name,cause,span,"&i/o-file-is-read-only"); }
        catch(IOException|InvalidPathException|SecurityException cause) { throw error(name,cause,span,missing(scope,name,cause)); }
    }
}
