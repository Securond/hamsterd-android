package ru.community.homed;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import org.json.JSONArray;
import java.io.File;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Основной экран: верхние меню-выпадашки (дашборды, сервисы, recorder, automation),
 * адаптивные сетки плиток (как карточки Home Assistant) с правкой (drag/resize/add/remove),
 * графики рекордера, управление автоматизациями, настройки.
 */
public class MainView extends FrameLayout implements HomedClient.RecorderListener, Tile.Callbacks {
    public interface Callback {
        void onEditSettings();
        void onReconnect();
    }

    static class Tab {
        static final int DASHBOARD = 0, INSTANCE = 1, RECORDER = 2, AUTOMATION = 3, SETTINGS = 4;
        int type;
        String key;
        String title;
        JSONObject dashboard;
        String serviceKey;
    }

    static class Entry {
        String key;
        Tile.Card card;
        int w = 1, h = 1;
        String group = "";
        List<String> ex = new ArrayList<>();   // исключённые сущности плитки-устройства ("epId|property")
        int rangeIdx = -1;                     // диапазон по умолчанию графика (interval блока дашборда)
        List<String> seriesNames = null;       // имена серий мульти-графика (для сохранения)
    }

    private final Context ctx;
    private final HomedClient client;
    private final Settings settings;
    private final Callback cb;
    private final Collator collator = Collator.getInstance(new Locale("ru"));

    private ImageView statusView;
    private TextView editBtn, gearBtn, menuBtn, updBell;
    private FrameLayout drawer;
    private LinearLayout drawerPanel;
    private boolean drawerOpen = false;
    private float drawerDownX, drawerDownY;
    private float edgeDownX, edgeDownY;
    private boolean edgeCandidate = false, edgeCaptured = false;
    private boolean seekTouch = false;
    private LinearLayout menusRow;
    private HorizontalScrollView menusScroll;
    private ViewPager2 pager;
    private PageAdapter pagerAdapter;
    private int pagerScrollState = ViewPager2.SCROLL_STATE_IDLE;
    private boolean userSwipeActive = false;
    private boolean syncingPager = false;
    private boolean idleRebuildPosted = false;
    private int dataGen = 0;
    private LinearLayout content;    // контейнер, в который сейчас строится страница
    private FrameLayout overlay;

    private List<Tab> tabs = new ArrayList<>();
    private String currentTabKey = null;
    private boolean userPickedTab = false;
    private boolean editMode = false;
    private int cols = 3;

    private boolean isGuest() { return client.model.guest; }

    // состояние графика
    private ChartView chartView;
    private TextView chartStats;
    private TextView chartLegend;
    private String chartRequestId;
    private String chartTitle;
    private List<Tile.ChartSeries> chartSeriesList;
    private boolean chartOverlayMode;
    private String[] chartSeriesLast;
    private int chartRecvCount, chartRecvOk;
    private int chartRange = 3;
    private int chartSeq = 0;
    private final TextView[] chartChips = new TextView[7];

    // диапазоны графика: 1ч + интервалы блоков HOMEd (2h, 8h, 24h, week, month, year)
    private static final long[] RANGES = {3600L, 7200L, 8 * 3600L, 86400L, 7 * 86400L, 30 * 86400L, 365 * 86400L};
    private static final String[] RANGE_LABELS = {"1ч", "2ч", "8ч", "24ч", "7д", "30д", "1г"};
    private static final String[] INTERVAL_KEYS = {"1h", "2h", "8h", "24h", "week", "month", "year"};
    private static final int DEFAULT_RANGE = 3;   // 24ч

    private static int intervalIndex(String v) {
        if (v != null) {
            for (int i = 0; i < INTERVAL_KEYS.length; i++) if (INTERVAL_KEYS[i].equals(v)) return i;
        }
        return DEFAULT_RANGE;
    }

    // кэш данных для спарклайнов и плиток-графиков
    static class Series {
        long[] xs; double[] ys; boolean text; boolean step = true;
        long updated; boolean loading; long requested;
        final List<MiniChartView> views = new ArrayList<>();
        final List<ChartBind> charts = new ArrayList<>();
    }
    /** Привязка графика к серии: key == null — обычный одиночный график (setData), иначе серия мульти-графика. */
    static class ChartBind {
        ChartView view; String key;
    }
    private final Map<String, Series> seriesCache = new HashMap<>();
    private final Map<String, Long> chartSel = new HashMap<>();
    private final Map<String, Long> chartSelExp = new HashMap<>();   // до какого момента (мс) показывать выбранную точку
    private static final long CHART_SEL_MS = 5000L;
    private final Set<String> groupExpanded = new HashSet<>();   // раскрытые плитки-устройства
    private long lastModelRefreshAt = 0;
    private boolean modelRefreshPosted = false;
    private volatile boolean pointerDown = false;
    private volatile long pointerDownAt = 0;
    private final Map<String, Integer> chartRangeSel = new HashMap<>();
    // проверка обновлений сервисов HOMEd (репозиторий opkg.homed.dev)
    private Map<String, String> latestPkgVersions = null;
    private long latestPkgCheckedAt = 0;
    private String updatesStatus = "";
    private boolean updatesChecking = false;
    // обновление сервисов на сервере через сервис automation (shell-действие)
    private boolean updRunning = false;
    private String updLog = "";
    private String updRunState = "";
    private long updStartAt = 0;
    private String updAutoKey = null;
    private String updRunId = "";
    private PushSetup pushSetup;
    private CameraFeed cameraFeed;
    private String buildingPageKey;   // ключ вкладки, чья страница сейчас строится (для гейта камер)
    private boolean automationEditorOpen = false;
    // обновление приложения с GitHub Releases
    private static final String GITHUB_REPO = "Securond/hamsterd-android";
    private String appUpdateVersion = "";
    private String appUpdateUrl = "";
    private String appUpdateNotes = "";
    private String appUpdateStatus = "";
    private boolean appUpdateChecking = false;
    private boolean appUpdateDownloading = false;
    private File appUpdateFile = null;
    private boolean chartAwaiting = false;

    // текущая редактируемая сетка
    private List<Entry> currentGrid = null;
    private String currentConfigKey = null;
    private int currentTabType = -1;

