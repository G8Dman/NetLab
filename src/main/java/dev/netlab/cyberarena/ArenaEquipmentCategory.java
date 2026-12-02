package dev.netlab.cyberarena;

import dev.netlab.DeviceBlock;
import dev.netlab.ModuleItem;
import dev.netlab.RackSupplyItem;
import dev.netlab.RoutedCableItem;
import dev.netlab.api.PortableModules;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;

public enum ArenaEquipmentCategory {
    NETWORK("Сетевые устройства", "Коммутация, маршрутизация и беспроводной доступ"),
    HOSTS("Рабочие станции", "Компьютеры и сервисное оборудование"),
    CABLES("Кабели", "Соединение портов и подвод питания"),
    MODULES("Модули", "Расширение устройств и оснащение шкафа"),
    OTHER("Прочее", "Питание, инструменты и материалы");

    public final String label;
    public final String description;

    ArenaEquipmentCategory(String label, String description) {
        this.label = label;
        this.description = description;
    }

    public static ArenaEquipmentCategory of(Item item) {
        if (item instanceof RoutedCableItem) return CABLES;
        if (item instanceof ModuleItem || item instanceof PortableModules.ModuleItem || item instanceof RackSupplyItem)
            return MODULES;
        if (item instanceof BlockItem block && block.getBlock() instanceof DeviceBlock device) {
            return switch (device.kind) {
                case "router", "switch", "ap", "traffic" -> NETWORK;
                case "energy", "energy_source", "rack" -> OTHER;
                default -> HOSTS;
            };
        }
        return OTHER;
    }
}
