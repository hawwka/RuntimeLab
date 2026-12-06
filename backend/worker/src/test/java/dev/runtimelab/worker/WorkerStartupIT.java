package dev.runtimelab.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkerStartupIT {
    @Test
    void startsPackagedWorkerWithG1AndKeepsStdoutEmpty(@TempDir Path directory) throws Exception {
        String javaExecutable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", javaExecutable);
        Path jar = Files.copy(Path.of(System.getProperty("worker.jar")), directory.resolve("worker smoke test.jar"));
        Path stdout = directory.resolve("stdout");
        Path stderr = directory.resolve("stderr");

        Process worker = new ProcessBuilder(java.toString(), "-Xms64m", "-Xmx256m", "-XX:+UseG1GC",
                "-Xlog:gc=info:stderr", "-jar", jar.toString())
                .redirectOutput(stdout.toFile())
                .redirectError(stderr.toFile())
                .start();

        try {
            worker.getOutputStream().close();
            assertThat(worker.waitFor(10, TimeUnit.SECONDS)).as("worker exits within 10 seconds").isTrue();
            String logs = Files.readString(stderr);
            assertThat(worker.exitValue()).as("worker exit code (stderr was %s)", logs).isZero();
            assertThat(Files.size(stdout)).as("worker stdout size").isZero();
            assertThat(logs).contains("Using G1", "RuntimeLab worker started.");
        } finally {
            if (worker.isAlive()) {
                worker.destroyForcibly();
                assertThat(worker.waitFor(5, TimeUnit.SECONDS)).as("worker terminates after forced cleanup").isTrue();
            }
        }
    }
}
