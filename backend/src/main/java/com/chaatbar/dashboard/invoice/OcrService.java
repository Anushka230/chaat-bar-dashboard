package com.chaatbar.dashboard.invoice;

import com.chaatbar.dashboard.AppProps;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * OCR for scanned (image-only) PDFs. Pages are rendered with PDFBox and read by the Tesseract command-line tool, which must be
 * installed on the host (the Docker image installs it). When Tesseract is absent, OCR reports itself unavailable and the
 * invoice is stored as FAILED with an explanation rather than with made-up values.
 */
@Service
public class OcrService {
    private static final Logger log = LoggerFactory.getLogger(OcrService.class);
    private static final int MAX_PAGES = 10;
    private final AppProps props; private volatile Boolean available;

    public OcrService(AppProps props) { this.props = props; }

    public boolean available() {
        if (!props.ocrEnabled()) return false;
        if (available == null) {
            try { Process p = new ProcessBuilder(props.ocrCommand(), "--version").redirectErrorStream(true).start(); available = p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0; }
            catch (Exception e) { available = false; }
            if (!available) log.warn("Tesseract ('{}') was not found: scanned PDFs cannot be read until it is installed", props.ocrCommand());
        }
        return available;
    }

    /** @return the recognised text, or empty if OCR is unavailable or found nothing */
    public Optional<String> extract(byte[] pdf) {
        if (!available()) return Optional.empty();
        Path dir = null;
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            dir = Files.createTempDirectory("ocr");
            PDFRenderer renderer = new PDFRenderer(doc); StringBuilder text = new StringBuilder();
            for (int i = 0; i < Math.min(doc.getNumberOfPages(), MAX_PAGES); i++) {
                File img = dir.resolve("p" + i + ".png").toFile();
                ImageIO.write(renderer.renderImageWithDPI(i, 220, ImageType.GRAY), "png", img);
                Process p = new ProcessBuilder(props.ocrCommand(), img.getAbsolutePath(), "stdout", "-l", "eng", "--psm", "6").redirectErrorStream(false).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                if (!p.waitFor(90, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new IllegalStateException("OCR timed out"); }
                text.append(out).append('\n');
            }
            return text.toString().isBlank() ? Optional.empty() : Optional.of(text.toString());
        } catch (Exception e) {
            log.warn("OCR failed: {}", e.getMessage());
            return Optional.empty();
        } finally {
            if (dir != null) { try (var s = Files.list(dir)) { s.forEach(f -> f.toFile().delete()); } catch (Exception ignore) { /* best effort */ } dir.toFile().delete(); }
        }
    }
}
