package dev.netlab.cyberarena;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class ArenaWebAccess {
    enum Role {
        ADMINISTRATOR, JUDGE, PARTICIPANT, SPECTATOR;

        String id() { return name().toLowerCase(java.util.Locale.ROOT); }
        boolean live() { return this == ADMINISTRATOR || this == JUDGE; }
    }

    record Session(Role role, String team, boolean authenticated, UUID player) {}
    private record Grant(String matchScope, Role role, UUID player, long expiresAt) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long LIFETIME = Duration.ofHours(12).toMillis();
    private static final int CAPACITY = 128;
    private static final Map<String, Grant> GRANTS = new ConcurrentHashMap<>();
    private static final Session PUBLIC = new Session(Role.SPECTATOR, "", false, null);

    private ArenaWebAccess() {}

    static synchronized String issue(ArenaMatchStore match, Role role, UUID participant) {
        if (role == Role.PARTICIPANT && (participant == null || match.teamName(participant) == null))
            throw new IllegalArgumentException("Игрок должен быть записан в команду текущего матча");
        long now = System.currentTimeMillis();
        String scope = match.webToken();
        GRANTS.values().removeIf(grant -> grant.expiresAt <= now || !grant.matchScope.equals(scope));
        if (GRANTS.size() >= CAPACITY) throw new IllegalArgumentException("Достигнут лимит ссылок. Используй /netlab ctf web revoke");
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        GRANTS.put(digest(token), new Grant(scope, role, participant, now + LIFETIME));
        return token;
    }

    static Session resolve(String bearer, String legacy, String scope, Map<UUID, String> roster) {
        if (!bearer.isEmpty()) {
            var grant = bearer.length() == 43 ? GRANTS.get(digest(bearer)) : null;
            if (grant != null && grant.matchScope.equals(scope) && grant.expiresAt > System.currentTimeMillis()) {
                String team = grant.role == Role.PARTICIPANT ? roster.get(grant.player) : "";
                return team == null ? PUBLIC : new Session(grant.role, team, true, grant.player);
            }
            if (isLegacyJudge(bearer, scope)) return new Session(Role.JUDGE, "", true, null);
            return PUBLIC;
        }
        return isLegacyJudge(legacy, scope) ? new Session(Role.JUDGE, "", true, null) : PUBLIC;
    }

    private static boolean isLegacyJudge(String token, String scope) {
        return token.length() == 36 && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), scope.getBytes(StandardCharsets.UTF_8));
    }

    static synchronized void carryAdministrator(String token, String previous, String current) {
        GRANTS.computeIfPresent(digest(token), (key, grant) ->
                grant.role == Role.ADMINISTRATOR && grant.matchScope.equals(previous)
                        ? new Grant(current, grant.role, null, grant.expiresAt) : grant);
    }

    static synchronized void clear() { GRANTS.clear(); }

    static String digest(String token) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
