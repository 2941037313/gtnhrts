import com.sun.tools.attach.VirtualMachine;
import java.io.*;
import java.lang.instrument.Instrumentation;
import java.net.*;
import java.nio.file.*;
import java.util.Arrays;

/** Bridge to the local integrated server. Only the fixed snapshot helper is invoked. */
public final class AreaAgent {
    public static void main(String[] args) throws Exception {
        Path run = Path.of(args[1]).toRealPath();
        VirtualMachine vm = VirtualMachine.attach(args[0]);
        try {
            if (!"true".equals(vm.getSystemProperties().getProperty("rtsforeman.selftest")))
                throw new IllegalStateException("当前进程不是自测游戏");
            vm.loadAgent(run.resolve("agent.jar").toString(),run.toString());
        } finally { vm.detach(); }
    }

    public static synchronized void agentmain(String arg, Instrumentation inst) throws IOException {
        Path run = Path.of(arg).toRealPath();
        try {
            ClassLoader game = Arrays.stream(inst.getAllLoadedClasses())
                    .filter(t->t.getName().equals("com.rtsforeman.RtsForeman"))
                    .findFirst().orElseThrow().getClassLoader();
            String command = Files.readString(run.resolve("command")).trim();
            URL jar = run.resolve("snapshot.jar").toUri().toURL();
            try (URLClassLoader loader = new URLClassLoader(new URL[]{jar}, game)) {
                Class<?> tool = loader.loadClass("com.rtsforeman.tools.WorkAreaSnapshot");
                String result = (String)tool.getMethod("run",String.class,String.class)
                        .invoke(null,command,run.getParent().getParent().toString());
                Files.writeString(run.resolve("result.txt"),result);
            }
        } catch (Throwable failure) {
            try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(run.resolve("error.txt")))) {
                failure.printStackTrace(out);
            }
        }
    }
}
