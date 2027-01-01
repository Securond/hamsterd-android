package ru.community.homed;

import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Визуальный редактор автоматизаций HOMEd (v2, по дизайну GPT Sol):
 * один экран-поток «КОГДА → ПРИ УСЛОВИЯХ → ВЫПОЛНИТЬ», карточки с раскрытием на месте,
 * bottom-sheet пикеры, шаблоны, «Выполнять после» (triggerName), валидация и защита черновика.
 */
public class AutomationEditor {
    interface StrCb { void on(String s); }
    interface VoidCb { void run(); }

    public static class PropRef {
        Model.Device dev;
        Model.Service svc;
        String endpointStr;
        String property;
        String title;
        JSONObject option;
    }

    static class DevItem {
        Model.Device dev;
        Model.Service svc;
        String label;
    }

    private static final String[] OP_KEYS = {"equals", "differs", "above", "below", "between", "outside", "changes", "updates"};
    private static final String[] OP_LABELS = {"равно (=)", "не равно (≠)", "выше (>)", "ниже (<)", "в диапазоне", "вне диапазона", "изменилось на", "обновилось"};
    private static final String[] COND_OP_KEYS = {"equals", "differs", "above", "below", "between", "outside"};
    private static final String[] COND_OP_LABELS = {"равно (=)", "не равно (≠)", "выше (>)", "ниже (<)", "в диапазоне", "вне диапазона"};

    private final Context ctx;
    private final HomedClient client;
    private final Model model;
    private final Model.Service svc;
    private final Settings settings;
    private final Runnable onClose;
    private final Collator collator = Collator.getInstance(new Locale("ru"));

    private JSONObject data;
    private String uuid;
    private JSONArray triggers;
    private JSONArray conditions;
    private JSONArray actions;
    private boolean active;
    private boolean log;
    private String mode;

    private boolean dirty = false;
    private boolean suppress = false;
    private EditText nameEt;
    private TextView dirtyView;
    private LinearLayout content;
    private ScrollView scroll;
    private View root;

    // раскрытая карточка: kind 0=trigger 1=condition 2=action, idx — индекс в массиве
    private int expKind = -1;
    private int expIdx = -1;
    private boolean extrasOpen = false;

    // ------------------------------------------------------------------ entry

    private AutomationEditor(Context ctx, HomedClient client, Model.Service svc, JSONObject automation, Runnable onClose) {
        this.ctx = ctx;
        this.client = client;
        this.model = client.model;
        this.svc = svc;
        this.onClose = onClose;
        this.settings = new Settings(ctx);
        if (automation == null) {
            data = new JSONObject();
            uuid = "";
            active = true;
            log = false;
            mode = "parallel";
        } else {
            try { data = new JSONObject(automation.toString()); } catch (Exception e) { data = new JSONObject(); }
            uuid = automation.optString("uuid", "");
            active = automation.optBoolean("active", true);
            log = automation.optBoolean("log", false);
            mode = automation.optString("mode", "parallel");
        }
        triggers = copyArray(data.optJSONArray("triggers"));
        conditions = copyArray(data.optJSONArray("conditions"));
        actions = copyArray(data.optJSONArray("actions"));
        if ((uuid == null || uuid.isEmpty()) && triggers.length() > 0) {
            expKind = 0;
            expIdx = 0;
        }
    }

    public static View build(Context ctx, HomedClient client, Model.Service svc, JSONObject automation, Runnable onClose) {
        AutomationEditor ed = new AutomationEditor(ctx, client, svc, automation, onClose);
        return ed.create();
    }

    public interface DetailHost {
        void edit();
        void duplicate();
        void delete();
        void toggle();
        void run();
    }

