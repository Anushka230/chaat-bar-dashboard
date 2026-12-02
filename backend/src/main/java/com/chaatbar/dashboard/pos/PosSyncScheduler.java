package com.chaatbar.dashboard.pos;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/** Calls every configured {@link PosConnector} on a schedule. Does nothing when none is configured (pure webhook mode). */
@Component
class PosSyncScheduler {
    private static final Logger log = LoggerFactory.getLogger(PosSyncScheduler.class);
    private final List<PosConnector> connectors;
    PosSyncScheduler(List<PosConnector> connectors) { this.connectors = connectors; }

    @Scheduled(initialDelayString = "${app.sync-interval-ms}", fixedDelayString = "${app.sync-interval-ms}")
    void run() {
        for (PosConnector c : connectors) {
            if (!c.configured()) continue;
            try { c.pull(); } catch (Exception e) { log.warn("POS connector {} failed: {}", c.id(), e.getMessage()); }
        }
    }
}
