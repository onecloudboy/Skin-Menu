package com.skinmenu.gui;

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
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.equipment.EquipmentAssets;
import net.minecraft.world.item.equipment.Equippable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class SkinPreviewWidget extends AbstractWidget {
    public static final float FRONT_YAW = 165.0f;
    public static final float BACK_YAW = 15.0f;
    private static final float DEFAULT_PITCH = -6.0f;
    private static final float MAX_PITCH = 82.0f;
    private static final float DRAG_SENSITIVITY = 1.4f;
    private static final float MAX_DT = 0.05f;
    private static final float ANGLE_SMOOTH_RATE = 12.0f;
    private static final float HEAD_SMOOTH_RATE = 10.0f;
    private static final float WALK_BLEND_RATE = 8.0f;
    private static final float WALK_TICKS_PER_SECOND = 20.0f;
    private static final float WALK_SPEED_SCALE = 0.6f;
    private static final float WALK_ANIM_SPEED = 0.863f;
    private static final float WALK_CAPE_LEAN = 65.0f;
    private static final float WALK_CAPE_BOUNCE = 3.2f;
    private static final float INERTIA_DAMPING = 6.0f;
    private static final float MAX_VELOCITY = 720.0f;
    private static final float VELOCITY_EMA_ALPHA = 0.45f;
    private static final float STOP_VELOCITY_THRESHOLD = 1.0f;
    private static final long RELEASE_STALE_NANOS = 80_000_000L;
    private static final float MAX_HEAD_YAW = 22.0f;
    private static final float MAX_HEAD_PITCH = 14.0f;
    private static final float ELYTRA_REST_ROT_X = 0.2617994f;
    private static final float ELYTRA_REST_ROT_Z = -0.2617994f;
    private static final int COLOR_BG = 0x66000000;
    private static final int COLOR_BORDER = 0x80A0A0A0;

    public static final class State {
        private float yaw = FRONT_YAW;
        private float targetYaw = FRONT_YAW;
        private float pitch = DEFAULT_PITCH;
        private float targetPitch = DEFAULT_PITCH;
        private float yawVelocity;
        private float pitchVelocity;
        private boolean walking;
        private boolean showElytra;
        private float headYaw;
        private float headPitch;
        private float walkBlend;
        private float walkAnimationPos;
        private final long startTimeNanos = System.nanoTime();
        private long lastFrameNanos;
        private ItemStack previewElytra;
        private boolean previewElytraBound;
    }

    private final Options options;
    private final State state;
    private final Supplier<PlayerSkin> skinSupplier;
    private final BooleanSupplier elytraOnlyCapeSupplier;
    private final AvatarRenderState renderState = new AvatarRenderState();
    private final Quaternionf rotation = new Quaternionf();
    private final Quaternionf cameraAngle = new Quaternionf();
    private final Vector3f centerScratch = new Vector3f();
    private final Vector3f translation = new Vector3f();

    private boolean forceShowCape;
    private int blockedTopRightW;
    private int blockedTopRightH;
    private boolean dragging;
    private boolean ignoreCurrentDrag;
    private long lastDragTimeNanos;

    public SkinPreviewWidget(
            int x,
            int y,
            int width,
            int height,
            Options options,
            State state,
            Supplier<PlayerSkin> skinSupplier,
            BooleanSupplier elytraOnlyCapeSupplier
    ) {
        super(x, y, width, height, Component.empty());
        this.options = options;
        this.state = state;
        this.skinSupplier = skinSupplier;
        this.elytraOnlyCapeSupplier = elytraOnlyCapeSupplier;
        initRenderState();
    }

    private void initRenderState() {
        this.renderState.entityType = EntityTypes.PLAYER;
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
        this.renderState.capeLean2 = 0.0f;
        this.renderState.elytraRotY = 0.0f;
        this.renderState.leftArmPose = HumanoidModel.ArmPose.EMPTY;
        this.renderState.rightArmPose = HumanoidModel.ArmPose.EMPTY;
        this.renderState.headEquipment = ItemStack.EMPTY;
        this.renderState.legsEquipment = ItemStack.EMPTY;
        this.renderState.feetEquipment = ItemStack.EMPTY;
        this.renderState.leftHandItemStack = ItemStack.EMPTY;
        this.renderState.rightHandItemStack = ItemStack.EMPTY;
    }

    public void setBlockedTopRight(int width, int height) {
        this.blockedTopRightW = Math.max(0, width);
        this.blockedTopRightH = Math.max(0, height);
    }

    public void faceFront() {
        this.state.yawVelocity = 0.0f;
        this.state.pitchVelocity = 0.0f;
        this.state.targetYaw = nearestAngle(this.state.yaw, FRONT_YAW);
        this.state.targetPitch = DEFAULT_PITCH;
    }

    public void faceBack() {
        this.state.yawVelocity = 0.0f;
        this.state.pitchVelocity = 0.0f;
        this.state.targetYaw = nearestAngle(this.state.yaw, BACK_YAW);
        this.state.targetPitch = DEFAULT_PITCH;
    }

    public void flip() {
        this.state.yawVelocity = 0.0f;
        this.state.pitchVelocity = 0.0f;
        this.state.targetYaw += 180.0f;
    }

    public boolean isWalking() {
        return this.state.walking;
    }

    public void toggleWalking() {
        this.state.walking = !this.state.walking;
    }

    public boolean isShowElytra() {
        return this.state.showElytra;
    }

    public void toggleShowElytra() {
        this.state.showElytra = !this.state.showElytra;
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
        if (skin == null) {
            return;
        }

        long now = System.nanoTime();
        float dt = 0.0f;
        if (this.state.lastFrameNanos != 0L) {
            dt = Mth.clamp((now - this.state.lastFrameNanos) / 1_000_000_000.0f, 0.0f, MAX_DT);
        }
        this.state.lastFrameNanos = now;

        updateRotation(dt);
        updateAnimation(dt);

        float modelScale = Math.min((w - 8) * 0.48f, (h - 10) * 0.46f);
        updateHeadTracking(dt, x, y, w, h, modelScale, mouseX, mouseY);

        double elapsedSeconds = (now - this.state.startTimeNanos) / 1_000_000_000.0;
        float idleFlap = 7.0f + (float) Math.sin(elapsedSeconds * 1.4) * 2.5f;
        float walkFlap = (float) Math.sin(this.state.walkAnimationPos * 0.6662f * 2.0f) * WALK_CAPE_BOUNCE;
        float capeFlap = Mth.lerp(this.state.walkBlend, idleFlap, walkFlap);
        float capeLean = WALK_CAPE_LEAN * this.state.walkBlend;

        boolean showElytra = this.state.showElytra;
        ItemStack chestEquipment = showElytra ? getPreviewElytra() : ItemStack.EMPTY;

        this.renderState.skin = skin;
        this.renderState.bodyRot = this.state.yaw;
        this.renderState.yRot = this.state.headYaw;
        this.renderState.xRot = this.state.headPitch;
        this.renderState.walkAnimationPos = this.state.walkAnimationPos;
        this.renderState.walkAnimationSpeed = WALK_ANIM_SPEED * this.state.walkBlend;
        this.renderState.capeFlap = capeFlap;
        this.renderState.capeLean = capeLean;
        this.renderState.elytraRotX = showElytra ? ELYTRA_REST_ROT_X : 0.0f;
        this.renderState.elytraRotZ = showElytra ? ELYTRA_REST_ROT_Z : 0.0f;
        this.renderState.showCape = this.forceShowCape
                || (showElytra && this.elytraOnlyCapeSupplier.getAsBoolean())
                || this.options.isModelPartEnabled(PlayerModelPart.CAPE);
        this.renderState.showJacket = this.options.isModelPartEnabled(PlayerModelPart.JACKET);
        this.renderState.showLeftSleeve = this.options.isModelPartEnabled(PlayerModelPart.LEFT_SLEEVE);
        this.renderState.showRightSleeve = this.options.isModelPartEnabled(PlayerModelPart.RIGHT_SLEEVE);
        this.renderState.showLeftPants = this.options.isModelPartEnabled(PlayerModelPart.LEFT_PANTS_LEG);
        this.renderState.showRightPants = this.options.isModelPartEnabled(PlayerModelPart.RIGHT_PANTS_LEG);
        this.renderState.showHat = this.options.isModelPartEnabled(PlayerModelPart.HAT);
        this.renderState.mainArm = this.options.mainHand().get();
        this.renderState.attackArm = this.renderState.mainArm != null ? this.renderState.mainArm : HumanoidArm.RIGHT;
        this.renderState.chestEquipment = chestEquipment;

        float pitchRad = this.state.pitch * ((float) Math.PI / 180.0f);
        this.rotation.identity().rotateZ((float) Math.PI);
        this.cameraAngle.identity().rotateX(pitchRad);
        this.rotation.mul(this.cameraAngle);
        // GuiEntityRenderer applies translation before rotation around the entity's feet origin (0, 0, 0).
        // Offset by the rotated half-height so pitching pivots around the character's center.
        float halfHeight = this.renderState.boundingBoxHeight * 0.5f;
        this.centerScratch.set(0.0f, halfHeight, 0.0f);
        this.rotation.transform(this.centerScratch);
        this.translation.set(-this.centerScratch.x, 0.02f - this.centerScratch.y, -this.centerScratch.z);

        graphics.entity(
                this.renderState,
                modelScale,
                this.translation,
                this.rotation,
                this.cameraAngle,
                x + 2,
                y + 2,
                x + w - 2,
                y + h - 2
        );
    }

    private void updateRotation(float dt) {
        if (this.dragging || dt <= 0.0f) {
            return;
        }

        boolean coasting = Math.abs(this.state.yawVelocity) >= STOP_VELOCITY_THRESHOLD
                || Math.abs(this.state.pitchVelocity) >= STOP_VELOCITY_THRESHOLD;
        if (coasting) {
            this.state.yaw += this.state.yawVelocity * dt;
            float nextPitch = this.state.pitch + this.state.pitchVelocity * dt;
            if (nextPitch >= MAX_PITCH || nextPitch <= -MAX_PITCH) {
                nextPitch = Mth.clamp(nextPitch, -MAX_PITCH, MAX_PITCH);
                this.state.pitchVelocity = 0.0f;
            }
            this.state.pitch = nextPitch;
            this.state.targetYaw = this.state.yaw;
            this.state.targetPitch = this.state.pitch;

            float decay = (float) Math.exp(-INERTIA_DAMPING * dt);
            this.state.yawVelocity *= decay;
            this.state.pitchVelocity *= decay;
            if (Math.abs(this.state.yawVelocity) < STOP_VELOCITY_THRESHOLD) {
                this.state.yawVelocity = 0.0f;
            }
            if (Math.abs(this.state.pitchVelocity) < STOP_VELOCITY_THRESHOLD) {
                this.state.pitchVelocity = 0.0f;
            }
            return;
        }

        float yawDiff = this.state.targetYaw - this.state.yaw;
        float pitchDiff = this.state.targetPitch - this.state.pitch;

        float smoothFactor = 1.0f - (float) Math.exp(-ANGLE_SMOOTH_RATE * dt);
        this.state.yaw += yawDiff * smoothFactor;
        this.state.pitch += pitchDiff * smoothFactor;
        if (Math.abs(this.state.targetYaw - this.state.yaw) < 0.05f) {
            this.state.yaw = this.state.targetYaw;
        }
        if (Math.abs(this.state.targetPitch - this.state.pitch) < 0.05f) {
            this.state.pitch = this.state.targetPitch;
        }
    }

    private void updateAnimation(float dt) {
        if (dt <= 0.0f) {
            return;
        }
        float targetBlend = this.state.walking ? 1.0f : 0.0f;
        float blendFactor = 1.0f - (float) Math.exp(-WALK_BLEND_RATE * dt);
        this.state.walkBlend += (targetBlend - this.state.walkBlend) * blendFactor;
        if (Math.abs(targetBlend - this.state.walkBlend) < 0.002f) {
            this.state.walkBlend = targetBlend;
        }
        if (this.state.walkBlend > 0.001f) {
            // Vanilla WalkAnimationState integrates walkAnimationSpeed once per tick (20 TPS).
            this.state.walkAnimationPos += dt * WALK_TICKS_PER_SECOND * WALK_SPEED_SCALE * (WALK_ANIM_SPEED * this.state.walkBlend);
        }
    }

    private void updateHeadTracking(float dt, int x, int y, int w, int h, float modelScale, int mouseX, int mouseY) {
        float targetYaw = 0.0f;
        float targetPitch = 0.0f;

        if (!this.dragging && mouseX >= 0 && mouseY >= 0) {
            float centerX = x + w * 0.5f;
            float headY = y + h * 0.5f - 1.8f * 0.34f * modelScale;
            float frontWeight = Mth.clamp(
                    (float) Math.cos(Math.toRadians(Mth.wrapDegrees(this.state.yaw - 180.0f))),
                    0.0f,
                    1.0f
            );
            float dx = (float) Math.atan((centerX - mouseX) / 40.0f);
            float dy = (float) Math.atan((headY - mouseY) / 40.0f);
            targetYaw = Mth.clamp(dx * MAX_HEAD_YAW, -MAX_HEAD_YAW, MAX_HEAD_YAW) * frontWeight;
            targetPitch = Mth.clamp(-dy * MAX_HEAD_PITCH, -MAX_HEAD_PITCH, MAX_HEAD_PITCH) * frontWeight;
        }

        if (dt > 0.0f) {
            float smooth = 1.0f - (float) Math.exp(-HEAD_SMOOTH_RATE * dt);
            this.state.headYaw += (targetYaw - this.state.headYaw) * smooth;
            this.state.headPitch += (targetPitch - this.state.headPitch) * smooth;
            if (Math.abs(targetYaw - this.state.headYaw) < 0.05f) {
                this.state.headYaw = targetYaw;
            }
            if (Math.abs(targetPitch - this.state.headPitch) < 0.05f) {
                this.state.headPitch = targetPitch;
            }
        }
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        if (!super.isMouseOver(mouseX, mouseY)) {
            return false;
        }
        if (this.blockedTopRightW > 0 && this.blockedTopRightH > 0) {
            int blockX = getX() + getWidth() - this.blockedTopRightW;
            int blockY = getY() + this.blockedTopRightH;
            if (mouseX >= blockX && mouseY < blockY) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void onClick(MouseButtonEvent event, boolean isDoubleClick) {
        this.state.yawVelocity = 0.0f;
        this.state.pitchVelocity = 0.0f;
        this.lastDragTimeNanos = 0L;
        if (isDoubleClick) {
            this.dragging = false;
            this.ignoreCurrentDrag = true;
            faceFront();
        } else {
            this.dragging = true;
            this.ignoreCurrentDrag = false;
        }
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double dragX, double dragY) {
        if (this.ignoreCurrentDrag) {
            return;
        }
        this.dragging = true;
        float deltaYaw = (float) dragX * DRAG_SENSITIVITY;
        float deltaPitch = -(float) dragY * DRAG_SENSITIVITY;
        this.state.yaw += deltaYaw;
        this.state.targetYaw = this.state.yaw;
        float nextPitch = Mth.clamp(this.state.pitch + deltaPitch, -MAX_PITCH, MAX_PITCH);
        float actualDeltaPitch = nextPitch - this.state.pitch;
        this.state.pitch = nextPitch;
        this.state.targetPitch = nextPitch;

        long now = System.nanoTime();
        if (this.lastDragTimeNanos != 0L) {
            float dragDt = Mth.clamp((now - this.lastDragTimeNanos) / 1_000_000_000.0f, 0.004f, MAX_DT);
            float instYawVel = Mth.clamp(deltaYaw / dragDt, -MAX_VELOCITY, MAX_VELOCITY);
            float instPitchVel = Mth.clamp(actualDeltaPitch / dragDt, -MAX_VELOCITY, MAX_VELOCITY);
            this.state.yawVelocity = Mth.lerp(VELOCITY_EMA_ALPHA, this.state.yawVelocity, instYawVel);
            this.state.pitchVelocity = Mth.lerp(VELOCITY_EMA_ALPHA, this.state.pitchVelocity, instPitchVel);
        }
        this.lastDragTimeNanos = now;
    }

    @Override
    public void onRelease(MouseButtonEvent event) {
        this.dragging = false;
        this.ignoreCurrentDrag = false;
        if (this.lastDragTimeNanos == 0L || (System.nanoTime() - this.lastDragTimeNanos) > RELEASE_STALE_NANOS) {
            this.state.yawVelocity = 0.0f;
            this.state.pitchVelocity = 0.0f;
        }
        this.lastDragTimeNanos = 0L;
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

    private ItemStack getPreviewElytra() {
        boolean bound = Items.ELYTRA.builtInRegistryHolder().areComponentsBound();
        if (this.state.previewElytra == null || bound != this.state.previewElytraBound) {
            if (bound) {
                this.state.previewElytra = new ItemStack(Items.ELYTRA);
                this.state.previewElytraBound = true;
            } else {
                // On the main menu before joining a world, Items.ELYTRA components are not bound yet.
                Equippable equippable = Equippable.builder(EquipmentSlot.CHEST)
                        .setEquipSound(SoundEvents.ARMOR_EQUIP_ELYTRA)
                        .setAsset(EquipmentAssets.ELYTRA)
                        .setDamageOnHurt(false)
                        .build();
                DataComponentMap components = DataComponentMap.builder()
                        .set(DataComponents.EQUIPPABLE, equippable)
                        .set(DataComponents.GLIDER, Unit.INSTANCE)
                        .build();
                this.state.previewElytra = new ItemStack(new Holder.Direct<>(Items.ELYTRA, components), 1);
                this.state.previewElytraBound = false;
            }
        }
        return this.state.previewElytra;
    }

    private static float nearestAngle(float current, float target) {
        float delta = Mth.wrapDegrees(target - current);
        return current + delta;
    }
}
