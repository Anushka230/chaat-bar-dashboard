package com.chaatbar.dashboard.pos;

/**
 * Extension point for POS systems that must be polled or that deliver by file. A vendor integration (Square, Toast, Clover...)
 * implements {@link #pull()} by calling the vendor's API and passing the orders it maps to {@link PosOrder} JSON to
 * {@link PosService#receive}. It needs the vendor's API documentation and credentials, so none is wired up here.
 * {@link PosSyncScheduler} calls every configured connector on a schedule and the owner can trigger it from the dashboard.
 */
public interface PosConnector {
    String id();
    /** False when the connector's settings are absent; such connectors are never called. */
    boolean configured();
    /** @return the number of items (orders / files) processed in this run */
    int pull();
}
