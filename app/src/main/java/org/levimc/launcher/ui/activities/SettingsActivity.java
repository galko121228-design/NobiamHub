package org.levimc.launcher.ui.activities;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.switchmaterial.SwitchMaterial;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import org.levimc.launcher.R;
import org.levimc.launcher.core.crash.CrashReporter;
import org.levimc.launcher.settings.FeatureSettings;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.util.LanguageManager;
import org.levimc.launcher.util.PermissionsHandler;
import org.levimc.launcher.util.PersonalizationManager;
import org.levimc.launcher.util.ThemeManager;

public class SettingsActivity extends BaseActivity {

    private PermissionsHandler permissionsHandler;
    private ActivityResultLauncher<Intent> permissionResultLauncher;

    private PersonalizationManager personalizationManager;
    private LinearLayout colorGridContainer;
    private LinearLayout moreColorsContainer;
    private boolean moreExpanded = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        DynamicAnim.applyPressScaleRecursively(findViewById(android.R.id.content));

        setupNavBar();

        personalizationManager = new PersonalizationManager(this);

        permissionsHandler = PermissionsHandler.getInstance();
        permissionResultLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (permissionsHandler != null) {
                        permissionsHandler.onActivityResult(result.getResultCode(), result.getData());
                    }
                }
        );
        permissionsHandler.setActivity(this, permissionResultLauncher);

        setupBasicSection();
        setupPersonalizeSection();
    }

    private void setupBasicSection() {
        LanguageManager languageManager = new LanguageManager(this);
        FeatureSettings fs = FeatureSettings.getInstance();

        String[] languageOptions = {
                getString(R.string.english),
                getString(R.string.chinese),
                getString(R.string.russian),
                getString(R.string.indonesian),
                getString(R.string.spanish),
                getString(R.string.portuguese),
                getString(R.string.french),
                getString(R.string.japanese),
                getString(R.string.hindi),
                getString(R.string.turkish),
                getString(R.string.vietnamese)
        };

        String currentCode = languageManager.getCurrentLanguage();
        int defaultIdx = switch (currentCode) {
            case "zh", "zh-CN" -> 1;
            case "ru" -> 2;
            case "idn" -> 3;
            case "es" -> 4;
            case "pt" -> 5;
            case "fr" -> 6;
            case "ja" -> 7;
            case "hi" -> 8;
            case "tr", "tr-TR" -> 9;
            case "vi" -> 10;
            default -> 0;
        };

        Spinner languageSpinner = findViewById(R.id.language_spinner);
        ArrayAdapter<String> langAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, languageOptions);
        langAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        languageSpinner.setAdapter(langAdapter);
        languageSpinner.setPopupBackgroundResource(R.drawable.bg_popup_menu_rounded);
        languageSpinner.setSelection(defaultIdx);
        languageSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                String code = switch (position) {
                    case 1 -> "zh-CN";
                    case 2 -> "ru";
                    case 3 -> "idn";
                    case 4 -> "es";
                    case 5 -> "pt";
                    case 6 -> "fr";
                    case 7 -> "ja";
                    case 8 -> "hi";
                    case 9 -> "tr";
                    case 10 -> "vi";
                    default -> "en";
                };
                if (!code.equals(languageManager.getCurrentLanguage())) {
                    languageManager.setAppLanguage(code);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        SwitchMaterial switchCrashUpload = findViewById(R.id.switch_crash_upload);
        switchCrashUpload.setChecked(fs.isCrashUploadEnabled());
        switchCrashUpload.setOnCheckedChangeListener((btn, checked) -> {
            fs.setCrashUploadEnabled(checked);
            CrashReporter.refreshCrashlyticsCollection(this);
        });

        SwitchMaterial switchManagedLogin = findViewById(R.id.switch_managed_login);
        switchManagedLogin.setChecked(fs.isLauncherManagedMcLoginEnabled());
        switchManagedLogin.setOnCheckedChangeListener((btn, checked) -> fs.setLauncherManagedMcLoginEnabled(checked));
    }

    private void setupPersonalizeSection() {
        ThemeManager themeManager = new ThemeManager(this);

        View itemSystem = findViewById(R.id.theme_item_system);
        View itemLight = findViewById(R.id.theme_item_light);
        View itemDark = findViewById(R.id.theme_item_dark);

        refreshThemeSelectionUI();

        if (itemSystem != null && itemLight != null && itemDark != null) {
            itemSystem.setOnClickListener(v -> { themeManager.setThemeMode(0); });
            itemLight.setOnClickListener(v -> { themeManager.setThemeMode(1); });
            itemDark.setOnClickListener(v -> { themeManager.setThemeMode(2); });
        }

        setupColorPicker();
    }

    private void refreshThemeSelectionUI() {
        ThemeManager themeManager = new ThemeManager(this);
        int currentMode = themeManager.getCurrentMode();

        TextView textSystem = findViewById(R.id.theme_text_system);
        TextView textLight = findViewById(R.id.theme_text_light);
        TextView textDark = findViewById(R.id.theme_text_dark);

        ImageView iconSystem = findViewById(R.id.theme_icon_system);
        ImageView iconLight = findViewById(R.id.theme_icon_light);
        ImageView iconDark = findViewById(R.id.theme_icon_dark);

        int accent = personalizationManager.getAccentColor();
        int onAccent = personalizationManager.getOnAccentColor(accent);
        int idleText = getColor(R.color.on_surface);
        int idleIcon = getColor(R.color.text_secondary);

        View[] items = {findViewById(R.id.theme_item_system), findViewById(R.id.theme_item_light), findViewById(R.id.theme_item_dark)};
        TextView[] texts = {textSystem, textLight, textDark};
        ImageView[] icons = {iconSystem, iconLight, iconDark};
        float density = getResources().getDisplayMetrics().density;

        for (int i = 0; i < 3; i++) {
            boolean sel = i == currentMode;
            if (items[i] != null) {
                if (sel) {
                    GradientDrawable pill = new GradientDrawable();
                    pill.setShape(GradientDrawable.RECTANGLE);
                    pill.setColor(accent);
                    pill.setCornerRadius(16 * density);
                    items[i].setBackground(pill);
                } else {
                    items[i].setBackgroundResource(R.drawable.bg_segment_idle);
                }
            }
            if (texts[i] != null) {
                texts[i].setTypeface(null, sel ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                texts[i].setTextColor(sel ? onAccent : idleText);
            }
            if (icons[i] != null) {
                icons[i].setImageTintList(ColorStateList.valueOf(sel ? onAccent : idleIcon));
            }
        }
    }

    private void setupColorPicker() {
        colorGridContainer = findViewById(R.id.color_preset_grid);
        moreColorsContainer = findViewById(R.id.color_more_grid);

        if (colorGridContainer != null && moreColorsContainer != null) {
            int currentAccent = personalizationManager.hasCustomAccent()
                    ? personalizationManager.getAccentColor()
                    : PersonalizationManager.PRESET_COLORS[0];
            buildColorGrid(colorGridContainer, PersonalizationManager.PRESET_COLORS, currentAccent);
            buildColorGrid(moreColorsContainer, PersonalizationManager.MORE_COLORS, currentAccent);
            setupMoreColorsToggle(currentAccent);
        }

        android.widget.EditText inputCustomColor = findViewById(R.id.input_custom_color);
        Button btnApplyColor = findViewById(R.id.btn_apply_color);
        if (inputCustomColor != null && btnApplyColor != null) {
            btnApplyColor.setOnClickListener(v -> {
                String input = inputCustomColor.getText().toString().trim();
                try {
                    int color;
                    if (input.startsWith("#")) {
                        color = Color.parseColor(input);
                    } else if (input.contains(",")) {
                        String[] parts = input.split(",");
                        if (parts.length == 3) {
                            color = Color.rgb(Integer.parseInt(parts[0].trim()),
                                    Integer.parseInt(parts[1].trim()),
                                    Integer.parseInt(parts[2].trim()));
                        } else {
                            throw new IllegalArgumentException("Invalid RGB format");
                        }
                    } else {
                        color = Color.parseColor("#" + input);
                    }
                    personalizationManager.setAccentColor(color);
                    refreshColorPickerInPlace();
                } catch (Exception e) {
                    Toast.makeText(this, "Invalid color format", Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    /** Square cell whose height follows its (weighted) width, so swatches stay round at any screen size. */
    private static final class SquareCell extends FrameLayout {
        SquareCell(android.content.Context c) { super(c); }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec);
            int exact = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
            super.onMeasure(exact, exact);
        }
    }

    private void setupMoreColorsToggle(int currentAccent) {
        View toggle = findViewById(R.id.more_colors_toggle);
        ImageView chevron = findViewById(R.id.more_colors_chevron);
        if (toggle == null || moreColorsContainer == null) return;

        boolean inMore = false;
        for (int c : PersonalizationManager.MORE_COLORS) if (c == currentAccent) { inMore = true; break; }
        if (inMore && !moreExpanded) moreExpanded = true;

        moreColorsContainer.setVisibility(moreExpanded ? View.VISIBLE : View.GONE);
        if (chevron != null) chevron.setRotation(moreExpanded ? 180f : 0f);

        toggle.setOnClickListener(v -> {
            moreExpanded = !moreExpanded;
            View panel = findViewById(R.id.section_personalize);
            if (panel instanceof ViewGroup) {
                android.transition.TransitionManager.beginDelayedTransition((ViewGroup) panel,
                        new android.transition.AutoTransition().setDuration(220));
            }
            moreColorsContainer.setVisibility(moreExpanded ? View.VISIBLE : View.GONE);
            if (chevron != null) chevron.animate().rotation(moreExpanded ? 180f : 0f).setDuration(180).start();
        });
    }

    private void buildColorGrid(LinearLayout container, int[] colors, int selectedColor) {
        container.removeAllViews();

        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (4 * density);
        int checkSize = (int) (16 * density);
        int columns = 8;

        for (int index = 0; index < colors.length; ) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setWeightSum(columns);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            for (int col = 0; col < columns && index < colors.length; col++, index++) {
                final int color = colors[index];
                boolean selected = color == selectedColor;

                SquareCell cell = new SquareCell(this);
                cell.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                cell.setPadding(pad, pad, pad, pad);

                View swatch = new View(this);
                swatch.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                GradientDrawable fill = new GradientDrawable();
                fill.setShape(GradientDrawable.OVAL);
                fill.setColor(color);
                if (selected) {
                    // Ring + gap + fill: reads as "selected" without a heavy outline.
                    GradientDrawable ring = new GradientDrawable();
                    ring.setShape(GradientDrawable.OVAL);
                    ring.setColor(Color.TRANSPARENT);
                    ring.setStroke((int) (2 * density), color);
                    LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{ring, fill});
                    int gap = (int) (4 * density);
                    layers.setLayerInset(1, gap, gap, gap, gap);
                    swatch.setBackground(layers);
                } else {
                    swatch.setBackground(fill);
                }
                cell.addView(swatch);

                if (selected) {
                    ImageView check = new ImageView(this);
                    FrameLayout.LayoutParams checkParams = new FrameLayout.LayoutParams(checkSize, checkSize);
                    checkParams.gravity = Gravity.CENTER;
                    check.setLayoutParams(checkParams);
                    check.setImageResource(R.drawable.ic_check);
                    check.setColorFilter(personalizationManager.getOnAccentColor(color));
                    cell.addView(check);
                }

                cell.setClickable(true);
                cell.setFocusable(true);
                cell.setContentDescription(String.format("#%06X", color & 0xFFFFFF));
                cell.setOnClickListener(v -> {
                    personalizationManager.setAccentColor(color);
                    refreshColorPickerInPlace();
                });
                DynamicAnim.applyPressScale(cell);

                row.addView(cell);
            }
            // Keep the last, partial row aligned with the grid above it.
            container.addView(row);
        }
    }

    private void refreshColorPickerInPlace() {
        setupColorPicker();
        PersonalizationManager pm = new PersonalizationManager(this);
        int accent = pm.getAccentColor();

        pm.applyToActivity(this);

        refreshThemeSelectionUI();


        View settingsTitle = findViewById(R.id.settings_title);
        if (settingsTitle instanceof TextView && accent != 0) {
            ((TextView) settingsTitle).setTextColor(pm.getAccentTextColor());
        }

        SwitchMaterial switchManagedLogin = findViewById(R.id.switch_managed_login);
        if (switchManagedLogin != null && accent != 0) {
            int[][] states = {{android.R.attr.state_checked}, {}};
            switchManagedLogin.setThumbTintList(new ColorStateList(states, new int[]{accent, 0xFFAAAAAA}));
            int trackChecked = Color.argb(100, Color.red(accent), Color.green(accent), Color.blue(accent));
            switchManagedLogin.setTrackTintList(new ColorStateList(states, new int[]{trackChecked, 0xFF555555}));
        }

        SwitchMaterial switchCrashUpload = findViewById(R.id.switch_crash_upload);
        if (switchCrashUpload != null && accent != 0) {
            int[][] states = {{android.R.attr.state_checked}, {}};
            switchCrashUpload.setThumbTintList(new ColorStateList(states, new int[]{accent, 0xFFAAAAAA}));
            int trackChecked = Color.argb(100, Color.red(accent), Color.green(accent), Color.blue(accent));
            switchCrashUpload.setTrackTintList(new ColorStateList(states, new int[]{trackChecked, 0xFF555555}));
        }

        TextView navAppName = findViewById(R.id.nav_app_name);
        if (navAppName != null && accent != 0) {
            pm.applySolidAccentText(navAppName, accent);
        }

        Button navSignInBtn = findViewById(R.id.nav_sign_in_button);
        if (navSignInBtn != null && accent != 0) {
            navSignInBtn.setBackgroundTintList(ColorStateList.valueOf(accent));
            navSignInBtn.setTextColor(pm.getOnAccentColor(accent));
        }

        int[] navTabIds = {R.id.nav_tab_launch, R.id.nav_tab_about, R.id.nav_tab_settings};
        for (int id : navTabIds) {
            View navTab = findViewById(id);
            if (navTab != null && id == R.id.nav_tab_settings && accent != 0) {
                if (navTab instanceof TextView) {
                    TextView tv = (TextView) navTab;
                    tv.setTextColor(pm.getAccentTextColor());
                    tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
                }
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        setActiveNavTab(R.id.nav_tab_settings);
    }
    private void setupNavBar() {
        setActiveNavTab(R.id.nav_tab_settings);
        findViewById(R.id.nav_tab_settings).setOnClickListener(v -> {});
    }

    @Override
    protected void onPostCreate(@androidx.annotation.Nullable android.os.Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        DynamicAnim.staggerIn(findViewById(R.id.section_basic), findViewById(R.id.section_personalize));
    }
}
