package com.blackhuman.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements RubberDock.Host {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<JSONObject> messages = new ArrayList<>();

    private SharedPreferences prefs;
    private String server, name, token;
    private String peer;                 // с кем открыт чат
    private volatile int session;        // меняется при входе и выходе, останавливает старый опрос
    private LinearLayout chatList;
    private ScrollView chatScroll;
    private Ui ui_;
    private int tab;                     // 0 чаты, 1 контакты, 2 настройки, 3 профиль
    private JSONObject profile = new JSONObject();
    private LinearLayout rows;           // список на главном экране
    private RubberDock dock;
    private View scrim;                  // закрывает карточку панели по нажатию мимо
    private TextView status;             // «в сети» в шапке чата
    private String lastDay = "";
    private final List<String> users = new ArrayList<>();
    private final Set<String> online = new HashSet<>();

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (token != null) loadUsers();
            ui.postDelayed(this, 15000);
        }
    };

    private interface Task {
        JSONObject run() throws Exception;
    }

    private interface Done {
        void accept(JSONObject result) throws Exception;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui_ = new Ui(this);
        styleBars();
        prefs = getSharedPreferences("blackhuman", MODE_PRIVATE);
        server = prefs.getString("server", "http://127.0.0.1:8080");
        name = prefs.getString("name", "");
        token = prefs.getString("token", null);
        if (token == null) {
            showLogin();
        } else {
            startPolling();
            storeAccount(true);
            showMain();
        }
    }

    private void styleBars() {
        getWindow().setStatusBarColor(ui_.bg);
        getWindow().setNavigationBarColor(ui_.bg);
        int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(ui_.dark ? 0 : light);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.postDelayed(refresh, 15000);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(refresh);
        super.onPause();
    }

    private void loadUsers() {
        run(() -> Api.call(server, "/users", token, null), result -> {
            users.clear();
            online.clear();
            JSONArray all = result.getJSONArray("users");
            for (int i = 0; i < all.length(); i++) users.add(all.getString(i));
            JSONArray on = result.optJSONArray("online");
            for (int i = 0; on != null && i < on.length(); i++) online.add(on.getString(i));
            fillRows();
            if (peer == null && dock != null) dock.refreshCard(false);
            if (peer != null) status.setText(online.contains(peer) ? "в сети" : "не в сети");
        });
    }

    @Override
    protected void onDestroy() {
        session++;
        io.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (peer == null && dock != null && dock.isExpanded()) dock.collapse();
        else if (peer != null) showMain();
        else if (token != null && tab != 0) openTab(0);
        else if (token == null && !accounts().isEmpty()) switchTo(accounts().get(accounts().size() - 1));
        else super.onBackPressed();
    }

    // ---------- экраны ----------

    private void showLogin() {
        peer = null;
        chatList = null;
        rows = null;
        LinearLayout root = screen();
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(ui_.dp(28), 0, ui_.dp(28), 0);

        ImageView logo = ui_.icon(R.drawable.ic_chat, Color.WHITE, 22, ui_.accent);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui_.dp(88), ui_.dp(88));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(logo, lp);
        TextView title = ui_.text("BlackHuman", 32, ui_.text, ui_.heavy);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, ui_.dp(16), 0, ui_.dp(24));
        root.addView(title);

        EditText serverInput = field(root, "Адрес сервера", server, InputType.TYPE_TEXT_VARIATION_URI);
        EditText nameInput = field(root, "Имя", name, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText passInput = field(root, "Пароль", "", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(wideButton("Войти", ui_.accent, Color.WHITE,
                v -> auth("/login", serverInput, nameInput, passInput)), spaced(56, 8));
        root.addView(wideButton("Регистрация", ui_.chip, ui_.text,
                v -> auth("/register", serverInput, nameInput, passInput)), spaced(56, 10));
        setContentView(root);
    }

    /** Главный экран: вкладки «Чаты», «Контакты», «Настройки». */
    private void showMain() {
        peer = null;
        chatList = null;
        rows = null;
        LinearLayout root = screen();

        TextView barTitle = ui_.text(tab == 2 ? "Настройки" : name, 19, ui_.text, ui_.heavy);
        if (tab >= 2) topBar(root, barTitle, tab == 2);
        LinearLayout header = row();
        header.setPadding(ui_.dp(16), ui_.dp(14), ui_.dp(12), ui_.dp(10));
        header.addView(ui_.avatar(name, 48, false));
        String heading = new String[]{"BlackHuman", "Контакты", "Настройки", "Профиль"}[tab];
        TextView title = ui_.text(heading, 24, ui_.text, ui_.heavy);
        title.setPadding(ui_.dp(14), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (tab < 2) {
            header.addView(ui_.icon(R.drawable.ic_search, ui_.text, 10, 0), square(46));
            header.getChildAt(header.getChildCount() - 1).setOnClickListener(v -> searchDialog());
        }
        if (tab < 2) root.addView(header);

        if (tab == 0) {
            LinearLayout chips = row();
            chips.setPadding(ui_.dp(16), 0, ui_.dp(16), ui_.dp(10));
            String[] labels = {"Все", "Чаты", "Группы", "Каналы"};
            for (int i = 0; i < labels.length; i++) {
                TextView chip = ui_.text(labels[i], 13, i == 0 ? Color.WHITE : ui_.muted, ui_.bold);
                chip.setPadding(ui_.dp(16), ui_.dp(9), ui_.dp(16), ui_.dp(9));
                chip.setBackground(ui_.pressable(i == 0 ? ui_.accent : ui_.card, 20));
                if (i > 1) chip.setOnClickListener(v -> soon());
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
                p.rightMargin = ui_.dp(8);
                chips.addView(chip, p);
            }
            HorizontalScrollView strip = new HorizontalScrollView(this);
            strip.setHorizontalScrollBarEnabled(false);
            strip.addView(chips);
            root.addView(strip);
        }

        FrameLayout body = new FrameLayout(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        LinearLayout content = column();
        content.setPadding(ui_.dp(8), 0, ui_.dp(8), ui_.dp(168));
        scroll.addView(content);
        body.addView(scroll);
        if (tab == 2) {
            settings(content);
        } else if (tab == 3) {
            profile(content);
        } else {
            rows = content;
            fillRows();
        }
        if (tab == 0) {
            ImageView fab = ui_.icon(R.drawable.ic_edit, Color.WHITE, 18, ui_.accent);
            fab.setElevation(ui_.dp(6));
            fab.setOnClickListener(v -> openTab(1));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(ui_.dp(62), ui_.dp(62),
                    Gravity.BOTTOM | Gravity.END);
            p.setMargins(0, 0, ui_.dp(18), ui_.dp(92));
            body.addView(fab, p);
        }
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        if (tab >= 2) {
            float start = ui_.dp(110), range = ui_.dp(50);
            scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) ->
                    barTitle.setAlpha(Math.max(0, Math.min(1, (y - start) / range))));
        }
        FrameLayout layers = new FrameLayout(this);
        layers.addView(root);
        scrim = new View(this);
        scrim.setBackgroundColor(0x66000000);
        scrim.setOnClickListener(v -> dock.collapse());
        layers.addView(scrim);
        if (dock == null) {
            int[] icons = {R.drawable.ic_chat, R.drawable.ic_people, R.drawable.ic_settings,
                    R.drawable.ic_person};
            dock = new RubberDock(this, ui_, icons, tab, this);
        } else if (dock.getParent() != null) {
            ((ViewGroup) dock.getParent()).removeView(dock);
        }
        scrim.setVisibility(dock.isExpanded() ? View.VISIBLE : View.GONE);
        layers.addView(dock, dock.dockParams());
        dock.select(tab);
        setContentView(layers);
        loadUsers();
        if (tab == 3) loadProfile();
    }

    // ---------- нижняя панель ----------

    @Override
    public void onTab(int index) {
        if (token != null) openTab(index);
    }

    @Override
    public void onExpanded(boolean expanded) {
        if (scrim != null) scrim.setVisibility(expanded ? View.VISIBLE : View.GONE);
    }

    @Override
    public void fillCard(int index, LinearLayout card) {
        if (index == 2) {
            card.addView(ui_.text("Настройки", 17, ui_.text, ui_.heavy));
            card.addView(oneLine(ui_.text(server, 13, ui_.muted, ui_.regular)));
            TextView theme = ui_.text("Тема как в телефоне", 13, ui_.muted, ui_.regular);
            theme.setPadding(0, ui_.dp(6), 0, ui_.dp(8));
            card.addView(theme);
            return;
        }
        if (index == 3) {
            LinearLayout me = row();
            me.addView(ui_.avatar(name, 52, false));
            TextView label = oneLine(ui_.text(name, 18, ui_.text, ui_.heavy));
            label.setPadding(ui_.dp(14), 0, 0, 0);
            me.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            card.addView(me);
            card.addView(wideButton("Выйти из аккаунта", ui_.accent, Color.WHITE, v -> logout()), spaced(48, 14));
            return;
        }
        List<String> list = new ArrayList<>();
        for (String user : users) {
            if (index == 0 ? unread(user) > 0 : online.contains(user)) list.add(user);
        }
        card.addView(ui_.text(index == 0 ? "Непрочитанные" : "Сейчас в сети", 17, ui_.text, ui_.heavy));
        if (list.isEmpty()) {
            TextView empty = ui_.text(index == 0 ? "Всё прочитано" : "Никого нет", 14, ui_.muted, ui_.regular);
            empty.setPadding(0, ui_.dp(8), 0, ui_.dp(8));
            card.addView(empty);
        }
        for (String user : list.subList(0, Math.min(3, list.size()))) {
            LinearLayout item = row();
            item.setPadding(0, ui_.dp(7), 0, ui_.dp(7));
            item.setBackground(ui_.pressable(0, 18));
            item.addView(ui_.avatar(user, 40, online.contains(user)));
            TextView label = oneLine(ui_.text(user, 15, ui_.text, ui_.bold));
            label.setPadding(ui_.dp(12), 0, 0, 0);
            item.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            if (index == 0) item.addView(ui_.text(String.valueOf(unread(user)), 13, ui_.accent, ui_.heavy));
            item.setOnClickListener(v -> showChat(user));
            card.addView(item);
        }
    }

    private int unread(String user) {
        int n = 0;
        for (JSONObject m : messages) {
            if (m.optString("from").equals(user) && m.optLong("id") > readId(user)) n++;
        }
        return n;
    }

    private void openTab(int index) {
        tab = index;
        showMain();
    }

    private JSONObject lastWith(String user) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            JSONObject m = messages.get(i);
            if (m.optString("from").equals(user) || m.optString("to").equals(user)) return m;
        }
        return null;
    }

    private long readId(String user) {
        return prefs.getLong("read:" + server + ":" + name + ":" + user, 0);
    }

    private void markRead(String user, long id) {
        if (id > readId(user)) prefs.edit().putLong("read:" + server + ":" + name + ":" + user, id).apply();
    }

    private void fillRows() {
        if (rows == null) return;
        rows.removeAllViews();
        List<String> list = new ArrayList<>(users);
        if (tab == 0) {
            list.sort((a, b) -> Long.compare(idOf(lastWith(b)), idOf(lastWith(a))));
        }
        if (list.isEmpty()) {
            TextView empty = ui_.text("Пока никого.\nЗарегистрируй второго пользователя.", 15, ui_.muted, ui_.regular);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, ui_.dp(80), 0, 0);
            rows.addView(empty);
        }
        for (String user : list) rows.addView(userRow(user));
    }

    private static long idOf(JSONObject m) {
        return m == null ? 0 : m.optLong("id");
    }

    private View userRow(String user) {
        JSONObject last = tab == 0 ? lastWith(user) : null;
        LinearLayout item = row();
        item.setPadding(ui_.dp(10), ui_.dp(9), ui_.dp(10), ui_.dp(9));
        item.setBackground(ui_.pressable(0, 22));
        item.setOnClickListener(v -> showChat(user));
        item.addView(ui_.avatar(user, 56, online.contains(user)));

        LinearLayout middle = column();
        middle.setPadding(ui_.dp(14), 0, ui_.dp(8), 0);
        middle.addView(oneLine(ui_.text(user, 16, ui_.text, ui_.heavy)));
        String preview;
        if (last != null) {
            preview = (last.optString("from").equals(name) ? "Ты: " : "") + last.optString("text");
        } else {
            preview = online.contains(user) ? "в сети" : "нажми, чтобы написать";
        }
        middle.addView(oneLine(ui_.text(preview, 14, ui_.muted, ui_.regular)));
        item.addView(middle, new LinearLayout.LayoutParams(0, -2, 1));

        if (last != null) {
            LinearLayout right = column();
            right.setGravity(Gravity.END);
            right.addView(ui_.text(clock(last), 12, ui_.muted, ui_.regular));
            int unread = unread(user);
            if (unread > 0) {
                TextView badge = ui_.text(String.valueOf(unread), 12, Color.WHITE, ui_.bold);
                badge.setGravity(Gravity.CENTER);
                badge.setMinWidth(ui_.dp(24));
                badge.setPadding(ui_.dp(7), ui_.dp(3), ui_.dp(7), ui_.dp(3));
                badge.setBackground(ui_.round(ui_.accent, 20));
                right.addView(badge, margins(-2, -2, 0, 4, 0, 0));
            }
            item.addView(right, new LinearLayout.LayoutParams(-2, -2));
        }
        return item;
    }

    // ---------- настройки и профиль ----------

    /** Круглая кнопка слева, кнопки справа, заголовок появляется при прокрутке. */
    private void topBar(LinearLayout root, TextView title, boolean withSearch) {
        LinearLayout bar = row();
        bar.setPadding(ui_.dp(12), ui_.dp(10), ui_.dp(12), ui_.dp(6));
        ImageView qr = ui_.icon(R.drawable.ic_qr, ui_.text, 11, ui_.card);
        qr.setOnClickListener(v -> soon());
        bar.addView(qr, square(46));
        title.setGravity(Gravity.CENTER);
        title.setAlpha(0);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1);
        if (withSearch) tp.leftMargin = ui_.dp(46);   // чтобы заголовок был по центру
        bar.addView(title, tp);
        LinearLayout actions = row();
        actions.setBackground(ui_.round(ui_.card, 24));
        if (withSearch) {
            ImageView search = ui_.icon(R.drawable.ic_search, ui_.text, 11, 0);
            search.setOnClickListener(v -> searchDialog());
            actions.addView(search, square(46));
        }
        ImageView more = ui_.icon(R.drawable.ic_more, ui_.text, 11, 0);
        more.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setItems(new String[]{"Изменить профиль", "Выйти из аккаунта"}, (d, i) -> {
                    if (i == 0) editProfile();
                    else logout();
                }).show());
        actions.addView(more, square(46));
        bar.addView(actions);
        root.addView(bar);
    }

    private void profileHead(LinearLayout content, String subtitle, boolean badge) {
        FrameLayout photo = new FrameLayout(this);
        photo.addView(ui_.avatar(name, 108, false));
        if (badge) {
            ImageView add = ui_.icon(R.drawable.ic_plus, Color.WHITE, 5, ui_.accent);
            add.setOnClickListener(v -> soon());
            photo.addView(add, new FrameLayout.LayoutParams(ui_.dp(34), ui_.dp(34), Gravity.BOTTOM | Gravity.END));
        }
        LinearLayout.LayoutParams p = margins(-2, -2, 0, 4, 0, 0);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(photo, p);
        TextView title = ui_.text(name, 25, ui_.text, ui_.heavy);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, ui_.dp(12), 0, 0);
        content.addView(title);
        TextView sub = ui_.text(subtitle, 14, ui_.muted, ui_.bold);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, ui_.dp(2), 0, ui_.dp(16));
        content.addView(sub);
    }

    private TextView section(String value) {
        TextView t = ui_.text(value, 15, ui_.accent, ui_.heavy);
        t.setPadding(ui_.dp(14), ui_.dp(12), ui_.dp(14), ui_.dp(6));
        return t;
    }

    /** Строка настроек: цветной значок, название и пояснение под ним. */
    private void option(LinearLayout content, int icon, int color, String title, String subtitle, Runnable action) {
        LinearLayout item = row();
        item.setPadding(ui_.dp(10), ui_.dp(11), ui_.dp(10), ui_.dp(11));
        item.setBackground(ui_.pressable(0, 20));
        item.setOnClickListener(v -> action.run());
        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        image.setColorFilter(Color.WHITE);
        image.setPadding(ui_.dp(8), ui_.dp(8), ui_.dp(8), ui_.dp(8));
        image.setBackground(ui_.round(color, 12));
        item.addView(image, square(40));
        LinearLayout texts = column();
        texts.setPadding(ui_.dp(18), 0, 0, 0);
        texts.addView(ui_.text(title, 16, ui_.text, ui_.heavy));
        texts.addView(ui_.text(subtitle, 13, ui_.muted, ui_.regular));
        item.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(item);
    }

    private void settings(LinearLayout content) {
        profileHead(content, "@" + name, true);

        content.addView(section("Аккаунты"));
        for (JSONObject account : accounts()) {
            String other = account.optString("name");
            if (account.optString("token").equals(token)) continue;
            accountRow(content, ui_.avatar(other, 38, false), other, v -> switchTo(account));
        }
        ImageView plus = ui_.icon(R.drawable.ic_plus, Color.WHITE, 7, ui_.accent);
        plus.setClickable(false);
        plus.setLayoutParams(square(38));
        accountRow(content, plus, "Добавить аккаунт", v -> addAccount());

        content.addView(new View(this), new LinearLayout.LayoutParams(1, ui_.dp(10)));
        option(content, R.drawable.ic_person, 0xFF2196E8, "Аккаунт", "Номер, дата рождения, «О себе»",
                this::editProfile);
        option(content, R.drawable.ic_chat, 0xFFEC9A1E, "Настройки чатов", "Обои, ночной режим, анимации",
                this::soon);
        option(content, R.drawable.ic_key, 0xFF3DBB4A, "Конфиденциальность", "Время захода, устройства, ключи доступа",
                this::soon);
        option(content, R.drawable.ic_sound, 0xFFE9485B, "Уведомления", "Звуки, звонки, счётчик сообщений",
                this::soon);
        option(content, R.drawable.ic_data, 0xFF4A6FE8, "Данные и память", "Сервер: " + server,
                () -> toast("Сообщения хранятся на сервере " + server));
        option(content, R.drawable.ic_folder, 0xFF2196E8, "Папки с чатами", "Сортировка чатов по папкам",
                this::soon);
        option(content, R.drawable.ic_laptop, 0xFF25AFC9, "Устройства", "Управление активными сеансами",
                this::soon);
        option(content, R.drawable.ic_battery, 0xFFEC7A26, "Энергосбережение", "Настройки батареи телефона",
                () -> startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)));
        option(content, R.drawable.ic_globe, 0xFFB266E0, "Язык", "Русский", () -> toast("Пока только русский"));
    }

    private void accountRow(LinearLayout content, View picture, String label, View.OnClickListener click) {
        LinearLayout item = row();
        item.setPadding(ui_.dp(11), ui_.dp(8), ui_.dp(10), ui_.dp(8));
        item.setBackground(ui_.pressable(0, 20));
        item.setOnClickListener(click);
        item.addView(picture);
        TextView text = oneLine(ui_.text(label, 16, ui_.text, ui_.heavy));
        text.setPadding(ui_.dp(19), 0, 0, 0);
        item.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView next = new ImageView(this);
        next.setImageResource(R.drawable.ic_next);
        next.setColorFilter(ui_.muted);
        item.addView(next, square(24));
        content.addView(item);
    }

    private void profile(LinearLayout content) {
        profileHead(content, "в сети", false);

        LinearLayout tiles = row();
        tile(tiles, R.drawable.ic_addphoto, "Выбрать фото", v -> soon());
        tile(tiles, R.drawable.ic_edit, "Изменить", v -> editProfile());
        tile(tiles, R.drawable.ic_settings, "Настройки", v -> openTab(2));
        content.addView(tiles);

        LinearLayout music = row();
        music.setPadding(ui_.dp(14), ui_.dp(7), ui_.dp(14), ui_.dp(7));
        music.setBackground(ui_.pressable(ui_.card, 18));
        music.setOnClickListener(v -> soon());
        ImageView note = new ImageView(this);
        note.setImageResource(R.drawable.ic_music);
        note.setColorFilter(ui_.accent);
        music.addView(note, square(18));
        TextView track = ui_.text("Добавить музыку", 13, ui_.text, ui_.bold);
        track.setPadding(ui_.dp(8), 0, 0, 0);
        music.addView(track);
        LinearLayout.LayoutParams mp = margins(-2, -2, 0, 12, 0, 8);
        mp.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(music, mp);

        content.addView(section("Канал"));
        option(content, R.drawable.ic_chat, ui_.accent, "Мой канал", "Каналы скоро появятся", this::soon);

        field(content, profile.optString("phone"), "Телефон");
        field(content, profile.optString("bio"), "О себе");
        field(content, "@" + name, "Имя пользователя");
        field(content, profile.optString("birthday"), "День рождения");
    }

    private void tile(LinearLayout parent, int icon, String label, View.OnClickListener click) {
        LinearLayout tile = column();
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(0, ui_.dp(12), 0, ui_.dp(10));
        tile.setBackground(ui_.pressable(ui_.card, 20));
        tile.setOnClickListener(click);
        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        image.setColorFilter(ui_.accent);
        tile.addView(image, square(26));
        TextView text = ui_.text(label, 12, ui_.text, ui_.bold);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, ui_.dp(5), 0, 0);
        tile.addView(text);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.setMargins(ui_.dp(5), 0, ui_.dp(5), 0);
        parent.addView(tile, p);
    }

    /** Значение крупно, подпись под ним. */
    private void field(LinearLayout content, String value, String label) {
        LinearLayout box = column();
        box.setPadding(ui_.dp(14), ui_.dp(10), ui_.dp(14), ui_.dp(10));
        box.setBackground(ui_.pressable(0, 18));
        box.setOnClickListener(v -> editProfile());
        box.addView(ui_.text(value.isEmpty() ? "Не указано" : value, 16,
                value.isEmpty() ? ui_.muted : ui_.text, ui_.heavy));
        box.addView(ui_.text(label, 13, ui_.muted, ui_.regular));
        content.addView(box);
    }

    private void loadProfile() {
        run(() -> Api.call(server, "/profile", token, null), result -> {
            boolean changed = !result.toString().equals(profile.toString());
            profile = result;
            if (changed && peer == null && tab == 3) showMain();
        });
    }

    private void editProfile() {
        LinearLayout form = column();
        form.setPadding(ui_.dp(20), ui_.dp(8), ui_.dp(20), 0);
        String[] keys = {"phone", "bio", "birthday"};
        String[] hints = {"Телефон", "О себе", "День рождения"};
        EditText[] inputs = new EditText[keys.length];
        for (int i = 0; i < keys.length; i++) {
            inputs[i] = new EditText(this);
            inputs[i].setHint(hints[i]);
            inputs[i].setText(profile.optString(keys[i]));
            form.addView(inputs[i]);
        }
        new AlertDialog.Builder(this).setTitle("Изменить профиль").setView(form)
                .setPositiveButton("Сохранить", (d, w) -> {
                    JSONObject data = new JSONObject();
                    try {
                        for (int i = 0; i < keys.length; i++) data.put(keys[i], inputs[i].getText().toString());
                    } catch (JSONException e) {
                        return;
                    }
                    run(() -> Api.call(server, "/profile", token, data), result -> {
                        profile = result;
                        if (peer == null) showMain();
                        toast("Сохранено");
                    });
                })
                .setNegativeButton("Отмена", null).show();
    }

    // ---------- несколько аккаунтов ----------

    private List<JSONObject> accounts() {
        List<JSONObject> list = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(prefs.getString("accounts", "[]"));
            for (int i = 0; i < saved.length(); i++) list.add(saved.getJSONObject(i));
        } catch (JSONException e) {
            prefs.edit().remove("accounts").apply();
        }
        return list;
    }

    /** Убирает аккаунт с тем же именем и сервером и, если add, записывает текущий. */
    private void storeAccount(boolean add) {
        JSONArray result = new JSONArray();
        for (JSONObject a : accounts()) {
            if (!(a.optString("name").equals(name) && a.optString("server").equals(server))) result.put(a);
        }
        if (add) {
            try {
                result.put(new JSONObject().put("server", server).put("name", name).put("token", token));
            } catch (JSONException e) {
                return;
            }
        }
        prefs.edit().putString("accounts", result.toString()).apply();
    }

    private void forgetScreenState() {
        session++;
        token = null;
        dock = null;
        scrim = null;
        profile = new JSONObject();
        messages.clear();
        users.clear();
        online.clear();
    }

    private void switchTo(JSONObject account) {
        forgetScreenState();
        server = account.optString("server");
        name = account.optString("name");
        token = account.optString("token");
        prefs.edit().putString("server", server).putString("name", name).putString("token", token).apply();
        tab = 0;
        startPolling();
        showMain();
    }

    private void addAccount() {
        forgetScreenState();
        prefs.edit().remove("token").apply();
        name = "";
        showLogin();
    }

    private void searchDialog() {
        EditText query = new EditText(this);
        query.setHint("Имя");
        query.setSingleLine(true);
        new AlertDialog.Builder(this).setTitle("Поиск").setView(query)
                .setPositiveButton("Найти", (d, w) -> {
                    String q = query.getText().toString().trim().toLowerCase();
                    for (String user : users) {
                        if (!q.isEmpty() && user.contains(q)) {
                            showChat(user);
                            return;
                        }
                    }
                    toast("Никого не нашлось");
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void showChat(String user) {
        if (dock != null) dock.collapse();
        peer = user;
        rows = null;
        lastDay = "";
        LinearLayout root = screen();

        LinearLayout header = row();
        header.setPadding(ui_.dp(8), ui_.dp(8), ui_.dp(8), ui_.dp(8));
        header.setBackground(ui_.round(ui_.card, 30));
        ImageView back = ui_.icon(R.drawable.ic_back, ui_.text, 10, 0);
        back.setOnClickListener(v -> showMain());
        header.addView(back, square(44));
        header.addView(ui_.avatar(user, 46, online.contains(user)), margins(-2, -2, 4, 0, 0, 0));
        LinearLayout who = column();
        who.setPadding(ui_.dp(12), 0, 0, 0);
        who.addView(oneLine(ui_.text(user, 17, ui_.text, ui_.heavy)));
        status = ui_.text(online.contains(user) ? "в сети" : "не в сети", 12, ui_.muted, ui_.regular);
        who.addView(status);
        header.addView(who, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView call = ui_.icon(R.drawable.ic_call, ui_.text, 11, 0);
        call.setOnClickListener(v -> soon());
        header.addView(call, square(46));
        root.addView(header, margins(-1, -2, 10, 10, 10, 0));

        chatList = column();
        chatList.setPadding(ui_.dp(12), ui_.dp(8), ui_.dp(12), ui_.dp(8));
        chatScroll = new ScrollView(this);
        chatScroll.addView(chatList);
        root.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bar = row();
        bar.setGravity(Gravity.BOTTOM);
        ImageView camera = ui_.icon(R.drawable.ic_camera, Color.WHITE, 12, ui_.accent);
        camera.setOnClickListener(v -> soon());
        bar.addView(camera, square(50));

        LinearLayout pill = row();
        pill.setBackground(ui_.round(ui_.card, 26));
        pill.setPadding(ui_.dp(16), 0, ui_.dp(4), 0);
        EditText message = new EditText(this);
        message.setHint("Сообщение...");
        message.setHintTextColor(ui_.muted);
        message.setTextColor(ui_.text);
        message.setTypeface(ui_.regular);
        message.setTextSize(15);
        message.setMaxLines(4);
        message.setBackground(null);
        message.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        pill.addView(message, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView clip = ui_.icon(R.drawable.ic_clip, ui_.muted, 8, 0);
        clip.setOnClickListener(v -> soon());
        pill.addView(clip, square(40));
        ImageView emoji = ui_.icon(R.drawable.ic_emoji, ui_.muted, 8, 0);
        emoji.setOnClickListener(v -> emojiDialog(message));
        pill.addView(emoji, square(40));
        pill.setMinimumHeight(ui_.dp(50));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, -2, 1);
        pp.setMargins(ui_.dp(8), 0, ui_.dp(8), 0);
        bar.addView(pill, pp);

        ImageView send = ui_.icon(R.drawable.ic_send, Color.WHITE, 13, ui_.accent);
        send.setOnClickListener(v -> {
            String value = message.getText().toString().trim();
            if (value.isEmpty()) return;
            run(() -> Api.call(server, "/send", token, new JSONObject().put("to", user).put("text", value)),
                    result -> message.setText(""));
        });
        bar.addView(send, square(50));
        root.addView(bar, margins(-1, -2, 10, 4, 10, 10));
        setContentView(root);

        for (JSONObject m : messages) addBubble(m);
        loadUsers();
    }

    private void emojiDialog(EditText target) {
        String[] emoji = {"😊", "😂", "❤️", "👍", "👋", "🔥", "😢", "😮", "💕", "✨"};
        new AlertDialog.Builder(this).setItems(emoji, (d, i) ->
                target.getText().insert(Math.max(target.getSelectionStart(), 0), emoji[i])).show();
    }

    private void addBubble(JSONObject m) {
        if (chatList == null || peer == null) return;
        boolean mine = m.optString("from").equals(name) && m.optString("to").equals(peer);
        boolean theirs = m.optString("from").equals(peer) && m.optString("to").equals(name);
        if (!mine && !theirs) return;
        if (theirs) markRead(peer, m.optLong("id"));

        String day = day(m);
        if (!day.equals(lastDay)) {
            lastDay = day;
            TextView chip = ui_.text(day, 12, ui_.muted, ui_.bold);
            chip.setPadding(ui_.dp(14), ui_.dp(6), ui_.dp(14), ui_.dp(6));
            chip.setBackground(ui_.round(ui_.card, 20));
            LinearLayout.LayoutParams p = margins(-2, -2, 0, 8, 0, 4);
            p.gravity = Gravity.CENTER_HORIZONTAL;
            chatList.addView(chip, p);
        }

        LinearLayout bubble = column();
        bubble.setPadding(ui_.dp(16), ui_.dp(10), ui_.dp(14), ui_.dp(8));
        GradientDrawable shape = ui_.round(mine ? ui_.mine : ui_.theirs, 22);
        float big = ui_.dp(22), small = ui_.dp(5);
        float right = mine ? small : big, left = mine ? big : small;
        shape.setCornerRadii(new float[]{big, big, big, big, right, right, left, left});
        bubble.setBackground(shape);
        TextView body = ui_.text(m.optString("text"), 15.5f, mine ? ui_.mineText : ui_.text, ui_.bold);
        body.setMaxWidth(getResources().getDisplayMetrics().widthPixels * 3 / 4);
        bubble.addView(body, new LinearLayout.LayoutParams(-2, -2));
        TextView time = ui_.text(clock(m) + (mine ? "  ✓" : ""), 11,
                mine ? (ui_.mineText & 0x00FFFFFF | 0xB0000000) : ui_.muted, ui_.regular);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, -2);
        tp.gravity = Gravity.END;
        bubble.addView(time, tp);

        LinearLayout.LayoutParams p = margins(-2, -2, 0, 7, 0, 0);
        p.gravity = mine ? Gravity.END : Gravity.START;
        chatList.addView(bubble, p);
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    private String clock(JSONObject m) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(m.optLong("time") * 1000));
    }

    private String day(JSONObject m) {
        long time = m.optLong("time") * 1000;
        if (DateUtils.isToday(time)) return "Сегодня";
        return new SimpleDateFormat("d MMMM", new Locale("ru")).format(new Date(time));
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
                    tab = 0;
                    storeAccount(true);
                    startPolling();
                    showMain();
                });
    }

    private void logout() {
        storeAccount(false);
        forgetScreenState();
        prefs.edit().remove("token").apply();
        List<JSONObject> rest = accounts();
        if (rest.isEmpty()) showLogin();
        else switchTo(rest.get(rest.size() - 1));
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
                        if (!fresh.isEmpty()) fillRows();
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

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout screen() {
        LinearLayout l = column();
        l.setBackground(ui_.background());
        return l;
    }

    private LinearLayout.LayoutParams square(int size) {
        return new LinearLayout.LayoutParams(ui_.dp(size), ui_.dp(size));
    }

    private LinearLayout.LayoutParams margins(int w, int h, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(ui_.dp(left), ui_.dp(top), ui_.dp(right), ui_.dp(bottom));
        return p;
    }

    private LinearLayout.LayoutParams spaced(int height, int top) {
        return margins(-1, height < 0 ? height : ui_.dp(height), 0, top, 0, 0);
    }

    private TextView oneLine(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private EditText field(LinearLayout parent, String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(InputType.TYPE_CLASS_TEXT | type);
        e.setText(value);
        e.setTextColor(ui_.text);
        e.setHintTextColor(ui_.muted);
        e.setTypeface(ui_.bold);
        e.setTextSize(15);
        e.setBackground(ui_.round(ui_.card, 20));
        e.setPadding(ui_.dp(20), 0, ui_.dp(20), 0);
        parent.addView(e, spaced(54, 10));
        return e;
    }

    private TextView wideButton(String label, int color, int textColor, View.OnClickListener click) {
        TextView b = ui_.text(label, 16, textColor, ui_.heavy);
        b.setGravity(Gravity.CENTER);
        b.setBackground(ui_.pressable(color, 27));
        b.setOnClickListener(click);
        return b;
    }

    private void soon() {
        toast("Скоро будет");
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
