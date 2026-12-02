package dev.netlab.cyberarena;

import dev.netlab.api.ApplicationTransport;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayDeque;
import java.util.Deque;

final class ArenaTelemetry {
    private static final AtomicLong PACKETS = new AtomicLong();
    private static final AtomicLong BYTES = new AtomicLong();
    private static final AtomicLong ENCRYPTED = new AtomicLong();
    private static final Map<String, AtomicLong> DIRECTIONS = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> ENCRYPTED_HOPS = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> CLEARTEXT_HOPS = new ConcurrentHashMap<>();
    private static final AtomicLong DELIVERED = new AtomicLong(), FAILED = new AtomicLong();
    private static final Deque<Map<String,Object>> RECENT_FAILURES = new ArrayDeque<>();
    private static final int MAX_FAILURES = 32;
    private static boolean registered;

    static synchronized void register() {
        if (registered) return;
        registered = true;
        ApplicationTransport.OBSERVERS.add(capture -> {
            var match = ArenaMatchStore.get(capture.level().getServer());
            if (!match.active() || !inside(match, capture.level(), capture.from()) || !inside(match, capture.level(), capture.to())) return;
            PACKETS.incrementAndGet();
            BYTES.addAndGet(capture.bytes().length);
            if (capture.encrypted()) ENCRYPTED.incrementAndGet();
            String pair = capture.from() + ">" + capture.to();
            var count = DIRECTIONS.get(pair);
            if (count != null || DIRECTIONS.size() < 1024)
                DIRECTIONS.computeIfAbsent(pair, key -> new AtomicLong()).incrementAndGet();
            var aggregate = capture.encrypted() ? ENCRYPTED_HOPS : CLEARTEXT_HOPS;
            if (aggregate.containsKey(pair) || aggregate.size() < 1024)
                aggregate.computeIfAbsent(pair, key -> new AtomicLong()).incrementAndGet();
        });
        ApplicationTransport.DELIVERY_OBSERVERS.add(delivery -> {
            var match = ArenaMatchStore.get(delivery.level().getServer());
            if (!match.active() || delivery.from() == 0 || delivery.to() == 0
                    || !inside(match, delivery.level(), delivery.from()) || !inside(match, delivery.level(), delivery.to())) return;
            if (delivery.startedAt() < match.startedAt()) return;
            if (delivery.success()) { DELIVERED.incrementAndGet(); return; }
            FAILED.incrementAndGet();
            var failure = new java.util.LinkedHashMap<String,Object>();
            failure.put("time", delivery.completedAt());
            failure.put("from", Long.toString(delivery.from()));
            failure.put("to", Long.toString(delivery.to())); failure.put("reason", safeReason(delivery.reason()));
            failure.put("encrypted", delivery.encrypted());
            synchronized (RECENT_FAILURES) {
                if (RECENT_FAILURES.size() == MAX_FAILURES) RECENT_FAILURES.removeFirst();
                RECENT_FAILURES.addLast(failure);
            }
        });
    }

    private static String safeReason(String reason) {
        if (reason == null || reason.isBlank()) return "Delivery failed";
        String clean = reason.replaceAll("[\\p{Cntrl}]", " ").trim();
        return clean.length() > 160 ? clean.substring(0, 160) : clean;
    }

    private static boolean inside(ArenaMatchStore match, net.minecraft.server.level.ServerLevel level, long id) {
        var host = dev.netlab.api.PortableHosts.find(level, id);
        var pos = host == null ? dev.netlab.WirelessWorld.devicePosition(level, id)
                : net.minecraft.core.BlockPos.containing(host.location());
        return match.protectedAt(level, pos) || match.centralAt(level, pos);
    }

    static void reset() {
        PACKETS.set(0); BYTES.set(0); ENCRYPTED.set(0); DIRECTIONS.clear();
        ENCRYPTED_HOPS.clear(); CLEARTEXT_HOPS.clear(); DELIVERED.set(0); FAILED.set(0);
        synchronized (RECENT_FAILURES) { RECENT_FAILURES.clear(); }
    }

    static Map<String, Object> snapshot() {
        var result = new java.util.LinkedHashMap<String, Object>();
        result.put("packets", PACKETS.get()); result.put("bytes", BYTES.get());
        result.put("encryptedPackets", ENCRYPTED.get());
        result.put("delivered", DELIVERED.get()); result.put("failed", FAILED.get());
        synchronized (RECENT_FAILURES) { result.put("recentFailures", new java.util.ArrayList<>(RECENT_FAILURES)); }
        var directions = new java.util.TreeMap<String, Long>();
        DIRECTIONS.forEach((key, value) -> directions.put(key, value.get()));
        result.put("directions", directions);
        var encryption = new java.util.TreeMap<String,Map<String,Long>>();
        for (String pair : directions.keySet()) {
            var encrypted = ENCRYPTED_HOPS.get(pair);
            var cleartext = CLEARTEXT_HOPS.get(pair);
            encryption.put(pair, Map.of("encrypted", encrypted == null ? 0L : encrypted.get(),
                    "cleartext", cleartext == null ? 0L : cleartext.get()));
        }
        result.put("hopEncryption", encryption);
        return result;
    }
}
