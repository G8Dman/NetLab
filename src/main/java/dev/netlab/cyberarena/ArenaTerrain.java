package dev.netlab.cyberarena;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ForkJoinPool;

/** Durable, section-batched block state and full block-entity NBT snapshots for one arena. */
public final class ArenaTerrain {
    private static final String SCHEMA = "netlab_arena_terrain_v1";
    private static final long MAX_VOLUME = 64_000_000L;
    private static final long MAX_BATCHES = 65_536L;
    private static final long MAX_BATCH_NBT_BYTES = 32L * 1024 * 1024;
    private static final long MAX_MANIFEST_NBT_BYTES = 16L * 1024 * 1024;
    private static final int WRITE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    public enum Status { READY, WAITING_FOR_CHUNK, IO_PENDING, COMPLETE }

    public record Progress(int completedBatches, int totalBatches, Status status, ChunkPos waitingFor) {
        public boolean complete() { return status == Status.COMPLETE; }
    }

    /** A validated handle returned only by {@link #open}; its on-disk path is not caller supplied. */
    public static final class Backup {
        private final String id;
        private final ResourceLocation dimension;
        private final BlockPos min;
        private final BlockPos max;
        private final Path directory;
        private final ArenaRegion.Axis axis;
        private final Map<Section, String> hashes;
        private final String manifestHash;

        private Backup(String id, ResourceLocation dimension, BlockPos min, BlockPos max, Path directory,
                       ArenaRegion.Axis axis, Map<Section, String> hashes, String manifestHash) {
            this.id = id;
            this.dimension = dimension;
            this.min = min.immutable();
            this.max = max.immutable();
            this.directory = directory;
            this.axis = axis;
            this.hashes = Map.copyOf(hashes);
            this.manifestHash = manifestHash;
        }

        public String id() { return id; }
        public ResourceLocation dimension() { return dimension; }
        public BlockPos min() { return min; }
        public BlockPos max() { return max; }
        public long volume() { return ArenaTerrain.volume(min, max); }
    }

    public static final class Capture {
        private final ServerLevel level;
        private final String id;
        private final ResourceLocation dimension;
        private final BlockPos min;
        private final BlockPos max;
        private final ArenaRegion.Axis axis;
        private final Path directory;
        private final SectionCursor cursor;
        private final long total;
        private final Map<Section, String> hashes = new HashMap<>();
        private CompletableFuture<String> pendingWrite;
        private Section pendingSection;
        private boolean pendingFinalize;
        private Status status = Status.READY;
        private ChunkPos waitingFor;
        private IOException failure;
        private int completed;
        private boolean complete;

        private Capture(ServerLevel level, String id, ArenaMaps.ArenaMap map, Path directory, SectionCursor cursor, long total) {
            this.level = level;
            this.id = id;
            this.dimension = map.dimension();
            this.min = map.cornerA().immutable();
            this.max = map.cornerB().immutable();
            this.axis = map.region().axis();
            this.directory = directory;
            this.cursor = cursor;
            this.total = total;
        }

        /** Read at most one section on the server thread; compression and durable writes run off-thread. */
        public Progress step() throws IOException {
            if (failure != null) throw failure;
            if (complete) return progress();
            if (pendingWrite != null) {
                if (!pendingWrite.isDone()) { status = Status.IO_PENDING; return progress(); }
                String digest;
                try { digest = pendingWrite.join(); }
                catch (CompletionException error) {
                    pendingWrite = null;
                    Throwable cause = error.getCause();
                    failure = cause instanceof IOException io ? io : new IOException("Snapshot disk write failed", cause);
                    throw failure;
                }
                pendingWrite = null;
                if (pendingFinalize) {
                    pendingFinalize = false;
                    complete = true;
                    status = Status.COMPLETE;
                    return progress();
                }
                hashes.put(pendingSection, digest);
                pendingSection = null;
                completed++;
                cursor.advance();
            }
            Section section = cursor.current();
            if (section == null) {
                startFinalize();
                return progress();
            }
            BlockPos origin = sectionOrigin(section);
            ChunkPos chunk = new ChunkPos(section.x, section.z);
            if (!level.hasChunkAt(origin)) {
                status = Status.WAITING_FOR_CHUNK;
                waitingFor = chunk;
                return progress();
            }

            CompoundTag batch = captureBatch(level, min, max, section);
            pendingSection = section;
            pendingWrite = CompletableFuture.supplyAsync(() -> {
                try { return writeNbtAtomic(directory, batchFile(section), batch, false, MAX_BATCH_NBT_BYTES); }
                catch (IOException error) { throw new CompletionException(error); }
            }, ForkJoinPool.commonPool());
            status = Status.IO_PENDING;
            waitingFor = null;
            return progress();
        }

