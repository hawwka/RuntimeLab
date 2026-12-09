package dev.runtimelab.api.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class WorkerLauncher {
    private final Path javaExecutable;
    private final String workerJar;

    WorkerLauncher(@Value("${runtimelab.worker.jar:backend/worker/target/runtimelab-worker.jar}") String workerJar) {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        this.javaExecutable = Path.of(System.getProperty("java.home"), "bin", executable);
        this.workerJar = workerJar;
    }

    Process start(UUID epoch) throws IOException {
        Path java = javaExecutable.toRealPath();
        Path jar = Path.of(workerJar).toRealPath();
        if (!Files.isRegularFile(java) || !Files.isExecutable(java) || !Files.isRegularFile(jar)) {
            throw new IOException("Worker Java executable or JAR is invalid");
        }
        var builder = new ProcessBuilder(java.toString(), "-Xms64m", "-Xmx256m", "-XX:+UseG1GC",
                "-jar", jar.toString(), epoch.toString());
        builder.environment().keySet().removeIf(name -> name.equalsIgnoreCase("JAVA_TOOL_OPTIONS")
                || name.equalsIgnoreCase("JDK_JAVA_OPTIONS") || name.equalsIgnoreCase("_JAVA_OPTIONS"));
        return builder.start();
    }
}
