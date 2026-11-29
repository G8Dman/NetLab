package dev.netlab.client.update;

import com.mojang.logging.LogUtils;
import dev.netlab.NetLab;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@EventBusSubscriber(modid=NetLab.ID,value=Dist.CLIENT)
public final class NetLabUpdatePrompt {
    private static final org.slf4j.Logger LOGGER=LogUtils.getLogger();
    private static final String HELPER="dev.netlab.client.update.UpdateInstaller";
    private static boolean checked;
    private static Offer offer;

    private record Offer(Path current, String currentVersion, String minecraft, GitHubUpdates.Release release) {}

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        var game=Minecraft.getInstance();
        if (!(game.screen instanceof TitleScreen title)) return;
        if (!checked) {
            checked=true;
            worker(()->check(game));
        }
        Offer available=offer;
        if (available==null) return;
        offer=null;
        game.setScreen(new ConfirmScreen(accepted->{
            if (!accepted) {game.setScreen(title);return;}
            var progress=new Download(title,available.release().version());
            game.setScreen(progress);
            worker(()->download(game,progress,available));
        },Component.literal("Доступен NetLab "+available.release().version()),
                Component.literal("Скачать обновление с GitHub и закрыть Minecraft. Запусти игру снова после выхода."),
                Component.literal("Обновить и выйти"),Component.literal("Позже")));
    }

    private static void check(Minecraft game) {
        try {
            var mod=ModList.get().getModContainerById(NetLab.ID).orElseThrow();
            String current=mod.getModInfo().getVersion().toString();
            String minecraft=SharedConstants.getCurrentVersion().getName();
            Path file=mod.getModInfo().getOwningFile().getFile().getFilePath();
            if (!Files.isRegularFile(file)||Files.isSymbolicLink(file)
                    ||!file.getParent().toRealPath().equals(FMLPaths.MODSDIR.get().toRealPath())
                    ||!GitHubUpdates.unified(file,current,minecraft)) return;
            GitHubUpdates.check(current,minecraft).ifPresent(release->
                game.execute(()->offer=new Offer(file,current,minecraft,release)));
        } catch (Exception exception) {
            LOGGER.debug("NetLab release check unavailable",exception);
        }
    }

    private static void download(Minecraft game, Download progress, Offer update) {
        Path staged=null;
        try {
            var mods=update.current().getParent();
            staged=Files.createTempFile(mods,".netlab-update-", ".pending");
            GitHubUpdates.download(update.release(),staged,update.minecraft());
            Path data=Files.createDirectories(FMLPaths.GAMEDIR.get().resolve("netlab-updates"));
            Path job=Files.createTempDirectory(data,"update-");
            String resource=HELPER.replace('.','/')+".class";
            Path helper=job.resolve(resource);
            Files.createDirectories(helper.getParent());
            try(var input=NetLabUpdatePrompt.class.getResourceAsStream("/"+resource)) {
                if(input==null)throw new IOException("Установщик обновления не найден");
                Files.copy(input,helper);
            }
            Path backup=job.resolve("netlab-"+update.currentVersion()+".jar.bak");
            Path validated=staged;
            game.execute(()->apply(game,progress,update,job,backup,validated));
        } catch(Exception exception) {
            discard(staged);
            LOGGER.warn("NetLab update download failed",exception);
            game.execute(()->progress.failed());
        }
    }

    private static void apply(Minecraft game, Download progress, Offer update, Path job, Path backup, Path staged) {
        if (game.screen!=progress) {discard(staged);return;}
        String executable=System.getProperty("os.name").startsWith("Windows")?"java.exe":"java";
        Path java=Path.of(System.getProperty("java.home"),"bin",executable);
        try {
            new ProcessBuilder(java.toString(),"-cp",job.toAbsolutePath().toString(),HELPER,
                    Long.toString(ProcessHandle.current().pid()),update.current().toAbsolutePath().toString(),
                    staged.toAbsolutePath().toString(),backup.toAbsolutePath().toString(),update.release().digest())
                    .directory(job.toFile()).redirectErrorStream(true).redirectOutput(job.resolve("update.log").toFile()).start();
            game.stop();
        }catch(IOException exception){
            discard(staged);
            LOGGER.warn("Could not start the NetLab installer",exception);
            progress.failed();
        }
    }

    private static void discard(Path file) {
        if(file==null)return;
        try{Files.deleteIfExists(file);}catch(IOException exception){LOGGER.debug("Could not remove a partial update",exception);}
    }

    private static void worker(Runnable task) {
        var thread=new Thread(task,"NetLab GitHub update");
        thread.setDaemon(true);
        thread.start();
    }

    private static final class Download extends Screen {
        private final Screen parent;
        private boolean failed;
        Download(Screen parent,String version){super(Component.literal("NetLab "+version));this.parent=parent;}
        @Override protected void init(){
            addRenderableWidget(Button.builder(Component.literal(failed?"Назад":"Отменить"),b->onClose())
                    .bounds(width/2-55,height/2+30,110,20).build());
        }
        void failed(){failed=true;rebuildWidgets();}
        @Override public void onClose(){minecraft.setScreen(parent);}
        @Override public void render(GuiGraphics graphics,int mouseX,int mouseY,float delta){
            super.render(graphics,mouseX,mouseY,delta);
            graphics.drawCenteredString(font,title,width/2,height/2-24,0xffffff);
            graphics.drawCenteredString(font,failed?"Не удалось обновить NetLab. Попробуй при следующем запуске."
                    :"Загрузка и проверка JAR из GitHub…",width/2,height/2,0xe1eef4);
        }
    }
}
