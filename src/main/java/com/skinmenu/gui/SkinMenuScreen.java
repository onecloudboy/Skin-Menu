package com.skinmenu.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import com.skinmenu.SkinMenuClient;
import com.skinmenu.api.MinecraftServicesClient;
import com.skinmenu.api.ProfileData;
import com.skinmenu.api.ProfileData.CapeInfo;
import com.skinmenu.api.ProfileData.SkinInfo;
import com.skinmenu.storage.CachedSkinEntry;
import com.skinmenu.storage.SkinCache;
import com.skinmenu.storage.SkinEntry;
import com.skinmenu.texture.LocalSkinManager;
import com.skinmenu.texture.SkinImageUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.SkinCustomizationScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.core.ClientAsset;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class SkinMenuScreen extends SkinCustomizationScreen {
    private enum Tab {
        SKIN,
        CAPE,
        PARTS
    }

    private enum OptionKind {
        SAVED,
        CACHED
    }

    private record SkinOption(
            String id,
            String name,
            String variant,
            OptionKind kind,
            SkinEntry savedEntry,
            CachedSkinEntry cachedEntry,
            boolean isCurrent
    ) {
        boolean isSlim() {
            return "slim".equalsIgnoreCase(variant);
        }

        String badgeText() {
            if (kind == OptionKind.CACHED) {
                return Component.translatable("skinmenu.skin.badge.cached").getString();
            }
            return Component.translatable(isSlim() ? "skinmenu.skin.model.slim" : "skinmenu.skin.model.classic").getString();
        }
    }

    private record PendingUpload(String key, String kind, NativeImage image, Consumer<Identifier> onRegistered) {
    }

    private record DecodedSkinPayload(NativeImage image, String hash) {
    }

    private static final String CURRENT_SKIN_ID = "__current__";
    private static final String NO_CAPE_ID = "__none__";
    private static final Component OPTION_ON_GREEN = CommonComponents.OPTION_ON.copy().withStyle(ChatFormatting.GREEN);
    private static final Component OPTION_OFF_RED = CommonComponents.OPTION_OFF.copy().withStyle(ChatFormatting.RED);

    private static final int COLOR_WHITE = 0xFFFFFFFF;
    private static final int COLOR_LABEL = 0xFFE0E0E0;
    private static final int COLOR_MUTED = 0xFFA0A0A0;
    private static final int COLOR_SUCCESS = 0xFF55FF55;
    private static final int COLOR_WARNING = 0xFFFFFF55;
    private static final int COLOR_ERROR = 0xFFFF5555;
    private static final int COLOR_PANEL_BG = 0x66000000;
    private static final int COLOR_PANEL_BORDER = 0x80A0A0A0;
    private static final int COLOR_ROW_BG = 0x55000000;
    private static final int COLOR_ROW_HOVER = 0x77333333;
    private static final int COLOR_ROW_SELECTED = 0x88333333;
    private static final int COLOR_SCROLLBAR_TRACK = 0x66000000;
    private static final int COLOR_SCROLLBAR_THUMB = 0xFFC0C0C0;

    private static final int SKIN_ROW_HEIGHT = 28;
    private static final int CAPE_ROW_HEIGHT = 36;
    private static final int ROW_GAP = 2;
    private static final int BUTTON_HEIGHT = 20;
    private static final int BUTTON_GAP = 4;
    private static final int PREVIEW_ICON_BUTTON_SIZE = 18;
    private static final int PREVIEW_ICON_BUTTON_GAP = 2;
    private static final int PREVIEW_ICON_BUTTON_PAD = 4;
    private static final int FOOTER_HEIGHT = 33;
    private static final int MAX_TEXTURE_UPLOADS_PER_FRAME = 2;
    private static final int MAX_SKIN_NAME_LENGTH = 48;
    private static final double DRAG_THRESHOLD_PX = 4.0;
    private static final int DRAG_SCROLL_EDGE_PX = 16;
    private static final double DRAG_SCROLL_SPEED_PX_PER_SEC = 120.0;
    private static final long STATUS_TRANSIENT_NANOS = 3_500_000_000L;
    private static final long STATUS_FADE_NANOS = 400_000_000L;

    private static final AtomicBoolean FILE_DIALOG_OPEN = new AtomicBoolean(false);
    private final Map<String, Identifier> skinTextureIds = new HashMap<>();
    private final Map<String, Identifier> capeTextureIds = new HashMap<>();
    private final Set<String> pendingTextureLoads = new HashSet<>();
    private final Set<String> failedTextureLoads = new HashSet<>();
    private final Set<String> pendingRemoteSlotIds = new HashSet<>();
    private final Set<String> failedRemoteSlotIds = new HashSet<>();
    private final Set<String> loadingCapeIds = new HashSet<>();
    private final Deque<PendingUpload> pendingUploads = new ArrayDeque<>();

    private Tab activeTab = Tab.SKIN;
    private ProfileData profileData;
    private PlayerSkin cachedAccountSkin;
    private boolean accountSkinLoading;
    private boolean profileLoading;
    private boolean profileLoadedOnce;
    private volatile boolean sessionOffline;
    private boolean busy;
    private boolean closed;
    private boolean overlayResize;

    private String selectedSkinId = CURRENT_SKIN_ID;
    private String selectedCapeId = NO_CAPE_ID;
    private String renamingSkinId;
    private EditBox renameBox;
    private String pendingDragSkinId;
    private double dragPressMouseY;
    private boolean dragPressWasSelected;
    private boolean dragPressOnName;
    private boolean dragReordering;
    private int dragInsertGap = -1;
    private long dragLastFrameNanos;
    private String activeAccountSkinUrl;
    private String cachedActiveSkinUrlForKey;
    private String cachedActiveSkinKey;
    private String activeAccountSkinHash;
    private String activeMatchedSkinId;
    private String pendingCurrentSkinId;
    private List<SkinEntry> savedSkins = List.of();
    private List<CachedSkinEntry> cachedSkins = List.of();
    private List<SkinOption> skinOptions = List.of();
    private int skinOptionsRevision;
    private int cachedSelectedOptionRevision = -1;
    private String cachedSelectedOptionId;
    private SkinOption cachedSelectedOption;
    private Identifier cachedPreviewBodyId;
    private ClientAsset.Texture cachedPreviewBaseBody;
    private Identifier cachedPreviewCapeId;
    private ClientAsset.Texture cachedPreviewBaseCape;
    private ClientAsset.Texture cachedPreviewElytra;
    private PlayerModelType cachedPreviewModel;
    private PlayerSkin cachedPreviewSkin;
    private List<CapeInfo> ownedCapes = List.of();

    private double skinScrollOffset;
    private double capeScrollOffset;

    private Component statusMessage = Component.empty();
    private int statusColor = COLOR_LABEL;
    private long statusSetAtNanos;
    private long statusDurationNanos;
    private String cachedStatusText;
    private int cachedStatusMaxW = -1;
    private String cachedStatusLine1 = "";
    private String cachedStatusLine2;
    private boolean cachedStatusTruncated;
    private int cachedStatusBoxW;

    private final SkinPreviewWidget.State previewState = new SkinPreviewWidget.State();

    private int leftX;
    private int previewW;
    private int rightX;
    private int rightW;
    private int contentTop;
    private int contentBottom;
    private int panelTop;
    private int listX;
    private int listY;
    private int listW;
    private int listH;
    private int optionsInnerX;
    private int optionsInnerW;
    private int partsHeaderY;
    private int optionsDividerY;
    private int capeSectionHeaderY;
    private int doneX;
    private int doneY;
    private int doneW;
    private int accountBoxX;
    private int accountBoxY;
    private int accountBoxW;

    private SkinPreviewWidget previewWidget;
    private final List<PreviewIconButton> previewOverlayButtons = new ArrayList<>();
    private PreviewIconButton animationButton;
    private PreviewIconButton elytraButton;
    private Button skinTabButton;
    private Button capeTabButton;
    private Button partsTabButton;
    private Button importButton;
    private Button modelButton;
    private Button deleteButton;
    private Button applySkinButton;
    private Button folderButton;
    private Button applyCapeButton;
    private PreviewIconButton refreshButton;
    private CycleButton<Boolean> capePartButton;

    public SkinMenuScreen(Screen lastScreen, Options options) {
        super(lastScreen, options);
        PreviewIcons.ensureLoaded();
        this.profileData = SkinMenuClient.lastProfile();
        this.activeAccountSkinUrl = SkinMenuClient.activeAccountSkinUrl();
        if (this.profileData != null) {
            this.ownedCapes = this.profileData.capes();
            CapeInfo activeCape = this.profileData.activeCape();
            this.selectedCapeId = activeCape != null ? activeCape.id() : NO_CAPE_ID;
        }
    }

    @Override
    protected void addOptions() {
        // Handled by SkinMenuScreen's tabbed layout inside init().
    }

    void resizeForOverlay(int width, int height) {
        boolean wasClosed = this.closed;
        this.overlayResize = true;
        try {
            this.width = width;
            this.height = height;
            init();
        } finally {
            this.overlayResize = false;
            this.closed = wasClosed;
        }
    }

    @Override
    protected void init() {
        if (!this.overlayResize) {
            this.closed = false;
        }
        cancelRename();
        cancelSkinDrag();
        clearWidgets();
        this.previewOverlayButtons.clear();
        this.animationButton = null;
        this.elytraButton = null;
        this.importButton = null;
        this.modelButton = null;
        this.deleteButton = null;
        this.applySkinButton = null;
        this.folderButton = null;
        this.applyCapeButton = null;
        this.refreshButton = null;
        this.capePartButton = null;

        this.savedSkins = SkinMenuClient.library().getEntries();
        this.cachedSkins = SkinMenuClient.cache().getEntries();
        rebuildSkinOptions();

        computeLayout();

        // Left column: full-height 3D player preview + compact icon buttons inside top-right corner
        int previewH = Math.max(80, this.contentBottom - this.contentTop);
        int iconSize = PREVIEW_ICON_BUTTON_SIZE;
        int iconGap = PREVIEW_ICON_BUTTON_GAP;
        int toolbarW = iconSize * 3 + iconGap * 2;
        int toolbarX = this.leftX + this.previewW - PREVIEW_ICON_BUTTON_PAD - toolbarW;
        int toolbarY = this.contentTop + PREVIEW_ICON_BUTTON_PAD;

        // Add overlay buttons before previewWidget so hit-testing hits them first (never drags/resets preview).
        // They are rendered after super.extractRenderState on the next stratum so they stay above the 3D model.
        PreviewIconButton flipButton = addWidget(new PreviewIconButton(
                toolbarX,
                toolbarY,
                iconSize,
                Component.translatable("skinmenu.preview.flip"),
                () -> this.previewWidget.flip()
        ));
        flipButton.setTooltip(Tooltip.create(Component.translatable("skinmenu.preview.flip.tooltip")));
        flipButton.setIcon(PreviewIcons.flipIcon(), 12, 12, COLOR_WHITE);

        this.animationButton = addWidget(new PreviewIconButton(
                toolbarX + iconSize + iconGap,
                toolbarY,
                iconSize,
                Component.translatable("skinmenu.preview.animation"),
                () -> {
                    this.previewWidget.toggleWalking();
                    updatePreviewControlStates();
                }
        ));

        this.elytraButton = addWidget(new PreviewIconButton(
                toolbarX + (iconSize + iconGap) * 2,
                toolbarY,
                iconSize,
                Component.translatable("skinmenu.preview.elytra"),
                () -> {
                    this.previewWidget.toggleShowElytra();
                    updatePreviewControlStates();
                }
        ));
        this.elytraButton.setTooltip(Tooltip.create(Component.translatable("skinmenu.preview.elytra.tooltip")));

        this.previewOverlayButtons.add(flipButton);
        this.previewOverlayButtons.add(this.animationButton);
        this.previewOverlayButtons.add(this.elytraButton);

        this.previewWidget = addRenderableWidget(new SkinPreviewWidget(
                this.leftX,
                this.contentTop,
                this.previewW,
                previewH,
                this.options,
                this.previewState,
                this::buildPreviewSkin,
                () -> SkinMenuClient.settings().elytraOnlyCape()
        ));
        this.previewWidget.setBlockedTopRight(
                toolbarW + PREVIEW_ICON_BUTTON_PAD + 2,
                iconSize + PREVIEW_ICON_BUTTON_PAD + 2
        );
        this.previewWidget.setForceShowCape(this.activeTab == Tab.CAPE);
        updatePreviewControlStates();

        // Right column: Top tabs
        int tabGap = 4;
        int tabW = (this.rightW - tabGap * 2) / 3;
        int lastTabW = this.rightW - (tabW + tabGap) * 2;
        this.skinTabButton = addRenderableWidget(Button.builder(Component.translatable("skinmenu.tab.skin"), btn -> switchTab(Tab.SKIN))
                .bounds(this.rightX, this.contentTop, tabW, 20)
                .build());
        this.capeTabButton = addRenderableWidget(Button.builder(Component.translatable("skinmenu.tab.cape"), btn -> switchTab(Tab.CAPE))
                .bounds(this.rightX + tabW + tabGap, this.contentTop, tabW, 20)
                .build());
        this.partsTabButton = addRenderableWidget(Button.builder(Component.translatable("skinmenu.tab.parts"), btn -> switchTab(Tab.PARTS))
                .bounds(this.rightX + (tabW + tabGap) * 2, this.contentTop, lastTabW, 20)
                .build());

        switch (this.activeTab) {
            case SKIN -> initSkinTabControls();
            case CAPE -> initCapeTabControls();
            case PARTS -> initPartsTabControls();
        }

        this.doneW = Math.min(200, Math.max(88, this.width / 3));
        this.doneX = (this.width - this.doneW) / 2;
        this.doneY = this.height - 26;
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, btn -> onClose())
                .bounds(this.doneX, this.doneY, this.doneW, BUTTON_HEIGHT)
                .build());

        this.accountBoxY = this.doneY;
        this.refreshButton = addRenderableWidget(new PreviewIconButton(
                this.width - 12 - BUTTON_HEIGHT,
                this.accountBoxY,
                BUTTON_HEIGHT,
                Component.translatable("skinmenu.account.refresh"),
                () -> loadProfile(true)
        ));
        this.refreshButton.setIcon(PreviewIcons.flipIcon(), 12, 12, COLOR_WHITE);
        this.refreshButton.setTooltip(Tooltip.create(Component.translatable("skinmenu.account.refresh.tooltip")));
        updateFooterLayout();

        updateButtonStates();
        if (this.overlayResize) {
            return;
        }
        preloadSavedSkinTextures();
        ensureSelectedTextureLoaded();
        if (this.profileData != null) {
            preloadRemoteTextures(this.profileData);
        }
        loadLocalAccountSkin();

        if (!this.profileLoadedOnce && !this.profileLoading) {
            this.profileLoadedOnce = true;
            if (SkinMenuClient.services().hasValidToken()) {
                this.sessionOffline = false;
                loadProfile(false);
            } else {
                this.sessionOffline = true;
                setStatus(Component.translatable("skinmenu.status.offline"), COLOR_WARNING);
                updateButtonStates();
            }
        }
    }

    private void computeLayout() {
        int outerW = Math.min(this.width - 24, 540);
        this.leftX = (this.width - outerW) / 2;
        this.contentTop = 36;
        this.contentBottom = this.height - 40;
        this.previewW = Math.max(112, Math.min(168, (int) (outerW * 0.34f)));
        int colGap = 10;
        this.rightX = this.leftX + this.previewW + colGap;
        this.rightW = outerW - this.previewW - colGap;
        this.panelTop = this.contentTop + BUTTON_HEIGHT + BUTTON_GAP;
        this.listX = this.rightX;
        this.listY = this.panelTop;
        this.listW = this.rightW;
        if (this.activeTab == Tab.SKIN) {
            int skinControlsH = BUTTON_HEIGHT * 2 + BUTTON_GAP * 2;
            this.listH = Math.max(0, (this.contentBottom - skinControlsH) - this.panelTop);
        } else if (this.activeTab == Tab.CAPE) {
            int capeControlsH = BUTTON_HEIGHT + BUTTON_GAP;
            this.listH = Math.max(0, (this.contentBottom - capeControlsH) - this.panelTop);
        } else {
            this.listH = Math.max(0, this.contentBottom - this.panelTop);
        }
    }

    private void initSkinTabControls() {
        int gap = BUTTON_GAP;
        int row2Y = this.contentBottom - BUTTON_HEIGHT;
        int row1Y = row2Y - gap - BUTTON_HEIGHT;

        int row1LeftW = (this.rightW - gap) / 2;
        int row1RightW = this.rightW - row1LeftW - gap;

        this.applySkinButton = addRenderableWidget(Button.builder(Component.empty(), btn -> applySelectedSkin())
                .bounds(this.rightX, row1Y, row1LeftW, BUTTON_HEIGHT)
                .build());
        this.importButton = addRenderableWidget(Button.builder(Component.translatable("skinmenu.skin.import"), btn -> openImportPopup())
                .bounds(this.rightX + row1LeftW + gap, row1Y, row1RightW, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("skinmenu.skin.import.tooltip")))
                .build());

        int colW = (this.rightW - gap * 2) / 3;
        int lastColW = this.rightW - (colW + gap) * 2;

        this.modelButton = addRenderableWidget(Button.builder(Component.empty(), btn -> toggleSelectedModel())
                .bounds(this.rightX, row2Y, colW, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("skinmenu.skin.model.tooltip")))
                .build());
        this.folderButton = addRenderableWidget(Button.builder(Component.translatable("skinmenu.skin.folder"), btn -> openSkinsFolder())
                .bounds(this.rightX + colW + gap, row2Y, colW, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("skinmenu.skin.folder.tooltip")))
                .build());
        this.deleteButton = addRenderableWidget(Button.builder(
                        Component.translatable("skinmenu.skin.delete").withStyle(ChatFormatting.RED),
                        btn -> deleteSelectedSkin()
                )
                .bounds(this.rightX + (colW + gap) * 2, row2Y, lastColW, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("skinmenu.skin.delete.tooltip")))
                .build());
    }

    private void initCapeTabControls() {
        int rowY = this.contentBottom - BUTTON_HEIGHT;
        this.applyCapeButton = addRenderableWidget(Button.builder(Component.empty(), btn -> applySelectedCape())
                .bounds(this.rightX, rowY, this.rightW, BUTTON_HEIGHT)
                .build());
    }

    private void initPartsTabControls() {
        int padX;
        int padY;
        int colGap = 4;
        int btnH;
        int rowGap;
        int labelGap;
        int dividerGap;
        int labelH = this.font.lineHeight;
        if (this.listH >= 173) {
            padX = 8;
            padY = 8;
            rowGap = 4;
            labelGap = 5;
            dividerGap = 8;
            btnH = 20;
        } else if (this.listH >= 160) {
            padX = 6;
            padY = 6;
            rowGap = 3;
            labelGap = 4;
            dividerGap = 6;
            btnH = 20;
        } else if (this.listH >= 131) {
            padX = 5;
            padY = 3;
            rowGap = 2;
            labelGap = 2;
            dividerGap = 3;
            btnH = 18;
        } else {
            padX = 4;
            padY = 1;
            rowGap = 1;
            labelGap = 1;
            dividerGap = 1;
            int fixedH = padY * 2 + labelH * 2 + labelGap * 2 + rowGap * 3 + dividerGap * 2 + 1;
            btnH = Mth.clamp((this.listH - fixedH) / 5, 10, 18);
        }

        this.optionsInnerX = this.listX + padX;
        this.optionsInnerW = this.listW - padX * 2;
        this.partsHeaderY = this.panelTop + padY;
        int gridTop = this.partsHeaderY + labelH + labelGap;

        int btnW = (this.optionsInnerW - colGap) / 2;
        int rightBtnW = this.optionsInnerW - btnW - colGap;

        int index = 0;
        for (PlayerModelPart part : PlayerModelPart.values()) {
            int col = index % 2;
            int row = index / 2;
            int bx = this.optionsInnerX + (col == 0 ? 0 : btnW + colGap);
            int by = gridTop + row * (btnH + rowGap);
            int bw = col == 0 ? btnW : rightBtnW;
            CycleButton<Boolean> button = coloredOnOffBuilder(this.options.isModelPartEnabled(part))
                    .create(bx, by, bw, btnH, part.getName(), (cycleButton, value) -> this.options.setModelPart(part, value));
            addRenderableWidget(button);
            if (part == PlayerModelPart.CAPE) {
                this.capePartButton = button;
            }
            index++;
        }

        int col = index % 2;
        int row = index / 2;
        int bx = this.optionsInnerX + (col == 0 ? 0 : btnW + colGap);
        int by = gridTop + row * (btnH + rowGap);
        int bw = col == 0 ? btnW : rightBtnW;
        var mainHandWidget = this.options.mainHand().createButton(this.options);
        mainHandWidget.setPosition(bx, by);
        mainHandWidget.setWidth(bw);
        mainHandWidget.setHeight(btnH);
        addRenderableWidget(mainHandWidget);

        int gridBottom = gridTop + 4 * btnH + 3 * rowGap;
        this.optionsDividerY = gridBottom + dividerGap;
        this.capeSectionHeaderY = this.optionsDividerY + 1 + dividerGap;
        int capeToggleY = this.capeSectionHeaderY + labelH + labelGap;

        CycleButton<Boolean> elytraCapeToggle = coloredOnOffBuilder(SkinMenuClient.settings().elytraOnlyCape())
                .withTooltip(value -> Tooltip.create(Component.translatable("skinmenu.options.elytra_only_cape.tooltip")))
                .create(
                        this.optionsInnerX,
                        capeToggleY,
                        this.optionsInnerW,
                        btnH,
                        Component.translatable("skinmenu.options.elytra_only_cape"),
                        (cycleButton, value) -> {
                            SkinMenuClient.setElytraOnlyCape(value, this.options);
                            updateCapePartButtonState();
                        }
                );
        addRenderableWidget(elytraCapeToggle);
        updateCapePartButtonState();
    }

    private static CycleButton.Builder<Boolean> coloredOnOffBuilder(boolean initialValue) {
        return CycleButton.booleanBuilder(OPTION_ON_GREEN, OPTION_OFF_RED, initialValue);
    }

    private void updateCapePartButtonState() {
        if (this.capePartButton == null) {
            return;
        }
        boolean autoManaged = SkinMenuClient.settings().elytraOnlyCape();
        this.capePartButton.setValue(this.options.isModelPartEnabled(PlayerModelPart.CAPE));
        this.capePartButton.active = !autoManaged;
        this.capePartButton.setTooltip(autoManaged
                ? Tooltip.create(Component.translatable("skinmenu.options.cape_managed_tooltip"))
                : null);
    }

    private void updatePreviewControlStates() {
        if (this.previewWidget == null) {
            return;
        }
        if (this.animationButton != null) {
            boolean walking = this.previewWidget.isWalking();
            this.animationButton.setIcon(
                    walking ? PreviewIcons.pauseIcon() : PreviewIcons.playIcon(),
                    12,
                    12,
                    walking ? COLOR_SUCCESS : COLOR_WHITE
            );
            this.animationButton.setOverrideRenderHighlightedSprite(walking ? () -> true : null);
            this.animationButton.setTooltip(Tooltip.create(Component.translatable(
                    walking ? "skinmenu.preview.animation.pause.tooltip" : "skinmenu.preview.animation.play.tooltip"
            )));
        }
        if (this.elytraButton != null) {
            boolean showElytra = this.previewWidget.isShowElytra();
            this.elytraButton.setIcon(
                    PreviewIcons.elytraIcon(),
                    12,
                    12,
                    showElytra ? COLOR_SUCCESS : COLOR_WHITE
            );
            this.elytraButton.setOverrideRenderHighlightedSprite(showElytra ? () -> true : null);
        }
    }

    private static final class PreviewIconButton extends AbstractButton {
        private final Runnable onPressAction;
        private Identifier icon;
        private int iconWidth;
        private int iconHeight;
        private int iconColor = COLOR_WHITE;

        private PreviewIconButton(int x, int y, int size, Component narration, Runnable onPressAction) {
            super(x, y, size, size, narration);
            this.onPressAction = onPressAction;
        }

        private void setIcon(Identifier icon, int iconWidth, int iconHeight, int iconColor) {
            this.icon = icon;
            this.iconWidth = iconWidth;
            this.iconHeight = iconHeight;
            this.iconColor = iconColor;
        }

        @Override
        public void onPress(InputWithModifiers input) {
            this.onPressAction.run();
        }

        @Override
        public boolean shouldTakeFocusAfterInteraction() {
            // Avoid leaving one-shot or OFF toolbar icons stuck highlighted after mouse clicks.
            return false;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
            extractDefaultSprite(graphics);
            if (this.icon != null) {
                int iconX = getX() + (getWidth() - this.iconWidth) / 2;
                int iconY = getY() + (getHeight() - this.iconHeight) / 2;
                graphics.blit(
                        RenderPipelines.GUI_TEXTURED,
                        this.icon,
                        iconX,
                        iconY,
                        0.0f,
                        0.0f,
                        this.iconWidth,
                        this.iconHeight,
                        this.iconWidth,
                        this.iconHeight,
                        this.active ? this.iconColor : COLOR_MUTED
                );
            }
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            defaultButtonNarrationText(output);
        }
    }

    private void switchTab(Tab tab) {
        if (this.activeTab == tab) {
            return;
        }
        commitRename();
        cancelSkinDrag();
        this.activeTab = tab;
        if (this.previewWidget != null) {
            if (tab == Tab.CAPE) {
                this.previewWidget.faceBack();
            } else if (tab == Tab.SKIN) {
                this.previewWidget.faceFront();
            }
        }
        if (this.statusColor == COLOR_ERROR) {
            clearStatus();
        }
        rebuildWidgets();
    }

    @Override
    protected void rebuildWidgets() {
        init();
    }

    @Override
    protected void repositionElements() {
        init();
    }

    private void updateButtonStates() {
        if (this.skinTabButton != null) {
            this.skinTabButton.active = this.activeTab != Tab.SKIN;
        }
        if (this.capeTabButton != null) {
            this.capeTabButton.active = this.activeTab != Tab.CAPE;
        }
        if (this.partsTabButton != null) {
            this.partsTabButton.active = this.activeTab != Tab.PARTS;
        }
        if (this.importButton != null) {
            this.importButton.active = !FILE_DIALOG_OPEN.get();
        }
        if (this.folderButton != null) {
            this.folderButton.active = true;
        }

        SkinOption selectedOption = findSkinOption(this.selectedSkinId);
        if (this.modelButton != null) {
            String variant = getDisplayedModelVariant(selectedOption);
            Component variantText = Component.translatable("slim".equalsIgnoreCase(variant)
                    ? "skinmenu.skin.model.slim"
                    : "skinmenu.skin.model.classic");
            this.modelButton.setMessage(Component.translatable("skinmenu.skin.model", variantText));
            this.modelButton.active = selectedOption != null && !this.busy;
        }
        if (this.deleteButton != null) {
            this.deleteButton.active = selectedOption != null && !this.busy;
        }
        if (this.applySkinButton != null) {
            this.applySkinButton.setMessage(Component.translatable(
                    this.sessionOffline ? "skinmenu.skin.apply.offline" : "skinmenu.skin.apply"
            ));
            this.applySkinButton.active = selectedOption != null && !this.busy;
        }

        if (this.applyCapeButton != null) {
            boolean hideSelected = NO_CAPE_ID.equals(this.selectedCapeId);
            this.applyCapeButton.setMessage(Component.translatable(
                    hideSelected ? "skinmenu.cape.hide" : "skinmenu.cape.apply"
            ));
            this.applyCapeButton.active = !this.busy && !this.sessionOffline && !this.profileLoading && this.profileData != null;
        }
        if (this.refreshButton != null) {
            this.refreshButton.active = !this.busy && !this.profileLoading;
        }
        updateFooterLayout();
    }

    private String accountDisplayName() {
        if (this.sessionOffline) {
            return Component.translatable("skinmenu.account.offline").getString();
        }
        if (this.profileData != null && !this.profileData.name().isBlank()) {
            return this.profileData.name();
        }
        return SkinMenuClient.services().currentUsername();
    }

    private void updateFooterLayout() {
        if (this.refreshButton == null) {
            return;
        }
        String label = accountDisplayName();
        int desiredW = 20 + this.font.width(label) + 4;
        int rightEdge = Math.min(this.width - 12, this.rightX + this.rightW);
        int refreshX = rightEdge - BUTTON_HEIGHT;
        int leftLimit = this.doneX + this.doneW + 8;
        int available = refreshX - BUTTON_GAP - leftLimit;
        if (available < 24) {
            this.accountBoxW = 0;
            this.accountBoxX = refreshX;
        } else {
            this.accountBoxW = Mth.clamp(desiredW, Math.min(48, available), Math.min(130, available));
            this.accountBoxX = refreshX - BUTTON_GAP - this.accountBoxW;
        }
        this.refreshButton.setPosition(refreshX, this.accountBoxY);
    }

    private String getDisplayedModelVariant(SkinOption selectedOption) {
        if (selectedOption != null) {
            return selectedOption.variant();
        }
        if (this.profileData != null && this.profileData.activeSkin() != null) {
            return this.profileData.activeSkin().variant();
        }
        PlayerSkin current = getBaseLocalSkin();
        return current.model().getSerializedName().equals("slim") ? "slim" : "classic";
    }

    private void loadLocalAccountSkin() {
        if (this.minecraft == null || this.minecraft.player != null || this.cachedAccountSkin != null || this.accountSkinLoading) {
            return;
        }
        this.accountSkinLoading = true;
        final var mc = this.minecraft;
        final long expectedRevision = SkinMenuClient.currentRevision();
        CompletableFuture.supplyAsync(() -> {
            try {
                return mc.getGameProfile();
            } catch (Throwable t) {
                SkinMenuClient.LOGGER.warn("Failed to resolve local game profile on main menu", t);
                return null;
            }
        }).thenAccept(profile -> {
            if (profile == null) {
                mc.execute(() -> this.accountSkinLoading = false);
                return;
            }
            mc.execute(() -> mc.getSkinManager().get(profile).whenComplete((optSkin, error) -> mc.execute(() -> {
                this.accountSkinLoading = false;
                if (this.closed) {
                    return;
                }
                if (error != null) {
                    SkinMenuClient.LOGGER.warn("Failed to load local account skin from SkinManager", error);
                    return;
                }
                if (optSkin != null && optSkin.isPresent()) {
                    PlayerSkin skin = optSkin.get();
                    this.cachedAccountSkin = skin;
                    // Only seed activeAccountSkinUrl/cache from SkinManager when offline and no live profile URL exists.
                    if (this.sessionOffline && this.activeAccountSkinUrl == null
                            && SkinMenuClient.currentRevision() == expectedRevision
                            && skin.body() instanceof ClientAsset.DownloadedTexture downloaded) {
                        String normalized = SkinCache.normalizeTextureUrl(downloaded.url());
                        if (normalized != null) {
                            String variant = skin.model() == PlayerModelType.SLIM ? "slim" : "classic";
                            SkinMenuClient.markLocalProfileChange(this.profileData, normalized, variant);
                            this.activeAccountSkinUrl = normalized;
                            this.savedSkins = SkinMenuClient.library().getEntries();
                            this.cachedSkins = SkinMenuClient.cache().getEntries();
                            rebuildSkinOptions();
                        }
                    }
                }
            })));
        });
    }

    private void loadProfile(boolean userTriggered) {
        MinecraftServicesClient services = SkinMenuClient.services();
        if (!services.hasValidToken()) {
            this.sessionOffline = true;
            this.profileLoading = false;
            setStatus(Component.translatable("skinmenu.status.offline"), COLOR_WARNING);
            updateButtonStates();
            return;
        }

        if (userTriggered) {
            this.failedTextureLoads.clear();
            this.failedRemoteSlotIds.clear();
        }
        this.profileLoading = true;
        final long expectedRevision = SkinMenuClient.currentRevision();
        if (userTriggered || this.activeTab == Tab.CAPE) {
            setStatus(Component.translatable("skinmenu.status.loading_profile"), COLOR_LABEL);
        }
        updateButtonStates();

        services.fetchProfile().whenComplete((data, error) -> {
            if (this.minecraft == null) {
                return;
            }
            this.minecraft.execute(() -> {
                this.profileLoading = false;
                if (error != null) {
                    Throwable cause = MinecraftServicesClient.unwrapCause(error);
                    SkinMenuClient.LOGGER.warn("Failed to load Minecraft profile: {}", friendlyError(cause), cause);
                    boolean offline = MinecraftServicesClient.isOfflineError(cause);
                    if (offline) {
                        this.sessionOffline = true;
                    }
                    if (!this.closed) {
                        setStatus(
                                offline
                                        ? Component.translatable("skinmenu.status.offline")
                                        : Component.literal(friendlyError(cause)),
                                offline ? COLOR_WARNING : COLOR_ERROR
                        );
                        updateButtonStates();
                    }
                    return;
                }

                // Ignore stale responses superseded by a newer apply/reset action.
                if (SkinMenuClient.currentRevision() != expectedRevision) {
                    if (!this.closed) {
                        updateButtonStates();
                    }
                    return;
                }

                CompletableFuture<SkinCache.RecordResult> recordFuture = SkinMenuClient.applyFetchedProfile(expectedRevision, data);
                this.sessionOffline = false;
                this.profileData = data;
                this.ownedCapes = data.capes();
                this.activeAccountSkinUrl = SkinMenuClient.activeAccountSkinUrl();

                CapeInfo activeCape = data.activeCape();
                if (userTriggered || NO_CAPE_ID.equals(this.selectedCapeId)) {
                    this.selectedCapeId = activeCape != null ? activeCape.id() : NO_CAPE_ID;
                } else if (findCapeInfo(this.selectedCapeId) == null) {
                    this.selectedCapeId = activeCape != null ? activeCape.id() : NO_CAPE_ID;
                }

                if (!this.closed) {
                    rebuildSkinOptions();
                    preloadRemoteTextures(data);
                    if (userTriggered) {
                        setTransientStatus(Component.translatable("skinmenu.status.profile_refreshed"), COLOR_SUCCESS);
                    } else if (!this.busy && this.statusColor != COLOR_ERROR) {
                        clearStatus();
                    }
                    updateButtonStates();
                }

                recordFuture.whenComplete((result, cacheError) -> {
                    if (cacheError != null || result == null || !result.listChanged() || this.minecraft == null) {
                        return;
                    }
                    this.minecraft.execute(() -> {
                        if (this.closed) {
                            return;
                        }
                        this.savedSkins = SkinMenuClient.library().getEntries();
                        this.cachedSkins = SkinMenuClient.cache().getEntries();
                        rebuildSkinOptions();
                    });
                });
            });
        });
    }

    private boolean rebuildSkinOptions() {
        String previousSelection = this.selectedSkinId;

        SkinEntry matchedSaved = null;
        if (this.activeAccountSkinUrl != null) {
            for (SkinEntry entry : this.savedSkins) {
                if (this.activeAccountSkinUrl.equals(entry.sourceUrl())) {
                    matchedSaved = entry;
                    break;
                }
            }
        }
        if (matchedSaved == null && this.activeAccountSkinHash != null) {
            for (SkinEntry entry : this.savedSkins) {
                if (this.activeAccountSkinHash.equalsIgnoreCase(entry.hash())) {
                    matchedSaved = entry;
                    break;
                }
            }
        }
        if (matchedSaved == null && this.pendingCurrentSkinId != null) {
            for (SkinEntry entry : this.savedSkins) {
                if (this.pendingCurrentSkinId.equals(entry.id())) {
                    matchedSaved = entry;
                    break;
                }
            }
        }

        SkinOption pinnedCurrent = null;
        String matchedId = null;
        List<SkinOption> rest = new ArrayList<>();

        for (SkinEntry entry : this.savedSkins) {
            boolean isCurrent = matchedSaved != null && matchedSaved.id().equals(entry.id());
            SkinOption opt = new SkinOption(entry.id(), entry.name(), entry.variant(), OptionKind.SAVED, entry, null, isCurrent);
            if (isCurrent) {
                pinnedCurrent = opt;
                matchedId = entry.id();
            } else {
                rest.add(opt);
            }
        }

        for (CachedSkinEntry entry : this.cachedSkins) {
            boolean matchesUrl = this.activeAccountSkinUrl != null && this.activeAccountSkinUrl.equals(entry.url());
            if (matchesUrl && matchedSaved != null) {
                continue;
            }
            boolean isCurrent = matchedSaved == null
                    && (matchesUrl || (this.pendingCurrentSkinId != null && this.pendingCurrentSkinId.equals(entry.id())));
            SkinOption opt = new SkinOption(entry.id(), entry.name(), entry.variant(), OptionKind.CACHED, null, entry, isCurrent);
            if (isCurrent) {
                pinnedCurrent = opt;
                matchedId = entry.id();
            } else {
                rest.add(opt);
            }
        }

        List<SkinOption> options = new ArrayList<>(rest.size() + (pinnedCurrent != null ? 1 : 0));
        if (pinnedCurrent != null) {
            options.add(pinnedCurrent);
        }
        options.addAll(rest);
        this.skinOptions = List.copyOf(options);
        this.skinOptionsRevision++;
        this.activeMatchedSkinId = matchedId;

        if (CURRENT_SKIN_ID.equals(this.selectedSkinId) && matchedId != null) {
            this.selectedSkinId = matchedId;
        } else if (!CURRENT_SKIN_ID.equals(this.selectedSkinId) && findSkinOption(this.selectedSkinId) == null) {
            this.selectedSkinId = matchedId != null ? matchedId : CURRENT_SKIN_ID;
        }
        if (this.renamingSkinId != null) {
            if (CURRENT_SKIN_ID.equals(this.renamingSkinId) && matchedId != null) {
                cancelRename();
            } else if (!CURRENT_SKIN_ID.equals(this.renamingSkinId) && findSkinOption(this.renamingSkinId) == null) {
                cancelRename();
            }
        }
        if (this.pendingDragSkinId != null && findNonCurrentSavedIndex(this.pendingDragSkinId) < 0) {
            cancelSkinDrag();
        }
        return !previousSelection.equals(this.selectedSkinId);
    }

    private boolean hasSyntheticCurrentRow() {
        return this.activeMatchedSkinId == null;
    }

    private boolean isCurrentRowRenameable() {
        return hasSyntheticCurrentRow()
                && this.activeAccountSkinUrl != null
                && !(this.profileData != null && this.profileData.activeSkin() == null);
    }

    private String currentRowLabel() {
        return this.profileData != null && this.profileData.activeSkin() == null
                ? Component.translatable("skinmenu.skin.default").getString()
                : Component.translatable("skinmenu.skin.current").getString();
    }

    private void ensureSelectedTextureLoaded() {
        SkinOption selected = findSkinOption(this.selectedSkinId);
        if (selected != null && selected.kind() == OptionKind.CACHED) {
            ensureRemoteSkinLoaded(selected.cachedEntry().url(), selected.id(), selected.cachedEntry().name());
        }
    }

    private String activeAccountSkinKey() {
        if (this.activeAccountSkinUrl == null) {
            this.cachedActiveSkinUrlForKey = null;
            this.cachedActiveSkinKey = null;
            return null;
        }
        if (!this.activeAccountSkinUrl.equals(this.cachedActiveSkinUrlForKey)) {
            this.cachedActiveSkinUrlForKey = this.activeAccountSkinUrl;
            this.cachedActiveSkinKey = SkinCache.textureKeyForUrl(this.activeAccountSkinUrl);
        }
        return this.cachedActiveSkinKey;
    }

    private SkinOption findSelectedSkinOptionCached() {
        if (this.cachedSelectedOptionRevision == this.skinOptionsRevision
                && Objects.equals(this.cachedSelectedOptionId, this.selectedSkinId)) {
            return this.cachedSelectedOption;
        }
        SkinOption found = findSkinOption(this.selectedSkinId);
        this.cachedSelectedOptionRevision = this.skinOptionsRevision;
        this.cachedSelectedOptionId = this.selectedSkinId;
        this.cachedSelectedOption = found;
        return found;
    }

    private void enqueueTextureUpload(PendingUpload upload, boolean prioritize) {
        if (prioritize) {
            registerPendingUpload(upload);
        } else {
            this.pendingUploads.addLast(upload);
        }
    }

    private void drainPendingUploads() {
        for (int i = 0; i < MAX_TEXTURE_UPLOADS_PER_FRAME && !this.pendingUploads.isEmpty(); i++) {
            registerPendingUpload(this.pendingUploads.removeFirst());
        }
    }

    private void registerPendingUpload(PendingUpload upload) {
        this.pendingTextureLoads.remove(upload.key());
        if (this.closed) {
            upload.image().close();
            return;
        }
        Identifier id = SkinMenuClient.skinManager().getOrRegisterDecodedTexture(upload.key(), upload.kind(), upload.image());
        upload.onRegistered().accept(id);
    }

    private void ensureRemoteSkinLoaded(String rawUrl, String slotId, String label) {
        String normalizedUrl = SkinCache.normalizeTextureUrl(rawUrl);
        if (normalizedUrl == null) {
            this.failedRemoteSlotIds.add(slotId);
            return;
        }
        String key = SkinCache.textureKeyForUrl(normalizedUrl);
        String cachedId = SkinCache.idForUrl(normalizedUrl);
        Identifier existing = SkinMenuClient.skinManager().getCachedTexture(key);
        if (existing != null) {
            this.pendingRemoteSlotIds.remove(slotId);
            this.failedRemoteSlotIds.remove(slotId);
            this.skinTextureIds.put(slotId, existing);
            this.skinTextureIds.put(cachedId, existing);
            return;
        }
        if (this.failedTextureLoads.contains(key)) {
            this.failedRemoteSlotIds.add(slotId);
            return;
        }
        if (!this.pendingTextureLoads.add(key)) {
            this.pendingRemoteSlotIds.add(slotId);
            return;
        }
        this.pendingRemoteSlotIds.add(slotId);
        boolean checkActiveHash = normalizedUrl.equals(this.activeAccountSkinUrl);
        SkinMenuClient.services().downloadTexture(normalizedUrl).thenApply(bytes -> {
            if (bytes == null) {
                return null;
            }
            try {
                NativeImage decoded = LocalSkinManager.decodeSkinImage(bytes);
                try {
                    String hash = null;
                    if (checkActiveHash) {
                        hash = SkinImageUtils.computeSkinHash(decoded);
                        if (SkinMenuClient.library().hasHash(hash)) {
                            SkinMenuClient.library().recordSourceUrlForHash(hash, normalizedUrl);
                        }
                    }
                    return new DecodedSkinPayload(decoded, hash);
                } catch (Throwable t) {
                    decoded.close();
                    throw t;
                }
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }).whenComplete((payload, error) -> {
            if (this.minecraft == null) {
                if (payload != null && payload.image() != null) {
                    payload.image().close();
                }
                return;
            }
            this.minecraft.execute(() -> {
                if (this.closed || error != null || payload == null || payload.image() == null) {
                    this.pendingTextureLoads.remove(key);
                    this.pendingRemoteSlotIds.remove(slotId);
                    this.pendingRemoteSlotIds.remove(cachedId);
                    if (normalizedUrl.equals(this.activeAccountSkinUrl)) {
                        this.pendingRemoteSlotIds.remove(CURRENT_SKIN_ID);
                    }
                    if (payload != null && payload.image() != null) {
                        payload.image().close();
                    }
                    if (!this.closed && (error != null || payload == null)) {
                        this.failedTextureLoads.add(key);
                        this.failedRemoteSlotIds.add(slotId);
                        this.failedRemoteSlotIds.add(cachedId);
                        if (error != null) {
                            SkinMenuClient.LOGGER.warn("Failed to load skin texture for {} from {}",
                                    label, normalizedUrl, MinecraftServicesClient.unwrapCause(error));
                        }
                    }
                    return;
                }
                boolean prioritize = slotId.equals(this.selectedSkinId)
                        || CURRENT_SKIN_ID.equals(slotId)
                        || normalizedUrl.equals(this.activeAccountSkinUrl);
                enqueueTextureUpload(new PendingUpload(key, "skin", payload.image(), id -> {
                    this.pendingRemoteSlotIds.remove(slotId);
                    this.pendingRemoteSlotIds.remove(cachedId);
                    this.skinTextureIds.put(slotId, id);
                    this.skinTextureIds.put(cachedId, id);
                    // Also populate CURRENT_SKIN_ID when matching so both share one GPU texture.
                    if (normalizedUrl.equals(this.activeAccountSkinUrl)) {
                        this.pendingRemoteSlotIds.remove(CURRENT_SKIN_ID);
                        this.skinTextureIds.put(CURRENT_SKIN_ID, id);
                        if (payload.hash() != null) {
                            this.activeAccountSkinHash = payload.hash();
                            this.savedSkins = SkinMenuClient.library().getEntries();
                            rebuildSkinOptions();
                        }
                    }
                }), prioritize);
            });
        });
    }

    private void preloadSavedSkinTextures() {
        for (SkinEntry entry : this.savedSkins) {
            String key = skinCacheKey(entry);
            Identifier cached = SkinMenuClient.skinManager().getCachedTexture(key);
            if (cached != null) {
                this.skinTextureIds.put(entry.id(), cached);
                continue;
            }
            if (!this.pendingTextureLoads.add(key)) {
                continue;
            }
            CompletableFuture.supplyAsync(() -> {
                try {
                    byte[] bytes = SkinMenuClient.library().readPngBytes(entry);
                    return LocalSkinManager.decodeSkinImage(bytes);
                } catch (IOException e) {
                    throw new CompletionException(e);
                }
            }).whenComplete((decoded, error) -> {
                if (this.minecraft == null) {
                    if (decoded != null) {
                        decoded.close();
                    }
                    return;
                }
                this.minecraft.execute(() -> {
                    if (this.closed || error != null || decoded == null) {
                        this.pendingTextureLoads.remove(key);
                        if (decoded != null) {
                            decoded.close();
                        }
                        if (!this.closed && error != null) {
                            SkinMenuClient.LOGGER.warn("Failed to load preview for {}",
                                    entry.fileName(), MinecraftServicesClient.unwrapCause(error));
                        }
                        return;
                    }
                    boolean prioritize = entry.id().equals(this.selectedSkinId);
                    enqueueTextureUpload(new PendingUpload(key, "skin", decoded, id ->
                            this.skinTextureIds.put(entry.id(), id)), prioritize);
                });
            });
        }
    }

    private void preloadRemoteTextures(ProfileData data) {
        if (data.activeSkin() != null && !data.activeSkin().url().isBlank()) {
            ensureRemoteSkinLoaded(data.activeSkin().url(), CURRENT_SKIN_ID, "current account skin");
        }

        for (CapeInfo cape : data.capes()) {
            String key = capeTextureKey(cape);
            Identifier cached = SkinMenuClient.skinManager().getCachedTexture(key);
            if (cached != null) {
                this.capeTextureIds.put(cape.id(), cached);
                continue;
            }
            if (!this.pendingTextureLoads.add(key)) {
                this.loadingCapeIds.add(cape.id());
                continue;
            }
            this.loadingCapeIds.add(cape.id());
            SkinMenuClient.services().downloadTexture(cape.url()).thenApply(bytes -> {
                if (bytes == null) {
                    return null;
                }
                try {
                    return LocalSkinManager.decodeCapeImage(bytes);
                } catch (IOException e) {
                    throw new CompletionException(e);
                }
            }).whenComplete((decoded, error) -> {
                if (this.minecraft == null) {
                    if (decoded != null) {
                        decoded.close();
                    }
                    return;
                }
                this.minecraft.execute(() -> {
                    if (this.closed || error != null || decoded == null) {
                        this.pendingTextureLoads.remove(key);
                        this.loadingCapeIds.remove(cape.id());
                        if (decoded != null) {
                            decoded.close();
                        }
                        if (!this.closed && error != null) {
                            SkinMenuClient.LOGGER.warn("Failed to load cape texture {} from {}",
                                    cape.alias(), cape.url(), MinecraftServicesClient.unwrapCause(error));
                        }
                        return;
                    }
                    boolean prioritize = cape.id().equals(this.selectedCapeId) || cape.active();
                    enqueueTextureUpload(new PendingUpload(key, "cape", decoded, id -> {
                        this.loadingCapeIds.remove(cape.id());
                        this.capeTextureIds.put(cape.id(), id);
                    }), prioritize);
                });
            });
        }
    }

    private void openImportPopup() {
        if (this.busy || this.minecraft == null || FILE_DIALOG_OPEN.get()) {
            return;
        }
        cancelRename();
        cancelSkinDrag();
        this.minecraft.gui.setScreen(new ImportSkinScreen(this));
    }

    void onExternalSkinImported(SkinEntry saved, byte[] pngBytes) {
        if (saved == null) {
            return;
        }
        try {
            Identifier texId = SkinMenuClient.skinManager().getOrRegisterSkinTexture(skinCacheKey(saved), pngBytes);
            this.skinTextureIds.put(saved.id(), texId);
        } catch (IOException e) {
            SkinMenuClient.LOGGER.warn("Imported skin, but failed to register local preview texture", e);
        }
        if (saved.sourceUrl() != null && !saved.sourceUrl().equals(this.activeAccountSkinUrl)) {
            String cachedKey = SkinCache.textureKeyForUrl(saved.sourceUrl());
            String cachedId = SkinCache.idForUrl(saved.sourceUrl());
            this.skinTextureIds.remove(cachedId);
            this.failedTextureLoads.remove(cachedKey);
            this.failedRemoteSlotIds.remove(cachedId);
            SkinMenuClient.skinManager().releaseTexture(cachedKey);
        }
        this.savedSkins = SkinMenuClient.library().getEntries();
        this.cachedSkins = SkinMenuClient.cache().getEntries();
        rebuildSkinOptions();
        this.selectedSkinId = saved.id();
        this.skinScrollOffset = 0;
        if (this.activeTab != Tab.SKIN) {
            switchTab(Tab.SKIN);
        } else {
            updateButtonStates();
        }
        setTransientStatus(Component.translatable("skinmenu.status.imported", saved.name()), COLOR_SUCCESS);
        pruneCacheAndRefresh();
    }

    private void pruneCacheAndRefresh() {
        SkinMenuClient.cache().pruneSavedDuplicatesAsync(SkinMenuClient.library(), SkinMenuClient.services())
                .whenComplete((removedAny, error) -> {
                    if (error != null || !Boolean.TRUE.equals(removedAny) || this.minecraft == null) {
                        return;
                    }
                    this.minecraft.execute(() -> {
                        if (this.closed) {
                            return;
                        }
                        this.savedSkins = SkinMenuClient.library().getEntries();
                        this.cachedSkins = SkinMenuClient.cache().getEntries();
                        rebuildSkinOptions();
                    });
                });
    }

    void openImportDialog() {
        if (!FILE_DIALOG_OPEN.compareAndSet(false, true)) {
            return;
        }
        updateButtonStates();
        String defaultDir = SkinMenuClient.library().getSkinsDir().toAbsolutePath() + File.separator;

        Thread dialogThread = new Thread(() -> {
            String selected = null;
            Throwable failure = null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer filters = stack.mallocPointer(1);
                filters.put(stack.UTF8("*.png"));
                filters.flip();
                selected = TinyFileDialogs.tinyfd_openFileDialog(
                        "Import Minecraft Skin PNG",
                        defaultDir,
                        filters,
                        "PNG Image (*.png)",
                        false
                );
            } catch (Throwable t) {
                failure = t;
            }

            final String resultPath = selected;
            final Throwable dialogError = failure;
            if (this.minecraft != null) {
                this.minecraft.execute(() -> {
                    FILE_DIALOG_OPEN.set(false);
                    if (this.closed) {
                        return;
                    }
                    if (dialogError != null) {
                        SkinMenuClient.LOGGER.warn("Native file dialog unavailable", dialogError);
                        setStatus(Component.translatable("skinmenu.status.file_picker_unavailable"), COLOR_WARNING);
                    } else if (resultPath != null && !resultPath.isBlank()) {
                        importPaths(List.of(Path.of(resultPath)));
                    }
                    updateButtonStates();
                });
            } else {
                FILE_DIALOG_OPEN.set(false);
            }
        }, "skinmenu-file-dialog");
        dialogThread.setDaemon(true);
        dialogThread.start();
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        importPaths(paths);
    }

    private void importPaths(List<Path> paths) {
        if (this.busy || this.minecraft == null) {
            return;
        }
        commitRename();
        this.busy = true;
        setStatus(Component.translatable("skinmenu.status.saving_skin"), COLOR_LABEL);
        updateButtonStates();

        final List<Path> snapshot = List.copyOf(paths);
        CompletableFuture.supplyAsync(() -> {
            SkinEntry lastImported = null;
            int importedCount = 0;
            String lastError = null;
            for (Path path : snapshot) {
                if (path == null || path.getFileName() == null) {
                    continue;
                }
                String lowerName = path.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!lowerName.endsWith(".png")) {
                    lastError = Component.translatable("skinmenu.status.png_only").getString();
                    continue;
                }
                try {
                    lastImported = SkinMenuClient.library().importFile(path);
                    importedCount++;
                } catch (IOException e) {
                    lastError = e.getMessage();
                }
            }
            return new ImportBatchResult(lastImported, importedCount, lastError);
        }).whenComplete((batch, error) -> {
            if (this.minecraft == null) {
                return;
            }
            this.minecraft.execute(() -> {
                this.busy = false;
                this.savedSkins = SkinMenuClient.library().getEntries();
                this.cachedSkins = SkinMenuClient.cache().getEntries();
                rebuildSkinOptions();
                if (this.closed) {
                    return;
                }
                if (error != null) {
                    setStatus(Component.literal(friendlyError(MinecraftServicesClient.unwrapCause(error))), COLOR_ERROR);
                    updateButtonStates();
                    return;
                }
                if (batch.lastImported() != null) {
                    this.selectedSkinId = batch.lastImported().id();
                    this.skinScrollOffset = 0;
                    preloadSavedSkinTextures();
                    if (this.activeTab != Tab.SKIN) {
                        switchTab(Tab.SKIN);
                    } else {
                        updateButtonStates();
                    }
                    if (batch.importedCount() == 1) {
                        setTransientStatus(Component.translatable("skinmenu.status.imported", batch.lastImported().name()), COLOR_SUCCESS);
                    } else {
                        setTransientStatus(Component.translatable("skinmenu.status.imported_count", batch.importedCount()), COLOR_SUCCESS);
                    }
                    pruneCacheAndRefresh();
                } else {
                    if (batch.lastError() != null) {
                        setStatus(Component.literal(batch.lastError()), COLOR_ERROR);
                    }
                    updateButtonStates();
                }
            });
        });
    }

    private record ImportBatchResult(SkinEntry lastImported, int importedCount, String lastError) {
    }

    private void toggleSelectedModel() {
        SkinOption selected = findSkinOption(this.selectedSkinId);
        if (selected == null) {
            return;
        }
        String next = selected.isSlim() ? "classic" : "slim";
        if (selected.kind() == OptionKind.SAVED) {
            if (SkinMenuClient.library().updateVariant(selected.id(), next) != null) {
                this.savedSkins = SkinMenuClient.library().getEntries();
                rebuildSkinOptions();
                updateButtonStates();
            }
        } else if (SkinMenuClient.cache().updateVariant(selected.id(), next) != null) {
            this.cachedSkins = SkinMenuClient.cache().getEntries();
            rebuildSkinOptions();
            updateButtonStates();
        }
    }

    private void deleteSelectedSkin() {
        if (this.busy || this.minecraft == null) {
            return;
        }
        cancelRename();
        cancelSkinDrag();
        SkinOption selected = findSkinOption(this.selectedSkinId);
        if (selected == null) {
            return;
        }
        this.minecraft.gui.setScreen(new DeleteSkinConfirmScreen(
                this,
                selected.name(),
                () -> performDelete(selected)
        ));
    }

    private void performDelete(SkinOption selected) {
        String oldKey = skinCacheKey(selected);
        String name = selected.name();
        boolean removed = selected.kind() == OptionKind.SAVED
                ? SkinMenuClient.library().delete(selected.id())
                : SkinMenuClient.cache().delete(selected.id());
        if (removed) {
            if (selected.id().equals(this.pendingCurrentSkinId)) {
                this.pendingCurrentSkinId = null;
            }
            this.skinTextureIds.remove(selected.id());
            this.failedTextureLoads.remove(oldKey);
            SkinMenuClient.skinManager().releaseTexture(oldKey);
            this.savedSkins = SkinMenuClient.library().getEntries();
            this.cachedSkins = SkinMenuClient.cache().getEntries();
            rebuildSkinOptions();
            this.selectedSkinId = this.skinOptions.isEmpty() ? CURRENT_SKIN_ID : this.skinOptions.get(0).id();
            ensureSelectedTextureLoaded();
            clampScrolls();
            updateButtonStates();
            setTransientStatus(Component.translatable("skinmenu.status.deleted", name), COLOR_SUCCESS);
        }
    }

    private void applySelectedSkin() {
        if (this.busy) {
            return;
        }
        commitRename();
        cancelSkinDrag();
        if (this.busy) {
            return;
        }
        SkinOption option = findSkinOption(this.selectedSkinId);
        if (option == null) {
            return;
        }

        String variant = option.variant();
        PlayerModelType modelType = option.isSlim() ? PlayerModelType.SLIM : PlayerModelType.WIDE;
        String cacheKey = skinCacheKey(option);

        this.busy = true;
        setStatus(Component.translatable(
                this.sessionOffline ? "skinmenu.status.loading_profile" : "skinmenu.status.uploading_skin"
        ), COLOR_LABEL);
        updateButtonStates();

        CompletableFuture<byte[]> bytesFuture = option.kind() == OptionKind.SAVED
                ? CompletableFuture.supplyAsync(() -> {
                    try {
                        return SkinMenuClient.library().readPngBytes(option.savedEntry());
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                })
                : SkinMenuClient.services().downloadTexture(option.cachedEntry().url());

        bytesFuture.whenComplete((pngBytes, readError) -> {
            if (this.minecraft == null) {
                return;
            }
            if (readError != null || pngBytes == null) {
                Throwable cause = readError != null ? MinecraftServicesClient.unwrapCause(readError) : null;
                this.minecraft.execute(() -> {
                    this.busy = false;
                    if (!this.closed) {
                        setStatus(Component.literal(friendlyError(cause)), COLOR_ERROR);
                        updateButtonStates();
                    }
                });
                return;
            }

            if (this.sessionOffline || !SkinMenuClient.services().hasValidToken()) {
                this.minecraft.execute(() -> {
                    this.busy = false;
                    this.sessionOffline = true;
                    try {
                        Identifier texId = SkinMenuClient.skinManager().getOrRegisterSkinTexture(cacheKey, pngBytes);
                        this.skinTextureIds.put(option.id(), texId);
                        SkinMenuClient.skinManager().applyBodyOverride(
                                new ClientAsset.ResourceTexture(texId, texId),
                                modelType,
                                texId
                        );
                        if (!this.closed) {
                            setTransientStatus(Component.translatable("skinmenu.status.skin_previewed"), COLOR_WARNING);
                        }
                    } catch (IOException e) {
                        if (!this.closed) {
                            setStatus(e.getMessage() != null && !e.getMessage().isBlank()
                                    ? Component.literal(e.getMessage())
                                    : Component.translatable("skinmenu.status.load_skin_failed"), COLOR_ERROR);
                        }
                    }
                    if (!this.closed) {
                        updateButtonStates();
                    }
                });
                return;
            }

            SkinMenuClient.services().uploadSkin(pngBytes, variant).whenComplete((unused, error) -> {
                if (this.minecraft == null) {
                    return;
                }
                this.minecraft.execute(() -> {
                    this.busy = false;
                    if (error != null) {
                        Throwable cause = MinecraftServicesClient.unwrapCause(error);
                        if (MinecraftServicesClient.isOfflineError(cause)) {
                            this.sessionOffline = true;
                        }
                        if (!this.closed) {
                            setStatus(Component.literal(friendlyError(cause)), COLOR_ERROR);
                            updateButtonStates();
                        }
                        return;
                    }

                    try {
                        Identifier texId = SkinMenuClient.skinManager().getOrRegisterSkinTexture(cacheKey, pngBytes);
                        this.skinTextureIds.put(option.id(), texId);
                        this.skinTextureIds.put(CURRENT_SKIN_ID, texId);
                        SkinMenuClient.skinManager().applyBodyOverride(
                                new ClientAsset.ResourceTexture(texId, texId),
                                modelType,
                                texId
                        );
                    } catch (IOException e) {
                        SkinMenuClient.LOGGER.warn("Uploaded skin, but failed to register local override texture", e);
                    }

                    if (option.kind() == OptionKind.CACHED) {
                        String appliedUrl = option.cachedEntry().url();
                        ProfileData updatedProfile = this.profileData != null
                                ? new ProfileData(this.profileData.id(), this.profileData.name(),
                                new SkinInfo("", appliedUrl, variant, true), this.profileData.capes())
                                : null;
                        SkinMenuClient.markLocalProfileChange(updatedProfile, appliedUrl, variant);
                        this.profileData = updatedProfile;
                        this.pendingCurrentSkinId = option.id();
                        this.activeAccountSkinUrl = appliedUrl;
                        this.activeAccountSkinHash = null;
                        this.selectedSkinId = option.id();
                        this.savedSkins = SkinMenuClient.library().getEntries();
                        this.cachedSkins = SkinMenuClient.cache().getEntries();
                        rebuildSkinOptions();
                    } else {
                        ProfileData updatedProfile = this.profileData != null
                                ? new ProfileData(this.profileData.id(), this.profileData.name(),
                                new SkinInfo("", "", variant, true), this.profileData.capes())
                                : null;
                        long refreshRevision = SkinMenuClient.markLocalProfileChange(updatedProfile, null, null);
                        this.profileData = updatedProfile;
                        this.pendingCurrentSkinId = option.id();
                        this.activeAccountSkinUrl = null;
                        this.activeAccountSkinHash = option.savedEntry().hash();
                        this.selectedSkinId = option.id();
                        this.savedSkins = SkinMenuClient.library().getEntries();
                        this.cachedSkins = SkinMenuClient.cache().getEntries();
                        rebuildSkinOptions();

                        // Resolve Mojang's newly assigned textures.minecraft.net URL under the new revision.
                        final String appliedSavedId = option.id();
                        SkinMenuClient.services().fetchProfile().whenComplete((refreshed, refreshError) -> {
                            if (refreshError != null) {
                                SkinMenuClient.LOGGER.debug("Follow-up profile refresh failed after applying saved skin", refreshError);
                                return;
                            }
                            if (refreshed == null || this.minecraft == null) {
                                return;
                            }
                            if (SkinMenuClient.currentRevision() != refreshRevision) {
                                return;
                            }
                            String refreshedUrl = refreshed.activeSkin() != null
                                    ? SkinCache.normalizeTextureUrl(refreshed.activeSkin().url())
                                    : null;
                            if (refreshedUrl != null) {
                                SkinMenuClient.library().recordSourceUrl(appliedSavedId, refreshedUrl);
                                SkinMenuClient.cache().removeByUrl(refreshedUrl);
                            }
                            CompletableFuture<SkinCache.RecordResult> recordFuture =
                                    SkinMenuClient.applyFetchedProfile(refreshRevision, refreshed);
                            recordFuture.whenComplete((unusedRecord, cacheError) -> {
                                if (this.minecraft == null || SkinMenuClient.currentRevision() != refreshRevision) {
                                    return;
                                }
                                this.minecraft.execute(() -> {
                                    if (this.closed || SkinMenuClient.currentRevision() != refreshRevision) {
                                        return;
                                    }
                                    this.pendingCurrentSkinId = null;
                                    this.profileData = refreshed;
                                    this.activeAccountSkinUrl = SkinMenuClient.activeAccountSkinUrl();
                                    this.savedSkins = SkinMenuClient.library().getEntries();
                                    this.cachedSkins = SkinMenuClient.cache().getEntries();
                                    rebuildSkinOptions();
                                });
                            });
                        });
                    }

                    if (!this.closed) {
                        setTransientStatus(Component.translatable("skinmenu.status.skin_applied"), COLOR_SUCCESS);
                        updateButtonStates();
                        promptRejoinIfMultiplayer();
                    }
                });
            });
        });
    }

    private void applySelectedCape() {
        if (this.busy || this.sessionOffline || this.profileData == null) {
            return;
        }

        boolean hide = NO_CAPE_ID.equals(this.selectedCapeId);
        CapeInfo chosen = hide ? null : findCapeInfo(this.selectedCapeId);
        if (!hide && chosen == null) {
            return;
        }

        this.busy = true;
        setStatus(Component.translatable("skinmenu.status.applying_cape"), COLOR_LABEL);
        updateButtonStates();

        CompletableFuture<Void> request = hide
                ? SkinMenuClient.services().hideCape()
                : SkinMenuClient.services().equipCape(chosen.id());

        request.whenComplete((unused, error) -> {
            if (this.minecraft == null) {
                return;
            }
            this.minecraft.execute(() -> {
                this.busy = false;
                if (error != null) {
                    Throwable cause = MinecraftServicesClient.unwrapCause(error);
                    if (MinecraftServicesClient.isOfflineError(cause)) {
                        this.sessionOffline = true;
                    }
                    if (!this.closed) {
                        setStatus(Component.literal(friendlyError(cause)), COLOR_ERROR);
                        updateButtonStates();
                    }
                    return;
                }

                List<CapeInfo> updatedCapes = new ArrayList<>();
                for (CapeInfo cape : this.ownedCapes) {
                    boolean active = !hide && cape.id().equals(chosen.id());
                    updatedCapes.add(new CapeInfo(cape.id(), cape.alias(), cape.url(), active));
                }
                this.ownedCapes = List.copyOf(updatedCapes);
                ProfileData updatedProfile = new ProfileData(
                        this.profileData.id(),
                        this.profileData.name(),
                        this.profileData.activeSkin(),
                        this.ownedCapes
                );
                String activeVariant = this.profileData.activeSkin() != null ? this.profileData.activeSkin().variant() : null;
                long expectedRevision = SkinMenuClient.markLocalProfileChange(updatedProfile, this.activeAccountSkinUrl, activeVariant);
                this.profileData = updatedProfile;

                if (hide) {
                    SkinMenuClient.skinManager().applyCapeOverride(null, null);
                } else {
                    Identifier texId = this.capeTextureIds.get(chosen.id());
                    if (texId != null) {
                        SkinMenuClient.skinManager().applyCapeOverride(
                                new ClientAsset.ResourceTexture(texId, texId),
                                texId
                        );
                    } else {
                        String key = capeTextureKey(chosen);
                        SkinMenuClient.services().downloadTexture(chosen.url()).whenComplete((bytes, dlError) -> {
                            if (this.minecraft == null) {
                                return;
                            }
                            if (dlError != null) {
                                SkinMenuClient.LOGGER.warn("Failed to download equipped cape texture {} from {}",
                                        chosen.alias(), chosen.url(), MinecraftServicesClient.unwrapCause(dlError));
                                return;
                            }
                            if (bytes == null) {
                                return;
                            }
                            this.minecraft.execute(() -> {
                                if (SkinMenuClient.currentRevision() != expectedRevision) {
                                    return;
                                }
                                try {
                                    Identifier loadedId = SkinMenuClient.skinManager().getOrRegisterCapeTexture(key, bytes);
                                    this.capeTextureIds.put(chosen.id(), loadedId);
                                    SkinMenuClient.skinManager().applyCapeOverride(
                                            new ClientAsset.ResourceTexture(loadedId, loadedId),
                                            loadedId
                                    );
                                } catch (IOException e) {
                                    SkinMenuClient.LOGGER.warn("Failed to register equipped cape texture {}", chosen.alias(), e);
                                }
                            });
                        });
                    }
                }

                if (!this.closed) {
                    setTransientStatus(Component.translatable(hide ? "skinmenu.status.cape_hidden" : "skinmenu.status.cape_applied"), COLOR_SUCCESS);
                    updateButtonStates();
                    promptRejoinIfMultiplayer();
                }
            });
        });
    }

    private void promptRejoinIfMultiplayer() {
        if (this.minecraft == null || this.minecraft.level == null || this.minecraft.isLocalServer()) {
            return;
        }
        ServerData server = this.minecraft.getCurrentServer();
        if (server == null || server.isRealm() || server.ip == null || !ServerAddress.isValidAddress(server.ip)) {
            return;
        }
        this.minecraft.gui.setScreen(new RejoinConfirmScreen(this, server));
    }

    private void openSkinsFolder() {
        Util.getPlatform().openPath(SkinMenuClient.library().getSkinsDir());
    }

    private PlayerSkin buildPreviewSkin() {
        PlayerSkin base = getBaseLocalSkin();

        Identifier bodyId = null;
        PlayerModelType model = base.model();
        if (CURRENT_SKIN_ID.equals(this.selectedSkinId)) {
            Identifier currentTex = this.skinTextureIds.get(CURRENT_SKIN_ID);
            if (currentTex == null) {
                String activeKey = activeAccountSkinKey();
                if (activeKey != null) {
                    currentTex = SkinMenuClient.skinManager().getCachedTexture(activeKey);
                }
            }
            if (currentTex != null) {
                bodyId = currentTex;
                if (this.profileData != null && this.profileData.activeSkin() != null) {
                    model = this.profileData.activeSkin().isSlim() ? PlayerModelType.SLIM : PlayerModelType.WIDE;
                }
            }
        } else {
            SkinOption selected = findSelectedSkinOptionCached();
            if (selected != null) {
                model = selected.isSlim() ? PlayerModelType.SLIM : PlayerModelType.WIDE;
                bodyId = this.skinTextureIds.get(selected.id());
            }
        }

        Identifier capeId = null;
        ClientAsset.Texture baseCape = base.cape();
        ClientAsset.Texture elytra = base.elytra();
        if (this.activeTab == Tab.CAPE && this.profileData != null) {
            if (NO_CAPE_ID.equals(this.selectedCapeId)) {
                baseCape = null;
                elytra = null;
            } else {
                Identifier capeTex = this.capeTextureIds.get(this.selectedCapeId);
                if (capeTex != null) {
                    capeId = capeTex;
                    baseCape = null;
                    elytra = null;
                }
            }
        } else if (this.profileData != null) {
            CapeInfo active = this.profileData.activeCape();
            if (active == null) {
                baseCape = SkinMenuClient.skinManager().hasCapeOverride() ? base.cape() : null;
                elytra = null;
            } else {
                Identifier capeTex = this.capeTextureIds.get(active.id());
                if (capeTex != null) {
                    capeId = capeTex;
                    baseCape = null;
                    elytra = null;
                }
            }
        }

        ClientAsset.Texture baseBody = bodyId == null ? base.body() : null;
        if (this.cachedPreviewSkin != null
                && Objects.equals(bodyId, this.cachedPreviewBodyId)
                && Objects.equals(baseBody, this.cachedPreviewBaseBody)
                && Objects.equals(capeId, this.cachedPreviewCapeId)
                && Objects.equals(baseCape, this.cachedPreviewBaseCape)
                && Objects.equals(elytra, this.cachedPreviewElytra)
                && model == this.cachedPreviewModel) {
            return this.cachedPreviewSkin;
        }

        ClientAsset.Texture body = bodyId != null ? new ClientAsset.ResourceTexture(bodyId, bodyId) : baseBody;
        ClientAsset.Texture cape = capeId != null ? new ClientAsset.ResourceTexture(capeId, capeId) : baseCape;
        this.cachedPreviewBodyId = bodyId;
        this.cachedPreviewBaseBody = baseBody;
        this.cachedPreviewCapeId = capeId;
        this.cachedPreviewBaseCape = baseCape;
        this.cachedPreviewElytra = elytra;
        this.cachedPreviewModel = model;
        this.cachedPreviewSkin = PlayerSkin.insecure(body, cape, elytra, model);
        return this.cachedPreviewSkin;
    }

    private PlayerSkin getBaseLocalSkin() {
        if (this.minecraft != null && this.minecraft.player != null) {
            return this.minecraft.player.getSkin();
        }
        PlayerSkin base = this.cachedAccountSkin;
        if (base == null) {
            UUID uuid = this.minecraft != null && this.minecraft.getUser() != null
                    ? this.minecraft.getUser().getProfileId()
                    : new UUID(0, 0);
            base = DefaultPlayerSkin.get(uuid);
        }
        return SkinMenuClient.skinManager().applyOverride(base);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        drainPendingUploads();
        Identifier headerSep = this.minecraft.level == null ? HEADER_SEPARATOR : INWORLD_HEADER_SEPARATOR;
        Identifier footerSep = this.minecraft.level == null ? FOOTER_SEPARATOR : INWORLD_FOOTER_SEPARATOR;
        graphics.blit(RenderPipelines.GUI_TEXTURED, headerSep, 0, 30, 0.0f, 0.0f, this.width, 2, 32, 2);
        graphics.blit(RenderPipelines.GUI_TEXTURED, footerSep, 0, this.height - FOOTER_HEIGHT, 0.0f, 0.0f, this.width, 2, 32, 2);

        graphics.centeredText(this.font, this.title, this.width / 2, 11, COLOR_WHITE);

        if (this.activeTab == Tab.SKIN) {
            renderSkinList(graphics, mouseX, mouseY, partialTick);
        } else if (this.activeTab == Tab.CAPE) {
            renderCapeList(graphics, mouseX, mouseY);
        } else {
            graphics.fill(this.listX, this.panelTop, this.listX + this.listW, this.panelTop + this.listH, COLOR_PANEL_BG);
            graphics.outline(this.listX, this.panelTop, this.listW, this.listH, COLOR_PANEL_BORDER);
            if (this.listH >= 28) {
                graphics.text(this.font, Component.translatable("skinmenu.options.section.parts"),
                        this.optionsInnerX, this.partsHeaderY, COLOR_LABEL, false);
                graphics.fill(this.optionsInnerX, this.optionsDividerY, this.optionsInnerX + this.optionsInnerW,
                        this.optionsDividerY + 1, COLOR_PANEL_BORDER);
                graphics.text(this.font, Component.translatable("skinmenu.options.section.cape"),
                        this.optionsInnerX, this.capeSectionHeaderY, COLOR_LABEL, false);
            }
        }

        renderAccountBox(graphics, mouseX, mouseY);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);

        if (!this.previewOverlayButtons.isEmpty()) {
            graphics.nextStratum();
            for (PreviewIconButton button : this.previewOverlayButtons) {
                button.extractRenderState(graphics, mouseX, mouseY, partialTick);
            }
        }

        renderFooterStatus(graphics, mouseX, mouseY);
    }

    private void renderAccountBox(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (this.accountBoxW <= 0) {
            return;
        }
        int x = this.accountBoxX;
        int y = this.accountBoxY;
        int w = this.accountBoxW;
        int h = BUTTON_HEIGHT;

        // Borderless translucent fill aligned to the inner height of vanilla buttons.
        graphics.fill(x, y + 1, x + w, y + h - 1, COLOR_PANEL_BG);

        Identifier userIcon = PreviewIcons.userIcon();
        int iconSize = 12;
        int iconX = x + 4;
        int iconY = y + (h - iconSize) / 2;
        int tint = this.sessionOffline ? COLOR_WARNING : COLOR_LABEL;
        if (userIcon != null) {
            graphics.blit(RenderPipelines.GUI_TEXTURED, userIcon, iconX, iconY, 0.0f, 0.0f, iconSize, iconSize, iconSize, iconSize, tint);
        }

        String fullName = accountDisplayName();
        int textX = iconX + iconSize + 4;
        int maxTextW = Math.max(8, w - (textX - x) - 4);
        String displayName = truncateWithEllipsis(fullName, maxTextW);
        boolean truncated = !displayName.equals(fullName);
        int textY = y + (h - this.font.lineHeight) / 2;
        graphics.text(this.font, displayName, textX, textY, tint, true);

        if (truncated && isInsideRect(mouseX, mouseY, x, y, w, h)) {
            graphics.setTooltipForNextFrame(this.font, Component.literal(fullName), mouseX, mouseY);
        }
    }

    private void renderFooterStatus(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        String fullText = this.statusMessage.getString();
        if (fullText.isEmpty()) {
            return;
        }
        int alpha = 255;
        if (this.statusDurationNanos > 0L) {
            long elapsed = System.nanoTime() - this.statusSetAtNanos;
            if (elapsed >= this.statusDurationNanos) {
                clearStatus();
                return;
            }
            long remaining = this.statusDurationNanos - elapsed;
            if (remaining < STATUS_FADE_NANOS) {
                alpha = Mth.clamp((int) ((remaining * 255L) / STATUS_FADE_NANOS), 0, 255);
                if (alpha <= 4) {
                    return;
                }
            }
        }

        int statusX = this.leftX;
        int maxW = (this.doneX - 8) - statusX;
        if (maxW < 80) {
            statusX = 12;
            maxW = (this.doneX - 8) - statusX;
        }
        if (maxW < 24) {
            return;
        }

        if (!fullText.equals(this.cachedStatusText) || maxW != this.cachedStatusMaxW) {
            updateStatusWrapCache(fullText, maxW);
        }

        int lineH = this.font.lineHeight;
        int color = (alpha << 24) | (this.statusColor & 0x00FFFFFF);
        int topY;
        int totalH;
        if (this.cachedStatusLine2 == null) {
            topY = this.doneY + (BUTTON_HEIGHT - lineH) / 2;
            totalH = lineH;
            graphics.text(this.font, this.cachedStatusLine1, statusX, topY, color, true);
        } else {
            totalH = lineH * 2 + 1;
            topY = this.doneY + (BUTTON_HEIGHT - totalH) / 2;
            graphics.text(this.font, this.cachedStatusLine1, statusX, topY, color, true);
            graphics.text(this.font, this.cachedStatusLine2, statusX, topY + lineH + 1, color, true);
        }

        if (this.cachedStatusTruncated && isInsideRect(mouseX, mouseY, statusX, topY, this.cachedStatusBoxW, totalH)) {
            graphics.setTooltipForNextFrame(this.font, this.statusMessage, mouseX, mouseY);
        }
    }

    private void updateStatusWrapCache(String fullText, int maxW) {
        this.cachedStatusText = fullText;
        this.cachedStatusMaxW = maxW;
        if (this.font.width(fullText) <= maxW) {
            this.cachedStatusLine1 = fullText;
            this.cachedStatusLine2 = null;
            this.cachedStatusTruncated = false;
            this.cachedStatusBoxW = this.font.width(fullText);
            return;
        }
        String fit = this.font.plainSubstrByWidth(fullText, maxW);
        int lastSpace = fit.lastIndexOf(' ');
        int splitIndex;
        if (lastSpace > 0) {
            splitIndex = lastSpace;
            this.cachedStatusLine1 = fit.substring(0, lastSpace).trim();
        } else {
            splitIndex = Math.max(1, fit.length());
            this.cachedStatusLine1 = fullText.substring(0, splitIndex);
        }
        String rest = fullText.substring(splitIndex).trim();
        if (rest.isEmpty()) {
            this.cachedStatusLine2 = null;
            this.cachedStatusTruncated = false;
            this.cachedStatusBoxW = Math.min(maxW, this.font.width(this.cachedStatusLine1));
            return;
        }
        if (this.font.width(rest) <= maxW) {
            this.cachedStatusLine2 = rest;
            this.cachedStatusTruncated = false;
        } else {
            this.cachedStatusLine2 = truncateWithEllipsis(rest, maxW);
            this.cachedStatusTruncated = true;
        }
        this.cachedStatusBoxW = Math.min(maxW, Math.max(
                this.font.width(this.cachedStatusLine1),
                this.font.width(this.cachedStatusLine2)
        ));
    }

    private void renderSkinList(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(this.listX, this.listY, this.listX + this.listW, this.listY + this.listH, COLOR_PANEL_BG);
        graphics.outline(this.listX, this.listY, this.listW, this.listH, COLOR_PANEL_BORDER);
        if (this.listH < 12) {
            return;
        }

        clampScrolls();
        int pad = 4;
        int innerW = this.listW - pad * 2 - (getSkinMaxScroll() > 0 ? 6 : 0);
        boolean hoverRenameHint = false;
        SkinOption draggedOption = null;
        int dropLineY = -1;

        if (this.dragReordering) {
            updateDragAutoScroll(mouseY);
            this.dragInsertGap = computeSkinDropGap(mouseY);
        }

        graphics.enableScissor(this.listX + 1, this.listY + 1, this.listX + this.listW - 1, this.listY + this.listH - 1);
        try {
            int yCursor = this.listY + pad - (int) this.skinScrollOffset;
            boolean insideList = isInsideList(mouseX, mouseY);
            int savedIdx = 0;
            int lastSavedEndY = -1;
            int draggedSrcIdx = this.dragReordering ? findNonCurrentSavedIndex(this.pendingDragSkinId) : -1;
            boolean showDropLine = this.dragReordering
                    && draggedSrcIdx >= 0
                    && this.dragInsertGap >= 0
                    && this.dragInsertGap != draggedSrcIdx
                    && this.dragInsertGap != draggedSrcIdx + 1;

            if (hasSyntheticCurrentRow()) {
                Identifier currentTex = this.skinTextureIds.get(CURRENT_SKIN_ID);
                if (currentTex == null) {
                    String activeKey = activeAccountSkinKey();
                    if (activeKey != null) {
                        currentTex = SkinMenuClient.skinManager().getCachedTexture(activeKey);
                    }
                }
                if (currentTex == null) {
                    currentTex = getBaseLocalSkin().body().texturePath();
                }
                String currentLabel = currentRowLabel();
                String currentBadge = capitalizeVariant(getDisplayedModelVariant(null));
                boolean currentSelected = CURRENT_SKIN_ID.equals(this.selectedSkinId);
                boolean currentHovered = !this.dragReordering && insideList && isInsideRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, SKIN_ROW_HEIGHT);
                boolean editingCurrent = CURRENT_SKIN_ID.equals(this.renamingSkinId) && this.renameBox != null;
                if (!this.dragReordering && !editingCurrent && currentSelected && !isRenaming() && !this.busy && currentHovered
                        && isCurrentRowRenameable()
                        && isOverNameRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, currentLabel, currentBadge)) {
                    hoverRenameHint = true;
                }
                boolean isCustomCurrent = this.activeAccountSkinUrl != null
                        || (this.profileData != null && this.profileData.activeSkin() != null);
                drawSkinRow(graphics, this.listX + pad, yCursor, innerW, currentTex, currentLabel, currentBadge,
                        currentSelected, currentHovered, editingCurrent,
                        isCustomCurrent ? COLOR_SUCCESS : COLOR_WHITE, null);
                if (editingCurrent) {
                    drawInlineRenameBox(graphics, mouseX, mouseY, partialTick, this.listX + pad, yCursor);
                }
                yCursor += SKIN_ROW_HEIGHT + ROW_GAP;
            }

            for (SkinOption option : this.skinOptions) {
                boolean isNonCurrentSaved = option.kind() == OptionKind.SAVED && !option.isCurrent();
                if (isNonCurrentSaved && showDropLine && savedIdx == this.dragInsertGap) {
                    dropLineY = yCursor - 2;
                }
                boolean nearViewport = (yCursor + SKIN_ROW_HEIGHT >= this.listY - 80) && (yCursor <= this.listY + this.listH + 80);
                Identifier tex = this.skinTextureIds.get(option.id());
                if (option.kind() == OptionKind.CACHED && tex == null
                        && !this.pendingRemoteSlotIds.contains(option.id())
                        && !this.failedRemoteSlotIds.contains(option.id())
                        && (nearViewport || option.id().equals(this.selectedSkinId))) {
                    ensureRemoteSkinLoaded(option.cachedEntry().url(), option.id(), option.cachedEntry().name());
                }
                boolean selected = option.id().equals(this.selectedSkinId);
                boolean hovered = !this.dragReordering && insideList && isInsideRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, SKIN_ROW_HEIGHT);
                boolean editing = option.id().equals(this.renamingSkinId) && this.renameBox != null;
                boolean isDraggedRow = this.dragReordering && option.id().equals(this.pendingDragSkinId);
                if (isDraggedRow) {
                    draggedOption = option;
                }
                if (!this.dragReordering && !editing && selected && !isRenaming() && !this.busy && hovered
                        && isOverNameRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, option.name(), option.badgeText())) {
                    hoverRenameHint = true;
                }
                boolean alreadyNamedCurrent = option.isCurrent() && "Current".equalsIgnoreCase(option.name());
                int titleColor = alreadyNamedCurrent ? COLOR_SUCCESS : COLOR_WHITE;
                String currentSuffix = option.isCurrent() && !alreadyNamedCurrent ? " (Current)" : null;
                drawSkinRow(graphics, this.listX + pad, yCursor, innerW, tex, option.name(), option.badgeText(),
                        selected, hovered, editing, titleColor, currentSuffix);
                if (isDraggedRow) {
                    graphics.fill(this.listX + pad, yCursor, this.listX + pad + innerW, yCursor + SKIN_ROW_HEIGHT, 0x88000000);
                }
                if (editing) {
                    drawInlineRenameBox(graphics, mouseX, mouseY, partialTick, this.listX + pad, yCursor);
                }
                yCursor += SKIN_ROW_HEIGHT + ROW_GAP;
                if (isNonCurrentSaved) {
                    savedIdx++;
                    lastSavedEndY = yCursor;
                }
            }

            if (showDropLine && savedIdx == this.dragInsertGap && lastSavedEndY >= 0) {
                dropLineY = lastSavedEndY - 2;
            }
            if (dropLineY >= 0) {
                int lineX = this.listX + pad;
                graphics.fill(lineX, dropLineY, lineX + innerW, dropLineY + 2, COLOR_WHITE);
                graphics.fill(lineX, dropLineY - 1, lineX + 2, dropLineY + 3, COLOR_WHITE);
                graphics.fill(lineX + innerW - 2, dropLineY - 1, lineX + innerW, dropLineY + 3, COLOR_WHITE);
            }

            if (this.skinOptions.isEmpty()) {
                int hintY = yCursor + 6;
                if (hintY + 18 < this.listY + this.listH) {
                    graphics.textWithWordWrap(this.font, Component.translatable("skinmenu.skin.empty"),
                            this.listX + pad + 4, hintY, innerW - 8, COLOR_MUTED, false);
                }
            }
        } finally {
            graphics.disableScissor();
        }
        if (draggedOption != null) {
            int ghostY = Mth.clamp(mouseY - SKIN_ROW_HEIGHT / 2, this.listY + 1, this.listY + this.listH - SKIN_ROW_HEIGHT - 1);
            int ghostX = this.listX + pad;
            Identifier tex = this.skinTextureIds.get(draggedOption.id());
            graphics.fill(ghostX, ghostY, ghostX + innerW, ghostY + SKIN_ROW_HEIGHT, 0xCC222222);
            graphics.outline(ghostX, ghostY, innerW, SKIN_ROW_HEIGHT, COLOR_WHITE);
            int headX = ghostX + 4;
            int headY = ghostY + 4;
            if (tex != null) {
                graphics.blit(RenderPipelines.GUI_TEXTURED, tex, headX, headY, 8.0f, 8.0f, 20, 20, 8, 8, 64, 64);
                graphics.blit(RenderPipelines.GUI_TEXTURED, tex, headX, headY, 40.0f, 8.0f, 20, 20, 8, 8, 64, 64);
            } else {
                graphics.fill(headX, headY, headX + 20, headY + 20, 0xFF3A3A3A);
            }
            int badgeW = this.font.width(draggedOption.badgeText());
            int maxTitleW = Math.max(20, innerW - 34 - badgeW - 6);
            String clipped = this.font.plainSubstrByWidth(draggedOption.name(), maxTitleW);
            graphics.text(this.font, clipped, headX + 26, ghostY + 10, COLOR_WHITE, false);
            graphics.text(this.font, draggedOption.badgeText(), ghostX + innerW - badgeW - 6, ghostY + 10, COLOR_LABEL, false);
        }
        drawScrollbar(graphics, this.listX + this.listW - 5, this.listY + 2, this.listH - 4, this.skinScrollOffset, getSkinMaxScroll());
        if (hoverRenameHint) {
            graphics.setTooltipForNextFrame(this.font, Component.translatable("skinmenu.skin.rename_hint"), mouseX, mouseY);
        }
    }

    private void drawInlineRenameBox(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, int rowX, int rowY) {
        this.renameBox.setX(rowX + 30);
        this.renameBox.setY(rowY + 10);
        int boxX = this.renameBox.getX() - 2;
        int boxY = this.renameBox.getY() - 4;
        int boxW = this.renameBox.getWidth() + 4;
        int boxH = 16;
        graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xFF000000);
        graphics.outline(boxX, boxY, boxW, boxH, COLOR_WHITE);
        this.renameBox.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    private void drawSkinRow(
            GuiGraphicsExtractor graphics,
            int x,
            int y,
            int w,
            Identifier skinTex,
            String title,
            String badge,
            boolean selected,
            boolean hovered,
            boolean editing,
            int titleColor,
            String currentSuffix
    ) {
        int bg = selected ? COLOR_ROW_SELECTED : (hovered ? COLOR_ROW_HOVER : COLOR_ROW_BG);
        graphics.fill(x, y, x + w, y + SKIN_ROW_HEIGHT, bg);
        if (selected) {
            graphics.outline(x, y, w, SKIN_ROW_HEIGHT, COLOR_WHITE);
        }

        int headX = x + 4;
        int headY = y + 4;
        if (skinTex != null) {
            graphics.blit(RenderPipelines.GUI_TEXTURED, skinTex, headX, headY, 8.0f, 8.0f, 20, 20, 8, 8, 64, 64);
            graphics.blit(RenderPipelines.GUI_TEXTURED, skinTex, headX, headY, 40.0f, 8.0f, 20, 20, 8, 8, 64, 64);
        } else {
            graphics.fill(headX, headY, headX + 20, headY + 20, 0xFF3A3A3A);
        }

        int badgeW = this.font.width(badge);
        if (!editing) {
            int textX = headX + 26;
            int suffixW = currentSuffix != null ? this.font.width(currentSuffix) : 0;
            int maxTitleW = Math.max(20, w - 34 - badgeW - suffixW - 6);
            String clipped = this.font.plainSubstrByWidth(title, maxTitleW);
            graphics.text(this.font, clipped, textX, y + 10, titleColor, false);
            if (currentSuffix != null) {
                graphics.text(this.font, currentSuffix, textX + this.font.width(clipped), y + 10, COLOR_SUCCESS, false);
            }
        }
        graphics.text(this.font, badge, x + w - badgeW - 6, y + 10, selected ? COLOR_LABEL : COLOR_MUTED, false);
    }

    private void renderCapeList(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        graphics.fill(this.listX, this.listY, this.listX + this.listW, this.listY + this.listH, COLOR_PANEL_BG);
        graphics.outline(this.listX, this.listY, this.listW, this.listH, COLOR_PANEL_BORDER);
        if (this.listH < 12) {
            return;
        }

        if (this.sessionOffline) {
            graphics.textWithWordWrap(this.font, Component.translatable("skinmenu.cape.offline"),
                    this.listX + 10, this.listY + 14, this.listW - 20, COLOR_WARNING, false);
            return;
        }
        if (this.profileLoading && this.profileData == null) {
            graphics.centeredText(this.font, Component.translatable("skinmenu.cape.loading"),
                    this.listX + this.listW / 2, this.listY + this.listH / 2 - 4, COLOR_LABEL);
            return;
        }
        if (this.profileData == null) {
            graphics.centeredText(this.font, Component.literal("Could not load capes. Click Refresh to retry."),
                    this.listX + this.listW / 2, this.listY + this.listH / 2 - 4, COLOR_ERROR);
            return;
        }

        clampScrolls();
        int pad = 4;
        int innerW = this.listW - pad * 2 - (getCapeMaxScroll() > 0 ? 6 : 0);
        boolean insideList = isInsideList(mouseX, mouseY);
        CapeInfo activeCape = this.profileData.activeCape();

        graphics.enableScissor(this.listX + 1, this.listY + 1, this.listX + this.listW - 1, this.listY + this.listH - 1);
        try {
            int yCursor = this.listY + pad - (int) this.capeScrollOffset;

            boolean noneSelected = NO_CAPE_ID.equals(this.selectedCapeId);
            boolean noneActive = activeCape == null;
            boolean noneHovered = insideList && isInsideRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, CAPE_ROW_HEIGHT);
            drawCapeRow(graphics, this.listX + pad, yCursor, innerW, null, false,
                    Component.translatable("skinmenu.cape.none").getString(), noneActive, noneSelected, noneHovered);
            yCursor += CAPE_ROW_HEIGHT + ROW_GAP;

            for (CapeInfo cape : this.ownedCapes) {
                boolean selected = cape.id().equals(this.selectedCapeId);
                boolean hovered = insideList && isInsideRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, CAPE_ROW_HEIGHT);
                Identifier tex = this.capeTextureIds.get(cape.id());
                boolean loading = tex == null && this.loadingCapeIds.contains(cape.id());
                drawCapeRow(graphics, this.listX + pad, yCursor, innerW, tex, loading, cape.displayName(), cape.active(), selected, hovered);
                yCursor += CAPE_ROW_HEIGHT + ROW_GAP;
            }

            if (this.ownedCapes.isEmpty()) {
                int hintY = yCursor + 6;
                if (hintY + 16 < this.listY + this.listH) {
                    graphics.textWithWordWrap(this.font, Component.translatable("skinmenu.cape.empty"),
                            this.listX + pad + 4, hintY, innerW - 8, COLOR_MUTED, false);
                }
            }
        } finally {
            graphics.disableScissor();
        }
        drawScrollbar(graphics, this.listX + this.listW - 5, this.listY + 2, this.listH - 4, this.capeScrollOffset, getCapeMaxScroll());
    }

    private void drawCapeRow(
            GuiGraphicsExtractor graphics,
            int x,
            int y,
            int w,
            Identifier capeTex,
            boolean loading,
            String name,
            boolean activeOnAccount,
            boolean selected,
            boolean hovered
    ) {
        int bg = selected ? COLOR_ROW_SELECTED : (hovered ? COLOR_ROW_HOVER : COLOR_ROW_BG);
        graphics.fill(x, y, x + w, y + CAPE_ROW_HEIGHT, bg);
        if (selected) {
            graphics.outline(x, y, w, CAPE_ROW_HEIGHT, COLOR_WHITE);
        }

        int thumbX = x + 6;
        int thumbY = y + 4;
        if (capeTex != null) {
            int[] size = SkinMenuClient.skinManager().getTextureSize(capeTex);
            int texW = size[0];
            int texH = size[1];
            float scaleX = texW / 64.0f;
            float scaleY = texH / 32.0f;
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED,
                    capeTex,
                    thumbX,
                    thumbY,
                    1.0f * scaleX,
                    1.0f * scaleY,
                    18,
                    28,
                    Math.max(1, Math.round(10 * scaleX)),
                    Math.max(1, Math.round(16 * scaleY)),
                    texW,
                    texH
            );
            graphics.outline(thumbX, thumbY, 18, 28, 0x66000000);
        } else {
            graphics.fill(thumbX, thumbY, thumbX + 18, thumbY + 28, 0x44000000);
            graphics.outline(thumbX, thumbY, 18, 28, 0x80A0A0A0);
            if (loading) {
                graphics.centeredText(this.font, "...", thumbX + 9, thumbY + 10, COLOR_MUTED);
            }
        }

        String badge = activeOnAccount ? Component.translatable("skinmenu.cape.active").getString() : "";
        int badgeW = badge.isEmpty() ? 0 : this.font.width(badge);
        int textX = thumbX + 25;
        int maxTitleW = Math.max(20, w - 38 - badgeW - 6);
        String clipped = this.font.plainSubstrByWidth(name, maxTitleW);
        graphics.text(this.font, clipped, textX, y + 14, COLOR_WHITE, false);
        if (!badge.isEmpty()) {
            graphics.text(this.font, badge, x + w - badgeW - 6, y + 14, COLOR_SUCCESS, false);
        }
    }

    private void drawScrollbar(GuiGraphicsExtractor graphics, int x, int y, int height, double offset, double maxScroll) {
        if (maxScroll <= 0.0) {
            return;
        }
        graphics.fill(x, y, x + 3, y + height, COLOR_SCROLLBAR_TRACK);
        float visibleRatio = (float) height / (float) (height + maxScroll);
        int thumbH = Math.max(16, (int) (height * visibleRatio));
        int thumbY = y + (int) ((offset / maxScroll) * (height - thumbH));
        graphics.fill(x, thumbY, x + 3, thumbY + thumbH, COLOR_SCROLLBAR_THUMB);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (isRenaming()) {
            int boxX = this.renameBox.getX() - 2;
            int boxY = this.renameBox.getY() - 4;
            int boxW = this.renameBox.getWidth() + 4;
            if (event.button() == 0 && isInsideRect(event.x(), event.y(), boxX, boxY, boxW, 16)) {
                this.renameBox.mouseClicked(event, doubleClick);
                return true;
            }
            commitRename();
        }
        if (event.button() == 0 && isInsideList(event.x(), event.y())) {
            if (this.activeTab == Tab.SKIN && handleSkinListClick(event.x(), event.y())) {
                return true;
            }
            if (this.activeTab == Tab.CAPE && handleCapeListClick(event.x(), event.y())) {
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (isRenaming() && this.renameBox.mouseDragged(event, dragX, dragY)) {
            return true;
        }
        if (event.button() == 0 && this.pendingDragSkinId != null) {
            if (this.busy || this.activeTab != Tab.SKIN) {
                cancelSkinDrag();
                return false;
            }
            if (!this.dragReordering && Math.abs(event.y() - this.dragPressMouseY) >= DRAG_THRESHOLD_PX) {
                if (countNonCurrentSaved() >= 2) {
                    this.dragReordering = true;
                    cancelRename();
                } else {
                    cancelSkinDrag();
                    return false;
                }
            }
            if (this.dragReordering) {
                this.dragInsertGap = computeSkinDropGap(event.y());
                return true;
            }
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (event.button() == 0 && this.pendingDragSkinId != null) {
            String dragId = this.pendingDragSkinId;
            boolean wasReordering = this.dragReordering;
            int gap = this.dragInsertGap;
            boolean openRename = this.dragPressWasSelected && this.dragPressOnName && !wasReordering && !this.busy;
            cancelSkinDrag();
            if (wasReordering) {
                commitSkinReorder(dragId, gap);
                return true;
            }
            if (openRename && this.activeTab == Tab.SKIN) {
                openRenameForSkinId(dragId);
                return true;
            }
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == InputConstants.KEY_ESCAPE && (this.dragReordering || this.pendingDragSkinId != null)) {
            cancelSkinDrag();
            return true;
        }
        if (isRenaming()) {
            if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) {
                commitRename();
                return true;
            }
            if (event.key() == InputConstants.KEY_ESCAPE) {
                cancelRename();
                return true;
            }
            this.renameBox.keyPressed(event);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (isRenaming()) {
            this.renameBox.charTyped(event);
            return true;
        }
        return super.charTyped(event);
    }

    private boolean handleSkinListClick(double mouseX, double mouseY) {
        int pad = 4;
        int innerW = this.listW - pad * 2 - (getSkinMaxScroll() > 0 ? 6 : 0);
        int yCursor = this.listY + pad - (int) this.skinScrollOffset;

        if (hasSyntheticCurrentRow()) {
            if (isInsideRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, SKIN_ROW_HEIGHT)) {
                String currentLabel = currentRowLabel();
                String currentBadge = capitalizeVariant(getDisplayedModelVariant(null));
                if (CURRENT_SKIN_ID.equals(this.selectedSkinId) && !this.busy && isCurrentRowRenameable()
                        && isOverNameRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, currentLabel, currentBadge)) {
                    openRenameBox(CURRENT_SKIN_ID, currentLabel, currentBadge, this.listX + pad, yCursor, innerW);
                    return true;
                }
                this.selectedSkinId = CURRENT_SKIN_ID;
                updateButtonStates();
                return true;
            }
            yCursor += SKIN_ROW_HEIGHT + ROW_GAP;
        }

        for (SkinOption option : this.skinOptions) {
            if (isInsideRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, SKIN_ROW_HEIGHT)) {
                boolean wasSelected = option.id().equals(this.selectedSkinId);
                boolean onName = isOverNameRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, option.name(), option.badgeText());
                if (option.kind() == OptionKind.SAVED && !option.isCurrent() && !this.busy) {
                    this.pendingDragSkinId = option.id();
                    this.dragPressMouseY = mouseY;
                    this.dragPressWasSelected = wasSelected;
                    this.dragPressOnName = onName;
                    this.dragReordering = false;
                    this.dragInsertGap = -1;
                    this.dragLastFrameNanos = 0L;
                    this.selectedSkinId = option.id();
                    updateButtonStates();
                    return true;
                }
                if (wasSelected && !this.busy && onName) {
                    openRenameBox(option.id(), option.name(), option.badgeText(), this.listX + pad, yCursor, innerW);
                    return true;
                }
                this.selectedSkinId = option.id();
                ensureSelectedTextureLoaded();
                updateButtonStates();
                return true;
            }
            yCursor += SKIN_ROW_HEIGHT + ROW_GAP;
        }
        return false;
    }

    private void cancelSkinDrag() {
        this.pendingDragSkinId = null;
        this.dragReordering = false;
        this.dragInsertGap = -1;
        this.dragPressWasSelected = false;
        this.dragPressOnName = false;
        this.dragLastFrameNanos = 0L;
    }

    private int countNonCurrentSaved() {
        int count = 0;
        for (SkinOption option : this.skinOptions) {
            if (option.kind() == OptionKind.SAVED && !option.isCurrent()) {
                count++;
            }
        }
        return count;
    }

    private int findNonCurrentSavedIndex(String id) {
        if (id == null) {
            return -1;
        }
        int idx = 0;
        for (SkinOption option : this.skinOptions) {
            if (option.kind() == OptionKind.SAVED && !option.isCurrent()) {
                if (option.id().equals(id)) {
                    return idx;
                }
                idx++;
            }
        }
        return -1;
    }

    private int computeSkinDropGap(double mouseY) {
        int pad = 4;
        int yCursor = this.listY + pad - (int) this.skinScrollOffset;
        if (hasSyntheticCurrentRow()) {
            yCursor += SKIN_ROW_HEIGHT + ROW_GAP;
        }
        int savedIdx = 0;
        for (SkinOption option : this.skinOptions) {
            if (option.kind() == OptionKind.SAVED && !option.isCurrent()) {
                double midY = yCursor + SKIN_ROW_HEIGHT * 0.5;
                if (mouseY < midY) {
                    return savedIdx;
                }
                savedIdx++;
            }
            yCursor += SKIN_ROW_HEIGHT + ROW_GAP;
        }
        return savedIdx;
    }

    private void updateDragAutoScroll(int mouseY) {
        long now = System.nanoTime();
        double dt = 0.0;
        if (this.dragLastFrameNanos != 0L) {
            dt = Mth.clamp((now - this.dragLastFrameNanos) / 1_000_000_000.0, 0.0, 0.05);
        }
        this.dragLastFrameNanos = now;
        double maxScroll = getSkinMaxScroll();
        if (maxScroll <= 0.0 || dt <= 0.0) {
            return;
        }
        if (mouseY < this.listY + DRAG_SCROLL_EDGE_PX) {
            this.skinScrollOffset = Mth.clamp(this.skinScrollOffset - DRAG_SCROLL_SPEED_PX_PER_SEC * dt, 0.0, maxScroll);
        } else if (mouseY > this.listY + this.listH - DRAG_SCROLL_EDGE_PX) {
            this.skinScrollOffset = Mth.clamp(this.skinScrollOffset + DRAG_SCROLL_SPEED_PX_PER_SEC * dt, 0.0, maxScroll);
        }
    }

    private void commitSkinReorder(String draggedId, int gap) {
        List<String> nonCurrentSavedIds = new ArrayList<>();
        for (SkinOption option : this.skinOptions) {
            if (option.kind() == OptionKind.SAVED && !option.isCurrent()) {
                nonCurrentSavedIds.add(option.id());
            }
        }
        int srcIdx = nonCurrentSavedIds.indexOf(draggedId);
        if (srcIdx < 0 || nonCurrentSavedIds.size() < 2 || gap < 0 || gap > nonCurrentSavedIds.size()) {
            return;
        }
        if (gap == srcIdx || gap == srcIdx + 1) {
            return;
        }
        nonCurrentSavedIds.remove(srcIdx);
        int insertIdx = gap > srcIdx ? gap - 1 : gap;
        nonCurrentSavedIds.add(insertIdx, draggedId);
        if (SkinMenuClient.library().reorderSubset(nonCurrentSavedIds)) {
            this.savedSkins = SkinMenuClient.library().getEntries();
            rebuildSkinOptions();
            this.selectedSkinId = draggedId;
            updateButtonStates();
        }
    }

    private void openRenameForSkinId(String id) {
        int pad = 4;
        int innerW = this.listW - pad * 2 - (getSkinMaxScroll() > 0 ? 6 : 0);
        int yCursor = this.listY + pad - (int) this.skinScrollOffset;
        if (hasSyntheticCurrentRow()) {
            yCursor += SKIN_ROW_HEIGHT + ROW_GAP;
        }
        for (SkinOption option : this.skinOptions) {
            if (option.id().equals(id)) {
                openRenameBox(option.id(), option.name(), option.badgeText(), this.listX + pad, yCursor, innerW);
                return;
            }
            yCursor += SKIN_ROW_HEIGHT + ROW_GAP;
        }
    }

    private boolean isRenaming() {
        return this.renameBox != null && this.renamingSkinId != null;
    }

    private boolean isOverNameRect(double mouseX, double mouseY, int rowX, int rowY, int rowW, String label, String badge) {
        int textX = rowX + 30;
        int badgeW = this.font.width(badge);
        int maxTitleW = Math.max(20, rowW - 34 - badgeW - 6);
        String clipped = this.font.plainSubstrByWidth(label, maxTitleW);
        int hitW = Math.min(maxTitleW + 4, Math.max(24, this.font.width(clipped) + 4));
        return isInsideRect(mouseX, mouseY, textX - 2, rowY + 6, hitW, 16);
    }

    private void openRenameBox(String targetId, String initialValue, String badge, int rowX, int rowY, int rowW) {
        int badgeW = this.font.width(badge);
        int editX = rowX + 30;
        int editY = rowY + 10;
        int editW = Math.max(36, rowW - 34 - badgeW - 10);
        EditBox box = new EditBox(this.font, editX, editY, editW, 11, Component.empty());
        box.setMaxLength(MAX_SKIN_NAME_LENGTH);
        box.setBordered(false);
        box.setTextColor(COLOR_WHITE);
        box.setEditable(true);
        box.setValue(initialValue);
        box.setFocused(true);
        box.moveCursorToEnd(false);
        box.setHighlightPos(0);
        this.renameBox = box;
        this.renamingSkinId = targetId;
    }

    private void cancelRename() {
        this.renameBox = null;
        this.renamingSkinId = null;
    }

    private void commitRename() {
        if (!isRenaming()) {
            return;
        }
        String id = this.renamingSkinId;
        String rawValue = this.renameBox.getValue();
        cancelRename();

        if (rawValue == null) {
            return;
        }
        String trimmed = rawValue.trim();
        if (trimmed.isEmpty()) {
            return;
        }

        if (CURRENT_SKIN_ID.equals(id)) {
            if (!isCurrentRowRenameable() || trimmed.equals(currentRowLabel())) {
                return;
            }
            saveRemoteSkinAs(
                    this.activeAccountSkinUrl,
                    getDisplayedModelVariant(null),
                    trimmed,
                    CURRENT_SKIN_ID,
                    SkinCache.textureKeyForUrl(this.activeAccountSkinUrl)
            );
            return;
        }

        SkinOption option = findSkinOption(id);
        if (option == null || trimmed.equals(option.name())) {
            return;
        }

        if (option.kind() == OptionKind.SAVED) {
            SkinEntry updated = SkinMenuClient.library().rename(id, trimmed);
            if (updated != null) {
                this.savedSkins = SkinMenuClient.library().getEntries();
                rebuildSkinOptions();
                setTransientStatus(Component.translatable("skinmenu.status.renamed", updated.name()), COLOR_SUCCESS);
            }
            return;
        }

        CachedSkinEntry cached = option.cachedEntry();
        saveRemoteSkinAs(cached.url(), cached.variant(), trimmed, cached.id(), skinCacheKey(option));
    }

    private void saveRemoteSkinAs(
            String rawUrl,
            String variant,
            String name,
            String oldSlotId,
            String oldCachedKey
    ) {
        String normalizedUrl = SkinCache.normalizeTextureUrl(rawUrl);
        if (normalizedUrl == null) {
            return;
        }
        this.busy = true;
        setStatus(Component.translatable("skinmenu.status.saving_skin"), COLOR_LABEL);
        updateButtonStates();

        SkinMenuClient.services().downloadTexture(normalizedUrl).whenComplete((bytes, dlError) -> {
            if (this.minecraft == null) {
                return;
            }
            if (dlError != null || bytes == null) {
                Throwable cause = dlError != null ? MinecraftServicesClient.unwrapCause(dlError) : null;
                this.minecraft.execute(() -> {
                    this.busy = false;
                    if (!this.closed) {
                        setStatus(Component.literal(friendlyError(cause)), COLOR_ERROR);
                        updateButtonStates();
                    }
                });
                return;
            }

            CompletableFuture.supplyAsync(() -> {
                try {
                    SkinEntry saved = SkinMenuClient.library().saveBytes(bytes, name, variant, normalizedUrl);
                    SkinMenuClient.cache().removeByUrl(normalizedUrl);
                    return saved;
                } catch (IOException e) {
                    throw new CompletionException(e);
                }
            }).whenComplete((saved, saveError) -> {
                this.minecraft.execute(() -> {
                    this.busy = false;
                    if (saveError != null || saved == null) {
                        Throwable cause = saveError != null ? MinecraftServicesClient.unwrapCause(saveError) : null;
                        if (!this.closed) {
                            setStatus(Component.literal(friendlyError(cause)), COLOR_ERROR);
                            updateButtonStates();
                        }
                        return;
                    }

                    try {
                        Identifier newTexId = SkinMenuClient.skinManager().getOrRegisterSkinTexture(skinCacheKey(saved), bytes);
                        this.skinTextureIds.put(saved.id(), newTexId);
                        if (normalizedUrl.equals(this.activeAccountSkinUrl)) {
                            this.skinTextureIds.put(CURRENT_SKIN_ID, newTexId);
                        }
                    } catch (IOException e) {
                        SkinMenuClient.LOGGER.warn("Saved renamed skin, but failed to register local texture", e);
                    }
                    if (!CURRENT_SKIN_ID.equals(oldSlotId)) {
                        this.skinTextureIds.remove(oldSlotId);
                    }
                    if (oldCachedKey != null && !oldCachedKey.equals(skinCacheKey(saved))) {
                        this.failedTextureLoads.remove(oldCachedKey);
                        this.failedRemoteSlotIds.remove(oldSlotId);
                        SkinMenuClient.skinManager().releaseTexture(oldCachedKey);
                    }

                    this.savedSkins = SkinMenuClient.library().getEntries();
                    this.cachedSkins = SkinMenuClient.cache().getEntries();
                    rebuildSkinOptions();
                    if (!this.closed) {
                        this.selectedSkinId = saved.id();
                        setTransientStatus(Component.translatable("skinmenu.status.saved_from_cache", saved.name()), COLOR_SUCCESS);
                        updateButtonStates();
                    }
                });
            });
        });
    }

    private boolean handleCapeListClick(double mouseX, double mouseY) {
        if (this.sessionOffline || this.profileData == null) {
            return false;
        }
        int pad = 4;
        int innerW = this.listW - pad * 2 - (getCapeMaxScroll() > 0 ? 6 : 0);
        int yCursor = this.listY + pad - (int) this.capeScrollOffset;

        if (isInsideRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, CAPE_ROW_HEIGHT)) {
            this.selectedCapeId = NO_CAPE_ID;
            updateButtonStates();
            return true;
        }
        yCursor += CAPE_ROW_HEIGHT + ROW_GAP;

        for (CapeInfo cape : this.ownedCapes) {
            if (isInsideRect(mouseX, mouseY, this.listX + pad, yCursor, innerW, CAPE_ROW_HEIGHT)) {
                this.selectedCapeId = cape.id();
                updateButtonStates();
                return true;
            }
            yCursor += CAPE_ROW_HEIGHT + ROW_GAP;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (isInsideList(mouseX, mouseY)) {
            if (this.activeTab == Tab.SKIN) {
                if (isRenaming()) {
                    commitRename();
                }
                this.skinScrollOffset = Mth.clamp(this.skinScrollOffset - scrollY * 18.0, 0.0, getSkinMaxScroll());
                return true;
            }
            if (this.activeTab == Tab.CAPE) {
                this.capeScrollOffset = Mth.clamp(this.capeScrollOffset - scrollY * 22.0, 0.0, getCapeMaxScroll());
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private double getSkinMaxScroll() {
        int count = (hasSyntheticCurrentRow() ? 1 : 0) + this.skinOptions.size();
        int totalH = 8 + count * SKIN_ROW_HEIGHT + Math.max(0, count - 1) * ROW_GAP;
        return Math.max(0.0, totalH - this.listH);
    }

    private double getCapeMaxScroll() {
        int count = 1 + this.ownedCapes.size();
        int totalH = 8 + count * CAPE_ROW_HEIGHT + Math.max(0, count - 1) * ROW_GAP;
        return Math.max(0.0, totalH - this.listH);
    }

    private void clampScrolls() {
        this.skinScrollOffset = Mth.clamp(this.skinScrollOffset, 0.0, getSkinMaxScroll());
        this.capeScrollOffset = Mth.clamp(this.capeScrollOffset, 0.0, getCapeMaxScroll());
    }

    private boolean isInsideList(double mouseX, double mouseY) {
        return isInsideRect(mouseX, mouseY, this.listX, this.listY, this.listW, this.listH);
    }

    private static boolean isInsideRect(double mouseX, double mouseY, int x, int y, int w, int h) {
        return mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
    }

    private SkinOption findSkinOption(String id) {
        if (id == null || CURRENT_SKIN_ID.equals(id)) {
            return null;
        }
        for (SkinOption option : this.skinOptions) {
            if (option.id().equals(id)) {
                return option;
            }
        }
        return null;
    }

    private CapeInfo findCapeInfo(String id) {
        if (id == null || NO_CAPE_ID.equals(id)) {
            return null;
        }
        for (CapeInfo cape : this.ownedCapes) {
            if (cape.id().equals(id)) {
                return cape;
            }
        }
        return null;
    }

    private String truncateWithEllipsis(String text, int maxW) {
        if (this.font.width(text) <= maxW) {
            return text;
        }
        String ellipsis = "...";
        int ellipsisW = this.font.width(ellipsis);
        return this.font.plainSubstrByWidth(text, Math.max(0, maxW - ellipsisW)) + ellipsis;
    }

    private void setStatus(Component message, int color) {
        this.statusMessage = message;
        this.statusColor = color;
        this.statusSetAtNanos = 0L;
        this.statusDurationNanos = 0L;
        this.cachedStatusMaxW = -1;
    }

    private void setTransientStatus(Component message, int color) {
        this.statusMessage = message;
        this.statusColor = color;
        this.statusSetAtNanos = System.nanoTime();
        this.statusDurationNanos = STATUS_TRANSIENT_NANOS;
        this.cachedStatusMaxW = -1;
    }

    private void clearStatus() {
        this.statusMessage = Component.empty();
        this.statusColor = COLOR_LABEL;
        this.statusSetAtNanos = 0L;
        this.statusDurationNanos = 0L;
        this.cachedStatusMaxW = -1;
    }

    private static String skinCacheKey(SkinEntry entry) {
        return "saved_" + entry.id() + "_" + entry.addedAt();
    }

    private static String skinCacheKey(SkinOption option) {
        return option.kind() == OptionKind.SAVED
                ? skinCacheKey(option.savedEntry())
                : SkinCache.textureKeyForUrl(option.cachedEntry().url());
    }

    private static String capeTextureKey(CapeInfo cape) {
        return "remote_cape_" + cape.id() + "_" + Integer.toHexString(cape.url().hashCode());
    }

    private static String capitalizeVariant(String variant) {
        return "slim".equalsIgnoreCase(variant) ? "Slim" : "Classic";
    }

    private static String friendlyError(Throwable error) {
        if (error == null || error.getMessage() == null || error.getMessage().isBlank()) {
            return "Request failed. Check connection.";
        }
        return error.getMessage();
    }

    @Override
    public void removed() {
        this.closed = true;
        while (!this.pendingUploads.isEmpty()) {
            PendingUpload upload = this.pendingUploads.removeFirst();
            this.pendingTextureLoads.remove(upload.key());
            upload.image().close();
        }
        this.pendingRemoteSlotIds.clear();
        this.loadingCapeIds.clear();
        cancelRename();
        cancelSkinDrag();
        super.removed();
    }
}
