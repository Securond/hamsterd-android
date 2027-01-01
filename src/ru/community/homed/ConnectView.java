package ru.community.homed;

import android.content.Context;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** Экран подключения к HOMEd Web: адрес, порт, логин, пароль. */
public class ConnectView extends ScrollView {
    public interface Callback {
        void onConnect(String host, int port, boolean tls, String user, String password, String path, String code);
        void onCancel();
    }

    private final EditText host, port, path, user, password, code;
    private final Switch tls;
    private final TextView error;
    private final TextView status;
    private final TextView btnMain;
    private final Callback cb;
    private boolean connecting = false;

    public ConnectView(Context ctx, Settings s, Callback cb) {
        super(ctx);
        this.cb = cb;
        setBackgroundColor(Ui.BG);
        setFillViewport(true);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 40), Ui.dp(ctx, 20), Ui.dp(ctx, 20));

        TextView title = Ui.tv(ctx, "HAMSTERd", 30, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(title);
        TextView sub = Ui.tv(ctx, "Управление умным домом", 14, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(sub, marginParams(ctx, 0, 4, 0, 24));

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.bg(Ui.CARD, 16, ctx));
        card.setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 16), Ui.dp(ctx, 16), Ui.dp(ctx, 16));

        host = field(ctx, "Адрес сервера", "192.168.0.1", s.host());
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        card.addView(label(ctx, "Адрес сервера"));
        card.addView(host);

        port = field(ctx, "", "8080", String.valueOf(s.port()));
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        card.addView(label(ctx, "Порт (homed-web)"));
        card.addView(port);

        path = field(ctx, "Путь URL (необязательно)", "/", "/".equals(s.path()) ? "" : s.path());
        path.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        card.addView(label(ctx, "Путь URL (необязательно, для reverse proxy)"));
        card.addView(path);

        LinearLayout tlsRow = new LinearLayout(ctx);
        tlsRow.setOrientation(LinearLayout.HORIZONTAL);
        tlsRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView tlsLabel = Ui.tv(ctx, "HTTPS / WSS", 15, Ui.TEXT, false);
        tlsRow.addView(tlsLabel, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tls = new Switch(ctx);
        tls.setChecked(s.tls());
        tlsRow.addView(tls);
        card.addView(tlsRow, marginParams(ctx, 0, 14, 0, 2));

        user = field(ctx, "Пользователь", "homed", s.user());
        card.addView(label(ctx, "Пользователь"));
        card.addView(user);

        password = field(ctx, "Пароль", "", s.password());
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        card.addView(label(ctx, "Пароль"));
        card.addView(password);

        code = field(ctx, "Код 2FA", "6 цифр, если включена двухфакторная аутентификация", "");
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        card.addView(label(ctx, "Код 2FA (TOTP, если включена в HOMEd)"));
        card.addView(code);

        root.addView(card);

        status = Ui.tv(ctx, "", 13, Ui.ACCENT, false);
        status.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(status, marginParams(ctx, 0, 12, 0, 0));

        error = Ui.tv(ctx, "", 13, Ui.RED, false);
        error.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(error, marginParams(ctx, 0, 4, 0, 0));

        btnMain = Ui.tv(ctx, "Подключиться", 16, Ui.ACCENT, true);
        btnMain.setGravity(Gravity.CENTER);
        btnMain.setPadding(0, Ui.dp(ctx, 14), 0, Ui.dp(ctx, 14));
        btnMain.setBackground(Ui.bgStroke(Ui.CARD2, Ui.ACCENT, 14, 1, ctx));
        btnMain.setOnClickListener(v -> onButton());
        root.addView(btnMain, marginParams(ctx, 0, 16, 0, 0));

        TextView hint = Ui.tv(ctx, "Приложение работает с сервером HOMEd Web (обычно порт 8080).\nДоступны устройства, дашборды и управление из вашей системы HOMEd.\nЕсли в HOMEd включена двухфакторная аутентификация (TOTP) — введите 6-значный код из приложения-аутентификатора.\nЧерез домен и reverse proxy: включите HTTPS/WSS (обычно порт 443), при необходимости укажите путь (например /homed/).", 12, Ui.MUTED, false);
        hint.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(hint, marginParams(ctx, 0, 20, 0, 0));

        addView(root);
    }

    private void onButton() {
        if (connecting) {
            // Отмена попытки подключения — возвращаемся к редактированию настроек
            connecting = false;
            status.setText("");
            btnMain.setText("Подключиться");
            error.setText("");
            cb.onCancel();
            return;
        }
        submit();
    }

    /** Показывает/снимает состояние подключения (кнопка превращается в «Отмена»). */
    public void setConnecting(boolean on, String info) {
        connecting = on;
        btnMain.setText(on ? "Отмена" : "Подключиться");
        status.setText(on ? (info == null || info.isEmpty() ? "Подключение…" : info) : "");
        if (on) error.setText("");
    }

    public void setStatus(String info) {
        status.setText(info == null ? "" : info);
    }

    public boolean isConnecting() { return connecting; }

    private void submit() {
        if (connecting) return;
        String h = host.getText().toString().trim();
        boolean tlsOn = tls.isChecked();
        String pt = path.getText().toString().trim();
        // Если вставили URL целиком (https://domain:8443/homed/) — разбираем на части
        if (h.contains("://")) {
            String low = h.toLowerCase(java.util.Locale.US);
            if (low.startsWith("https://") || low.startsWith("wss://")) tlsOn = true;
            else if (low.startsWith("http://") || low.startsWith("ws://")) tlsOn = false;
            int i = h.indexOf("://");
            h = h.substring(i + 3);
            int slash = h.indexOf('/');
            if (slash >= 0) {
                String sub = h.substring(slash);
                h = h.substring(0, slash);
                if (pt.isEmpty() || "/".equals(pt)) pt = sub;
            }
        }
        // IPv6 в скобках: [::1]:8443; без скобок порт не отделяем
        if (h.startsWith("[")) {
            int rb = h.indexOf(']');
            if (rb > 0) {
                String rest = h.substring(rb + 1);
                h = h.substring(1, rb);
                if (rest.startsWith(":") && rest.substring(1).matches("\\d+")) port.setText(rest.substring(1));
            }
        } else if (h.indexOf(':') == h.lastIndexOf(':')) {
            int colon = h.lastIndexOf(':');
            if (colon > 0) {
                String pp = h.substring(colon + 1);
                if (pp.matches("\\d+")) {
                    port.setText(pp);
                    h = h.substring(0, colon);
                }
            }
        }
        if (h.isEmpty()) { error.setText("Укажите адрес сервера"); return; }
        int p;
        try { p = Integer.parseInt(port.getText().toString().trim()); }
        catch (Exception e) { error.setText("Некорректный порт"); return; }
        if (p < 1 || p > 65535) { error.setText("Порт должен быть от 1 до 65535"); return; }
        tls.setChecked(tlsOn);
        path.setText(pt);
        error.setText("");
        cb.onConnect(h, p, tlsOn, user.getText().toString().trim(), password.getText().toString(), pt,
                code.getText().toString().replace(" ", "").trim());
    }

    public void setError(String text) {
        error.setText(text == null ? "" : text);
    }

    private EditText field(Context ctx, String hint, String hintText, String value) {
        EditText e = new EditText(ctx);
        e.setHint(hintText);
        e.setHintTextColor(Ui.MUTED);
        e.setText(value == null ? "" : value);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(16);
        e.setSingleLine(true);
        e.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10));
        e.setBackground(Ui.bgStroke(Ui.FIELD, 0xFF2C3542, 10, 1, ctx));
        return e;
    }

    private TextView label(Context ctx, String text) {
        TextView t = Ui.tv(ctx, text, 12, Ui.MUTED, false);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(ctx, 10);
        p.bottomMargin = Ui.dp(ctx, 4);
        t.setLayoutParams(p);
        return t;
    }

    private LinearLayout.LayoutParams marginParams(Context ctx, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(Ui.dp(ctx, l), Ui.dp(ctx, t), Ui.dp(ctx, r), Ui.dp(ctx, b));
        return p;
    }
}
