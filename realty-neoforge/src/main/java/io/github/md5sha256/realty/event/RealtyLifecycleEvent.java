package io.github.md5sha256.realty.event;

import net.neoforged.bus.api.Event;

/**
 * Server-thread observation of a completed operation or notification. Match the
 * payload against the records in {@link RealtyEvents}. For a veto use {@link RegionActionEvent}.
 */
public final class RealtyLifecycleEvent extends Event {
    private final Object payload;

    public RealtyLifecycleEvent(Object payload) {
        this.payload = payload;
    }

    public Object payload() {
        return payload;
    }
}
