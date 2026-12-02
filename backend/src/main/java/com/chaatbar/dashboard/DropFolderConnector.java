package com.chaatbar.dashboard;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Generic file-based POS integration: anything the POS (or a scheduled export job) drops into POS_IMPORT_DIR is ingested.
 *   *.json  order object / array in the PosOrder format  -> live orders
 *   *.xlsx  full POS workbook export                     -> replaces the base data
 *   *.pdf   invoice / receipt                            -> documents
 * Handled files are moved to processed/ (or failed/ with the reason logged in the import history). Disabled when unset.
 */
@Component
public class DropFolderConnector implements PosConnector {
    private static final Logger log = LoggerFactory.getLogger(DropFolderConnector.class);
    private final Path dir; private final DatasetService svc; private final ObjectMapper mapper;

    public DropFolderConnector(@Value("${app.import-dir:}") String dir, DatasetService svc, ObjectMapper mapper) {
        this.dir = dir == null || dir.isBlank() ? null : Path.of(dir); this.svc = svc; this.mapper = mapper;
    }

    @Override public String id() { return "drop-folder"; }

    @Override
    public List<PosOrder> pull() throws IOException {
        List<PosOrder> out = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) return out;
        Files.createDirectories(dir.resolve("processed")); Files.createDirectories(dir.resolve("failed"));
        List<Path> files; try (Stream<Path> s = Files.list(dir)) { files = s.filter(Files::isRegularFile).sorted().toList(); }
        for (Path f : files) {
            String name = f.getFileName().toString(), ext = name.toLowerCase(Locale.ROOT);
            boolean ok = true;
            try {
                if (ext.endsWith(".json")) {
                    var node = mapper.readTree(f.toFile());
                    List<PosOrder> orders = node.isArray() ? List.of(mapper.treeToValue(node, PosOrder[].class)) : List.of(mapper.treeToValue(node, PosOrder.class));
                    svc.ingestOrders(orders, "folder", name);   // ingested here so the file's result is logged against it
                } else if (ext.endsWith(".xlsx")) svc.replaceWorkbook(Files.readAllBytes(f), name);
                else if (ext.endsWith(".pdf")) svc.addDocument(Files.readAllBytes(f), name);
                else continue;
            } catch (Exception e) {
                ok = false; log.warn("Drop-folder file {} failed: {}", name, e.getMessage());
                svc.recordRejected("folder", name, String.valueOf(e.getMessage()));
            }
            Files.move(f, dir.resolve(ok ? "processed" : "failed").resolve(System.currentTimeMillis() + "-" + name), StandardCopyOption.REPLACE_EXISTING);
        }
        return out;   // files are applied directly; nothing further to hand to the sync service
    }
}