    /** Экран детали автоматизации: сводка потока + действия. */
    public static View buildDetail(final Context ctx, HomedClient client, final Model.Service svc,
                                   final JSONObject automation, final DetailHost host, final Runnable onBack) {
        AutomationEditor ed = new AutomationEditor(ctx, client, svc, automation, () -> { });
        LinearLayout rootBox = new LinearLayout(ctx);
        rootBox.setOrientation(LinearLayout.VERTICAL);
        rootBox.setBackgroundColor(Ui.BG);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 6));
        TextView back = Ui.tv(ctx, "‹ Назад", 15, Ui.ACCENT, true);
        back.setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 8));
        back.setOnClickListener(v -> onBack.run());
        top.addView(back);
        TextView title = Ui.tv(ctx, automation.optString("name", ""), 16, Ui.TEXT, true);
        title.setMaxLines(2);
        top.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView editIco = Ui.tv(ctx, "✎", 18, Ui.ACCENT, true);
        editIco.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 6), Ui.dp(ctx, 6), Ui.dp(ctx, 6));
        editIco.setOnClickListener(v -> host.edit());
        top.addView(editIco);
        rootBox.addView(top);

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 4), Ui.dp(ctx, 12), Ui.dp(ctx, 24));
        scroll.addView(content);
        rootBox.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        boolean active = automation.optBoolean("active", true);
        // статус
        LinearLayout st = new LinearLayout(ctx);
        st.setOrientation(LinearLayout.VERTICAL);
        st.setBackground(Ui.bg(Ui.CARD, 14, ctx));
        st.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
        TextView status = Ui.tv(ctx, active ? "● Включена" : "○ Выключена", 15, active ? Ui.GREEN : Ui.MUTED, true);
        st.addView(status);
        long lt = automation.optLong("lastTriggered", 0);
        TextView last = Ui.tv(ctx, lt > 0 ? "Последний запуск: " + new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(new java.util.Date(lt)) : "Нет данных о запуске", 12, Ui.MUTED, false);
        last.setPadding(0, Ui.dp(ctx, 4), 0, 0);
        st.addView(last);
        st.addView(Ui.tv(ctx, "Режим: " + ed.modeLabel(automation.optString("mode", "parallel")) + " · логирование: " + (automation.optBoolean("log", false) ? "вкл" : "выкл"), 12, Ui.MUTED, false));
        LinearLayout.LayoutParams stlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.bottomMargin = Ui.dp(ctx, 10);
        content.addView(st, stlp);

        // поток
        addDetailSection(content, ctx, "Когда", automation.optJSONArray("triggers"), ed, 0);
        addDetailSection(content, ctx, "При условиях", automation.optJSONArray("conditions"), ed, 1);
        addDetailSection(content, ctx, "Выполнить", automation.optJSONArray("actions"), ed, 2);

        // кнопки
        boolean hasScene = false;
        JSONArray tr = automation.optJSONArray("triggers");
        if (tr != null) for (int i = 0; i < tr.length(); i++) {
            JSONObject t = tr.optJSONObject(i);
            if (t != null && "scene".equals(t.optString("type", ""))) { hasScene = true; break; }
        }
        LinearLayout btns = new LinearLayout(ctx);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        TextView editBtn = detailBtn(ctx, "✎  Редактировать", Ui.ACCENT);
        editBtn.setOnClickListener(v -> host.edit());
        LinearLayout.LayoutParams blp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp.rightMargin = Ui.dp(ctx, 6);
        btns.addView(editBtn, blp);
        TextView tgl = detailBtn(ctx, active ? "Выключить" : "Включить", Ui.TEXT);
        tgl.setOnClickListener(v -> host.toggle());
        btns.addView(tgl, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams rlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Ui.dp(ctx, 4);
        content.addView(btns, rlp);

        LinearLayout btns2 = new LinearLayout(ctx);
        btns2.setOrientation(LinearLayout.HORIZONTAL);
        if (hasScene) {
            TextView run = detailBtn(ctx, "▶  Запустить", Ui.ACCENT);
            run.setOnClickListener(v -> host.run());
            LinearLayout.LayoutParams lp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = Ui.dp(ctx, 6);
            btns2.addView(run, lp);
        }
        TextView dup = detailBtn(ctx, "Дублировать", Ui.TEXT);
        dup.setOnClickListener(v -> host.duplicate());
        LinearLayout.LayoutParams dlp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dlp.rightMargin = Ui.dp(ctx, 6);
        btns2.addView(dup, dlp);
        TextView del = detailBtn(ctx, "Удалить", Ui.RED);
        del.setOnClickListener(v -> host.delete());
        btns2.addView(del, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams r2 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2.topMargin = Ui.dp(ctx, 6);
        content.addView(btns2, r2);

        if (!hasScene) {
            TextView hint = Ui.tv(ctx, "Для ручного запуска добавьте в триггеры «Сцена» — тогда появится кнопка «▶ Запустить».", 11, Ui.MUTED, false);
            hint.setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 10), Ui.dp(ctx, 4), 0);
            content.addView(hint);
        }
        return rootBox;
    }

    private static void addDetailSection(LinearLayout content, Context ctx, String title, JSONArray arr, AutomationEditor ed, int kind) {
        TextView h = Ui.tv(ctx, title.toUpperCase(Locale.getDefault()), 12, Ui.MUTED, true);
        h.setLetterSpacing(0.08f);
        h.setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 12), Ui.dp(ctx, 4), Ui.dp(ctx, 6));
        content.addView(h);
        if (arr == null || arr.length() == 0) {
            TextView e = Ui.tv(ctx, kind == 1 ? "Нет условий — срабатывать всегда." : "—", 12, Ui.MUTED, false);
            e.setPadding(Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6), Ui.dp(ctx, 4));
            content.addView(e);
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            boolean enabled = it.optBoolean("active", true);
            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(Ui.bg(Ui.CARD, 12, ctx));
            box.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
            StringBuilder sb = new StringBuilder();
            sb.append(i + 1).append(". ").append(ed.describe(it, kind));
            if (!enabled) sb.append("  · отключено");
            TextView t = Ui.tv(ctx, sb.toString(), 14, Ui.TEXT, false);
            if (!enabled) t.setAlpha(0.55f);
            box.addView(t);
            LinearLayout.LayoutParams blp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.bottomMargin = Ui.dp(ctx, 6);
            content.addView(box, blp);
        }
    }

    private static TextView detailBtn(Context ctx, String text, int color) {
        TextView b = Ui.tv(ctx, text, 14, color, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 12));
        b.setBackground(Ui.bgStroke(Ui.CARD, 0xFF2C3A4A, 12, 1, ctx));
        return b;
    }

    private static JSONArray copyArray(JSONArray a) {
        if (a == null) return new JSONArray();
        try { return new JSONArray(a.toString()); } catch (Exception e) { return new JSONArray(); }
    }

    private static JSONObject copyObj(JSONObject o) {
        try { return new JSONObject(o.toString()); } catch (Exception e) { return new JSONObject(); }
    }

    private View create() {
        LinearLayout rootBox = new LinearLayout(ctx);
        rootBox.setOrientation(LinearLayout.VERTICAL);
        rootBox.setBackgroundColor(Ui.BG);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 12), Ui.dp(ctx, 6));
        TextView back = Ui.tv(ctx, "‹ Назад", 15, Ui.ACCENT, true);
        back.setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 8));
        back.setOnClickListener(v -> tryBack());
        top.addView(back);
        LinearLayout titles = new LinearLayout(ctx);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.tv(ctx, (uuid == null || uuid.isEmpty()) ? "Новая автоматизация" : "Автоматизация", 16, Ui.TEXT, true);
        titles.addView(title);
        dirtyView = Ui.tv(ctx, "Не сохранено", 11, Ui.YELLOW, false);
        dirtyView.setVisibility(View.GONE);
        titles.addView(dirtyView);
        top.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView save = Ui.tv(ctx, "Сохранить", 15, Ui.ACCENT, true);
        save.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 8), Ui.dp(ctx, 6), Ui.dp(ctx, 8));
        save.setOnClickListener(v -> saveAutomation());
        top.addView(save);
        rootBox.addView(top);

        scroll = new ScrollView(ctx);
        content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 4), Ui.dp(ctx, 12), Ui.dp(ctx, 30));
        scroll.addView(content);
        rootBox.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root = rootBox;
        rebuild();
        return root;
    }

    private void markDirty() {
        if (suppress) return;
        dirty = true;
        if (dirtyView != null) dirtyView.setVisibility(View.VISIBLE);
        try { settings.saveAutoDraft(buildData().toString()); } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------ rebuild

    private void rebuild() {
        if (content == null) return;
        int sy = scroll != null ? scroll.getScrollY() : 0;
        suppress = true;
        content.removeAllViews();

        // ---- основное ----
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.bg(Ui.CARD, 14, ctx));
        card.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10));

        TextView lbl = Ui.tv(ctx, "Название", 12, Ui.MUTED, false);
        card.addView(lbl);
        nameEt = new EditText(ctx);
        nameEt.setTextColor(Ui.TEXT);
        nameEt.setHintTextColor(Ui.MUTED);
        nameEt.setTextSize(16);
        nameEt.setSingleLine(true);
        nameEt.setHint("Например: Свет в гостиной по кнопке");
        nameEt.setText(data.optString("name", ""));
        nameEt.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 8), Ui.dp(ctx, 8), Ui.dp(ctx, 8));
        nameEt.setBackground(Ui.bgStroke(Ui.FIELD, 0xFF2C3542, 10, 1, ctx));
        nameEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                try { data.put("name", s.toString()); } catch (Exception ignored) { }
                markDirty();
            }
        });
        card.addView(nameEt);
        content.addView(card, cardLp());

        // ---- КОГДА ----
        addSection("Когда", () -> addType(0));
        if (triggers.length() == 0) addHintCard("Пока нет триггеров. Нажмите «＋ Добавить» — например «Устройство» или «Время».");
        for (int i = 0; i < triggers.length(); i++) {
            JSONObject it = triggers.optJSONObject(i);
            if (it != null) content.addView(itemCard(it, 0, i), cardLp());
        }

        // ---- ПРИ УСЛОВИЯХ ----
        addSection("При условиях", () -> addType(1));
        if (conditions.length() == 0) addHintCard("Нет условий — срабатывать всегда.");
        for (int i = 0; i < conditions.length(); i++) {
            JSONObject it = conditions.optJSONObject(i);
            if (it != null) content.addView(itemCard(it, 1, i), cardLp());
        }

        // ---- ВЫПОЛНИТЬ ----
        addSection("Выполнить", () -> addType(2));
        if (actions.length() == 0) addHintCard("Пока нет действий. Нажмите «＋ Добавить» — например «Устройство».");
        for (int i = 0; i < actions.length(); i++) {
            JSONObject it = actions.optJSONObject(i);
            if (it != null) content.addView(itemCard(it, 2, i), cardLp());
        }

        // ---- Дополнительно ----
        addSection("Дополнительно", null);
        LinearLayout extra = new LinearLayout(ctx);
        extra.setOrientation(LinearLayout.VERTICAL);
        extra.setBackground(Ui.bg(Ui.CARD, 14, ctx));
        extra.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 4), Ui.dp(ctx, 8), Ui.dp(ctx, 4));
        final Switch swActive = new Switch(ctx);
        swActive.setText("Активна");
        swActive.setTextColor(Ui.TEXT);
        swActive.setTextSize(15);
        swActive.setChecked(active);
        swActive.setOnCheckedChangeListener((b, isChecked) -> { active = isChecked; markDirty(); });
        extra.addView(swActive);
        final Switch swLog = new Switch(ctx);
        swLog.setText("Логировать");
        swLog.setTextColor(Ui.TEXT);
        swLog.setTextSize(15);
        swLog.setChecked(log);
        swLog.setOnCheckedChangeListener((b, isChecked) -> { log = isChecked; markDirty(); });
        extra.addView(swLog);
        extra.addView(rowPick("Режим запуска", modeLabel(mode), v -> {
            final String[] keys = {"parallel", "single", "sequential"};
            final String[] labs = {"Параллельно", "Один запуск за раз", "Последовательно"};
            List<String> l = new ArrayList<>();
            List<Object> vals = new ArrayList<>();
            for (int i = 0; i < keys.length; i++) { l.add(labs[i]); vals.add(keys[i]); }
            Dialogs.pick(ctx, "Режим запуска", l, vals, vv -> { mode = (String) vv; markDirty(); rebuild(); });
        }));
        content.addView(extra, cardLp());

        TextView json = Ui.tv(ctx, "Показать JSON", 12, Ui.MUTED, true);
        json.setPadding(Ui.dp(ctx, 6), Ui.dp(ctx, 8), Ui.dp(ctx, 6), Ui.dp(ctx, 6));
        json.setOnClickListener(v -> showJson());
        content.addView(json);

        suppress = false;
        if (sy > 0 && scroll != null) scroll.postDelayed(() -> scroll.scrollTo(0, sy), 60);
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(ctx, 8);
        return lp;
    }

    private void addHintCard(String text) {
        TextView t = Ui.tv(ctx, text, 12, Ui.MUTED, false);
        t.setPadding(Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6), Ui.dp(ctx, 6));
        content.addView(t);
    }

    private void addSection(String title, VoidCb onAdd) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 12), Ui.dp(ctx, 4), Ui.dp(ctx, 6));
        TextView t = Ui.tv(ctx, title.toUpperCase(Locale.getDefault()), 12, Ui.MUTED, true);
        t.setLetterSpacing(0.08f);
        row.addView(t, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (onAdd != null) {
            TextView a = Ui.tv(ctx, "＋ Добавить", 13, Ui.ACCENT, true);
            a.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 4), Ui.dp(ctx, 4), Ui.dp(ctx, 4));
            a.setOnClickListener(v -> onAdd.run());
            row.addView(a);
        }
        content.addView(row);
    }

    // ------------------------------------------------------------------ карточки

    private View itemCard(final JSONObject it, final int kind, final int idx) {
        final boolean expanded = (expKind == kind && expIdx == idx);
        boolean enabled = it.optBoolean("active", true);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.bg(Ui.CARD, 12, ctx));
        int pad = Ui.dp(ctx, 12);
        box.setPadding(pad, Ui.dp(ctx, 10), Ui.dp(ctx, 8), Ui.dp(ctx, 10));
        if (!enabled) box.setAlpha(0.55f);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String prefix = kind == 0 ? "① " : "• ";
        String summary = (idx + 1) + ". " + describe(it, kind);
        if (!enabled) summary += "  · отключено";
        TextView sum = Ui.tv(ctx, summary, 14, Ui.TEXT, false);
        sum.setMaxLines(expanded ? 5 : 2);
        head.addView(sum, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView more = Ui.tv(ctx, "⋮", 18, Ui.MUTED, true);
        more.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 4), Ui.dp(ctx, 10), Ui.dp(ctx, 6));
        more.setOnClickListener(v -> itemMenu(it, kind, idx));
        head.addView(more);
        head.setOnClickListener(v -> {
            if (expKind == kind && expIdx == idx) { expKind = -1; expIdx = -1; } else { expKind = kind; expIdx = idx; extrasOpen = false; }
            rebuild();
        });
        box.addView(head);

        if (expanded) {
            LinearLayout fields = new LinearLayout(ctx);
            fields.setOrientation(LinearLayout.VERTICAL);
            fields.setPadding(0, Ui.dp(ctx, 8), Ui.dp(ctx, 4), 0);
            try {
                if (kind == 0) buildTriggerFields(fields, it);
                else if (kind == 1) buildConditionFields(fields, it);
                else buildActionFields(fields, it);
            } catch (Exception e) {
                TextView err = Ui.tv(ctx, "Ошибка отображения полей: " + e.getMessage(), 12, Ui.RED, false);
                fields.addView(err);
            }
            box.addView(fields);
        }
        return box;
    }

    private void itemMenu(final JSONObject it, final int kind, final int idx) {
        boolean active = it.optBoolean("active", true);
        final List<String> labels = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        labels.add(active ? "Отключить" : "Включить"); ids.add("toggle");
        labels.add("Дублировать"); ids.add("dup");
        if (idx > 0) { labels.add("Переместить выше"); ids.add("up"); }
        JSONArray arr = kind == 0 ? triggers : kind == 1 ? conditions : actions;
        if (idx < arr.length() - 1) { labels.add("Переместить ниже"); ids.add("down"); }
        labels.add("Удалить"); ids.add("del");
        Dialogs.pick(ctx, "Элемент", labels, new ArrayList<Object>(ids), v -> {
            String id = (String) v;
            JSONArray a = kind == 0 ? triggers : kind == 1 ? conditions : actions;
            switch (id) {
                case "toggle": try { it.put("active", !it.optBoolean("active", true)); } catch (Exception ignored) { } break;
                case "dup": {
                    JSONObject copy = copyObj(it);
                    copy.remove("uuid");
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < a.length(); i++) {
                        out.put(a.opt(i));
                        if (i == idx) out.put(copy);
                    }
                    if (kind == 0) triggers = out; else if (kind == 1) conditions = out; else actions = out;
                    break;
                }
                case "up": moveItem(kind, idx, idx - 1); break;
                case "down": moveItem(kind, idx, idx + 1); break;
                case "del": {
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < a.length(); i++) if (i != idx) out.put(a.opt(i));
                    if (kind == 0) triggers = out; else if (kind == 1) conditions = out; else actions = out;
                    expKind = -1; expIdx = -1;
                    break;
                }
                default: break;
            }
            markDirty();
            rebuild();
        });
    }

    private void moveItem(int kind, int from, int to) {
        JSONArray a = kind == 0 ? triggers : kind == 1 ? conditions : actions;
        int n = a.length();
        if (from < 0 || from >= n || to < 0 || to >= n || from == to) return;
        java.util.List<Object> l = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) if (i != from) l.add(a.opt(i));
        l.add(to, a.opt(from));
        JSONArray out = new JSONArray();
        for (Object o : l) out.put(o);
        if (kind == 0) triggers = out; else if (kind == 1) conditions = out; else actions = out;
        expIdx = to;
    }

    // ------------------------------------------------------------------ поля по типам

    private void buildTriggerFields(LinearLayout f, JSONObject it) {
        String type = it.optString("type", "");
        switch (type) {
            case "property":
                deviceFields(f, it);
                operatorField(f, it, true);
                addTriggerExtras(f, it);
                break;
            case "time":
                valueField(f, it, "time", "Время (ЧЧ:ММ, sunrise, sunset - 10)", false);
                break;
            case "interval":
                valueField(f, it, "interval", "Интервал, секунд", true);
                valueField(f, it, "offset", "Смещение, секунд (необязательно)", true);
                break;
            case "scene":
                valueField(f, it, "scene", "Имя сцены (автоматизации)", false);
                break;
            case "mqtt":
                valueField(f, it, "topic", "MQTT-топик", false);
                valueField(f, it, "property", "Свойство JSON (необязательно)", false);
                operatorField(f, it, true);
                addTriggerExtras(f, it);
                break;
            case "state":
                valueField(f, it, "state", "Имя состояния", false);
                operatorField(f, it, true);
                addTriggerExtras(f, it);
                break;
            case "telegram":
                valueField(f, it, "message", "Команда/сообщение", false);
                break;
            case "startup":
                TextView t = Ui.tv(ctx, "Срабатывает при запуске сервиса automation", 13, Ui.MUTED, false);
                f.addView(t);
                break;
            default:
                f.addView(Ui.tv(ctx, "Расширенный элемент — поля не редактируются (только удалить/отключить).", 12, Ui.MUTED, false));
                break;
        }
    }

    private void buildConditionFields(LinearLayout f, JSONObject it) {
        String type = it.optString("type", "");
        switch (type) {
            case "property":
                deviceFields(f, it);
                operatorField(f, it, false);
                break;
            case "time":
                operatorField(f, it, false);
                break;
            case "week": {
                TextView lbl = Ui.tv(ctx, "Дни недели", 12, Ui.MUTED, false);
                f.addView(lbl);
                final String[] days = {"Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"};
                JSONArray arr = it.optJSONArray("days");
                final boolean[] checked = new boolean[7];
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        int v = arr.optInt(i, 0);
                        if (v >= 1 && v <= 7) checked[v - 1] = true;
                    }
                } else {
                    for (int i = 0; i < 5; i++) checked[i] = true;
                }
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < 7; i++) {
                    final int di = i;
                    TextView chip = chip(days[i], checked[i]);
                    chip.setOnClickListener(v -> {
                        checked[di] = !checked[di];
                        JSONArray out = new JSONArray();
                        for (int k = 0; k < 7; k++) if (checked[k]) out.put(k + 1);
                        try { it.put("days", out); } catch (Exception ignored) { }
                        markDirty();
                        rebuild();
                    });
                    LinearLayout.LayoutParams lp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    lp.rightMargin = Ui.dp(ctx, 4);
                    row.addView(chip, lp);
                }
                f.addView(row);
                break;
            }
            case "mqtt":
                valueField(f, it, "topic", "MQTT-топик", false);
                valueField(f, it, "property", "Свойство JSON (необязательно)", false);
                operatorField(f, it, false);
                break;
            case "state":
                valueField(f, it, "name", "Имя состояния", false);
                operatorField(f, it, false);
                break;
            default:
                f.addView(Ui.tv(ctx, "Расширенный элемент — поля не редактируются (только удалить).", 12, Ui.MUTED, false));
                break;
        }
    }

    private void buildActionFields(LinearLayout f, JSONObject it) {
        String type = it.optString("type", "");
        switch (type) {
            case "property": {
                deviceFields(f, it);
                actionModeField(f, it);
                break;
            }
            case "delay":
                valueField(f, it, "delay", "Пауза, секунд", true);
                break;
            case "scene":
                valueField(f, it, "scene", "Имя сцены (автоматизации)", false);
                break;
            case "mqtt":
                valueField(f, it, "topic", "MQTT-топик", false);
                valueField(f, it, "message", "Сообщение", false);
                break;
            case "state":
                valueField(f, it, "name", "Имя состояния", false);
                valueField(f, it, "value", "Значение", false);
                break;
            case "telegram":
                valueField(f, it, "message", "Текст сообщения", false);
                break;
            case "shell":
                valueField(f, it, "command", "Команда (выполняется на сервере HOMEd!)", false);
                break;
            default:
                f.addView(Ui.tv(ctx, "Расширенный элемент — поля не редактируются (только удалить/отключить).", 12, Ui.MUTED, false));
                break;
        }
        // «Выполнять после» — привязка к именованному триггеру (triggerName)
        if (isKnownAction(type)) routeField(f, it);
    }

    private static boolean isKnownAction(String type) {
        switch (type) {
            case "property": case "delay": case "scene": case "mqtt": case "state": case "telegram": case "shell":
                return true;
            default: return false;
        }
    }

    // ------------------------------------------------------------------ поля-строители

    private LinearLayout rowPick(String label, String value, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(ctx, 9), 0, Ui.dp(ctx, 9));
        TextView l = Ui.tv(ctx, label, 13, Ui.MUTED, false);
        row.addView(l, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.tv(ctx, (value == null || value.isEmpty() ? "выбрать" : value) + " ▾", 14, Ui.ACCENT, true);
        v.setMaxLines(1);
        v.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(v);
        row.setOnClickListener(onClick);
        return row;
    }

    private TextView chip(String label, boolean selected) {
        TextView t = Ui.tv(ctx, label, 13, selected ? Ui.ACCENT : Ui.MUTED, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(ctx, 8), Ui.dp(ctx, 7), Ui.dp(ctx, 8), Ui.dp(ctx, 7));
        t.setBackground(selected ? Ui.bgStroke(Ui.CARD2, Ui.ACCENT, 10, 1, ctx) : Ui.bg(Ui.CARD2, 10, ctx));
        return t;
    }

    private EditText editBox(String hint, String value, int inputType) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(Ui.MUTED);
        et.setText(value == null ? "" : value);
        et.setTextColor(Ui.TEXT);
        et.setTextSize(14);
        et.setInputType(inputType);
        et.setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 8), Ui.dp(ctx, 10), Ui.dp(ctx, 8));
        et.setBackground(Ui.bgStroke(Ui.FIELD, 0xFF2C3542, 9, 1, ctx));
        return et;
    }

    /** Строка «подпись» + поле ввода, привязанное к ключу JSON. */
    private EditText valueField(LinearLayout parent, final JSONObject it, final String key, String hint, boolean numeric) {
        TextView lbl = Ui.tv(ctx, hint, 11, Ui.MUTED, false);
        lbl.setPadding(0, Ui.dp(ctx, 8), 0, Ui.dp(ctx, 2));
        parent.addView(lbl);
        Object cur = it.has(key) ? it.opt(key) : null;
        String sval = cur == null || cur == JSONObject.NULL ? "" : String.valueOf(cur);
        EditText et = editBox(hint, sval, numeric ? (InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED) : InputType.TYPE_CLASS_TEXT);
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                if (suppress) return;
                String v = s.toString().trim();
                try {
                    if (v.isEmpty()) it.remove(key);
                    else if (numeric || "value".equals(key)) it.put(key, jsonVal(v));
                    else it.put(key, v);   // текстовые поля (топики, имена, сообщения) не превращаем в числа («001»)
                } catch (Exception ignored) { }
                markDirty();
            }
        });
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(ctx, 2);
        parent.addView(et, lp);
        return et;
    }

    /** Устройство + свойство (endpoint/property) для триггера/условия/действия. */
    private void deviceFields(final LinearLayout parent, final JSONObject it) {
        parent.addView(rowPick("Устройство", devLabel(it.optString("endpoint", "")), v -> pickDeviceFor(it)));
        parent.addView(rowPick("Свойство", propLabel(it), v -> pickPropertyFor(it)));
    }

    private void pickDeviceFor(final JSONObject it) {
        List<DevItem> all = devices();
        final List<String> labels = new ArrayList<>();
        final List<Object> values = new ArrayList<>();
        for (DevItem di : all) { labels.add(di.label); values.add(di); }
        Dialogs.pick(ctx, "Выбор устройства", labels, values, v -> {
            DevItem di = (DevItem) v;
            try {
                it.put("endpoint", di.svc.name + "/" + di.dev.id);
                it.remove("property");
            } catch (Exception ignored) { }
            markDirty();
            rebuild();
            pickPropertyFor(it); // сразу предлагаем свойство
        });
    }

    private void pickPropertyFor(final JSONObject it) {
        String ep = it.optString("endpoint", "");
        Model.Device d = model.findDeviceByEndpoint(ep);
        if (d == null) {
            pickDeviceFor(it);
            return;
        }
        final List<PropRef> refs = propertiesOf(d, ep);
        final List<String> labels = new ArrayList<>();
        final List<Object> values = new ArrayList<>();
        for (PropRef r : refs) {
            labels.add(r.title);
            values.add(r);
        }
        Dialogs.pick(ctx, "Свойство: " + d.name, labels, values, v -> {
            PropRef r = (PropRef) v;
            try {
                it.put("endpoint", r.endpointStr);
                it.put("property", r.property);
            } catch (Exception ignored) { }
            markDirty();
            rebuild();
        });
    }

    private void operatorField(final LinearLayout parent, final JSONObject it, final boolean triggerOps) {
        final String[] keys = triggerOps ? OP_KEYS : COND_OP_KEYS;
        final String[] labels = triggerOps ? OP_LABELS : COND_OP_LABELS;
        String cur = opKeyOf(it, keys);
        String curLabel = "равно (=)";
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(cur)) curLabel = labels[i];
        parent.addView(rowPick("Условие", curLabel, v -> {
            List<String> l = new ArrayList<>();
            List<Object> vals = new ArrayList<>();
            for (int i = 0; i < keys.length; i++) { l.add(labels[i]); vals.add(keys[i]); }
            Dialogs.pick(ctx, "Оператор", l, vals, vv -> {
                String newOp = (String) vv;
                String oldVal = null;
                if (cur != null && !"updates".equals(cur)) oldVal = it.has(cur) ? String.valueOf(it.opt(cur)) : null;
                try {
                    if (cur != null && !"updates".equals(cur)) it.remove(cur);
                    if ("updates".equals(newOp)) it.put("updates", true);
                    else if (oldVal != null && !oldVal.isEmpty()) it.put(newOp, oldVal);
                    else if ("between".equals(newOp) || "outside".equals(newOp)) it.put(newOp, new JSONArray());
                } catch (Exception ignored) { }
                markDirty();
                rebuild();
            });
        }));
        // значение оператора
        String op = opKeyOf(it, keys);
        if (op == null || "updates".equals(op)) return;
        final PropRef ref = refFor(it);
        if ("between".equals(op) || "outside".equals(op)) {
            JSONArray arr = it.optJSONArray(op);
            String lo = arr != null && arr.length() > 0 ? String.valueOf(arr.opt(0)) : "";
            String hi = arr != null && arr.length() > 1 ? String.valueOf(arr.opt(1)) : "";
            final EditText e1 = valueFieldRaw("от", lo, true);
            parent.addView(e1);
            final EditText e2 = valueFieldRaw("до", hi, true);
            parent.addView(e2);
            TextWatcher tw = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
                @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
                @Override public void afterTextChanged(Editable s) {
                    if (suppress) return;
                    String a = e1.getText().toString().trim(), b = e2.getText().toString().trim();
                    try {
                        if (a.isEmpty() && b.isEmpty()) it.remove(op);
                        else it.put(op, new JSONArray().put(a.isEmpty() ? 0 : jsonVal(a)).put(b.isEmpty() ? 0 : jsonVal(b)));
                    } catch (Exception ignored) { }
                    markDirty();
                }
            };
            e1.addTextChangedListener(tw);
            e2.addTextChangedListener(tw);
            return;
        }
        // обычное значение + быстрые варианты
        addValueWithChips(parent, it, op, ref, "Значение");
    }

    private EditText valueFieldRaw(String hint, String value, boolean numeric) {
        EditText et = editBox(hint, value, numeric ? (InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED) : InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(ctx, 2);
        et.setLayoutParams(lp);
        return et;
    }

    /** Значение: чипсы из enum/типа + поле ввода. */
    private void addValueWithChips(LinearLayout parent, final JSONObject it, final String key, final PropRef ref, String label) {
        Object cur = it.has(key) ? it.opt(key) : null;
        final String curStr = cur == null || cur == JSONObject.NULL ? "" : String.valueOf(cur);
        List<String> quick = quickValues(ref);
        TextView lbl = Ui.tv(ctx, label, 11, Ui.MUTED, false);
        lbl.setPadding(0, Ui.dp(ctx, 8), 0, Ui.dp(ctx, 2));
        parent.addView(lbl);
        final EditText et = editBox(ref != null && ref.option != null && ref.option.has("unit") ? "значение, " + ref.option.optString("unit") : "значение", curStr, InputType.TYPE_CLASS_TEXT);
        if (!quick.isEmpty()) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, 0, 0, Ui.dp(ctx, 4));
            int n = 0;
            for (String q : quick) {
                if (n >= 4) break;
                final String fq = q;
                final boolean sel = q.equals(curStr);
                TextView ch = chip(q, sel);
                LinearLayout.LayoutParams lp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.rightMargin = Ui.dp(ctx, 4);
                ch.setOnClickListener(v -> {
                    et.setText(fq);
                    et.setSelection(et.getText().length());
                });
                row.addView(ch, lp);
                n++;
            }
            if (n > 0) parent.addView(row);
        }
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                if (suppress) return;
                String v = s.toString().trim();
                try {
                    if (v.isEmpty()) it.remove(key);
                    else it.put(key, jsonVal(v));
                } catch (Exception ignored) { }
                markDirty();
            }
        });
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(ctx, 2);
        parent.addView(et, lp);
    }

    /** Для действия-свойства: установить значение / увеличить / уменьшить. */
    private void actionModeField(final LinearLayout parent, final JSONObject it) {
        final String curMode = it.has("increase") ? "increase" : it.has("decrease") ? "decrease" : "value";
        final String[] modes = {"value", "increase", "decrease"};
        final String[] labs = {"Установить значение", "Увеличить на", "Уменьшить на"};
        String curLabel = curMode.equals("increase") ? labs[1] : curMode.equals("decrease") ? labs[2] : labs[0];
        parent.addView(rowPick("Действие", curLabel, v -> {
            List<String> l = new ArrayList<>();
            List<Object> vals = new ArrayList<>();
            for (int i = 0; i < 3; i++) { l.add(labs[i]); vals.add(modes[i]); }
            Dialogs.pick(ctx, "Что сделать", l, vals, vv -> {
                String nm = (String) vv;
                String old = it.has("value") ? String.valueOf(it.opt("value")) : it.has("increase") ? String.valueOf(it.opt("increase")) : it.has("decrease") ? String.valueOf(it.opt("decrease")) : "";
                try {
                    it.remove("value");
                    it.remove("increase");
                    it.remove("decrease");
                    if (nm.equals("value")) {
                        if (!old.isEmpty()) it.put("value", jsonVal(old));
                    } else {
                        it.put(nm, old.isEmpty() ? 0 : jsonVal(old));
                    }
                } catch (Exception ignored) { }
                markDirty();
                rebuild();
            });
        }));
        final PropRef ref = refFor(it);
        if ("increase".equals(curMode)) {
            valueField(parent, it, "increase", "Увеличить на", true);
        } else if ("decrease".equals(curMode)) {
            valueField(parent, it, "decrease", "Уменьшить на", true);
        } else {
            addValueWithChips(parent, it, "value", ref, "Значение");
            if (ref != null && ref.option != null && (("status".equals(Model.metaName(ref.property))) || "toggle".equals(ref.option.optString("type", "")))) {
                // подсказка
                TextView hint = Ui.tv(ctx, "Можно вставить шаблон: {{ triggerName }} — подставит имя сработавшего триггера", 11, Ui.MUTED, false);
                hint.setPadding(0, Ui.dp(ctx, 2), 0, Ui.dp(ctx, 4));
                parent.addView(hint);
            }
        }
    }

    /** «Выполнять после»: любого запуска или именованного триггера (triggerName). */
    private void routeField(LinearLayout parent, final JSONObject it) {
        final List<String> names = new ArrayList<>();
        for (int i = 0; i < triggers.length(); i++) {
            JSONObject t = triggers.optJSONObject(i);
            if (t == null) continue;
            String n = t.optString("name", "");
            if (!n.isEmpty() && !names.contains(n)) names.add(n);
        }
        String cur = it.optString("triggerName", "");
        String label = cur.isEmpty() ? "Любого запуска" : "Только после «" + cur + "»";
        parent.addView(rowPick("Выполнять после", label, v -> {
            final List<String> l = new ArrayList<>();
            final List<Object> vals = new ArrayList<>();
            l.add("Любого запуска"); vals.add("");
            for (String n : names) { l.add("После «" + n + "»"); vals.add(n); }
            Dialogs.pick(ctx, "Выполнять после", l, vals, vv -> {
                try {
                    String nm = (String) vv;
                    if (nm.isEmpty()) it.remove("triggerName"); else it.put("triggerName", nm);
                } catch (Exception ignored) { }
                markDirty();
                rebuild();
            });
        }));
    }

    private void addTriggerExtras(final LinearLayout parent, final JSONObject it) {
        TextView toggle = Ui.tv(ctx, extrasOpen ? "Скрыть доп. параметры ▴" : "Доп. параметры (удержание, имя, force) ▾", 12, Ui.MUTED, true);
        toggle.setPadding(0, Ui.dp(ctx, 8), 0, Ui.dp(ctx, 4));
        toggle.setOnClickListener(v -> { extrasOpen = !extrasOpen; rebuild(); });
        parent.addView(toggle);
        if (!extrasOpen) return;
        valueField(parent, it, "hold", "Держать, секунд (необязательно)", true);
        valueField(parent, it, "name", "Имя триггера (для {{ triggerName }})", false);
        final Switch sw = new Switch(ctx);
        sw.setText("Срабатывать при каждом совпадении (force)");
        sw.setTextColor(Ui.TEXT);
        sw.setTextSize(13);
        sw.setChecked(it.optBoolean("force", false));
        sw.setOnCheckedChangeListener((b, c) -> { try { if (c) it.put("force", true); else it.remove("force"); } catch (Exception ignored) { } markDirty(); });
        parent.addView(sw);
    }

    private String opKeyOf(JSONObject it, String[] keys) {
        for (String k : keys) if (it.has(k)) return k;
        return null;
    }

    // ------------------------------------------------------------------ describe

    private String devName(String endpoint) {
        Model.Device d = model.findDeviceByEndpoint(endpoint);
        return d != null ? d.name : (endpoint == null || endpoint.isEmpty() ? "?" : endpoint);
    }

    private String describe(JSONObject it, int kind) {
        String type = it.optString("type", "?");
        switch (type) {
            case "property": {
                String prop = it.optString("property", "");
                String s = devName(it.optString("endpoint", "")) + (prop.isEmpty() ? "" : " · " + Ui.prettyName(prop));
                if (kind == 2) {
                    if (it.has("value")) s += " ← " + valueStr(it.opt("value"));
                    else if (it.has("increase")) s += " +" + it.opt("increase");
                    else if (it.has("decrease")) s += " −" + it.opt("decrease");
                } else {
                    String op = opKeyOf(it, OP_KEYS);
                    if (op != null) s += " " + opText(it, op);
                }
                String tn = it.optString("triggerName", "");
                if (kind == 2 && !tn.isEmpty()) s += "  · после «" + tn + "»";
                if (it.has("hold")) s += " · держать " + it.opt("hold") + " с";
                if (it.optBoolean("force", false)) s += " · force";
                if (it.has("name")) s += " · «" + it.optString("name") + "»";
                return s;
            }
            case "time":
                if (kind == 1) {
                    String op = opKeyOf(it, COND_OP_KEYS);
                    return "Время " + (op != null ? opText(it, op) : "");
                }
                return "Время " + it.optString("time", "") + (it.has("name") ? " · «" + it.optString("name") + "»" : "");
            case "interval":
                return "Каждые " + it.opt("interval") + " с" + (it.has("offset") ? " (смещение " + it.opt("offset") + ")" : "");
            case "startup":
                return "При запуске сервиса";
            case "scene":
                return "Сцена «" + it.optString("scene", "") + "»";
            case "mqtt": {
                String s = "MQTT " + it.optString("topic", "");
                if (it.has("message")) s += " → " + valueStr(it.opt("message"));
                else {
                    if (it.has("property")) s += " [" + it.optString("property") + "]";
                    String op = opKeyOf(it, OP_KEYS);
                    if (op != null) s += " " + opText(it, op);
                }
                return s;
            }
            case "delay":
                return "Пауза " + it.opt("delay") + " с";
            case "telegram":
                return "Telegram: " + it.optString("message", "");
            case "state": {
                String s = "Состояние " + it.optString("name", it.optString("state", ""));
                if (it.has("value")) s += " = " + valueStr(it.opt("value"));
                else {
                    String op = opKeyOf(it, OP_KEYS);
                    if (op != null) s += " " + opText(it, op);
                }
                return s;
            }
            case "week":
                return "Дни недели " + (it.optJSONArray("days") == null ? "" : it.optJSONArray("days").toString());
            case "shell":
                return "Shell: " + it.optString("command", "");
            case "condition":
                return "Условие if/else (расширенный)";
            case "loop":
                return "Цикл (расширенный)";
            case "exit":
                return "Завершить";
            case "AND": case "OR": case "NOT": case "date": case "pattern":
                return "Расширенное условие (" + type + ")";
            default:
                return type + " (расширенный)";
        }
    }

    private static String valueStr(Object v) {
        if (v == null || v == JSONObject.NULL) return "";
        return String.valueOf(v);
    }

    private static String opText(JSONObject o, String key) {
        int idx = -1;
        for (int i = 0; i < OP_KEYS.length; i++) if (OP_KEYS[i].equals(key)) idx = i;
        String label = idx >= 0 ? OP_LABELS[idx] : key;
        if ("updates".equals(key)) return label;
        Object v = o.opt(key);
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            return label + " [" + a.opt(0) + " … " + a.opt(1) + "]";
        }
        return label + " " + valueStr(v);
    }

    // ------------------------------------------------------------------ добавление элементов

    private void addType(final int kind) {
        final List<String> labels = new ArrayList<>();
        final List<Object> values = new ArrayList<>();
        if (kind == 0) {
            labels.add("Устройство (свойство)"); values.add("property");
            labels.add("Время / рассвет-закат"); values.add("time");
            labels.add("Интервал (каждые N сек)"); values.add("interval");
            labels.add("Сцена (ручной запуск / другая автоматизация)"); values.add("scene");
            labels.add("Состояние (state)"); values.add("state");
            labels.add("MQTT-сообщение"); values.add("mqtt");
            labels.add("Запуск сервиса (startup)"); values.add("startup");
            labels.add("Telegram-команда"); values.add("telegram");
        } else if (kind == 1) {
            labels.add("Устройство (свойство)"); values.add("property");
            labels.add("Время"); values.add("time");
            labels.add("День недели"); values.add("week");
            labels.add("Состояние (state)"); values.add("state");
            labels.add("MQTT-сообщение"); values.add("mqtt");
        } else {
            labels.add("Устройство (установить / изменить)"); values.add("property");
            labels.add("Пауза (сек)"); values.add("delay");
            labels.add("Вызвать сцену (автоматизацию)"); values.add("scene");
            labels.add("Состояние (state)"); values.add("state");
            labels.add("MQTT-сообщение"); values.add("mqtt");
            labels.add("Telegram-сообщение"); values.add("telegram");
            labels.add("Shell-команда (на сервере!)"); values.add("shell");
        }
        Dialogs.pick(ctx, "Тип элемента", labels, values, v -> {
            String type = (String) v;
            JSONObject it = new JSONObject();
            try {
                it.put("type", type);
                if (kind != 1) it.put("active", true);
                switch (type) {
                    case "property": it.put("equals", ""); break;
                    case "time":
                        if (kind == 1) it.put("above", ""); else it.put("time", "12:00");
                        break;
                    case "week": it.put("days", new JSONArray(new int[]{1, 2, 3, 4, 5})); break;
                    case "interval": it.put("interval", 600); break;
                    case "delay": it.put("delay", 10); break;
                    case "mqtt": it.put("equals", ""); break;
                    case "state": it.put("equals", ""); break;
                    default: break;
                }
            } catch (Exception ignored) { }
            JSONArray arr = kind == 0 ? triggers : kind == 1 ? conditions : actions;
            arr.put(it);
            expKind = kind;
            expIdx = arr.length() - 1;
            extrasOpen = false;
            markDirty();
            rebuild();
        });
    }

    // ------------------------------------------------------------------ пикеры данных

    private List<DevItem> devices() {
        List<DevItem> out = new ArrayList<>();
        List<Model.Service> svcs = model.serviceList();
        Collections.sort(svcs, (a, b) -> a.name.compareToIgnoreCase(b.name));
        for (Model.Service s : svcs) {
            if (!Model.isDeviceService(s.name)) continue;
            for (Model.Device d : s.devices.values()) {
                if (!Model.hasExposes(d)) continue;
                DevItem di = new DevItem();
                di.dev = d;
                di.svc = s;
                di.label = (s.instance != null ? s.name + " · " + s.instance + " · " : s.name + " · ") + d.name
                        + (d.note == null || d.note.isEmpty() ? "" : " (" + d.note + ")")
                        + (d.online ? "" : "  (offline)");
                out.add(di);
            }
        }
        Collections.sort(out, (a, b) -> collator.compare(a.label, b.label));
        return out;
    }

    private List<PropRef> propertiesOf(Model.Device d, String endpoint) {
        List<PropRef> out = new ArrayList<>();
        Model.Service svcOfDev = model.serviceOf(d);
        if (svcOfDev == null) return out;
        String base = svcOfDev.name + "/" + d.id;
        String[] parts = endpoint.split("/");
        String onlyEp = parts.length >= 3 ? parts[2] : null;
        for (Model.DeviceEndpoint ep : d.endpoints.values()) {
            if (onlyEp != null && !ep.id.equals(onlyEp)) continue;
            for (String expose : ep.exposes) {
                List<String> props = Model.exposeProperties(expose, ep.options);
                if (props.isEmpty()) props.add(expose);
                for (String prop : props) {
                    PropRef r = new PropRef();
                    r.dev = d;
                    r.svc = svcOfDev;
                    r.endpointStr = base + ("common".equals(ep.id) ? "" : "/" + ep.id);
                    r.property = prop;
                    r.option = Model.optionFor(ep, prop);
                    r.title = Controls.resolveTitle(model, d, ep, ep.id, expose, prop, r.option)
                            + (r.option != null && r.option.has("unit") ? " (" + r.option.optString("unit") + ")" : "");
                    out.add(r);
                }
            }
        }
        return out;
    }

    private PropRef refFor(JSONObject it) {
        String ep = it.optString("endpoint", "");
        String prop = it.optString("property", "");
        if (ep.isEmpty() || prop.isEmpty()) return null;
        Model.Device d = model.findDeviceByEndpoint(ep);
        if (d == null) return null;
        Model.Service s = model.serviceOf(d);
        if (s == null) return null;
        String[] parts = ep.split("/");
        String epId = parts.length >= 3 ? parts[2] : "common";
        PropRef r = new PropRef();
        r.dev = d;
        r.svc = s;
        r.endpointStr = ep;
        r.property = prop;
        r.option = null;
        Model.DeviceEndpoint dep = d.find(epId);
        if (dep == null) dep = d.endpoint(epId);
        r.option = Model.optionFor(dep, prop);
        r.title = Ui.prettyName(prop);
        return r;
    }

    private String devLabel(String endpoint) {
        if (endpoint == null || endpoint.isEmpty()) return "выбрать устройство";
        Model.Device d = model.findDeviceByEndpoint(endpoint);
        if (d == null) return endpoint + " (не найдено)";
        String[] parts = endpoint.split("/");
        String s = d.name;
        if (parts.length >= 3) s += " · канал " + parts[2];
        return s + (d.online ? "" : " (offline)");
    }

    private String propLabel(JSONObject it) {
        String prop = it.optString("property", "");
        if (prop.isEmpty()) return "выбрать свойство";
        PropRef r = refFor(it);
        String t = r != null ? r.title : Ui.prettyName(prop);
        if (r != null && r.option != null && r.option.has("unit")) t += " (" + r.option.optString("unit") + ")";
        return t;
    }

    private List<String> quickValues(PropRef ref) {
        List<String> q = new ArrayList<>();
        if (ref == null) return q;
        String mn = Model.metaName(ref.property);
        if ("status".equals(mn)) {
            q.add("on"); q.add("off"); q.add("toggle");
            return q;
        }
        if (ref.option != null) {
            Object en = ref.option.opt("enum");
            if (en instanceof JSONArray) {
                JSONArray a = (JSONArray) en;
                for (int i = 0; i < a.length() && q.size() < 4; i++) {
                    Object o = a.opt(i);
                    if (o instanceof String) q.add((String) o);
                }
            } else if (en instanceof JSONObject) {
                JSONObject o = (JSONObject) en;
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext() && q.size() < 4) q.add(o.optString(it.next()));
            }
            String tn = ref.option.optString("type", "");
            if (q.isEmpty() && ("toggle".equals(tn) || "binary".equals(tn))) { q.add("true"); q.add("false"); }
        }
        return q;
    }

    // ------------------------------------------------------------------ JSON значение

    private static Object jsonVal(String s) {
        s = s == null ? "" : s.trim();
        if (s.equalsIgnoreCase("true")) return Boolean.TRUE;
        if (s.equalsIgnoreCase("false")) return Boolean.FALSE;
        if (s.matches("-?\\d+")) {
            try { return Long.parseLong(s); } catch (Exception ignored) { }
        }
        try { return Double.parseDouble(s); } catch (Exception ignored) { }
        return s;
    }

    // ------------------------------------------------------------------ валидация и сохранение

    private String validateItem(JSONObject it, int kind) {
        String type = it.optString("type", "");
        switch (type) {
            case "property":
                if (TextUtils.isEmpty(it.optString("endpoint", "")) || TextUtils.isEmpty(it.optString("property", "")))
                    return "Не выбрано устройство или свойство";
                if (kind == 2) {
                    if (!it.has("value") && !it.has("increase") && !it.has("decrease")) return "Не задано значение";
                    if (it.has("value") && String.valueOf(it.opt("value")).trim().isEmpty()) return "Не задано значение";
                } else {
                    String op = opKeyOf(it, kind == 1 ? COND_OP_KEYS : OP_KEYS);
                    if (op == null) return "Не выбран оператор";
                    if (!"updates".equals(op)) {
                        Object v = it.opt(op);
                        if (v == null || (v instanceof String && ((String) v).trim().isEmpty())) return "Не задано значение";
                        if (v instanceof JSONArray && ((JSONArray) v).length() < 2) return "Заполните обе границы";
                    }
                }
                return null;
            case "time":
                if (kind == 1) {
                    String op = opKeyOf(it, COND_OP_KEYS);
                    if (op == null) return "Не выбран оператор времени";
                    Object v = it.opt(op);
                    if (v == null || (v instanceof String && ((String) v).trim().isEmpty())) return "Не задано время";
                    if (v instanceof JSONArray && ((JSONArray) v).length() < 2) return "Заполните оба времени";
                    return null;
                }
                return TextUtils.isEmpty(it.optString("time", "").trim()) ? "Не задано время" : null;
            case "interval":
                return it.optDouble("interval", 0) <= 0 ? "Интервал должен быть больше 0" : null;
            case "scene":
                return TextUtils.isEmpty(it.optString("scene", "").trim()) ? "Не выбрана сцена" : null;
            case "mqtt":
                if (TextUtils.isEmpty(it.optString("topic", "").trim())) return "Не задан MQTT-топик";
                if (!it.has("message")) {
                    String op = opKeyOf(it, kind == 1 ? COND_OP_KEYS : OP_KEYS);
                    if (op == null) return "Не выбран оператор";
                    if (!"updates".equals(op)) {
                        Object v = it.opt(op);
                        if (v == null || (v instanceof String && ((String) v).trim().isEmpty())) return "Не задано значение";
                    }
                } else if (String.valueOf(it.opt("message")).trim().isEmpty()) return "Не задано сообщение";
                return null;
            case "state":
                if (TextUtils.isEmpty(it.optString(kind == 0 ? "state" : "name", "").trim())) {
                    if (TextUtils.isEmpty(it.optString("name", "").trim()) && TextUtils.isEmpty(it.optString("state", "").trim()))
                        return "Не задано имя состояния";
                }
                if (kind == 1) {
                    String op = opKeyOf(it, COND_OP_KEYS);
                    if (op == null) return "Не выбран оператор";
                }
                return null;
            case "delay":
                return it.optDouble("delay", 0) <= 0 ? "Пауза должна быть больше 0" : null;
            case "telegram":
                return TextUtils.isEmpty(it.optString("message", "").trim()) ? "Не задано сообщение" : null;
            case "shell":
                return TextUtils.isEmpty(it.optString("command", "").trim()) ? "Не задана команда" : null;
            case "startup":
            case "week":
                return null;
            default:
                return null; // расширенные типы не проверяем
        }
    }

    private boolean validateAll() {
        for (int i = 0; i < triggers.length(); i++) {
            JSONObject it = triggers.optJSONObject(i);
            if (it == null) continue;
            String err = validateItem(it, 0);
            if (err != null) { failAt(0, i, err); return false; }
        }
        for (int i = 0; i < conditions.length(); i++) {
            JSONObject it = conditions.optJSONObject(i);
            if (it == null) continue;
            String err = validateItem(it, 1);
            if (err != null) { failAt(1, i, err); return false; }
        }
        for (int i = 0; i < actions.length(); i++) {
            JSONObject it = actions.optJSONObject(i);
            if (it == null) continue;
            String err = validateItem(it, 2);
            if (err != null) { failAt(2, i, err); return false; }
        }
        return true;
    }

    private void failAt(int kind, int idx, String message) {
        expKind = kind;
        expIdx = idx;
        rebuild();
        new android.app.AlertDialog.Builder(ctx).setTitle("Проверьте элемент")
                .setMessage("Элемент " + (idx + 1) + ": " + message)
                .setPositiveButton("OK", null).show();
    }

    private void showJson() {
        JSONObject out = buildData();
        String s;
        try { s = out.toString(2); } catch (Exception e) { s = out.toString(); }
        ScrollView sv = new ScrollView(ctx);
        TextView tv = Ui.tv(ctx, s, 12, Ui.TEXT, false);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 12), Ui.dp(ctx, 16), Ui.dp(ctx, 12));
        sv.addView(tv);
        new android.app.AlertDialog.Builder(ctx).setTitle("JSON автоматизации").setView(sv).setPositiveButton("OK", null).show();
    }

    private JSONObject buildData() {
        JSONObject out = copyObj(data);
        try {
            out.put("name", nameEt != null ? nameEt.getText().toString().trim() : out.optString("name", ""));
            out.put("active", active);
            out.put("log", log);
            out.put("mode", mode);
            out.put("triggers", triggers);
            out.put("conditions", conditions);
            out.put("actions", actions);
            out.remove("uuid");
            out.remove("lastTriggered");
        } catch (Exception ignored) { }
        return out;
    }

    private void saveAutomation() {
        JSONObject out = buildData();
        String name = out.optString("name", "").trim();
        if (name.isEmpty()) {
            new android.app.AlertDialog.Builder(ctx).setTitle("Ошибка")
                    .setMessage("Укажите имя автоматизации").setPositiveButton("OK", null).show();
            return;
        }
        if (out.optJSONArray("triggers") == null || out.optJSONArray("triggers").length() == 0) {
            new android.app.AlertDialog.Builder(ctx).setTitle("Ошибка")
                    .setMessage("Добавьте хотя бы один триггер (раздел «КОГДА»)").setPositiveButton("OK", null).show();
            return;
        }
        if (out.optJSONArray("actions") == null || out.optJSONArray("actions").length() == 0) {
            new android.app.AlertDialog.Builder(ctx).setTitle("Ошибка")
                    .setMessage("Добавьте хотя бы одно действие (раздел «ВЫПОЛНИТЬ») — HOMEd не сохраняет автоматизации без действий").setPositiveButton("OK", null).show();
            return;
        }
        if (!validateAll()) return;
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("action", "updateAutomation");
            cmd.put("automation", uuid == null ? "" : uuid);
            cmd.put("data", out);
            client.publish("command/" + svc.key, cmd);
            settings.clearAutoDraft();
            dirty = false;
            onClose.run();
        } catch (Exception e) {
            new android.app.AlertDialog.Builder(ctx).setTitle("Ошибка")
                    .setMessage(String.valueOf(e.getMessage())).setPositiveButton("OK", null).show();
        }
    }

    private void tryBack() {
        if (!dirty) { onClose.run(); return; }
        new android.app.AlertDialog.Builder(ctx)
                .setTitle("Есть несохранённые изменения")
                .setPositiveButton("Сохранить", (d, w) -> saveAutomation())
                .setNeutralButton("Не сохранять", (d, w) -> { settings.clearAutoDraft(); onClose.run(); })
                .setNegativeButton("Продолжить", null)
                .show();
    }

    private String modeLabel(String m) {
        switch (m == null ? "" : m) {
            case "single": return "Один запуск за раз";
            case "sequential": return "Последовательно";
            default: return "Параллельно";
        }
    }
}
