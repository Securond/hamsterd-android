package ru.community.homed;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Bottom-sheet диалоги и поисковый список выбора (без внешних библиотек). */
public class Dialogs {
    public interface PickCb { void on(Object value); }
    public interface VoidCb { void run(); }

    /** Показать содержимое в нижнем листе (Dialog с гравитацией снизу, скруглённые верхние углы). */
    public static Dialog sheet(Context ctx, String title, View content) {
        Dialog d = new Dialog(ctx);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Ui.CARD);
        float r = Ui.dp(ctx, 18);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        box.setBackground(bg);
        int pad = Ui.dp(ctx, 16);
        box.setPadding(pad, Ui.dp(ctx, 14), pad, Ui.dp(ctx, 18));
        if (title != null && !title.isEmpty()) {
            TextView t = Ui.tv(ctx, title, 16, Ui.TEXT, true);
            t.setPadding(0, 0, 0, Ui.dp(ctx, 8));
            box.addView(t);
        }
        box.addView(content);
        d.setContentView(box);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.55f;
            w.setAttributes(lp);
        }
        d.show();
        return d;
    }

    /** Список выбора в нижнем листе с поиском (если строк много). */
    public static Dialog pick(Context ctx, final String title, final List<String> labels,
                              final List<Object> values, final PickCb cb) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = new ScrollView(ctx);
        final LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);

        final Dialog[] holder = new Dialog[1];
        final List<TextView> rows = new ArrayList<>();
        final List<String> hay = new ArrayList<>();

        EditText search = null;
        if (labels.size() > 8) {
            search = new EditText(ctx);
            search.setHint("Поиск…");
            search.setHintTextColor(Ui.MUTED);
            search.setTextColor(Ui.TEXT);
            search.setTextSize(15);
            search.setSingleLine(true);
            int p = Ui.dp(ctx, 12);
            search.setPadding(p, Ui.dp(ctx, 10), p, Ui.dp(ctx, 10));
            search.setBackground(Ui.bgStroke(Ui.FIELD, 0xFF2C3542, 10, 1, ctx));
            LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.bottomMargin = Ui.dp(ctx, 8);
            content.addView(search, slp);
        }

        for (int i = 0; i < labels.size(); i++) {
            final int idx = i;
            TextView row = Ui.tv(ctx, labels.get(i), 15, Ui.TEXT, false);
            row.setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 12), Ui.dp(ctx, 4), Ui.dp(ctx, 12));
            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                cb.on(values.get(idx));
            });
            rows.add(row);
            hay.add(labels.get(i).toLowerCase(Locale.getDefault()));
            list.addView(row);
        }
        sv.addView(list);
        int maxH = Ui.dp(ctx, 440);
        content.addView(sv, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        if (search != null) {
            final EditText fs = search;
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
                @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
                @Override public void afterTextChanged(Editable s) {
                    String q = s.toString().trim().toLowerCase(Locale.getDefault());
                    for (int i = 0; i < rows.size(); i++) {
                        rows.get(i).setVisibility(q.isEmpty() || hay.get(i).contains(q) ? View.VISIBLE : View.GONE);
                    }
                }
            });
        }

        Dialog d = sheet(ctx, title, content);
        holder[0] = d;
        return d;
    }

    /** Простой список без поиска в нижнем листе. */
    public static Dialog sheetList(Context ctx, String title, final String[] labels, final int[] resultOut, final PickCb cb) {
        List<String> l = new ArrayList<>();
        List<Object> v = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            l.add(labels[i]);
            v.add(Integer.valueOf(i));
        }
        return pick(ctx, title, l, v, cb);
    }
}
