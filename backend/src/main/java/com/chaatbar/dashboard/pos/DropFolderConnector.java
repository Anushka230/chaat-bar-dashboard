package com.chaatbar.dashboard.pos;

import com.chaatbar.dashboard.AppProps;
import com.chaatbar.dashboard.ingest.UploadService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * File-based POS integration for POS software that can only export files. Anything dropped in POS_IMPORT_DIR is ingested:
 *   *.json  one order or an array in the PosOrder format -> live orders (logged in pos_sync_logs)
 *   *.xlsx / *.xls  POS workbook export, *.pdf  invoice -> the normal upload pipeline (shown in upload history)
 * Handled files move to processed/, rejected ones to failed/.
 */
@Component
public class DropFolderConnector implements PosConnector {
    private static final Logger log = LoggerFactory.getLogger(DropFolderConnector.class);
    private final Path dir; private final PosService pos; private final UploadService uploads;

    public DropFolderConnector(AppProps props, PosService pos, UploadService uploads) {
        this.dir = props.importDir().isBlank() ? null : Path.of(props.importDir()); this.pos = pos; this.uploads = uploads;
    }

    @Override public String id() { return "drop-folder"; }
    @Override public boolean configured() { return dir != null; }

    @Override
    public int pull() {
        if (dir == null || !Files.isDirectory(dir)) return 0;
        int n = 0;
        try {
            Files.createDirectories(dir.resolve("processed")); Files.createDirectories(dir.resolve("failed"));
            List<Path> files; try (Stream<Path> s = Files.list(dir)) { files = s.filter(Files::isRegularFile).sorted().toList(); }
            for (Path f : files) {
                String name = f.getFileName().toString(), ext = name.toLowerCase(Locale.ROOT); boolean ok = true;
                try {
                    if (ext.endsWith(".json")) ok = !pos.receive(Files.readString(f, StandardCharsets.UTF_8), PosService.Kind.FILE).status().equals("FAILED");
                    else if (ext.endsWith(".xlsx") || ext.endsWith(".xls") || ext.endsWith(".pdf")) uploads.submit(name, Files.readAllBytes(f), "drop-folder");
                    else continue;
                } catch (Exception e) { ok = false; log.warn("Drop-folder file {} rejected: {}", name, e.getMessage()); }
                Files.move(f, dir.resolve(ok ? "processed" : "failed").resolve(System.currentTimeMillis() + "-" + name), StandardCopyOption.REPLACE_EXISTING);
                n++;
            }
        } catch (IOException e) { log.warn("Drop-folder scan failed: {}", e.getMessage()); }
        return n;
    }
}
