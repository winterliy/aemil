package dev.aemil.client.screen

import dev.aemil.client.brightness.BrightnessController
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

class BrightnessScreen(private val parent: Screen) : Screen(Component.translatable("screen.aemil.brightness.title")) {
    override fun init() {
        val center = width / 2
        val left = center - 130
        var y = height / 4
        addRenderableWidget(Button.builder(Component.translatable("screen.aemil.brightness.value", "%.0f%%".format(BrightnessController.value() * 100))) { }.bounds(left + 32, y, 196, 20).build())
        addRenderableWidget(Button.builder(Component.literal("−")) {
            BrightnessController.set(BrightnessController.value() - 0.1)
            clearWidgets(); init()
        }.bounds(left, y, 28, 20).build())
        addRenderableWidget(Button.builder(Component.literal("+")) {
            BrightnessController.set(BrightnessController.value() + 0.1)
            clearWidgets(); init()
        }.bounds(left + 232, y, 28, 20).build())
        y += 42
        addRenderableWidget(Button.builder(Component.translatable("gui.done")) { minecraft?.gui?.setScreen(parent) }.bounds(center - 100, y, 200, 20).build())
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        super.extractRenderState(graphics, mouseX, mouseY, delta)
    }
}