        public Progress progress() {
            return new Progress(completed, Math.toIntExact(total), complete ? Status.COMPLETE : status, waitingFor);
        }

        private void startFinalize() {
            if (pendingWrite != null || pendingFinalize) return;
            Map<Section, String> snapshotHashes = Map.copyOf(hashes);
            pendingFinalize = true;
            pendingWrite = CompletableFuture.supplyAsync(() -> {
                try {
                    CompoundTag manifest = manifest(id, dimension, min, max, axis, snapshotHashes);
                    String manifestHash = writeNbtAtomic(directory, "manifest.nbt", manifest, true, MAX_MANIFEST_NBT_BYTES);
                    CompoundTag marker = new CompoundTag();
                    marker.putString("schema", SCHEMA);
                    marker.putString("manifestSha256", manifestHash);
                    marker.putInt("batches", snapshotHashes.size());
                    return writeNbtAtomic(directory, "COMPLETE", marker, true, 4096);
                } catch (IOException error) { throw new CompletionException(error); }
            }, ForkJoinPool.commonPool());
            status = Status.IO_PENDING;
        }
    }

    public static final class Restore {
        private final ServerLevel level;
        private final Backup backup;
        private final SectionCursor cursor;
        private CompletableFuture<RawBatch> pendingRead;
        private RawBatch rawBatch;
        private Status status = Status.READY;
        private ChunkPos waitingFor;
        private IOException failure;
        private int completed;

        private Restore(ServerLevel level, Backup backup, SectionCursor cursor) {
            this.level = level;
            this.backup = backup;
            this.cursor = cursor;
        }

        /** Validate one complete batch in memory before changing any block in the world. */
        public Progress step() throws IOException {
            if (failure != null) throw failure;
            if (pendingRead != null) {
                if (!pendingRead.isDone()) { status = Status.IO_PENDING; return progress(); }
                try { rawBatch = pendingRead.join(); }
                catch (CompletionException error) {
                    Throwable cause = error.getCause();
                    failure = cause instanceof IOException io ? io : new IOException("Snapshot disk read failed", cause);
                    pendingRead = null;
                    throw failure;
                }
                pendingRead = null;
            }
            Section section = cursor.current();
            if (section == null) return progress();
            ChunkPos chunk = new ChunkPos(section.x, section.z);
            if (!level.hasChunkAt(sectionOrigin(section))) {
                status = Status.WAITING_FOR_CHUNK;
                waitingFor = chunk;
                return progress();
            }
            waitingFor = null;
            if (rawBatch == null) {
                Path file = backup.directory.resolve(batchFile(section));
                String expectedHash = backup.hashes.get(section);
                if (expectedHash == null) throw new IOException("Section is absent from snapshot manifest");
                pendingRead = CompletableFuture.supplyAsync(() -> {
                    try {
                        requireRegularFile(file, MAX_BATCH_NBT_BYTES);
                        if (!expectedHash.equals(sha256(file))) throw new IOException("Batch hash mismatch: " + batchFile(section));
                        return new RawBatch(section, readNbt(file, MAX_BATCH_NBT_BYTES));
                    } catch (IOException error) { throw new CompletionException(error); }
                }, ForkJoinPool.commonPool());
                status = Status.IO_PENDING;
                waitingFor = null;
                return progress();
            }
            if (!rawBatch.section.equals(section)) throw new IOException("Loaded section does not match restore cursor");
            List<Cell> cells = validateBatch(level, backup.min, backup.max, section, rawBatch.tag);

            // Mutation begins only after the entire section file and every state/BE tag passed validation.
            for (Cell cell : cells) {
                BlockState previous = level.getBlockState(cell.pos);
                if (previous.getBlock() != cell.state.getBlock() && previous.hasBlockEntity())
                    level.removeBlockEntity(cell.pos);
                if (!previous.equals(cell.state) && !level.setBlock(cell.pos, cell.state, WRITE_FLAGS)
                        && !level.getBlockState(cell.pos).equals(cell.state))
                    throw new IOException("Could not restore block state at " + cell.pos);
            }
            for (Cell cell : cells) {
                if (cell.blockEntityTag == null) continue;
                BlockEntity current = level.getBlockEntity(cell.pos);
                if (current == null) {
                    // This should be created by setBlock for a block-entity state; fail without touching other batches.
                    throw new IOException("Restored block entity was not created at " + cell.pos);
                }
                current.loadWithComponents(cell.blockEntityTag, level.registryAccess());
                current.setChanged();
                level.sendBlockUpdated(cell.pos, cell.state, cell.state, Block.UPDATE_CLIENTS);
            }
            rawBatch = null;
            cursor.advance();
            completed++;
            status = Status.READY;
            return progress();
        }

