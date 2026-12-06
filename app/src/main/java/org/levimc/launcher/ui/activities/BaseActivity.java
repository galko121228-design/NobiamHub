package org.levimc.launcher.ui.activities;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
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
import androidx.core.widget.TextViewCompat;

import org.levimc.launcher.R;
import org.levimc.launcher.core.auth.MsftAccountStore;
import org.levimc.launcher.core.auth.MsftAuthManager;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.ui.animation.PillMotion;
import org.levimc.launcher.ui.animation.ThemeCrossfade;
import org.levimc.launcher.ui.views.PillIndicatorView;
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
    private final OkHttpClient navAvatarClient = new OkHttpClient();
    private final ExecutorService navAccountExecutor = Executors.newSingleThreadExecutor();
    private ActivityResultLauncher<Intent> navAccountLoginLauncher;
    private LoadingDialog navAccountLoadingDialog;

    private static final int[] NAV_TAB_IDS = {
            R.id.nav_tab_launch, R.id.nav_tab_settings, R.id.nav_tab_about
    };
    /**
     * The rail destination the pill was last parked on, shared by every screen. Each screen is its
     * own activity, so the next one reads this to start the pill where the previous one left it
     * and glide it to the new destination. 0 means "no pill" (screens outside the rail).
     */
    private static int sNavShownTabId = 0;
    private int activeNavTabId = 0;
    private int navSyncedTarget = -1;
    private int navSyncToken = 0;
    private ValueAnimator navAnim;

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
            applyPersonalization();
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

        // Windows are laid out under display cutouts (shortEdges); in landscape the cutout sits
        // on the left or right edge, so keep the rail and content clear of it.
        // This is the ONLY place that positions the rail: every screen (home, settings, about,
        // quick launch, instances, ...) gets exactly the same inset, so the rail never jumps
        // between screens. Do not special-case individual screens here.
        wrapper.setOnApplyWindowInsetsListener((v, insets) -> {
            android.view.DisplayCutout cutout = insets.getDisplayCutout();
            int left = cutout != null ? cutout.getSafeInsetLeft() : 0;
            int right = cutout != null ? cutout.getSafeInsetRight() : 0;
            v.setPadding(left, 0, right, 0);
            return insets;
        });

        super.setContentView(wrapper);
        navBarInjected = true;
        setupBaseNavBar();

        applyPersonalization();

    }

    private void applyPersonalization() {
        PersonalizationManager pm = new PersonalizationManager(this);
        pm.applyToActivity(this);
    }

    protected boolean shouldSkipNavBar() {
        return false;
    }

    private void setupBaseNavBar() {
        int[] tabIds = {
            R.id.nav_tab_launch,
            R.id.nav_tab_about, R.id.nav_tab_settings
        };

        PersonalizationManager pm = new PersonalizationManager(this);
        int accent = pm.getAccentColor();

        for (int id : tabIds) {
            View tab = findViewById(id);
            if (tab == null) continue;
            if (!(tab instanceof TextView)) continue;
            TextView tv = (TextView) tab;
            int color = getResources().getColor(R.color.text_secondary, getTheme());
            tv.setTextColor(color);
            tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.NORMAL);
            TextViewCompat.setCompoundDrawableTintList(tv, ColorStateList.valueOf(color));
        }

        if (pm.hasBackgroundImage()) {
            View navRoot = findViewById(R.id.nav_bar_root);
            if (navRoot != null) {
                boolean isDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
                navRoot.setBackgroundColor(isDark
                        ? android.graphics.Color.argb(90, 25, 25, 25)
                        : android.graphics.Color.argb(110, 255, 255, 255));
            }
            View navDivider = findViewById(R.id.nav_divider);
            if (navDivider != null) {
                boolean isDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
                navDivider.setBackgroundColor(isDark
                        ? android.graphics.Color.argb(40, 255, 255, 255)
                        : android.graphics.Color.argb(40, 0, 0, 0));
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

        findViewById(R.id.nav_tab_launch).setOnClickListener(v -> {
            if (!(this instanceof MainActivity)) openTopLevelScreen(MainActivity.class);
        });
        findViewById(R.id.nav_tab_about).setOnClickListener(v -> {
            if (!(this instanceof AboutActivity)) openTopLevelScreen(AboutActivity.class);
        });
        findViewById(R.id.nav_tab_settings).setOnClickListener(v -> {
            if (!(this instanceof SettingsActivity)) openTopLevelScreen(SettingsActivity.class);
        });

        refreshNavAccountUI();
    }

    /** Reuse an existing top-level screen instead of stacking duplicate launcher pages. */
    private void openTopLevelScreen(Class<? extends android.app.Activity> target) {
        Intent intent = new Intent(this, target);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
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
     * Moves the accent pill to the active rail destination. If the previous screen parked it
     * somewhere else, it starts there and glides across, with the glyph colours handing over as it
     * goes. Nothing about the screen itself animates: the pill is the whole transition.
     */
    private void syncNavIndicator() {
        final PillIndicatorView pill = findViewById(R.id.nav_pill);
        final View capsule = findViewById(R.id.nav_capsule);
        if (pill == null || capsule == null) return;

        final int to = railTabOrNone(activeNavTabId);
        if (navSyncedTarget == to && sNavShownTabId == to) return;

        final int from = sNavShownTabId;
        navSyncedTarget = to;
        sNavShownTabId = to;
        final int token = ++navSyncToken;
        if (navAnim != null) {
            navAnim.cancel();
            navAnim = null;
        }

        PersonalizationManager pm = new PersonalizationManager(this);
        final int onAccent = pm.getOnAccentContainerColor(this);
        final int inactive = getResources().getColor(R.color.text_secondary, getTheme());
        pill.setVertical(true);
        pill.setPillColor(pm.getAccentContainerColor(this));

        // Glyphs start in the colours the previous screen left them in; the animation eases them over.
        final int count = NAV_TAB_IDS.length;
        final ImageView[] icons = new ImageView[count];
        final int[] fromColor = new int[count];
        final int[] toColor = new int[count];
        for (int i = 0; i < count; i++) {
            View tab = findViewById(NAV_TAB_IDS[i]);
            if (tab == null) continue;
            tab.setSelected(NAV_TAB_IDS[i] == to);
            tab.setBackgroundResource(R.drawable.nav_tab_idle);
            fromColor[i] = NAV_TAB_IDS[i] == from ? onAccent : inactive;
            toColor[i] = NAV_TAB_IDS[i] == to ? onAccent : inactive;
            if (tab instanceof ImageView) {
                icons[i] = (ImageView) tab;
                icons[i].setImageTintList(android.content.res.ColorStateList.valueOf(fromColor[i]));
            }
        }

        final ArgbEvaluator argbEvaluator = new ArgbEvaluator();
        final PillMotion.Tick tick = progress -> {
            float k = PillMotion.smooth(progress);
            for (int i = 0; i < count; i++) {
                if (icons[i] == null || fromColor[i] == toColor[i]) continue;
                int c = (Integer) argbEvaluator.evaluate(k, fromColor[i], toColor[i]);
                icons[i].setImageTintList(android.content.res.ColorStateList.valueOf(c));
            }
        };

        runWhenLaidOut(capsule, () -> {
            if (token != navSyncToken || isFinishing() || isDestroyed()) return;
            final View fromTab = from != 0 ? findViewById(from) : null;
            final View toTab = to != 0 ? findViewById(to) : null;

            pill.setAlpha(1f);
            pill.setPopScale(1f);

            if (fromTab == null && toTab == null) {
                pill.setVisibility(View.INVISIBLE);
                return;
            }

            final float toStart = toTab != null ? toTab.getTop() : 0f;
            final float toEnd = toTab != null ? toTab.getBottom() : 0f;
            final float fromStart = fromTab != null ? fromTab.getTop() : 0f;
            final float fromEnd = fromTab != null ? fromTab.getBottom() : 0f;

            final ValueAnimator va;
            if (fromTab != null && toTab != null) {
                pill.setVisibility(View.VISIBLE);
                if (from == to) {
                    pill.setSpan(toStart, toEnd);
                    return;
                }
                pill.setSpan(fromStart, fromEnd);
                va = PillMotion.slide(pill, fromStart, fromEnd, toStart, toEnd, tick);
                playTabFlourish(toTab);
            } else if (toTab != null) {
                pill.setVisibility(View.VISIBLE);
                pill.setSpan(toStart, toEnd);
                pill.setAlpha(0f);
                va = PillMotion.popIn(pill, toStart, toEnd, tick);
                playTabFlourish(toTab);
            } else {
                pill.setVisibility(View.VISIBLE);
                pill.setSpan(fromStart, fromEnd);
                va = PillMotion.popOut(pill, fromStart, fromEnd, tick);
            }
            va.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (token != navSyncToken) return;
                    navAnim = null;
                    tick.onTick(1f);
                    pill.setAlpha(1f);
                    pill.setPopScale(1f);
                    if (toTab != null) pill.setSpan(toStart, toEnd);
                    else pill.setVisibility(View.INVISIBLE);
                }
            });
            navAnim = va;
            va.start();
        });
    }

    /** Re-reads the accent for the pill and the lit glyph after the user picks a new colour. */
    protected void refreshNavAccent() {
        PillIndicatorView pill = findViewById(R.id.nav_pill);
        if (pill == null) return;
        PersonalizationManager pm = new PersonalizationManager(this);
        pill.setPillColor(pm.getAccentContainerColor(this));
        View lit = navSyncedTarget > 0 ? findViewById(navSyncedTarget) : null;
        if (lit instanceof ImageView) {
            ((ImageView) lit).setImageTintList(android.content.res.ColorStateList.valueOf(
                    pm.getOnAccentContainerColor(this)));
        }
    }

    /** Each rail icon has its own little flourish as it lights up. */
    private void playTabFlourish(View tab) {
        if (!(tab instanceof ImageView)) return;
        tab.animate().cancel();
        tab.setRotation(0f);
        tab.setScaleX(1f);
        tab.setScaleY(1f);
        int id = tab.getId();
        if (id == R.id.nav_tab_settings) {
            // The cog winds up a third of a turn and settles.
            tab.setRotation(-120f);
            tab.animate().rotation(0f).setStartDelay(60).setDuration(520)
                    .setInterpolator(new OvershootInterpolator(1.4f)).start();
        } else if (id == R.id.nav_tab_launch) {
            // Home hops up into place.
            tab.setScaleX(0.7f);
            tab.setScaleY(0.7f);
            tab.animate().scaleX(1f).scaleY(1f).setStartDelay(60).setDuration(440)
                    .setInterpolator(new OvershootInterpolator(2.6f)).start();
        } else {
            // "i" gives a short, damped wobble.
            ObjectAnimator wobble = ObjectAnimator.ofFloat(tab, View.ROTATION,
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
        if (appliedThemeGeneration != currentGen || appliedPersonalizationGeneration != currentPGen) {
            appliedThemeGeneration = currentGen;
            appliedPersonalizationGeneration = currentPGen;
            recreate();
            return;
        }
        getDelegate().applyDayNight();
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
        navSyncToken++;
        if (navAnim != null) navAnim.cancel();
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
