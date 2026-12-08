package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.ExternalModuleProvider;
import org.levimc.launcher.core.mods.inbuilt.InbuiltModuleProvider;
import org.levimc.launcher.core.mods.inbuilt.UnifiedMod;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import androidx.core.content.ContextCompat;

public class ModMenuOverlay {
    private enum ModuleFilter { ALL, FAVORITES, ENABLED, INBUILT, EXTERNAL }

    private static final long SESSION_START = android.os.SystemClock.elapsedRealtime();
    private static final int COLOR_SEG_ON = 0xFFF2F4FA;
    private static final int COLOR_SEG_OFF = 0xFFB5BBCC;

    private final Activity activity;
    private View overlayView;
    private WindowManager windowManager;
    private WindowManager.LayoutParams wmParams;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean isShowing = false;

    private RecyclerView modsRecycler;
    private ModMenuAdapter adapter;
    private EditText searchInput;
    private ImageButton clearSearchBtn;
    private TextView navModules, navSettings, navHudEditor;
    private TextView filterAll, filterFavorites, filterEnabled, filterInbuilt, filterExternal;
    private TextView moduleCountText, emptyStateText, activeModulesText;
    private View settingsContainer, modulesContainer, filterBar, emptyState;
    private View modInspector;
    private ImageView inspectorIcon;
    private TextView inspectorName, inspectorStatus, inspectorAllOptions;
    private ViewGroup inspectorOptions;
    private Switch notificationsSwitch, pauseMenuOnlySwitch, compactPanelSwitch, hapticsSwitch, lockHandleSwitch, hudSnapSwitch;
    private GridLayoutManager gridLayoutManager;
    private int moduleColumns = 2;
    private SeekBar modMenuOpacitySeekBar, modMenuButtonOpacitySeekBar, handleSizeSeekBar, hudButtonSizeSeekBar;
    private TextView modMenuOpacityText, modMenuButtonOpacityText, handleSizeText, hudButtonSizeText, hudScaleText;
    private TextView sideLeft, sideRight;
    private ImageButton hudLockButton;
    private boolean updatingHudButtonSize = false;
    private boolean bindingSettings = false;
    private String selectedKey;

    private List<UnifiedMod> allMods = new ArrayList<>();
    private List<UnifiedMod> filteredMods = new ArrayList<>();
    private final Set<String> favoriteKeys = new HashSet<>();
    private ModuleFilter activeFilter = ModuleFilter.ALL;

    private ModMenuCallback callback;
    private ModNotificationManager notificationManager;