        public Progress progress() {
            boolean done = cursor.current() == null;
            return new Progress(completed, backup.hashes.size(), done ? Status.COMPLETE : status, waitingFor);
        }
    }

    private record Section(int x, int y, int z) {}
    private record RawBatch(Section section, CompoundTag tag) {}
    private record Cell(BlockPos pos, BlockState state, CompoundTag blockEntityTag) {}
    private record SectionBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {}

    private static final class SectionCursor {
        private final int minX, minY, minZ, maxX, maxY, maxZ;
        private int x, y, z;
        private boolean done;

        SectionCursor(BlockPos min, BlockPos max) {
            minX = Math.floorDiv(min.getX(), 16); minY = Math.floorDiv(min.getY(), 16); minZ = Math.floorDiv(min.getZ(), 16);
            maxX = Math.floorDiv(max.getX(), 16); maxY = Math.floorDiv(max.getY(), 16); maxZ = Math.floorDiv(max.getZ(), 16);
            x = minX; y = minY; z = minZ;
        }

        Section current() { return done ? null : new Section(x, y, z); }

        void advance() {
            if (done) return;
            if (y < maxY) y++;
            else if (z < maxZ) { y = minY; z++; }
            else if (x < maxX) { y = minY; z = minZ; x++; }
            else done = true;
        }

        long count() {
            long xs = (long) maxX - minX + 1, ys = (long) maxY - minY + 1, zs = (long) maxZ - minZ + 1;
            return Math.multiplyExact(Math.multiplyExact(xs, ys), zs);
        }
    }

    private ArenaTerrain() {}

    public static Capture beginCapture(ServerLevel level, ArenaMaps.ArenaMap map, String snapshotId) throws IOException {
        validateId(snapshotId);
        validateMap(level, map);
        SectionCursor cursor = new SectionCursor(map.cornerA(), map.cornerB());
        long count = cursor.count();
        if (count > MAX_BATCHES) throw new IOException("Snapshot would contain too many section files");
        Path directory = snapshotDirectory(level.getServer(), snapshotId, true);
        try { Files.createDirectory(directory); }
        catch (java.nio.file.FileAlreadyExistsException exists) {
            throw new IOException("Snapshot id already exists; choose a fresh id", exists);
        }
        forceDirectory(directory.getParent());
        return new Capture(level, snapshotId, map, directory, cursor, count);
    }

