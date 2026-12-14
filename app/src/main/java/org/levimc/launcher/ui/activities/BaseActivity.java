package org.levimc.launcher.ui.activities;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Pair;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import org.levimc.launcher.R;
import org.levimc.launcher.core.auth.MsftAccountStore;
import org.levimc.launcher.core.auth.MsftAuthManager;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.ui.animation.ThemeCrossfade;
import org.levimc.launcher.ui.dialogs.LoadingDialog;
import org.levimc.launcher.util.AccountTextUtils;
import org.levimc.launcher.util.DialogUtils;
import org.levimc.launcher.util.PersonalizationManager;
import org.levimc.launcher.util.ThemeManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Locale;

import coelho.msftauth.api.oauth20.OAuth20Token;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class BaseActivity extends AppCompatActivity {
    private int appliedThemeGeneration = -1;
    private int appliedPersonalizationGeneration = -1;
    private boolean navBarInjected = false;
    private boolean personalizationPreDrawScheduled = false;
    private boolean personalizationAppliedBeforeFirstDraw = false;
    private final OkHttpClient navAvatarClient = new OkHttpClient();
    private final ExecutorService navAccountExecutor = Executors.newSingleThreadExecutor();
    private ActivityResultLauncher<Intent> navAccountLoginLauncher;
    private LoadingDialog navAccountLoadingDialog;

    private static final int[] NAV_TAB_IDS = {
            R.id.nav_tab_launch, R.id.nav_tab_instances,
            R.id.nav_tab_settings, R.id.nav_tab_about
    };
    /**
     * The rail destination that was lit on the previous screen, shared by every screen. Each screen
     * is its own activity, so the next one reads this to know whether the destination changed
     * (and therefore whether to play the icon flourish). 0 means "none" (screens outside the rail).
     */
    private static int sNavShownTabId = 0;
    private int activeNavTabId = 0;
    private int navSyncedTarget = -1;

    @Override
    protected void attachBaseContext(Context newBase) {
        SharedPreferences prefs = newBase.getSharedPreferences("settings", Context.MODE_PRIVATE);
        String languageCode = prefs.getString("language", Locale.getDefault().toLanguageTag());
        Locale locale = Locale.forLanguageTag(languageCode);
        Locale.setDefault(locale);
        Resources res = newBase.getResources();
        Configuration config = new Configuration(res.getConfiguration());
        config.setLocale(locale);
        Context localizedContext = newBase.createConfigurationContext(config);
        super.attachBaseContext(localizedContext);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        ThemeManager themeManager = new ThemeManager(this);
        themeManager.applyTheme();
        appliedThemeGeneration = ThemeManager.getThemeChangeGeneration();
        appliedPersonalizationGeneration = PersonalizationManager.getChangeGeneration();
        super.onCreate(savedInstanceState);
        navAccountLoginLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> handleNavAccountLoginResult(result.getResultCode(), result.getData()));
        registerTopLevelBackHandler();
        hideSystemUI();
        getWindow().getDecorView().setOnSystemUiVisibilityChangeListener(
                visibility -> getWindow().getDecorView().post(this::hideSystemUI));
    }

    @Override
    public void setContentView(int layoutResID) {
        View contentView = LayoutInflater.from(this).inflate(layoutResID, null);
        wrapWithNavBar(contentView);
    }

    @Override
    public void setContentView(View view) {
        wrapWithNavBar(view);
    }

    @Override
    public void setContentView(View view, ViewGroup.LayoutParams params) {
        wrapWithNavBar(view);
    }

    private void wrapWithNavBar(View contentView) {
        if (shouldSkipNavBar()) {
            super.setContentView(contentView);
            applyPersonalizationBeforeFirstDraw();
            return;
        }

        // Landscape layout: rail on the left, screen content filling the rest.
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.HORIZONTAL);
        wrapper.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        View navBar = LayoutInflater.from(this).inflate(R.layout.nav_bar, wrapper, false);
        wrapper.addView(navBar);

        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        contentView.setLayoutParams(contentParams);
        wrapper.addView(contentView);

        // Keep the right-side cutout clear, but do not apply the left safe inset to the whole
        // launcher: it created an oversized empty strip before the navigation rail. The rail
        // and every screen already have their own measured inner spacing in nav_bar.xml and the
        // shared screen_pad_* dimensions. Applying the inset here moves the rail AND content as
        // one grid, so all top-level screens stay aligned without screen-specific offsets.
        wrapper.setOnApplyWindowInsetsListener((v, insets) -> {
            android.view.DisplayCutout cutout = insets.getDisplayCutout();
            int right = cutout != null ? cutout.getSafeInsetRight() : 0;
            v.setPadding(0, 0, right, 0);
            return insets;
        });

        super.setContentView(wrapper);
        navBarInjected = true;
        setupBaseNavBar();

        // Apply the user's accent immediately before the first content frame is drawn. This
        // prevents the palette's XML defaults from flashing on screen during Activity startup.
        applyPersonalizationBeforeFirstDraw();
    }

    private void applyPersonalizationBeforeFirstDraw() {
        if (personalizationAppliedBeforeFirstDraw) {
            applyPersonalization();
            return;
        }
        if (personalizationPreDrawScheduled) return;

        View root = findViewById(android.R.id.content);
        if (root == null) {
            applyPersonalization();
            return;
        }

        ViewTreeObserver observer = root.getViewTreeObserver();
        if (!observer.isAlive()) {
            applyPersonalization();
            personalizationAppliedBeforeFirstDraw = true;
            return;
        }

        personalizationPreDrawScheduled = true;
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                ViewTreeObserver currentObserver = root.getViewTreeObserver();
                if (currentObserver.isAlive()) {
                    currentObserver.removeOnPreDrawListener(this);
                }
                personalizationPreDrawScheduled = false;
                personalizationAppliedBeforeFirstDraw = true;
                if (!isFinishing() && !isDestroyed()) {
                    applyPersonalization();
                }
                return true;
            }
        });
    }

    private void applyPersonalization() {
        PersonalizationManager pm = new PersonalizationManager(this);
        pm.applyToActivity(this);
    }

    protected boolean shouldSkipNavBar() {
        return false;
    }

    private void setupBaseNavBar() {
        PersonalizationManager pm = new PersonalizationManager(this);

        if (pm.hasBackgroundImage()) {
            // Let the wallpaper show through the card a little.
            View navCard = findViewById(R.id.nav_card);
            if (navCard != null && navCard.getBackground() != null) {
                navCard.setBackground(navCard.getBackground().mutate());
                navCard.getBackground().setAlpha(215);
            }
        }

        View backButton = findViewById(R.id.nav_back_button);
        if (backButton != null) {
            backButton.setOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
            DynamicAnim.applyPressScale(backButton);
        }

        View signIn = findViewById(R.id.nav_sign_in_button);
        if (signIn != null) {
            signIn.setOnClickListener(v -> navAccountLoginLauncher.launch(new Intent(this, MsftLoginActivity.class)));
            DynamicAnim.applyPressScale(signIn);
        }

        View avatarContainer = findViewById(R.id.nav_account_avatar_container);
        if (avatarContainer != null) {
            avatarContainer.setOnClickListener(v -> startActivity(new Intent(this, AccountsActivity.class)));
            DynamicAnim.applyPressScale(avatarContainer);
        }

        View accountRow = findViewById(R.id.nav_account_row);
        if (accountRow != null) {
            // The label next to the round button / avatar is part of the same target.
            accountRow.setOnClickListener(v -> {
                View avatar = findViewById(R.id.nav_account_avatar_container);
                if (avatar != null && avatar.getVisibility() == View.VISIBLE) {
                    startActivity(new Intent(this, AccountsActivity.class));
                } else {
                    navAccountLoginLauncher.launch(new Intent(this, MsftLoginActivity.class));
                }
            });
        }

        bindNavTab(R.id.nav_tab_launch, MainActivity.class);
        bindNavTab(R.id.nav_tab_instances, InstancesActivity.class);
        bindNavTab(R.id.nav_tab_settings, SettingsActivity.class);
        bindNavTab(R.id.nav_tab_about, AboutActivity.class);

        applyRailAccent();
        refreshNavAccountUI();
    }

    private void bindNavTab(int tabId, Class<? extends android.app.Activity> target) {
        View tab = findViewById(tabId);
        if (tab == null) return;
        tab.setOnClickListener(v -> {
            if (target.isInstance(this)) return;
            openTopLevelScreen(target);
            // A sub-screen (e.g. instance settings) is left behind when the user jumps via the rail.
            if (!isRailRoot()) finish();
        });
    }

    /** True for the four screens that are rail destinations themselves, not screens opened from one. */
    private boolean isRailRoot() {
        return this instanceof MainActivity
                || this instanceof InstancesActivity
                || this instanceof SettingsActivity
                || this instanceof AboutActivity;
    }

    /**
     * Switch to a rail destination. A visited screen is brought back to the front as it is
     * (REORDER_TO_FRONT) instead of being destroyed and re-inflated (CLEAR_TOP), so returning to a
     * tab is instant and keeps its scroll position. Each destination exists at most once.
     */
    private void openTopLevelScreen(Class<? extends android.app.Activity> target) {
        Intent intent = new Intent(this, target);
        intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(intent);
    }

    /**
     * Back on a rail destination other than Home goes to Home, like a tab bar. Home keeps its own
     * back handling; sub-screens opened from a destination keep the default behaviour (return to it).
     */
    private void registerTopLevelBackHandler() {
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (navBarInjected && isRailRoot() && !(BaseActivity.this instanceof MainActivity)) {
                    openTopLevelScreen(MainActivity.class);
                    return;
                }
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
                setEnabled(true);
            }
        });
    }

    private void refreshNavAccountUI() {
        if (!navBarInjected) return;
        java.util.List<MsftAccountStore.MsftAccount> list = MsftAccountStore.list(this);
        MsftAccountStore.MsftAccount active = null;
        for (MsftAccountStore.MsftAccount a : list) if (a.active) { active = a; break; }
        View signIn = findViewById(R.id.nav_sign_in_button);
        View avatarContainer = findViewById(R.id.nav_account_avatar_container);
        if (active == null) {
            if (signIn != null) signIn.setVisibility(View.VISIBLE);
            if (avatarContainer != null) avatarContainer.setVisibility(View.GONE);
            clearNavAvatar();
        } else {
            if (signIn != null) signIn.setVisibility(View.GONE);
            if (avatarContainer != null) avatarContainer.setVisibility(View.VISIBLE);
            loadNavXboxAvatar(active);
        }
    }

    private void clearNavAvatar() {
        com.microsoft.xbox.idp.toolkit.CircleImageView avatar = findViewById(R.id.nav_account_avatar);
        ProgressBar progress = findViewById(R.id.nav_avatar_progress);
        if (avatar != null) avatar.setImageResource(R.drawable.ic_minecraft_cube);
        if (progress != null) progress.setVisibility(View.GONE);
    }

    private void loadNavXboxAvatar(MsftAccountStore.MsftAccount active) {
        com.microsoft.xbox.idp.toolkit.CircleImageView avatar = findViewById(R.id.nav_account_avatar);
        ProgressBar progress = findViewById(R.id.nav_avatar_progress);
        if (avatar == null) return;

        String url = AccountTextUtils.sanitizeUrl(active != null ? active.xboxAvatarUrl : null);
        if (url == null) {
            avatar.setImageResource(R.drawable.ic_minecraft_cube);
            if (progress != null) progress.setVisibility(View.GONE);
            return;
        }

        Object currentUrl = avatar.getTag(R.id.nav_account_avatar);
        if (url.equals(currentUrl) && avatar.getDrawable() != null) {
            if (progress != null) progress.setVisibility(View.GONE);
            return;
        }

        Bitmap cached = AccountTextUtils.getCachedAvatar(url);
        if (cached != null) {
            avatar.setTag(R.id.nav_account_avatar, url);
            avatar.setImageBitmap(cached);
            if (progress != null) progress.setVisibility(View.GONE);
            return;
        }

        avatar.setTag(R.id.nav_account_avatar, url);
        avatar.setImageResource(R.drawable.ic_minecraft_cube);
        if (progress != null) progress.setVisibility(View.VISIBLE);
        navAccountExecutor.execute(() -> {
            Bitmap bmp = null;
            try (Response imgResp = navAvatarClient.newCall(new Request.Builder().url(url).build()).execute()) {
                if (imgResp.isSuccessful() && imgResp.body() != null) {
                    bmp = android.graphics.BitmapFactory.decodeStream(imgResp.body().byteStream());
                }
            } catch (Exception ignored) {
            }

            final Bitmap loaded = bmp;
            runOnUiThread(() -> {
                if (!url.equals(avatar.getTag(R.id.nav_account_avatar))) return;
                if (loaded != null) {
                    AccountTextUtils.cacheAvatar(url, loaded);
                    avatar.setImageBitmap(loaded);
                }
                if (progress != null) progress.setVisibility(View.GONE);
            });
        });
    }

    private void handleNavAccountLoginResult(int resultCode, Intent data) {
        if (resultCode != RESULT_OK || data == null) {
            refreshNavAccountUI();
            return;
        }

        String code = data.getStringExtra("ms_auth_code");
        String codeVerifier = data.getStringExtra("ms_code_verifier");
        if (code == null || codeVerifier == null) {
            refreshNavAccountUI();
            return;
        }

        navAccountLoadingDialog = DialogUtils.ensure(this, navAccountLoadingDialog);
        DialogUtils.showWithMessage(navAccountLoadingDialog, getString(R.string.ms_login_exchanging));

        navAccountExecutor.execute(() -> {
            OkHttpClient client = new OkHttpClient();
            try {
                OAuth20Token token = MsftAuthManager.exchangeCodeForToken(
                        client,
                        MsftAuthManager.DEFAULT_CLIENT_ID,
                        code,
                        codeVerifier,
                        MsftAuthManager.DEFAULT_SCOPE + " offline_access");

                runOnUiThread(() -> DialogUtils.showWithMessage(navAccountLoadingDialog, getString(R.string.ms_login_auth_xbox_device)));
                MsftAuthManager.XboxAuthResult xbox = MsftAuthManager.performXboxAuth(client, token, this);

                runOnUiThread(() -> DialogUtils.showWithMessage(navAccountLoadingDialog, getString(R.string.ms_login_fetch_minecraft_identity)));
                Pair<String, String> nameAndXuid = MsftAuthManager.fetchMinecraftIdentity(client, xbox.xstsToken());
                String minecraftUsername = nameAndXuid != null ? nameAndXuid.first : null;
                String xuid = nameAndXuid != null ? nameAndXuid.second : null;
                MsftAuthManager.saveAccount(this, token, xbox.gamertag(), minecraftUsername, xuid, xbox.avatarUrl());

                runOnUiThread(() -> {
                    DialogUtils.dismissQuietly(navAccountLoadingDialog);
                    String statusName = minecraftUsername != null ? minecraftUsername : getString(R.string.not_signed_in);
                    Toast.makeText(this, getString(R.string.ms_login_success, statusName), Toast.LENGTH_SHORT).show();
                    refreshNavAccountUI();
                    onNavAccountChanged();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    DialogUtils.dismissQuietly(navAccountLoadingDialog);
                    Toast.makeText(this, getString(R.string.ms_login_failed_detail, e.getMessage()), Toast.LENGTH_LONG).show();
                    refreshNavAccountUI();
                });
            }
        });
    }

    protected void onNavAccountChanged() {
    }

    protected void setActiveNavTab(int activeTabId) {
        if (!navBarInjected) return;
        activeNavTabId = activeTabId;
        syncNavIndicator();
    }

    /** The id of {@code tabId} if it lives in the rail capsule, otherwise 0. */
    private static int railTabOrNone(int tabId) {
        for (int id : NAV_TAB_IDS) if (id == tabId) return tabId;
        return 0;
    }

    /**
     * Lights the active rail destination. The row, its icon tile and its label switch through the
     * {@code selected} state (the drawables fade between the two looks), so there is nothing to
     * measure or slide. If another screen had a different destination lit, the new icon plays its
     * little flourish, which is the only motion that carries the eye from one screen to the next.
     */
    private void syncNavIndicator() {
        final int to = railTabOrNone(activeNavTabId);
        if (navSyncedTarget == to && sNavShownTabId == to) return;

        final int from = sNavShownTabId;
        navSyncedTarget = to;
        sNavShownTabId = to;

        for (int id : NAV_TAB_IDS) {
            View tab = findViewById(id);
            if (tab == null) continue;
            tab.setSelected(id == to);
        }

        if (to != 0 && from != to) {
            View toTab = findViewById(to);
            if (toTab != null) {
                final View tile = railIconTile(toTab);
                // Wait for the first layout so the tile has a size to rotate / scale around.
                runWhenLaidOut(toTab, () -> {
                    if (isFinishing() || isDestroyed()) return;
                    playTabFlourish(toTab, tile);
                });
            }
        }
    }

    /** The rounded icon tile inside a rail row (its first child). */
    private static View railIconTile(View tab) {
        if (tab instanceof ViewGroup && ((ViewGroup) tab).getChildCount() > 0) {
            return ((ViewGroup) tab).getChildAt(0);
        }
        return tab;
    }

    /**
     * Re-reads the accent after the user picks a new colour. Without a custom accent the rail keeps
     * the palette resources (the reference look); with one, the lit row, tile and label follow it.
     */
    protected void refreshNavAccent() {
        applyRailAccent();
    }

    private void applyRailAccent() {
        if (!navBarInjected) return;
        PersonalizationManager pm = new PersonalizationManager(this);
        if (!pm.hasCustomAccent()) return;

        final int accent = pm.getAccentColor(this);
        final int container = pm.getAccentContainerColor(this);
        final int onContainer = pm.getOnAccentContainerColor(this);
        final int onAccent = pm.getOnAccentColor(accent, this);
        final int stroke = androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 110);
        final float density = getResources().getDisplayMetrics().density;

        final int idleFill = getResources().getColor(R.color.rail_item_idle_fill, getTheme());
        final int idleStroke = getResources().getColor(R.color.rail_item_idle_stroke, getTheme());
        final int boxIdle = getResources().getColor(R.color.rail_icon_box_idle, getTheme());
        final int iconIdle = getResources().getColor(R.color.rail_icon_idle, getTheme());
        final int textIdle = getResources().getColor(R.color.rail_text_idle, getTheme());

        final int[] selected = {android.R.attr.state_selected};
        final int[] any = {};

        for (int id : NAV_TAB_IDS) {
            View tab = findViewById(id);
            if (!(tab instanceof ViewGroup)) continue;
            ViewGroup row = (ViewGroup) tab;

            android.graphics.drawable.StateListDrawable rowBg = new android.graphics.drawable.StateListDrawable();
            rowBg.setEnterFadeDuration(220);
            rowBg.setExitFadeDuration(220);
            rowBg.addState(selected, railShape(container, stroke, 14f * density, density));
            rowBg.addState(any, railShape(idleFill, idleStroke, 14f * density, density));
            android.graphics.drawable.GradientDrawable mask = railShape(Color.WHITE, Color.TRANSPARENT, 14f * density, 0f);
            row.setBackground(new android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(getResources().getColor(R.color.ripple, getTheme())), rowBg, mask));

            View tile = railIconTile(row);
            android.graphics.drawable.StateListDrawable tileBg = new android.graphics.drawable.StateListDrawable();
            tileBg.setEnterFadeDuration(220);
            tileBg.setExitFadeDuration(220);
            tileBg.addState(selected, railShape(accent, Color.TRANSPARENT, 8f * density, 0f));
            tileBg.addState(any, railShape(boxIdle, Color.TRANSPARENT, 8f * density, 0f));
            tile.setBackground(tileBg);

            if (tile instanceof ViewGroup && ((ViewGroup) tile).getChildCount() > 0) {
                View glyph = ((ViewGroup) tile).getChildAt(0);
                if (glyph instanceof ImageView) {
                    ((ImageView) glyph).setImageTintList(new ColorStateList(
                            new int[][]{selected, any}, new int[]{onAccent, iconIdle}));
                }
            }

            if (row.getChildCount() > 1 && row.getChildAt(1) instanceof TextView) {
                ((TextView) row.getChildAt(1)).setTextColor(new ColorStateList(
                        new int[][]{selected, any}, new int[]{onContainer, textIdle}));
            }
        }

        View avatarRing = findViewById(R.id.nav_account_avatar_container);
        if (avatarRing != null) {
            avatarRing.setBackground(railShape(accent, Color.TRANSPARENT, 100f * density, 0f));
        }
    }

    private static android.graphics.drawable.GradientDrawable railShape(int fill, int stroke, float radiusPx, float strokePxScale) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (strokePxScale > 0f && Color.alpha(stroke) > 0) {
            d.setStroke(Math.max(1, Math.round(0.75f * strokePxScale)), stroke);
        }
        return d;
    }

    /** Each rail icon has its own little flourish as it lights up. */
    private void playTabFlourish(View tab, View tile) {
        if (tile == null) return;
        tile.animate().cancel();
        tile.setRotation(0f);
        tile.setScaleX(1f);
        tile.setScaleY(1f);
        int id = tab.getId();
        if (id == R.id.nav_tab_settings) {
            // The cog winds up a third of a turn and settles.
            tile.setRotation(-120f);
            tile.animate().rotation(0f).setStartDelay(60).setDuration(520)
                    .setInterpolator(new OvershootInterpolator(1.4f)).start();
        } else if (id == R.id.nav_tab_launch || id == R.id.nav_tab_instances) {
            // Home and layers hop up into place.
            tile.setScaleX(0.7f);
            tile.setScaleY(0.7f);
            tile.animate().scaleX(1f).scaleY(1f).setStartDelay(60).setDuration(440)
                    .setInterpolator(new OvershootInterpolator(2.6f)).start();
        } else {
            // "i" gives a short, damped wobble.
            ObjectAnimator wobble = ObjectAnimator.ofFloat(tile, View.ROTATION,
                    0f, 16f, -12f, 7f, -3f, 0f);
            wobble.setStartDelay(60);
            wobble.setDuration(560);
            wobble.start();
        }
    }

    /** Runs {@code action} once {@code view} has a size, before the frame that would show it. */
    protected static void runWhenLaidOut(final View view, final Runnable action) {
        if (androidx.core.view.ViewCompat.isLaidOut(view) && !view.isLayoutRequested()) {
            action.run();
            return;
        }
        view.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                v.removeOnLayoutChangeListener(this);
                action.run();
            }
        });
    }

    @Override
    protected void onPostCreate(@Nullable Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        // After a theme switch, fade the old look away instead of snapping to the new one.
        ThemeCrossfade.playIfPending(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        int currentGen = ThemeManager.getThemeChangeGeneration();
        int currentPGen = PersonalizationManager.getChangeGeneration();
        // A light/dark theme switch changes resource qualifiers, so that still needs a
        // recreation. Accent and wallpaper changes do not: repaint the existing view tree
        // in place instead of rebuilding the whole screen when returning from Settings.
        if (appliedThemeGeneration != currentGen) {
            appliedThemeGeneration = currentGen;
            appliedPersonalizationGeneration = currentPGen;
            recreate();
            return;
        }
        if (appliedPersonalizationGeneration != currentPGen) {
            appliedPersonalizationGeneration = currentPGen;
            applyPersonalization();
        }
        hideSystemUI();
        refreshNavAccountUI();
        // Coming back to this screen (e.g. via Back): glide the pill home if another screen moved it.
        if (navBarInjected && activeNavTabId != 0) syncNavIndicator();
    }

    @Override
    protected void onPause() {
        hideSystemUI();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        navAccountExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        getDelegate().applyDayNight();
        hideSystemUI();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemUI();
        }
    }

    protected void hideSystemUI() {
        View decorView = getWindow().getDecorView();

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getWindow().setStatusBarContrastEnforced(false);
            getWindow().setNavigationBarContrastEnforced(false);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController controller = decorView.getWindowInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            }
        }

        decorView.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        );
    }

    // Screen changes are instant: no window animation in either direction. The rail pill
    // (see syncNavIndicator) is the only motion that carries the eye from one screen to the next.
    private void noScreenTransition() {
        overridePendingTransition(0, 0);
    }

    @Override
    public void finish() {
        super.finish();
        noScreenTransition();
    }

    @Override
    public void startActivity(Intent intent) {
        super.startActivity(intent);
        noScreenTransition();
    }

    @Override
    public void startActivity(Intent intent, @Nullable Bundle options) {
        super.startActivity(intent, options);
        noScreenTransition();
    }

    @Override
    public void startActivityForResult(Intent intent, int requestCode, @Nullable Bundle options) {
        super.startActivityForResult(intent, requestCode, options);
        noScreenTransition();
    }

    @Override
    public void finishAfterTransition() {
        super.finishAfterTransition();
        noScreenTransition();
    }
}