    public MainView(Context ctx, HomedClient client, Settings settings, Callback cb) {
        super(ctx);
        this.ctx = ctx;
        this.client = client;
        this.settings = settings;
        this.cb = cb;
        setBackgroundColor(Ui.BG);

        LinearLayout column = new LinearLayout(ctx);
        column.setOrientation(LinearLayout.VERTICAL);
        addView(column, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- верхняя панель ----
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14), Ui.dp(ctx, 10), Ui.dp(ctx, 6));
        menuBtn = Ui.tv(ctx, "☰", 21, Ui.TEXT, false);
        menuBtn.setPadding(Ui.dp(ctx, 2), Ui.dp(ctx, 2), Ui.dp(ctx, 14), Ui.dp(ctx, 2));
        menuBtn.setOnClickListener(v -> openDrawer());
        top.addView(menuBtn);
        ImageView icon = new ImageView(ctx);
        int iconId = getResources().getIdentifier("ic_launcher", "drawable", ctx.getPackageName());
        if (iconId != 0) {
            icon.setImageResource(iconId);
            LinearLayout.LayoutParams ilp = Ui.lp(Ui.dp(ctx, 28), Ui.dp(ctx, 28));
            ilp.rightMargin = Ui.dp(ctx, 10);
            top.addView(icon, ilp);
        }
        TextView title = Ui.tv(ctx, "HAMSTERd", 20, Ui.TEXT, true);
        top.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusView = new ImageView(ctx);
        int wifiId = getResources().getIdentifier("ic_wifi", "drawable", ctx.getPackageName());
        if (wifiId != 0) statusView.setImageResource(wifiId);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(Ui.dp(ctx, 22), Ui.dp(ctx, 22));
        wlp.leftMargin = Ui.dp(ctx, 4);
        wlp.rightMargin = Ui.dp(ctx, 2);
        statusView.setLayoutParams(wlp);
        statusView.setColorFilter(Ui.MUTED);
        top.addView(statusView);
        updBell = Ui.tv(ctx, "🔔", 16, Ui.YELLOW, false);
        updBell.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 2), Ui.dp(ctx, 2), Ui.dp(ctx, 2));
        updBell.setVisibility(GONE);
        updBell.setOnClickListener(v -> showUpdateDialog());
        top.addView(updBell);
        editBtn = Ui.tv(ctx, "✎", 19, Ui.MUTED, false);
        editBtn.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 4), Ui.dp(ctx, 6), Ui.dp(ctx, 4));
        editBtn.setOnClickListener(v -> onEditClicked());
        top.addView(editBtn);
        gearBtn = Ui.tv(ctx, "⚙", 19, Ui.MUTED, false);
        gearBtn.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 4), Ui.dp(ctx, 6), Ui.dp(ctx, 4));
        gearBtn.setOnClickListener(v -> setTab("settings"));
        top.addView(gearBtn);
        column.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- меню-выпадашки ----
        menusScroll = new HorizontalScrollView(ctx);
        menusScroll.setHorizontalScrollBarEnabled(false);
        menusRow = new LinearLayout(ctx);
        menusRow.setOrientation(LinearLayout.HORIZONTAL);
        menusRow.setGravity(Gravity.CENTER_VERTICAL);
        menusRow.setPadding(Ui.dp(ctx, 12), 0, Ui.dp(ctx, 12), Ui.dp(ctx, 4));
        menusScroll.addView(menusRow, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        menusScroll.setVisibility(GONE);

        // ---- контент: настоящий пейджер (ViewPager2) по вкладкам ----
        pager = new ViewPager2(ctx);
        pager.setOrientation(ViewPager2.ORIENTATION_HORIZONTAL);
        pager.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        pagerAdapter = new PageAdapter();
        pager.setAdapter(pagerAdapter);
        // убираем анимацию смены item'ов RecyclerView (иначе мигание при обновлении модели)
        // и отключаем prefetch: он лезет собирать страницу через одну прямо во время свайпа,
        // а мы готовим соседние страницы заранее в простое (pageCache)
        if (pager.getChildCount() > 0 && pager.getChildAt(0) instanceof RecyclerView) {
            RecyclerView rv0 = (RecyclerView) pager.getChildAt(0);
            rv0.setItemAnimator(null);
            if (rv0.getLayoutManager() != null) rv0.getLayoutManager().setItemPrefetchEnabled(false);
        }
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageScrollStateChanged(int state) {
                pagerScrollState = state;
                if (state == ViewPager2.SCROLL_STATE_DRAGGING || state == ViewPager2.SCROLL_STATE_SETTLING) {
                    if (state == ViewPager2.SCROLL_STATE_DRAGGING) userSwipeActive = true;
                    // на время жеста/анимации — аппаратные слои: страницы не перерисовываются каждый кадр
                    setPagerLayers(true);
                } else if (state == ViewPager2.SCROLL_STATE_IDLE) {
                    userSwipeActive = false;
                    setPagerLayers(false);
                    onPagerIdle();
                }
            }

            @Override
            public void onPageSelected(int position) {
                if (pagerAdapter == null || position < 0 || position >= pagerAdapter.pages.size()) return;
                Tab t = pagerAdapter.pages.get(position);
                if (t == null || t.key == null) return;
                // Выбор вкладки пользователем — только когда идёт настоящий свайп.
                // Программная/первичная установка позиции (старт, меню) не должна
                // запоминаться как «пользователь выбрал», иначе старт застрянет на
                // единственной доступной вкладке (напр. «Настройки» до прихода данных).
                if (syncingPager || !userSwipeActive) {
                    if (!userPickedTab) currentTabKey = t.key;
                    return;
                }
                currentTabKey = t.key;
                userPickedTab = true;
                editMode = false;
                closeChart();
                buildMenus();
                updatePagerInput();
                        scheduleIdleRebuild();
            }
        });
        column.addView(pager, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- боковое меню (шторка слева) ----
        drawer = new FrameLayout(ctx);
        drawer.setVisibility(GONE);
        View scrim = new View(ctx);
        scrim.setBackgroundColor(0x99000000);
        scrim.setOnClickListener(v -> closeDrawer());
        drawer.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        drawerPanel = new LinearLayout(ctx);
        drawerPanel.setOrientation(LinearLayout.VERTICAL);
        drawerPanel.setBackgroundColor(0xFF161C24);
        drawerPanel.setElevation(Ui.dp(ctx, 8));
        int dw = Math.min(Ui.dp(ctx, 300), (int) (getResources().getDisplayMetrics().widthPixels * 0.82f));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dw, ViewGroup.LayoutParams.MATCH_PARENT);
        dlp.gravity = Gravity.START;
        drawer.addView(drawerPanel, dlp);
        addView(drawer, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- оверлей (график) ----
        overlay = new FrameLayout(ctx);
        overlay.setBackgroundColor(Ui.BG);
        overlay.setVisibility(GONE);
        addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        client.setRecorderListener(this);
        cameraFeed = new CameraFeed(client);
        client.setCameraListener(cameraFeed);
        pushSetup = new PushSetup(ctx, client, settings, () -> refresh(true));

        float density = getResources().getDisplayMetrics().density;
        int widthDp = (int) (getResources().getDisplayMetrics().widthPixels / density);
        cols = Math.max(2, Math.min(6, widthDp / 150));

        refresh(false);
        // тихая проверка обновлений приложения при запуске
        postDelayed(() -> checkAppUpdate(true), 1500);
    }

    // ------------------------------------------------------------------ drawer

    private void openDrawer() {
        if (drawerOpen) return;
        buildDrawer();
        drawerOpen = true;
        final int dw = drawerPanel.getLayoutParams().width;
        drawerPanel.setTranslationX(-dw);
        drawer.setVisibility(VISIBLE);
        updatePagerInput();
        drawerPanel.animate().translationX(0f).setDuration(180).start();
    }

    private void closeDrawer() {
        if (!drawerOpen) return;
        drawerOpen = false;
        final int dw = drawerPanel.getLayoutParams().width;
        drawerPanel.animate().translationX(-dw).setDuration(160).withEndAction(() -> {
            if (!drawerOpen) { drawer.setVisibility(GONE); updatePagerInput(); }
        }).start();
    }

    private void buildDrawer() {
        drawerPanel.removeAllViews();
        Tab cur = currentTab();
        // шапка
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 16), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
        head.addView(Ui.tv(ctx, "HOMEd", 20, Ui.TEXT, true), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView st = Ui.tv(ctx, "● " + Ui.statusText(client.state()), 12,
                Ui.statusColor(client.state()), false);
        head.addView(st);
        drawerPanel.addView(head);

        ScrollView sv = new ScrollView(ctx);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, 0, 0, Ui.dp(ctx, 12));

        List<Tab> dashes = new ArrayList<>();
        for (Tab t : tabs) if (t.type == Tab.DASHBOARD) dashes.add(t);
        if (!dashes.isEmpty()) {
            addDrawerSection(list, "Дашборды");
            for (Tab t : dashes) addDrawerItem(list, t, cur);
        }
        List<Tab> inst = new ArrayList<>();
        for (Tab t : tabs) if (t.type == Tab.INSTANCE) inst.add(t);
        if (!inst.isEmpty()) {
            addDrawerSection(list, "Устройства");
            for (Tab t : inst) addDrawerItem(list, t, cur);
        }
        Tab rec = null;
        for (Tab t : tabs) if (t.type == Tab.RECORDER) rec = t;
        if (rec != null) {
            addDrawerSection(list, "Статистика");
            addDrawerItem(list, rec, cur);
        }
        List<Tab> autos = new ArrayList<>();
        for (Tab t : tabs) if (t.type == Tab.AUTOMATION) autos.add(t);
        if (!autos.isEmpty()) {
            addDrawerSection(list, "Автоматизации");
            for (Tab t : autos) addDrawerItem(list, t, cur);
        }
        addDrawerSection(list, "Приложение");
        for (Tab t : tabs) if (t.type == Tab.SETTINGS) addDrawerItem(list, t, cur);

        sv.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        drawerPanel.addView(sv, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void addDrawerSection(LinearLayout list, String title) {
        TextView h = Ui.tv(ctx, title.toUpperCase(Locale.getDefault()), 11, Ui.MUTED, true);
        h.setLetterSpacing(0.08f);
        h.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 14), Ui.dp(ctx, 16), Ui.dp(ctx, 4));
        list.addView(h);
    }

    private void addDrawerItem(LinearLayout list, Tab t, Tab cur) {
        boolean active = cur != null && t.key != null && t.key.equals(cur.key);
        String label = t.title == null ? "" : t.title;
        if (t.type == Tab.AUTOMATION) {
            label = label.replace("Automation", "").replace("·", "").trim();
            if (label.isEmpty()) label = "Основная";
        }
        TextView row = Ui.tv(ctx, label, 15, active ? Ui.ACCENT : Ui.TEXT, active);
        row.setPadding(Ui.dp(ctx, active ? 26 : 16), Ui.dp(ctx, 12), Ui.dp(ctx, 16), Ui.dp(ctx, 12));
        if (active) row.setBackgroundColor(0x1435B8A6);
        row.setOnClickListener(v -> {
            closeDrawer();
            setTab(t.key);
        });
        list.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View line = new View(ctx);
        line.setBackgroundColor(0xFF232B36);
        LinearLayout.LayoutParams llp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        llp.leftMargin = Ui.dp(ctx, 16);
        list.addView(line, llp);
    }

    /**
     * Жесты: свайп от левого края экрана — шторка меню; листание вкладок — штатный
     * ViewPager2 (RecyclerView: fling, snap, краевые эффекты, VelocityTracker).
     * Здесь только: придерживаем пейджер, когда касание попало на слайдер (SeekBar),
     * и не даём пейджеру перехватить свайп-открытие шторки от левого края.
     */
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == android.view.MotionEvent.ACTION_DOWN) {
            edgeDownX = ev.getX();
            edgeDownY = ev.getY();
            edgeCaptured = false;
            edgeCandidate = overlay.getVisibility() != VISIBLE && !drawerOpen
                    && ev.getX() < Ui.dp(ctx, 24);
            if (overlay.getVisibility() != VISIBLE && !drawerOpen) {
                boolean seek = onSeekBar(ev.getRawX(), ev.getRawY());
                if (seek != seekTouch) {
                    seekTouch = seek;
                    updatePagerInput();
                }
            }
        } else if (act == android.view.MotionEvent.ACTION_MOVE) {
            if (edgeCandidate && !edgeCaptured) {
                float dx = ev.getX() - edgeDownX;
                float dy = ev.getY() - edgeDownY;
                if (dx > Ui.dp(ctx, 12) && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                    edgeCaptured = true;
                    // отменяем доставку жеста детям (пейджер/скролл)
                    android.view.MotionEvent cancel = android.view.MotionEvent.obtain(ev);
                    cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                }
            }
            if (edgeCaptured) return true;
        } else if (act == android.view.MotionEvent.ACTION_UP) {
            boolean wasEdge = edgeCaptured;
            edgeCaptured = false;
            edgeCandidate = false;
            if (seekTouch) {
                seekTouch = false;
                updatePagerInput();
            }
            if (wasEdge) {
                openDrawer();
                return true;
            }
        } else if (act == android.view.MotionEvent.ACTION_CANCEL) {
            edgeCaptured = false;
            edgeCandidate = false;
            if (seekTouch) {
                seekTouch = false;
                updatePagerInput();
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    // ---------- пейджер (ViewPager2) ----------

    /** Пейджеру можно листать жестом: не в правке, не на слайдере, не под оверлеем/шторкой. */
    private void updatePagerInput() {
        if (pager == null) return;
        boolean enabled = !editMode && !seekTouch && !automationEditorOpen
                && overlay.getVisibility() != VISIBLE && !drawerOpen;
        if (pager.isUserInputEnabled() != enabled) pager.setUserInputEnabled(enabled);
    }

    /** Показать/убрать аппаратный слой у видимых страниц (кэш-текстура на время свайпа). */
    private void setPagerLayers(boolean hw) {
        if (pager == null || pagerAdapter == null) return;
        // На реальных устройствах аппаратный слой у страниц на время жеста даёт ~5 мс/кадр.
        // На эмуляторах (виртуализированный GPU) большие текстуры, наоборот, тормозят:
        // там можно отключить: adb shell settings put global hamsterd_hw_layers 0
        boolean useHw = hw && android.provider.Settings.Global.getInt(
                ctx.getContentResolver(), "hamsterd_hw_layers", 1) != 0;
        int cur = pager.getCurrentItem();
        for (int i = cur - 1; i <= cur + 1; i++) {
            PageVH vh = holderFor(i);
            if (vh == null) continue;
            int lt = useHw ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
            if (vh.itemView.getLayerType() != lt) vh.itemView.setLayerType(lt, null);
        }
    }

    private PageVH holderFor(int pos) {
        if (pager == null || pos < 0 || pager.getChildCount() == 0) return null;
        View child = pager.getChildAt(0);
        if (!(child instanceof RecyclerView)) return null;
        RecyclerView.ViewHolder vh = ((RecyclerView) child).findViewHolderForAdapterPosition(pos);
        return vh instanceof PageVH ? (PageVH) vh : null;
    }

    /** Пейджер остановился (после свайпа/перехода): обновить ссылку на скролл и дозаполнить страницы. */
    private void onPagerIdle() {
        scheduleIdleRebuild();
    }


    /**
     * Пересобрать в простое (IdleHandler) текущую/соседние страницы, если данные модели
     * изменились. Во время жеста/анимации не вызывается (main looper занят кадрами),
     * поэтому свайпы не ловят сборку тяжёлых страниц. Тяжёлые страницы собираются
     * по одной с паузой 60 мс, чтобы не блокировать UI-поток длинным рывком.
     */
    private void scheduleIdleRebuild() {
        if (idleRebuildPosted) return;
        idleRebuildPosted = true;
        android.os.Looper.myQueue().addIdleHandler(() -> {
            idleRebuildPosted = false;
            idleRebuildStep();
            return false;
        });
    }

    private boolean idleBlocked() {
        return pager == null || pagerAdapter == null
                || pagerScrollState != ViewPager2.SCROLL_STATE_IDLE
                || drawerOpen || overlay.getVisibility() == VISIBLE || pointerDown;
    }

    private void idleRebuildStep() {
        if (idleBlocked()) return;
        // держим соседей заранее (как offscreenPageLimit), чтобы свайп не собирал страницу
        if (pager.getOffscreenPageLimit() != 1) pager.setOffscreenPageLimit(1);
        int cur = pager.getCurrentItem();
        int n = pagerAdapter.getItemCount();
        long now = System.currentTimeMillis();
        Set<String> keep = new HashSet<>();
        List<Tab> todo = new ArrayList<>();
        for (int i = Math.max(0, cur - 2); i <= Math.min(n - 1, cur + 2); i++) {
            Tab t = pagerAdapter.pages.get(i);
            if (t == null || t.key == null) continue;
            keep.add(t.key);
            CachedPage cp = pageCache.get(t.key);
            boolean need = cp == null;
            if (cp != null && cp.gen != dataGen) {
                if (i == cur) need = true;
                // соседей на слабых телефонах обновляем не чаще раза в 1.2 с
                else if (Math.abs(i - cur) == 1 && now - cp.builtAt >= 1200) need = true;
            }
            if (need) todo.add(t);
        }
        pageCache.keySet().retainAll(keep);
        if (!todo.isEmpty()) cachedPage(todo.get(0), true);
        // прикреплённые страницы, для которых кэш уже свежий, перебиндить из кэша
        // (во время свайпа/анимации cachedPage берёт кэш как есть, без сборки)
        for (int i = Math.max(0, cur - 1); i <= Math.min(n - 1, cur + 1); i++) {
            PageVH vh = holderFor(i);
            if (vh == null || vh.builtGen == dataGen) continue;
            Tab pt = pagerAdapter.pages.get(i);
            CachedPage cp2 = pt == null ? null : pageCache.get(pt.key);
            if (cp2 != null && cp2.gen == dataGen) pagerAdapter.notifyItemChanged(i);
        }
        if (todo.size() > 1) postDelayed(this::scheduleIdleRebuild, 60);
    }

    private int indexOfKey(List<Tab> list, String key) {
        if (key == null) return -1;
        for (int i = 0; i < list.size(); i++) if (key.equals(list.get(i).key)) return i;
        return -1;
    }

    /** Синхронизировать страницы пейджера со списком вкладок и текущей вкладкой. */
    private void syncPager() {
        if (pagerAdapter == null) return;
        List<Tab> ord = orderedTabs();
        Tab cur = currentTab();
        String curKey = cur == null ? null : cur.key;
        boolean same = pagerAdapter.sameKeys(ord);
        syncingPager = true;
        try {
            if (!same) {
                pagerAdapter.setPages(ord);
                int idx = indexOfKey(ord, curKey);
                if (idx < 0) idx = 0;
                if (pager.getCurrentItem() != idx) pager.setCurrentItem(idx, false);
            } else {
                pagerAdapter.updatePages(ord);
                int idx = indexOfKey(ord, curKey);
                if (idx >= 0 && pager.getCurrentItem() != idx) pager.setCurrentItem(idx, false);
            }
        } finally {
            syncingPager = false;
        }
        updatePagerInput();
    }

    private int currentTabIndex() {
        List<Tab> ord = orderedTabs();
        Tab cur = currentTab();
        if (cur == null || cur.key == null) return -1;
        for (int i = 0; i < ord.size(); i++) if (cur.key.equals(ord.get(i).key)) return i;
        return -1;
    }

    /** Вкладки в порядке левой панели. */
    private List<Tab> orderedTabs() {
        List<Tab> out = new ArrayList<>();
        for (Tab t : tabs) if (t.type == Tab.DASHBOARD) out.add(t);
        for (Tab t : tabs) if (t.type == Tab.INSTANCE) out.add(t);
        for (Tab t : tabs) if (t.type == Tab.RECORDER) out.add(t);
        for (Tab t : tabs) if (t.type == Tab.AUTOMATION) out.add(t);
        for (Tab t : tabs) if (t.type == Tab.SETTINGS) out.add(t);
        return out;
    }

    /** Страница пейджера: ScrollView (контейнер содержимого подставляется из кэша). */
    private final class PageVH extends RecyclerView.ViewHolder {
        final ScrollView scrollView;
        String key;
        int builtGen = -1;

        PageVH(ScrollView sv) {
            super(sv);
            this.scrollView = sv;
        }
    }

    /** Готовая (построенная) страница в кэше: при свайпе только прикрепляется, без пересборки. */
    private static final class CachedPage {
        int gen;
        long builtAt;
        LinearLayout view;
    }

    private final Map<String, CachedPage> pageCache = new HashMap<>();

    private LinearLayout newPageContainer() {
        LinearLayout lay = new LinearLayout(ctx);
        lay.setOrientation(LinearLayout.VERTICAL);
        lay.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 8), Ui.dp(ctx, 8), Ui.dp(ctx, 20));
        lay.setOnTouchListener((v, ev) -> {
            int a = ev.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) {
                pointerDown = true;
                pointerDownAt = System.currentTimeMillis();
            } else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) {
                pointerDown = false;
            }
            return false;
        });
        return lay;
    }

    /**
     * Взять готовую страницу из кэша или построить её (в переданный контейнер).
     * Сборка тяжёлых страниц (инстансы с десятками плиток) уходит в простой
     * (IdleHandler) и не попадает в жест свайпа.
     */
    private CachedPage cachedPage(Tab t, boolean force) {
        CachedPage cp = pageCache.get(t.key);
        // во время жеста/анимации не собираем страницы: берём даже чуть устаревший кэш,
        // свежесть догоним в простое (scheduleIdleRebuild) сразу после остановки пейджера
        if (cp != null && !force && (cp.gen == dataGen || pagerScrollState != ViewPager2.SCROLL_STATE_IDLE)) return cp;
        LinearLayout lay = newPageContainer();
        buildContentView(lay, t);
        cp = new CachedPage();
        cp.gen = dataGen;
        cp.builtAt = System.currentTimeMillis();
        cp.view = lay;
        pageCache.put(t.key, cp);
        return cp;
    }

    private final class PageAdapter extends RecyclerView.Adapter<PageVH> {
        final List<Tab> pages = new ArrayList<>();

        boolean sameKeys(List<Tab> ord) {
            if (pages.size() != ord.size()) return false;
            for (int i = 0; i < ord.size(); i++) {
                String a = pages.get(i).key, b = ord.get(i).key;
                if (a == null ? b != null : !a.equals(b)) return false;
            }
            return true;
        }

        /** Тот же набор ключей, но свежие объекты вкладок. */
        void updatePages(List<Tab> ord) {
            if (sameKeys(ord)) {
                pages.clear();
                pages.addAll(ord);
            }
        }

        void setPages(List<Tab> ord) {
            pages.clear();
            pages.addAll(ord);
            notifyDataSetChanged();
        }

        @Override
        public int getItemCount() {
            return pages.size();
        }

        @Override
        public PageVH onCreateViewHolder(ViewGroup parent, int viewType) {
            ScrollView sv = new ScrollView(ctx);
            sv.setFillViewport(true);
            sv.setBackgroundColor(Ui.BG);
            sv.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return new PageVH(sv);
        }

        @Override
        public void onBindViewHolder(PageVH h, int position) {
            if (position < 0 || position >= pages.size()) return;
            Tab t = pages.get(position);
            h.key = t.key;
            int prevY = h.scrollView.getScrollY();
            CachedPage cp = cachedPage(t, false);
            ViewParent par = cp.view.getParent();
            if (par instanceof ViewGroup) ((ViewGroup) par).removeView(cp.view);
            if (h.scrollView.getChildCount() > 0) h.scrollView.removeAllViews();
            h.scrollView.addView(cp.view, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            h.builtGen = cp.gen;
            if (prevY > 0) {
                final ScrollView sv = h.scrollView;
                final int y = prevY;
                sv.post(() -> {
                    if (sv.getScrollY() != y) sv.scrollTo(0, y);
                });
            }
        }
    }

    /**
     * Построить содержимое вкладки в контейнер. Поля состояния «текущей» страницы
     * (currentGrid/currentConfigKey/currentTabType) при сборке соседней страницы
     * сохраняются и восстанавливаются.
     */
    private void buildContentView(LinearLayout target, Tab t) {
        boolean isCurrent = t != null && t.key != null && t.key.equals(currentKeyNow());
        LinearLayout savedContent = content;
        List<Entry> savedGrid = currentGrid;
        String savedCfg = currentConfigKey;
        int savedType = currentTabType;
        boolean savedEdit = editMode;
        String savedPageKey = buildingPageKey;
        content = target;
        if (!isCurrent) editMode = false;
        try {
            buildingPageKey = t != null ? t.key : null;
            target.removeAllViews();
            boolean hasData = !client.model.services.isEmpty()
                    || (client.model.dashboards != null && client.model.dashboards.length() > 0);
            if (!hasData && client.state() != HomedClient.ST_CONNECTED) {
                addHint(client.state() == HomedClient.ST_AUTH_FAILED ? "Требуется вход в HOMEd" : "Подключение к серверу HOMEd…");
            } else if (t != null) {
                currentTabType = t.type;
                addTabTitle(t);
                if (t.type == Tab.DASHBOARD) buildDashboard(t);
                else if (t.type == Tab.INSTANCE) buildInstance(t);
                else if (t.type == Tab.RECORDER) buildRecorder();
                else if (t.type == Tab.AUTOMATION) buildAutomations(t);
                else buildSettings();
            }
        } catch (Exception e) {
            Log.d("HOMEd", "buildContentView err " + e);
        }
        content = savedContent;
        editMode = savedEdit;
        buildingPageKey = savedPageKey;
        if (!isCurrent) {
            currentGrid = savedGrid;
            currentConfigKey = savedCfg;
            currentTabType = savedType;
        }
    }

    /** Ключ текущей вкладки (с учётом правила «первая не-настройки, пока пользователь не выбирал»). */
    private String currentKeyNow() {
        Tab t = currentTab();
        return t == null ? null : t.key;
    }

    /** Точка касания (экранные координаты) попадает на SeekBar (слайдер)? — тогда свайп не листает вкладки. */
    private boolean onSeekBar(float screenX, float screenY) {
        return hitSeek(this, screenX, screenY);
    }

    private static boolean hitSeek(View v, float screenX, float screenY) {
        if (v == null || v.getVisibility() != VISIBLE) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        if (v instanceof android.widget.SeekBar) {
            return screenX >= loc[0] && screenX <= loc[0] + v.getWidth()
                    && screenY >= loc[1] && screenY <= loc[1] + v.getHeight();
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hitSeek(g.getChildAt(i), screenX, screenY)) return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ tabs & menus

    private void buildTabs() {
        List<Tab> list = new ArrayList<>();
        JSONArray dashes = client.model.dashboards;
        if (dashes != null) {
            for (int i = 0; i < dashes.length(); i++) {
                JSONObject d = dashes.optJSONObject(i);
                if (d == null) continue;
                Tab t = new Tab();
                t.type = Tab.DASHBOARD;
                t.title = d.optString("name", "Дашборд");
                t.key = "dash:" + t.title;
                t.dashboard = d;
                list.add(t);
            }
        }
        if (!isGuest()) {
            List<Model.Service> svcs = new ArrayList<>();
            for (Model.Service s : client.model.serviceList()) {
                if (Model.isDeviceService(s.name) && hasAnyExposedDevice(s)) svcs.add(s);
            }
            Collections.sort(svcs, (a, b) -> a.key.compareToIgnoreCase(b.key));
            for (Model.Service s : svcs) {
                Tab t = new Tab();
                t.type = Tab.INSTANCE;
                t.serviceKey = s.key;
                t.title = s.instance != null ? s.name + " · " + s.instance : s.name;
                t.key = "inst:" + s.key;
                list.add(t);
            }
        }
        Model.Service rec = client.model.services.get("recorder");
        if (rec != null) {
            Tab t = new Tab();
            t.type = Tab.RECORDER;
            t.key = "rec:all";
            t.title = "Recorder";
            t.serviceKey = "recorder";
            list.add(t);
        }
        if (!isGuest()) {
            List<Model.Service> autos = new ArrayList<>();
            for (Model.Service s : client.model.serviceList()) {
                if ("automation".equals(s.name)) autos.add(s);
            }
            Collections.sort(autos, (a, b) -> a.key.compareToIgnoreCase(b.key));
            for (Model.Service s : autos) {
                Tab t = new Tab();
                t.type = Tab.AUTOMATION;
                t.serviceKey = s.key;
                t.title = s.instance != null ? "Automation · " + s.instance : "Automation";
                t.key = "auto:" + s.key;
                list.add(t);
            }
        }
        Tab st = new Tab();
        st.type = Tab.SETTINGS;
        st.key = "settings";
        st.title = "Настройки";
        list.add(st);
        tabs = list;
    }

    private boolean hasAnyExposedDevice(Model.Service s) {
        for (Model.Device d : s.devices.values()) if (Model.hasExposes(d)) return true;
        return false;
    }

    private Tab currentTab() {
        if (tabs.isEmpty()) return null;
        if (!userPickedTab) {
            Tab pick = null;
            for (Tab t : tabs) {
                if (t.type != Tab.SETTINGS) { pick = t; break; }
            }
            if (pick == null) pick = tabs.get(0);
            currentTabKey = pick.key;
            return pick;
        }
        if (currentTabKey != null) {
            for (Tab t : tabs) if (t.key.equals(currentTabKey)) return t;
        }
        currentTabKey = tabs.get(0).key;
        return tabs.get(0);
    }

    public void setTab(String key) {
        if (key == null) return;
        if (key.equals(currentTabKey) && userPickedTab) return;
        userPickedTab = true;
        currentTabKey = key;
        editMode = false;
        closeChart();
        if (pagerAdapter == null) { refresh(false); return; }
        int idx = indexOfKey(pagerAdapter.pages, key);
        if (idx < 0) {
            buildTabs();
            syncPager();
            idx = indexOfKey(pagerAdapter.pages, key);
        }
        boolean fresh = false;
        if (idx >= 0) {
            syncingPager = true;
            try {
                if (pager.getCurrentItem() != idx) pager.setCurrentItem(idx, false);
            } finally {
                syncingPager = false;
            }
            PageVH vh = holderFor(idx);
            if (vh != null) {
                vh.scrollView.scrollTo(0, 0);
                fresh = vh.builtGen == dataGen;
            }
        }
        buildMenus();
        updatePagerInput();
        if (!fresh) refresh(false);
    }

    private void buildMenus() {
        int x = menusScroll.getScrollX();
        menusRow.removeAllViews();
        Tab cur = currentTab();

        // Дашборды
        List<Tab> dashTabs = new ArrayList<>();
        for (Tab t : tabs) if (t.type == Tab.DASHBOARD) dashTabs.add(t);
        if (!dashTabs.isEmpty()) {
            boolean active = cur != null && cur.type == Tab.DASHBOARD;
            String label = active ? cur.title : "Дашборды";
            if (dashTabs.size() > 1) label += " ▾";
            TextView btn = menuButton(label, active);
            if (dashTabs.size() > 1) btn.setOnClickListener(v -> showTabPopup(v, dashTabs));
            else {
                final String key = dashTabs.get(0).key;
                btn.setOnClickListener(v -> setTab(key));
            }
            addMenuBtn(btn);
        }

        // Recorder
        Tab recTab = null;
        for (Tab t : tabs) if (t.type == Tab.RECORDER) recTab = t;
        if (recTab != null) {
            boolean active = cur != null && cur.type == Tab.RECORDER;
            final String key = recTab.key;
            TextView btn = menuButton("Recorder", active);
            btn.setOnClickListener(v -> setTab(key));
            addMenuBtn(btn);
        }

        // группы сервисов устройств
        Map<String, List<Tab>> groups = new LinkedHashMap<>();
        for (Tab t : tabs) {
            if (t.type != Tab.INSTANCE) continue;
            String svc = t.serviceKey;
            int slash = svc.indexOf('/');
            String base = slash > 0 ? svc.substring(0, slash) : svc;
            List<Tab> l = groups.get(base);
            if (l == null) { l = new ArrayList<>(); groups.put(base, l); }
            l.add(t);
        }
        for (Map.Entry<String, List<Tab>> e : groups.entrySet()) {
            String base = e.getKey();
            List<Tab> list = e.getValue();
            boolean active = false;
            for (Tab t : list) if (cur != null && cur.key.equals(t.key)) active = true;
            String label = prettyService(base);
            if (active && cur != null) {
                int slash = cur.serviceKey.indexOf('/');
                if (slash > 0) label += " · " + cur.serviceKey.substring(slash + 1);
            }
            if (list.size() > 1) label += " ▾";
            TextView btn = menuButton(label, active);
            if (list.size() > 1) btn.setOnClickListener(v -> showTabPopup(v, list));
            else {
                final String key = list.get(0).key;
                btn.setOnClickListener(v -> setTab(key));
            }
            addMenuBtn(btn);
        }

        // Automation
        List<Tab> autoTabs = new ArrayList<>();
        for (Tab t : tabs) if (t.type == Tab.AUTOMATION) autoTabs.add(t);
        if (!autoTabs.isEmpty()) {
            boolean active = false;
            for (Tab t : autoTabs) if (cur != null && cur.key.equals(t.key)) active = true;
            String label = "Automation";
            if (active && cur != null) {
                int slash = cur.serviceKey.indexOf('/');
                if (slash > 0) label += " · " + cur.serviceKey.substring(slash + 1);
            }
            if (autoTabs.size() > 1) label += " ▾";
            TextView btn = menuButton(label, active);
            if (autoTabs.size() > 1) btn.setOnClickListener(v -> showTabPopup(v, autoTabs));
            else {
                final String key = autoTabs.get(0).key;
                btn.setOnClickListener(v -> setTab(key));
            }
            addMenuBtn(btn);
        }

        menusScroll.post(() -> menusScroll.scrollTo(x, 0));
        boolean editable = !isGuest() && cur != null && (cur.type == Tab.INSTANCE || cur.type == Tab.DASHBOARD);
        editBtn.setVisibility(editable ? VISIBLE : GONE);
        editBtn.setText(editMode ? "✓" : "✎");
        editBtn.setTextColor(editMode ? Ui.ACCENT : Ui.MUTED);
        gearBtn.setTextColor(cur != null && cur.type == Tab.SETTINGS ? Ui.ACCENT : Ui.MUTED);
    }

    private static String prettyService(String base) {
        if (base.isEmpty()) return base;
        return Character.toUpperCase(base.charAt(0)) + base.substring(1);
    }

    private TextView menuButton(String label, boolean active) {
        TextView btn = Ui.tv(ctx, label, 14, active ? Ui.ACCENT : Ui.TEXT, active);
        btn.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 7), Ui.dp(ctx, 12), Ui.dp(ctx, 7));
        btn.setBackground(Ui.bg(active ? 0xFF17332F : Ui.CARD, 12, ctx));
        return btn;
    }

    private void addMenuBtn(TextView btn) {
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(ctx, 6);
        menusRow.addView(btn, lp);
    }

    private void showTabPopup(View anchor, List<Tab> list) {
        PopupMenu pm = new PopupMenu(ctx, anchor);
        for (int i = 0; i < list.size(); i++) {
            Tab t = list.get(i);
            pm.getMenu().add(0, i, i, t.title);
        }
        pm.setOnMenuItemClickListener(item -> {
            Tab t = list.get(item.getItemId());
            if (t != null) setTab(t.key);
            return true;
        });
        pm.show();
    }

    private void onEditClicked() {
        if (isGuest()) return;
        Tab c = currentTab();
        if (c == null || (c.type != Tab.INSTANCE && c.type != Tab.DASHBOARD)) return;
        editMode = isGuest() ? false : !editMode;
        updatePagerInput();
        refresh(false);
    }

    // ------------------------------------------------------------------ refresh

    public void setConnectionState(int state, String info) {
        int stCol = Ui.statusColor(state);
        statusView.setColorFilter(stCol);
        statusView.setAlpha(state == HomedClient.ST_CONNECTED ? 1f : (state == HomedClient.ST_CONNECTING ? 0.85f : 0.45f));
        statusView.setContentDescription(Ui.statusText(state));
    }

    /** Обновление по данным модели (не мешает режиму правки). */
    public void refreshModel() {
        if (editMode) return;
        long now = System.currentTimeMillis();
        if (now - lastModelRefreshAt < 700) {
            if (!modelRefreshPosted) {
                modelRefreshPosted = true;
                postDelayed(() -> {
                    modelRefreshPosted = false;
                    if (!editMode) {
                        lastModelRefreshAt = System.currentTimeMillis();
                        refresh(true);
                    }
                }, 700 - (now - lastModelRefreshAt));
            }
            return;
        }
        lastModelRefreshAt = now;
        refresh(true);
    }

    /** События сервисов HOMEd (например, ошибки сохранения автоматизации). */
    public void showServerEvent(JSONObject msg) {
        if (msg == null) return;
        String ev = msg.optString("event", "");
        String name = msg.optString("automation", "");
        if ("nameDuplicate".equals(ev)) {
            new AlertDialog.Builder(ctx).setTitle("HOMEd: имя занято")
                    .setMessage("Автоматизация с именем «" + name + "» уже существует.").setPositiveButton("OK", null).show();
        } else if ("incompleteData".equals(ev)) {
            if (updRunning) {
                updRunning = false;
                updRunState = "HOMEd отклонил автоматизацию обновления";
                refresh(true);
            }
            if (pushSetup != null && pushSetup.isRunning()) {
                pushSetup.reject("HOMEd отклонил автоматизацию настройки push-агента");
            }
            new AlertDialog.Builder(ctx).setTitle("HOMEd отклонил автоматизацию")
                    .setMessage("«" + name + "»: не заполнены обязательные поля (нужны имя, минимум один триггер и одно действие).")
                    .setPositiveButton("OK", null).show();
        } else if ("added".equals(ev) || "updated".equals(ev) || "removed".equals(ev)) {
            // успешные события — просто обновим список
            refreshModel();
        }
    }

    public void refresh(boolean keepScroll) {
        if (pagerScrollState != ViewPager2.SCROLL_STATE_IDLE || edgeCaptured
                || (pointerDown && System.currentTimeMillis() - pointerDownAt < 2000)
                || System.currentTimeMillis() < Controls.interactingUntil) {
            postDelayed(() -> refresh(keepScroll), 350);
            return;
        }
        dataGen++;
        buildTabs();
        syncPager();
        buildMenus();
        if (pagerAdapter != null && pagerAdapter.getItemCount() > 0) {
            int pos = pager.getCurrentItem();
            if (pos >= 0 && pos < pagerAdapter.getItemCount()) pagerAdapter.notifyItemChanged(pos);
        }
        scheduleIdleRebuild();
    }

    // ------------------------------------------------------------------ общие helpers

    /** Крупный заголовок текущей вкладки/инстанса (что именно открыто). */
    private void addTabTitle(Tab t) {
        String label = t.title == null ? "" : t.title;
        if (label.isEmpty()) return;
        TextView tv = Ui.tv(ctx, label, 20, Ui.TEXT, true);
        tv.setPadding(Ui.dp(ctx, 6), Ui.dp(ctx, 8), Ui.dp(ctx, 6), Ui.dp(ctx, 2));
        if (t.type == Tab.INSTANCE || t.type == Tab.AUTOMATION) tv.setTextColor(Ui.ACCENT);
        content.addView(tv);
        View line = new View(ctx);
        line.setBackgroundColor(0xFF2A3442);
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.leftMargin = Ui.dp(ctx, 6);
        lp.rightMargin = Ui.dp(ctx, 6);
        lp.bottomMargin = Ui.dp(ctx, 4);
        content.addView(line, lp);
    }

    private void addSection(String text) {
        TextView t = Ui.tv(ctx, text.toUpperCase(Locale.getDefault()), 12, Ui.MUTED, true);
        t.setLetterSpacing(0.08f);
        t.setPadding(Ui.dp(ctx, 6), Ui.dp(ctx, 14), Ui.dp(ctx, 6), Ui.dp(ctx, 4));
        content.addView(t);
    }

    private void addHint(String text) {
        TextView t = Ui.tv(ctx, text, 14, Ui.MUTED, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 50), Ui.dp(ctx, 16), Ui.dp(ctx, 16));
        content.addView(t);
    }

    private void addEditHeader(String tipText, String configKey) {
        TextView tip = Ui.tv(ctx, tipText, 12, Ui.MUTED, false);
        tip.setPadding(Ui.dp(ctx, 6), Ui.dp(ctx, 4), Ui.dp(ctx, 6), Ui.dp(ctx, 2));
        content.addView(tip);
        TextView reset = Ui.tv(ctx, "Сбросить сетку к стандартной", 13, Ui.ACCENT, true);
        reset.setPadding(Ui.dp(ctx, 6), Ui.dp(ctx, 8), Ui.dp(ctx, 6), Ui.dp(ctx, 4));
        reset.setOnClickListener(v -> {
            settings.saveGridConfig(configKey, null);
            refresh(false);
        });
        content.addView(reset);
    }

    private void addEditAddButton(final List<Entry> entries, final String configKey, final int tabType) {
        TextView btn = Ui.tv(ctx, "＋  Добавить плитку", 14, Ui.ACCENT, true);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 14), Ui.dp(ctx, 12), Ui.dp(ctx, 14));
        btn.setBackground(Ui.bgStroke(Ui.CARD, Ui.ACCENT, 14, 1, ctx));
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(ctx, 6);
        lp.rightMargin = Ui.dp(ctx, 6);
        lp.topMargin = Ui.dp(ctx, 10);
        btn.setOnClickListener(v -> {
            List<Tile.Card> cand = (tabType == Tab.DASHBOARD)
                    ? allCardsUniversal()
                    : (currentGridService() != null ? allCards(currentGridService()) : new ArrayList<Tile.Card>());
            pickAndAdd(cand, entries, configKey, tabType);
        });
        content.addView(btn, lp);
    }

    private Model.Service currentGridService() {
        if (currentConfigKey == null || currentTabType != Tab.INSTANCE) return null;
        return client.model.services.get(currentConfigKey);
    }

    // ------------------------------------------------------------------ entries storage

    private List<Entry> loadEntries(String configKey, List<Entry> defaults) {
        String cfg = settings.gridConfig(configKey);
        if (cfg != null) {
            try {
                JSONArray arr = new JSONArray(cfg);
                List<Entry> out = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    Object o = arr.opt(i);
                    Entry e = new Entry();
                    if (o instanceof String) {
                        e.key = (String) o;
                    } else if (o instanceof JSONObject) {
                        JSONObject jo = (JSONObject) o;
                        e.key = jo.optString("k", "");
                        e.w = Math.max(1, Math.min(cols, jo.optInt("w", 1)));
                        e.h = Math.max(1, Math.min(3, jo.optInt("h", 1)));
                        e.group = jo.optString("g", "");
                        JSONArray pa = jo.optJSONArray("p");
                        if (pa != null) for (int k = 0; k < pa.length(); k++) {
                            String xv = pa.optString(k, "");
                            if (!xv.isEmpty()) e.ex.add(xv);
                        }
                        e.rangeIdx = jo.has("r") ? jo.optInt("r", -1) : -1;
                        JSONArray sn = jo.optJSONArray("sn");
                        if (sn != null) {
                            e.seriesNames = new ArrayList<>();
                            for (int k = 0; k < sn.length(); k++) e.seriesNames.add(sn.optString(k, ""));
                        }
                    } else continue;
                    if (e.key == null || e.key.isEmpty() || "null".equals(e.key)) continue;
                    Tile.Card c = Tile.resolve(client.model, e.key);
                    if (c == null || !c.valid()) continue;
                    String ttl = (o instanceof JSONObject) ? ((JSONObject) o).optString("t", "") : "";
                    if (!ttl.isEmpty()) c.titleOverride = ttl;
                    if (c.chartOnly && e.rangeIdx >= 0 && e.rangeIdx < RANGES.length) c.chartDefaultRange = e.rangeIdx;
                    if (c.chartSeries != null && e.seriesNames != null) {
                        for (int k = 0; k < c.chartSeries.size() && k < e.seriesNames.size(); k++) {
                            String nm = e.seriesNames.get(k);
                            if (nm != null && !nm.isEmpty()) c.chartSeries.get(k).title = nm;
                        }
                    }
                    if (c.chartSeries != null && (e.seriesNames == null || e.seriesNames.isEmpty())) {
                        e.seriesNames = new ArrayList<>();
                        for (Tile.ChartSeries cs : c.chartSeries) e.seriesNames.add(cs.title == null ? "" : cs.title);
                    }
                    if (c.chartOnly && e.rangeIdx < 0 && c.chartDefaultRange >= 0) e.rangeIdx = c.chartDefaultRange;
                    if (c.chartOnly) { e.w = cols; if (e.h < 2) e.h = 2; }
                    if (c.deviceGroup) {
                        Model.Service sv = client.model.services.get(c.serviceKey);
                        List<String> all = sv != null ? deviceAllProps(sv, c.dev) : new ArrayList<String>();
                        List<String> inc;
                        if (!e.ex.isEmpty()) {
                            inc = new ArrayList<>();
                            for (String gp : all) if (e.ex.contains(gp)) inc.add(gp);
                        } else {
                            inc = sv != null ? deviceDefaultProps(sv, c.dev) : new ArrayList<String>();
                        }
                        c.groupProps = inc;
                        int need = groupHeightFor(inc.size());
                        if (e.h < need) e.h = need;
                        if (e.w < 1) e.w = 1;
                    }
                    e.card = c;
                    out.add(e);
                }
                return out;
            } catch (Exception ignored) { }
        }
        return new ArrayList<>(defaults);
    }

    private void saveEntries(String configKey, List<Entry> entries) {
        JSONArray arr = new JSONArray();
        for (Entry e : entries) {
            try {
                JSONObject o = new JSONObject();
                o.put("k", e.key);
                o.put("w", e.w);
                o.put("h", e.h);
                o.put("g", e.group == null ? "" : e.group);
                if (e.card != null && e.card.titleOverride != null && !e.card.titleOverride.isEmpty())
                    o.put("t", e.card.titleOverride);
                if (e.card != null && e.card.deviceGroup && e.card.groupProps != null)
                    o.put("p", new JSONArray(e.card.groupProps));
                if (e.card != null && e.card.chartOnly) {
                    int r = e.rangeIdx >= 0 ? e.rangeIdx : e.card.chartDefaultRange;
                    if (r >= 0) o.put("r", r);
                }
                if (e.card != null && e.card.chartSeries != null) {
                    JSONArray sn = new JSONArray();
                    for (Tile.ChartSeries cs : e.card.chartSeries) sn.put(cs.title == null ? "" : cs.title);
                    o.put("sn", sn);
                }
                arr.put(o);
            } catch (Exception ignored) { }
        }
        settings.saveGridConfig(configKey, arr.toString());
    }

    private Entry entryOf(Tile.Card c) {
        Entry e = new Entry();
        e.key = c.key;
        e.card = c;
        if (c != null && c.chartOnly) {
            if (c.chartDefaultRange >= 0) e.rangeIdx = c.chartDefaultRange;
            if (c.chartSeries != null) {
                e.seriesNames = new ArrayList<>();
                for (Tile.ChartSeries cs : c.chartSeries) e.seriesNames.add(cs.title == null ? "" : cs.title);
            }
        }
        if (c != null && c.cameraOnly) {
            e.w = cols;
            e.h = 2;
        }
        if (c != null && c.deviceGroup) {
            int n = c.groupProps == null ? 0 : c.groupProps.size();
            e.h = groupHeightFor(n);
            e.w = Math.min(2, Math.max(1, cols));
        }
        return e;
    }

    /** Разложить записи по группам и нарисовать сетками. */
    private void renderEntries(List<Entry> entries, boolean showGroupHeaders) {
        int i = 0;
        int n = entries.size();
        while (i < n) {
            String g = entries.get(i).group == null ? "" : entries.get(i).group;
            int start = i;
            while (i < n && g.equals(entries.get(i).group == null ? "" : entries.get(i).group)) i++;
            int end = i;
            List<Entry> seg = entries.subList(start, end);
            if (showGroupHeaders && !g.isEmpty()) addSection(g);
            TileGrid grid = new TileGrid(ctx);
            grid.setCols(cols);
            List<TileGrid.Item> items = new ArrayList<>();
            for (Entry e : seg) {
                if (e.card != null && e.card.deviceGroup) {
                    Model.Service gsv = client.model.services.get(e.card.serviceKey);
                    e.card.allProps = gsv != null ? deviceAllProps(gsv, e.card.dev) : e.card.groupProps;
                    e.card.expanded = groupExpanded.contains(e.key);
                }
                View v = Tile.build(ctx, client, e.card, editMode, this);
                TileGrid.Item it = new TileGrid.Item();
                it.card = e.card;
                it.view = v;
                it.spanX = e.w;
                it.spanY = e.h;
                if (e.card != null && e.card.deviceGroup && e.card.expanded && !editMode
                        && e.card.allProps != null && !e.card.allProps.isEmpty()) {
                    it.spanX = cols;
                    it.spanY = groupHeightFor(e.card.allProps.size(), 14);
                }
                if (editMode) attachDrag(grid, v, start);
                items.add(it);
            }
            grid.setItems(items);
            content.addView(grid, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void attachDrag(final TileGrid grid, View v, final int startOffset) {
        v.setOnDragListener((view, event) -> {
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    return true;
                case DragEvent.ACTION_DRAG_ENTERED:
                    view.setAlpha(0.5f);
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                    view.setAlpha(1f);
                    return true;
                case DragEvent.ACTION_DRAG_ENDED:
                    view.setAlpha(1f);
                    return true;
                case DragEvent.ACTION_DROP: {
                    Object local = event.getLocalState();
                    String key = local instanceof String ? (String) local : null;
                    if (key == null || currentGrid == null) return false;
                    int[] vl = new int[2];
                    view.getLocationInWindow(vl);
                    int[] gl = new int[2];
                    grid.getLocationInWindow(gl);
                    int gx = (int) (vl[0] + event.getX() - gl[0]);
                    int gy = (int) (vl[1] + event.getY() - gl[1]);
                    int idx = grid.indexAt(gx, gy);
                    if (idx >= 0) moveEntry(key, startOffset + idx);
                    return true;
                }
                default:
                    return true;
            }
        });
    }

    private void moveEntry(String key, int targetIndex) {
        List<Entry> entries = currentGrid;
        if (entries == null || currentConfigKey == null) return;
        int from = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).key.equals(key)) { from = i; break; }
        }
        if (from < 0) return;
        int target = targetIndex;
        if (target >= entries.size()) target = entries.size() - 1;
        if (target < 0) target = 0;
        if (target == from) return;
        Entry e = entries.remove(from);
        if (from < target) target--;
        if (target < 0) target = 0;
        if (target > entries.size()) target = entries.size();
        entries.add(target, e);
        saveEntries(currentConfigKey, entries);
        refresh(false);
    }

    // ------------------------------------------------------------------ dashboard tab

    private void buildDashboard(Tab t) {
        buildingPageKey = t.key;
        currentConfigKey = "dash:" + t.title;
        List<Entry> defaults = entriesFromDashboard(t.dashboard);
        List<Entry> entries = loadEntries(currentConfigKey, defaults);
        if (settings.gridConfig(currentConfigKey) != null) {
            boolean changed = migrateDashboardEntries(entries, defaults);
            if (settings.gridVersion(currentConfigKey) < 2) {
                // v2: плитки-графики дашборда стали выше (3 клетки) — поднимаем сохранённые высотой 2
                for (Entry e : entries) {
                    if (e.card != null && e.card.chartOnly && e.h < 3) {
                        e.h = 3;
                        changed = true;
                    }
                }
                settings.saveGridVersion(currentConfigKey, 2);
            }
            if (addMissingCameraEntries(entries, defaults)) changed = true;
            if (changed) saveEntries(currentConfigKey, entries);
        }
        currentGrid = entries;
        if (editMode) {
            addEditHeader("Правка дашборда: долгое нажатие — перетащить, тап — размер, ✕ — убрать, «＋ Добавить плитку» — добавить датчик или график из recorder.", currentConfigKey);
        }
        if (entries.isEmpty()) {
            addHint("На этом дашборде нет плиток." + (editMode ? "" : " Нажмите ✎ вверху, чтобы добавить плитки и графики из recorder."));
        } else {
            renderEntries(entries, true);
        }
        if (editMode) addEditAddButton(entries, currentConfigKey, Tab.DASHBOARD);
    }

    /**
     * Переносит сохранённую раскладку дашборда на новую модель графиков: одиночные chart-плитки,
     * которые в блоке с chart: combined/overlay собираются в один мульти-график, заменяются
     * одной мульти-записью; одиночным графикам подставляется диапазон по умолчанию от блока.
     */
    private boolean migrateDashboardEntries(List<Entry> entries, List<Entry> defaults) {
        boolean changed = false;
        for (Entry de : defaults) {
            if (de.card == null || de.card.chartSeries == null || de.card.chartSeries.size() < 2) continue;
            boolean has = false;
            for (Entry e : entries) if (de.key.equals(e.key)) { has = true; break; }
            if (has) continue;
            String g = de.group == null ? "" : de.group;
            Set<String> want = new HashSet<>();
            for (Tile.ChartSeries cs : de.card.chartSeries) want.add("chart:" + cs.endpoint + "|" + cs.property);
            int insertAt = -1;
            List<Entry> drop = new ArrayList<>();
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                String eg = e.group == null ? "" : e.group;
                if (!eg.equals(g) || !want.contains(e.key)) continue;
                if (insertAt < 0) insertAt = i;
                drop.add(e);
            }
            if (drop.isEmpty()) continue;
            entries.removeAll(drop);
            if (insertAt > entries.size()) insertAt = entries.size();
            entries.add(insertAt, de);
            changed = true;
        }
        Map<String, Integer> defRange = new HashMap<>();
        for (Entry de : defaults) {
            if (de.card != null && de.card.chartOnly && de.card.chartSeries == null && de.card.chartDefaultRange >= 0) {
                defRange.put(de.key, de.card.chartDefaultRange);
            }
        }
        for (Entry e : entries) {
            if (e.card != null && e.card.chartOnly && e.card.chartSeries == null && e.card.chartDefaultRange < 0
                    && defRange.containsKey(e.key)) {
                e.card.chartDefaultRange = defRange.get(e.key);
                e.rangeIdx = e.card.chartDefaultRange;
                changed = true;
            }
        }
        return changed;
    }

    private List<Entry> entriesFromDashboard(JSONObject d) {
        List<Entry> out = new ArrayList<>();
        if (d == null) return out;
        JSONArray blocks = d.optJSONArray("blocks");
        if (blocks == null) return out;
        for (int bi = 0; bi < blocks.length(); bi++) {
            JSONObject b = blocks.optJSONObject(bi);
            if (b == null) continue;
            String group = b.optString("name", "");
            String chartMode = b.optString("chart", "default");
            boolean combine = "combined".equals(chartMode) || "overlay".equals(chartMode);
            boolean overlay = "overlay".equals(chartMode);
            int rangeIdx = intervalIndex(b.optString("interval", "24h"));
            int chartH = "small".equals(b.optString("height", "normal")) ? 2 : 3;
            String camSize = b.optString("camera", "full");
            JSONArray items = b.optJSONArray("items");
            if (items == null) continue;
            List<Tile.ChartSeries> pending = new ArrayList<>();
            for (int ii = 0; ii < items.length(); ii++) {
                JSONObject it = items.optJSONObject(ii);
                if (it == null) continue;
                if (it.optBoolean("break", false)) {
                    flushChartSeries(out, pending, overlay, rangeIdx, chartH, group);
                    continue;
                }
                String camId = it.has("camera") ? it.optString("camera", "") : "";
                if (!camId.isEmpty()) {
                    // камера (сервис camera): плитка с живым кадром; размер — от block.camera
                    flushChartSeries(out, pending, overlay, rangeIdx, chartH, group);
                    String camName = it.optString("name", "");
                    Tile.Card cc = Tile.cameraCard(camId, camName.isEmpty() ? null : camName);
                    Entry ce = entryOf(cc);
                    ce.group = group;
                    if ("large".equals(camSize)) { ce.w = Math.min(2, cols); ce.h = 2; }
                    else if ("small".equals(camSize)) { ce.w = 1; ce.h = 1; }
                    else { ce.w = cols; ce.h = 2; }
                    out.add(ce);
                    continue;
                }
                String endpoint = it.optString("endpoint", "");
                String name = it.optString("name", "");
                String expose = it.has("expose") ? it.optString("expose", "") : "";
                String property = it.has("property") ? it.optString("property", "") : "";
                if (expose.isEmpty() && !property.isEmpty()) {
                    if (!combine) {
                        // default: каждый график — отдельной плиткой
                        Tile.Card c = Tile.chartCard(client.model, endpoint, property, name.isEmpty() ? null : name);
                        c.chartDefaultRange = rangeIdx;
                        if (c.valid()) {
                            Entry e = entryOf(c);
                            e.group = group;
                            e.w = cols;
                            e.h = chartH;
                            out.add(e);
                        }
                    } else {
                        // combined/overlay: подряд идущие серии — в один график
                        Tile.ChartSeries cs = new Tile.ChartSeries();
                        cs.endpoint = endpoint;
                        cs.property = property;
                        cs.title = name;
                        pending.add(cs);
                    }
                    continue;
                }
                flushChartSeries(out, pending, overlay, rangeIdx, chartH, group);
                if (!expose.isEmpty()) {
                    Model.Device dev = client.model.findDeviceByEndpoint(endpoint);
                    if (dev != null) {
                        Model.Service s = client.model.serviceOf(dev);
                        String[] p = endpoint.split("/");
                        String epId = p.length >= 3 ? p[2] : "common";
                        Model.DeviceEndpoint ep = dev.find(epId);
                        if (ep == null) ep = dev.endpoint(epId);
                        List<String> props = Model.exposeProperties(expose, ep.options);
                        String prop = props.isEmpty() ? expose : props.get(0);
                        Tile.Card c = Tile.of(client.model, s, dev, epId, expose, prop, name.isEmpty() ? null : name);
                        if (c != null && c.valid()) {
                            Entry e = entryOf(c);
                            e.group = group;
                            out.add(e);
                        }
                    }
                }
            }
            flushChartSeries(out, pending, overlay, rangeIdx, chartH, group);
        }
        return out;
    }

    /**
     * В уже сохранённую раскладку дашборда добавляет плитки камер, которых там ещё нет
     * (они появились в HOMEd позже, а раскладка сохранялась и раньше). Ставит в конец своей группы.
     */
    private boolean addMissingCameraEntries(List<Entry> entries, List<Entry> defaults) {
        boolean changed = false;
        for (Entry de : defaults) {
            if (de.card == null || !de.card.cameraOnly) continue;
            boolean has = false;
            for (Entry e : entries) if (de.key.equals(e.key)) { has = true; break; }
            if (has) continue;
            String g = de.group == null ? "" : de.group;
            int at = -1;
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                String eg = e.group == null ? "" : e.group;
                if (eg.equals(g)) at = i;
            }
            if (at < 0) entries.add(de);
            else entries.add(at + 1, de);
            changed = true;
        }
        return changed;
    }

    /** Собирает накопленные серии блока в запись (одна серия — обычный график, несколько — мульти-график). */
    private void flushChartSeries(List<Entry> out, List<Tile.ChartSeries> pending, boolean overlay,
                                  int rangeIdx, int chartH, String group) {
        if (pending.isEmpty()) return;
        if (pending.size() == 1) {
            Tile.ChartSeries s = pending.get(0);
            String ttl = s.title == null || s.title.isEmpty() ? null : s.title;
            Tile.Card c = Tile.chartCard(client.model, s.endpoint, s.property, ttl);
            c.chartDefaultRange = rangeIdx;
            if (c.valid()) {
                Entry e = entryOf(c);
                e.group = group;
                e.w = cols;
                e.h = chartH;
                out.add(e);
            }
        } else {
            Tile.Card c = Tile.chartGroupCard(client.model, pending, overlay, rangeIdx, null);
            if (c.valid()) {
                Entry e = entryOf(c);
                e.group = group;
                e.w = cols;
                e.h = chartH;
                out.add(e);
            }
        }
        pending.clear();
    }

    // ------------------------------------------------------------------ instance tab

    private void buildInstance(Tab t) {
        Model.Service s = client.model.services.get(t.serviceKey);
        if (s == null) { addHint("Сервис недоступен."); return; }
        currentConfigKey = s.key;

        String cfg = settings.gridConfig(s.key);
        List<Entry> entries;
        if (cfg != null) {
            entries = loadEntries(s.key, new ArrayList<Entry>());
        } else {
            entries = new ArrayList<>();
            for (Tile.Card c : defaultCards(s)) entries.add(entryOf(c));
        }
        // разделяем датчики и управление (порядок внутри групп сохраняется)
        List<Entry> sensors = new ArrayList<>();
        List<Entry> controls = new ArrayList<>();
        for (Entry e : entries) {
            boolean sensor = Tile.kind(e.card) == Tile.KIND_SENSOR
                    || (e.card != null && e.card.deviceGroup);
            e.group = sensor ? "Датчики" : "Управление";
            if (sensor) sensors.add(e); else controls.add(e);
        }
        entries = new ArrayList<>();
        entries.addAll(sensors);
        entries.addAll(controls);
        currentGrid = entries;

        if (editMode) {
            addEditHeader("Правка: долгое нажатие — перетащить, тап — размер, ✕ — убрать, «＋ Добавить плитку» — добавить.", s.key);
        }
        if (entries.isEmpty()) {
            addHint("Плиток нет. Нажмите ✎ вверху, чтобы выбрать устройства для этой вкладки.");
        } else {
            renderEntries(entries, true);
        }
        if (editMode) addEditAddButton(entries, s.key, Tab.INSTANCE);
    }

    /** Все сущности устройства: ["epId|property", ...] (в порядке обхода expose'ов). */
    private List<String> deviceAllProps(Model.Service s, Model.Device d) {
        List<String> out = new ArrayList<>();
        if (d == null) return out;
        Set<String> seen = new HashSet<>();
        List<Model.DeviceEndpoint> eps = new ArrayList<>(d.endpoints.values());
        for (Model.DeviceEndpoint ep : eps) {
            for (String expose : ep.exposes) {
                String mn = Model.metaName(expose);
                switch (mn) {
                    case "switch":
                    case "lock":
                    case "media": {
                        addGp(out, seen, ep.id, "status");
                        break;
                    }
                    case "light": {
                        addGp(out, seen, ep.id, "status");
                        Object ctrls = ep.options.opt("light" + (Model.metaId(expose) != null ? "_" + Model.metaId(expose) : ""));
                        if (ctrls instanceof JSONArray) {
                            JSONArray arr = (JSONArray) ctrls;
                            for (int k = 0; k < arr.length(); k++) {
                                String ctl = arr.optString(k, "");
                                if (!"level".equals(ctl) && !"colorTemperature".equals(ctl)) continue;
                                String propId = ctl + (Model.metaId(expose) != null ? "_" + Model.metaId(expose) : "");
                                addGp(out, seen, ep.id, propId);
                            }
                        }
                        break;
                    }
                    case "cover":
                        addGp(out, seen, ep.id, "cover");
                        addGp(out, seen, ep.id, "position");
                        break;
                    default: {
                        List<String> props = Model.exposeProperties(expose, ep.options);
                        for (String p : props) {
                            if (p == null || p.isEmpty()) continue;
                            addGp(out, seen, ep.id, p);
                        }
                        break;
                    }
                }
            }
        }
        return out;
    }

    /** Важные по умолчанию сущности (остальные — через «Сущности плитки…»). */
    private static final Set<String> IMPORTANT_PROPS = new HashSet<>();
    static {
        Collections.addAll(IMPORTANT_PROPS, "status", "temperature", "humidity", "battery", "power", "voltage", "current",
                "energy", "illuminance", "occupancy", "motionStatus", "motion", "contact", "waterLeak", "smoke",
                "co2", "pressure", "action", "vibration", "level", "position", "colorTemperature", "color", "cover",
                "running", "targetTemperature", "systemMode", "operationMode", "fanMode");
    }

    private List<String> deviceDefaultProps(Model.Service s, Model.Device d) {
        List<String> all = deviceAllProps(s, d);
        List<String> imp = new ArrayList<>();
        for (String gp : all) {
            int bar = gp.indexOf('|');
            String prop = bar > 0 ? gp.substring(bar + 1) : gp;
            if (IMPORTANT_PROPS.contains(Model.metaName(prop))) imp.add(gp);
        }
        return imp.isEmpty() ? all : imp;
    }

    private static void addGp(List<String> out, Set<String> seen, String epId, String prop) {
        String gp = epId + "|" + prop;
        if (seen.add(gp)) out.add(gp);
    }

    /** Оценка высоты плитки-устройства (в клетках) по числу строк. */
    static int groupHeightFor(int n) {
        return groupHeightFor(n, 8);
    }

    static int groupHeightFor(int n, int max) {
        int h = (int) Math.ceil((n * 48 + 46) / 96.0);
        return Math.max(2, Math.min(max, h));
    }

    /** Одна сущность устройства → обычная плитка (как раньше). */
    private Tile.Card cardFromGp(Model.Service s, Model.Device d, String gp) {
        int bar = gp.indexOf('|');
        String epId = gp.substring(0, bar), prop = gp.substring(bar + 1);
        Model.DeviceEndpoint ep = d.find(epId);
        if (ep == null) ep = d.endpoint(epId);
        String expose = Model.exposeFor(ep, prop);
        return Tile.of(client.model, s, d, epId, expose, prop, null);
    }

    private List<Tile.Card> defaultCards(Model.Service s) {
        List<Tile.Card> out = new ArrayList<>();
        List<Model.Device> devs = new ArrayList<>(s.devices.values());
        Collections.sort(devs, (a, b) -> collator.compare(a.name, b.name));
        for (Model.Device d : devs) {
            if (!Model.hasExposes(d)) continue;
            List<String> props = deviceDefaultProps(s, d);
            if (props.isEmpty()) continue;
            if (props.size() == 1) out.add(cardFromGp(s, d, props.get(0)));
            else out.add(Tile.ofGroup(client.model, s, d, props));
        }
        return out;
    }

    private static final Set<String> PRIMARY = new HashSet<>();
    static {
        Collections.addAll(PRIMARY, "temperature", "humidity", "battery", "occupancy", "motionStatus", "contact",
                "waterLeak", "illuminance", "action", "pressure", "co2", "smoke", "vibration", "level", "position",
                "colorTemperature", "running", "targetTemperature", "systemMode");
    }

    private boolean isPrimaryProperty(String property, Model.DeviceEndpoint ep) {
        String mn = Model.metaName(property);
        if (PRIMARY.contains(mn)) return true;
        JSONObject opt = Model.optionFor(ep, property);
        String otype = opt != null ? opt.optString("type", "") : "";
        return "binary".equals(otype);
    }

    /** Все свойства всех устройств инстанса + recorder-графики этого инстанса. */
    private List<Tile.Card> allCards(Model.Service s) {
        List<Tile.Card> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<Model.Device> devs = new ArrayList<>(s.devices.values());
        Collections.sort(devs, (a, b) -> collator.compare(a.name, b.name));
        for (Model.Device d : devs) {
            if (!Model.hasExposes(d)) continue;
            List<String> defProps = deviceDefaultProps(s, d);
            if (defProps.size() >= 2) {
                Tile.Card g = Tile.ofGroup(client.model, s, d, defProps);
                if (seen.add(g.key)) out.add(g);
            }
            for (Model.DeviceEndpoint ep : d.endpoints.values()) {
                for (String expose : ep.exposes) {
                    List<String> props = Model.exposeProperties(expose, ep.options);
                    if (props.isEmpty()) props.add(expose);
                    for (String prop : props) {
                        Tile.Card c = Tile.of(client.model, s, d, ep.id, expose, prop, null);
                        if (seen.add(c.key)) out.add(c);
                    }
                }
            }
        }
        for (Model.RecorderItem ri : client.model.recorderItems) {
            if (!ri.endpoint.startsWith(s.name + "/")) continue;
            Tile.Card c = Tile.chartCard(client.model, ri.endpoint, ri.property, null);
            if (c.valid() && seen.add(c.key)) out.add(c);
        }
        return out;
    }

    /** Все плитки всех сервисов + все графики recorder (для дашбордов). */
    private List<Tile.Card> allCardsUniversal() {
        List<Tile.Card> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<Model.Service> svcs = new ArrayList<>();
        for (Model.Service s : client.model.serviceList()) {
            if (Model.isDeviceService(s.name) && hasAnyExposedDevice(s)) svcs.add(s);
        }
        Collections.sort(svcs, (a, b) -> a.key.compareToIgnoreCase(b.key));
        for (Model.Service s : svcs) {
            for (Tile.Card c : allCards(s)) {
                if (seen.add(c.key)) out.add(c);
            }
        }
        // камеры (сервис camera) — плитки с живым кадром
        Model.Service cam = client.model.services.get("camera");
        if (cam != null) {
            List<Model.Device> cams = new ArrayList<>(cam.devices.values());
            Collections.sort(cams, (a, b) -> collator.compare(a.name, b.name));
            for (Model.Device d : cams) {
                Tile.Card c = Tile.cameraCard(d.id, d.name);
                if (seen.add(c.key)) out.add(c);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ recorder tab

    private void buildRecorder() {
        Model.Service rec = client.model.services.get("recorder");
        List<Entry> entries = new ArrayList<>();
        for (Model.RecorderItem ri : client.model.recorderItems) {
            Tile.Card c = Tile.chartCard(client.model, ri.endpoint, ri.property, null);
            if (c.valid()) entries.add(entryOf(c));
        }
        if (entries.isEmpty()) {
            addHint(rec != null && rec.online ? "В сервисе recorder пока нет записываемых свойств." : "Сервис recorder недоступен.");
            return;
        }
        addSection("Записываемые графики (" + entries.size() + ")");
        renderEntries(entries, false);
    }

    // ------------------------------------------------------------------ automation tab

    private void buildAutomations(Tab t) {
        Model.Service s = client.model.services.get(t.serviceKey);
        if (s == null) { addHint("Сервис automation недоступен."); return; }
        JSONArray autos = s.automations;
        addSection("Автоматизации (" + (autos == null ? 0 : autos.length()) + ")");
        List<JSONObject> list = new ArrayList<>();
        if (autos != null) {
            for (int i = 0; i < autos.length(); i++) {
                JSONObject a = autos.optJSONObject(i);
                if (a != null) list.add(a);
            }
        }
        Collections.sort(list, (a, b) -> collator.compare(a.optString("name", ""), b.optString("name", "")));
        TileGrid grid = new TileGrid(ctx);
        grid.setCols(cols);
        List<TileGrid.Item> items = new ArrayList<>();
        for (JSONObject a : list) {
            View v = automationTile(s, a);
            TileGrid.Item it = new TileGrid.Item();
            it.view = v;
            items.add(it);
        }
        TextView add = Ui.tv(ctx, "＋  Новая автоматизация", 14, Ui.ACCENT, true);
        add.setGravity(Gravity.CENTER);
        add.setBackground(Ui.bgStroke(Ui.CARD, Ui.ACCENT, 16, 1, ctx));
        add.setOnClickListener(v -> openAutomationTemplates(s));
        TileGrid.Item addIt = new TileGrid.Item();
        addIt.view = add;
        items.add(addIt);
        grid.setItems(items);
        content.addView(grid, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addHint("Нажмите на автоматизацию: запуск, вкл/выкл, редактирование, удаление.");
    }

    private View automationTile(final Model.Service s, final JSONObject a) {
        boolean active = a.optBoolean("active", false);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(ctx, 12);
        box.setPadding(pad, Ui.dp(ctx, 11), pad, Ui.dp(ctx, 11));
        box.setBackground(active ? Ui.bgStroke(0xFF17332F, 0xFF2F6E64, 16, 1, ctx)
                : Ui.bgStroke(0xFF1B2430, 0xFF2C3A4A, 16, 1, ctx));
        TextView title = Ui.tv(ctx, a.optString("name", "Автоматизация"), 13, 0xFFB9C3D0, false);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(title);
        View sp = new View(ctx);
        box.addView(sp, Ui.lp(1, Ui.dp(ctx, 10)));
        TextView val = Ui.tv(ctx, active ? "Вкл" : "Выкл", 19, active ? Ui.ACCENT : Ui.TEXT, true);
        box.addView(val);
        long lt = a.optLong("lastTriggered", 0);
        if (lt > 0) {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
            TextView sub = Ui.tv(ctx, "сработала " + f.format(new java.util.Date(lt)), 11, Ui.MUTED, false);
            sub.setPadding(0, Ui.dp(ctx, 3), 0, 0);
            box.addView(sub);
        }
        box.setOnClickListener(v -> openAutomationDetail(s, a));
        box.setOnLongClickListener(v -> { openAutomationMenu(s, a); return true; });
        return box;
    }

    private void openAutomationMenu(final Model.Service s, final JSONObject a) {
        final String name = a.optString("name", "");
        final String[] items = {"▶  Запустить сейчас",
                a.optBoolean("active", false) ? "Выключить автоматизацию" : "Включить автоматизацию",
                "Редактировать", "Редактировать как JSON", "Удалить"};
        new AlertDialog.Builder(ctx)
                .setTitle(name)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: runAutomationNow(s, a); break;
                        case 1: toggleAutomation(s, a); break;
                        case 2: openVisualEditor(s, a); break;
                        case 3: openAutomationEditor(s, a); break;
                        case 4: confirmDeleteAutomation(s, a); break;
                    }
                })
                .show();
    }

    private void toggleAutomation(Model.Service s, JSONObject a) {
        try {
            JSONObject data = new JSONObject(a.toString());
            data.put("active", !a.optBoolean("active", false));
            data.remove("uuid");
            data.remove("lastTriggered");
            JSONObject cmd = new JSONObject();
            cmd.put("action", "updateAutomation");
            cmd.put("automation", a.optString("uuid", ""));
            cmd.put("data", data);
            client.publish("command/" + s.key, cmd);
        } catch (Exception e) {
            Log.d("HOMEd", "toggleAutomation err " + e);
        }
    }

    private void confirmDeleteAutomation(final Model.Service s, final JSONObject a) {
        new AlertDialog.Builder(ctx)
                .setTitle("Удалить автоматизацию?")
                .setMessage(a.optString("name", ""))
                .setPositiveButton("Удалить", (d, w) -> {
                    publishAuto(s, "removeAutomation", "automation", a.optString("uuid", ""));
                    postDelayed(() -> { closeOverlay(); refresh(false); }, 400);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void openAutomationDetail(final Model.Service s, final JSONObject a) {
        closeChart();
        overlay.removeAllViews();
        overlay.setVisibility(VISIBLE);
        automationEditorOpen = true;
        updatePagerInput();
        View v = AutomationEditor.buildDetail(ctx, client, s, a, new AutomationEditor.DetailHost() {
            @Override public void edit() { openVisualEditor(s, a); }
            @Override public void duplicate() {
                try {
                    JSONObject c = new JSONObject(a.toString());
                    c.remove("uuid");
                    c.remove("lastTriggered");
                    c.put("name", a.optString("name", "") + " (копия)");
                    openVisualEditor(s, c);
                } catch (Exception ignored) { }
            }
            @Override public void delete() { confirmDeleteAutomation(s, a); }
            @Override public void toggle() {
                toggleAutomation(s, a);
                postDelayed(() -> { closeOverlay(); refresh(false); }, 500);
            }
            @Override public void run() { runAutomationNow(s, a); }
        }, () -> {
            closeOverlay();
            refresh(false);
        });
        overlay.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void openAutomationTemplates(final Model.Service s) {
        String draft = settings.autoDraft();
        if (draft != null && !draft.isEmpty()) {
            new AlertDialog.Builder(ctx)
                    .setTitle("Найден несохранённый черновик")
                    .setPositiveButton("Восстановить", (d, w) -> {
                        try {
                            JSONObject data = new JSONObject(draft);
                            data.remove("uuid");
                            openVisualEditor(s, data);
                        } catch (Exception e) {
                            settings.clearAutoDraft();
                            chooseTemplate(s);
                        }
                    })
                    .setNeutralButton("Удалить черновик", (d, w) -> { settings.clearAutoDraft(); chooseTemplate(s); })
                    .setNegativeButton("Новая", (d, w) -> chooseTemplate(s))
                    .show();
            return;
        }
        chooseTemplate(s);
    }

    private void chooseTemplate(final Model.Service s) {
        String[] labels = {
                "Кнопка → свет или сцена",
                "Время → включить/выключить",
                "Датчик → действие",
                "Нет движения → выключить",
                "Каждые N минут → действие",
                "Сцена для ручного запуска",
                "Время суток и дни недели → действие",
                "Пустая автоматизация"};
        Dialogs.pick(ctx, "С чего начать?", new ArrayList<>(java.util.Arrays.asList(labels)), new ArrayList<Object>(java.util.Arrays.asList((Object[]) new Integer[]{0, 1, 2, 3, 4, 5, 6, 7})), v -> {
            int idx = (Integer) v;
            try {
                openVisualEditor(s, buildTemplate(idx));
            } catch (Exception ignored) { }
        });
    }

    private JSONObject buildTemplate(int idx) throws Exception {
        JSONObject o = new JSONObject();
        o.put("active", true);
        o.put("log", false);
        o.put("mode", "parallel");
        JSONArray tr = new JSONArray();
        JSONArray cond = new JSONArray();
        JSONArray act = new JSONArray();
        String name;
        switch (idx) {
            case 0: // Кнопка → свет или сцена
                name = "Кнопка → свет";
                tr.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"action\",\"equals\":\"singleClick\"}"));
                act.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"status\",\"value\":\"toggle\"}"));
                break;
            case 1: // Время → включить/выключить
                name = "Расписание вкл/выкл";
                tr.put(new JSONObject("{\"type\":\"time\",\"active\":true,\"time\":\"07:00\",\"name\":\"on\"}"));
                tr.put(new JSONObject("{\"type\":\"time\",\"active\":true,\"time\":\"22:30\",\"name\":\"off\"}"));
                act.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"status\",\"value\":\"on\",\"triggerName\":\"on\"}"));
                act.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"status\",\"value\":\"off\",\"triggerName\":\"off\"}"));
                break;
            case 2: // Датчик → действие
                name = "Датчик → действие";
                tr.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"\",\"above\":0}"));
                act.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"status\",\"value\":\"on\"}"));
                break;
            case 3: // Нет движения → выключить
                name = "Нет движения → выключить";
                tr.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"occupancy\",\"equals\":false,\"hold\":900}"));
                act.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"status\",\"value\":\"off\"}"));
                break;
            case 4: // Каждые N минут
                name = "Каждые 10 минут → действие";
                tr.put(new JSONObject("{\"type\":\"interval\",\"active\":true,\"interval\":600}"));
                act.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"status\",\"value\":\"toggle\"}"));
                break;
            case 5: // Сцена для ручного запуска
                name = "Сцена для ручного запуска";
                tr.put(new JSONObject("{\"type\":\"scene\",\"active\":true,\"scene\":\"\"}"));
                act.put(new JSONObject("{\"type\":\"delay\",\"active\":true,\"delay\":1}"));
                break;
            case 6: // Время суток и дни недели
                name = "Будни: вкл/выкл";
                tr.put(new JSONObject("{\"type\":\"time\",\"active\":true,\"time\":\"08:00\",\"name\":\"on\"}"));
                tr.put(new JSONObject("{\"type\":\"time\",\"active\":true,\"time\":\"20:00\",\"name\":\"off\"}"));
                cond.put(new JSONObject("{\"type\":\"week\",\"days\":[1,2,3,4,5]}"));
                act.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"status\",\"value\":\"on\",\"triggerName\":\"on\"}"));
                act.put(new JSONObject("{\"type\":\"property\",\"active\":true,\"endpoint\":\"\",\"property\":\"status\",\"value\":\"off\",\"triggerName\":\"off\"}"));
                break;
            default:
                name = "Новая автоматизация";
                break;
        }
        o.put("name", name);
        o.put("triggers", tr);
        o.put("conditions", cond);
        o.put("actions", act);
        return o;
    }

    private void publishAuto(Model.Service s, String action, String field, String value) {
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("action", action);
            cmd.put(field, value);
            client.publish("command/" + s.key, cmd);
        } catch (Exception ignored) { }
    }

    private void runAutomationNow(Model.Service s, JSONObject a) {
        String scene = null;
        JSONArray tr = a.optJSONArray("triggers");
        if (tr != null) {
            for (int i = 0; i < tr.length(); i++) {
                JSONObject t = tr.optJSONObject(i);
                if (t != null && "scene".equals(t.optString("type", ""))) {
                    scene = t.optString("scene", "");
                    if (!scene.isEmpty()) break;
                }
            }
        }
        if (scene == null || scene.isEmpty()) {
            new AlertDialog.Builder(ctx).setTitle("Запуск вручную")
                    .setMessage("У этой автоматизации нет триггера типа «Сцена». Добавьте его в редакторе (Триггеры → Добавить → Сцена) — после этого кнопка запуска заработает.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        publishAuto(s, "callScene", "scene", scene);
    }

    private void openVisualEditor(final Model.Service s, final JSONObject a) {
        if (isGuest()) return;
        closeChart();
        overlay.removeAllViews();
        overlay.setVisibility(VISIBLE);
        automationEditorOpen = true;
        updatePagerInput();
        View v = AutomationEditor.build(ctx, client, s, a, () -> {
            closeOverlay();
            refresh(false);
        });
        overlay.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void closeOverlay() {
        automationEditorOpen = false;
        overlay.removeAllViews();
        overlay.setVisibility(GONE);
        updatePagerInput();
    }

    private void openAutomationEditor(final Model.Service s, final JSONObject a) {
        final boolean isNew = (a == null);
        JSONObject data;
        try {
            if (isNew) {
                data = new JSONObject();
                data.put("name", "Новая автоматизация");
                data.put("active", true);
                data.put("log", false);
                data.put("mode", "parallel");
                JSONArray tr = new JSONArray();
                tr.put(new JSONObject("{\"type\":\"time\",\"time\":\"12:00\"}"));
                data.put("triggers", tr);
                data.put("conditions", new JSONArray());
                data.put("actions", new JSONArray());
            } else {
                data = new JSONObject(a.toString());
                data.remove("uuid");
                data.remove("lastTriggered");
            }
        } catch (Exception e) {
            data = new JSONObject();
        }

        EditText ed = new EditText(ctx);
        ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ed.setTextColor(Ui.TEXT);
        ed.setHintTextColor(Ui.MUTED);
        ed.setTextSize(12);
        ed.setTypeface(Typeface.MONOSPACE);
        String pretty;
        try { pretty = data.toString(2); } catch (Exception e) { pretty = data.toString(); }
        ed.setText(pretty);
        ed.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 10), Ui.dp(ctx, 10), Ui.dp(ctx, 10));
        ed.setBackground(Ui.bgStroke(Ui.FIELD, 0xFF2C3542, 10, 1, ctx));
        ScrollView sv = new ScrollView(ctx);
        sv.addView(ed);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 6), Ui.dp(ctx, 14), 0);
        TextView hint = Ui.tv(ctx, "JSON автоматизации HOMEd: name, active, mode, triggers[], conditions[], actions[].\n"
                + "Типы триггеров: property, time, interval, state, mqtt, scene, startup, telegram.\n"
                + "Типы действий: property, state, scene, mqtt, delay, telegram, shell, condition, loop, exit.", 11, Ui.MUTED, false);
        box.addView(hint);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(ctx, 360));
        sp.topMargin = Ui.dp(ctx, 8);
        box.addView(sv, sp);

        new AlertDialog.Builder(ctx)
                .setTitle(isNew ? "Новая автоматизация" : "Автоматизация: " + a.optString("name", ""))
                .setView(box)
                .setPositiveButton("Сохранить", (d, w) -> {
                    String text = ed.getText().toString();
                    try {
                        JSONObject parsed = new JSONObject(text);
                        JSONObject cmd = new JSONObject();
                        cmd.put("action", "updateAutomation");
                        cmd.put("automation", isNew ? "" : a.optString("uuid", ""));
                        cmd.put("data", parsed);
                        client.publish("command/" + s.key, cmd);
                        postDelayed(() -> refresh(false), 400);
                    } catch (Exception e) {
                        new AlertDialog.Builder(ctx).setTitle("Ошибка JSON")
                                .setMessage(e.getMessage()).setPositiveButton("OK", null).show();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ------------------------------------------------------------------ add picker (с поиском)

    private void pickAndAdd(List<Tile.Card> all, final List<Entry> current, final String configKey, final int tabType) {
        Set<String> have = new HashSet<>();
        for (Entry e : current) have.add(e.key);

        final List<Tile.Card> cand = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        for (Tile.Card c : all) {
            if (have.contains(c.key)) continue;
            cand.add(c);
            String v = Tile.valueText(c, client.model);
            String nm = (c.chartOnly ? "График · " : (c.deviceGroup ? "Устройство · " : "")) + Tile.title(c, client.model);
            labels.add(nm + (v.isEmpty() || v.equals("—") ? "" : "  ·  " + v));
        }
        if (cand.isEmpty()) {
            new AlertDialog.Builder(ctx).setTitle("Добавить плитку")
                    .setMessage("Все доступные плитки уже добавлены.")
                    .setPositiveButton("OK", null).show();
            return;
        }

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 4), Ui.dp(ctx, 16), 0);
        EditText search = new EditText(ctx);
        search.setHint("Поиск по названию…");
        search.setHintTextColor(Ui.MUTED);
        search.setTextColor(Ui.TEXT);
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
        search.setBackground(Ui.bgStroke(Ui.FIELD, 0xFF2C3542, 10, 1, ctx));
        box.addView(search);

        ScrollView sv = new ScrollView(ctx);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        final List<LinearLayout> rows = new ArrayList<>();
        final List<CheckBox> boxes = new ArrayList<>();
        final List<String> haystack = new ArrayList<>();
        for (int i = 0; i < cand.size(); i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6));
            CheckBox cb = new CheckBox(ctx);
            cb.setChecked(false);
            row.addView(cb);
            TextView lbl = Ui.tv(ctx, labels.get(i), 14, Ui.TEXT, false);
            row.addView(lbl, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(v -> cb.setChecked(!cb.isChecked()));
            rows.add(row);
            boxes.add(cb);
            haystack.add(labels.get(i).toLowerCase(Locale.getDefault()));
            list.addView(row);
        }
        sv.addView(list);
        LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(ctx, 360));
        slp.topMargin = Ui.dp(ctx, 8);
        box.addView(sv, slp);

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString().trim().toLowerCase(Locale.getDefault());
                if (q.isEmpty()) q = "";
                for (int i = 0; i < rows.size(); i++) {
                    rows.get(i).setVisibility(q.isEmpty() || haystack.get(i).contains(q) ? VISIBLE : GONE);
                }
            }
        });

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("Добавить плитку (" + cand.size() + ")");
        b.setView(box);
        b.setPositiveButton("Добавить", (d, w) -> {
            List<Entry> updated = new ArrayList<>(current);
            String defaultGroup = "";
            if (!current.isEmpty()) {
                for (int i = current.size() - 1; i >= 0; i--) {
                    if (current.get(i).group != null && !current.get(i).group.isEmpty()) { defaultGroup = current.get(i).group; break; }
                }
            }
            if (defaultGroup.isEmpty() && tabType == Tab.DASHBOARD) defaultGroup = "Добавлено";
            for (int i = 0; i < cand.size(); i++) {
                if (!boxes.get(i).isChecked()) continue;
                Tile.Card c = cand.get(i);
                Entry e = entryOf(c);
                if (c.chartOnly) { e.w = cols; e.h = 2; }
                if (c.cameraOnly) { e.w = cols; e.h = 2; }
                if (tabType == Tab.INSTANCE) e.group = Tile.kind(c) == Tile.KIND_SENSOR ? "Датчики" : "Управление";
                else e.group = defaultGroup;
                // при добавлении в инстанс держим порядок групп
                if (tabType == Tab.INSTANCE && !"Управление".equals(e.group)) {
                    int pos = 0;
                    for (int k = 0; k < updated.size(); k++) if ("Датчики".equals(updated.get(k).group)) pos = k + 1;
                    updated.add(pos, e);
                } else {
                    updated.add(e);
                }
            }
            if (tabType == Tab.INSTANCE && !updated.isEmpty() && "Датчики".equals(updated.get(0).group)) {
                // пересортировать: датчики, затем управление (порядок сохраняем)
                // оставляем как есть: записи уже в правильном порядке
            }
            saveEntries(configKey, updated);
            refresh(false);
        });
        b.setNegativeButton("Отмена", null);
        b.show();
    }

    // ------------------------------------------------------------------ Tile.Callbacks

    @Override
    public void openDetails(Tile.Card c) {
        if (c != null && c.dev != null) Tile.showDetails(ctx, client, c.dev);
    }

    @Override
    public void removeCard(Tile.Card c) {
        if (currentGrid == null || currentConfigKey == null || c == null) return;
        List<Entry> updated = new ArrayList<>();
        for (Entry e : currentGrid) if (!e.key.equals(c.key)) updated.add(e);
        saveEntries(currentConfigKey, updated);
        refresh(false);
    }

    @Override
    public void toggleGroup(Tile.Card c) {
        if (c == null) return;
        if (groupExpanded.contains(c.key)) groupExpanded.remove(c.key);
        else groupExpanded.add(c.key);
        refresh(true);
    }

    @Override
    public void resizeCard(Tile.Card c) {
        if (currentGrid == null || currentConfigKey == null || c == null) return;
        Entry target = null;
        for (Entry e : currentGrid) if (e.key.equals(c.key)) { target = e; break; }
        if (target == null) return;
        final int[] sel = {target.w, target.h};
        final boolean groupTile = target.card != null && target.card.deviceGroup;
        final int maxH = groupTile ? 8 : ((target.card != null && (target.card.chartOnly || target.card.cameraOnly)) ? 3 : 2);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 12), Ui.dp(ctx, 20), Ui.dp(ctx, 4));

        box.addView(Ui.tv(ctx, "Ширина (клеток)", 12, Ui.MUTED, false));
        LinearLayout wr = new LinearLayout(ctx);
        wr.setOrientation(LinearLayout.HORIZONTAL);
        wr.setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 4));
        final TextView[] wchips = new TextView[cols];
        for (int i = 1; i <= cols; i++) {
            final int val = i;
            TextView chip = sizeChip(String.valueOf(i));
            chip.setOnClickListener(v -> {
                sel[0] = val;
                for (int k = 0; k < cols; k++) styleChip(wchips[k], k + 1 == sel[0]);
            });
            wchips[i - 1] = chip;
            LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(ctx, 42), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(ctx, 6);
            wr.addView(chip, lp);
        }
        box.addView(wr);

        TextView hl = Ui.tv(ctx, "Высота (клеток)", 12, Ui.MUTED, false);
        hl.setPadding(0, Ui.dp(ctx, 10), 0, 0);
        box.addView(hl);
        final TextView[] hchips = new TextView[maxH];
        LinearLayout hr = null;
        for (int i = 1; i <= maxH; i++) {
            if ((i - 1) % 4 == 0) {
                hr = new LinearLayout(ctx);
                hr.setOrientation(LinearLayout.HORIZONTAL);
                hr.setPadding(0, i == 1 ? Ui.dp(ctx, 6) : Ui.dp(ctx, 2), 0, Ui.dp(ctx, 4));
                box.addView(hr);
            }
            final int val = i;
            TextView chip = sizeChip(String.valueOf(i));
            chip.setOnClickListener(v -> {
                sel[1] = val;
                for (int k = 0; k < maxH; k++) styleChip(hchips[k], k + 1 == sel[1]);
            });
            hchips[i - 1] = chip;
            LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(ctx, 42), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(ctx, 6);
            hr.addView(chip, lp);
        }
        for (int k = 0; k < cols; k++) styleChip(wchips[k], k + 1 == sel[0]);
        for (int k = 0; k < maxH; k++) styleChip(hchips[k], k + 1 == sel[1]);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        if (groupTile) {
            final Entry tgt = target;
            int inc = target.card.groupProps != null ? target.card.groupProps.size() : 0;
            TextView ent = Ui.tv(ctx, "Сущности плитки (" + inc + ")…", 13, Ui.ACCENT, true);
            ent.setPadding(0, Ui.dp(ctx, 10), 0, Ui.dp(ctx, 2));
            ent.setOnClickListener(v -> {
                // сначала сохранить размер, потом открыть выбор сущностей
                for (Entry e : currentGrid) if (e.key.equals(tgt.key)) { e.w = sel[0]; e.h = sel[1]; break; }
                saveEntries(currentConfigKey, currentGrid);
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                openEntitiesDialog(tgt);
            });
            box.addView(ent);
        }

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(Tile.title(c, client.model));
        b.setView(box);
        b.setPositiveButton("Применить", (d, w) -> {
            if (currentGrid == null || currentConfigKey == null) return;
            for (Entry e : currentGrid) {
                if (e.key.equals(c.key)) { e.w = sel[0]; e.h = sel[1]; break; }
            }
            saveEntries(currentConfigKey, currentGrid);
            refresh(false);
        });
        b.setNegativeButton("Отмена", null);
        dlgRef[0] = b.show();
    }

    /** Диалог: какие сущности устройства показывать в плитке (исключение лишних). */
    private void openEntitiesDialog(final Entry target) {
        if (target == null || target.card == null || target.card.dev == null) return;
        final Model.Service sv = client.model.services.get(target.card.serviceKey);
        if (sv == null) return;
        final Model.Device d = target.card.dev;
        final List<String> all = deviceAllProps(sv, d);
        if (all.isEmpty()) {
            new AlertDialog.Builder(ctx).setTitle(d.name).setMessage("У устройства нет сущностей для показа.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        final CharSequence[] items = new CharSequence[all.size()];
        final boolean[] checked = new boolean[all.size()];
        for (int i = 0; i < all.size(); i++) {
            String gp = all.get(i);
            String epId = gp.substring(0, gp.indexOf('|'));
            String prop = gp.substring(gp.indexOf('|') + 1);
            Model.DeviceEndpoint ep = d.find(epId);
            if (ep == null) ep = d.endpoint(epId);
            String expose = Model.exposeFor(ep, prop);
            Tile.Card sc = Tile.of(client.model, sv, d, epId, expose, prop, null);
            String ttl = "status".equals(Model.metaName(prop))
                    ? Tile.title(sc, client.model) : Ui.shortName(prop);
            if (ttl.startsWith(d.name)) ttl = ttl.substring(d.name.length()).trim();
            if (ttl.startsWith("·")) ttl = ttl.substring(1).trim();
            if (ttl.isEmpty()) ttl = Ui.prettyName(prop);
            String g = "status".equals(Model.metaName(prop)) ? "" : Ui.glyph(prop);
            items[i] = (g.isEmpty() ? "" : g + " ") + ttl;
            checked[i] = target.card.groupProps == null || target.card.groupProps.contains(gp);
        }
        new AlertDialog.Builder(ctx)
                .setTitle("Сущности: " + d.name)
                .setMultiChoiceItems(items, checked, (dd, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Применить", (dd, w) -> {
                    List<String> inc = new ArrayList<>();
                    for (int i = 0; i < all.size(); i++) if (checked[i]) inc.add(all.get(i));
                    if (inc.isEmpty()) {
                        android.widget.Toast.makeText(ctx, "Выберите хотя бы одну сущность", android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    target.card.groupProps = inc;
                    if (currentGrid != null && currentConfigKey != null) saveEntries(currentConfigKey, currentGrid);
                    refresh(true);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private TextView sizeChip(String label) {
        TextView t = Ui.tv(ctx, label, 14, Ui.MUTED, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(ctx, 6), Ui.dp(ctx, 8), Ui.dp(ctx, 6), Ui.dp(ctx, 8));
        return t;
    }

    private void styleChip(TextView t, boolean sel) {
        t.setTextColor(sel ? Ui.ACCENT : Ui.MUTED);
        t.setBackground(sel ? Ui.bgStroke(Ui.CARD, Ui.ACCENT, 10, 1, ctx) : Ui.bg(Ui.CARD, 10, ctx));
    }

    // ------------------------------------------------------------------ chart

    // ------------------------------------------------------------------ camera

    @Override
    public void bindCameraTile(Tile.Card c, CameraView view) {
        if (c == null || cameraFeed == null) return;
        // плитка камеры: снимок раз в секунду и только когда её вкладка — текущая
        // (в фоне и на соседних кадрах-кэше страниц кадры не запрашиваются)
        final String pageKey = buildingPageKey;
        CameraFeed.Gate gate = pageKey == null ? null : () -> pageKey.equals(currentTabKey);
        cameraFeed.attach(view, c.cameraId, false, 1000, 2, gate);
    }

    @Override
    public void openCamera(Tile.Card c) {
        if (c == null || !c.cameraOnly || cameraFeed == null) return;
        showCameraOverlay(c);
    }

    private CamRtc cameraRtc;
    private Object cameraSession;
    // полноэкранный режим просмотра камеры (без заголовка и системных панелей)
    private boolean camImmersive = false;
    private LinearLayout camCol, camTop;
    private TextView camExitChip;

    /** Остановить живой WebRTC-поток камеры (оверлей закрывается/меняется). */
    private void stopCameraRtc() {
        if (camImmersive) exitCamImmersive();
        if (cameraRtc != null) {
            cameraSession = null;
            cameraRtc.stop();
            cameraRtc = null;
        }
    }

    /**
     * Полноэкранный просмотр камеры: «‹ Назад», название и видео на весь экран.
     * Живой поток WebRTC (сервис camera, getStream) → как пошло видео, снимки прячем;
     * не получилось — остаёмся на снимках (getFrame) с пинч-зумом.
     */
    private void showCameraOverlay(final Tile.Card c) {
        stopCameraRtc();
        overlay.removeAllViews();
        overlay.setVisibility(VISIBLE);
        updatePagerInput();
        if (cameraFeed != null) cameraFeed.setOverlayActive(true);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 12));
        col.setBackgroundColor(0xFF000000);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = Ui.tv(ctx, "‹ Назад", 15, Ui.ACCENT, true);
        back.setPadding(0, Ui.dp(ctx, 6), Ui.dp(ctx, 14), Ui.dp(ctx, 6));
        back.setOnClickListener(v -> closeChart());
        top.addView(back);
        TextView title = Ui.tv(ctx, Tile.title(c, client.model), 16, Ui.TEXT, true);
        title.setMaxLines(2);
        top.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // кнопка «развернуть на весь экран» (без заголовка и системных панелей)
        TextView fsBtn = Ui.tv(ctx, "⛶", 18, Ui.ACCENT, true);
        fsBtn.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 4), Ui.dp(ctx, 6), Ui.dp(ctx, 4));
        fsBtn.setOnClickListener(v -> enterCamImmersive());
        top.addView(fsBtn);
        col.addView(top);
        camCol = col;
        camTop = top;

        // контейнер: живое видео (WebRTC, TextureView) + снимки поверх как запасной вариант
        FrameLayout holder = new FrameLayout(ctx);
        holder.setBackgroundColor(0xFF000000);

        final Object sess = new Object();
        cameraSession = sess;
        final CameraView cv = new CameraView(ctx);
        cv.setFit(true);
        cv.setStatus("подключение живого потока…");

        // плавающая кнопка выхода из полноэкранного режима (поверх видео, справа сверху)
        final TextView exitChip = Ui.tv(ctx, "⤡", 18, Ui.TEXT, true);
        exitChip.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 6), Ui.dp(ctx, 10), Ui.dp(ctx, 6));
        exitChip.setBackground(Ui.bg(0x99000000, 12, ctx));
        exitChip.setVisibility(GONE);
        exitChip.setOnClickListener(v -> exitCamImmersive());
        camExitChip = exitChip;

        // зум/пан живого видео — слушатель ТОЛЬКО на контейнере (его координаты не масштабируются:
        // если повесить на сам масштабируемый TextureView, ScaleGestureDetector ломается при увеличении)
        final PinchZoom[] tvZoomRef = new PinchZoom[1];

        // живое видео рисуется в TextureView (обычный слой окна — не пропадает, как SurfaceView)
        final VideoTextureView tv = new VideoTextureView(ctx, () -> {
            if (cameraSession != sess) return;
            if (cv.getVisibility() != VISIBLE) return;
            // пошло живое видео — прячем снимки; если их успели увеличить — переносим зум/сдвиг на видео
            float z0 = cv.zoomValue(), px0 = cv.panX(), py0 = cv.panY();
            cv.setVisibility(GONE);
            cameraFeed.detach(cv);
            if (z0 > 1.01f && tvZoomRef[0] != null) tvZoomRef[0].setState(z0, px0, py0);
        });
        final PinchZoom tvZoom = new PinchZoom(ctx, tv);
        tvZoomRef[0] = tvZoom;
        tv.setClickable(false);
        tv.setLongClickable(false);
        holder.setClickable(true);
        holder.setOnTouchListener((v, ev) -> tvZoom.onTouchEvent(ev));
        // вид видео — WRAP_CONTENT: свой размер он считает сам по пропорции кадра (вписан по центру)
        holder.addView(tv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        holder.addView(cv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams xlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        xlp.topMargin = Ui.dp(ctx, 10);
        xlp.rightMargin = Ui.dp(ctx, 10);
        holder.addView(exitChip, xlp);

        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        hlp.topMargin = Ui.dp(ctx, 8);
        col.addView(holder, hlp);

        // снимки в полном экране сразу НЕ качаем: сразу подключаем живой поток (заглушка — надпись);
        // снимки включатся только как запасной вариант, если WebRTC не поднялся (onFailed)
        final CamRtc rtc = new CamRtc(ctx, client, c.cameraId, false, tv, new CamRtc.Listener() {
            @Override
            public void onState(String s) {
                if (cv.getVisibility() == VISIBLE) cv.setStatus(s);
            }

            @Override
            public void onFailed(String err) {
                if (cameraSession != sess) return;
                android.util.Log.d("HOMEdRtc", "live failed: " + err + " → снимки");
                cv.setVisibility(VISIBLE);
                cv.setStatus("снимки: " + (err == null ? "live недоступен" : err));
                cameraFeed.attach(cv, c.cameraId, false, 600, 1);
            }
        });
        cameraRtc = rtc;
        rtc.start();

        overlay.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    @Override
    public void openChart(Tile.Card c) {
        chartSeriesList = new ArrayList<>();
        if (c.chartSeries != null && !c.chartSeries.isEmpty()) {
            chartSeriesList.addAll(c.chartSeries);
            chartTitle = Tile.title(c, client.model);
            chartOverlayMode = c.chartOverlay;
        } else {
            Tile.ChartSeries cs = new Tile.ChartSeries();
            cs.endpoint = c.endpointStr;
            cs.property = c.property;
            cs.title = Tile.title(c, client.model);
            cs.unit = Tile.unitOf(client.model, cs.endpoint, cs.property);
            Model.RecorderItem ri = client.model.recorderItem(cs.endpoint, cs.property);
            cs.text = ri != null && ri.text;
            chartSeriesList.add(cs);
            chartTitle = cs.title;
            chartOverlayMode = false;
        }
        chartRange = chartRangeOf(c);
        showChartOverlay();
        requestChart();
    }

    private void showChartOverlay() {
        stopCameraRtc();
        overlay.removeAllViews();
        overlay.setVisibility(VISIBLE);
        updatePagerInput();
        if (cameraFeed != null) cameraFeed.setOverlayActive(false);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 14), Ui.dp(ctx, 14), Ui.dp(ctx, 14));
        col.setBackgroundColor(Ui.BG);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = Ui.tv(ctx, "‹ Назад", 15, Ui.ACCENT, true);
        back.setPadding(0, Ui.dp(ctx, 6), Ui.dp(ctx, 14), Ui.dp(ctx, 6));
        back.setOnClickListener(v -> closeChart());
        top.addView(back);
        TextView title = Ui.tv(ctx, chartTitle == null ? "" : chartTitle, 16, Ui.TEXT, true);
        title.setMaxLines(2);
        top.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(top);

        HorizontalScrollView hscroll = new HorizontalScrollView(ctx);
        hscroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(ctx);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6));
        for (int i = 0; i < RANGE_LABELS.length; i++) {
            final int idx = i;
            TextView chip = Ui.tv(ctx, RANGE_LABELS[i], 13, Ui.MUTED, true);
            chip.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 6), Ui.dp(ctx, 12), Ui.dp(ctx, 6));
            LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(ctx, 8);
            chip.setOnClickListener(v -> { chartRange = idx; updateChips(); requestChart(); });
            chartChips[i] = chip;
            chips.addView(chip, lp);
        }
        hscroll.addView(chips);
        col.addView(hscroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateChips();

        chartLegend = Ui.tv(ctx, "", 12, Ui.MUTED, false);
        chartLegend.setPadding(0, 0, 0, Ui.dp(ctx, 6));
        chartLegend.setVisibility((chartSeriesList != null && chartSeriesList.size() > 1) ? VISIBLE : GONE);
        col.addView(chartLegend);
        buildChartLegend();

        chartStats = Ui.tv(ctx, "", 13, Ui.MUTED, false);
        chartStats.setPadding(0, 0, 0, Ui.dp(ctx, 8));
        col.addView(chartStats);

        chartView = new ChartView(ctx);
        chartView.setInteractive(true);
        if (chartSeriesList != null && !chartSeriesList.isEmpty()) {
            List<ChartView.Def> defs = new ArrayList<>();
            for (int i = 0; i < chartSeriesList.size(); i++) {
                Tile.ChartSeries cs = chartSeriesList.get(i);
                ChartView.Def df = new ChartView.Def();
                df.key = "s" + i;
                df.name = cs.title == null ? "" : cs.title;
                df.unit = cs.unit == null ? "" : cs.unit;
                df.text = cs.text;
                df.color = ChartView.PALETTE[i % ChartView.PALETTE.length];
                defs.add(df);
            }
            chartView.configure(defs);
            chartView.setOverlay(chartOverlayMode);
        }
        col.addView(chartView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(ctx, 300)));

        TextView hint = Ui.tv(ctx, "Данные из сервиса recorder HOMEd", 11, Ui.MUTED, false);
        hint.setPadding(0, Ui.dp(ctx, 10), 0, 0);
        col.addView(hint);

        overlay.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void updateChips() {
        for (int i = 0; i < chartChips.length; i++) {
            if (chartChips[i] == null) continue;
            boolean sel = i == chartRange;
            chartChips[i].setTextColor(sel ? Ui.ACCENT : Ui.MUTED);
            chartChips[i].setBackground(sel ? Ui.bgStroke(Ui.CARD, Ui.ACCENT, 12, 1, ctx) : Ui.bg(Ui.CARD, 12, ctx));
        }
    }

    private void requestChart() {
        if (chartView == null || chartSeriesList == null || chartSeriesList.isEmpty()) return;
        long end = System.currentTimeMillis();
        long start = end - RANGES[chartRange] * 1000L;
        chartView.setRange(start, end);
        chartView.setLoading();
        chartStats.setText("загрузка…");
        chartSeq++;
        chartRequestId = "app" + chartSeq;
        chartAwaiting = true;
        chartRecvCount = 0;
        chartRecvOk = 0;
        chartSeriesLast = new String[chartSeriesList.size()];
        buildChartLegend();
        for (int i = 0; i < chartSeriesList.size(); i++) {
            Tile.ChartSeries s = chartSeriesList.get(i);
            client.requestRecorderData(chartRequestId + ":" + i, s.endpoint, s.property, start, end, false);
        }
        final String id = chartRequestId;
        postDelayed(() -> {
            if (id.equals(chartRequestId) && chartAwaiting && chartView != null) {
                chartAwaiting = false;
                if (chartRecvOk == 0) {
                    chartView.setEmpty();
                    chartStats.setText("нет данных за выбранный период");
                } else {
                    chartStats.setText("получено " + chartRecvOk + " из " + chartSeriesList.size() + " серий");
                }
            }
        }, 14000);
    }

    /** Легенда полноэкранного мульти-графика: цвет, имя серии и последнее значение. */
    private void buildChartLegend() {
        if (chartLegend == null || chartSeriesList == null || chartSeriesList.size() < 2) return;
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 0; i < chartSeriesList.size(); i++) {
            Tile.ChartSeries cs = chartSeriesList.get(i);
            if (i > 0) sb.append("   ");
            int col = ChartView.PALETTE[i % ChartView.PALETTE.length];
            int st = sb.length();
            sb.append("●");
            sb.setSpan(new ForegroundColorSpan(col), st, sb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append(" ").append(cs.title == null ? "" : cs.title);
            String last = chartSeriesLast != null && i < chartSeriesLast.length ? chartSeriesLast[i] : null;
            if (last != null && !last.isEmpty()) {
                sb.append("  ");
                int vs = sb.length();
                sb.append(last);
                sb.setSpan(new ForegroundColorSpan(Ui.TEXT), vs, sb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        chartLegend.setText(sb);
    }

    private static String chartKeyOf(Tile.Card c) {
        if (c.chartSeries != null && !c.chartSeries.isEmpty()) return c.key;
        return c.endpointStr + "|" + c.property;
    }

    @Override
    public int chartRangeOf(Tile.Card c) {
        Integer v = chartRangeSel.get(chartKeyOf(c));
        if (v != null && v >= 0 && v < RANGES.length) return v;
        int d = c.chartDefaultRange;
        return (d >= 0 && d < RANGES.length) ? d : DEFAULT_RANGE;
    }

    @Override
    public void changeChartRange(Tile.Card c, int idx) {
        if (idx < 0 || idx >= RANGES.length) return;
        String k = chartKeyOf(c);
        if (chartRangeOf(c) == idx) return;
        chartRangeSel.put(k, idx);
        chartSel.remove(k);
        chartSelExp.remove(k);
        refresh(true);
    }

    private Series seriesFor(String endpoint, String property, int rangeIdx) {
        String key = endpoint + "|" + property + "|" + rangeIdx;
        Series s = seriesCache.get(key);
        if (s == null) { s = new Series(); seriesCache.put(key, s); }
        long now = System.currentTimeMillis();
        if (!(s.loading && now - s.requested < 8000) && !(s.updated > 0 && now - s.updated < 120000)) {
            s.loading = true;
            s.requested = now;
            client.requestRecorderData("tile:" + key, endpoint, property, now - RANGES[rangeIdx] * 1000L, now, false);
        }
        return s;
    }

    @Override
    public void bindMiniChart(Tile.Card c, MiniChartView view) {
        Series s = seriesFor(c.endpointStr, c.property, DEFAULT_RANGE);
        s.views.add(view);
        if (s.views.size() > 24) s.views.remove(0);
        if (s.updated > 0) view.setData(s.xs, s.ys, s.text);
    }

    @Override
    public void bindChartTile(Tile.Card c, ChartView view) {
        final String selKey = chartKeyOf(c);
        int rangeIdx = chartRangeOf(c);
        long now = System.currentTimeMillis();
        long start = now - RANGES[rangeIdx] * 1000L;
        view.setRange(start, now);
        if (c.chartSeries != null && !c.chartSeries.isEmpty()) {
            // мульти-график: по серии на запись getData, точки накладываются на общую ось времени
            view.setOverlay(c.chartOverlay);
            List<ChartView.Def> defs = new ArrayList<>();
            List<Series> cache = new ArrayList<>();
            for (int i = 0; i < c.chartSeries.size(); i++) {
                Tile.ChartSeries cs = c.chartSeries.get(i);
                ChartView.Def df = new ChartView.Def();
                df.key = "s" + i;
                df.name = cs.title == null ? "" : cs.title;
                df.unit = cs.unit == null ? "" : cs.unit;
                df.text = cs.text;
                df.color = ChartView.PALETTE[i % ChartView.PALETTE.length];
                defs.add(df);
                cache.add(seriesFor(cs.endpoint, cs.property, rangeIdx));
            }
            view.configure(defs);
            bindChartSelection(view, selKey, now);
            boolean anyLoaded = false;
            for (int i = 0; i < cache.size(); i++) {
                Series s = cache.get(i);
                ChartBind b = new ChartBind();
                b.view = view;
                b.key = defs.get(i).key;
                s.charts.add(b);
                if (s.charts.size() > 24) s.charts.remove(0);
                if (s.updated > 0) { view.putData(b.key, s.xs, s.ys, s.text, s.step); anyLoaded = true; }
            }
            if (!anyLoaded) view.setLoading();
            return;
        }
        Series s = seriesFor(c.endpointStr, c.property, rangeIdx);
        ChartBind b = new ChartBind();
        b.view = view;
        b.key = null;
        s.charts.add(b);
        if (s.charts.size() > 24) s.charts.remove(0);
        view.setUnit(Tile.unitOf(client.model, c.endpointStr, c.property));
        // выбор точки переживает перестройку дашборда (обновления модели HOMEd), но не дольше 5 с
        bindChartSelection(view, selKey, now);
        if (s.updated > 0) view.setData(s.xs, s.ys, s.text, s.step);
        else view.setLoading();
    }

    /** Восстанавливает выбранную точку графика, если её 5-секундный срок ещё не истёк. */
    private void bindChartSelection(ChartView view, final String selKey, long now) {
        Long sel = chartSel.get(selKey);
        Long exp = chartSelExp.get(selKey);
        long rem = sel == null || exp == null ? 0L : exp - now;
        if (sel != null && sel > 0 && rem > 0) view.setSelection(sel, rem);
        else { chartSel.remove(selKey); chartSelExp.remove(selKey); }
        view.setSelCb(t -> {
            if (t > 0) {
                chartSel.put(selKey, t);
                chartSelExp.put(selKey, System.currentTimeMillis() + CHART_SEL_MS);
            } else {
                chartSel.remove(selKey);
                chartSelExp.remove(selKey);
            }
        });
    }

    @Override
    public void onRecorderData(JSONObject m) {
        post(() -> handleRecorderData(m));
    }

    private void handleRecorderData(JSONObject m) {
        if (m == null) return;
        String id = m.optString("id", "");
        if (id.startsWith("tile:")) {
            String key = id.substring(5);
            JSONArray ts = m.optJSONArray("timestamp");
            JSONArray vs = m.optJSONArray("value");
            if (vs == null) vs = m.optJSONArray("avg");
            if (ts == null || vs == null || ts.length() == 0) return;
            int b1 = key.indexOf('|');
            int b2 = b1 > 0 ? key.indexOf('|', b1 + 1) : -1;
            String endpoint = b1 > 0 ? key.substring(0, b1) : key;
            String property = b1 > 0 ? (b2 > 0 ? key.substring(b1 + 1, b2) : key.substring(b1 + 1)) : "";
            Model.RecorderItem ri = client.model.recorderItem(endpoint, property);
            boolean text = ri != null && ri.text;
            int n = Math.min(ts.length(), vs.length());
            long[] x2 = new long[n];
            double[] y2 = new double[n];
            int ok = 0;
            for (int i = 0; i < n; i++) {
                long x = ts.optLong(i, 0);
                String sv = vs.optString(i, "");
                double y;
                if (text) {
                    String s = sv.toLowerCase(Locale.US);
                    y = (s.equals("true") || s.equals("on") || s.equals("1")) ? 1 : 0;
                } else {
                    try { y = Double.parseDouble(sv.trim()); } catch (Exception e) { continue; }
                }
                x2[ok] = x;
                y2[ok] = y;
                ok++;
            }
            if (ok == 0) return;
            if (ok < n) {
                long[] xx = new long[ok];
                double[] yy = new double[ok];
                System.arraycopy(x2, 0, xx, 0, ok);
                System.arraycopy(y2, 0, yy, 0, ok);
                x2 = xx;
                y2 = yy;
            }
            Series s = seriesCache.get(key);
            if (s == null) { s = new Series(); seriesCache.put(key, s); }
            s.xs = x2;
            s.ys = y2;
            s.text = text;
            s.step = text || m.optInt("time", 0) == 0;
            s.updated = System.currentTimeMillis();
            s.loading = false;
            for (MiniChartView v : new ArrayList<>(s.views)) {
                if (v.isAttachedToWindow()) v.setData(x2, y2, text);
            }
            for (ChartBind b : new ArrayList<>(s.charts)) {
                ChartView cv = b.view;
                if (cv == null || !cv.isAttachedToWindow()) continue;
                if (b.key == null) cv.setData(x2, y2, text, s.step);
                else cv.putData(b.key, x2, y2, text, s.step);
            }
            return;
        }
        // полный экран графика (id вида app<seq>:<индекс серии>)
        if (chartView == null || chartRequestId == null || chartSeriesList == null) return;
        String prefix = chartRequestId + ":";
        int si;
        try {
            if (!id.startsWith(prefix)) return;
            si = Integer.parseInt(id.substring(prefix.length()));
        } catch (Exception e) { return; }
        if (si < 0 || si >= chartSeriesList.size()) return;
        Tile.ChartSeries cs = chartSeriesList.get(si);
        boolean text = cs.text;
        String skey = "s" + si;
        chartRecvCount++;
        JSONArray ts = m.optJSONArray("timestamp");
        JSONArray vs = m.optJSONArray("value");
        boolean aggregated = false;
        if (vs == null) { vs = m.optJSONArray("avg"); aggregated = true; }
        if (ts == null || vs == null || ts.length() == 0) {
            chartView.putData(skey, new long[0], new double[0], text, text);
            if (chartRecvCount >= chartSeriesList.size()) chartAwaiting = false;
            return;
        }
        int n = Math.min(ts.length(), vs.length());
        long[] xs = new long[n];
        double[] ys = new double[n];
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        int ok = 0;
        for (int i = 0; i < n; i++) {
            long x = ts.optLong(i, 0);
            String sv = vs.optString(i, "");
            double y;
            if (text) {
                String s2 = sv.toLowerCase(Locale.US);
                y = (s2.equals("true") || s2.equals("on") || s2.equals("1")) ? 1 : 0;
            } else {
                try { y = Double.parseDouble(sv.trim()); } catch (Exception e) { continue; }
            }
            xs[ok] = x;
            ys[ok] = y;
            if (y < min) min = y;
            if (y > max) max = y;
            ok++;
        }
        if (ok == 0) {
            chartView.putData(skey, new long[0], new double[0], text, text);
            if (chartRecvCount >= chartSeriesList.size()) chartAwaiting = false;
            return;
        }
        long[] x2 = new long[ok];
        double[] y2 = new double[ok];
        System.arraycopy(xs, 0, x2, 0, ok);
        System.arraycopy(ys, 0, y2, 0, ok);
        chartView.putData(skey, x2, y2, text, text || !aggregated);
        chartRecvOk++;
        if (chartRecvCount >= chartSeriesList.size()) chartAwaiting = false;
        if (text) {
            chartStats.setText("точек: " + ok + " · последнее: " + (y2[ok - 1] > 0.5 ? "да" : "нет"));
        } else if (chartSeriesList.size() > 1) {
            chartStats.setText("серий: " + chartSeriesList.size() + " · точек: " + ok);
        } else {
            chartStats.setText("точек: " + ok + (aggregated ? " (средние)" : "") + " · мин " + fmt(min) + " · макс " + fmt(max) + " · посл. " + fmt(y2[ok - 1]));
        }
        if (chartSeriesLast == null || chartSeriesLast.length != chartSeriesList.size()) {
            chartSeriesLast = new String[chartSeriesList.size()];
        }
        String last;
        if (text) last = (y2[ok - 1] > 0.5 ? "да" : "нет");
        else last = fmt(y2[ok - 1]) + (cs.unit == null || cs.unit.isEmpty() ? "" : " " + cs.unit);
        chartSeriesLast[si] = last;
        buildChartLegend();
    }

    private static String fmt(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.005) return String.valueOf((long) Math.round(v));
        return String.format(Locale.US, "%.2f", v);
    }

    private void closeChart() {
        chartRequestId = null;
        chartAwaiting = false;
        chartView = null;
        chartStats = null;
        chartLegend = null;
        chartSeriesList = null;
        chartSeriesLast = null;
        chartRecvCount = 0;
        chartRecvOk = 0;
        stopCameraRtc();
        camCol = null; camTop = null; camExitChip = null;
        overlay.removeAllViews();
        overlay.setVisibility(GONE);
        updatePagerInput();
        if (cameraFeed != null) cameraFeed.setOverlayActive(false);
    }

    /** Полноэкранный режим камеры: без заголовка и системных панелей. */
    private void enterCamImmersive() {
        camImmersive = true;
        if (camTop != null) camTop.setVisibility(GONE);
        if (camCol != null) camCol.setPadding(0, 0, 0, 0);
        if (camExitChip != null) camExitChip.setVisibility(VISIBLE);
        setSystemBarsHidden(true);
    }

    private void exitCamImmersive() {
        camImmersive = false;
        if (camTop != null) camTop.setVisibility(VISIBLE);
        if (camCol != null) camCol.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 12));
        if (camExitChip != null) camExitChip.setVisibility(GONE);
        setSystemBarsHidden(false);
    }

    /** Скрыть/показать системные панели (статус-бар и навигацию) — immersive. */
    private void setSystemBarsHidden(boolean hidden) {
        try {
            if (!(ctx instanceof android.app.Activity)) return;
            android.view.Window w = ((android.app.Activity) ctx).getWindow();
            if (w == null) return;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController ic = w.getInsetsController();
                if (ic != null) {
                    if (hidden) {
                        ic.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                        ic.hide(android.view.WindowInsets.Type.systemBars());
                    } else {
                        ic.show(android.view.WindowInsets.Type.systemBars());
                    }
                }
            } else {
                android.view.View decor = w.getDecorView();
                decor.setSystemUiVisibility(hidden
                        ? (android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                           | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                           | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
                        : android.view.View.SYSTEM_UI_FLAG_VISIBLE);
            }
        } catch (Throwable ignored) { }
    }

    /** Приложение ушло в фон / вернулось (кадры камер не запрашивать в фоне). */
    public void setAppActive(boolean active) {
        if (cameraFeed != null) cameraFeed.setAppActive(active);
    }

    public boolean handleBack() {
        if (drawerOpen) { closeDrawer(); return true; }
        if (camImmersive) { exitCamImmersive(); return true; }
        if (overlay.getVisibility() == VISIBLE) {
            if (automationEditorOpen) closeOverlay(); else closeChart();
            return true;
        }
        if (editMode) { editMode = false; refresh(false); return true; }
        Tab cur = currentTab();
        if (cur != null && cur.type == Tab.SETTINGS) {
            Tab pick = null;
            for (Tab tb : tabs) if (tb.type != Tab.SETTINGS) { pick = tb; break; }
            if (pick != null) { setTab(pick.key); return true; }
        }
        return false;
    }

    // ------------------------------------------------------------------ settings tab

    /** Актуальная версия пакета сервиса в репозитории HOMEd (или null, если не проверялось/неизвестно). */
    private String latestFor(Model.Service s) {
        if (latestPkgVersions == null || s == null || s.name == null) return null;
        String[] cands = {"homed-" + s.name, "homed-custom-" + s.name};
        for (String c : cands) if (latestPkgVersions.containsKey(c)) return latestPkgVersions.get(c);
        return null;
    }

    private String pkgFor(Model.Service s) {
        if (latestPkgVersions != null) {
            String[] cands = {"homed-" + s.name, "homed-custom-" + s.name};
            for (String c : cands) if (latestPkgVersions.containsKey(c)) return c;
        }
        return "homed-" + s.name;
    }

    /** Сравнение версий вида 2.9.1 / 3.17.0 (числа по частям). */
    static int cmpVer(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        String[] pa = a.split("[^0-9]+"), pb = b.split("[^0-9]+");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = 0, y = 0;
            try { if (i < pa.length && !pa[i].isEmpty()) x = Integer.parseInt(pa[i]); } catch (Exception ignored) { }
            try { if (i < pb.length && !pb[i].isEmpty()) y = Integer.parseInt(pb[i]); } catch (Exception ignored) { }
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    /** Проверка обновлений: тянем индекс пакетов HOMEd (opkg.homed.dev, версии одинаковы для всех архитектур). */
    private void checkUpdates() {
        if (isGuest()) return;
        if (updatesChecking) return;
        updatesChecking = true;
        refresh(true);
        new Thread(() -> {
            Map<String, String> res = null;
            String err = null;
            java.net.HttpURLConnection c = null;
            try {
                java.net.URL url = new java.net.URL("https://opkg.homed.dev/arm_cortex-a7_neon-vfpv4/Packages");
                c = (java.net.HttpURLConnection) url.openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("User-Agent", "HOMEd-Android/0.7");
                java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
                res = new HashMap<>();
                String pname = null, ln;
                while ((ln = br.readLine()) != null) {
                    if (ln.startsWith("Package:")) pname = ln.substring(8).trim();
                    else if (ln.startsWith("Version:") && pname != null) res.put(pname, ln.substring(8).trim());
                }
                br.close();
                if (res.isEmpty()) { err = "пустой индекс пакетов"; res = null; }
            } catch (Exception e) {
                err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            } finally {
                if (c != null) c.disconnect();
            }
            final Map<String, String> fres = res;
            final String ferr = err;
            post(() -> {
                updatesChecking = false;
                if (fres != null) {
                    latestPkgVersions = fres;
                    latestPkgCheckedAt = System.currentTimeMillis();
                    updatesStatus = "";
                } else {
                    updatesStatus = "ошибка: " + ferr;
                }
                refresh(true);
            });
        }, "homed-updates").start();
    }

    private Model.Service automationServiceForUpdate() {
        Model.Service best = null;
        for (Model.Service s : client.model.serviceList()) {
            if (!"automation".equals(s.name) || !s.online) continue;
            if (best == null || s.key.compareToIgnoreCase(best.key) < 0) best = s;
        }
        return best;
    }

    private String findUpdateAutomation(Model.Service as) {
        if (as == null || as.automations == null) return "";
        for (int i = 0; i < as.automations.length(); i++) {
            JSONObject a = as.automations.optJSONObject(i);
            if (a != null && "HOMEd Android: обновление".equals(a.optString("name", ""))) return a.optString("uuid", "");
        }
        return "";
    }

        /** Скрипт обновления: отсоединяется в root-cgroup (переживает остановку homed-automation при prerm),
     *  автоопределяет пакетный менеджер, пишет лог в /tmp/homed-android-update.log с маркером DONE. */
    private String buildUpdateScript(String pkgs, String rid) {
        return "#!/bin/sh\n"
                + "sh -c '\n"
                + "  echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null\n"
                + "  LOG=/tmp/homed-android-update.log\n"
                + "  RID=" + rid + "\n"
                + "  {\n"
                + "    echo \"=== start rid=$RID $(date) ===\"\n"
                + "    RC=1\n"
                + "    if command -v opkg >/dev/null 2>&1; then\n"
                + "      opkg update && opkg upgrade " + pkgs + "; RC=$?\n"
                + "    elif command -v apt-get >/dev/null 2>&1; then\n"
                + "      apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install --only-upgrade -y " + pkgs + "; RC=$?\n"
                + "    elif command -v apk >/dev/null 2>&1; then\n"
                + "      apk update && apk upgrade " + pkgs + "; RC=$?\n"
                + "    else\n"
                + "      echo \"пакетный менеджер (opkg/apt/apk) не найден\"\n"
                + "    fi\n"
                + "    echo \"=== DONE rc=$RC rid=$RID $(date) ===\"\n"
                + "  } > $LOG 2>&1\n"
                + "' >/dev/null 2>&1 &\n"
                + "echo started\n";
    }

    private static String hostLabel(String host) {
        return host == null || host.isEmpty() ? "без инстанса (основной)" : host;
    }

    private Model.Service automationForHost(String host) {
        String want = host == null ? "" : host;
        for (Model.Service s : client.model.serviceList()) {
            if (!"automation".equals(s.name) || !s.online) continue;
            String inst = s.instance == null ? "" : s.instance;
            if (inst.equals(want)) return s;
        }
        return null;
    }

    /** Минимальная версия сервиса automation, умеющая запуск обновления через scene-триггер. */
    private static final String MIN_AUTOMATION_UPDATE_VERSION = "2.8.0";

    /** Диалог «обновите вручную» с командой и кнопкой копирования. */
    private void showManualUpdateDialog(String title, String message, final java.util.List<String> pkgs) {
        final String cmd = "opkg update && opkg upgrade " + TextUtils.join(" ", pkgs);
        new AlertDialog.Builder(ctx).setTitle(title)
                .setMessage(message + "\n\nВыполните на хосте:\n" + cmd)
                .setPositiveButton("Скопировать команду", (d, w) -> {
                    try {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("homed-update", cmd));
                        android.widget.Toast.makeText(ctx, "Команда скопирована", android.widget.Toast.LENGTH_SHORT).show();
                    } catch (Exception ignored) { }
                })
                .setNegativeButton("OK", null)
                .show();
    }

    /** Диалог: какие пакеты выбранного хоста обновить. */
    private void showHostPackagesDialog(final String host, final java.util.LinkedHashMap<String, String> pkgs) {
        final List<String> names = new ArrayList<>(pkgs.keySet());
        final CharSequence[] items = new CharSequence[names.size()];
        for (int i = 0; i < names.size(); i++) items[i] = names.get(i) + "   " + pkgs.get(names.get(i));
        final boolean[] checked = new boolean[names.size()];
        java.util.Arrays.fill(checked, true);
        new AlertDialog.Builder(ctx)
                .setTitle("Хост " + hostLabel(host) + ": что обновить?")
                .setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Обновить выбранные", (d, w) -> {
                    List<String> sel = new ArrayList<>();
                    for (int i = 0; i < names.size(); i++) if (checked[i]) sel.add(names.get(i));
                    if (sel.isEmpty()) return;
                    Model.Service as = automationForHost(host);
                    if (as == null) {
                        showManualUpdateDialog("Нет сервиса automation на хосте " + hostLabel(host),
                                "Обновить через приложение нельзя: на этом хосте не найден онлайн сервис automation.", sel);
                        return;
                    }
                    String ver = as.version == null ? "" : as.version.trim();
                    if (!ver.isEmpty() && cmpVer(ver, MIN_AUTOMATION_UPDATE_VERSION) < 0) {
                        showManualUpdateDialog("Старый сервис automation (" + ver + ")",
                                "Сервис automation на хосте " + hostLabel(host) + " версии " + ver
                                        + " не поддерживает обновление сервисов из приложения (нужна версия "
                                        + MIN_AUTOMATION_UPDATE_VERSION + " и новее).\n\nОбновите homed-automation на этом хосте вручную один раз, затем обновление из приложения заработает.",
                                sel);
                        return;
                    }
                    startServerUpdate(as, sel);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    /** Обновление сервисов на сервере: временная автоматизация (сцена → shell) + опрос лога второй сценой. */
    private void startServerUpdate(final Model.Service as, java.util.List<String> pkgs) {
        if (isGuest()) return;
        if (as == null) {
            updatesStatus = "сервис automation недоступен";
            refresh(true);
            return;
        }
        updAutoKey = as.key;
        updRunId = String.valueOf(System.currentTimeMillis());
        String script = buildUpdateScript(TextUtils.join(" ", pkgs), updRunId);
        try {
            JSONObject a = new JSONObject();
            a.put("name", "HOMEd Android: обновление");
            a.put("active", true);
            a.put("log", false);
            a.put("mode", "single");
            JSONArray tr = new JSONArray();
            JSONObject t1 = new JSONObject();
            t1.put("type", "scene"); t1.put("scene", "homed-android-update");
            JSONObject t2 = new JSONObject();
            t2.put("type", "scene"); t2.put("scene", "homed-android-update-status");
            t1.put("name", "upd"); t1.put("active", true);
            t2.put("name", "status"); t2.put("active", true);
            tr.put(t1);
            tr.put(t2);
            JSONArray ac = new JSONArray();
            JSONObject sh = new JSONObject();
            sh.put("type", "shell"); sh.put("command", script); sh.put("timeout", 900); sh.put("active", true); sh.put("triggerName", "upd");
            ac.put(sh);
            JSONObject st1 = new JSONObject();
            st1.put("type", "state"); st1.put("name", "homed_android_update"); st1.put("value", "{{ shellOutput }}"); st1.put("active", true); st1.put("triggerName", "upd");
            ac.put(st1);
            JSONObject sh2 = new JSONObject();
            sh2.put("type", "shell"); sh2.put("command", "tail -n 30 /tmp/homed-android-update.log 2>/dev/null || echo 'лог пока пуст'");
            sh2.put("timeout", 10); sh2.put("active", true); sh2.put("triggerName", "status");
            ac.put(sh2);
            JSONObject st2 = new JSONObject();
            st2.put("type", "state"); st2.put("name", "homed_android_update_status"); st2.put("value", "{{ shellOutput }}"); st2.put("active", true); st2.put("triggerName", "status");
            ac.put(st2);
            a.put("triggers", tr);
            a.put("actions", ac);
            a.put("conditions", new JSONArray());
            JSONObject cmd = new JSONObject();
            cmd.put("action", "updateAutomation");
            cmd.put("automation", findUpdateAutomation(as));
            cmd.put("data", a);
            client.publish("command/" + as.key, cmd);
        } catch (Exception e) {
            updRunState = "ошибка: " + e.getMessage();
            refresh(true);
            return;
        }
        updRunning = true;
        updLog = "";
        updRunState = "запуск…";
        updStartAt = System.currentTimeMillis();
        refresh(true);
        postDelayed(() -> {
            if (!updRunning) return;
            publishAuto(as, "callScene", "scene", "homed-android-update");
            postDelayed(updPoller, 3000);
        }, 1500);
    }

    private final Runnable updPoller = new Runnable() {
        @Override public void run() {
            if (!updRunning) return;
            Model.Service as = updAutoKey == null ? null : client.model.services.get(updAutoKey);
            if (as == null) {
                updRunning = false;
                updRunState = "сервис automation недоступен";
                refresh(true);
                return;
            }
            String st = as.states == null ? "" : as.states.optString("homed_android_update_status", "");
            if (!st.isEmpty()) updLog = st;
            // DONE от предыдущего запуска (без нашего rid) игнорируем
            boolean done = updLog.contains("=== DONE") && (updRunId == null || updLog.contains("rid=" + updRunId));
            int rc = 0;
            if (done) {
                int di = updLog.lastIndexOf("=== DONE rc=");
                if (di >= 0) {
                    try {
                        String tailRc = updLog.substring(di + "=== DONE rc=".length());
                        int sp = 0;
                        while (sp < tailRc.length() && Character.isDigit(tailRc.charAt(sp))) sp++;
                        if (sp > 0) rc = Integer.parseInt(tailRc.substring(0, sp));
                    } catch (Exception ignored) { }
                }
            }
            long elapsed = System.currentTimeMillis() - updStartAt;
            if (done || elapsed > 10 * 60 * 1000L) {
                updRunning = false;
                updRunState = !done ? "не дождались завершения — см. лог"
                        : (rc == 0 ? "готово" : "ошибка (rc=" + rc + ") — см. лог");
                String uuid = findUpdateAutomation(as);
                if (!uuid.isEmpty()) publishAuto(as, "removeAutomation", "automation", uuid);
                refresh(true);
                postDelayed(() -> checkUpdates(), 2000);
                return;
            }
            updRunState = "идёт…";
            refresh(true);
            publishAuto(as, "callScene", "scene", "homed-android-update-status");
            postDelayed(this, 4000);
        }
    };

    // ------------------------------------------------------------------ обновление приложения (GitHub)

    private String currentVersionName() {
        try { return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    private void checkAppUpdate() {
        checkAppUpdate(false);
    }

    private void checkAppUpdate(final boolean silent) {
        if (appUpdateChecking || appUpdateDownloading) return;
        appUpdateChecking = true;
        if (!silent) {
            appUpdateStatus = "Проверка…";
            refresh(true);
        }
        new Thread(() -> {
            String ver = null, url = null, notes = null, err = null;
            java.net.HttpURLConnection c = null;
            try {
                java.net.URL u = new java.net.URL("https://api.github.com/repos/" + GITHUB_REPO + "/releases/latest");
                c = (java.net.HttpURLConnection) u.openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("User-Agent", "HOMEd-Android");
                c.setRequestProperty("Accept", "application/vnd.github+json");
                java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String ln;
                while ((ln = br.readLine()) != null) sb.append(ln);
                br.close();
                JSONObject j = new JSONObject(sb.toString());
                ver = j.optString("tag_name", "");
                notes = j.optString("body", "");
                JSONArray assets = j.optJSONArray("assets");
                if (assets != null) for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    if (a.optString("name", "").endsWith(".apk")) { url = a.optString("browser_download_url", ""); break; }
                }
            } catch (Exception e) {
                err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            } finally { if (c != null) c.disconnect(); }
            final String fver = ver, furl = url, fnotes = notes, ferr = err;
            post(() -> {
                appUpdateChecking = false;
                if (ferr != null) {
                    if (!silent) { appUpdateStatus = "Не удалось проверить: " + ferr; refresh(true); }
                    return;
                }
                String cur = currentVersionName();
                String v = fver == null ? "" : fver.trim();
                if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1);
                appUpdateVersion = v;
                appUpdateUrl = furl == null ? "" : furl;
                appUpdateNotes = fnotes == null ? "" : fnotes.trim();
                if (v.isEmpty() || appUpdateUrl.isEmpty()) appUpdateStatus = "В релизе нет APK-файла";
                else if (cmpVer(cur, v) < 0) appUpdateStatus = "Доступно обновление: v" + v;
                else appUpdateStatus = "У вас последняя версия (v" + cur + ")";
                updateBell();
                if (!silent) refresh(true);
            });
        }, "gh-update-check").start();
    }

    private void downloadAppUpdate() {
        if (appUpdateDownloading || appUpdateUrl == null || appUpdateUrl.isEmpty()) return;
        appUpdateDownloading = true;
        appUpdateStatus = "Скачивание… 0%";
        updateBell();
        refresh(true);
        final String url = appUpdateUrl;
        final String name = "HOMEd-Android-" + (appUpdateVersion.isEmpty() ? "latest" : appUpdateVersion) + ".apk";
        new Thread(() -> {
            String err = null;
            java.net.HttpURLConnection c = null;
            File out = null;
            try {
                File dir = new File(ctx.getFilesDir(), "updates");
                if (!dir.exists()) dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) f.delete();
                out = new File(dir, name);
                c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", "HOMEd-Android");
                c.setInstanceFollowRedirects(true);
                int total = c.getContentLength();
                java.io.InputStream is = c.getInputStream();
                java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
                byte[] buf = new byte[16 * 1024];
                int n, sum = 0, lastPct = -1;
                while ((n = is.read(buf)) >= 0) {
                    fo.write(buf, 0, n);
                    sum += n;
                    if (total > 0) {
                        int pct = (int) (sum * 100L / total);
                        if (pct >= lastPct + 10) {
                            lastPct = pct;
                            post(() -> { appUpdateStatus = "Скачивание… " + pct + "%"; refresh(true); });
                        }
                    }
                }
                fo.close();
                is.close();
            } catch (Exception e) {
                err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            } finally { if (c != null) c.disconnect(); }
            final String ferr = err;
            final File fout = out;
            post(() -> {
                appUpdateDownloading = false;
                updateBell();
                if (ferr != null || fout == null || !fout.exists() || fout.length() < 10000) {
                    appUpdateStatus = "Ошибка скачивания: " + (ferr == null ? "файл пуст" : ferr);
                    refresh(true);
                    return;
                }
                appUpdateFile = fout;
                appUpdateNotes = "";
                appUpdateStatus = "Скачано (" + (fout.length() / 1024) + " КБ) — нажмите «Установить»";
                refresh(true);
                installApk(fout);
            });
        }, "gh-update-dl").start();
    }

    private boolean appUpdateAvailable() {
        return !appUpdateVersion.isEmpty() && !appUpdateUrl.isEmpty()
                && cmpVer(currentVersionName(), appUpdateVersion) < 0;
    }

    private void updateBell() {
        if (updBell == null) return;
        if (appUpdateAvailable()) {
            updBell.setVisibility(VISIBLE);
            updBell.setText(appUpdateDownloading ? "⏳" : "🔔");
        } else {
            updBell.setVisibility(GONE);
        }
    }

    private void showUpdateDialog() {
        if (!appUpdateAvailable()) {
            new AlertDialog.Builder(ctx).setTitle("Обновление приложения")
                    .setMessage("У вас последняя версия (v" + currentVersionName() + ").")
                    .setPositiveButton("OK", null).show();
            return;
        }
        String notes = appUpdateNotes.replace("\r", "").replaceAll("(?m)^#+\\s*", "").replaceAll("(?m)^-\\s*", "• ");
        notes = notes.replaceAll("\\n{3,}", "\\n\\n");
        if (notes.length() > 700) notes = notes.substring(0, 700) + "…";
        String msg = "Доступна версия v" + appUpdateVersion + " (у вас v" + currentVersionName() + ").";
        if (!notes.isEmpty()) msg += "\n\n" + notes;
        new AlertDialog.Builder(ctx).setTitle("Доступно обновление")
                .setMessage(msg)
                .setPositiveButton("Скачать и установить", (d, w) -> downloadAppUpdate())
                .setNegativeButton("Позже", null)
                .show();
    }

    private void installApk(File f) {
        if (f == null || !f.exists()) { appUpdateStatus = "Файл обновления не найден — скачайте заново"; refresh(true); return; }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageManager pm = ctx.getPackageManager();
                if (!pm.canRequestPackageInstalls()) {
                    appUpdateStatus = "Разрешите «Установку неизвестных приложений» для HOMEd и нажмите «Установить» снова";
                    refresh(true);
                    try {
                        android.content.Intent si = new android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                android.net.Uri.parse("package:" + ctx.getPackageName()));
                        si.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(si);
                    } catch (Exception ignored) { }
                    return;
                }
            }
            android.net.Uri uri = android.net.Uri.parse("content://" + ApkProvider.AUTHORITY + "/" + f.getName());
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            it.setDataAndType(uri, "application/vnd.android.package-archive");
            it.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION | android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(it);
        } catch (Exception e) {
            appUpdateStatus = "Не удалось запустить установщик: " + e.getMessage();
            refresh(true);
        }
    }

    private void buildSettings() {
        LinearLayout card = card();
        addSettingLine(card, "Сервер", client.host() + ":" + client.port() + (client.tls() ? " (wss)" : ""));
        addSettingLine(card, "Пользователь", client.user().isEmpty() ? "—" : client.user() + (client.model.guest ? " (гость)" : ""));
        addSettingLine(card, "Состояние", Ui.statusText(client.state()));
        if (!client.model.webVersion.isEmpty()) addSettingLine(card, "HOMEd Web", client.model.webVersion);
        addSettingLine(card, "Сервисов", String.valueOf(client.model.services.size()));
        if (client.model.guest) addSettingLine(card, "Доступ", "гость: только дашборды и графики", Ui.YELLOW);
        addCard(card);

        // ---- push-уведомления ----
        addSection("Уведомления (push)");
        LinearLayout pushCard = card();
        boolean pushOn = Push.canPost(ctx);
        addSettingLine(pushCard, "Push-уведомления", pushOn ? "включены" : "выключены", pushOn ? Ui.GREEN : Ui.YELLOW);
        String tok = settings.fcmToken();
        addSettingLine(pushCard, "FCM-токен", tok == null || tok.isEmpty() ? "ещё не получен" : "получен");
        String agentText = client.pushAgentOnline ? "работает" : (client.pushAgentSeen ? "не в сети" : "не обнаружен");
        addSettingLine(pushCard, "Агент на homed", agentText, client.pushAgentOnline ? Ui.GREEN : Ui.YELLOW);
        long regAt = client.pushRegisteredAt;
        String regText = regAt > 0
                ? "да, " + new java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault()).format(new java.util.Date(regAt * 1000L))
                : "нет данных";
        addSettingLine(pushCard, "Регистрация токена", regText, regAt > 0 ? Ui.GREEN : Ui.TEXT);
        addCard(pushCard);
        if (!pushOn) {
            TextView en = actionButton("Включить уведомления");
            en.setOnClickListener(v -> {
                Push.requestEnable(ctx);
                refresh(true);
            });
            LinearLayout.LayoutParams elp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.leftMargin = Ui.dp(ctx, 4);
            elp.rightMargin = Ui.dp(ctx, 4);
            elp.bottomMargin = Ui.dp(ctx, 12);
            content.addView(en, elp);
        }
        if (!isGuest()) {
            if (pushSetup != null && (pushSetup.isRunning() || !pushSetup.state().isEmpty())) {
                LinearLayout psCard = card();
                addSettingLine(psCard, "Настройка push-агента",
                        pushSetup.isRunning() ? "идёт…" : pushSetup.state(),
                        pushSetup.isRunning() ? Ui.YELLOW : Ui.TEXT);
                if (!pushSetup.log().isEmpty()) {
                    TextView lg = Ui.tv(ctx, pushSetup.log(), 11, Ui.MUTED, false);
                    lg.setTypeface(Typeface.MONOSPACE);
                    lg.setTextIsSelectable(true);
                    lg.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
                    psCard.addView(lg);
                }
                addCard(psCard);
            }
            addHint("Агент на homed пересылает пуши HOMEd на сервер уведомлений. Ставится из приложения через сервис automation (как обновление сервисов); старые файлы агента сохраняются в бэкапе.");
            final boolean psRunning = pushSetup != null && pushSetup.isRunning();
            TextView pa = actionButton(psRunning ? "Установка агента…"
                    : (client.pushAgentOnline ? "Переустановить push-агент на homed" : "Поставить push-агент на homed"));
            LinearLayout.LayoutParams palp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            palp.leftMargin = Ui.dp(ctx, 4);
            palp.rightMargin = Ui.dp(ctx, 4);
            palp.bottomMargin = Ui.dp(ctx, 8);
            content.addView(pa, palp);
            pa.setOnClickListener(v -> { if (pushSetup != null && !pushSetup.isRunning()) choosePushAgentHost(true); });
            if (client.pushAgentOnline || client.pushAgentSeen) {
                TextView st = actionButton("Остановить push-агент на homed");
                LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.leftMargin = Ui.dp(ctx, 4);
                slp.rightMargin = Ui.dp(ctx, 4);
                slp.bottomMargin = Ui.dp(ctx, 12);
                content.addView(st, slp);
                st.setOnClickListener(v -> { if (pushSetup != null && !pushSetup.isRunning()) choosePushAgentHost(false); });
            }
        }

        LinearLayout btns = new LinearLayout(ctx);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        TextView edit = actionButton("Изменить подключение");
        edit.setOnClickListener(v -> cb.onEditSettings());
        TextView rec = actionButton("Переподключиться");
        rec.setOnClickListener(v -> cb.onReconnect());
        LinearLayout.LayoutParams lp1 = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = Ui.dp(ctx, 8);
        btns.addView(edit, lp1);
        btns.addView(rec, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams blp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = Ui.dp(ctx, 12);
        blp.leftMargin = Ui.dp(ctx, 4);
        blp.rightMargin = Ui.dp(ctx, 4);
        content.addView(btns, blp);

        // ---- плитки в системной шторке (Quick Settings) + плашка переключателей ----
        buildQsTilesSection();
        buildShadePanelSection();

        // ---- обновление приложения с GitHub Releases ----
        addSection("Обновление приложения");
        LinearLayout appCard = card();
        String curVer = currentVersionName();
        addSettingLine(appCard, "Версия приложения", "v" + curVer);
        if (!appUpdateStatus.isEmpty()) {
            boolean avail = appUpdateStatus.startsWith("Доступно");
            addSettingLine(appCard, "GitHub Releases", appUpdateStatus, avail ? Ui.YELLOW : Ui.TEXT);
        }
        if (!appUpdateNotes.isEmpty() && !appUpdateVersion.isEmpty() && cmpVer(curVer, appUpdateVersion) < 0) {
            String nt = appUpdateNotes.length() > 500 ? appUpdateNotes.substring(0, 500) + "…" : appUpdateNotes;
            TextView notes = Ui.tv(ctx, nt, 12, Ui.MUTED, false);
            notes.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 6), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
            appCard.addView(notes);
        }
        addCard(appCard);
        if (appUpdateDownloading || appUpdateChecking) {
            addHint("Подождите: " + (appUpdateDownloading ? "скачивание обновления" : "проверка обновлений") + "…");
        } else {
            boolean hasNew = !appUpdateVersion.isEmpty() && cmpVer(curVer, appUpdateVersion) < 0 && !appUpdateUrl.isEmpty();
            if (hasNew) {
                TextView dl = actionButton(appUpdateFile != null && appUpdateFile.exists()
                        ? "Установить v" + appUpdateVersion : "Скачать и установить v" + appUpdateVersion);
                dl.setOnClickListener(v -> {
                    if (appUpdateFile != null && appUpdateFile.exists()) installApk(appUpdateFile);
                    else downloadAppUpdate();
                });
                LinearLayout.LayoutParams dlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                dlp.leftMargin = Ui.dp(ctx, 4);
                dlp.rightMargin = Ui.dp(ctx, 4);
                dlp.bottomMargin = Ui.dp(ctx, 8);
                content.addView(dl, dlp);
            }
            TextView chkApp = actionButton("Проверить обновления приложения (GitHub)");
            chkApp.setOnClickListener(v -> checkAppUpdate());
            LinearLayout.LayoutParams alp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.leftMargin = Ui.dp(ctx, 4);
            alp.rightMargin = Ui.dp(ctx, 4);
            alp.bottomMargin = Ui.dp(ctx, 12);
            content.addView(chkApp, alp);
        }

        if (!isGuest()) {
        addSection("Сервисы HOMEd");
        LinearLayout card2 = card();
        List<Model.Service> list = new ArrayList<>(client.model.serviceList());
        Collections.sort(list, (a, b) -> a.key.compareToIgnoreCase(b.key));
        final java.util.LinkedHashSet<String> updPkgs = new java.util.LinkedHashSet<>();
        final java.util.LinkedHashMap<String, String> updPkgLabels = new java.util.LinkedHashMap<>();
        final java.util.LinkedHashMap<String, java.util.LinkedHashMap<String, String>> updByHost = new java.util.LinkedHashMap<>();
        if (list.isEmpty()) {
            addSettingLine(card2, "Пока нет данных", "");
        } else {
            for (Model.Service s : list) {
                boolean dev = Model.isDeviceService(s.name);
                String count;
                if (dev) count = s.devices.size() + " устр.";
                else if ("automation".equals(s.name)) count = "автоматизаций: " + s.automations.length();
                else count = "";
                String ver = s.version == null ? "" : s.version.trim();
                String latest = latestFor(s);
                boolean hasUpd = !ver.isEmpty() && latest != null && cmpVer(ver, latest) < 0;
                String right;
                if (hasUpd) {
                    right = ver + " → " + latest;
                    String pk = pkgFor(s);
                    updPkgs.add(pk);
                    if (!updPkgLabels.containsKey(pk)) updPkgLabels.put(pk, ver + " → " + latest);
                    String host = s.instance == null ? "" : s.instance;
                    java.util.LinkedHashMap<String, String> hp = updByHost.get(host);
                    if (hp == null) { hp = new java.util.LinkedHashMap<>(); updByHost.put(host, hp); }
                    if (!hp.containsKey(pk)) hp.put(pk, ver + " → " + latest);
                } else if (!ver.isEmpty()) {
                    right = "v" + ver + (count.isEmpty() ? "" : "  ·  " + count);
                } else {
                    right = count;
                }
                addSettingLine(card2, (s.online ? "● " : "○ ") + (s.instance != null ? s.name + " · " + s.instance : s.name),
                        right, hasUpd ? Ui.YELLOW : (s.online ? Ui.GREEN : Ui.RED));
            }
        }
        addCard(card2);

        // ---- обновления сервисов (сверка с репозиторием HOMEd) ----
                String updSummary;
                if (updatesChecking) updSummary = "Проверка…";
                else if (latestPkgVersions == null) updSummary = updatesStatus.isEmpty() ? "не проверялись" : updatesStatus;
                else {
                    String when = new java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault())
                            .format(new java.util.Date(latestPkgCheckedAt));
                    updSummary = updPkgs.isEmpty()
                            ? "все актуальны · проверено " + when
                            : "доступно: " + updPkgs.size() + " · проверено " + when;
                }
                LinearLayout upCard = card();
                addSettingLine(upCard, "Обновления сервисов", updSummary, updPkgs.isEmpty() ? Ui.TEXT : Ui.YELLOW);
                addCard(upCard);
                TextView chk = actionButton(updatesChecking ? "Проверяется…" : "Проверить обновления");
                LinearLayout.LayoutParams clp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.leftMargin = Ui.dp(ctx, 4);
                clp.rightMargin = Ui.dp(ctx, 4);
                clp.bottomMargin = Ui.dp(ctx, 12);
                content.addView(chk, clp);
                chk.setOnClickListener(v -> checkUpdates());
        
                if (!updPkgs.isEmpty() && !updRunning) {
                    LinearLayout howCard = card();
                    TextView hint2 = Ui.tv(ctx, "Выберите хост, затем отметьте пакеты для обновления. Обновление выполняется на выбранном хосте через его сервис automation (временная автоматизация с shell-командой от root; после завершения удаляется).", 12, Ui.MUTED, false);
                    hint2.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 6));
                    howCard.addView(hint2);
                    for (final String host : updByHost.keySet()) {
                        final java.util.LinkedHashMap<String, String> hp = updByHost.get(host);
                        LinearLayout row = new LinearLayout(ctx);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                        row.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 11), Ui.dp(ctx, 12), Ui.dp(ctx, 11));
                        String hNote = "";
                        Model.Service has = automationForHost(host);
                        if (has == null) hNote = "  · только вручную";
                        else if (has.version != null && !has.version.isEmpty() && cmpVer(has.version, MIN_AUTOMATION_UPDATE_VERSION) < 0)
                            hNote = "  · automation " + has.version + ", только вручную";
                        row.addView(Ui.tv(ctx, "Хост: " + hostLabel(host) + hNote, 14, Ui.TEXT, true), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        row.addView(Ui.tv(ctx, hp.size() + (hp.size() == 1 ? " пакет" : " пакета") + " ▾", 13, Ui.ACCENT, true));
                        row.setOnClickListener(v -> showHostPackagesDialog(host, hp));
                        howCard.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    }
                    addCard(howCard);
                }
                if (updRunning || !updLog.isEmpty()) {
                    LinearLayout runCard = card();
                    addSettingLine(runCard, "Обновление на сервере",
                            updRunning ? "идёт…" : (updRunState.isEmpty() ? "—" : updRunState),
                            updRunning ? Ui.YELLOW : Ui.TEXT);
                    if (!updLog.isEmpty()) {
                        TextView lg = Ui.tv(ctx, updLog, 11, Ui.MUTED, false);
                        lg.setTypeface(android.graphics.Typeface.MONOSPACE);
                        lg.setTextIsSelectable(true);
                        lg.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
                        runCard.addView(lg);
                    }
                    addCard(runCard);
                }
        }

        addHint("HOMEd Android " + currentVersionName() + " · протокол homed-web (WebSocket + MQTT-топики)");
    }

    /** Выбор хоста (инстанса automation) и запуск установки/остановки push-агента. */
    private void choosePushAgentHost(final boolean install) {
        if (isGuest()) return;
        List<Model.Service> cands = PushSetup.automationServices(client);
        if (cands.isEmpty()) {
            new AlertDialog.Builder(ctx).setTitle("Нет сервиса automation")
                    .setMessage("Для установки push-агента из приложения на homed должен работать сервис homed-automation (он выполняет shell-команды от root). Проверьте, что он онлайн.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        final List<Model.Service> good = new ArrayList<>();
        for (Model.Service s : cands) {
            String ver = s.version == null ? "" : s.version.trim();
            if (!ver.isEmpty() && cmpVer(ver, MIN_AUTOMATION_UPDATE_VERSION) < 0) continue;
            good.add(s);
        }
        if (good.isEmpty()) {
            new AlertDialog.Builder(ctx).setTitle("Старый homed-automation")
                    .setMessage("Сервис automation на homed старше " + MIN_AUTOMATION_UPDATE_VERSION + " и не умеет запускать команды по сцене. Обновите homed-automation на homed (например, раздел «Сервисы HOMEd» → обновления) и повторите.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        if (good.size() == 1) {
            onPushHostChosen(good.get(0), install);
            return;
        }
        CharSequence[] items = new CharSequence[good.size()];
        for (int i = 0; i < good.size(); i++) {
            Model.Service s = good.get(i);
            items[i] = (s.instance == null || s.instance.isEmpty()) ? "основной хост" : s.instance;
        }
        new AlertDialog.Builder(ctx)
                .setTitle(install ? "На каком homed ставить агента?" : "На каком homed остановить агента?")
                .setItems(items, (d, w) -> onPushHostChosen(good.get(w), install))
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void onPushHostChosen(final Model.Service as, final boolean install) {
        if (pushSetup == null) return;
        if (!install) {
            new AlertDialog.Builder(ctx).setTitle("Остановить push-агент на homed?")
                    .setMessage("Хост: " + hostLabel(as.instance) + "\nСервис агента будет остановлен и отключён; файлы в /root/homed-push останутся (agent.json — в бэкапе). Пуши HOMEd перестанут приходить до повторной установки.")
                    .setPositiveButton("Остановить", (d, w) -> { pushSetup.startStop(as); refresh(true); })
                    .setNegativeButton("Отмена", null).show();
            return;
        }
        final String dev = (android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL).trim();
        final EditText et = new EditText(ctx);
        et.setSingleLine(true);
        et.setText(dev);
        et.setHint("имя установки (например, дом или телефон)");
        int pad = Ui.dp(ctx, 16);
        et.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(ctx)
                .setTitle("Поставить push-агент на homed?")
                .setMessage("Хост: " + hostLabel(as.instance) + "\nПриложение заведёт установку на сервере push и поставит агента на homed через сервис automation. Существующие файлы агента сохранятся в бэкапе.")
                .setView(et)
                .setPositiveButton("Поставить", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) name = dev;
                    pushSetup.startInstall(as, name, dev);
                    refresh(true);
                })
                .setNegativeButton("Отмена", null).show();
    }

    // ------------------------------------------------------------------ плитки в шторке (Quick Settings)

    private static final String[] QS_TILE_CLASSES = {
            "ru.community.homed.HomedTile1", "ru.community.homed.HomedTile2",
            "ru.community.homed.HomedTile3", "ru.community.homed.HomedTile4"};

    private boolean qsScrollPending = false;

    /** Открыть настройки сразу на разделе «Плитки в шторке» (из плитки шторки / по пушу и т.п.). */
    public void openQsSection() {
        if (isGuest()) return;
        setTab("settings");
        qsScrollPending = true;
        postDelayed(this::scrollToQsSection, 600);
    }

    private void scrollToQsSection() {
        if (pager == null) return;
        PageVH vh = holderFor(pager.getCurrentItem());
        if (vh == null) { postDelayed(this::scrollToQsSection, 300); return; }
        ViewGroup contentView = vh.scrollView.getChildCount() > 0 && vh.scrollView.getChildAt(0) instanceof ViewGroup
                ? (ViewGroup) vh.scrollView.getChildAt(0) : null;
        if (contentView == null) { postDelayed(this::scrollToQsSection, 300); return; }
        View target = contentView.findViewWithTag("qs_section");
        if (target == null) {
            // страница ещё не перестроилась на «Настройки» — подождём
            postDelayed(this::scrollToQsSection, 300);
            return;
        }
        qsScrollPending = false;
        int y = 0;
        View v = target;
        while (v != null && v != contentView) {
            y += v.getTop();
            android.view.ViewParent par = v.getParent();
            v = par instanceof View ? (View) par : null;
        }
        vh.scrollView.scrollTo(0, Math.max(0, y - Ui.dp(ctx, 8)));
    }

    private void buildQsTilesSection() {
        if (android.os.Build.VERSION.SDK_INT < 24 || isGuest()) return;
        addSection("Плитки в шторке");
        if (content.getChildCount() > 0) content.getChildAt(content.getChildCount() - 1).setTag("qs_section");
        LinearLayout qsCard = card();
        for (int slot = 1; slot <= QsTiles.SLOTS; slot++) {
            String key = QsTiles.keyOf(ctx, slot);
            boolean bound = key != null && !key.isEmpty();
            String title = bound ? QsTiles.titleOf(ctx, slot) : "";
            if (title == null || title.isEmpty()) title = bound ? "назначен" : "выбрать ›";
            else title = title + "  ›";
            addQsSlotRow(qsCard, "Плитка " + slot, title, bound, slot);
        }
        addCard(qsCard);
    }

    private void addQsSlotRow(LinearLayout card, String label, String value, boolean bound, final int slot) {
        if (card.getChildCount() > 0) {
            View line = new View(ctx);
            line.setBackgroundColor(0xFF232B36);
            LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lp.leftMargin = Ui.dp(ctx, 12);
            lp.rightMargin = Ui.dp(ctx, 12);
            card.addView(line, lp);
        }
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(ctx, 12);
        row.setPadding(pad, Ui.dp(ctx, 11), pad, Ui.dp(ctx, 11));
        row.addView(Ui.tv(ctx, label, 14, Ui.MUTED, false), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (bound) {
            android.widget.ImageView ic = new android.widget.ImageView(ctx);
            ic.setImageResource(ShadePanel.iconRes(QsTiles.iconOfCh(ctx, slot)));
            ic.setColorFilter(ShadePanel.iconOnColor(QsTiles.iconOfCh(ctx, slot)));
            LinearLayout.LayoutParams ilp = Ui.lp(Ui.dp(ctx, 20), Ui.dp(ctx, 20));
            ilp.rightMargin = Ui.dp(ctx, 6);
            row.addView(ic, ilp);
        }
        TextView v = Ui.tv(ctx, value, 14, Ui.ACCENT, bound);
        v.setGravity(Gravity.END);
        row.addView(v);
        row.setOnClickListener(view -> openQsSlotDialog(slot));
        card.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void openQsSlotDialog(final int slot) {
        String key = QsTiles.keyOf(ctx, slot);
        boolean bound = key != null && !key.isEmpty();
        String title = QsTiles.titleOf(ctx, slot);
        String titleText = bound && title != null && !title.isEmpty() ? ": " + title : "";
        final List<String> items = new ArrayList<>();
        items.add(bound ? "Сменить переключатель" : "Выбрать переключатель");
        if (bound) items.add("Сменить иконку");
        items.add("Добавить плитку в шторку");
        if (bound) items.add("Убрать переключатель");
        new AlertDialog.Builder(ctx)
                .setTitle("Плитка " + slot + titleText)
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    String a = items.get(w);
                    if (a.startsWith("Добавить")) requestAddQsTile(slot);
                    else if (a.startsWith("Убрать")) { QsTiles.unbind(ctx, slot); refresh(true); }
                    else if (a.startsWith("Сменить иконку")) openQsIconDialog(slot, false);
                    else pickQsEntity(slot);
                })
                .show();
    }

    private interface OnTogglePicked { void picked(Tile.Card c); }

    private void pickQsEntity(final int slot) {
        pickToggleCard("Переключатель для плитки " + slot, c -> bindQsSlot(slot, c));
    }

    private void pickPanelEntity(final int slot) {
        pickToggleCard("Переключатель для ячейки " + slot, c -> bindPanelSlot(slot, c));
    }

    private void pickToggleCard(final String dlgTitle, final OnTogglePicked cb) {
        final List<Tile.Card> cand = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (Tile.Card c : allCardsUniversal()) {
            if (c == null || c.key == null || !Tile.isToggle(c)) continue;
            if (seen.add(c.key)) cand.add(c);
        }
        if (cand.isEmpty()) {
            new AlertDialog.Builder(ctx).setTitle("Переключатели")
                    .setMessage("В HOMEd не найдено переключателей (свет, розетки, выключатели).")
                    .setPositiveButton("OK", null).show();
            return;
        }
        final List<String> labels = new ArrayList<>();
        for (Tile.Card c : cand) labels.add(Tile.title(c, client.model));
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 4), Ui.dp(ctx, 16), 0);
        EditText search = new EditText(ctx);
        search.setHint("Поиск по названию…");
        search.setHintTextColor(Ui.MUTED);
        search.setTextColor(Ui.TEXT);
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
        search.setBackground(Ui.bgStroke(Ui.FIELD, 0xFF2C3542, 10, 1, ctx));
        box.addView(search);
        ScrollView sv = new ScrollView(ctx);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        final List<View> rows = new ArrayList<>();
        final List<String> hay = new ArrayList<>();
        final AlertDialog[] dlg = new AlertDialog[1];
        for (int i = 0; i < cand.size(); i++) {
            final Tile.Card c = cand.get(i);
            TextView row = Ui.tv(ctx, labels.get(i), 15, Ui.TEXT, false);
            row.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 11), Ui.dp(ctx, 8), Ui.dp(ctx, 11));
            row.setOnClickListener(v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                cb.picked(c);
            });
            rows.add(row);
            hay.add(labels.get(i).toLowerCase(Locale.getDefault()));
            list.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        sv.addView(list);
        LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(ctx, 360));
        slp.topMargin = Ui.dp(ctx, 8);
        box.addView(sv, slp);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString().trim().toLowerCase(Locale.getDefault());
                for (int i = 0; i < rows.size(); i++) {
                    rows.get(i).setVisibility(q.isEmpty() || hay.get(i).contains(q) ? VISIBLE : GONE);
                }
            }
        });
        dlg[0] = new AlertDialog.Builder(ctx)
                .setTitle(dlgTitle + " (" + cand.size() + ")")
                .setView(box)
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ---- плашка-уведомление с несколькими переключателями ----

    private void showDeviceControlsHelp() {
        new AlertDialog.Builder(ctx)
                .setTitle("Пульт устройств Android")
                .setMessage("Android 11+: Настройки телефона → Уведомления и строка состояния → «Управление устройствами» (Device controls) → включить и выбрать HAMSTERd.\n\n"
                        + "В пульте используются те же 8 ячеек, что и в плашке. На Android 14+ у ячейки есть «Добавить в пульт устройств» — система сама предложит добавить.")
                .setPositiveButton("OK", null)
                .show();
    }

    private void buildShadePanelSection() {
        if (android.os.Build.VERSION.SDK_INT < 24 || isGuest()) return;
        addSection("Плашка в шторке");
        LinearLayout pCard = card();
        final boolean enabled = ShadePanel.isEnabled(ctx);
        addSettingLine(pCard, "Плашка в уведомлениях", enabled ? "включена" : "выключена",
                enabled ? Ui.GREEN : Ui.MUTED);
        // делаем строку кликабельной: переключаем плашку
        if (pCard.getChildCount() > 0) {
            View last = pCard.getChildAt(pCard.getChildCount() - 1);
            last.setClickable(true);
            last.setOnClickListener(v -> toggleShadePanel());
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            addSettingLine(pCard, "Пульт устройств Android", "эти же ячейки ›", Ui.ACCENT);
            if (pCard.getChildCount() > 0) {
                View last = pCard.getChildAt(pCard.getChildCount() - 1);
                last.setClickable(true);
                last.setOnClickListener(v -> showDeviceControlsHelp());
            }
        }
        for (int slot = 1; slot <= QsTiles.PANEL_SLOTS; slot++) {
            int ch = QsTiles.PANEL_BASE + slot;
            boolean bound = QsTiles.hasBindingCh(ctx, ch);
            String title = QsTiles.titleOfCh(ctx, ch);
            if (title == null || title.isEmpty()) title = bound ? "назначен" : "выбрать ›";
            else title = title + "  ›";
            addPanelSlotRow(pCard, "Ячейка " + slot, title, bound, slot);
        }
        addCard(pCard);
    }

    private void toggleShadePanel() {
        boolean en = ShadePanel.isEnabled(ctx);
        if (!en && !Push.canPost(ctx)) {
            Push.requestEnable(ctx);
            android.widget.Toast.makeText(ctx,
                    "Разрешите уведомления для HAMSTERd — потом включите плашку",
                    android.widget.Toast.LENGTH_LONG).show();
            refresh(true);
            return;
        }
        ShadePanel.setEnabled(ctx, !en);
        refresh(true);
    }

    private void addPanelSlotRow(LinearLayout card, String label, String value, boolean bound, final int slot) {
        if (card.getChildCount() > 0) {
            View line = new View(ctx);
            line.setBackgroundColor(0xFF232B36);
            LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lp.leftMargin = Ui.dp(ctx, 12);
            lp.rightMargin = Ui.dp(ctx, 12);
            card.addView(line, lp);
        }
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(ctx, 12);
        row.setPadding(pad, Ui.dp(ctx, 11), pad, Ui.dp(ctx, 11));
        row.addView(Ui.tv(ctx, label, 14, Ui.MUTED, false), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        int ch = QsTiles.PANEL_BASE + slot;
        if (bound) {
            android.widget.ImageView ic = new android.widget.ImageView(ctx);
            ic.setImageResource(ShadePanel.iconRes(QsTiles.iconOfCh(ctx, ch)));
            ic.setColorFilter(ShadePanel.iconOnColor(QsTiles.iconOfCh(ctx, ch)));
            LinearLayout.LayoutParams ilp = Ui.lp(Ui.dp(ctx, 20), Ui.dp(ctx, 20));
            ilp.rightMargin = Ui.dp(ctx, 6);
            row.addView(ic, ilp);
        }
        TextView v = Ui.tv(ctx, value, 14, Ui.ACCENT, bound);
        v.setGravity(Gravity.END);
        row.addView(v);
        row.setOnClickListener(view -> openPanelSlotDialog(slot));
        card.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void openPanelSlotDialog(final int slot) {
        final int ch = QsTiles.PANEL_BASE + slot;
        boolean bound = QsTiles.hasBindingCh(ctx, ch);
        String title = QsTiles.titleOfCh(ctx, ch);
        String titleText = bound && title != null && !title.isEmpty() ? ": " + title : "";
        final List<String> items = new ArrayList<>();
        items.add(bound ? "Сменить переключатель" : "Выбрать переключатель");
        if (bound) items.add("Сменить иконку");
        if (bound && android.os.Build.VERSION.SDK_INT >= 34) items.add("Добавить в пульт устройств");
        if (bound) items.add("Убрать из плашки");
        new AlertDialog.Builder(ctx)
                .setTitle("Ячейка " + slot + titleText)
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    String a = items.get(w);
                    if (a.startsWith("Убрать")) {
                        QsTiles.unbindCh(ctx, ch);
                        ShadePanel.refresh(ctx);
                        refresh(true);
                    } else if (a.startsWith("Добавить в пульт")) {
                        HomedControlsService.suggestControl(ctx, slot);
                    } else if (a.startsWith("Сменить иконку")) {
                        openPanelIconDialog(slot);
                    } else {
                        pickPanelEntity(slot);
                    }
                })
                .show();
    }

    private void bindPanelSlot(final int slot, final Tile.Card c) {
        if (c == null || c.key == null) return;
        final int ch = QsTiles.PANEL_BASE + slot;
        int other = QsTiles.slotOfKeyCh(ctx, c.key, QsTiles.PANEL_BASE, QsTiles.PANEL_SLOTS);
        if (other > 0 && other != ch) QsTiles.unbindCh(ctx, other);
        String title = Tile.title(c, client.model);
        String icon = QsTiles.iconOfCh(ctx, ch);
        if (icon == null || icon.isEmpty()) icon = "default";
        QsTiles.bindCh(ctx, ch, c.key, title, Tile.isOn(c), icon);
        ShadePanel.refresh(ctx);
        refresh(true);
        openPanelIconDialog(slot);
    }

    private void openPanelIconDialog(final int slot) {
        final int ch = QsTiles.PANEL_BASE + slot;
        if (!QsTiles.hasBindingCh(ctx, ch)) return;
        final String[] labels = new String[ShadePanel.ICON_KEYS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = ShadePanel.ICON_LABELS[i];
        int cur = ShadePanel.iconIndex(QsTiles.iconOfCh(ctx, ch));
        new AlertDialog.Builder(ctx)
                .setTitle("Иконка для ячейки " + slot)
                .setSingleChoiceItems(labels, cur, (d, w) -> {
                    if (w < 0 || w >= ShadePanel.ICON_KEYS.length) return;
                    QsTiles.bindCh(ctx, ch, QsTiles.keyOfCh(ctx, ch), QsTiles.titleOfCh(ctx, ch),
                            QsTiles.onOfCh(ctx, ch), ShadePanel.ICON_KEYS[w]);
                    ShadePanel.refresh(ctx);
                    refresh(true);
                    d.dismiss();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void bindQsSlot(final int slot, Tile.Card c) {
        if (c == null || c.key == null) return;
        int other = QsTiles.slotOfKey(ctx, c.key);
        if (other > 0 && other != slot) QsTiles.unbind(ctx, other);
        String title = Tile.title(c, client.model);
        QsTiles.bind(ctx, slot, c.key, title, Tile.isOn(c));
        refresh(true);
        openQsIconDialog(slot, true);
    }

    private void openQsIconDialog(final int slot, final boolean askAdd) {
        if (!QsTiles.hasBinding(ctx, slot)) return;
        final String[] labels = new String[ShadePanel.ICON_KEYS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = ShadePanel.ICON_LABELS[i];
        int cur = ShadePanel.iconIndex(QsTiles.iconOfCh(ctx, slot));
        new AlertDialog.Builder(ctx)
                .setTitle("Иконка для плитки " + slot)
                .setSingleChoiceItems(labels, cur, (d, w) -> {
                    d.dismiss();
                    if (w < 0 || w >= ShadePanel.ICON_KEYS.length) return;
                    QsTiles.bindCh(ctx, slot, QsTiles.keyOfCh(ctx, slot), QsTiles.titleOfCh(ctx, slot),
                            QsTiles.onOfCh(ctx, slot), ShadePanel.ICON_KEYS[w]);
                    refresh(true);
                    if (askAdd) showAddTileDialog(slot);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void showAddTileDialog(final int slot) {
        new AlertDialog.Builder(ctx)
                .setTitle("Плитка " + slot)
                .setMessage("Назначен переключатель «" + QsTiles.titleOf(ctx, slot) + "».\nДобавить плитку в шторку?")
                .setPositiveButton("Добавить в шторку", (d, w) -> requestAddQsTile(slot))
                .setNegativeButton("Позже", null)
                .show();
    }

    private void requestAddQsTile(final int slot) {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            try {
                android.app.StatusBarManager sbm =
                        (android.app.StatusBarManager) ctx.getSystemService(Context.STATUS_BAR_SERVICE);
                String title = QsTiles.titleOf(ctx, slot);
                if (title == null || title.isEmpty()) title = "HAMSTERd";
                android.content.ComponentName cn =
                        new android.content.ComponentName(ctx.getPackageName(), QS_TILE_CLASSES[slot - 1]);
                android.graphics.drawable.Icon icon =
                        android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_qs_tile);
                if (sbm != null) {
                    sbm.requestAddTileService(cn, title, icon, ctx.getMainExecutor(), result -> {
                        int r = result == null ? -1 : result;
                        String msg;
                        if (r == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED) msg = "Плитка добавлена в шторку";
                        else if (r == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) msg = "Плитка уже есть в шторке";
                        else if (r == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED) msg = "Плитка не добавлена";
                        else msg = "Не удалось добавить плитку — добавьте вручную: шторка → Изменить";
                        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show();
                    });
                    return;
                }
            } catch (Throwable t) {
                Log.d("HOMEd", "requestAddTileService: " + t);
            }
        }
        android.widget.Toast.makeText(ctx,
                "Откройте шторку → «Изменить» и перетащите плитку HAMSTERd",
                android.widget.Toast.LENGTH_LONG).show();
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.bg(Ui.CARD, 14, ctx));
        return c;
    }

    private void addCard(LinearLayout card) {
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(ctx, 4);
        lp.rightMargin = Ui.dp(ctx, 4);
        lp.bottomMargin = Ui.dp(ctx, 12);
        content.addView(card, lp);
    }

    private void addSettingLine(LinearLayout card, String label, String value) {
        addSettingLine(card, label, value, Ui.TEXT);
    }

    private void addSettingLine(LinearLayout card, String label, String value, int valueColor) {
        if (card.getChildCount() > 0) {
            View line = new View(ctx);
            line.setBackgroundColor(0xFF232B36);
            LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lp.leftMargin = Ui.dp(ctx, 12);
            lp.rightMargin = Ui.dp(ctx, 12);
            card.addView(line, lp);
        }
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(ctx, 12);
        row.setPadding(pad, Ui.dp(ctx, 11), pad, Ui.dp(ctx, 11));
        row.addView(Ui.tv(ctx, label, 14, Ui.MUTED, false), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.tv(ctx, value == null ? "" : value, 14, valueColor, true);
        v.setGravity(Gravity.END);
        row.addView(v);
        card.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView actionButton(String text) {
        TextView b = Ui.tv(ctx, text, 14, Ui.ACCENT, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12));
        b.setBackground(Ui.bgStroke(Ui.CARD, Ui.ACCENT, 12, 1, ctx));
        return b;
    }
}