    /** Returns empty when no snapshot id exists; an existing but incomplete snapshot is an error. */
    public static Optional<Backup> open(ServerLevel level, String snapshotId) throws IOException {
        validateId(snapshotId);
        Path directory = snapshotDirectory(level.getServer(), snapshotId, false);
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Snapshot path is not a safe directory");
        Path markerPath = directory.resolve("COMPLETE");
        Path manifestPath = directory.resolve("manifest.nbt");
        if (!Files.exists(markerPath, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Snapshot is incomplete: completion marker is missing");
        requireRegularFile(markerPath, 4096);
        requireRegularFile(manifestPath, MAX_MANIFEST_NBT_BYTES);
        CompoundTag marker = readNbt(markerPath, 4096);
        if (!SCHEMA.equals(marker.getString("schema"))) throw new IOException("Unknown snapshot marker schema");
        String actualManifestHash = sha256(manifestPath);
        if (!actualManifestHash.equals(marker.getString("manifestSha256"))) throw new IOException("Snapshot manifest hash mismatch");
        CompoundTag manifest = readNbt(manifestPath, MAX_MANIFEST_NBT_BYTES);
        if (!SCHEMA.equals(manifest.getString("schema")) || !snapshotId.equals(manifest.getString("id")))
            throw new IOException("Snapshot manifest identity mismatch");
        ResourceLocation dimension;
        ArenaRegion.Axis axis;
        try {
            dimension = ResourceLocation.parse(manifest.getString("dimension"));
            axis = ArenaRegion.Axis.valueOf(manifest.getString("axis"));
        } catch (RuntimeException error) { throw new IOException("Invalid snapshot metadata", error); }
        BlockPos min = new BlockPos(manifest.getInt("minX"), manifest.getInt("minY"), manifest.getInt("minZ"));
        BlockPos max = new BlockPos(manifest.getInt("maxX"), manifest.getInt("maxY"), manifest.getInt("maxZ"));
        if (min.getX() > max.getX() || min.getY() > max.getY() || min.getZ() > max.getZ()) throw new IOException("Snapshot bounds are not normalized");
        try {
            ArenaMaps.ArenaMap.of("snapshot", dimension, min, max, axis);
            if (volume(min, max) > MAX_VOLUME) throw new IOException("Snapshot bounds exceed safe volume limit");
        } catch (IllegalArgumentException | ArithmeticException error) { throw new IOException("Invalid snapshot bounds", error); }

        Map<Section, String> hashes = new HashMap<>();
        ListTag sections = manifest.getList("sections", Tag.TAG_COMPOUND);
        for (int i = 0; i < sections.size(); i++) {
            CompoundTag entry = sections.getCompound(i);
            Section section = new Section(entry.getInt("x"), entry.getInt("y"), entry.getInt("z"));
            String hash = entry.getString("sha256");
            if (!hash.matches("[0-9a-f]{64}") || hashes.putIfAbsent(section, hash) != null)
                throw new IOException("Invalid or duplicate section manifest entry");
        }
        SectionCursor cursor = new SectionCursor(min, max);
        long total = cursor.count();
        if (total > MAX_BATCHES || hashes.size() != total || marker.getInt("batches") != total)
            throw new IOException("Snapshot section list is incomplete");
        Set<Section> expectedSections = new HashSet<>();
        for (Section section = cursor.current(); section != null; cursor.advance(), section = cursor.current()) expectedSections.add(section);
        if (!hashes.keySet().equals(expectedSections)) throw new IOException("Snapshot manifest section bounds do not match its map");
        return Optional.of(new Backup(snapshotId, dimension, min, max, directory, axis, hashes, actualManifestHash));
    }

    public static Restore beginRestore(ServerLevel level, Backup backup) throws IOException {
        if (backup == null) throw new IllegalArgumentException("Backup is required");
        Optional<Backup> fresh = open(level, backup.id);
        if (fresh.isEmpty()) throw new IOException("Snapshot does not exist");
        Backup checked = fresh.get();
        if (!checked.manifestHash.equals(backup.manifestHash) || !checked.dimension.equals(backup.dimension)
                || !checked.min.equals(backup.min) || !checked.max.equals(backup.max))
            throw new IOException("Snapshot handle is stale or does not match the archive");
        if (!level.dimension().location().equals(checked.dimension)) throw new IOException("Restore dimension does not match snapshot");
        validateWorldBounds(level, checked.min, checked.max);
        return new Restore(level, checked, new SectionCursor(checked.min, checked.max));
    }

    private static void validateMap(ServerLevel level, ArenaMaps.ArenaMap map) throws IOException {
        if (map == null) throw new IllegalArgumentException("Arena map is required");
        if (!level.dimension().location().equals(map.dimension())) throw new IOException("Capture dimension does not match map");
        try {
            if (map.volume() > MAX_VOLUME) throw new IOException("Map volume exceeds snapshot safety limit");
        } catch (ArithmeticException error) { throw new IOException("Map volume overflows the safe limit", error); }
        validateWorldBounds(level, map.cornerA(), map.cornerB());
    }

    private static void validateWorldBounds(ServerLevel level, BlockPos min, BlockPos max) throws IOException {
        if (min.getY() < level.getMinBuildHeight() || max.getY() >= level.getMaxBuildHeight())
            throw new IOException("Snapshot Y bounds are outside this dimension's build height");
        if (!level.isInWorldBounds(min) || !level.isInWorldBounds(max))
            throw new IOException("Snapshot X/Z bounds are outside Minecraft world limits");
    }

    private static CompoundTag captureBatch(ServerLevel level, BlockPos min, BlockPos max, Section section) throws IOException {
        SectionBounds bounds = bounds(min, max, section);
        CompoundTag batch = new CompoundTag();
        batch.putString("schema", SCHEMA);
        batch.putInt("sectionX", section.x); batch.putInt("sectionY", section.y); batch.putInt("sectionZ", section.z);
        ListTag entries = new ListTag();
        for (int y = bounds.minY; y <= bounds.maxY; y++) {
            for (int z = bounds.minZ; z <= bounds.maxZ; z++) {
                for (int x = bounds.minX; x <= bounds.maxX; x++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    CompoundTag entry = new CompoundTag();
                    entry.putInt("x", x); entry.putInt("y", y); entry.putInt("z", z);
                    entry.put("state", NbtUtils.writeBlockState(level.getBlockState(pos)));
                    BlockEntity blockEntity = level.getBlockEntity(pos);
                    if (blockEntity instanceof dev.netlab.DeviceEntity device) {
                        entry.put("blockEntity", device.saveArenaSnapshot(level.registryAccess()));
                    } else if (blockEntity != null) {
                        entry.put("blockEntity", blockEntity.saveWithFullMetadata(level.registryAccess()));
                    }
                    entries.add(entry);
                }
            }
        }
        batch.put("blocks", entries);
        return batch;
    }

    private static List<Cell> validateBatch(ServerLevel level, BlockPos min, BlockPos max,
                                             Section section, CompoundTag batch) throws IOException {
        if (!SCHEMA.equals(batch.getString("schema")) || batch.getInt("sectionX") != section.x
                || batch.getInt("sectionY") != section.y || batch.getInt("sectionZ") != section.z)
            throw new IOException("Section batch identity mismatch");
        SectionBounds expected = bounds(min, max, section);
        int expectedCount = Math.toIntExact((long) (expected.maxX - expected.minX + 1)
                * (expected.maxY - expected.minY + 1) * (expected.maxZ - expected.minZ + 1));
        ListTag entries = batch.getList("blocks", Tag.TAG_COMPOUND);
        if (entries.size() != expectedCount) throw new IOException("Section batch has missing or extra positions");
        HolderLookup<Block> blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
        List<Cell> cells = new ArrayList<>(expectedCount);
        Set<BlockPos> seen = new HashSet<>(expectedCount);
        for (int i = 0; i < entries.size(); i++) {
            CompoundTag entry = entries.getCompound(i);
            BlockPos pos = new BlockPos(entry.getInt("x"), entry.getInt("y"), entry.getInt("z"));
            if (pos.getX() < expected.minX || pos.getX() > expected.maxX || pos.getY() < expected.minY || pos.getY() > expected.maxY
                    || pos.getZ() < expected.minZ || pos.getZ() > expected.maxZ || !seen.add(pos))
                throw new IOException("Section batch contains an invalid or duplicate position");
            if (!entry.contains("state", Tag.TAG_COMPOUND)) throw new IOException("Section batch is missing a block state");
            BlockState state;
            try {
                String rawName = entry.getCompound("state").getString("Name");
                ResourceKey<Block> stateKey = ResourceKey.create(Registries.BLOCK, ResourceLocation.parse(rawName));
                if (blocks.get(stateKey).isEmpty()) throw new IOException("Unknown block state id at " + pos);
                state = NbtUtils.readBlockState(blocks, entry.getCompound("state"));
            }
            catch (IOException error) { throw error; }
            catch (RuntimeException error) { throw new IOException("Invalid block state at " + pos, error); }
            CompoundTag blockEntityTag = entry.contains("blockEntity", Tag.TAG_COMPOUND) ? entry.getCompound("blockEntity") : null;
            if (blockEntityTag != null) {
                if (!state.hasBlockEntity() || blockEntityTag.getInt("x") != pos.getX()
                        || blockEntityTag.getInt("y") != pos.getY() || blockEntityTag.getInt("z") != pos.getZ())
                    throw new IOException("Block entity tag does not match its block at " + pos);
                try {
                    if (BlockEntity.loadStatic(pos, state, blockEntityTag, level.registryAccess()) == null)
                        throw new IOException("Block entity type does not match its state at " + pos);
                } catch (RuntimeException error) { throw new IOException("Invalid block entity tag at " + pos, error); }
            }
            cells.add(new Cell(pos, state, blockEntityTag == null ? null : blockEntityTag.copy()));
        }
        return cells;
    }

    private static CompoundTag manifest(String id, ResourceLocation dimension, BlockPos min, BlockPos max,
                                        ArenaRegion.Axis axis, Map<Section, String> hashes) {
        CompoundTag manifest = new CompoundTag();
        manifest.putString("schema", SCHEMA); manifest.putString("id", id); manifest.putString("dimension", dimension.toString());
        manifest.putInt("minX", min.getX()); manifest.putInt("minY", min.getY()); manifest.putInt("minZ", min.getZ());
        manifest.putInt("maxX", max.getX()); manifest.putInt("maxY", max.getY()); manifest.putInt("maxZ", max.getZ());
        manifest.putString("axis", axis.name());
        ListTag sections = new ListTag();
        hashes.entrySet().stream().sorted(Map.Entry.comparingByKey(Comparator.comparingInt(Section::x)
                .thenComparingInt(Section::y).thenComparingInt(Section::z))).forEach(entry -> {
            CompoundTag section = new CompoundTag();
            section.putInt("x", entry.getKey().x); section.putInt("y", entry.getKey().y); section.putInt("z", entry.getKey().z);
            section.putString("sha256", entry.getValue()); sections.add(section);
        });
        manifest.put("sections", sections);
        return manifest;
    }

    private static SectionBounds bounds(BlockPos min, BlockPos max, Section section) {
        int sx = section.x << 4, sy = section.y << 4, sz = section.z << 4;
        return new SectionBounds(Math.max(min.getX(), sx), Math.max(min.getY(), sy), Math.max(min.getZ(), sz),
                Math.min(max.getX(), sx + 15), Math.min(max.getY(), sy + 15), Math.min(max.getZ(), sz + 15));
    }

    private static BlockPos sectionOrigin(Section section) { return new BlockPos(section.x << 4, section.y << 4, section.z << 4); }

    private static String batchFile(Section section) { return "section_" + section.x + "_" + section.y + "_" + section.z + ".nbt"; }

    private static String writeNbtAtomic(Path directory, String name, CompoundTag tag, boolean replace, long maxBytes) throws IOException {
        Path destination = directory.resolve(name);
        if (Files.isSymbolicLink(destination)) throw new IOException("Refusing symbolic link in snapshot directory");
        if (!replace && Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Snapshot batch already exists");
        Path temp = Files.createTempFile(directory, ".arena-terrain-", ".tmp");
        boolean committed = false;
        try {
            try (OutputStream output = Files.newOutputStream(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                NbtIo.writeCompressed(tag, output);
            }
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) { channel.force(true); }
            long size = Files.size(temp);
            if (size > maxBytes) throw new IOException("Snapshot file exceeds safe size limit");
            String digest = sha256(temp);
            try {
                if (replace) Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                else Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException error) {
                throw new IOException("Atomic snapshot writes are not supported on this filesystem", error);
            }
            forceDirectory(directory);
            committed = true;
            return digest;
        } finally {
            if (!committed) Files.deleteIfExists(temp);
        }
    }

    private static CompoundTag readNbt(Path path, long maxBytes) throws IOException {
        requireRegularFile(path, maxBytes);
        return NbtIo.readCompressed(path, NbtAccounter.create(maxBytes));
    }

    private static void requireRegularFile(Path path, long maxBytes) throws IOException {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Snapshot file is missing or unsafe: " + path.getFileName());
        if (Files.size(path) > maxBytes) throw new IOException("Snapshot file exceeds safe size limit");
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) >= 0;) if (count > 0) digest.update(buffer, 0, count);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static Path snapshotDirectory(MinecraftServer server, String id, boolean createParents) throws IOException {
        validateId(id);
        Path world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        Path current = world;
        for (String part : List.of("data", "netlab", "cyberarena", "terrain")) {
            current = current.resolve(part);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Unsafe snapshot parent directory: " + part);
            } else if (createParents) {
                Files.createDirectory(current);
                forceDirectory(current.getParent());
            } else return current.resolve(id);
        }
        return current.resolve(id).normalize();
    }

    private static void forceDirectory(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) { channel.force(true); }
    }

    private static void validateId(String id) {
        if (id == null || !id.matches("[a-z0-9][a-z0-9_-]{0,63}"))
            throw new IllegalArgumentException("Snapshot id must be 1-64 lowercase letters, digits, _ or -");
    }

    private static long volume(BlockPos min, BlockPos max) {
        long x = (long) max.getX() - min.getX() + 1L;
        long y = (long) max.getY() - min.getY() + 1L;
        long z = (long) max.getZ() - min.getZ() + 1L;
        return Math.multiplyExact(Math.multiplyExact(x, y), z);
    }
}
