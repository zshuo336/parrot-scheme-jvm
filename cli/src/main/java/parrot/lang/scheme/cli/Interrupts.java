package parrot.lang.scheme.cli;

/** Optional terminal SIGINT support; the VM itself depends only on standard Java APIs. */
final class Interrupts implements AutoCloseable {
    private Object signal, previous;
    private java.lang.reflect.Method install;
    Interrupts(Runnable cancel) {
        try {
            Class<?> signalType=Class.forName("sun.misc.Signal"), handlerType=Class.forName("sun.misc.SignalHandler");
            signal=signalType.getConstructor(String.class).newInstance("INT");
            Object handler=java.lang.reflect.Proxy.newProxyInstance(handlerType.getClassLoader(),new Class<?>[]{handlerType},
                (proxy,method,args)-> {
                    switch(method.getName()) {
                        case "handle": cancel.run(); return null;
                        case "hashCode": return System.identityHashCode(proxy);
                        case "equals": return proxy==args[0];
                        case "toString": return "Scheme SIGINT cancellation handler";
                        default: return null;
                    }
                });
            install=signalType.getMethod("handle",signalType,handlerType); previous=install.invoke(null,signal,handler);
        } catch(ReflectiveOperationException | IllegalArgumentException | SecurityException unavailable) { install=null; }
    }
    @Override public void close() {
        if(install!=null)try { install.invoke(null,signal,previous); }
        catch(ReflectiveOperationException | IllegalArgumentException | SecurityException ignored) { }
    }
}
