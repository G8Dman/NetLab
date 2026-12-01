package dev.netlab.cyberarena;

import dev.netlab.api.ApplicationTransport;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

final class ArenaTelemetry {
    private static final AtomicLong PACKETS = new AtomicLong();
    private static final AtomicLong BYTES = new AtomicLong();
    private static final AtomicLong ENCRYPTED = new AtomicLong();
    private static final Map<String, AtomicLong> DIRECTIONS = new ConcurrentHashMap<>();
    private static boolean registered;

    static synchronized void register() {
        if (registered) return;
        registered = true;
        ApplicationTransport.OBSERVERS.add(capture -> {
            var match = ArenaMatchStore.get(capture.level().getServer());
            if (!match.active()) return;
            PACKETS.incrementAndGet();
            BYTES.addAndGet(capture.bytes().length);
            if (capture.encrypted()) ENCRYPTED.incrementAndGet();
            DIRECTIONS.computeIfAbsent(capture.from() + ">" + capture.to(), key -> new AtomicLong()).incrementAndGet();
        });
    }

    static void reset() {
        PACKETS.set(0); BYTES.set(0); ENCRYPTED.set(0); DIRECTIONS.clear();
    }

    static Map<String, Object> snapshot() {
        var result = new java.util.LinkedHashMap<String, Object>();
        result.put("packets", PACKETS.get()); result.put("bytes", BYTES.get());
        result.put("encryptedPackets", ENCRYPTED.get());
        var directions = new java.util.TreeMap<String, Long>();
        DIRECTIONS.forEach((key, value) -> directions.put(key, value.get()));
        result.put("directions", directions);
        return result;
    }
}
