package com.fredoseep.mixin;

import com.fredoseep.testing.CreativeWorldTestRunner;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.LiteralText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TitleScreen.class)
public abstract class MixinTestTitleScreen extends Screen {
    protected MixinTestTitleScreen() { super(new LiteralText("")); }

    @Inject(method = "init", at = @At("TAIL"))
    private void fredobot$addWorldTestButton(CallbackInfo callback) {
        int testWidth = Math.min(156, (width - 24) / 3);
        int testY = height - 32;
        ButtonWidget button = new ButtonWidget(8, testY, testWidth, 20,
                new LiteralText(CreativeWorldTestRunner.isActive() ? "停止自动测试" : "地狱测试"),
                pressed -> {
                    if (CreativeWorldTestRunner.isActive()) CreativeWorldTestRunner.command("/fredotest stop");
                    else CreativeWorldTestRunner.start("nether", 1, null);
                });
        addButton(button);
        int fusionX = 16 + 2 * testWidth;
        int blockerWidth = (testWidth - 4) / 2;
        addButton(new ButtonWidget(fusionX, testY, blockerWidth, 20,
                new LiteralText("堵路测试"), pressed -> {
                    if (CreativeWorldTestRunner.isActive()) CreativeWorldTestRunner.command("/fredotest stop");
                    else CreativeWorldTestRunner.start(Screen.hasShiftDown() ? "combat_route_clear" : "fusion_blocker", 1, null);
                }));
        addButton(new ButtonWidget(fusionX + blockerWidth + 4, testY, testWidth - blockerWidth - 4, 20,
                new LiteralText("实箭复测"), pressed -> {
                    if (CreativeWorldTestRunner.isActive()) CreativeWorldTestRunner.command("/fredotest stop");
                    else CreativeWorldTestRunner.start(CreativeWorldTestRunner.FUSION_ARROW_REPLAY,
                            CreativeWorldTestRunner.FUSION_ARROW_REPLAY_ROUNDS, null);
                }));
        addButton(new ButtonWidget(12 + testWidth, testY, testWidth, 20,
                new LiteralText("沙箱：路线与击退"), pressed -> {
                    if (CreativeWorldTestRunner.isActive()) CreativeWorldTestRunner.command("/fredotest stop");
                    else CreativeWorldTestRunner.start("combat_route", 1, null);
                }));
    }
}
