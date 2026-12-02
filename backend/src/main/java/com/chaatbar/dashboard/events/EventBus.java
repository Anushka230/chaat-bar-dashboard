package com.chaatbar.dashboard.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Server-Sent Events hub: tells every open dashboard when data changes so it can refresh without a manual reload. */
@Component
public class EventBus {
    private static final long TIMEOUT_MS = 30 * 60_000L;   // clients reconnect automatically
    private final List<SseEmitter> clients = new CopyOnWriteArrayList<>();
    private final ObjectMapper mapper;

    public EventBus(ObjectMapper mapper) { this.mapper = mapper; }

    public SseEmitter subscribe() {
        SseEmitter e = new SseEmitter(TIMEOUT_MS);
        clients.add(e);
        e.onCompletion(() -> clients.remove(e)); e.onTimeout(() -> clients.remove(e)); e.onError(t -> clients.remove(e));
        try { e.send(SseEmitter.event().name("hello").data("{}")); } catch (IOException ex) { clients.remove(e); }
        return e;
    }

    public void publish(String type, Map<String, ?> data) {
        String json; try { json = mapper.writeValueAsString(data); } catch (Exception e) { return; }
        for (SseEmitter c : clients) {
            try { c.send(SseEmitter.event().name(type).data(json)); } catch (Exception ex) { clients.remove(c); }
        }
    }

    /** Keeps proxies from closing idle connections. */
    @Scheduled(fixedRate = 25_000)
    void ping() { for (SseEmitter c : clients) { try { c.send(SseEmitter.event().comment("ping")); } catch (Exception ex) { clients.remove(c); } } }

    public int listeners() { return clients.size(); }
}
