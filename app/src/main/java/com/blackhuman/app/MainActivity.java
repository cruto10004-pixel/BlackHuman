package com.blackhuman.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<JSONObject> messages = new ArrayList<>();

    private SharedPreferences prefs;
    private String server, name, token;
    private String peer;                 // с кем открыт чат
    private volatile int session;        // меняется при входе и выходе, останавливает старый опрос
    private LinearLayout chatList;
    private ScrollView chatScroll;

    private interface Task {
        JSONObject run() throws Exception;
    }

    private interface Done {
        void accept(JSONObject result) throws Exception;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("blackhuman", MODE_PRIVATE);
        server = prefs.getString("server", "http://127.0.0.1:8080");
        name = prefs.getString("name", "");
        token = prefs.getString("token", null);
        if (token == null) {
            showLogin();
        } else {
            startPolling();
            showUsers();
        }
    }

    @Override
    protected void onDestroy() {
        session++;
        io.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (peer != null) showUsers();
        else super.onBackPressed();
    }

    // ---------- экраны ----------

    private void showLogin() {
        peer = null;
        chatList = null;
        LinearLayout root = column();
        root.addView(title("BlackHuman"));
        EditText serverInput = input(root, "Адрес сервера", server, InputType.TYPE_TEXT_VARIATION_URI);
        EditText nameInput = input(root, "Имя", name, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText passInput = input(root, "Пароль", "", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(button("Войти", v -> auth("/login", serverInput, nameInput, passInput)));
        root.addView(button("Регистрация", v -> auth("/register", serverInput, nameInput, passInput)));
        setContentView(root);
    }

    private void showUsers() {
        peer = null;
        chatList = null;
        LinearLayout root = column();
        root.addView(title("Чаты — " + name));
        LinearLayout list = column();
        list.setPadding(0, 0, 0, 0);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(button("Обновить", v -> showUsers()));
        root.addView(button("Выйти", v -> logout()));
        setContentView(root);

        run(() -> Api.call(server, "/users", token, null), result -> {
            JSONArray users = result.getJSONArray("users");
            if (users.length() == 0) list.addView(text("Пока никого. Зарегистрируй второго пользователя."));
            for (int i = 0; i < users.length(); i++) {
                String user = users.getString(i);
                list.addView(button(user, v -> showChat(user)));
            }
        });
    }

    private void showChat(String user) {
        peer = user;
        LinearLayout root = column();
        root.addView(title(user));
        chatList = column();
        chatList.setPadding(0, 0, 0, 0);
        chatScroll = new ScrollView(this);
        chatScroll.addView(chatList);
        root.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bar = new LinearLayout(this);
        EditText message = new EditText(this);
        message.setHint("Сообщение");
        message.setMaxLines(4);
        bar.addView(message, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(button("➤", v -> {
            String value = message.getText().toString().trim();
            if (value.isEmpty()) return;
            run(() -> Api.call(server, "/send", token, new JSONObject().put("to", user).put("text", value)),
                    result -> message.setText(""));
        }), new LinearLayout.LayoutParams(-2, -2));
        root.addView(bar);
        setContentView(root);

        for (JSONObject m : messages) addBubble(m);
    }

    private void addBubble(JSONObject m) {
        if (chatList == null || peer == null) return;
        boolean mine = m.optString("from").equals(name) && m.optString("to").equals(peer);
        boolean theirs = m.optString("from").equals(peer) && m.optString("to").equals(name);
        if (!mine && !theirs) return;
        TextView bubble = text(m.optString("text"));
        bubble.setBackgroundColor(Color.parseColor(mine ? "#3949AB" : "#333333"));
        bubble.setMaxWidth(getResources().getDisplayMetrics().widthPixels * 3 / 4);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.gravity = mine ? Gravity.END : Gravity.START;
        p.topMargin = dp(6);
        chatList.addView(bubble, p);
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---------- сеть ----------

    private void auth(String path, EditText serverInput, EditText nameInput, EditText passInput) {
        String address = serverInput.getText().toString().trim().replaceAll("/+$", "");
        if (!address.contains("://")) address = "http://" + address;
        server = address;
        String login = nameInput.getText().toString().trim();
        String password = passInput.getText().toString();
        run(() -> Api.call(server, path, null, new JSONObject().put("name", login).put("password", password)),
                result -> {
                    if (token != null) return;   // двойное нажатие
                    name = result.getString("name");
                    token = result.getString("token");
                    prefs.edit().putString("server", server).putString("name", name)
                            .putString("token", token).apply();
                    startPolling();
                    showUsers();
                });
    }

    private void logout() {
        session++;
        token = null;
        messages.clear();
        prefs.edit().remove("token").apply();
        showLogin();
    }

    private void run(Task task, Done done) {
        int started = session;
        io.execute(() -> {
            try {
                JSONObject result = task.run();
                ui.post(() -> {
                    if (started != session || isDestroyed()) return;
                    try {
                        done.accept(result);
                    } catch (Exception e) {
                        toast(e.getMessage());
                    }
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (started != session || isDestroyed()) return;
                    if (isExpired(e)) logout();
                    toast(e instanceof Api.ApiException ? e.getMessage() : "Нет связи с сервером");
                });
            }
        });
    }

    private boolean isExpired(Exception e) {
        return token != null && e instanceof Api.ApiException && ((Api.ApiException) e).code == 401;
    }

    /** Отдельный поток: long polling новых сообщений. */
    private void startPolling() {
        int mine = ++session;
        String base = server, auth = token;
        new Thread(() -> {
            long last = 0;
            while (session == mine) {
                try {
                    JSONArray items = Api.call(base, "/messages?wait=25&after=" + last, auth, null)
                            .getJSONArray("messages");
                    List<JSONObject> fresh = new ArrayList<>();
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject m = items.getJSONObject(i);
                        last = m.getLong("id");
                        fresh.add(m);
                    }
                    ui.post(() -> {
                        if (session != mine) return;
                        for (JSONObject m : fresh) {
                            messages.add(m);
                            addBubble(m);
                        }
                    });
                } catch (Exception e) {
                    if (e instanceof Api.ApiException && ((Api.ApiException) e).code == 401) {
                        ui.post(() -> {
                            if (session == mine) logout();
                        });
                        return;
                    }
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException stop) {
                        return;
                    }
                }
            }
        }).start();
    }

    // ---------- элементы интерфейса ----------

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(16), dp(16), dp(16));
        return l;
    }

    private TextView text(String value) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(16);
        t.setTextColor(Color.WHITE);
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        return t;
    }

    private TextView title(String value) {
        TextView t = text(value);
        t.setTextSize(24);
        return t;
    }

    private EditText input(LinearLayout parent, String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(InputType.TYPE_CLASS_TEXT | type);
        e.setText(value);
        parent.addView(e);
        return e;
    }

    private Button button(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(click);
        return b;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
