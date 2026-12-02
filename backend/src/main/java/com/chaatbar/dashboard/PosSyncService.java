package com.chaatbar.dashboard;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

/** Polls every registered {@link PosConnector} and feeds their orders into the dataset. */
@Service
@EnableScheduling
public class PosSyncService {
    private static final Logger log = LoggerFactory.getLogger(PosSyncService.class);
    private final List<PosConnector> connectors; private final DatasetService svc;

    public PosSyncService(List<PosConnector> connectors, DatasetService svc) { this.connectors = connectors; this.svc = svc; }

    @Scheduled(initialDelayString = "${app.sync-initial-delay-ms:60000}", fixedDelayString = "${app.sync-interval-ms:60000}")
    public void syncAll() {
        if (!svc.ready()) return;
        for (PosConnector c : connectors) {
            try {
                List<PosOrder> orders = c.pull();
                if (!orders.isEmpty()) svc.ingestOrders(orders, "pos-sync", c.id());
            } catch (Exception e) {
                log.warn("POS connector {} failed: {}", c.id(), e.getMessage());
                svc.recordRejected("pos-sync", c.id(), String.valueOf(e.getMessage()));
            }
        }
    }
}
