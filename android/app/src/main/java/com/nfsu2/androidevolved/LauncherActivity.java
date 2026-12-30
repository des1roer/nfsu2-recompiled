package com.nfsu2.androidevolved;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.content.res.AssetFileDescriptor;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Launcher in the style of the MW and Carbon ports: game files and PLAY on the left, options on the
 * right (Vulkan driver, resolution, frame cap, widescreen, compatibility).
 */
public final class LauncherActivity extends Activity {
    private static final int REQUEST_DRIVER_ZIP = 45, REQUEST_DRIVER_PROBE = 46;
    // NFSU2 green.
    private static final int ACCENT = 0xFF8EE03A;
    /** {label, guest language name, LANGUAGES/<file>.bin}. */
    private static final String[][] LANGUAGES = {
        {"Español", "Spanish", "Spanish"}, {"English", "English UK", "English"},
        {"Français", "French", "French"}, {"Deutsch", "German", "German"},
        {"Italiano", "Italian", "Italian"}, {"Nederlands", "Dutch", "Dutch"},
        {"Svenska", "Swedish", "Swedish"}, {"Dansk", "Danish", "Danish"},
        {"日本語", "Japanese", "Japanese"}, {"한국어", "Korean", "Korean"},
        {"繁體中文", "Chinese (Traditional)", "Chinese"}, {"ไทย", "Thai", "Thailand"}
    };

