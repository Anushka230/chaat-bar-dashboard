package com.chaatbar.dashboard;

import java.util.List;

/**
 * Extension point for pulling orders from a POS. A vendor integration (Square, Toast, Clover, ...) implements
 * {@link #pull()} by calling the vendor API and mapping its orders to {@link PosOrder}; register it as a Spring bean and
 * {@link PosSyncService} polls it on a schedule. Ingestion is idempotent on externalId, so overlapping pulls are safe.
 */
public interface PosConnector {
    String id();
    /** Orders created or changed since the last call. Must not throw for "nothing new". */
    List<PosOrder> pull() throws Exception;
}
