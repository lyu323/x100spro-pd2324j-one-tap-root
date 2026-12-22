package com.x100s.temproot;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/**
 * 单页状态机：Shizuku 授权 → 已安装管理器选择 → permissive → fake → late-load → 验证。
 * UI 只负责展示和触发，所有高权限操作都在 RootUserService（shell）里执行。
 */
public class MainActivity extends Activity {
    private static final int REQ_SHIZUKU = 3001;
    private static final String STATE_TAB = "current_tab";
    private static final String STATE_TERMINAL_DRAFT = "terminal_draft";

    private static final int BG = 0xFF0A0A0B;
    private static final int SURFACE = 0xFF121214;
    private static final int SURFACE2 = 0xFF1A1A1D;
    private static final int LINE = 0xFF2C2C31;
    private static final int TEXT = 0xFFF2F2F5;
    private static final int MUTED = 0xFF8E8E95;
    private static final int SUCCESS = 0xFF9AE6B4;
    private static final int WARN = 0xFFE6C86E;
    private static final int DANGER = 0xFFE69A9A;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService logIo = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean logPolling;
    private String lastFakeLog = "";

    private IRootService service;
    private boolean destroyed;
    private boolean binding;
    private boolean busy;
    private volatile boolean terminalRunning;
    private boolean pendingOneClick;
    private int bindAttempts;

    private static final int[] TAB_LABELS = {
            R.string.tab_home, R.string.tab_terminal, R.string.tab_log, R.string.tab_about
    };
    private static final int LOG_TAB = 2;
    private static final int ABOUT_TAB = 3;
    private final TabLayout.Tab[] tabs = new TabLayout.Tab[TAB_LABELS.length];
    private final View[] pages = new View[TAB_LABELS.length];
    private TabLayout tabLayout;
    private FrameLayout content;
    private int currentTab = -1;

    private final Choreographer frames = Choreographer.getInstance();
    private final Choreographer.FrameCallback logFrame = time -> renderLog();
    private final LogText logText = new LogText(() -> frames.postFrameCallback(logFrame));