    private LinearLayout checksList, optionsList;
    private TextView status;
    private Button play, access;
    private boolean playAfterProbe, checkingUpdates, resumed, extracting, extractFailed;
    private String extractStatus = "";
    /** Game files packed into the APK under assets/nfsu2 (see app/build.gradle). */
    private static final String BUNDLE = "nfsu2";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        setContentView(buildScreen());
        if (android.os.Process.is64Bit()) worker.execute(this::selectBundledDriver);
        checkUpdates(false);
        String updated = ReleaseUpdates.pendingWhatsNew(this);
        if (updated != null) showWhatsNew(updated);
    }

    /** First launch after an update: the installed version's release notes from GitHub. */
    private void showWhatsNew(String version) {
        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(getString(R.string.updated_title, version))
                .setMessage(R.string.loading_whats_new)
                .setPositiveButton(R.string.common_ok, (d, which) -> ReleaseUpdates.whatsNewSeen(this))
                .setNeutralButton(R.string.view_on_github, (d, which) -> {
                    ReleaseUpdates.whatsNewSeen(this);
                    openUrl(Uri.parse(ReleaseUpdates.releaseUrl(version)));
                })
                .setOnCancelListener(d -> ReleaseUpdates.whatsNewSeen(this))
                .show();
        ReleaseUpdates.releaseNotes(this, version, notes -> {
            if (!dialog.isShowing()) return;
            // In the app, skip the download/install preamble of the release page.
            int start = notes == null ? -1 : (notes.indexOf("What's Changed") >= 0 ? notes.indexOf("What's Changed") : notes.indexOf("Novedades"));
            if (start > 0) notes = notes.substring(start);
            dialog.setMessage(notes != null ? notes
                    : getString(R.string.whats_new_unavailable));
        });
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        refresh();
        String crash = Diagnostics.unreportedCrash(this);
        if (crash != null) {
            Diagnostics.acknowledgeCrashes(this);
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.crash_title).setMessage(getString(R.string.crash_prompt, crash))
                    .setPositiveButton(R.string.report_on_github, (dialog, which) -> prepareReport(crash))
                    .setNegativeButton(R.string.not_now, null).show();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    // ---- Screen ------------------------------------------------------------------------------------------

    private View buildScreen() {
        FrameLayout screen = new FrameLayout(this);
        screen.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xFF060D08, 0xFF0B2210, 0xFF060D08}));
        LinearLayout columns = new LinearLayout(this);
        columns.setPadding(dp(24), dp(10), dp(24), dp(10));
        screen.addView(columns, new FrameLayout.LayoutParams(-1, -1));

        // Left: logo, game files and PLAY.
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER_HORIZONTAL);
        ScrollView leftScroll = new ScrollView(this);
        leftScroll.setFillViewport(true);
        leftScroll.addView(left);
        columns.addView(leftScroll, new LinearLayout.LayoutParams(0, -1, 1.1f));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.icono);
        logo.setAdjustViewBounds(true);
        header.addView(logo, new LinearLayout.LayoutParams(dp(76), dp(76)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(14), 0, 0, 0);
        titles.addView(label("Need for Speed Underground 2", 18, Color.WHITE, true));
        titles.addView(label(getString(R.string.launcher_subtitle), 12, 0x99FFFFFF, false));
        header.addView(titles);
        left.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout card = card();
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
        cardParams.topMargin = dp(8);
        left.addView(card, cardParams);
        card.addView(label(getString(R.string.launcher_game_files), 12, ACCENT, true));
        status = label("", 13, 0xDDFFFFFF, false);
        status.setPadding(0, dp(4), 0, dp(6));
        card.addView(status);
        checksList = new LinearLayout(this);
        checksList.setOrientation(LinearLayout.VERTICAL);
        card.addView(checksList);

        play = actionButton(getString(R.string.launcher_play), true);
        play.setOnClickListener(view -> play());
        LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(-1, dp(54));
        playParams.topMargin = dp(8);
        left.addView(play, playParams);

        access = actionButton(getString(R.string.launcher_allow_storage_access), false);
        access.setOnClickListener(view -> requestAccess());
        LinearLayout.LayoutParams accessParams = new LinearLayout.LayoutParams(-1, dp(46));
        accessParams.topMargin = dp(10);
        left.addView(access, accessParams);

        // Right: options.
        LinearLayout right = card();
        LinearLayout.LayoutParams rightParams = new LinearLayout.LayoutParams(0, -1, 1f);
        rightParams.leftMargin = dp(24);
        columns.addView(right, rightParams);
        right.addView(label(getString(R.string.launcher_options), 12, ACCENT, true));
        TextView note = label(getString(R.string.launcher_options_apply_on_play), 12, 0x88FFFFFF, false);
        note.setPadding(0, dp(2), 0, dp(4));
        right.addView(note);
        ScrollView scroll = new ScrollView(this);
        optionsList = new LinearLayout(this);
        optionsList.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(optionsList);
        right.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        return screen;
    }

    private void refresh() {
        boolean allowed = allowed();
        File root = gameRoot();
        checksList.removeAllViews();
        boolean exe = allowed && new File(root, "SPEED2.EXE").isFile();
        addCheck("SPEED2.EXE", exe, true);
        StringBuilder missing = new StringBuilder();
        for (String folder : new String[] {"GLOBAL", "TRACKS", "CARS", "FRONTEND", "LANGUAGES"})
            if (!(allowed && new File(root, folder).isDirectory())) missing.append(missing.length() == 0 ? "" : ", ").append(folder);
        addCheck(missing.length() == 0 ? getString(R.string.launcher_game_folders) : getString(R.string.launcher_missing_folders, missing), missing.length() == 0, true);
        addCheck(getString(R.string.launcher_widescreen_hud),
                allowed && new File(root, "scripts/NFSUnderground2.WidescreenFix.dat").isFile(), false);
        // Without it the game has no text: JUGAR stays off, so say which file is missing.
        boolean language = allowed && !languages().isEmpty();
        if (exe && !language) addCheck(getString(R.string.launcher_check_language_missing), false, true);
        // The European region loads GLOBAL/GLOBALTEXTURESROW.BIN instead of GLOBALTEXTURESNA.BIN; only
        // European discs install it, and without it the game cannot load its global textures.
        boolean region = !"eu".equals(GameOptions.regionValue(this))
                || (allowed && fileIgnoringCase(new File(root, "GLOBAL"), "GLOBALTEXTURESROW.BIN"));
        if (!region) addCheck(getString(R.string.launcher_check_region_rows), false, true);
        boolean ready = exe && language && region;
        status.setText(!allowed ? getString(R.string.launcher_status_allow_access)
                : ready ? getString(R.string.launcher_status_game_root) : getString(R.string.launcher_status_copy_files));
        if (ready) {
            // The mods folder (GameMods): created with its instructions, its mods listed here.
            GameMods.prepare();
            List<String> mods = GameMods.names();
            if (!mods.isEmpty()) addCheck(GameOptions.get(this, GameOptions.MODS).equals("on")
                    ? getString(R.string.launcher_check_mods, String.join(", ", mods))
                    : getString(R.string.launcher_check_mods_off, mods.size()), true, true);
        }
        play.setEnabled(ready);
        play.setAlpha(ready ? 1f : .45f);
        access.setVisibility(allowed ? View.GONE : View.VISIBLE);
        refreshOptions();
        if (allowed && !extracting && !extractFailed && hasBundledGame() && !bundleExtracted()) extractBundledGame();
        if (extracting) {
            status.setText(extractStatus);
            play.setEnabled(false);
            play.setAlpha(.45f);
        }
    }

    // ---- Bundled game files ----------------------------------------------------------------------------

    private boolean hasBundledGame() {
        try {
            String[] files = getAssets().list(BUNDLE);
            return files != null && files.length > 0;
        } catch (IOException error) { return false; }
    }

    /** Changes with every install, so an updated APK unpacks its files again. */
    private String bundleStamp() {
        try { return String.valueOf(getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime); }
        catch (PackageManager.NameNotFoundException error) { return "0"; }
    }

    private File bundleMarker() { return new File(gameRoot(), ".bundle_installed"); }

    private boolean bundleExtracted() {
        try {
            return bundleMarker().isFile()
                    && new String(Files.readAllBytes(bundleMarker().toPath()), StandardCharsets.UTF_8).trim().equals(bundleStamp());
        } catch (IOException error) { return false; }
    }

    private void listAssets(String path, List<String> out) throws IOException {
        String[] children = getAssets().list(path);
        if (children == null || children.length == 0) { out.add(path); return; }
        for (String child : children) listAssets(path + "/" + child, out);
    }

    private void extractBundledGame() {
        extracting = true;
        extractStatus = "Подготовка файлов игры…";
        status.setText(extractStatus);
        play.setEnabled(false);
        play.setAlpha(.45f);
        File root = gameRoot();
        worker.execute(() -> {
            try {
                List<String> files = new ArrayList<>();
                listAssets(BUNDLE, files);
                byte[] buffer = new byte[1 << 20];
                for (int i = 0; i < files.size(); i++) {
                    String asset = files.get(i);
                    String name = asset.substring(BUNDLE.length() + 1);
                    if (name.equalsIgnoreCase("speed2.exe")) name = "SPEED2.EXE";
                    File out = new File(root, name);
                    long size = -1;
                    try (AssetFileDescriptor fd = getAssets().openFd(asset)) { size = fd.getLength(); }
                    catch (IOException compressed) { /* length unknown: always copy */ }
                    // A partly unpacked game resumes where it stopped.
                    if (size >= 0 && out.isFile() && out.length() == size) continue;
                    File parent = out.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs())
                        throw new IOException("Не удалось создать папку " + parent);
                    File part = new File(out.getPath() + ".part");
                    try (InputStream in = getAssets().open(asset); OutputStream dst = new FileOutputStream(part)) {
                        for (int n; (n = in.read(buffer)) > 0; ) dst.write(buffer, 0, n);
                    }
                    if (out.exists() && !out.delete()) throw new IOException("Не удалось заменить " + out);
                    if (!part.renameTo(out)) throw new IOException("Не удалось записать " + out);
                    int percent = (i + 1) * 100 / files.size();
                    String text = "Распаковка файлов игры: " + percent + "% (" + (i + 1) + " из " + files.size() + ")";
                    main.post(() -> { extractStatus = text; if (extracting) status.setText(text); });
                }
                Files.write(bundleMarker().toPath(), bundleStamp().getBytes(StandardCharsets.UTF_8));
                main.post(() -> { extracting = false; refresh(); });
            } catch (Exception error) {
                main.post(() -> {
                    extracting = false;
                    extractFailed = true;
                    refresh();
                    message("Файлы игры", "Не удалось распаковать файлы игры: " + error.getMessage()
                            + "\n\nПроверьте, что во внутренней памяти свободно не меньше 2 ГБ, и откройте приложение снова.");
                });
            }
        });
    }

    /** The game resolves names without case (gamePath); Android storage does not. */
    private static boolean fileIgnoringCase(File directory, String name) {
        String[] names = directory.list();
        if (names != null) for (String entry : names) if (entry.equalsIgnoreCase(name)) return true;
        return false;
    }

    private void refreshOptions() {
        optionsList.removeAllViews();
        GpuDrivers.Driver driver = GpuDrivers.selected(this);
        optionsList.addView(optionRow(getString(R.string.interface_language), interfaceLanguageLabel(), this::chooseInterfaceLanguage));
        // Custom drivers (libadrenotools) exist only in the 64-bit build.
        if (android.os.Process.is64Bit())
            optionsList.addView(optionRow(getString(R.string.vulkan_driver), driver == null ? getString(R.string.system_driver) : driver.name, this::chooseDriver));
        optionsList.addView(optionRow(getString(R.string.test_driver), getString(R.string.gpu_and_vulkan_features), () -> probeDriver(false)));
        optionsList.addView(optionRow(getString(R.string.game_language), languageLabel(), this::chooseLanguage));
        optionsList.addView(optionRow(getString(R.string.reset_graphics_cache), getString(R.string.regenerate_shaders), () -> GraphicsCache.prompt(this)));
        for (GameOptions.Option option : GameOptions.ALL)
            optionsList.addView(optionRow(option.title(this), option.label(this, GameOptions.get(this, option.key)), () -> chooseOption(option)));
        optionsList.addView(optionRow(getString(R.string.online_server), GameOptions.onlineServer(this), this::chooseOnlineServer));
        optionsList.addView(optionRow(getString(R.string.check_updates),
                checkingUpdates ? getString(R.string.checking_github) : getString(R.string.version_label, ReleaseUpdates.installed(this) + " · " + getString(R.string.build_date)), () -> checkUpdates(true)));
        optionsList.addView(optionRow(getString(R.string.report_problem), getString(R.string.full_log_to_github), () -> prepareReport(null)));
    }

    // ---- Options ---------------------------------------------------------------------------------------

    private String interfaceLanguageLabel() {
        if (Build.VERSION.SDK_INT < 33) return getString(R.string.interface_language_system);
        android.app.LocaleManager manager = getSystemService(android.app.LocaleManager.class);
        if (manager == null || manager.getApplicationLocales().isEmpty()) return getString(R.string.interface_language_system);
        java.util.Locale locale = manager.getApplicationLocales().get(0);
        return locale.getDisplayLanguage(locale);
    }

    private void chooseInterfaceLanguage() {
        if (Build.VERSION.SDK_INT >= 33) {
            startActivity(new Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.parse("package:" + getPackageName())));
        } else {
            message(getString(R.string.interface_language), getString(R.string.interface_language_legacy_message));
        }
    }

    private List<String[]> languages() {
        List<String[]> found = new ArrayList<>();
        File root = gameRoot();
        for (String[] language : LANGUAGES)
            if (new File(root, "LANGUAGES/" + language[2] + ".bin").isFile()) found.add(language);
        return found;
    }

    private String languageLabel() {
        String current = GameOptions.language(this);
        for (String[] language : LANGUAGES) if (language[1].equals(current)) return language[0];
        return current;
    }

    private void chooseLanguage() {
        List<String[]> found = allowed() ? languages() : new ArrayList<>();
        if (found.isEmpty()) { message(getString(R.string.game_language), getString(R.string.no_game_languages_found)); return; }
        String[] names = new String[found.size()];
        int checked = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = found.get(i)[0];
            if (found.get(i)[1].equals(GameOptions.language(this))) checked = i;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(R.string.game_language)
                .setSingleChoiceItems(names, checked, (dialog, which) -> {
                    GameOptions.prefs(this).edit().putString(GameOptions.LANGUAGE, found.get(which)[1]).apply();
                    dialog.dismiss(); refreshOptions();
                }).setNegativeButton(R.string.common_cancel, null).show();
    }

    private void chooseOption(GameOptions.Option option) {
        String current = GameOptions.get(this, option.key);
        int checked = 0;
        for (int i = 0; i < option.values.length; i++) if (option.values[i].equals(current)) checked = i;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(option.title(this))
                .setSingleChoiceItems(option.labels(this), checked, (dialog, which) -> {
                    GameOptions.set(this, option.key, option.values[which]);
                    dialog.dismiss(); refreshOptions();
                }).setNegativeButton(R.string.common_cancel, null).show();
    }

    private void chooseOnlineServer() {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(GameOptions.onlineServer(this));
        input.setSelection(input.getText().length());
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(R.string.online_server)
                .setMessage(R.string.online_server_description)
                .setView(box)
                .setPositiveButton(R.string.common_save, (dialog, which) -> {
                    String value = input.getText().toString().trim();
                    if (!GameOptions.validServer(value)) { message(getString(R.string.online_server), getString(R.string.online_server_invalid, value)); return; }
                    GameOptions.prefs(this).edit().putString(GameOptions.ONLINE_SERVER, value).apply();
                    refreshOptions();
                })
                .setNeutralButton(R.string.common_restore, (dialog, which) -> {
                    GameOptions.prefs(this).edit().remove(GameOptions.ONLINE_SERVER).apply();
                    refreshOptions();
                })
                .setNegativeButton(R.string.common_cancel, null).show();
    }

    /** Title of the driver dialog: this phone's GPU and the driver that suits it (GpuAdvice). */
    private android.view.View driverAdviceTitle() {
        String renderer = GpuAdvice.renderer(this);
        float density = getResources().getDisplayMetrics().density;
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = Math.round(22 * density);
        box.setPadding(padding, padding, padding, Math.round(6 * density));
        android.widget.TextView title = new android.widget.TextView(this);
        title.setText(R.string.vulkan_driver);
        title.setTextSize(20);
        title.setTextColor(0xFFFFFFFF);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        android.widget.TextView advice = new android.widget.TextView(this);
        advice.setText((renderer.isEmpty() ? "" : getString(R.string.gpu_renderer_line, renderer) + "\n") + GpuAdvice.advice(this, GpuAdvice.family(renderer)));
        advice.setTextSize(14);
        advice.setTextColor(0xCCFFFFFF);
        advice.setPadding(0, Math.round(8 * density), 0, 0);
        box.addView(title);
        box.addView(advice);
        return box;
    }

    private void chooseDriver() {
        List<GpuDrivers.Driver> drivers = GpuDrivers.list(this);
        String[] names = new String[drivers.size() + 1];
        names[0] = getString(R.string.system_vulkan_driver);
        int selected = 0;
        for (int i = 0; i < drivers.size(); ++i) {
            names[i + 1] = drivers.get(i).name;
            if (drivers.get(i).id.equals(GpuDrivers.selectedId(this))) selected = i + 1;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setCustomTitle(driverAdviceTitle())
                .setSingleChoiceItems(names, selected, (dialog, which) -> {
                    GpuDrivers.select(this, which == 0 ? "" : drivers.get(which - 1).id);
                    refreshOptions(); dialog.dismiss();
                    String renderer = GpuAdvice.renderer(this);
                    if (which > 0 && GpuAdvice.mismatched(GpuAdvice.family(renderer), drivers.get(which - 1).name))
                        message(getString(R.string.vulkan_driver), getString(R.string.driver_wrong_gpu, renderer));
                })
                .setPositiveButton(R.string.import_zip, (dialog, which) -> startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),
                        REQUEST_DRIVER_ZIP))
                .setNeutralButton(R.string.remove_selected, (dialog, which) -> {
                    GpuDrivers.Driver driver = GpuDrivers.selected(this);
                    if (driver == null) return;
                    try { GpuDrivers.remove(this, driver); refreshOptions(); }
                    catch (java.io.IOException error) { message(getString(R.string.vulkan_driver), GpuDrivers.errorMessage(this, error)); }
                })
                .setNegativeButton(R.string.common_back, null).show();
    }

    private void probeDriver(boolean thenPlay) {
        playAfterProbe = thenPlay;
        play.setEnabled(false);
        startActivityForResult(new Intent(this, GpuProbeActivity.class), REQUEST_DRIVER_PROBE);
    }

    private String localizeProbeError(String error) {
        if (error.equals("No se pudo abrir el driver seleccionado")) return getString(R.string.gpu_probe_open_selected_failed);
        if (error.equals("No se encontró una GPU Vulkan")) return getString(R.string.gpu_probe_no_gpu);
        String prefix = "No se pudo ejecutar la prueba: ";
        if (error.startsWith(prefix)) return getString(R.string.gpu_probe_execution_failed, error.substring(prefix.length()));
        if (error.equals("La prueba del driver excedió 20 segundos")) return getString(R.string.gpu_probe_timeout);
        return error;
    }

    private void showDriverReport(String report) {
        play.setEnabled(true);
        try {
            org.json.JSONObject gpu = new org.json.JSONObject(report);
            boolean failed = gpu.optBoolean("driverLoadFailed") || gpu.has("probeError");
            if (playAfterProbe && !failed && gpu.optBoolean("compatible")) { playAfterProbe = false; launch(); return; }
            // The player pressed PLAY: a driver that loads but lacks a feature the
            // probe checks may still run the game (issue #1107), so offer it.
            boolean wantedToPlay = playAfterProbe && !failed;
            playAfterProbe = false;
            String text = failed ? getString(R.string.driver_test_failed, localizeProbeError(gpu.optString("probeError", getString(R.string.driver_test_start_error))))
                    : getString(R.string.driver_report_gpu, gpu.optString("gpu")) + "\n"
                      + getString(R.string.driver_report_vulkan, gpu.optString("vulkan")) + "\n"
                      + getString(R.string.driver_report_driver, gpu.optString("driverName", "—"), gpu.optString("driverInfo", "")) + "\n"
                      + (gpu.optBoolean("bcTextures") ? getString(R.string.driver_report_bc_gpu) : getString(R.string.driver_report_bc_cpu))
                      + (gpu.optString("vertexFormatsMissing").isEmpty() ? ""
                              : "\n" + getString(R.string.driver_report_vertex_missing, gpu.optString("vertexFormatsMissing")))
                      + "\n" + (gpu.optBoolean("compatible") ? getString(R.string.driver_report_compatible)
                              : getString(R.string.driver_report_missing, gpu.optJSONArray("missing")));
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.driver_test_title).setMessage(text).setPositiveButton(R.string.common_ok, null)
                    .setNeutralButton(R.string.use_system_driver, (dialog, which) -> { GpuDrivers.select(this, ""); refreshOptions(); })
                    .setNegativeButton(wantedToPlay ? getString(R.string.play_anyway) : null, wantedToPlay ? (dialog, which) -> launch() : null)
                    .show();
        } catch (Exception error) { message(getString(R.string.driver_test_title), getString(R.string.driver_diagnostic_invalid, error.getMessage())); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_DRIVER_PROBE) {
            showDriverReport(resultCode == RESULT_OK && data != null ? data.getStringExtra("gpu_report")
                    : "{\"probeError\":" + org.json.JSONObject.quote(getString(R.string.driver_test_cancelled)) + ",\"driverLoadFailed\":true}");
        } else if (requestCode == REQUEST_DRIVER_ZIP && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri zip = data.getData();
            status.setText(R.string.importing_vulkan_driver);
            worker.execute(() -> {
                try {
                    GpuDrivers.Driver driver = GpuDrivers.importZip(this, zip);
                    main.post(() -> {
                        GpuDrivers.select(this, driver.id); refresh();
                        status.setText(getString(R.string.driver_imported, driver.name));
                    });
                } catch (Exception error) {
                    main.post(() -> { refresh(); message(getString(R.string.vulkan_driver), getString(R.string.driver_import_failed, GpuDrivers.errorMessage(this, error))); });
                }
            });
        }
    }

    /**
     * Once per install, on the worker: GPUs listed in GpuDrivers.BUNDLED_DRIVER_GPUS get the bundled Turnip
     * unless a driver is already chosen. A later switch back to the system driver is kept.
     */
    private void selectBundledDriver() {
        android.content.SharedPreferences prefs = GameOptions.prefs(this);
        if (prefs.getBoolean("bundled_driver_checked", false)) return;
        String renderer = GpuModel.renderer();
        if (renderer != null && GpuDrivers.BUNDLED_DRIVER_GPUS.matcher(renderer).find() && GpuDrivers.selected(this) == null) {
            try {
                GpuDrivers.Driver driver = GpuDrivers.installBundled(this);
                GpuDrivers.select(this, driver.id);
                main.post(() -> {
                    refresh();
                    message(getString(R.string.vulkan_driver), getString(R.string.bundled_driver_selected, driver.name, renderer));
                });
            } catch (Exception error) {
                android.util.Log.w("NFSU2", "Bundled Vulkan driver not installed", error);
            }
        }
        prefs.edit().putBoolean("bundled_driver_checked", true).apply();
    }

    // ---- Updates and reports ---------------------------------------------------------------------------

    private void checkUpdates(boolean manual) {
        if (checkingUpdates) return;
        checkingUpdates = true;
        if (optionsList != null) refreshOptions();
        ReleaseUpdates.check(this, manual, result -> {
            checkingUpdates = false;
            if (isFinishing() || isDestroyed()) return;
            refreshOptions();
            if (result.error != null) { if (manual) message(getString(R.string.updates_title), result.error); return; }
            if (!ReleaseVersion.newer(result.tag, ReleaseUpdates.release(this))) {
                if (manual) message(getString(R.string.updates_title), getString(R.string.updates_current_latest, ReleaseUpdates.release(this)));
                return;
            }
            android.content.SharedPreferences updates = ReleaseUpdates.prefs(this);
            if (!manual && result.tag.equals(updates.getString("notified_tag", ""))) return;
            updates.edit().putString("notified_tag", result.tag).apply();
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(getString(R.string.update_available_title, result.tag))
                    .setMessage(R.string.update_available_message)
                    .setPositiveButton(R.string.update_now, (dialog, which) -> openUrl(Uri.parse(result.url)))
                    .setNegativeButton(R.string.update_later, null).show();
        });
    }

    /**
     * Opens a GitHub issue with the error lines of the last session already written: most players
     * cannot attach a file. The longer log is left on the clipboard, and the full ZIP can still be
     * saved when a developer asks for it.
     */
    private void prepareReport(String crash) {
        status.setText(R.string.report_preparing);
        worker.execute(() -> {
            try {
                Diagnostics.Issue issue = Diagnostics.issue(this, crash);
                main.post(() -> {
                    refresh();
                    if (isFinishing() || isDestroyed()) return;
                    new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle(R.string.report_title)
                            .setMessage(R.string.report_github_message)
                            .setPositiveButton(R.string.open_github, (dialog, which) -> {
                                try {
                                    ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(
                                            android.content.ClipData.newPlainText("log", issue.log));
                                } catch (RuntimeException ignored) { }  // only a convenience
                                openUrl(issue.uri);
                            })
                            .setNeutralButton(R.string.save_zip, (dialog, which) -> saveReportZip())
                            .setNegativeButton(R.string.common_cancel, null).show();
                });
            } catch (Exception error) {
                main.post(() -> { refresh(); message(getString(R.string.report_problem), getString(R.string.report_prepare_failed, error.getMessage())); });
            }
        });
    }

    private void saveReportZip() {
        worker.execute(() -> {
            try {
                String location = Diagnostics.saveToDownloads(this, Diagnostics.createReport(this));
                main.post(() -> message(getString(R.string.save_zip), getString(R.string.report_zip_saved, location)));
            } catch (Exception error) {
                main.post(() -> message(getString(R.string.report_problem), getString(R.string.report_prepare_failed, error.getMessage())));
            }
        });
    }

    private void openUrl(Uri uri) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); }
        catch (android.content.ActivityNotFoundException error) { message("GitHub", getString(R.string.browser_missing, uri)); }
    }

    // ---- Launch ----------------------------------------------------------------------------------------

    private void play() {
        if (suggest64BitApk()) return;
        if (warnUnsupportedMods()) return;
        if (suggestLighterSettings()) return;
        if (android.os.Process.is64Bit() && GpuDrivers.selected(this) != null) probeDriver(true);
        else launch();
    }

    // SoCs whose GPU cannot run the game at 75-100% resolution: PowerVR BXM/GE83xx,
    // Mali-G52/G57 MC1-2, Adreno 610/613/619. Moto g54 reports (MT6855) showed lag and
    // audio cuts at native resolution. Asked once; the options stay the player's.
    private static final String[] WEAK_GPU_SOCS = {"MT6855", "MT6765", "MT6762", "MT6768", "MT6769", "MT6785",
            "MT6789", "MT6833", "MT6835", "T606", "T612", "T616", "T618", "UMS9230", "SC9863", "SM6225", "SM4350",
            "SM4450", "SM6115"};

    // A 64-bit phone running the 32-bit APK: slower code and no Turnip/PanVK drivers.
    // About 40 reports in two weeks came from such phones (Dimensity 7050, Helio G85/G99,
    // Snapdragon 4 Gen 2). The arm64 APK installs over this one and keeps the saves.
    // Asked once.
    // .asi/.dll/.exe files in the mods folder cannot run: the game is the lifted original
    // executable. Said once for each set of such files.
    private boolean warnUnsupportedMods() {
        if (!GameOptions.get(this, GameOptions.MODS).equals("on")) return false;
        List<String> code = GameMods.unsupported();
        String key = String.join("|", code);
        if (code.isEmpty() || key.equals(GameOptions.prefs(this).getString("mods_unsupported_shown", ""))) return false;
        GameOptions.prefs(this).edit().putString("mods_unsupported_shown", key).apply();
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Mods no compatibles")
                .setMessage(String.format("Estos archivos de la carpeta mods son programas (.asi, .dll o .exe) y no pueden funcionar en Android: el juego es una traducción del ejecutable original. Se ignoran. Los mods de datos (coches, texturas, vinilos...) sí funcionan.\n\n%s", String.join("\n", code)))
                .setPositiveButton("Jugar así", (dialog, which) -> play())
                .show();
        return true;
    }

    private boolean suggest64BitApk() {
        if (android.os.Process.is64Bit() || Build.SUPPORTED_64_BIT_ABIS.length == 0
                || GameOptions.prefs(this).getBoolean("abi_asked", false)) return false;
        GameOptions.prefs(this).edit().putBoolean("abi_asked", true).apply();
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Versión de 64 bits disponible")
                .setMessage("Tu teléfono es de 64 bits, pero tienes instalado el APK de 32 bits (armeabi-v7a). El APK arm64 va más rápido y admite drivers Turnip y PanVK. Se instala encima de esta versión y conserva tus partidas y ajustes.")
                .setPositiveButton("Descargar arm64", (dialog, which) -> openUrl(Uri.parse(ReleaseUpdates.LATEST_PAGE)))
                .setNegativeButton("Jugar así", (dialog, which) -> play())
                .show();
        return true;
    }

    private boolean suggestLighterSettings() {
        if (Build.VERSION.SDK_INT < 31 || GameOptions.prefs(this).getBoolean("light_settings_asked", false)) return false;
        String soc = Build.SOC_MODEL == null ? "" : Build.SOC_MODEL.toUpperCase(java.util.Locale.ROOT);
        boolean weak = false;
        for (String model : WEAK_GPU_SOCS) if (soc.contains(model)) weak = true;
        String resolution = GameOptions.get(this, GameOptions.RESOLUTION);
        if (!weak || !(resolution.equals("100") || resolution.equals("75"))) return false;
        GameOptions.prefs(this).edit().putBoolean("light_settings_asked", true).apply();
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Ajustes para tu teléfono")
                .setMessage("La GPU de este teléfono no llega a resolución nativa o al 75%: el juego va lento y el sonido se corta. ¿Usar resolución al 50%? Puedes cambiarlo después en Opciones.")
                .setPositiveButton("Usar ajustes ligeros", (dialog, which) -> {
                    GameOptions.prefs(this).edit().putString(GameOptions.RESOLUTION, "50").apply();
                    refreshOptions();
                    play();
                })
                .setNegativeButton("Jugar así", (dialog, which) -> play())
                .show();
        return true;
    }

    private void launch() {
        // Each launch uses a fresh guest machine in the dedicated :game process.
        android.app.ActivityManager manager = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        List<android.app.ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
        if (processes != null) for (android.app.ActivityManager.RunningAppProcessInfo process : processes)
            if (process.uid == android.os.Process.myUid() && process.processName.equals(getPackageName() + ":game"))
                android.os.Process.killProcess(process.pid);
        DisplayMetrics metrics = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        int[] size = GameOptions.renderSize(this, Math.max(metrics.widthPixels, metrics.heightPixels),
                Math.min(metrics.widthPixels, metrics.heightPixels));
        String[] loader = GpuDrivers.loaderArguments(this);
        startActivity(new Intent(this, GameActivity.class)
                .putExtra("language", GameOptions.language(this))
                .putExtra("renderWidth", size[0]).putExtra("renderHeight", size[1])
                .putExtra("frameCap", Integer.parseInt(GameOptions.get(this, GameOptions.FPS)))
                .putExtra("widescreen", GameOptions.get(this, GameOptions.WIDESCREEN))
                .putExtra("skipIntro", GameOptions.get(this, GameOptions.INTRO).equals("skip"))
                .putExtra("mods", GameOptions.get(this, GameOptions.MODS).equals("on"))
                .putExtra("minimapTop", GameOptions.get(this, GameOptions.MINIMAP).equals("top"))
                .putExtra("tachometer", GameOptions.tachometerPosition(this))
                .putExtra("consolePad", GameOptions.get(this, GameOptions.PAD_LAYOUT).equals("console"))
                .putExtra("backBuffers", Integer.parseInt(GameOptions.get(this, GameOptions.LATENCY)))
                .putExtra("cpuTextures", GameOptions.get(this, GameOptions.TEXTURES).equals("cpu"))
                .putExtra("onlineServer", GameOptions.onlineServer(this))
                .putExtra("region", GameOptions.regionCode(this))
                .putExtra("fpsOverlay", GameOptions.get(this, GameOptions.FPS_OVERLAY))
                .putExtra("driverLoader", loader));
    }

    // ---- Storage ---------------------------------------------------------------------------------------

    private static File gameRoot() { return new File(Environment.getExternalStorageDirectory(), "nfsu2"); }

    private boolean allowed() {
        return Build.VERSION.SDK_INT >= 30 ? Environment.isExternalStorageManager()
            : checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestAccess() {
        if (Build.VERSION.SDK_INT >= 30)
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
        else requestPermissions(new String[] {Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        refresh();
    }

    @Override protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    // ---- Widgets ---------------------------------------------------------------------------------------

    private void addCheck(String name, boolean ok, boolean required) {
        TextView row = label((ok ? "✓  " : required ? "✗  " : "!  ") + name + (ok || required ? "" : getString(R.string.launcher_optional_suffix)), 13,
                ok ? 0xFF7CD992 : required ? 0xFFFF6B6B : 0xFFFFC857, false);
        row.setPadding(0, dp(2), 0, dp(2));
        checksList.addView(row);
    }

    private View optionRow(String title, String value, Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x168EE03A);
        bg.setCornerRadius(dp(10));
        row.setBackground(bg);
        row.setClickable(true);
        row.setOnClickListener(v -> onClick.run());
        row.addView(label(title, 14, Color.WHITE, false), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView current = label(value + "  ›", 13, ACCENT, true);
        current.setGravity(Gravity.END);
        row.addView(current, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(5);
        row.setLayoutParams(lp);
        return row;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC0E1A12);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), 0x448EE03A);
        card.setBackground(bg);
        return card;
    }


    private Button actionButton(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(primary ? 0xFF0A1C05 : Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, primary ? 22 : 15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setLetterSpacing(primary ? .12f : 0f);
        GradientDrawable bg = primary
                ? new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {0xFFB8F25A, 0xFF3FB82A})
                : new GradientDrawable();
        if (!primary) { bg.setColor(0x22FFFFFF); bg.setStroke(dp(1), 0x55FFFFFF); }
        bg.setCornerRadius(dp(14));
        b.setBackground(bg);
        b.setStateListAnimator(null);
        return b;
    }

    private TextView label(String text, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) { t.setTypeface(Typeface.DEFAULT_BOLD); t.setLetterSpacing(.06f); }
        return t;
    }

    private void message(String title, String text) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title).setMessage(text).setPositiveButton(R.string.common_ok, null).show();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
