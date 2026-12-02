package com.chaatbar.dashboard;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

/**
 * Owns all dashboard data: the parsed base workbook, live POS orders, uploaded documents and the import history.
 * Everything except the workbook is persisted to DATA_DIR/store.json (and the active workbook to DATA_DIR/current.xlsx),
 * so uploads survive a restart on hosts with a persistent disk. The served JSON is rebuilt after every change.
 */
@Service
public class DatasetService {
    private static final Logger log = LoggerFactory.getLogger(DatasetService.class);
    private static final int MAX_HISTORY = 200;

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StoreFile(List<PosOrder> pushed, List<Doc> docs, List<ImportEvent> history) {}

    public record OrderResult(int accepted, int rejected, List<String> errors) {}

    private final ObjectMapper mapper;
    private final String dataFile;
    private final Path dataDir;
    private DatasetBuilder.Parsed base;
    private final Map<String, PosOrder> pushed = new LinkedHashMap<>();
    private final List<Doc> docs = new ArrayList<>();
    private final List<ImportEvent> history = new ArrayList<>();
    private volatile byte[] json;
    private volatile String summary = "loading";
    private volatile Instant loadedAt;

    public DatasetService(ObjectMapper mapper, @Value("${app.data-file}") String dataFile, @Value("${app.data-dir}") String dataDir, @Value("${app.timezone}") String tz) {
        this.mapper = mapper; this.dataFile = dataFile; this.dataDir = Path.of(dataDir);
        PosOrder.ZONE = ZoneId.of(tz);
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void loadOnStartup() throws Exception {
        long t0 = System.currentTimeMillis();
        Files.createDirectories(dataDir);
        Path current = dataDir.resolve("current.xlsx");
        if (Files.exists(current)) {
            try (InputStream in = Files.newInputStream(current)) { base = DatasetBuilder.parse(in, readName()); }
        } else {
            var res = new DefaultResourceLoader().getResource(dataFile.startsWith("classpath:") || dataFile.startsWith("file:") ? dataFile : "file:" + dataFile);
            try (InputStream in = res.getInputStream()) { base = DatasetBuilder.parse(in, res.getFilename()); }
        }
        Path store = dataDir.resolve("store.json");
        if (Files.exists(store)) {
            StoreFile sf = mapper.readValue(store.toFile(), StoreFile.class);
            if (sf.pushed() != null) sf.pushed().forEach(o -> pushed.put(o.externalId(), o));
            if (sf.docs() != null) docs.addAll(sf.docs());
            if (sf.history() != null) history.addAll(sf.history());
        }
        rebuild();
        log.info("Dataset ready in {} ms ({})", System.currentTimeMillis() - t0, summary);
    }

    private String readName() { try { return Files.readString(dataDir.resolve("current.name")).trim(); } catch (Exception e) { return "uploaded.xlsx"; } }

    // ---------------------------------------------------------------- mutations
    /** Replace the base workbook. The file is fully parsed first: an invalid workbook leaves the current data untouched. */
    public synchronized String replaceWorkbook(byte[] bytes, String name) throws Exception {
        DatasetBuilder.Parsed p;
        try (InputStream in = new ByteArrayInputStream(bytes)) { p = DatasetBuilder.parse(in, name); }
        catch (IllegalArgumentException e) { throw e; }
        catch (java.io.IOException | RuntimeException e) { throw new IllegalArgumentException("This is not a readable POS workbook (.xlsx): " + e.getMessage()); }
        base = p;
        Files.write(dataDir.resolve("current.xlsx"), bytes); Files.writeString(dataDir.resolve("current.name"), name);
        String msg = p.orderCount() + " orders read";
        event("workbook", name, "ok", msg); rebuild(); persist();
        return msg + " · " + summary;
    }

    public synchronized Doc addDocument(byte[] bytes, String name) throws Exception {
        Doc d = InvoiceParser.parse(UUID.randomUUID().toString().substring(0, 8), name, Instant.now().toString(), bytes);
        docs.add(0, d);
        event("pdf", name, "ok", d.vendor() + " · $" + String.format(Locale.US, "%.2f", d.total()) + " · confidence " + d.confidence());
        rebuild(); persist();
        return d;
    }

    public synchronized boolean deleteDocument(String id) throws Exception {
        boolean removed = docs.removeIf(d -> d.id().equals(id));
        if (removed) { event("pdf", id, "ok", "Document deleted"); rebuild(); persist(); }
        return removed;
    }

    /** Idempotent: an order with a known externalId replaces the earlier copy. */
    public synchronized OrderResult ingestOrders(List<PosOrder> orders, String kind, String origin) throws Exception {
        int ok = 0; List<String> errors = new ArrayList<>();
        for (PosOrder o : orders) {
            String problem = o == null ? "empty order" : o.problem();
            if (problem != null) { errors.add((o == null ? "?" : String.valueOf(o.externalId())) + ": " + problem); continue; }
            pushed.put(o.externalId(), o); ok++;
        }
        if (ok > 0) { event(kind, origin, errors.isEmpty() ? "ok" : "partial", ok + " order(s) received" + (errors.isEmpty() ? "" : ", " + errors.size() + " rejected")); rebuild(); persist(); }
        else if (!errors.isEmpty()) { event(kind, origin, "rejected", errors.get(0)); rebuild(); persist(); }
        return new OrderResult(ok, errors.size(), errors.stream().limit(20).toList());
    }

    public synchronized void recordRejected(String kind, String name, String message) {
        event(kind, name, "rejected", message);
        try { rebuild(); persist(); } catch (Exception e) { log.warn("Could not persist rejection", e); }
    }

    private void event(String kind, String name, String status, String msg) {
        history.add(0, new ImportEvent(Instant.now().toString(), kind, name, status, msg));
        while (history.size() > MAX_HISTORY) history.remove(history.size() - 1);
    }

    private void rebuild() throws Exception {
        var ds = DatasetBuilder.assemble(base, new ArrayList<>(pushed.values()), docs, history);
        json = mapper.writeValueAsBytes(ds); loadedAt = Instant.now();
        @SuppressWarnings("unchecked") var meta = (Map<String, Object>) ds.get("meta");
        summary = meta.get("first") + " → " + meta.get("last") + ", " + ((Map<?, ?>) ds.get("daily")).size() + " days";
    }

    private void persist() throws Exception {
        mapper.writeValue(dataDir.resolve("store.json").toFile(), new StoreFile(new ArrayList<>(pushed.values()), docs, history));
    }

    // ---------------------------------------------------------------- reads
    public byte[] json() { if (json == null) throw new IllegalStateException("Dataset not loaded yet"); return json; }
    public boolean ready() { return json != null; }
    public Instant loadedAt() { return loadedAt; }
    public String summary() { return summary; }
    public synchronized int pushedCount() { return pushed.size(); }
    public synchronized int docCount() { return docs.size(); }
}