    private TextView statusTitle;
    private TextView statusSubtitle;
    private TextView statusBadge;
    private TextView detailModel;
    private TextView detailFirmware;
    private TextView detailKernel;
    private TextView detailSelinux;
    private TextView detailKsu;
    private TextView detailManager;
    private TextView detailShizuku;
    private TextView managerChoiceValue;
    private MaterialButton languageButton;
    private ImageButton githubButton;
    private String selectedManager = "";
    private boolean managerSelecting;
    private String managerCheckingPkg = "";
    private int managerSelectToken;
    private SharedPreferences prefs;
    private TextView[] stepMarks = new TextView[7];
    private TextView[] stepStates = new TextView[7];
    private final int[] stepLevels = new int[7];
    private final int[] stepLabelRes = new int[7];
    private final String[] stepCustomLabels = new String[7];
    private MaterialButton primaryButton;
    private MaterialButton checkButton;
    private MaterialButton shizukuButton;
    private MaterialButton cleanButton;
    private TextView logView;
    private TextView terminalOutput;
    private EditText terminalInput;
    private String restoredTerminal = "";
    private String terminalDraft = "";
    private float renderedFontScale;
    private int renderedDensityDpi;
    private boolean uiRefreshPending;

    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private static final class RetainedState {
        final String log;
        final String terminal;
        final String terminalDraft;
        final int tab;
        final int[] stepLevels;
        final int[] stepLabelRes;
        final String[] stepCustomLabels;

        RetainedState(String log, String terminal, String terminalDraft, int tab, int[] stepLevels,
                      int[] stepLabelRes, String[] stepCustomLabels) {
            this.log = log;
            this.terminal = terminal;
            this.terminalDraft = terminalDraft;
            this.tab = tab;
            this.stepLevels = stepLevels;
            this.stepLabelRes = stepLabelRes;
            this.stepCustomLabels = stepCustomLabels;
        }
    }

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed) {
                try { Shizuku.unbindUserService(serviceArgs(), connection, false); } catch (Throwable ignored) {}
                return;
            }
            service = IRootService.Stub.asInterface(binder);
            binding = false;
            addLog(getString(R.string.log_service_connected));
            final IRootService connected = service;
            String saved = selectedManager == null ? "" : selectedManager.trim();
            if (saved.isEmpty()) {
                ui.post(MainActivity.this::refreshStatus);
            } else {
                io.execute(() -> {
                    syncManagerPointer(connected, saved);
                    ui.post(MainActivity.this::refreshStatus);
                });
            }
            if (pendingOneClick) {
                scheduleOneClick(300L);
            }
            ui.post(MainActivity.this::maybeRecreateForUiRefresh);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            binding = false;
            managerSelectToken++;
            managerSelecting = false;
            managerCheckingPkg = "";
            ui.post(MainActivity.this::updateManagerChoiceLabel);
            addLog(getString(R.string.log_service_disconnected));
            ui.post(MainActivity.this::refreshStatus);
            ui.post(MainActivity.this::maybeRecreateForUiRefresh);
        }
    };

    private final Shizuku.OnRequestPermissionResultListener permissionListener =
            (requestCode, grantResult) -> {
                if (requestCode != REQ_SHIZUKU) return;
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    addLog(getString(R.string.log_permission_granted));
                    ensureBound();
                    if (pendingOneClick) {
                        scheduleOneClick(600L);
                    }
                } else {
                    pendingOneClick = false;
                    addLog(getString(R.string.log_permission_denied));
                    toast(getString(R.string.toast_permission_required));
                    maybeRecreateForUiRefresh();
                }
            };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppLocale.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        prefs = getSharedPreferences("x100sroot", MODE_PRIVATE);
        selectedManager = prefs.getString("manager_pkg", "");
        Configuration config = getResources().getConfiguration();
        renderedFontScale = config.fontScale;
        renderedDensityDpi = config.densityDpi;
        int initialTab = savedInstanceState == null ? 0 : savedInstanceState.getInt(STATE_TAB, 0);
        terminalDraft = savedInstanceState == null
                ? "" : savedInstanceState.getString(STATE_TERMINAL_DRAFT, "");
        Object retained = getLastNonConfigurationInstance();
        if (retained instanceof RetainedState) {
            RetainedState state = (RetainedState) retained;
            logText.append(state.log);
            restoredTerminal = state.terminal == null ? "" : state.terminal;
            terminalDraft = state.terminalDraft == null ? "" : state.terminalDraft;
            System.arraycopy(state.stepLevels, 0, stepLevels, 0, stepLevels.length);
            System.arraycopy(state.stepLabelRes, 0, stepLabelRes, 0, stepLabelRes.length);
            System.arraycopy(state.stepCustomLabels, 0, stepCustomLabels, 0, stepCustomLabels.length);
            initialTab = state.tab;
        }
        buildUi(initialTab);
        updateManagerChoiceLabel();
        try { Shizuku.addRequestPermissionResultListener(permissionListener); }
        catch (Throwable ignored) {}
        ensureBound();
        refreshStatus();
        ui.postDelayed(statusTick, 5000L);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (currentTab >= 0) outState.putInt(STATE_TAB, currentTab);
        outState.putString(STATE_TERMINAL_DRAFT, currentTerminalDraft());
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return new RetainedState(
                logText.snapshot(),
                currentTerminalOutput(),
                currentTerminalDraft(),
                currentTab,
                stepLevels.clone(),
                stepLabelRes.clone(),
                stepCustomLabels.clone());
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (newConfig.fontScale != renderedFontScale || newConfig.densityDpi != renderedDensityDpi) {
            uiRefreshPending = true;
            maybeRecreateForUiRefresh();
        }
    }

    private String currentTerminalOutput() {
        return terminalOutput == null ? restoredTerminal : terminalOutput.getText().toString();
    }

    private String currentTerminalDraft() {
        return terminalInput == null ? terminalDraft : terminalInput.getText().toString();
    }

    private void maybeRecreateForUiRefresh() {
        if (!uiRefreshPending || busy || terminalRunning || binding || managerSelecting
                || pendingOneClick) return;
        Configuration current = getResources().getConfiguration();
        if (current.fontScale == renderedFontScale && current.densityDpi == renderedDensityDpi) {
            uiRefreshPending = false;
            return;
        }
        uiRefreshPending = false;
        recreate();
    }

    @Override
    protected void onStart() {
        super.onStart();
        logText.setVisible(currentTab == LOG_TAB);
    }

    @Override
    protected void onStop() {
        logText.setVisible(false);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ensureBound();
        refreshStatus();
        Configuration current = getResources().getConfiguration();
        if (current.fontScale != renderedFontScale || current.densityDpi != renderedDensityDpi) {
            uiRefreshPending = true;
        }
        maybeRecreateForUiRefresh();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        frames.removeFrameCallback(logFrame);
        ui.removeCallbacks(statusTick);
        managerSelectToken++;
        managerSelecting = false;
        try { Shizuku.removeRequestPermissionResultListener(permissionListener); } catch (Throwable ignored) {}
        try {
            if (service != null || binding) Shizuku.unbindUserService(serviceArgs(), connection, false);
        } catch (Throwable ignored) {}
        service = null;
        binding = false;
        logPolling = false;
        io.shutdownNow();
        logIo.shutdownNow();
        super.onDestroy();
    }

    private final Runnable statusTick = new Runnable() {
        @Override public void run() {
            refreshStatus();
            ui.postDelayed(this, 5000L);
        }
    };

    // ------------------------------------------------------------------ UI

    private void buildUi(int initialTab) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        column.addView(buildHeader(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        content = new FrameLayout(this);
        column.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        column.addView(buildTabs(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (android.os.Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(0, bars.top, 0, bars.bottom);
                return insets;
            });
        }
        setContentView(root);
        if (initialTab < 0 || initialTab >= TAB_LABELS.length) initialTab = 0;
        showTab(initialTab);
    }

    private View buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(20), dp(10), dp(20), dp(12));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView kicker = text(getString(R.string.header_kicker), 10, MUTED, true);
        kicker.setLetterSpacing(0.14f);
        topRow.addView(kicker, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        githubButton = new ImageButton(this);
        githubButton.setImageResource(R.drawable.ic_github);
        githubButton.setColorFilter(TEXT);
        githubButton.setPadding(dp(12), dp(12), dp(12), dp(12));
        githubButton.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x33FFFFFF), roundRect(SURFACE2, LINE, 12, 1), null));
        githubButton.setContentDescription(getString(R.string.github_button_description));
        githubButton.setVisibility(View.GONE);
        githubButton.setOnClickListener(v -> openGithubRepo());
        LinearLayout.LayoutParams githubParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        githubParams.setMarginEnd(dp(8));
        topRow.addView(githubButton, githubParams);

        languageButton = new MaterialButton(this);
        languageButton.setText(getString(R.string.language_switch_label));
        languageButton.setTextSize(11);
        languageButton.setAllCaps(false);
        languageButton.setMinWidth(dp(56));
        languageButton.setMinHeight(dp(48));
        languageButton.setCornerRadius(dp(12));
        languageButton.setBackgroundTintList(ColorStateList.valueOf(SURFACE2));
        languageButton.setTextColor(TEXT);
        languageButton.setStrokeColor(ColorStateList.valueOf(LINE));
        languageButton.setStrokeWidth(dp(1));
        languageButton.setContentDescription(getString(R.string.language_switch_description));
        languageButton.setOnClickListener(v -> toggleLanguage());
        topRow.addView(languageButton,
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = text(getString(R.string.header_title), 28, TEXT, true);
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView version = text("v" + BuildConfig.VERSION_NAME, 11, MUTED, false);
        titleRow.addView(version);

        TextView subtitle = text(getString(R.string.header_subtitle), 12, MUTED, false);
        subtitle.setPadding(0, dp(3), 0, 0);
        header.addView(subtitle);
        return header;
    }

    private void openGithubRepo() {
        String url = getString(R.string.github_repo_url);
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            try {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("GitHub", url));
            } catch (Throwable ignored) {}
            toast(getString(R.string.toast_github_unavailable));
        }
    }

    private void toggleLanguage() {
        if (busy || terminalRunning || managerSelecting || pendingOneClick) {
            toast(getString(R.string.toast_language_busy));
            return;
        }
        AppLocale.toggle(this);
        recreate();
    }

    private void scheduleOneClick(long delayMs) {
        pendingOneClick = true;
        ui.postDelayed(() -> {
            pendingOneClick = false;
            runOneClick();
            maybeRecreateForUiRefresh();
        }, delayMs);
    }

    private ScrollView buildHomePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), 0, dp(16), 0);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(page, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 状态卡
        LinearLayout status = card();
        TextView statusKicker = text("DEVICE STATUS", 10, MUTED, true);
        statusKicker.setLetterSpacing(0.14f);
        status.addView(statusKicker);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(0, dp(8), 0, 0);
        statusTitle = text(getString(R.string.status_waiting_shizuku), 24, TEXT, true);
        statusRow.addView(statusTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusBadge = text("OFFLINE", 10, MUTED, true);
        statusBadge.setPadding(dp(10), dp(5), dp(10), dp(5));
        statusBadge.setBackground(roundRect(SURFACE2, LINE, 20, 1));
        statusRow.addView(statusBadge);
        status.addView(statusRow);

        statusSubtitle = text(getString(R.string.status_initial_subtitle), 12, MUTED, false);
        statusSubtitle.setPadding(0, dp(4), 0, dp(14));
        status.addView(statusSubtitle);
        status.addView(divider());

        detailModel = detailRow(status, getString(R.string.detail_device), "—");
        detailFirmware = detailRow(status, getString(R.string.detail_firmware), "—");
        detailKernel = detailRow(status, getString(R.string.detail_kernel), "—");
        detailSelinux = detailRow(status, "SELinux", "—");
        detailKsu = detailRow(status, "KernelSU", "—");
        detailManager = detailRow(status, getString(R.string.detail_manager), "—");
        detailShizuku = detailRow(status, "Shizuku", "—");
        page.addView(status, cardParams());

        // Root 管理器选择：预选管理器 / 自定义包名
        LinearLayout managerCard = card();
        TextView managerKicker = text(getString(R.string.manager_kicker), 10, MUTED, true);
        managerKicker.setLetterSpacing(0.14f);
        managerCard.addView(managerKicker);

        LinearLayout managerRow = new LinearLayout(this);
        managerRow.setOrientation(LinearLayout.HORIZONTAL);
        managerRow.setGravity(Gravity.CENTER_VERTICAL);
        managerRow.setPadding(0, dp(8), 0, 0);
        managerChoiceValue = text("", 14, TEXT, true);
        managerRow.addView(managerChoiceValue, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        MaterialButton switchManager = ghostButton(getString(R.string.manager_switch));
        switchManager.setTextSize(11);
        switchManager.setMinWidth(dp(72));
        switchManager.setOnClickListener(v -> showManagerDialog());
        LinearLayout.LayoutParams switchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        managerRow.addView(switchManager, switchLp);
        managerCard.addView(managerRow);
        TextView managerHint = text(getString(R.string.manager_hint),
                11, MUTED, false);
        managerHint.setPadding(0, dp(5), 0, 0);
        managerCard.addView(managerHint);
        page.addView(managerCard, cardParams());

        // 步骤
        LinearLayout steps = card();
        steps.addView(text(getString(R.string.steps_title), 13, TEXT, true));
        int[] titles = {R.string.step_check_title, R.string.step_assets_title,
                R.string.step_manager_title, R.string.step_selinux_title,
                R.string.step_fake_title, R.string.step_verify_title, R.string.step_clean_title};
        for (int i = 0; i < titles.length; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(9), 0, 0);
            stepMarks[i] = text("○", 13, MUTED, true);
            stepMarks[i].setWidth(dp(26));
            row.addView(stepMarks[i]);
            row.addView(text((i + 1) + ". " + getString(titles[i]), 13, TEXT, false),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            stepStates[i] = text("", 11, MUTED, false);
            row.addView(stepStates[i]);
            steps.addView(row);
        }
        for (int i = 0; i < titles.length; i++) renderStepState(i);
        page.addView(steps, cardParams());

        // 按钮
        primaryButton = new MaterialButton(this);
        primaryButton.setText(getString(R.string.action_one_click));
        primaryButton.setTextSize(15);
        primaryButton.setAllCaps(false);
        primaryButton.setCornerRadius(dp(14));
        primaryButton.setMinHeight(dp(52));
        primaryButton.setBackgroundTintList(ColorStateList.valueOf(TEXT));
        primaryButton.setTextColor(BG);
        primaryButton.setOnClickListener(v -> runOneClick());
        page.addView(primaryButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout secondary = new LinearLayout(this);
        secondary.setOrientation(LinearLayout.HORIZONTAL);
        secondary.setPadding(0, dp(10), 0, dp(4));
        checkButton = ghostButton(getString(R.string.action_check_only));
        shizukuButton = ghostButton(getString(R.string.action_open_shizuku));
        checkButton.setOnClickListener(v -> runCheckOnly());
        shizukuButton.setOnClickListener(v -> openShizuku());
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = dp(5);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = dp(5);
        secondary.addView(checkButton, lp1);
        secondary.addView(shizukuButton, lp2);
        page.addView(secondary);

        cleanButton = ghostButton(getString(R.string.action_clean_traces));
        cleanButton.setOnClickListener(v -> confirmCleanTraces());
        LinearLayout.LayoutParams cleanParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cleanParams.topMargin = dp(2);
        page.addView(cleanButton, cleanParams);

        TextView warning = text(getString(R.string.home_warning), 11, MUTED, false);
        warning.setPadding(0, dp(12), 0, dp(24));
        warning.setLineSpacing(dp(3), 1f);
        page.addView(warning);

        updateManagerChoiceLabel();
        refreshStatus();
        return scroll;
    }

    private LinearLayout buildTerminalPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(8), dp(16), dp(12));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(text(getString(R.string.terminal_title), 15, TEXT, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView hint = text(getString(R.string.terminal_hint), 10, MUTED, false);
        bar.addView(hint);
        page.addView(bar);

        terminalOutput = addOutputView(page, 12, TEXT);
        if (!restoredTerminal.isEmpty()) {
            terminalOutput.setText(restoredTerminal);
            restoredTerminal = "";
        }

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(0, dp(10), 0, 0);
        terminalInput = new EditText(this);
        terminalInput.setHint(getString(R.string.terminal_input_hint));
        terminalInput.setTextSize(13);
        terminalInput.setTypeface(Typeface.MONOSPACE);
        terminalInput.setSingleLine(true);
        terminalInput.setInputType(InputType.TYPE_CLASS_TEXT);
        terminalInput.setTextColor(TEXT);
        terminalInput.setHintTextColor(MUTED);
        terminalInput.setBackground(roundRect(SURFACE2, LINE, 10, 1));
        terminalInput.setPadding(dp(12), dp(8), dp(12), dp(8));
        terminalInput.setMinHeight(dp(48));
        if (!terminalDraft.isEmpty()) {
            terminalInput.setText(terminalDraft);
            terminalInput.setSelection(terminalInput.length());
            terminalDraft = "";
        }
        inputRow.addView(terminalInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        MaterialButton run = new MaterialButton(this);
        run.setText(getString(R.string.action_run));
        run.setAllCaps(false);
        run.setTextSize(13);
        run.setCornerRadius(dp(10));
        run.setMinWidth(dp(72));
        run.setMinHeight(dp(48));
        run.setBackgroundTintList(ColorStateList.valueOf(TEXT));
        run.setTextColor(BG);
        run.setOnClickListener(v -> runTerminal());
        LinearLayout.LayoutParams runLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        runLp.leftMargin = dp(8);
        inputRow.addView(run, runLp);
        page.addView(inputRow);
        return page;
    }

    private LinearLayout buildLogPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(8), dp(16), dp(12));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(text(getString(R.string.log_title), 15, TEXT, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(logAction(getString(R.string.action_copy), TEXT, v -> copyLog()));
        bar.addView(logAction(getString(R.string.action_clear), MUTED, v -> {
            logText.clear();
            logView.setText("");
        }));
        page.addView(bar);

        logView = addOutputView(page, 11, MUTED);
        return page;
    }

    private MaterialButton logAction(String label, int color, View.OnClickListener listener) {
        MaterialButton action = ghostButton(label);
        action.setTextColor(color);
        action.setOnClickListener(listener);
        return action;
    }

    private TextView addOutputView(LinearLayout page, float sp, int color) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(roundRect(SURFACE, LINE, 12, 1));
        scroll.setPadding(dp(12), dp(10), dp(12), dp(10));
        TextView output = text("", sp, color, false);
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        output.setLineSpacing(dp(2), 1f);
        scroll.addView(output);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return output;
    }

    private ScrollView buildAboutPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setPadding(dp(16), dp(8), dp(16), dp(20));
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(inner);

        LinearLayout card = card();
        card.addView(text(getString(R.string.app_name), 18, TEXT, true));
        card.addView(text("v" + BuildConfig.VERSION_NAME + "  ·  " + BuildConfig.APPLICATION_ID, 11, MUTED, false));
        card.addView(divider());
        infoLine(card, getString(R.string.about_device), "vivo X100S Pro / PD2324J");
        infoLine(card, getString(R.string.about_firmware), "PD2324J_A_17.3.6.11.W10.V000L1 / 6.1.172");
        infoLine(card, getString(R.string.about_method), "CVE-2026-99491 + tracefs  ·  KernelSU 3.3.2");
        infoLine(card, getString(R.string.about_manager), getString(R.string.about_manager_value));
        infoLine(card, getString(R.string.about_bridge), getString(R.string.about_bridge_value));
        infoLine(card, getString(R.string.about_partitions), getString(R.string.about_partitions_value));
        inner.addView(card, cardParams());

        LinearLayout notes = card();
        notes.addView(text(getString(R.string.about_notes_title), 13, TEXT, true));
        notes.addView(text(getString(R.string.about_notes_text), 12, MUTED, false));
        inner.addView(notes, cardParams());

        LinearLayout credits = card();
        credits.addView(text(getString(R.string.about_credits_title), 13, TEXT, true));
        credits.addView(text(getString(R.string.about_credits_text), 11, MUTED, false));
        inner.addView(credits, cardParams());
        return scroll;
    }

    private View buildTabs() {
        tabLayout = new TabLayout(this);
        tabLayout.setBackgroundColor(BG);
        tabLayout.setTabMode(TabLayout.MODE_FIXED);
        tabLayout.setTabGravity(TabLayout.GRAVITY_FILL);
        tabLayout.setTabTextColors(MUTED, TEXT);
        tabLayout.setSelectedTabIndicatorColor(TEXT);
        tabLayout.setTabIndicatorFullWidth(false);
        tabLayout.setMinimumHeight(dp(48));
        tabLayout.setPadding(0, dp(2), 0, dp(2));
        for (int i = 0; i < TAB_LABELS.length; i++) {
            String label = getString(TAB_LABELS[i]);
            TabLayout.Tab tab = tabLayout.newTab();
            tab.setText(label);
            tab.setContentDescription(label);
            tabs[i] = tab;
            tabLayout.addTab(tab);
        }
        tabLayout.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab tab) {
                showTab(tab.getPosition());
            }
            @Override public void onTabUnselected(TabLayout.Tab tab) {}
            @Override public void onTabReselected(TabLayout.Tab tab) {}
        });
        return tabLayout;
    }

    private void showTab(int index) {
        if (index == currentTab) return;
        if (pages[index] == null) {
            switch (index) {
                case 0: pages[index] = buildHomePage(); break;
                case 1: pages[index] = buildTerminalPage(); break;
                case LOG_TAB: pages[index] = buildLogPage(); break;
                case ABOUT_TAB: pages[index] = buildAboutPage(); break;
                default: throw new IllegalArgumentException("Unknown tab " + index);
            }
            content.addView(pages[index]);
        }
        if (currentTab >= 0) pages[currentTab].setVisibility(View.GONE);
        pages[index].setVisibility(View.VISIBLE);
        currentTab = index;
        if (githubButton != null) {
            githubButton.setVisibility(index == ABOUT_TAB ? View.VISIBLE : View.GONE);
        }
        if (tabLayout != null && tabLayout.getSelectedTabPosition() != index) {
            tabLayout.selectTab(tabs[index]);
        }
        logText.setVisible(index == LOG_TAB);
    }

    private TextView detailRow(LinearLayout parent, String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(5), 0, dp(5));
        TextView key = text(label, 11, MUTED, false);
        key.setWidth(dp(AppLocale.isEnglish(this) ? 86 : 74));
        row.addView(key);
        TextView val = text(value, 12, TEXT, false);
        val.setSingleLine(false);
        row.addView(val, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
        return val;
    }

    private void infoLine(LinearLayout parent, String key, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, 0);
        TextView k = text(key, 11, MUTED, false);
        k.setWidth(dp(AppLocale.isEnglish(this) ? 116 : 82));
        row.addView(k);
        TextView v = text(value, 11, TEXT, false);
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackground(roundRect(SURFACE, LINE, 16, 1));
        return card;
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        return lp;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(6);
        v.setLayoutParams(lp);
        return v;
    }

    private MaterialButton ghostButton(String label) {
        MaterialButton b = new MaterialButton(this);
        b.setText(label);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setCornerRadius(dp(12));
        b.setMinWidth(dp(48));
        b.setMinHeight(dp(48));
        b.setBackgroundTintList(ColorStateList.valueOf(SURFACE2));
        b.setTextColor(TEXT);
        b.setStrokeColor(ColorStateList.valueOf(LINE));
        b.setStrokeWidth(dp(1));
        return b;
    }

    private TextView text(String value, float sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(sp);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.create("sans", Typeface.BOLD));
        return v;
    }

    private GradientDrawable roundRect(int fill, int stroke, int radiusDp, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(strokeDp), stroke);
        return d;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------ status

    private static void setTextIfChanged(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private void showStatus(String title, String subtitle, String badge, int color) {
        setTextIfChanged(statusTitle, title);
        setTextIfChanged(statusSubtitle, subtitle);
        setTextIfChanged(statusBadge, badge);
        if (statusBadge.getCurrentTextColor() != color) statusBadge.setTextColor(color);
    }

    private void refreshStatus() {
        boolean ping = safePing();
        boolean granted = safePermission();
        String shizuku = ping
                ? getString(granted ? R.string.status_shizuku_granted : R.string.status_shizuku_denied)
                : getString(R.string.status_shizuku_not_running);
        if (ping) {
            try { shizuku += " · uid=" + Shizuku.getUid(); } catch (Throwable ignored) {}
        }
        if (detailShizuku != null) setTextIfChanged(detailShizuku, shizuku);
        if (statusTitle == null) return;
        if (busy) {
            showStatus(getString(R.string.status_running_title),
                    getString(R.string.status_running_subtitle), "RUNNING", WARN);
            return;
        }
        if (!ping) {
            showStatus(getString(R.string.status_waiting_shizuku),
                    getString(R.string.status_offline_subtitle), "OFFLINE", MUTED);
            return;
        }
        if (!granted) {
            showStatus(getString(R.string.status_auth_title),
                    getString(R.string.status_auth_subtitle), "AUTH", WARN);
            return;
        }
        IRootService s = service;
        if (s == null) {
            showStatus(getString(R.string.status_binding_title),
                    getString(R.string.status_binding_subtitle), "BINDING", MUTED);
            return;
        }
        io.execute(() -> {
            try {
                String info = s.deviceInfo();
                ui.post(() -> applyInfo(info));
            } catch (Throwable ignored) {}
        });
    }

    private void applyInfo(String info) {
        if (detailModel == null) return;
        setTextIfChanged(detailModel, Toolkit.field(info, "model"));
        setTextIfChanged(detailFirmware, Toolkit.field(info, "firmware"));
        setTextIfChanged(detailKernel, Toolkit.field(info, "kernel"));
        setTextIfChanged(detailSelinux, Toolkit.field(info, "selinux"));
        setTextIfChanged(detailKsu, Toolkit.field(info, "ksu"));
        String manager = Toolkit.field(info, "manager");
        String saved = selectedManager == null ? "" : selectedManager.trim();
        if (!saved.isEmpty() && (manager.isEmpty() || "not selected".equals(manager))) {
            manager = saved;
        }
        setTextIfChanged(detailManager, manager.isEmpty() || "not selected".equals(manager)
                ? getString(R.string.state_not_selected)
                : managerDisplayName(manager));
        boolean active = "active".equals(Toolkit.field(info, "ksu"));
        if (active) {
            showStatus(getString(R.string.status_rooted_title),
                    getString(R.string.status_rooted_subtitle), "ROOTED", SUCCESS);
        } else {
            showStatus(getString(R.string.status_ready_title),
                    getString(R.string.status_ready_subtitle), "READY", TEXT);
        }
    }

    private boolean safePing() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    private boolean safePermission() {
        try { return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; }
        catch (Throwable t) { return false; }
    }

    private void ensureBound() {
        if (service != null || binding || !safePing() || !safePermission()) return;
        binding = true;
        bindAttempts++;
        try {
            // 先清掉服务端旧记录，否则 bindUserService 可能只捡到上一代的实例。
            try { Shizuku.unbindUserService(serviceArgs(), connection, false); } catch (Throwable ignored) {}
            Shizuku.bindUserService(serviceArgs(), connection);
            addLog("bindUserService #" + bindAttempts);
        } catch (Throwable t) {
            binding = false;
            pendingOneClick = false;
            addLog(getString(R.string.log_bind_failed, t));
            maybeRecreateForUiRefresh();
        }
        ui.postDelayed(() -> {
            if (binding) {
                binding = false;
                if (service == null) {
                    pendingOneClick = false;
                    addLog(getString(R.string.log_bind_timeout));
                }
                maybeRecreateForUiRefresh();
            }
        }, 15_000L);
    }

    private Shizuku.UserServiceArgs serviceArgs() {
        return new Shizuku.UserServiceArgs(
                new ComponentName(getPackageName(), RootUserService.class.getName()))
                // fake 成功后 timer 父进程会永久 park，用户服务必须常驻；
                // 否则服务被回收时可能释放 fake cred 页。重启手机才是清理路径。
                .daemon(true)
                .processNameSuffix("x100s")
                .debuggable(false)
                // 用户服务代码有变更时必须递增；值不变 Shizuku 会复用旧 daemon。
                .version(10);
    }

    // ------------------------------------------------------------------ flow

    private void runCheckOnly() {
        if (busy) return;
        if (!checkShizuku(false)) return;
        if (service == null) {
            ensureBound();
            toast(getString(R.string.toast_connecting_retry));
            return;
        }
        busy = true;
        setBusy(true);
        io.execute(() -> {
            try {
                String info = service.deviceInfo();
                String pre = service.preflight();
                appendLog(getString(R.string.log_check_header, pre));
                ui.post(() -> applyInfo(info));
                toast(getString(pre.contains("verdict=ready")
                        ? R.string.toast_check_passed : R.string.toast_check_failed));
            } catch (Throwable t) {
                appendLog(getString(R.string.log_check_failed, t));
            } finally {
                setBusy(false);
            }
        });
    }

    private void confirmCleanTraces() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_clean_title)
                .setMessage(R.string.dialog_clean_message)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_confirm_delete, (d, w) -> runCleanTraces())
                .show();
    }

    private void runCleanTraces() {
        if (busy) return;
        if (!checkShizuku(false)) return;
        if (service == null) {
            ensureBound();
            toast(getString(R.string.toast_connecting_retry));
            return;
        }
        busy = true;
        setBusy(true);
        io.execute(() -> {
            try {
                String out = service.cleanRootTraces();
                String log = out == null ? "" : out;
                appendLog(getString(R.string.log_clean_header, log));
                boolean ok = cleanOk(log);
                markStep(6, ok ? 2 : 3,
                        ok ? R.string.state_cleaned : R.string.state_incomplete);
                toast(getString(ok
                        ? R.string.toast_traces_cleaned : R.string.toast_traces_incomplete));
            } catch (Throwable t) {
                appendLog(getString(R.string.log_clean_failed, t));
                markStep(6, 3, R.string.state_incomplete);
                toast(getString(R.string.toast_clean_failed));
            } finally {
                setBusy(false);
            }
        });
    }

    private static boolean cleanOk(String out) {
        return out != null && out.contains("result=ok");
    }

    private static String extractSlide(String text) {
        if (text == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("slide=0x([0-9a-fA-F]+)").matcher(text);
        if (!m.find()) return null;
        return "0x" + m.group(1).toLowerCase(java.util.Locale.US);
    }

    private void runOneClick() {
        if (managerSelecting) {
            toast(getString(R.string.toast_checking_manager));
            return;
        }
        if (busy) return;
        if (!checkShizuku(true)) return;
        if (service == null) {
            pendingOneClick = true;
            ensureBound();
            toast(getString(R.string.toast_connecting_ellipsis));
            return;
        }
        busy = true;
        setBusy(true);
        pendingOneClick = false;
        resetSteps();
        io.execute(() -> {
            try {
                markStep(0, 1, R.string.state_checking);
                String pre = service.preflight();
                appendLog(getString(R.string.log_check_header, pre));
                if (!pre.contains("verdict=ready")) {
                    markStep(0, 3, R.string.state_failed);
                    fail(getString(R.string.fail_preflight, Toolkit.field(pre, "reason")));
                    return;
                }
                markStep(0, 2, R.string.state_passed);

                markStep(1, 1, R.string.state_running);
                String install = service.install();
                appendLog("install: " + install);
                if (install == null || !install.startsWith("ok")) {
                    markStep(1, 3, R.string.state_failed);
                    fail(getString(R.string.fail_assets));
                    return;
                }
                markStep(1, 2, R.string.state_done);

                String pkg = selectedManager == null ? "" : selectedManager.trim();
                markStep(2, 1, R.string.state_running);
                if (pkg.isEmpty()) {
                    markStep(2, 3, R.string.state_failed);
                    fail(getString(R.string.fail_select_manager));
                    return;
                }
                String inspected = service.inspectManager(pkg);
                appendLog("inspect manager: " + inspected);
                if (inspected == null || !inspected.startsWith("ok")) {
                    markStep(2, 3, R.string.state_failed);
                    fail(getString(R.string.fail_manager_prepare, resultMessage(inspected, "")));
                    return;
                }
                String staged = service.stageManager(pkg);
                appendLog("stage manager: " + staged);
                if (staged == null || !staged.startsWith("ok")) {
                    markStep(2, 3, R.string.state_failed);
                    fail(getString(R.string.fail_manager_prepare, resultMessage(staged, "")));
                    return;
                }
                markStepText(2, 2, shortName(pkg));

                markStep(3, 1, R.string.state_running);
                String probe = service.probe();
                appendLog(probe);
                if (probe == null || !probe.contains("READY")) {
                    markStep(3, 3, R.string.state_failed);
                    fail(getString(R.string.fail_probe));
                    return;
                }
                String leak = service.leak();
                appendLog(leak);
                String slideHex = extractSlide(leak);
                if (slideHex == null) {
                    markStep(3, 3, R.string.state_failed);
                    fail(getString(R.string.fail_leak));
                    return;
                }
                markStepText(3, 2, slideHex);

                markStep(4, 1, R.string.state_running);
                String ko = service.makeKo(slideHex);
                appendLog("makeKo: " + ko);
                if (ko == null || !ko.startsWith("ok")) {
                    markStep(4, 3, R.string.state_failed);
                    fail(getString(R.string.fail_makeko));
                    return;
                }
                appendLog(getString(R.string.log_fake_start));
                startLogPolling();
                String run;
                try {
                    run = service.runChain();
                } finally {
                    stopLogPolling();
                }
                appendLog(run);
                boolean chainLoaded = run != null
                        && (run.contains("su check ok") || run.contains("[ksu] modules_final=1"));
                if (!chainLoaded) {
                    markStep(4, 3, R.string.state_not_loaded);
                    fail(getString(R.string.fail_chain));
                    return;
                }
                String handoff = service.lateLoad();
                boolean handoffOk = handoff != null && handoff.contains("handoff_result=ok");
                appendLog("late-load: " + (handoff == null || handoff.trim().isEmpty()
                        ? "(empty)" : handoff));
                if (!handoffOk) {
                    appendLog("[WARN] late-load 握手未确认，将继续以 Root 验证结果判定");
                }
                markStep(4, 2, R.string.state_loaded);

                markStep(5, 1, R.string.state_verifying);
                String verify = service.verifyRoot();
                appendLog("=== verify ===\n" + verify);
                boolean verified = Toolkit.verifyPassed(verify);
                markStep(5, verified ? 2 : 3,
                        verified ? R.string.state_succeeded : R.string.state_not_passed);

                if (verified) {
                    String susfs;
                    try {
                        susfs = service.loadSusfs();
                    } catch (Throwable t) {
                        susfs = "error " + t;
                    }
                    appendLog("susfs: " + (susfs == null || susfs.trim().isEmpty()
                            ? "(empty)" : susfs));
                } else {
                    appendLog("susfs: skipped (Root 验证未通过)");
                }

                markStep(6, 1, R.string.state_cleaning);
                String traces;
                try {
                    traces = service.cleanRootTraces();
                } catch (Throwable t) {
                    traces = "error " + t + "\nresult=error";
                }
                appendLog(getString(R.string.log_clean_header, traces));
                boolean tracesOk = cleanOk(traces);
                markStep(6, tracesOk ? 2 : 3,
                        tracesOk ? R.string.state_cleaned : R.string.state_incomplete);

                if (verified) appendLog(getString(R.string.log_root_ready));
                String launch;
                try {
                    launch = service.launchManager(pkg);
                } catch (Throwable t) {
                    launch = "error " + t;
                }
                appendLog("launch manager: " + launch);
                boolean launchOk = launch != null && !launch.trim().startsWith("error");

                if (verified) {
                    int doneMessage;
                    if (tracesOk && launchOk) {
                        doneMessage = R.string.toast_root_ready_all;
                    } else if (!tracesOk && launchOk) {
                        doneMessage = R.string.toast_root_ready_clean_failed;
                    } else if (tracesOk) {
                        doneMessage = R.string.toast_root_ready_launch_failed;
                    } else {
                        doneMessage = R.string.toast_root_ready_both_failed;
                    }
                    toast(getString(doneMessage));
                } else {
                    fail(getString(handoffOk
                            ? R.string.fail_root_verify
                            : R.string.fail_late_load));
                }
                ui.post(MainActivity.this::refreshStatus);
            } catch (Throwable t) {
                appendLog(getString(R.string.log_exception, t));
                fail(getString(R.string.fail_exception));
            } finally {
                busy = false;
                setBusy(false);
            }
        });
    }

    private void updateManagerChoiceLabel() {
        if (managerChoiceValue == null) return;
        if (managerSelecting) {
            managerChoiceValue.setText(getString(R.string.checking_manager_label, managerCheckingPkg));
        } else if (selectedManager == null || selectedManager.trim().isEmpty()) {
            managerChoiceValue.setText(getString(R.string.state_not_selected));
        } else {
            managerChoiceValue.setText(managerDisplayName(selectedManager));
        }
    }

    private String managerDisplayName(String pkg) {
        if ("me.weishu.kernelsu".equals(pkg)) return "KernelSU · " + pkg;
        if ("com.rifsxd.ksunext".equals(pkg)) return "KernelSU-Next · " + pkg;
        if ("com.sukisu.nova".equals(pkg)) return "SukiSU-Nova · " + pkg;
        if ("com.sukisu.ultra".equals(pkg)) return "SukiSU Ultra · " + pkg;
        if ("me.yuki.fina".equals(pkg)) return "FinaSU · " + pkg;
        if ("com.resukisu.resukisu".equals(pkg)) return "BakaSU · " + pkg;
        return getString(R.string.manager_custom_label, pkg);
    }

    private static void syncManagerPointer(IRootService svc, String pkg) {
        if (svc == null) return;
        String clean = pkg == null ? "" : pkg.trim();
        if (clean.isEmpty() || !clean.matches("[A-Za-z0-9._]+")) return;
        try {
            svc.runShell("printf '%s\\n' " + Shell.quote(clean) + " > " + Paths.PKG_PTR
                    + " && chmod 644 " + Paths.PKG_PTR, 5);
        } catch (Throwable ignored) {}
    }

    private void setSelectedManager(String pkg) {
        String next = pkg == null ? "" : pkg.trim();
        if (!next.isEmpty() && !next.matches("[A-Za-z0-9._]+")) {
            toast(getString(R.string.toast_bad_package));
            return;
        }
        if (busy) {
            toast(getString(R.string.toast_switch_while_busy));
            return;
        }
        final IRootService svc = service;
        if (svc == null) {
            ensureBound();
            toast(getString(R.string.toast_authorize_first));
            return;
        }
        final int token = ++managerSelectToken;
        managerSelecting = true;
        managerCheckingPkg = next;
        updateManagerChoiceLabel();
        ui.postDelayed(() -> {
            if (token != managerSelectToken) return;
            io.execute(() -> {
                String checked;
                try {
                    checked = svc.inspectManager(next);
                } catch (Throwable t) {
                    checked = "error " + getString(R.string.error_validation_exception, t);
                }
                final String result = checked == null
                        ? "error " + getString(R.string.error_no_validation_result) : checked.trim();
                if (result.startsWith("ok")) syncManagerPointer(svc, next);
                ui.post(() -> {
                    if (token != managerSelectToken) return;
                    managerSelecting = false;
                    managerCheckingPkg = "";
                    if (result.startsWith("ok")) {
                        selectedManager = next;
                        if (prefs != null) prefs.edit().putString("manager_pkg", next).apply();
                        addLog(getString(R.string.log_manager_valid, next));
                        toast(getString(R.string.toast_manager_selected, shortName(next)));
                        refreshStatus();
                    } else {
                        String message = resultMessage(result, getString(R.string.fallback_see_log));
                        String text = getString(R.string.manager_validation_failed, message);
                        addLog(text);
                        toast(text);
                    }
                    updateManagerChoiceLabel();
                    maybeRecreateForUiRefresh();
                });
            });
        }, 120L);
    }

    private void showManagerDialog() {
        final String[] packages = {
                "me.weishu.kernelsu",
                "com.rifsxd.ksunext",
                "com.sukisu.nova",
                "me.yuki.fina",
                "com.resukisu.resukisu",
                ""
        };
        final String[] labels = {
                shortName(packages[0]) + " (" + packages[0] + ")",
                shortName(packages[1]) + " (" + packages[1] + ")",
                shortName(packages[2]) + " (" + packages[2] + ")",
                shortName(packages[3]) + " (" + packages[3] + ")",
                shortName(packages[4]) + " (" + packages[4] + ")",
                getString(R.string.manager_dialog_custom)
        };
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.manager_dialog_title)
                .setItems(labels, (d, which) -> {
                    if (which == packages.length - 1) {
                        showCustomManagerDialog();
                    } else {
                        setSelectedManager(packages[which]);
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showCustomManagerDialog() {
        EditText input = new EditText(this);
        input.setHint(R.string.custom_manager_dialog_hint);
        input.setText(selectedManager == null ? "" : selectedManager);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setPadding(dp(16), dp(10), dp(16), dp(10));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.custom_manager_dialog_title)
                .setView(input)
                .setPositiveButton(R.string.action_save, (d, which) -> {
                    String pkg = input.getText().toString().trim();
                    if (pkg.isEmpty()) {
                        toast(getString(R.string.toast_empty_package));
                        return;
                    }
                    setSelectedManager(pkg);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private String resultMessage(String raw, String fallback) {
        String text = raw == null ? "" : raw.trim();
        if (text.startsWith("error")) text = text.substring(5).trim();
        return text.isEmpty() ? fallback : text;
    }

    private String shortName(String pkg) {
        switch (pkg) {
            case "me.weishu.kernelsu": return "KernelSU";
            case "com.rifsxd.ksunext": return "KernelSU-Next";
            case "com.sukisu.nova": return "SukiSU-Nova";
            case "com.sukisu.ultra": return "SukiSU Ultra";
            case "me.yuki.fina": return "FinaSU";
            case "com.resukisu.resukisu": return "BakaSU";
            default: return pkg;
        }
    }

    private void fail(String message) {
        appendLog("[FAIL] " + message);
        ui.post(() -> {
            showStatus(getString(R.string.status_failed_title), message, "FAILED", DANGER);
        });
        toast(message);
    }

    private void resetSteps() {
        for (int i = 0; i < stepMarks.length; i++) markStep(i, 0, R.string.step_pending);
    }

    private void markStep(int index, int state, int labelRes) {
        ui.post(() -> applyStepState(index, state, labelRes, null));
    }

    private void markStepText(int index, int state, String stateText) {
        ui.post(() -> applyStepState(index, state, 0, stateText));
    }

    private void applyStepState(int index, int state, int labelRes, String customLabel) {
        if (index < 0 || index >= stepMarks.length) return;
        stepLevels[index] = state;
        stepLabelRes[index] = labelRes;
        stepCustomLabels[index] = customLabel;
        renderStepState(index);
    }

    private void renderStepState(int index) {
        if (stepMarks[index] == null || stepStates[index] == null) return;
        int state = stepLevels[index];
        switch (state) {
            case 1:
                stepMarks[index].setText("●");
                stepMarks[index].setTextColor(WARN);
                break;
            case 2:
                stepMarks[index].setText("✓");
                stepMarks[index].setTextColor(SUCCESS);
                break;
            case 3:
                stepMarks[index].setText("!");
                stepMarks[index].setTextColor(DANGER);
                break;
            default:
                stepMarks[index].setText("○");
                stepMarks[index].setTextColor(MUTED);
        }
        String stateText;
        if (stepLabelRes[index] != 0) {
            stateText = getString(stepLabelRes[index]);
        } else if (stepCustomLabels[index] != null) {
            stateText = stepCustomLabels[index];
        } else {
            stateText = getString(R.string.step_pending);
        }
        stepStates[index].setText(stateText);
        stepStates[index].setTextColor(state == 2 ? SUCCESS : state == 3 ? DANGER : MUTED);
    }

    private void setBusy(boolean value) {
        ui.post(() -> {
            busy = value;
            if (primaryButton != null) {
                primaryButton.setEnabled(!value);
                primaryButton.setText(getString(value ? R.string.button_running : R.string.action_one_click));
            }
            if (checkButton != null) checkButton.setEnabled(!value);
            if (cleanButton != null) cleanButton.setEnabled(!value);
            maybeRecreateForUiRefresh();
        });
    }

    private void runTerminal() {
        String cmd = terminalInput.getText().toString().trim();
        if (cmd.isEmpty()) return;
        terminalInput.setText("");
        hideKeyboard();
        appendTerminal("$ " + cmd);
        if (service == null) {
            appendTerminal(getString(R.string.terminal_service_disconnected));
            return;
        }
        terminalRunning = true;
        io.execute(() -> {
            String result;
            try {
                result = service.runRoot(cmd, 60);
                if (result != null && result.startsWith("error KernelSU")) {
                    result = service.runShell(cmd, 60);
                }
            } catch (Throwable t) {
                result = getString(R.string.terminal_exception, t);
            }
            appendTerminal(result == null ? "" : result);
            terminalRunning = false;
            ui.post(this::maybeRecreateForUiRefresh);
        });
    }

    private void appendTerminal(String text) {
        ui.post(() -> {
            terminalOutput.append(text + "\n\n");
            scrollToBottom(terminalOutput);
        });
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(terminalInput.getWindowToken(), 0);
        } catch (Throwable ignored) {}
    }

    private void startLogPolling() {
        ui.removeCallbacks(logPoller);
        lastFakeLog = "";
        logPolling = true;
        ui.post(logPoller);
    }

    private void stopLogPolling() {
        logPolling = false;
        ui.removeCallbacks(logPoller);
    }

    private final Runnable logPoller = new Runnable() {
        @Override public void run() {
            if (!logPolling) return;
            IRootService s = service;
            if (s != null) {
                logIo.execute(() -> {
                    try {
                        String text = s.readTimerLog();
                        if (text == null) return;
                        ui.post(() -> {
                            if (!logPolling) return;
                            if (text.length() > lastFakeLog.length()) {
                                String delta = text.substring(lastFakeLog.length());
                                lastFakeLog = text;
                                appendRawLog(delta);
                            } else if (!text.equals(lastFakeLog)) {
                                lastFakeLog = text;
                            }
                        });
                    } catch (Throwable ignored) {}
                });
            }
            if (logPolling) ui.postDelayed(this, 1000L);
        }
    };

    private void addLog(String line) {
        String stamp;
        synchronized (clock) { stamp = clock.format(new Date()); }
        String text = "[" + stamp + "] " + line + "\n";
        appendLog(text);
    }

    private void appendLog(String text) {
        logText.appendBlock(text);
    }

    private void appendRawLog(String text) {
        logText.append(text);
    }

    private void renderLog() {
        LogText.Update update = logText.takeUpdate();
        if (update == null) return;
        // 在更新布局前判断阅读位置。向上翻阅或选中文字时暂停自动滚动。
        ScrollView scroll = (ScrollView) logView.getParent();
        boolean follow = !scroll.canScrollVertically(1) && !logView.hasSelection();
        if (update.replace) {
            logView.setText(update.text);
        } else {
            logView.append(update.text);
        }
        if (follow) scrollToBottom(logView);
    }

    private void scrollToBottom(TextView view) {
        ScrollView scroll = (ScrollView) view.getParent();
        scroll.post(() -> {
            if (view == logView && (!scroll.isShown() || view.hasSelection())) return;
            scroll.scrollTo(0, view.getBottom());
        });
    }

    private void copyLog() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                toast(getString(R.string.toast_copy_failed));
                return;
            }
            cm.setPrimaryClip(ClipData.newPlainText("x100s-99491-log", logText.snapshot()));
            toast(getString(R.string.toast_log_copied));
        } catch (Throwable t) {
            toast(getString(R.string.toast_copy_failed));
        }
    }

    private void toast(String message) {
        ui.post(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show());
    }

    /**
     * @param armOneClick 只有一键临时 Root 入口传 true；授权成功后会自动继续一键流程，
     *                    环境检查、手动清理等入口不得设置该标记。
     */
    private boolean checkShizuku(boolean armOneClick) {
        if (!safePing()) {
            showShizukuDialog();
            return false;
        }
        try {
            if (Shizuku.isPreV11()) {
                toast(getString(R.string.toast_shizuku_too_old));
                return false;
            }
        } catch (Throwable ignored) {}
        if (!safePermission()) {
            if (armOneClick) pendingOneClick = true;
            try { Shizuku.requestPermission(REQ_SHIZUKU); }
            catch (Throwable t) {
                if (armOneClick) pendingOneClick = false;
                toast(getString(R.string.toast_shizuku_permission_request_failed, t));
                maybeRecreateForUiRefresh();
            }
            return false;
        }
        try {
            int uid = Shizuku.getUid();
            if (uid != 2000 && uid != 0) {
                toast(getString(R.string.toast_shizuku_wrong_uid, uid));
                return false;
            }
        } catch (Throwable ignored) {}
        return true;
    }

    private void showShizukuDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.shizuku_dialog_title)
                .setMessage(R.string.shizuku_dialog_message)
                .setPositiveButton(R.string.action_open_shizuku, (d, w) -> openShizuku())
                .setNegativeButton(R.string.action_got_it, null)
                .show();
    }

    private void openShizuku() {
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (intent == null) {
                intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"));
            }
            startActivity(intent);
        } catch (Throwable t) {
            toast(getString(R.string.toast_open_shizuku_failed, t));
        }
    }
}