    private void crossfade(View view) {
        view.setAlpha(0f);
        view.setTranslationX(30f);
        view.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(250)
            .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f))
            .start();
    }

    private void animateMenuEnter(final View menuContainer) {
        menuContainer.setAlpha(0f);
        menuContainer.setScaleX(0.85f);
        menuContainer.setScaleY(0.85f);
        
        menuContainer.post(() -> {
            menuContainer.setPivotX(menuContainer.getWidth() / 2f);
            menuContainer.setPivotY(menuContainer.getHeight() / 2f);
            
            int opacity = InbuiltModManager.getInstance(activity).getModMenuOpacity();
            float targetAlpha = opacity / 100f;
            
            menuContainer.animate()
                .alpha(targetAlpha)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f))
                .withLayer()
                .start();
        });
    }
    
    private void animateMenuExit(final View menuContainer, Runnable onEnd) {
        menuContainer.setPivotX(menuContainer.getWidth() / 2f);
        menuContainer.setPivotY(menuContainer.getHeight() / 2f);
        
        menuContainer.animate()
            .alpha(0f)
            .scaleX(0.85f)
            .scaleY(0.85f)
            .setDuration(180)
            .setInterpolator(new android.view.animation.AccelerateInterpolator(1.5f))
            .withLayer()
            .setListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    menuContainer.animate().setListener(null);
                    onEnd.run();
                }
            })
            .start();
    }

    private int getAccentColor() {
        return ContextCompat.getColor(activity, R.color.overlay_accent2);
    }

    public interface ModMenuCallback {
        void onModToggled(String modId, boolean enabled);
        void onButtonOpacityChanged(int opacity);
        default void onHandleSettingsChanged() {}
    }

    public ModMenuOverlay(Activity activity) {
        this.activity = activity;
        this.windowManager = (WindowManager) activity.getSystemService(Activity.WINDOW_SERVICE);
        this.notificationManager = new ModNotificationManager(activity);
    }

    public void setCallback(ModMenuCallback callback) {
        this.callback = callback;
    }

    public void show() {
        if (isShowing) {
            refreshMods();
            return;
        }
        showInternal();
    }

    /** Opens the menu straight on the full options page of one module. */
    public void showModuleOptions(String stableKey) {
        show();
        if (overlayView == null) return;
        for (UnifiedMod mod : allMods) {
            if (mod.getStableKey().equals(stableKey)) {
                if (mod.hasConfig()) showConfigSection(mod); else selectMod(mod);
                return;
            }
        }
    }

    public int getActiveCount() {
        int count = 0;
        for (UnifiedMod mod : allMods) if (mod.isEnabled()) count++;
        return count;
    }

    private void showInternal() {
        if (isShowing || activity.isFinishing() || activity.isDestroyed()) return;
        
        try {
            overlayView = LayoutInflater.from(activity).inflate(R.layout.overlay_mod_menu, null);
            
            int uiOptions = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            overlayView.setSystemUiVisibility(uiOptions);
            
            overlayView.setOnSystemUiVisibilityChangeListener(visibility -> {
                if ((visibility & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
                    if (overlayView != null) {
                        overlayView.setSystemUiVisibility(uiOptions);
                    }
                }
            });
            
            setupViews();
            loadMods();
            
            wmParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.TRANSLUCENT
            );
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                wmParams.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            wmParams.gravity = Gravity.CENTER;
            wmParams.token = activity.getWindow().getDecorView().getWindowToken();
            
            windowManager.addView(overlayView, wmParams);
            isShowing = true;
            
            overlayView.setAlpha(0f);
            overlayView.animate().alpha(1f).setDuration(220).start();
            
            View menuContainer = overlayView.findViewById(R.id.mod_menu_container);
            if (menuContainer != null) {
                animateMenuEnter(menuContainer);
            }
        } catch (Exception e) {
            showFallback();
        }
    }
    
    private void showFallback() {
        if (isShowing) return;
        ViewGroup rootView = activity.findViewById(android.R.id.content);
        if (rootView == null) return;
        
        overlayView = LayoutInflater.from(activity).inflate(R.layout.overlay_mod_menu, null);
        setupViews();
        loadMods();
        
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        );
        rootView.addView(overlayView, params);
        isShowing = true;
        wmParams = null;
        
        overlayView.setAlpha(0f);
        overlayView.animate().alpha(1f).setDuration(220).start();
        
        View menuContainer = overlayView.findViewById(R.id.mod_menu_container);
        if (menuContainer != null) {
            animateMenuEnter(menuContainer);
        }
    }
    
    private void setupViews() {
        View menuContainer = overlayView.findViewById(R.id.mod_menu_container);
        InbuiltModManager modManager = InbuiltModManager.getInstance(activity);
        ImageButton closeBtn = overlayView.findViewById(R.id.btn_close_menu);
        ImageButton minimizeBtn = overlayView.findViewById(R.id.btn_minimize);
        searchInput = overlayView.findViewById(R.id.search_input);
        clearSearchBtn = overlayView.findViewById(R.id.btn_clear_search);
        modsRecycler = overlayView.findViewById(R.id.mods_grid_recycler);
        navModules = overlayView.findViewById(R.id.nav_modules);
        navSettings = overlayView.findViewById(R.id.nav_settings);
        navHudEditor = overlayView.findViewById(R.id.nav_hud_editor);
        filterAll = overlayView.findViewById(R.id.filter_all);
        filterFavorites = overlayView.findViewById(R.id.filter_favorites);
        filterEnabled = overlayView.findViewById(R.id.filter_enabled);
        filterInbuilt = overlayView.findViewById(R.id.filter_inbuilt);
        filterExternal = overlayView.findViewById(R.id.filter_external);
        moduleCountText = overlayView.findViewById(R.id.module_count_text);
        activeModulesText = overlayView.findViewById(R.id.active_modules_text);
        filterBar = overlayView.findViewById(R.id.filter_bar);
        settingsContainer = overlayView.findViewById(R.id.settings_container);
        modulesContainer = overlayView.findViewById(R.id.modules_container);
        emptyState = overlayView.findViewById(R.id.empty_state);
        emptyStateText = overlayView.findViewById(R.id.empty_state_text);
        modInspector = overlayView.findViewById(R.id.mod_inspector);
        inspectorIcon = overlayView.findViewById(R.id.inspector_icon);
        inspectorName = overlayView.findViewById(R.id.inspector_name);
        inspectorStatus = overlayView.findViewById(R.id.inspector_status);
        inspectorOptions = overlayView.findViewById(R.id.inspector_options);
        inspectorAllOptions = overlayView.findViewById(R.id.btn_inspector_all);
        notificationsSwitch = overlayView.findViewById(R.id.switch_notifications);
        pauseMenuOnlySwitch = overlayView.findViewById(R.id.switch_pause_menu_only);
        compactPanelSwitch = overlayView.findViewById(R.id.switch_compact_panel);
        hapticsSwitch = overlayView.findViewById(R.id.switch_haptics);
        lockHandleSwitch = overlayView.findViewById(R.id.switch_lock_handle);
        hudSnapSwitch = overlayView.findViewById(R.id.switch_hud_snap);
        modMenuOpacitySeekBar = overlayView.findViewById(R.id.seekbar_mod_menu_opacity);
        modMenuOpacityText = overlayView.findViewById(R.id.text_mod_menu_opacity);
        modMenuButtonOpacitySeekBar = overlayView.findViewById(R.id.seekbar_mod_menu_button_opacity);
        modMenuButtonOpacityText = overlayView.findViewById(R.id.text_mod_menu_button_opacity);
        handleSizeSeekBar = overlayView.findViewById(R.id.seekbar_handle_size);
        handleSizeText = overlayView.findViewById(R.id.text_handle_size);
        sideLeft = overlayView.findViewById(R.id.side_left);
        sideRight = overlayView.findViewById(R.id.side_right);
        hudButtonSizeSeekBar = overlayView.findViewById(R.id.seekbar_hud_button_size);
        hudButtonSizeText = overlayView.findViewById(R.id.text_hud_button_size);
        hudScaleText = overlayView.findViewById(R.id.text_hud_scale);
        hudLockButton = overlayView.findViewById(R.id.btn_hud_lock);
        View hudEditorTools = overlayView.findViewById(R.id.hud_editor_tools);

        android.widget.Chronometer sessionTimer = overlayView.findViewById(R.id.session_timer);
        if (sessionTimer != null) {
            sessionTimer.setBase(SESSION_START);
            sessionTimer.start();
        }

        // Quick actions: enable all favorites / disable everything.
        overlayView.findViewById(R.id.btn_enable_favorites)
                .setOnClickListener(v -> setModulesEnabled(true, true));
        overlayView.findViewById(R.id.btn_disable_all)
                .setOnClickListener(v -> new android.app.AlertDialog.Builder(activity)
                        .setTitle(R.string.mod_menu_disable_all_title)
                        .setMessage(R.string.mod_menu_disable_all_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.mod_menu_disable_all_confirm,
                                (dialog, which) -> setModulesEnabled(false, false))
                        .show());

        // Window chrome
        overlayView.setOnClickListener(v -> {
            if (hudEditorTools == null || hudEditorTools.getVisibility() != View.VISIBLE) hide();
        });
        menuContainer.setOnClickListener(v -> {});
        if (hudEditorTools != null) hudEditorTools.setOnClickListener(v -> {});
        closeBtn.setOnClickListener(v -> hide());
        minimizeBtn.setOnClickListener(v -> {
            boolean compact = !modManager.isCompactPanel();
            modManager.setCompactPanel(compact);
            if (compactPanelSwitch != null) compactPanelSwitch.setChecked(compact);
            applyPanelMode();
        });

        // Tabs
        navModules.setOnClickListener(v -> showModulesSection());
        navSettings.setOnClickListener(v -> showSettingsSection());
        navHudEditor.setOnClickListener(v -> enterHudEditorMode(menuContainer, hudEditorTools));
        View back = overlayView.findViewById(R.id.btn_back_to_modules);
        if (back != null) back.setOnClickListener(v -> showModulesSection());

        // Search
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                applyFilters();
                clearSearchBtn.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        clearSearchBtn.setOnClickListener(v -> {
            searchInput.setText("");
            clearSearchBtn.setVisibility(View.GONE);
        });
        setupFilterButtons();

        setupSettings(modManager);
        setupHudEditor(menuContainer, hudEditorTools, modManager);

        // Pill grid
        adapter = new ModMenuAdapter();
        gridLayoutManager = new GridLayoutManager(activity, moduleColumns);
        modsRecycler.setLayoutManager(gridLayoutManager);
        modsRecycler.setItemAnimator(null);
        applyPanelMode();
        applyMenuOpacity();
        adapter.setOnModActionListener(new ModMenuAdapter.OnModActionListener() {
            @Override
            public void onToggle(UnifiedMod mod, boolean enabled) {
                mod.applyEnabled(enabled);
                buzz();
                selectMod(mod);
                updateCounts();
                if (modManager.isNotificationsEnabled()) {
                    notificationManager.show(mod.getName(), mod.getStableKey(), enabled, getActiveCount());
                }
                if (callback != null) callback.onModToggled(mod.getStableKey(), enabled);
                if (activeFilter == ModuleFilter.ENABLED) applyFilters();
            }

            @Override
            public void onConfig(UnifiedMod mod) {
                showConfigSection(mod);
            }

            @Override
            public void onFavoriteChanged(UnifiedMod mod, boolean favorite) {
                modManager.setModFavorite(mod.getStableKey(), favorite);
                if (favorite) favoriteKeys.add(mod.getStableKey()); else favoriteKeys.remove(mod.getStableKey());
                buzz();
                if (callback != null) callback.onHandleSettingsChanged();
                applyFilters();
            }

            @Override
            public void onSelect(UnifiedMod mod) {
                buzz();
                selectMod(mod);
            }
        });
        modsRecycler.setAdapter(adapter);
        inspectorAllOptions.setOnClickListener(v -> {
            UnifiedMod mod = findSelectedMod();
            if (mod != null) showConfigSection(mod);
        });

        showModulesSection();
    }

    // ---------------------------------------------------------------- settings

    private void setupSettings(InbuiltModManager modManager) {
        bindSettingsFromPrefs(modManager);

        notificationsSwitch.setOnCheckedChangeListener((b, c) -> { if (!bindingSettings) modManager.setNotificationsEnabled(c); });
        pauseMenuOnlySwitch.setOnCheckedChangeListener((b, c) -> { if (!bindingSettings) modManager.setPauseMenuOnly(c); });
        compactPanelSwitch.setOnCheckedChangeListener((b, c) -> {
            if (bindingSettings) return;
            modManager.setCompactPanel(c);
            applyPanelMode();
        });
        hapticsSwitch.setOnCheckedChangeListener((b, c) -> {
            if (bindingSettings) return;
            modManager.setHapticsEnabled(c);
            if (c) buzz();
        });
        lockHandleSwitch.setOnCheckedChangeListener((b, c) -> {
            if (bindingSettings) return;
            modManager.setHandleLocked(c);
            if (callback != null) callback.onHandleSettingsChanged();
        });

        modMenuOpacitySeekBar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override void onUser(int progress) {
                modMenuOpacityText.setText(activity.getString(R.string.mod_menu_percent_value, progress));
                modManager.setModMenuOpacity(progress);
                applyMenuOpacity();
            }
        });
        modMenuButtonOpacitySeekBar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override void onUser(int progress) {
                modMenuButtonOpacityText.setText(activity.getString(R.string.mod_menu_percent_value, progress));
                modManager.setModMenuButtonOpacity(progress);
                if (callback != null) callback.onButtonOpacityChanged(progress);
            }
        });
        handleSizeSeekBar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override void onUser(int progress) {
                handleSizeText.setText(progress + " dp");
                modManager.setHandleSize(progress);
                if (callback != null) callback.onHandleSettingsChanged();
            }
        });
        sideLeft.setOnClickListener(v -> setHandleSide(modManager, false));
        sideRight.setOnClickListener(v -> setHandleSide(modManager, true));

        overlayView.findViewById(R.id.btn_reset_defaults).setOnClickListener(v -> {
            modManager.resetMenuSettingsToDefaults();
            bindSettingsFromPrefs(modManager);
            applyMenuOpacity();
            applyPanelMode();
            if (callback != null) {
                callback.onButtonOpacityChanged(modManager.getModMenuButtonOpacity());
                callback.onHandleSettingsChanged();
            }
            buzz();
        });
    }

    private void bindSettingsFromPrefs(InbuiltModManager modManager) {
        bindingSettings = true;
        notificationsSwitch.setChecked(modManager.isNotificationsEnabled());
        pauseMenuOnlySwitch.setChecked(modManager.isPauseMenuOnly());
        compactPanelSwitch.setChecked(modManager.isCompactPanel());
        hapticsSwitch.setChecked(modManager.isHapticsEnabled());
        lockHandleSwitch.setChecked(modManager.isHandleLocked());
        int menuOpacity = modManager.getModMenuOpacity();
        modMenuOpacitySeekBar.setProgress(menuOpacity);
        modMenuOpacityText.setText(activity.getString(R.string.mod_menu_percent_value, menuOpacity));
        int buttonOpacity = modManager.getModMenuButtonOpacity();
        modMenuButtonOpacitySeekBar.setProgress(buttonOpacity);
        modMenuButtonOpacityText.setText(activity.getString(R.string.mod_menu_percent_value, buttonOpacity));
        handleSizeSeekBar.setProgress(modManager.getHandleSize());
        handleSizeText.setText(modManager.getHandleSize() + " dp");
        updateSideSegment(modManager.isHandleOnRight());
        bindingSettings = false;
    }

    private void setHandleSide(InbuiltModManager modManager, boolean right) {
        modManager.setHandleOnRight(right);
        updateSideSegment(right);
        buzz();
        if (callback != null) callback.onHandleSettingsChanged();
    }

    private void updateSideSegment(boolean right) {
        styleSegment(sideRight, right);
        styleSegment(sideLeft, !right);
    }

    private void styleSegment(TextView view, boolean selected) {
        if (view == null) return;
        view.setBackgroundResource(selected ? R.drawable.bg_hud_seg_selected : android.R.color.transparent);
        view.setTextColor(selected ? COLOR_SEG_ON : COLOR_SEG_OFF);
    }

    private abstract static class SimpleSeek implements SeekBar.OnSeekBarChangeListener {
        abstract void onUser(int progress);
        @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) { if (fromUser) onUser(progress); }
        @Override public void onStartTrackingTouch(SeekBar seekBar) {}
        @Override public void onStopTrackingTouch(SeekBar seekBar) {}
    }

    // ------------------------------------------------------------ HUD editor

    private void setupHudEditor(View menuContainer, View hudEditorTools, InbuiltModManager modManager) {
        hudButtonSizeSeekBar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override void onUser(int progress) {
                if (updatingHudButtonSize) return;
                applyHudEditorSize(progress);
            }
        });
        overlayView.findViewById(R.id.btn_hud_minus).setOnClickListener(v -> applyHudEditorSize(currentHudSize() - 2));
        overlayView.findViewById(R.id.btn_hud_plus).setOnClickListener(v -> applyHudEditorSize(currentHudSize() + 2));
        overlayView.findViewById(R.id.btn_hud_save).setOnClickListener(v -> exitHudEditorMode(menuContainer, hudEditorTools));
        overlayView.findViewById(R.id.btn_hud_cancel).setOnClickListener(v -> exitHudEditorMode(menuContainer, hudEditorTools));
        overlayView.findViewById(R.id.btn_hud_reset).setOnClickListener(v -> {
            InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
            if (manager != null) manager.resetAllPositionsToCenter();
        });
        hudSnapSwitch.setChecked(modManager.isHudSnapEnabled());
        hudSnapSwitch.setOnCheckedChangeListener((b, c) -> modManager.setHudSnapEnabled(c));
        hudLockButton.setOnClickListener(v -> {
            InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
            if (manager != null && manager.toggleSelectedHudEditorLock() != null) {
                buzz();
                updateHudLockButton();
            }
        });
        updateHudEditorSizeControls(0);
    }

    private int currentHudSize() {
        InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
        int size = manager != null ? manager.getSelectedHudEditorButtonSize() : 0;
        return size > 0 ? size : hudButtonSizeSeekBar.getProgress();
    }

    private void applyHudEditorSize(int size) {
        int clamped = Math.max(20, Math.min(100, size));
        InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
        if (manager != null) manager.setSelectedHudEditorButtonSize(clamped);
        updateHudEditorSizeControls(clamped);
    }

    private void updateHudLockButton() {
        if (hudLockButton == null) return;
        InbuiltOverlayManager manager = InbuiltOverlayManager.getInstance();
        boolean locked = manager != null && manager.isSelectedHudEditorLocked();
        hudLockButton.setBackgroundResource(locked ? R.drawable.bg_rail_btn_on : R.drawable.bg_rail_btn_off);
        hudLockButton.setImageTintList(ColorStateList.valueOf(locked ? 0xFFFFFFFF : 0xFFB5BBCC));
    }

    private void enterHudEditorMode(View modMenuContainer, View hudEditorTools) {
        setActiveTab(navHudEditor);
        if (modMenuContainer != null) modMenuContainer.setVisibility(View.GONE);
        if (hudEditorTools != null) {
            hudEditorTools.setVisibility(View.VISIBLE);
            crossfade(hudEditorTools);
        }
        if (overlayView != null) {
            overlayView.setBackgroundColor(android.graphics.Color.TRANSPARENT);
            overlayView.setClickable(false);
        }
        if (wmParams != null && windowManager != null) {
            wmParams.width = WindowManager.LayoutParams.WRAP_CONTENT;
            wmParams.height = WindowManager.LayoutParams.WRAP_CONTENT;
            wmParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            windowManager.updateViewLayout(overlayView, wmParams);
        }
        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        if (overlayManager != null) {
            overlayManager.setHudEditorSelectionListener(size -> {
                updateHudEditorSizeControls(size);
                updateHudLockButton();
            });
            overlayManager.setHudEditorMode(true);
        }
        updateHudLockButton();
    }

    private void exitHudEditorMode(View modMenuContainer, View hudEditorTools) {
        if (hudEditorTools != null) hudEditorTools.setVisibility(View.GONE);
        if (overlayView != null) {
            overlayView.setBackgroundColor(ContextCompat.getColor(activity, R.color.overlay_scrim));
            overlayView.setClickable(true);
        }
        if (wmParams != null && windowManager != null) {
            wmParams.width = WindowManager.LayoutParams.MATCH_PARENT;
            wmParams.height = WindowManager.LayoutParams.MATCH_PARENT;
            wmParams.gravity = Gravity.CENTER;
            windowManager.updateViewLayout(overlayView, wmParams);
        }
        if (modMenuContainer != null) {
            modMenuContainer.setVisibility(View.VISIBLE);
            animateMenuEnter(modMenuContainer);
        }
        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        if (overlayManager != null) {
            overlayManager.setHudEditorMode(false);
            overlayManager.setHudEditorSelectionListener(null);
        }
        showModulesSection();
    }

    private void updateHudEditorSizeControls(int sizeDp) {
        if (hudButtonSizeSeekBar == null) return;
        boolean hasSelection = sizeDp > 0;
        hudButtonSizeSeekBar.setEnabled(hasSelection);
        if (hudScaleText != null) hudScaleText.setText(hasSelection ? sizeDp + " dp" : "—");
        if (!hasSelection) {
            updateHudButtonSizeText(0);
            return;
        }
        updatingHudButtonSize = true;
        hudButtonSizeSeekBar.setProgress(sizeDp);
        updatingHudButtonSize = false;
        updateHudButtonSizeText(sizeDp);
    }

    private void updateHudButtonSizeText(int size) {
        if (hudButtonSizeText == null) return;
        hudButtonSizeText.setText(size <= 0
                ? activity.getString(R.string.overlay_button_size)
                : activity.getString(R.string.overlay_button_size_value, size));
    }

    // -------------------------------------------------------------- sections

    private void setSectionChrome(boolean modules, boolean config) {
        if (overlayView == null) return;
        View configHeader = overlayView.findViewById(R.id.config_header);
        View configContainer = overlayView.findViewById(R.id.mod_config_container);
        if (filterBar != null) filterBar.setVisibility(modules ? View.VISIBLE : View.GONE);
        if (configHeader != null) configHeader.setVisibility(config ? View.VISIBLE : View.GONE);
        if (configContainer != null) configContainer.setVisibility(config ? View.VISIBLE : View.GONE);
        if (config && configContainer != null) crossfade(configContainer);
    }

    private void showModulesSection() {
        setActiveTab(navModules);
        settingsContainer.setVisibility(View.GONE);
        if (modulesContainer.getVisibility() != View.VISIBLE) {
            modulesContainer.setVisibility(View.VISIBLE);
            crossfade(modulesContainer);
        }
        setSectionChrome(true, false);
    }

    private void showSettingsSection() {
        setActiveTab(navSettings);
        modulesContainer.setVisibility(View.GONE);
        if (settingsContainer.getVisibility() != View.VISIBLE) {
            settingsContainer.setVisibility(View.VISIBLE);
            crossfade(settingsContainer);
        }
        setSectionChrome(false, false);
    }

    private void showConfigSection(UnifiedMod mod) {
        setActiveTab(null);
        modulesContainer.setVisibility(View.GONE);
        settingsContainer.setVisibility(View.GONE);
        setSectionChrome(false, true);
        TextView configTitle = overlayView.findViewById(R.id.config_title);
        ViewGroup content = overlayView.findViewById(R.id.mod_config_content);
        if (configTitle != null) configTitle.setText(mod.getName());
        if (content != null) {
            ModConfigView.render(activity, content, mod, () -> {
                InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
                if (overlayManager != null) overlayManager.applyConfigurationChanges(mod.getId());
            });
        }
    }

    private void setActiveTab(TextView active) {
        updateTab(navModules, active == navModules);
        updateTab(navHudEditor, active == navHudEditor);
        updateTab(navSettings, active == navSettings);
    }

    private void updateTab(TextView view, boolean selected) {
        if (view == null) return;
        int color = selected ? COLOR_SEG_ON : COLOR_SEG_OFF;
        view.setTextColor(color);
        view.setCompoundDrawableTintList(ColorStateList.valueOf(selected ? COLOR_SEG_ON : 0xFF7C8396));
        view.setBackgroundResource(selected ? R.drawable.bg_hud_seg_selected : android.R.color.transparent);
    }

    // ------------------------------------------------------------- inspector

    private UnifiedMod findSelectedMod() {
        if (selectedKey == null) return null;
        for (UnifiedMod mod : allMods) if (mod.getStableKey().equals(selectedKey)) return mod;
        return null;
    }

    private void selectMod(UnifiedMod mod) {
        boolean changed = mod == null ? selectedKey != null : !mod.getStableKey().equals(selectedKey);
        selectedKey = mod != null ? mod.getStableKey() : null;
        if (adapter != null) adapter.setSelectedKey(selectedKey);
        if (changed) renderInspectorOptions(mod);
        updateInspectorHeader(mod);
    }

    private void updateInspectorHeader(UnifiedMod mod) {
        if (modInspector == null) return;
        if (mod == null) {
            modInspector.setVisibility(View.GONE);
            return;
        }
        modInspector.setVisibility(View.VISIBLE);
        inspectorName.setText(mod.getName());
        inspectorIcon.setImageResource(mod.getSource() == UnifiedMod.Source.INBUILT
                ? ModIconHelper.getModIcon(mod.getId()) : R.drawable.ic_modules);
        inspectorIcon.setImageTintList(ColorStateList.valueOf(0xFFB4AAFF));
        String kind = mod.getSource() == UnifiedMod.Source.INBUILT
                ? activity.getString(R.string.mod_menu_filter_inbuilt).toLowerCase(Locale.ROOT)
                : activity.getString(R.string.mod_menu_filter_external).toLowerCase(Locale.ROOT);
        inspectorStatus.setText(activity.getString(
                mod.isEnabled() ? R.string.mod_menu_inspector_on : R.string.mod_menu_inspector_off, kind));
        inspectorStatus.setTextColor(mod.isEnabled() ? 0xFF3EE6A0 : 0xFF7C8396);
        inspectorAllOptions.setVisibility(mod.hasConfig() ? View.VISIBLE : View.GONE);
    }

    private void renderInspectorOptions(UnifiedMod mod) {
        if (inspectorOptions == null) return;
        inspectorOptions.removeAllViews();
        if (mod == null) return;
        if (mod.hasConfig() && !mod.getConfigEntries().isEmpty()) {
            ModConfigView.render(activity, inspectorOptions, mod, () -> {
                InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
                if (overlayManager != null) overlayManager.applyConfigurationChanges(mod.getId());
            });
        } else {
            TextView description = new TextView(activity);
            String text = mod.getDescription();
            description.setText(text != null ? text.trim() : "");
            description.setTextColor(0xFF7C8396);
            description.setTextSize(10f);
            inspectorOptions.addView(description);
        }
    }

    // ------------------------------------------------------ bulk / filtering

    /** Applies a bulk state change through each module's normal handler, so native and
     * inbuilt modules keep using their existing enable/disable paths. */
    private void setModulesEnabled(boolean enabled, boolean favoritesOnly) {
        int matched = 0;
        int changed = 0;
        for (UnifiedMod mod : allMods) {
            if (favoritesOnly && !isFavorite(mod)) continue;
            matched++;
            if (mod.isEnabled() == enabled) continue;
            mod.applyEnabled(enabled);
            changed++;
            if (callback != null) callback.onModToggled(mod.getStableKey(), enabled);
        }
        if (favoritesOnly && matched == 0) {
            Toast.makeText(activity, R.string.mod_menu_bulk_no_favorites, Toast.LENGTH_SHORT).show();
        } else if (changed == 0) {
            Toast.makeText(activity, R.string.mod_menu_bulk_no_changes, Toast.LENGTH_SHORT).show();
        } else if (favoritesOnly) {
            Toast.makeText(activity, activity.getString(R.string.mod_menu_bulk_favorites_enabled, changed), Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(activity, activity.getString(R.string.mod_menu_bulk_all_disabled, changed), Toast.LENGTH_SHORT).show();
        }
        applyFilters();
        UnifiedMod selected = findSelectedMod();
        if (selected != null) updateInspectorHeader(selected);
    }

    private void setupFilterButtons() {
        filterAll.setOnClickListener(v -> setModuleFilter(ModuleFilter.ALL));
        filterFavorites.setOnClickListener(v -> setModuleFilter(ModuleFilter.FAVORITES));
        filterEnabled.setOnClickListener(v -> setModuleFilter(ModuleFilter.ENABLED));
        filterInbuilt.setOnClickListener(v -> setModuleFilter(ModuleFilter.INBUILT));
        filterExternal.setOnClickListener(v -> setModuleFilter(ModuleFilter.EXTERNAL));
        updateFilterButtons();
    }

    private void setModuleFilter(ModuleFilter filter) {
        activeFilter = filter;
        updateFilterButtons();
        applyFilters();
    }

    private void applyFilters() {
        filteredMods.clear();
        String query = searchInput != null ? searchInput.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
        List<UnifiedMod> favorites = new ArrayList<>();
        List<UnifiedMod> others = new ArrayList<>();
        for (UnifiedMod mod : allMods) {
            if (!matchesActiveFilter(mod) || !matchesQuery(mod, query)) continue;
            if (isFavorite(mod)) favorites.add(mod); else others.add(mod);
        }
        java.util.Comparator<UnifiedMod> byName = (l, r) -> l.getName().compareToIgnoreCase(r.getName());
        favorites.sort(byName);
        others.sort(byName);
        filteredMods.addAll(favorites);
        filteredMods.addAll(others);

        if (adapter != null) adapter.updateMods(filteredMods, favoriteKeys);
        updateEmptyState();
        updateCounts();
    }

    private boolean matchesActiveFilter(UnifiedMod mod) {
        switch (activeFilter) {
            case FAVORITES: return isFavorite(mod);
            case ENABLED: return mod.isEnabled();
            case INBUILT: return mod.getSource() == UnifiedMod.Source.INBUILT;
            case EXTERNAL: return mod.getSource() == UnifiedMod.Source.EXTERNAL;
            case ALL:
            default: return true;
        }
    }

    private boolean matchesQuery(UnifiedMod mod, String query) {
        if (query.isEmpty()) return true;
        String searchText = (safeString(mod.getName()) + " " + safeString(mod.getDescription()) + " "
                + safeString(mod.getId()) + " " + safeString(mod.getModId()) + " "
                + safeString(mod.getGroupName()) + " " + safeString(mod.getGroupId())).toLowerCase(Locale.ROOT);
        return searchText.contains(query);
    }

    private boolean isFavorite(UnifiedMod mod) {
        return favoriteKeys.contains(mod.getStableKey());
    }

    private String safeString(String value) {
        return value != null ? value : "";
    }

    private void updateFilterButtons() {
        updateFilterButton(filterAll, activeFilter == ModuleFilter.ALL);
        updateFilterButton(filterFavorites, activeFilter == ModuleFilter.FAVORITES);
        updateFilterButton(filterEnabled, activeFilter == ModuleFilter.ENABLED);
        updateFilterButton(filterInbuilt, activeFilter == ModuleFilter.INBUILT);
        updateFilterButton(filterExternal, activeFilter == ModuleFilter.EXTERNAL);
    }

    private void updateFilterButton(TextView view, boolean selected) {
        if (view == null) return;
        view.setTextColor(selected ? getAccentColor() : COLOR_SEG_OFF);
        view.setBackgroundResource(selected ? R.drawable.bg_overlay_filter_selected : R.drawable.bg_overlay_filter);
    }

    /** Refreshes chip counters (All 16 · ★ 4 · On 7 · Ext 3) without touching the grid. */
    private void updateCounts() {
        int enabled = 0, fav = 0, inbuilt = 0, external = 0;
        for (UnifiedMod mod : allMods) {
            if (mod.isEnabled()) enabled++;
            if (isFavorite(mod)) fav++;
            if (mod.getSource() == UnifiedMod.Source.INBUILT) inbuilt++; else external++;
        }
        if (filterAll != null) filterAll.setText(activity.getString(R.string.filter_all) + " " + allMods.size());
        if (filterFavorites != null) filterFavorites.setText("\u2605 " + fav);
        if (filterEnabled != null) filterEnabled.setText(activity.getString(R.string.mod_menu_filter_enabled) + " " + enabled);
        if (filterInbuilt != null) filterInbuilt.setText(activity.getString(R.string.mod_menu_filter_inbuilt) + " " + inbuilt);
        if (filterExternal != null) filterExternal.setText(activity.getString(R.string.mod_menu_filter_external) + " " + external);
    }

    private void loadMods() {
        allMods.clear();
        InbuiltModManager manager = InbuiltModManager.getInstance(activity);
        favoriteKeys.clear();
        favoriteKeys.addAll(manager.getFavoriteModKeys());
        allMods.addAll(InbuiltModuleProvider.load(activity));
        allMods.addAll(ExternalModuleProvider.load(activity));
        applyFilters();
        UnifiedMod selected = findSelectedMod();
        if (selected == null) selectedKey = null;
        updateInspectorHeader(selected);
    }

    private void updateEmptyState() {
        if (emptyState != null) emptyState.setVisibility(filteredMods.isEmpty() ? View.VISIBLE : View.GONE);
        if (emptyStateText != null) {
            String query = searchInput != null ? searchInput.getText().toString().trim() : "";
            if (!query.isEmpty()) emptyStateText.setText(R.string.mod_menu_no_matches);
            else if (activeFilter == ModuleFilter.FAVORITES) emptyStateText.setText(R.string.mod_menu_no_favorites);
            else emptyStateText.setText(R.string.mod_menu_no_mods);
        }
    }

    public void refreshMods() {
        loadMods();
    }

    private void buzz() {
        if (overlayView != null && InbuiltModManager.getInstance(activity).isHapticsEnabled()) {
            overlayView.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP,
                    android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        }
    }

    /** Floating glass window (default) or a compact side panel that keeps the game visible. */
    private void applyPanelMode() {
        if (overlayView == null) return;
        View container = overlayView.findViewById(R.id.mod_menu_container);
        if (container == null) return;
        android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        boolean compact = InbuiltModManager.getInstance(activity).isCompactPanel();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) container.getLayoutParams();
        int panelWidthDp;
        if (compact) {
            lp.width = (int) (dm.widthPixels * 0.62f);
            lp.gravity = (InbuiltModManager.getInstance(activity).isHandleOnRight() ? Gravity.END : Gravity.START)
                    | Gravity.CENTER_VERTICAL;
            panelWidthDp = (int) (lp.width / dm.density);
        } else {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.gravity = Gravity.CENTER;
            panelWidthDp = (int) (dm.widthPixels / dm.density) - 56;
        }
        container.setLayoutParams(lp);
        moduleColumns = Math.max(2, Math.min(4, (panelWidthDp - 16) / 150));
        if (gridLayoutManager != null) gridLayoutManager.setSpanCount(moduleColumns);
    }

    private void applyMenuOpacity() {
        if (overlayView == null) return;
        View menuContainer = overlayView.findViewById(R.id.mod_menu_container);
        if (menuContainer != null) {
            menuContainer.setAlpha(InbuiltModManager.getInstance(activity).getModMenuOpacity() / 100f);
        }
    }

    public void hide() {
        if (!isShowing || overlayView == null) return;

        InbuiltOverlayManager overlayManager = InbuiltOverlayManager.getInstance();
        if (overlayManager != null) {
            overlayManager.setHudEditorMode(false);
            overlayManager.setHudEditorSelectionListener(null);
        }

        final View viewToRemove = overlayView;
        Runnable performHide = () -> handler.post(() -> {
            try {
                if (wmParams != null && windowManager != null) {
                    windowManager.removeView(viewToRemove);
                } else {
                    ViewGroup rootView = activity.findViewById(android.R.id.content);
                    if (rootView != null) rootView.removeView(viewToRemove);
                }
            } catch (Exception ignored) {}
            if (overlayView == viewToRemove) overlayView = null;
            isShowing = false;
        });

        View menuContainer = overlayView.findViewById(R.id.mod_menu_container);
        if (menuContainer != null && menuContainer.getVisibility() == View.VISIBLE) {
            animateMenuExit(menuContainer, performHide);
        } else {
            performHide.run();
        }
        overlayView.animate().alpha(0f).setDuration(180).start();
        if (callback != null) callback.onHandleSettingsChanged();
    }

    public boolean isShowing() {
        return isShowing;
    }
}
