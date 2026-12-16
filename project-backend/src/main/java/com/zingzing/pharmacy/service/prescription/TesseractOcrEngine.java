package com.zingzing.pharmacy.service.prescription;

import com.zingzing.pharmacy.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs the local {@code tesseract} binary (OCR_COMMAND) when it is installed. The image is
 * written to a private temp file only for the duration of the call and deleted afterwards.
 * Without the binary the scan still completes: every line is then flagged for manual review.
 */
@Component
public class TesseractOcrEngine implements OcrEngine {

    private static final Logger log = LoggerFactory.getLogger(TesseractOcrEngine.class);

    private final String command;
    private final int timeoutSeconds;
    private volatile Boolean available;

    public TesseractOcrEngine(AppProperties properties) {
        AppProperties.Prescriptions p = properties.prescriptions();
        this.command = p == null || p.ocrCommand() == null || p.ocrCommand().isBlank() ? "tesseract" : p.ocrCommand().trim();
        this.timeoutSeconds = Math.max(5, p == null ? 20 : p.ocrTimeoutSeconds());
    }

    @Override
    public OcrResult extract(byte[] image, String mimeType) {
        if (!isAvailable()) {
            return new OcrResult(false, List.of(), "none", "Local OCR is not installed on the server");
        }
        Path file = null;
        Path text = null;
        try {
            file = Files.createTempFile("zzp-rx-", mimeType.endsWith("png") ? ".png" : mimeType.endsWith("webp") ? ".webp" : ".jpg");
            Files.write(file, image);
            text = Files.createTempFile("zzp-rx-", ".txt");
            Process process = new ProcessBuilder(command, file.toString(), "stdout", "--psm", "6")
                    .redirectOutput(text.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return new OcrResult(true, List.of(), "tesseract", "Local OCR timed out");
            }
            byte[] out = Files.readAllBytes(text);
            List<String> lines = Arrays.stream(new String(out, StandardCharsets.UTF_8).split("\\R"))
                    .map(String::trim).filter(l -> !l.isBlank()).limit(60).toList();
            return new OcrResult(true, lines, "tesseract", process.exitValue() == 0 ? null : "Local OCR could not read the image");
        } catch (IOException e) {
            return new OcrResult(true, List.of(), "tesseract", "Local OCR failed: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new OcrResult(true, List.of(), "tesseract", "Local OCR was interrupted");
        } finally {
            deleteQuietly(file);
            deleteQuietly(text);
        }
    }

    private static void deleteQuietly(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
                // temp file; removed by the OS eventually
            }
        }
    }

    private boolean isAvailable() {
        Boolean a = available;
        if (a == null) {
            try {
                Process p = new ProcessBuilder(command, "--version").redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                a = p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
            } catch (IOException e) {
                a = false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                a = false;
            }
            available = a;
            log.info("Local OCR ({}) {}", command, a ? "is available" : "is not installed; scans fall back to manual review");
        }
        return a;
    }
}
