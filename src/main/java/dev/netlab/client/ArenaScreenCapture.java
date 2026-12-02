package dev.netlab.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.netlab.NetLab;
import dev.netlab.cyberarena.ArenaVideoPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Voluntary, game-framebuffer-only video uplink for Cyber Arena. Audio is never captured. */
@EventBusSubscriber(modid = NetLab.ID, value = Dist.CLIENT)
public final class ArenaScreenCapture {
    private static final int MAX_FRAME_BYTES = 160 * 1024;
    private static final int CHUNK_BYTES = 28 * 1024;
    private static final long MAX_BYTES_PER_SECOND = 800L * 1024;
    private static final int MAX_WIDTH = 1280;
    private static final int MAX_HEIGHT = 720;
    private static boolean requested;
    private static boolean authorized;
    private static int requestedWidth = MAX_WIDTH;
    private static int requestedFps = 15;
    private static int sequence;
    private static long captureGeneration;
    private static long nextFrameNanos;
    private static ByteBuffer captureBuffer;
    private static final AtomicBoolean ENCODING = new AtomicBoolean();
    private static final Deque<SentFrame> SENT_FRAMES = new ArrayDeque<>();
    private static long recentBytes;
    private record SentFrame(long timeNanos, int bytes) {}
    private record CapturedFrame(ByteBuffer rgba, int sourceWidth, int sourceHeight, int width, int height) {}
    private static final ThreadPoolExecutor ENCODER = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1), runnable -> {
                Thread thread = new Thread(runnable, "NetLab arena frame encoder");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    private ArenaScreenCapture() {}

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> dev.netlab.cyberarena.ArenaVideoStatus.clientHandler(ArenaScreenCapture::serverStatus));
    }

    @SubscribeEvent
    public static void registerCommands(RegisterClientCommandsEvent event) {
        var root = com.mojang.brigadier.builder.LiteralArgumentBuilder.<net.minecraft.commands.CommandSourceStack>literal("netlabcast")
                .then(com.mojang.brigadier.builder.LiteralArgumentBuilder.<net.minecraft.commands.CommandSourceStack>literal("start")
                        .executes(ctx -> start(MAX_WIDTH, 15))
                        .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<net.minecraft.commands.CommandSourceStack, Integer>argument("width", IntegerArgumentType.integer(160, MAX_WIDTH))
                                .executes(ctx -> start(IntegerArgumentType.getInteger(ctx, "width"), 15))
                                .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<net.minecraft.commands.CommandSourceStack, Integer>argument("fps", IntegerArgumentType.integer(1, 15))
                                        .executes(ctx -> start(IntegerArgumentType.getInteger(ctx, "width"), IntegerArgumentType.getInteger(ctx, "fps"))))))
                .then(com.mojang.brigadier.builder.LiteralArgumentBuilder.<net.minecraft.commands.CommandSourceStack>literal("stop")
                        .executes(ctx -> stop(true)));
        event.getDispatcher().register(root);
    }

    private static int start(int width, int fps) {
        Minecraft mc = Minecraft.getInstance();
        if (requested) {
            feedback(authorized ? "Трансляция уже активна" : "Запрос трансляции уже ожидает разрешения");
            return 1;
        }
        if (mc.getConnection() == null || mc.level == null) {
            feedback("Подключись к игре перед запуском трансляции");
            return 0;
        }
        if (!channelAvailable(mc)) {
            feedback("Этот сервер не поддерживает трансляцию арены");
            return 0;
        }
        requestedWidth = Math.min(MAX_WIDTH, width);
        requestedFps = Math.min(15, Math.max(1, fps));
        captureGeneration++;
        requested = true;
        authorized = false;
        sequence = 0;
        SENT_FRAMES.clear();
        recentBytes = 0;
        nextFrameNanos = 0;
        PacketDistributor.sendToServer(new ArenaVideoPayload(0, 0, -1, new byte[0]));
        feedback("Запрос трансляции отправлен; захват начнётся после разрешения арены. Остановить: /netlabcast stop");
        return 1;
    }

    private static int stop(boolean tellUser) {
        boolean wasRunning = requested || authorized;
        requested = false;
        authorized = false;
        captureGeneration++;
        nextFrameNanos = 0;
        captureBuffer = null;
        SENT_FRAMES.clear();
        recentBytes = 0;
        Minecraft mc = Minecraft.getInstance();
        if (channelAvailable(mc)) {
            PacketDistributor.sendToServer(new ArenaVideoPayload(0, 0, 0, new byte[0]));
        }
        if (tellUser) feedback(wasRunning ? "Трансляция остановлена" : "Трансляция не запущена");
        return 1;
    }

    /** Called by the clientbound arena status payload on the Minecraft client thread. */
    public static void serverStatus(boolean allowed) {
        Minecraft mc = Minecraft.getInstance();
        if (!allowed) {
            captureGeneration++;
            authorized = false;
            if (requested) {
                requested = false;
                nextFrameNanos = 0;
                captureBuffer = null;
                SENT_FRAMES.clear();
                recentBytes = 0;
                if (channelAvailable(mc)) PacketDistributor.sendToServer(new ArenaVideoPayload(0, 0, 0, new byte[0]));
                feedback("Арена отключила захват экрана");
            }
            return;
        }
        if (!requested || mc.getConnection() == null || mc.level == null) return;
        if (authorized) return;
        authorized = true;
        feedback("Трансляция экрана разрешена и запущена без звука");
    }

    @SubscribeEvent
    public static void render(RenderFrameEvent.Post event) {
        if (!requested || !authorized) return;
        Minecraft mc = Minecraft.getInstance();
        if (!channelAvailable(mc) || mc.level == null) {
            stop(false);
            return;
        }
        long now = System.nanoTime();
        if (now < nextFrameNanos || !ENCODING.compareAndSet(false, true)) return;
        nextFrameNanos = now + 1_000_000_000L / requestedFps;
        pruneSentFrames(now);
        if (recentBytes >= MAX_BYTES_PER_SECOND) {
            ENCODING.set(false);
            return;
        }
        CapturedFrame frame;
        try {
            frame = capture(mc);
        } catch (RuntimeException error) {
            ENCODING.set(false);
            return;
        }
        if (frame == null) {
            ENCODING.set(false);
            return;
        }
        int frameSequence = sequence++;
        long frameGeneration = captureGeneration;
        try {
            ENCODER.execute(() -> encodeAndSend(mc, frame, frameSequence, frameGeneration));
        } catch (RuntimeException error) {
            ENCODING.set(false);
        }
    }

    @SubscribeEvent
    public static void disconnected(ClientPlayerNetworkEvent.LoggingOut event) {
        requested = false;
        authorized = false;
        captureGeneration++;
        nextFrameNanos = 0;
        captureBuffer = null;
        SENT_FRAMES.clear();
        recentBytes = 0;
    }

    private static CapturedFrame capture(Minecraft mc) {
        var target = mc.getMainRenderTarget();
        int sourceWidth = target.width;
        int sourceHeight = target.height;
        if (sourceWidth < 1 || sourceHeight < 1 || sourceWidth > 3840 || sourceHeight > 2160
                || (long) sourceWidth * sourceHeight > 8_294_400L) return null;
        double scale = Math.min(1.0, Math.min(requestedWidth / (double) sourceWidth, MAX_HEIGHT / (double) sourceHeight));
        int width = Math.max(1, (int) Math.round(sourceWidth * scale));
        int height = Math.max(1, (int) Math.round(sourceHeight * scale));
        int sourceBytes = sourceWidth * sourceHeight * 4;
        if (captureBuffer == null || captureBuffer.capacity() != sourceBytes) captureBuffer = ByteBuffer.allocateDirect(sourceBytes);
        ByteBuffer pixels = captureBuffer;
        pixels.clear();
        int previousFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int previousPackAlignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        try {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, target.frameBufferId);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glReadPixels(0, 0, sourceWidth, sourceHeight, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        } finally {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, previousPackAlignment);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousFramebuffer);
        }
        pixels.rewind();
        return new CapturedFrame(pixels, sourceWidth, sourceHeight, width, height);
    }

    private static void encodeAndSend(Minecraft mc, CapturedFrame frame, int frameSequence, long frameGeneration) {
        boolean dispatched = false;
        try {
            byte[] jpeg = encode(frame);
            mc.execute(() -> {
                try {
                    if (!requested || !authorized || captureGeneration != frameGeneration || !channelAvailable(mc)
                            || jpeg.length == 0 || jpeg.length > MAX_FRAME_BYTES) return;
                    long now = System.nanoTime();
                    pruneSentFrames(now);
                    if (recentBytes + jpeg.length > MAX_BYTES_PER_SECOND) return;
                    for (int offset = 0; offset < jpeg.length; offset += CHUNK_BYTES) {
                        int length = Math.min(CHUNK_BYTES, jpeg.length - offset);
                        byte[] chunk = java.util.Arrays.copyOfRange(jpeg, offset, offset + length);
                        PacketDistributor.sendToServer(new ArenaVideoPayload(frameSequence, offset, jpeg.length, chunk));
                    }
                    SENT_FRAMES.addLast(new SentFrame(now, jpeg.length));
                    recentBytes += jpeg.length;
                } finally {
                    ENCODING.set(false);
                }
            });
            dispatched = true;
        } catch (Exception ignored) {
            // A transient readback, encoding, or scheduling failure skips this frame.
        } finally {
            if (!dispatched) ENCODING.set(false);
        }
    }

    private static void pruneSentFrames(long now) {
        long cutoff = now - 1_000_000_000L;
        while (!SENT_FRAMES.isEmpty() && SENT_FRAMES.peekFirst().timeNanos() <= cutoff) {
            recentBytes -= SENT_FRAMES.removeFirst().bytes();
        }
    }

    private static byte[] encode(CapturedFrame frame) throws IOException {
        BufferedImage image = new BufferedImage(frame.width(), frame.height(), BufferedImage.TYPE_INT_RGB);
        ByteBuffer pixels = frame.rgba();
        for (int y = 0; y < frame.height(); y++) {
            int srcY = frame.sourceHeight() - 1 - y * frame.sourceHeight() / frame.height();
            for (int x = 0; x < frame.width(); x++) {
                int srcX = x * frame.sourceWidth() / frame.width();
                int i = (srcY * frame.sourceWidth() + srcX) * 4;
                int r = pixels.get(i) & 255, g = pixels.get(i + 1) & 255, b = pixels.get(i + 2) & 255;
                image.setRGB(x, y, (r << 16) | (g << 8) | b);
            }
        }
        for (int attempt = 0; attempt < 8; attempt++) {
            byte[] encoded = jpeg(image, attempt < 3 ? 0.78f - attempt * 0.12f : 0.48f);
            if (encoded.length <= MAX_FRAME_BYTES) return encoded;
            int nextWidth = Math.max(160, image.getWidth() * 3 / 4);
            int nextHeight = Math.max(90, image.getHeight() * 3 / 4);
            if (nextWidth == image.getWidth() && nextHeight == image.getHeight()) break;
            var smaller = new BufferedImage(nextWidth, nextHeight, BufferedImage.TYPE_INT_RGB);
            var graphics = smaller.createGraphics();
            graphics.drawImage(image, 0, 0, nextWidth, nextHeight, null);
            graphics.dispose();
            image = smaller;
        }
        return new byte[0];
    }

    private static byte[] jpeg(BufferedImage image, float quality) throws IOException {
        var writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new IllegalStateException("JPEG encoder unavailable");
        var writer = writers.next();
        try (var bytes = new ByteArrayOutputStream(); var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            ImageWriteParam params = writer.getDefaultWriteParam();
            params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            params.setCompressionQuality(quality);
            writer.write(null, new javax.imageio.IIOImage(image, null, null), params);
            output.flush();
            return bytes.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    private static boolean channelAvailable(Minecraft mc) {
        return mc.getConnection() != null && mc.getConnection().hasChannel(ArenaVideoPayload.TYPE);
    }

    private static void feedback(String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(Component.literal(message), false);
    }
}
