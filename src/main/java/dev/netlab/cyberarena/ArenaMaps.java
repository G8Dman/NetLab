package dev.netlab.cyberarena;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Overworld-persistent catalogue of administrator-authored CTF map bounds. */
public final class ArenaMaps extends SavedData {
    public record ArenaMap(String key, ResourceLocation dimension, BlockPos cornerA, BlockPos cornerB,
                           ArenaRegion region) {
        public ArenaMap {
            key = validateKey(key);
            if (dimension == null || cornerA == null || cornerB == null || region == null)
                throw new IllegalArgumentException("Map fields are required");
            BlockPos low = new BlockPos(Math.min(cornerA.getX(), cornerB.getX()),
                    Math.min(cornerA.getY(), cornerB.getY()), Math.min(cornerA.getZ(), cornerB.getZ()));
            BlockPos high = new BlockPos(Math.max(cornerA.getX(), cornerB.getX()),
                    Math.max(cornerA.getY(), cornerB.getY()), Math.max(cornerA.getZ(), cornerB.getZ()));
            cornerA = low;
            cornerB = high;
            if (region.minX() != low.getX() || region.minZ() != low.getZ()
                    || region.maxX() != high.getX() || region.maxZ() != high.getZ())
                throw new IllegalArgumentException("Region does not match map corners");
        }

        public static ArenaMap of(String key, ResourceLocation dimension, BlockPos a, BlockPos b,
                                  ArenaRegion.Axis axis) {
            BlockPos low = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
            BlockPos high = new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
            return new ArenaMap(key, dimension, low, high,
                    ArenaRegion.ofCorners(low.getX(), low.getZ(), high.getX(), high.getZ(), axis));
        }

        public long height() { return (long) cornerB.getY() - cornerA.getY() + 1L; }
        public long volume() { return Math.multiplyExact(region.area(), height()); }
    }

    private final Map<String, ArenaMap> maps = new LinkedHashMap<>();

    private ArenaMaps() {}

    public static ArenaMaps get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new Factory<>(ArenaMaps::new, ArenaMaps::load), "netlab_cyber_arena_maps");
    }

    public Optional<ArenaMap> get(String key) { return Optional.ofNullable(maps.get(validateKey(key))); }
    public List<ArenaMap> all() { return maps.values().stream().sorted(Comparator.comparing(ArenaMap::key)).toList(); }

    public void put(ArenaMap map) {
        if (map.volume() > MAX_MAP_VOLUME) throw new IllegalArgumentException("Map volume exceeds the safe limit");
        maps.put(map.key(), map);
        setDirty();
    }

    public boolean remove(String key) {
        boolean removed = maps.remove(validateKey(key)) != null;
        if (removed) setDirty();
        return removed;
    }

    private static final long MAX_MAP_VOLUME = 64_000_000L;

    private static ArenaMaps load(CompoundTag tag, HolderLookup.Provider registries) {
        ArenaMaps result = new ArenaMaps();
        ListTag entries = tag.getList("maps", Tag.TAG_COMPOUND);
        for (int i = 0; i < entries.size(); i++) {
            CompoundTag entry = entries.getCompound(i);
            try {
                String key = entry.getString("key");
                ResourceLocation dimension = ResourceLocation.parse(entry.getString("dimension"));
                BlockPos a = new BlockPos(entry.getInt("minX"), entry.getInt("minY"), entry.getInt("minZ"));
                BlockPos b = new BlockPos(entry.getInt("maxX"), entry.getInt("maxY"), entry.getInt("maxZ"));
                ArenaRegion.Axis axis = ArenaRegion.Axis.valueOf(entry.getString("axis"));
                ArenaMap map = ArenaMap.of(key, dimension, a, b, axis);
                if (map.volume() <= MAX_MAP_VOLUME) result.maps.put(map.key(), map);
            } catch (RuntimeException ignored) {
                // Skip malformed entries without preventing the server from loading other maps.
            }
        }
        return result;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag entries = new ListTag();
        for (ArenaMap map : all()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("key", map.key());
            entry.putString("dimension", map.dimension().toString());
            entry.putInt("minX", map.cornerA().getX()); entry.putInt("minY", map.cornerA().getY()); entry.putInt("minZ", map.cornerA().getZ());
            entry.putInt("maxX", map.cornerB().getX()); entry.putInt("maxY", map.cornerB().getY()); entry.putInt("maxZ", map.cornerB().getZ());
            entry.putString("axis", map.region().axis().name());
            entries.add(entry);
        }
        tag.put("maps", entries);
        return tag;
    }

    static String validateKey(String input) {
        if (input == null || !input.matches("[a-z0-9][a-z0-9_-]{0,31}"))
            throw new IllegalArgumentException("Map key must be 1-32 lowercase letters, digits, _ or -");
        return input;
    }
}
