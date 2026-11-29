package dev.netlab.client;

import net.minecraft.client.renderer.Rect2i;

import java.util.List;

/** Lets optional recipe viewers leave room for the NetLab section buttons. */
public interface CreativeSidebar {
    List<Rect2i> netlab$sidebarAreas();
}
