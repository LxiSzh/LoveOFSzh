package com.lx.loveofszh.init;
import com.lx.loveofszh.Loveofszh;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;
public class LOSTap {
    public static final DeferredRegister<CreativeModeTab> REGISTRY = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, Loveofszh.MODID);
    public static final RegistryObject<CreativeModeTab> LOVEOFSZHTAB = REGISTRY.register("endoflx_tap",
            () -> CreativeModeTab.builder().title(Component.translatable("LoveOFSzhTab")).icon(() -> new ItemStack(LOSItems.LOVEOFSZH.get())).displayItems((parameters, tabData) -> {
                tabData.accept(LOSItems.LOVEOFSZH.get());
                tabData.accept(LOSItems.DEATHITEM.get());
                tabData.accept(LOSItems.DEATHITEM1.get());
                tabData.accept(LOSItems.DEATHITEM2.get());
                tabData.accept(LOSItems.SET_HEALTH_ITEM.get());
                tabData.accept(LOSItems.TEST_ATTACK_ITEM.get());
                tabData.accept(LOSItems.LX_ENTITY_SPAWN_EGG.get());
                tabData.accept(LOSItems.JAVA_EDITOR.get());
                    }).build());
}