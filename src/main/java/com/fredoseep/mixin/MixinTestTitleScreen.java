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
        ButtonWidget button = new ButtonWidget(8, height - 32, 156, 20,
                new LiteralText(CreativeWorldTestRunner.isActive() ? "停止自动测试" : "地狱测试"),
                pressed -> {
                    if (CreativeWorldTestRunner.isActive()) CreativeWorldTestRunner.command("/fredotest stop");
                    else CreativeWorldTestRunner.start("nether", 1, null);
                });
        addButton(button);
        addButton(new ButtonWidget(8, height - 56, 156, 20,
                new LiteralText("战斗沙箱（Shift：5轮）"), pressed -> {
                    if (CreativeWorldTestRunner.isActive()) CreativeWorldTestRunner.command("/fredotest stop");
                    else CreativeWorldTestRunner.start("combat_snapshot", Screen.hasShiftDown() ? 5 : 1, null);
                }));
    }
}
