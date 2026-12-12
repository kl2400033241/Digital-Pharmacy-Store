package com.zingzing.pharmacy.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.dto.MpiDtos.MpiJob;
import com.zingzing.pharmacy.dto.MpiDtos.MpiRunDto;
import com.zingzing.pharmacy.dto.MpiDtos.MpiRuntimeDto;
import com.zingzing.pharmacy.exception.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Launches the mpi-db-server batch runner with {@code mpiexec}, a bounded rank
 * count and a timeout, then returns rank 0's JSON report plus telemetry.
 * Only one run executes at a time so the PostgreSQL connection budget stays safe.
 */
@Service
public class MpiBatchService {

    private static final Logger log = LoggerFactory.getLogger(MpiBatchService.class);
    private static final int HARD_MAX_RANKS = 32;
    private static final int MAX_LOG_LINES = 200;
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");

    private final AppProperties.Mpi config;
    private final DataSourceProperties dataSource;
    private final ObjectMapper objectMapper;
    private final Semaphore running = new Semaphore(1);
    private volatile MpiRunDto lastRun;

    public MpiBatchService(AppProperties properties, DataSourceProperties dataSource, ObjectMapper objectMapper) {
        this.config = properties.mpi();
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
    }

    public int maxRanks() {
        return Math.max(1, Math.min(config == null ? 1 : config.maxRanks(), HARD_MAX_RANKS));
    }

    public int defaultRanks() {
        return Math.max(1, Math.min(config == null ? 1 : config.defaultRanks(), maxRanks()));
    }

    public MpiRuntimeDto runtime() {
        Resolved r = resolve();
        MpiRunDto last = lastRun;
        return new MpiRuntimeDto(config != null && config.enabled(), r.problem == null, r.problem,
                r.launcher == null ? null : r.launcher.toString(), r.python == null ? null : r.python.toString(),
                r.script == null ? null : r.script.toString(), defaultRanks(), maxRanks(),
                running.availablePermits() == 0, last == null ? null : last.startedAt());
    }

    public boolean isAvailable() {
        return resolve().problem == null;
    }

    public MpiRunDto lastRun() {
        return lastRun;
    }

    public MpiRunDto run(MpiJob job, Integer requestedRanks, String triggeredBy) {
        MpiJob effectiveJob = job == null ? MpiJob.ALL : job;
        int ranks = requestedRanks == null ? defaultRanks() : requestedRanks;
        if (ranks < 1 || ranks > maxRanks()) {
            throw ApiException.badRequest("Rank count must be between 1 and " + maxRanks() + ".");
        }
        Resolved r = resolve();
        if (r.problem != null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MPI batch runner unavailable: " + r.problem);
        }
        if (!running.tryAcquire()) {
            throw ApiException.conflict("An MPI batch job is already running. Try again when it finishes.");
        }
        try {
            MpiRunDto result = execute(r, effectiveJob, ranks, triggeredBy);
            lastRun = result;
            return result;
        } finally {
            running.release();
        }
    }

