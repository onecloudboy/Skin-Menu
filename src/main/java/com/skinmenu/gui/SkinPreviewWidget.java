package com.skinmenu.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.ItemStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.function.Supplier;

public final class SkinPreviewWidget extends AbstractWidget {
    public static final float FRONT_YAW = 165.0f;
    public static final float BACK_YAW = 15.0f;
    private static final float DEFAULT_PITCH = -6.0f;
    private static final float MAX_PITCH = 42.0f;
    private static final float DRAG_SENSITIVITY = 2.0f;
    private static final int COLOR_BG = 0x66000000;
    private static final int COLOR_BORDER = 0x80A0A0A0;
    private static final int COLOR_HINT = 0xFFA0A0A0;

    private final Options options;
    private final Supplier<PlayerSkin> skinSupplier;
    private final AvatarRenderState renderState = new AvatarRenderState();
    private final Component dragHint = Component.translatable("skinmenu.preview.hint");

    private float yaw = FRONT_YAW;
    private float targetYaw = FRONT_YAW;
    private float pitch = DEFAULT_PITCH;
    private float targetPitch = DEFAULT_PITCH;
    private boolean forceShowCape;
    private final long startTimeNanos = System.nanoTime();

    public SkinPreviewWidget(int x, int y, int width, int height, Options options, Supplier<PlayerSkin> skinSupplier) {
        super(x, y, width, height, Component.empty());
        this.options = options;
        this.skinSupplier = skinSupplier;
    }

    public void faceFront() {
        this.targetYaw = nearestAngle(this.yaw, FRONT_YAW);
        this.targetPitch = DEFAULT_PITCH;
    }

    public void faceBack() {
        this.targetYaw = nearestAngle(this.yaw, BACK_YAW);
        this.targetPitch = DEFAULT_PITCH;
    }

    public float getYaw() {
        return this.yaw;
    }

    public float getPitch() {
        return this.pitch;
    }

    public void setAngles(float yaw, float pitch) {
        this.yaw = yaw;
        this.targetYaw = yaw;
        this.pitch = Mth.clamp(pitch, -MAX_PITCH, MAX_PITCH);
        this.targetPitch = this.pitch;
    }

    public void setForceShowCape(boolean forceShowCape) {
        this.forceShowCape = forceShowCape;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        int x = getX();
        int y = getY();
        int w = getWidth();
        int h = getHeight();

        graphics.fill(x, y, x + w, y + h, COLOR_BG);
        graphics.outline(x, y, w, h, COLOR_BORDER);

        PlayerSkin skin = this.skinSupplier.get();
        if (skin != null) {
            float lerpFactor = 0.18f;
            this.yaw += (this.targetYaw - this.yaw) * lerpFactor;
            this.pitch += (this.targetPitch - this.pitch) * lerpFactor;

            double elapsedSeconds = (System.nanoTime() - this.startTimeNanos) / 1_000_000_000.0;
            float capeFlap = 7.0f + (float) Math.sin(elapsedSeconds * 1.4) * 2.5f;

            this.renderState.entityType = EntityTypes.PLAYER;
            this.renderState.skin = skin;
            this.renderState.pose = Pose.STANDING;
            this.renderState.boundingBoxWidth = 0.6f;
            this.renderState.boundingBoxHeight = 1.8f;
            this.renderState.eyeHeight = 1.62f;
            this.renderState.scale = 1.0f;
            this.renderState.ageScale = 1.0f;
            this.renderState.lightCoords = LightCoordsUtil.FULL_BRIGHT;
            this.renderState.outlineColor = 0;
            this.renderState.shadowRadius = 0.0f;
            this.renderState.isInvisible = false;
            this.renderState.isInvisibleToPlayer = false;
            this.renderState.isCrouching = false;
            this.renderState.isFallFlying = false;
            this.renderState.isVisuallySwimming = false;
            this.renderState.isPassenger = false;
            this.renderState.isUsingItem = false;
            this.renderState.isBaby = false;
            this.renderState.isUpsideDown = false;
            this.renderState.isSpectator = false;
            this.renderState.bodyRot = this.yaw;
            this.renderState.yRot = 0.0f;
            this.renderState.xRot = 0.0f;
            this.renderState.walkAnimationPos = 0.0f;
            this.renderState.walkAnimationSpeed = 0.0f;
            this.renderState.capeFlap = capeFlap;
            this.renderState.capeLean = 0.0f;
            this.renderState.capeLean2 = 0.0f;
            this.renderState.showCape = this.forceShowCape || this.options.isModelPartEnabled(PlayerModelPart.CAPE);
            this.renderState.showJacket = this.options.isModelPartEnabled(PlayerModelPart.JACKET);
            this.renderState.showLeftSleeve = this.options.isModelPartEnabled(PlayerModelPart.LEFT_SLEEVE);
            this.renderState.showRightSleeve = this.options.isModelPartEnabled(PlayerModelPart.RIGHT_SLEEVE);
            this.renderState.showLeftPants = this.options.isModelPartEnabled(PlayerModelPart.LEFT_PANTS_LEG);
            this.renderState.showRightPants = this.options.isModelPartEnabled(PlayerModelPart.RIGHT_PANTS_LEG);
            this.renderState.showHat = this.options.isModelPartEnabled(PlayerModelPart.HAT);
            this.renderState.mainArm = this.options.mainHand().get();
            this.renderState.attackArm = this.renderState.mainArm != null ? this.renderState.mainArm : HumanoidArm.RIGHT;
            this.renderState.leftArmPose = HumanoidModel.ArmPose.EMPTY;
            this.renderState.rightArmPose = HumanoidModel.ArmPose.EMPTY;
            this.renderState.headEquipment = ItemStack.EMPTY;
            this.renderState.chestEquipment = ItemStack.EMPTY;
            this.renderState.legsEquipment = ItemStack.EMPTY;
            this.renderState.feetEquipment = ItemStack.EMPTY;
            this.renderState.leftHandItemStack = ItemStack.EMPTY;
            this.renderState.rightHandItemStack = ItemStack.EMPTY;

            float modelScale = Math.min(w * 0.44f, (h - 22) * 0.43f);
            float pitchRad = this.pitch * ((float) Math.PI / 180.0f);
            Quaternionf rotation = new Quaternionf().rotateZ((float) Math.PI);
            Quaternionf cameraAngle = new Quaternionf().rotateX(pitchRad);
            rotation.mul(cameraAngle);
            Vector3f translation = new Vector3f(0.0f, this.renderState.boundingBoxHeight * 0.5f + 0.04f, 0.0f);

            graphics.entity(
                    this.renderState,
                    modelScale,
                    translation,
                    rotation,
                    cameraAngle,
                    x + 2,
                    y + 2,
                    x + w - 2,
                    y + h - 14
            );
        }

        graphics.centeredText(Minecraft.getInstance().font, this.dragHint, x + w / 2, y + h - 12, COLOR_HINT);
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dragX, double dragY) {
        this.yaw += (float) dragX * DRAG_SENSITIVITY;
        this.targetYaw = this.yaw;
        this.pitch = Mth.clamp(this.pitch - (float) dragY * 1.1f, -MAX_PITCH, MAX_PITCH);
        this.targetPitch = this.pitch;
    }

    @Override
    public void playDownSound(SoundManager soundManager) {
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
    }

    @Override
    public ComponentPath nextFocusPath(FocusNavigationEvent event) {
        return null;
    }

    private static float nearestAngle(float current, float target) {
        float delta = Mth.wrapDegrees(target - current);
        return current + delta;
    }
}