    private MpiRunDto execute(Resolved r, MpiJob job, int ranks, String triggeredBy) {
        List<String> command = List.of(r.launcher.toString(), "-n", String.valueOf(ranks),
                r.python.toString(), "-u", r.script.toString(), "--job", job.cliName());
        String display = "mpiexec -n " + ranks + " python " + r.script.getFileName() + " --job " + job.cliName();

        ProcessBuilder pb = new ProcessBuilder(command).directory(r.script.getParent().toFile());
        Map<String, String> env = pb.environment();
        env.keySet().removeIf(k -> k.startsWith("GEMINI") || k.equals("JWT_SECRET")
                || k.equals("ADMIN_PASSWORD") || k.equals("USER_PASSWORD"));
        env.put("DB_URL", dataSource.getUrl());
        env.put("DB_USERNAME", dataSource.getUsername() == null ? "" : dataSource.getUsername());
        env.put("DB_PASSWORD", dataSource.getPassword() == null ? "" : dataSource.getPassword());
        env.put("MPI_MAX_RANKS", String.valueOf(maxRanks()));
        env.put("PYTHONIOENCODING", "utf-8");
        Path runtimeBin = r.launcher.getParent();
        String pathKey = env.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
        env.put(pathKey, runtimeBin + File.pathSeparator + r.python.getParent() + File.pathSeparator
                + env.getOrDefault(pathKey, ""));

        Instant startedAt = Instant.now();
        long t0 = System.nanoTime();
        Path out = null;
        Path err = null;
        try {
            out = Files.createTempFile("zzp-mpi-", ".out");
            err = Files.createTempFile("zzp-mpi-", ".log");
            pb.redirectOutput(out.toFile()).redirectError(err.toFile());
            log.info("Starting MPI batch job '{}' with {} rank(s) for {}", job.cliName(), ranks, triggeredBy);
            Process process = pb.start();
            boolean finished = process.waitFor(Math.max(10, config.timeoutSeconds()), TimeUnit.SECONDS);
            if (!finished) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new ApiException(HttpStatus.GATEWAY_TIMEOUT,
                        "MPI batch job exceeded " + config.timeoutSeconds() + " s and was stopped.");
            }
            long wallMs = (System.nanoTime() - t0) / 1_000_000;
            List<String> logs = tail(Files.readAllLines(err, StandardCharsets.UTF_8));
            JsonNode report = lastJson(Files.readAllLines(out, StandardCharsets.UTF_8));
            int exit = process.exitValue();
            log.info("MPI batch job '{}' finished: exit={}, {} ms", job.cliName(), exit, wallMs);
            if (report == null) {
                return new MpiRunDto(job, ranks, false, exit, wallMs, null, startedAt, triggeredBy, display,
                        null, null, null, null, "The MPI runner produced no report (exit code " + exit + ").", logs);
            }
            return new MpiRunDto(job, report.path("ranks").asInt(ranks), report.path("ok").asBoolean(false) && exit == 0,
                    exit, wallMs, report.has("elapsedMs") ? report.get("elapsedMs").asDouble() : null, startedAt,
                    triggeredBy, display, report.get("database"), report.get("rankTelemetry"), report.get("results"),
                    report.get("errors"), report.hasNonNull("error") ? report.get("error").asText() : null, logs);
        } catch (IOException e) {
            log.warn("MPI batch job could not start: {}", e.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Could not start the MPI runner: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "The MPI batch job was interrupted.");
        } finally {
            deleteQuietly(out);
            deleteQuietly(err);
        }
    }

    private JsonNode lastJson(List<String> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            String line = lines.get(i).trim();
            if (line.startsWith("{")) {
                try {
                    return objectMapper.readTree(line);
                } catch (IOException ignored) {
                    // keep looking
                }
            }
        }
        return null;
    }

    private static List<String> tail(List<String> lines) {
        List<String> clean = new ArrayList<>();
        for (String l : lines) {
            if (!l.isBlank()) {
                clean.add(l.length() > 400 ? l.substring(0, 400) + "…" : l);
            }
        }
        return clean.size() <= MAX_LOG_LINES ? clean : clean.subList(clean.size() - MAX_LOG_LINES, clean.size());
    }

    private static void deleteQuietly(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
                // temp file; the OS cleans it up eventually
            }
        }
    }

    // ---------- runtime discovery ----------

    private record Resolved(Path launcher, Path python, Path script, String problem) {
    }

    private Resolved resolve() {
        if (config == null || !config.enabled()) {
            return new Resolved(null, null, null, "disabled by configuration (MPI_ENABLED=false)");
        }
        String url = dataSource.getUrl();
        if (url == null || !url.startsWith("jdbc:postgresql:")) {
            return new Resolved(null, null, null, "requires the PostgreSQL datasource");
        }
        Path home = Path.of(config.home() == null || config.home().isBlank() ? "../mpi-db-server" : config.home())
                .toAbsolutePath().normalize();
        Path script = explicit(config.script()) != null ? explicit(config.script()) : home.resolve("pharmacy_mpi.py");
        Path python = explicit(config.python()) != null ? explicit(config.python())
                : firstExisting(home.resolve(".venv/Scripts/python.exe"), home.resolve(".venv/bin/python"));
        Path launcher = explicit(config.executable()) != null ? explicit(config.executable()) : findLauncher(home);

        if (!Files.isRegularFile(script)) {
            return new Resolved(launcher, python, script, "runner script not found at " + script);
        }
        if (python == null || !Files.isRegularFile(python)) {
            return new Resolved(launcher, python, script, "Python environment not found (run mpi-db-server/setup.ps1)");
        }
        if (launcher == null || !Files.isRegularFile(launcher)) {
            return new Resolved(launcher, python, script, "mpiexec not found (set MPI_EXEC or run mpi-db-server/setup.ps1)");
        }
        return new Resolved(launcher, python, script, null);
    }

    private static Path findLauncher(Path home) {
        String exe = WINDOWS ? "mpiexec.exe" : "mpiexec";
        List<Path> candidates = new ArrayList<>(List.of(
                home.resolve(".venv/Library/bin").resolve(exe),   // Intel MPI runtime wheel (Windows)
                home.resolve(".venv/bin").resolve(exe)));
        String msmpi = System.getenv("MSMPI_BIN");
        if (msmpi != null && !msmpi.isBlank()) {
            candidates.add(Path.of(msmpi).resolve(exe));
        }
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(File.pathSeparator)) {
                if (!dir.isBlank()) {
                    candidates.add(Path.of(dir.trim()).resolve(exe));
                }
            }
        }
        return firstExisting(candidates.toArray(Path[]::new));
    }

    private static Path explicit(String value) {
        return value == null || value.isBlank() ? null : Path.of(value.trim()).toAbsolutePath().normalize();
    }

    private static Path firstExisting(Path... paths) {
        for (Path p : paths) {
            try {
                if (Files.isRegularFile(p)) {
                    return p.toAbsolutePath().normalize();
                }
            } catch (SecurityException ignored) {
                // skip unreadable locations
            }
        }
        return null;
    }
}
