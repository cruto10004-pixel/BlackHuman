package com.blackhuman.app;

import android.app.Activity;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.WindowInsets;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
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

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements RubberDock.Host {
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService io = Executors.newSingleThreadExecutor();
    final ExecutorService side = Executors.newCachedThreadPool();   // запросы к другим аккаунтам, не мешают основным
    boolean usersLoaded;         // список пользователей получен с сервера или взят из кэша
    Runnable usersChanged;       // поиск ждёт список пользователей
    final List<JSONObject> messages = new ArrayList<>();

    SharedPreferences prefs;
    String server, name, token;
    String peer;                 // с кем открыт чат
    volatile int session;        // меняется при входе и выходе, останавливает старый опрос
    LinearLayout chatList;
    ScrollView chatScroll;
    Ui ui_;
    int tab;                     // 0 чаты, 1 контакты, 2 настройки, 3 профиль
    JSONObject profile = new JSONObject();
    Motion.Enter enter = Motion.Enter.NONE;   // как показать следующий экран
    boolean cascade;             // выезжают ли строки списка при показе
    Popup popup;                 // открытое окно
    View page;                   // текущая страница без нижней панели
    View banner;                 // всплывающее сообщение
    boolean waiting;             // ждём конца анимации перед действием
    LinearLayout rows;           // список на главном экране
    RubberDock dock;
    final AccountScreens account = new AccountScreens(this);
    Runnable subBack;            // действие «назад» на вложенной странице
    final Map<String, String> names = new HashMap<>();
    View scrim;                  // закрывает карточку панели по нажатию мимо
    TextView status;             // «в сети» в шапке чата
    String lastDay = "";
    final List<String> users = new ArrayList<>();
    final Set<String> online = new HashSet<>();

    final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (token != null) loadUsers();
            ui.postDelayed(this, 15000);
        }
    };

    interface Task {
        JSONObject run() throws Exception;
    }

    interface Done {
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
            loadUsersCache();
            startPolling();
            storeAccount(true);
            showMain();
        }
    }

    void styleBars() {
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

    void loadUsers() {
        run(() -> Api.call(server, "/users", token, null), result -> {
            users.clear();
            online.clear();
            names.clear();
            JSONObject shown = result.optJSONObject("names");
            for (java.util.Iterator<String> it = shown == null ? null : shown.keys(); it != null && it.hasNext(); ) {
                String key = it.next();
                names.put(key, shown.optString(key));
            }
            JSONArray all = result.getJSONArray("users");
            for (int i = 0; i < all.length(); i++) users.add(all.getString(i));
            JSONArray on = result.optJSONArray("online");
            for (int i = 0; on != null && i < on.length(); i++) online.add(on.getString(i));
            usersLoaded = true;
            saveUsersCache();
            try {
                adoptName(result.optString("me"));
                applyRenames(result.optJSONArray("renames"));
            } catch (RuntimeException e) {
                // сбой в переименованиях не должен оставлять список пустым
            }
            fillRows();
            if (usersChanged != null) usersChanged.run();
            if (peer == null && dock != null) dock.refreshCard(false);
            if (peer != null) status.setText(online.contains(peer) ? "в сети" : "не в сети");
        });
    }

    String usersKey() {
        return "users:" + server + ":" + name;
    }

    /** Запоминаем список, чтобы после смены аккаунта экран не пустел, пока идёт запрос. */
    void saveUsersCache() {
        try {
            JSONObject cache = new JSONObject().put("users", new JSONArray(users));
            JSONObject shown = new JSONObject();
            for (Map.Entry<String, String> e : names.entrySet()) shown.put(e.getKey(), e.getValue());
            prefs.edit().putString(usersKey(), cache.put("names", shown).toString()).apply();
        } catch (JSONException ignored) {
            // кэш необязателен
        }
    }

    void loadUsersCache() {
        users.clear();
        online.clear();
        names.clear();
        usersLoaded = false;
        try {
            JSONObject cache = new JSONObject(prefs.getString(usersKey(), "{}"));
            JSONArray all = cache.optJSONArray("users");
            if (all == null) return;
            for (int i = 0; i < all.length(); i++) users.add(all.getString(i));
            JSONObject shown = cache.optJSONObject("names");
            for (java.util.Iterator<String> it = shown == null ? null : shown.keys(); it != null && it.hasNext(); ) {
                String key = it.next();
                names.put(key, shown.optString(key));
            }
            usersLoaded = true;
        } catch (JSONException ignored) {
            users.clear();
            names.clear();
        }
    }

    @Override
    protected void onDestroy() {
        closePopup();
        session++;
        io.shutdown();
        side.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (subBack != null) subBack.run();
        else if (peer == null && dock != null && dock.isExpanded()) dock.collapse();
        else if (peer != null) closeChat();
        else if (token != null && tab != 0) openTab(0);
        else if (token == null && !accounts().isEmpty()) switchTo(accounts().get(accounts().size() - 1));
        else super.onBackPressed();
    }

    // ---------- экраны ----------

    void showLogin() {
        subBack = null;
        account.reset();
        peer = null;
        chatList = null;
        rows = null;
        LinearLayout root = screen();
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(ui_.dp(28), 0, ui_.dp(28), 0);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui_.dp(88), ui_.dp(88));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(logo, lp);
        TextView title = ui_.text("MAX", 32, ui_.text, ui_.heavy);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, ui_.dp(16), 0, ui_.dp(24));
        root.addView(title);

        EditText serverInput = field(root, "Адрес сервера", server, InputType.TYPE_TEXT_VARIATION_URI);
        EditText nameInput = field(root, "Имя", name, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText passInput = field(root, "Пароль", "", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(wideButton("Войти", ui_.accent, ui_.onAccent,
                v -> act(v, Motion.Icon.RUBBER,
                () -> auth("/login", serverInput, nameInput, passInput))), spaced(56, 8));
        root.addView(wideButton("Регистрация", ui_.chip, ui_.text,
                v -> act(v, Motion.Icon.PULSE,
                () -> auth("/register", serverInput, nameInput, passInput))), spaced(56, 10));
        setContentView(root);
        page = root;
        Motion.enter(root, takeEnter());
    }

    /** Главный экран: вкладки «Чаты», «Контакты», «Настройки». */
    void showMain() {
        subBack = null;
        account.reset();
        peer = null;
        chatList = null;
        rows = null;
        cascade = enter != Motion.Enter.NONE && Motion.direction(enter) == 0;
        LinearLayout root = screen();

        TextView barTitle = ui_.text(tab == 2 ? "Настройки" : name, 19, ui_.text, ui_.heavy);
        LinearLayout cover = null;   // шапка профиля лежит поверх прокрутки
        if (tab == 2) topBar(root, barTitle, true);
        else if (tab == 3) cover = makeTopBar(barTitle, false, true);
        LinearLayout header = row();
        header.setPadding(ui_.dp(16), ui_.dp(14), ui_.dp(12), ui_.dp(10));
        header.addView(ui_.avatar(name, 48, false));
        String heading = new String[]{"MAX", "Контакты", "Настройки", "Профиль"}[tab];
        TextView title = ui_.text(heading, 24, ui_.text, ui_.heavy);
        title.setPadding(ui_.dp(14), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (tab < 2) {
            header.addView(ui_.icon(R.drawable.ic_search, ui_.text, 10, 0), square(46));
            header.getChildAt(header.getChildCount() - 1).setOnClickListener(v -> act(v, Motion.Icon.LOOK, this::searchDialog));
        }
        if (tab < 2) root.addView(header);

        if (tab == 0) {
            LinearLayout chips = row();
            chips.setPadding(ui_.dp(16), 0, ui_.dp(16), ui_.dp(10));
            String[] labels = {"Все", "Чаты", "Группы", "Каналы"};
            for (int i = 0; i < labels.length; i++) {
                TextView chip = ui_.text(labels[i], 13, i == 0 ? ui_.onAccent : ui_.muted, ui_.bold);
                chip.setPadding(ui_.dp(16), ui_.dp(9), ui_.dp(16), ui_.dp(9));
                chip.setBackground(ui_.pressable(i == 0 ? ui_.accent : ui_.card, 20));
                if (i > 1) chip.setOnClickListener(v -> {
                    Motion.play(v, Motion.Icon.RUBBER);
                    soon();
                });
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
        if (cover != null) body.addView(cover, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        if (tab == 2) {
            settings(content);
        } else if (tab == 3) {
            profile(content);
        } else {
            rows = content;
            fillRows();
        }
        if (tab == 0) {
            ImageView fab = ui_.icon(R.drawable.ic_edit, ui_.onAccent, 18, ui_.accent);
            fab.setElevation(ui_.dp(6));
            fab.setOnClickListener(v -> then(v, Motion.Icon.SPIN, 220, () -> openTab(1)));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(ui_.dp(62), ui_.dp(62),
                    Gravity.BOTTOM | Gravity.END);
            p.setMargins(0, 0, ui_.dp(18), ui_.dp(80));
            body.addView(fab, p);
        }
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        if (tab >= 2) {
            float start = ui_.dp(tab == 3 ? 150 : 110), range = ui_.dp(tab == 3 ? 40 : 50);
            ColorDrawable veil = new ColorDrawable(ui_.bg);
            veil.setAlpha(0);
            if (cover != null) cover.setBackground(veil);
            scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
                float shown = Math.max(0, Math.min(1, (y - start) / range));
                barTitle.setAlpha(shown);
                veil.setAlpha((int) (shown * 235));
            });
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
            String[] labels = {"Чаты", "Контакты", "Настройки", "Профиль"};
            dock = new RubberDock(this, ui_, icons, labels, tab, this);
        } else if (dock.getParent() != null) {
            ((ViewGroup) dock.getParent()).removeView(dock);
        }
        scrim.setVisibility(dock.isExpanded() ? View.VISIBLE : View.GONE);
        layers.addView(dock, dock.dockParams());
        dock.select(tab);
        Motion.Enter how = takeEnter();
        present(layers, root, how);
        if (how != Motion.Enter.NONE && Motion.direction(how) == 0 && tab >= 2) {
            for (int i = 0; i < content.getChildCount(); i++) Motion.cascade(content.getChildAt(i), i);
        }
        loadUsers();
        if (tab >= 2) loadProfile();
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
            card.addView(wideButton("Выйти из аккаунта", ui_.accent, ui_.onAccent, v -> then(v, Motion.Icon.SQUASH, 240, this::logout)), spaced(48, 14));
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
            item.addView(ui_.avatar(display(user), 40, online.contains(user)));
            TextView label = oneLine(ui_.text(display(user), 15, ui_.text, ui_.bold));
            label.setPadding(ui_.dp(12), 0, 0, 0);
            item.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            if (index == 0) item.addView(ui_.text(String.valueOf(unread(user)), 13, ui_.accent, ui_.heavy));
            item.setOnClickListener(v -> openChat(user));
            card.addView(item);
        }
    }

    int unread(String user) {
        int n = 0;
        for (JSONObject m : messages) {
            if (m.optString("from").equals(user) && m.optLong("id") > readId(user)) n++;
        }
        return n;
    }

    void openTab(int index) {
        if (index != tab) enter = index > tab ? Motion.Enter.TAB_RIGHT : Motion.Enter.TAB_LEFT;
        tab = index;
        showMain();
    }

    JSONObject lastWith(String user) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            JSONObject m = messages.get(i);
            if (m.optString("from").equals(user) || m.optString("to").equals(user)) return m;
        }
        return null;
    }

    long readId(String user) {
        return prefs.getLong("read:" + server + ":" + name + ":" + user, 0);
    }

    void markRead(String user, long id) {
        if (id > readId(user)) prefs.edit().putLong("read:" + server + ":" + name + ":" + user, id).apply();
    }

    void fillRows() {
        if (rows == null) return;
        rows.removeAllViews();
        List<String> list = new ArrayList<>(users);
        if (tab == 0) {
            list.sort((a, b) -> Long.compare(idOf(lastWith(b)), idOf(lastWith(a))));
        }
        if (list.isEmpty()) {
            TextView empty = ui_.text(usersLoaded ? "Пока никого.\nЗарегистрируй второго пользователя." : "Загрузка…",
                    15, ui_.muted, ui_.regular);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, ui_.dp(80), 0, 0);
            rows.addView(empty);
        }
        for (int i = 0; i < list.size(); i++) {
            View item = userRow(list.get(i));
            rows.addView(item);
            if (cascade) Motion.cascade(item, i);
        }
        if (!list.isEmpty()) cascade = false;
    }

    static long idOf(JSONObject m) {
        return m == null ? 0 : m.optLong("id");
    }

    View userRow(String user) {
        JSONObject last = tab == 0 ? lastWith(user) : null;
        LinearLayout item = row();
        item.setPadding(ui_.dp(10), ui_.dp(9), ui_.dp(10), ui_.dp(9));
        item.setBackground(ui_.pressable(0, 22));
        item.setOnClickListener(v -> openChat(user));
        item.addView(ui_.avatar(display(user), 56, online.contains(user)));

        LinearLayout middle = column();
        middle.setPadding(ui_.dp(14), 0, ui_.dp(8), 0);
        middle.addView(oneLine(ui_.text(display(user), 16, ui_.text, ui_.heavy)));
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
                TextView badge = ui_.text(String.valueOf(unread), 12, ui_.onAccent, ui_.bold);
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
    void topBar(LinearLayout root, TextView title, boolean withSearch) {
        root.addView(makeTopBar(title, withSearch, false));
    }

    /** compact: поля как на экране профиля, шапка лежит поверх прокрутки. */
    LinearLayout makeTopBar(TextView title, boolean withSearch, boolean compact) {
        LinearLayout bar = row();
        if (compact) bar.setPadding(ui_.dp(6), ui_.dp(5), ui_.dp(6), 0);
        else bar.setPadding(ui_.dp(12), ui_.dp(10), ui_.dp(12), ui_.dp(6));
        ImageView qr = ui_.icon(R.drawable.ic_qr, ui_.text, 11, ui_.card);
        qr.setOnClickListener(v -> act(v, Motion.Icon.FLIP, this::soon));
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
            search.setOnClickListener(v -> act(v, Motion.Icon.LOOK, this::searchDialog));
            actions.addView(search, square(46));
        }
        ImageView more = ui_.icon(R.drawable.ic_more, ui_.text, 11, 0);
        more.setOnClickListener(v -> act(v, Motion.Icon.QUARTER, this::menu));
        actions.addView(more, square(46));
        bar.addView(actions);
        return bar;
    }

    void profileHead(LinearLayout content, String subtitle, boolean badge) {
        FrameLayout photo = new FrameLayout(this);
        photo.addView(ui_.avatar(myDisplay(), 108, false));
        if (badge) {
            ImageView add = ui_.icon(R.drawable.ic_plus, Color.WHITE, 5, ui_.tile);
            add.setOnClickListener(v -> act(v, Motion.Icon.QUARTER, this::soon));
            photo.addView(add, new FrameLayout.LayoutParams(ui_.dp(34), ui_.dp(34), Gravity.BOTTOM | Gravity.END));
        }
        LinearLayout.LayoutParams p = margins(-2, -2, 0, 4, 0, 0);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        photo.setOnClickListener(v -> Motion.play(v, Motion.Icon.BOUNCE));
        content.addView(photo, p);
        TextView title = ui_.text(myDisplay(), 25, ui_.text, ui_.heavy);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, ui_.dp(12), 0, 0);
        content.addView(title);
        TextView sub = ui_.text(subtitle, 14, ui_.muted, ui_.bold);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, ui_.dp(2), 0, ui_.dp(16));
        content.addView(sub);
    }

    TextView section(String value) {
        TextView t = ui_.text(value, 15, ui_.accent, ui_.heavy);
        t.setPadding(ui_.dp(14), ui_.dp(12), ui_.dp(14), ui_.dp(6));
        return t;
    }

    /** Строка настроек: цветной значок, название и пояснение под ним. */
    void option(LinearLayout content, int icon, int color, Motion.Icon motion, String title,
                        String subtitle, Runnable action) {
        LinearLayout item = row();
        item.setPadding(ui_.dp(10), ui_.dp(11), ui_.dp(10), ui_.dp(11));
        item.setBackground(ui_.pressable(0, 20));
        ImageView image = new ImageView(this);
        item.setOnClickListener(v -> {
            // перед уходом на системный экран даём анимации доиграть
            if (motion == Motion.Icon.BLINK) then(image, motion, 420, action);
            else act(image, motion, action);
        });
        image.setImageResource(icon);
        image.setColorFilter(Color.WHITE);
        image.setPadding(ui_.dp(8), ui_.dp(8), ui_.dp(8), ui_.dp(8));
        image.setBackground(ui_.round(ui_.tile, 12));   // все значки настроек одного серого цвета
        item.addView(image, square(40));
        LinearLayout texts = column();
        texts.setPadding(ui_.dp(18), 0, 0, 0);
        texts.addView(ui_.text(title, 16, ui_.text, ui_.heavy));
        texts.addView(ui_.text(subtitle, 13, ui_.muted, ui_.regular));
        item.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(item);
    }

    void settings(LinearLayout content) {
        profileHead(content, "@" + name, true);

        content.addView(section("Аккаунты"));
        for (JSONObject account : accounts()) {
            String other = account.optString("name");
            if (account.optString("token").equals(token)) continue;
            accountRow(content, ui_.avatar(other, 38, false), other,
                    v -> then(((ViewGroup) v).getChildAt(0), Motion.Icon.FLIP, 240, () -> switchTo(account)));
        }
        ImageView plus = ui_.icon(R.drawable.ic_plus, Color.WHITE, 7, ui_.tile);
        plus.setClickable(false);
        plus.setLayoutParams(square(38));
        accountRow(content, plus, "Добавить аккаунт",
                v -> then(((ViewGroup) v).getChildAt(0), Motion.Icon.SPIN, 240, this::addAccount));

        content.addView(new View(this), new LinearLayout.LayoutParams(1, ui_.dp(10)));
        option(content, R.drawable.ic_person, 0xFF2196E8, Motion.Icon.BOUNCE, "Аккаунт", "Номер, дата рождения, «О себе»",
                this::editProfile);
        option(content, R.drawable.ic_chat, 0xFFEC9A1E, Motion.Icon.WOBBLE, "Настройки чатов", "Обои, ночной режим, анимации",
                this::soon);
        option(content, R.drawable.ic_key, 0xFF3DBB4A, Motion.Icon.TURN, "Конфиденциальность", "Время захода, устройства, ключи доступа",
                this::soon);
        option(content, R.drawable.ic_sound, 0xFFE9485B, Motion.Icon.RING, "Уведомления", "Звуки, звонки, счётчик сообщений",
                this::soon);
        option(content, R.drawable.ic_data, 0xFF4A6FE8, Motion.Icon.SPIN, "Данные и память", "Сервер: " + server,
                () -> notice("Данные и память", "Сообщения хранятся на сервере\n" + server));
        option(content, R.drawable.ic_folder, 0xFF2196E8, Motion.Icon.OPEN, "Папки с чатами", "Сортировка чатов по папкам",
                this::soon);
        option(content, R.drawable.ic_laptop, 0xFF25AFC9, Motion.Icon.SQUASH, "Устройства", "Управление активными сеансами",
                this::soon);
        option(content, R.drawable.ic_battery, 0xFFEC7A26, Motion.Icon.BLINK, "Энергосбережение", "Настройки батареи телефона",
                () -> startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)));
        option(content, R.drawable.ic_globe, 0xFFB266E0, Motion.Icon.GLOBE, "Язык", "Русский", () -> toast("Пока только русский"));
    }

    void accountRow(LinearLayout content, View picture, String label, View.OnClickListener click) {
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

    /** Экран профиля: размеры и расположение сняты со скриншота (1080 px ≈ 392 dp). */
    void profile(LinearLayout content) {
        FrameLayout photo = new FrameLayout(this);
        photo.addView(ui_.avatar(myDisplay(), 96, false));
        photo.setOnClickListener(v -> Motion.play(v, Motion.Icon.BOUNCE));
        LinearLayout.LayoutParams ph = margins(-2, -2, 0, 34, 0, 0);
        ph.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(photo, ph);
        TextView title = oneLine(ui_.text(myDisplay(), 20, ui_.text, ui_.heavy));
        title.setGravity(Gravity.CENTER);
        title.setPadding(ui_.dp(24), ui_.dp(18), ui_.dp(24), 0);
        content.addView(title);
        TextView sub = ui_.text("в сети", 15, ui_.accent, ui_.heavy);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, ui_.dp(2), 0, 0);
        content.addView(sub);

        LinearLayout tiles = row();
        tiles.setPadding(ui_.dp(6), ui_.dp(21), ui_.dp(6), 0);
        tile(tiles, R.drawable.ic_addphoto, "Выбрать фото", Motion.Icon.SHUTTER, this::soon);
        tile(tiles, R.drawable.ic_edit, "Изменить", Motion.Icon.TILT, this::editProfile);
        tile(tiles, R.drawable.ic_settings, "Настройки", Motion.Icon.SPIN, () -> openTab(2));
        content.addView(tiles);

        LinearLayout music = row();
        music.setPadding(ui_.dp(12), ui_.dp(2), ui_.dp(12), ui_.dp(2));
        music.setBackground(ui_.pressable(ui_.card, 20));
        music.setOnClickListener(v -> act(((ViewGroup) v).getChildAt(0), Motion.Icon.HOP, this::soon));
        ImageView note = new ImageView(this);
        note.setImageResource(R.drawable.ic_music);
        note.setColorFilter(ui_.text);
        music.addView(note, square(16));
        TextView track = ui_.text("Добавить музыку", 13, ui_.text, ui_.bold);
        track.setPadding(ui_.dp(8), 0, 0, 0);
        music.addView(track);
        LinearLayout.LayoutParams mp = margins(-2, -2, 0, 10, 0, 0);
        mp.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(music, mp);

        // канал: заголовок, число записей, последняя запись
        String channelName = profile.optString("channel");
        JSONObject data = profile.optJSONObject("channel_data");
        JSONArray posts = data == null ? null : data.optJSONArray("posts");
        int count = posts == null ? 0 : posts.length();
        JSONObject latest = count > 0 ? posts.optJSONObject(0) : null;

        LinearLayout head = row();
        head.setPadding(ui_.dp(21), ui_.dp(33), ui_.dp(21), 0);
        head.addView(ui_.text("Канал", 16, ui_.text, ui_.heavy));
        if (count > 0) {
            TextView chip = ui_.text(count + " " + plural(count, "запись", "записи", "записей"), 12, ui_.text, ui_.bold);
            chip.setPadding(ui_.dp(10), ui_.dp(2), ui_.dp(10), ui_.dp(2));
            chip.setBackground(ui_.round(ui_.card, 20));
            head.addView(chip, margins(-2, -2, 5, 0, 0, 0));
        }
        content.addView(head);

        LinearLayout item = row();
        item.setGravity(Gravity.TOP);
        item.setPadding(ui_.dp(20), ui_.dp(5), ui_.dp(20), ui_.dp(4));
        item.setBackground(ui_.pressable(0, 18));
        View logo = channelName.isEmpty()
                ? ui_.icon(R.drawable.ic_plus, Color.WHITE, 16, ui_.tile)
                : ui_.avatar(channelName, 56, false);
        item.addView(logo, square(56));
        LinearLayout texts = column();
        texts.setPadding(ui_.dp(18), 0, 0, 0);
        LinearLayout line = row();
        line.addView(oneLine(ui_.text(channelName.isEmpty() ? "Создать канал" : channelName, 16, ui_.text, ui_.heavy)),
                new LinearLayout.LayoutParams(0, -2, 1));
        if (latest != null) {
            line.addView(ui_.text(new SimpleDateFormat("dd.MM.yy", Locale.getDefault())
                    .format(new Date(latest.optLong("time") * 1000)), 12, ui_.muted, ui_.regular));
        }
        texts.addView(line);
        String preview = channelName.isEmpty() ? "Здесь появятся твои записи"
                : latest == null ? "Записей пока нет" : latest.optString("text");
        TextView previewText = ui_.text(preview, 14, ui_.muted, ui_.regular);
        previewText.setMaxLines(2);
        previewText.setEllipsize(TextUtils.TruncateAt.END);
        previewText.setPadding(0, ui_.dp(3), 0, 0);
        texts.addView(previewText);
        item.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        item.setOnClickListener(v -> act(logo, Motion.Icon.HOP, () -> account.channel(name, null)));
        content.addView(item);

        content.addView(new View(this), new LinearLayout.LayoutParams(1, ui_.dp(20)));
        field(content, profile.optString("phone"), "Телефон");
        field(content, profile.optString("bio"), "О себе", true);
        field(content, "@" + name, "Имя пользователя");
        field(content, AccountScreens.pretty(profile.optString("birthday")), "День рождения");

        // вкладки публикаций
        HorizontalScrollView sections = new HorizontalScrollView(this);
        sections.setHorizontalScrollBarEnabled(false);
        sections.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sections.setBackground(ui_.round(ui_.card, 18));
        LinearLayout strip = row();
        strip.setPadding(ui_.dp(4), ui_.dp(4), ui_.dp(4), ui_.dp(4));
        String[] names = {"Публикации", "Архив публикаций", "Подарки"};
        for (int i = 0; i < names.length; i++) {
            int index = i;
            TextView label = ui_.text(names[i], 14, i == 0 ? ui_.text : ui_.muted, ui_.heavy);
            label.setGravity(Gravity.CENTER);
            label.setPadding(ui_.dp(12), 0, ui_.dp(12), 0);
            if (i == 0) label.setBackground(ui_.round(ui_.accentSoft, 14));
            label.setOnClickListener(v -> {
                Motion.play(v, Motion.Icon.RUBBER);
                if (index > 0) soon();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, ui_.dp(28));
            lp.rightMargin = ui_.dp(4);
            strip.addView(label, lp);
        }
        sections.addView(strip);
        content.addView(sections, margins(-1, -2, 5, 16, 5, 0));
        TextView none = ui_.text("Публикаций пока нет", 14, ui_.muted, ui_.regular);
        none.setGravity(Gravity.CENTER);
        none.setPadding(0, ui_.dp(36), 0, ui_.dp(8));
        content.addView(none);
    }

    static String plural(int n, String one, String few, String many) {
        int tail = n % 100;
        if (tail >= 11 && tail <= 14) return many;
        switch (n % 10) {
            case 1:
                return one;
            case 2:
            case 3:
            case 4:
                return few;
            default:
                return many;
        }
    }

    void tile(LinearLayout parent, int icon, String label, Motion.Icon motion, Runnable action) {
        LinearLayout tile = column();
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(0, ui_.dp(7), 0, ui_.dp(6));
        tile.setBackground(ui_.pressable(ui_.card, 24));
        ImageView image = new ImageView(this);
        tile.setOnClickListener(v -> {
            if (motion == Motion.Icon.SPIN) then(image, motion, 260, action);
            else act(image, motion, action);
        });
        image.setImageResource(icon);
        image.setColorFilter(ui_.text);
        tile.addView(image, square(22));
        TextView text = ui_.text(label, 13, ui_.text, ui_.bold);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, ui_.dp(3), 0, 0);
        tile.addView(text);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ui_.dp(55), 1);
        p.setMargins(ui_.dp(3.5f), 0, ui_.dp(3.5f), 0);
        parent.addView(tile, p);
    }

    /** Значение крупно, подпись под ним. */
    void field(LinearLayout content, String value, String label) {
        field(content, value, label, false);
    }

    /** mentions: слова вида @имя выделяются цветом. */
    void field(LinearLayout content, String value, String label, boolean mentions) {
        LinearLayout box = column();
        box.setPadding(ui_.dp(22), ui_.dp(10), ui_.dp(22), ui_.dp(10));
        box.setBackground(ui_.pressable(0, 18));
        box.setOnClickListener(v -> act(v, Motion.Icon.RUBBER, this::editProfile));
        SpannableString shown = new SpannableString(value.isEmpty() ? "Не указано" : value);
        if (mentions && !value.isEmpty()) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("@\\w{3,}").matcher(value);
            while (m.find()) {
                shown.setSpan(new ForegroundColorSpan(ui_.accent), m.start(), m.end(),
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        TextView text = ui_.text("", 17, value.isEmpty() ? ui_.muted : ui_.text, ui_.heavy);
        text.setText(shown);
        box.addView(text);
        TextView caption = ui_.text(label, 13, ui_.muted, ui_.regular);
        caption.setPadding(0, ui_.dp(3), 0, 0);
        box.addView(caption);
        content.addView(box);
    }

    void loadProfile() {
        String me = name;
        run(() -> {
            JSONObject mine = Api.call(server, "/profile", token, null);
            if (!mine.optString("channel").isEmpty()) {
                try {
                    mine.put("channel_data", Api.call(server,
                            "/channel?owner=" + java.net.URLEncoder.encode(me, "UTF-8"), token, null));
                } catch (Exception ignored) {
                    // превью канала необязательно
                }
            }
            return mine;
        }, result -> {
            boolean changed = !result.toString().equals(profile.toString());
            profile = result;
            if (changed && peer == null && subBack == null && tab >= 2) showMain();
        });
    }

    void editProfile() {
        account.open();
    }

    /** Вложенная страница: без нижней панели и со своим действием «назад». */
    void showSubpage(View root, Runnable back) {
        closePopupSoftly();
        if (dock != null) dock.collapse();
        peer = null;
        chatList = null;
        rows = null;
        subBack = back;
        FrameLayout layers = new FrameLayout(this);
        layers.addView(root);
        present(layers, root, takeEnter());
    }

    /** Имя пользователя изменилось: переносим отметки о прочтении и запись аккаунта. */
    void adoptName(String fresh) {
        if (fresh.isEmpty() || fresh.equals(name)) return;
        String old = name;
        storeAccount(false);
        SharedPreferences.Editor edit = prefs.edit();
        String from = "read:" + server + ":" + old + ":", to = "read:" + server + ":" + fresh + ":";
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (e.getKey().startsWith(from) && e.getValue() instanceof Long) {
                edit.putLong(to + e.getKey().substring(from.length()), (Long) e.getValue());
                edit.remove(e.getKey());
            }
        }
        name = fresh;
        edit.putString("name", name).apply();
        storeAccount(true);
        reloadMessages();
    }

    /** Кто-то сменил имя пользователя: переносим отметки и перечитываем переписку. */
    void applyRenames(JSONArray renames) {
        if (renames == null) return;
        String counter = "renames:" + server + ":" + name;
        int applied = prefs.getInt(counter, 0);
        SharedPreferences.Editor edit = prefs.edit();
        boolean changed = false;
        for (int i = 0; i < renames.length(); i++) {
            JSONArray r = renames.optJSONArray(i);
            if (r == null || r.optInt(0) <= applied) continue;
            applied = r.optInt(0);
            String was = r.optString(1), now = r.optString(2);
            long read = readId(was);
            if (read > 0) edit.putLong("read:" + server + ":" + name + ":" + now, read);
            for (JSONObject m : messages) {
                if (m.optString("from").equals(was) || m.optString("to").equals(was)) changed = true;
            }
            if (was.equals(peer)) peer = now;
        }
        edit.putInt(counter, applied).apply();
        if (changed) reloadMessages();
    }

    void reloadMessages() {
        messages.clear();
        startPolling();
        if (peer != null) showChat(peer);
    }

    String display(String user) {
        String value = names.get(user);
        return value == null ? user : value;
    }

    String myDisplay() {
        String full = (profile.optString("first") + " " + profile.optString("last")).trim();
        return full.isEmpty() ? name : full;
    }

    void menu() {
        Popup menu = open(Popup.Style.MENU);
        if (menu == null) return;
        menuItem(menu, R.drawable.ic_edit, "Изменить профиль", this::editProfile);
        menuItem(menu, R.drawable.ic_back, "Выйти из аккаунта", this::logout);
        menu.show();
    }

    void menuItem(Popup menu, int icon, String label, Runnable action) {
        LinearLayout item = row();
        item.setPadding(ui_.dp(12), ui_.dp(13), ui_.dp(12), ui_.dp(13));
        item.setBackground(ui_.pressable(0, 20));
        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        image.setColorFilter(ui_.accent);
        item.addView(image, square(20));
        TextView text = ui_.text(label, 14, ui_.text, ui_.bold);
        text.setPadding(ui_.dp(12), 0, 0, 0);
        item.addView(text);
        item.setOnClickListener(v -> {
            menu.dismiss();
            action.run();
        });
        menu.panel.addView(item);
    }

    /** Короткое окно с текстом. */
    void notice(String title, String text) {
        Popup window = open(Popup.Style.ZOOM);
        if (window == null) return;
        window.panel.addView(heading(title));
        TextView body = ui_.text(text, 14, ui_.muted, ui_.regular);
        body.setPadding(ui_.dp(6), ui_.dp(4), ui_.dp(6), ui_.dp(16));
        window.panel.addView(body);
        window.panel.addView(wideButton("Понятно", ui_.accent, ui_.onAccent, v -> window.dismiss()),
                new LinearLayout.LayoutParams(-1, ui_.dp(48)));
        window.show();
    }

    /** Новое окно или null, если одно уже открыто (защита от двойного нажатия). */
    Popup open(Popup.Style style) {
        if (popup != null) {
            if (popup.active()) return null;
            popup.dismissNow();   // прошлое окно ещё доигрывает закрытие
        }
        popup = new Popup(this, ui_, style);
        return popup;
    }

    void closePopup() {
        if (popup != null) popup.dismissNow();
        popup = null;
    }

    TextView heading(String value) {
        TextView t = ui_.text(value, 19, ui_.text, ui_.heavy);
        t.setPadding(ui_.dp(6), 0, 0, ui_.dp(6));
        return t;
    }

    EditText popupInput(LinearLayout parent, String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextColor(ui_.text);
        e.setHintTextColor(ui_.muted);
        e.setTypeface(ui_.bold);
        e.setTextSize(15);
        e.setBackground(ui_.round(ui_.bg, 18));
        e.setPadding(ui_.dp(16), 0, ui_.dp(16), 0);
        parent.addView(e, new LinearLayout.LayoutParams(-1, ui_.dp(50)));
        return e;
    }

    // ---------- несколько аккаунтов ----------

    List<JSONObject> accounts() {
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
    void storeAccount(boolean add) {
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

    void forgetScreenState() {
        closePopup();
        waiting = false;
        page = null;
        session++;
        token = null;
        dock = null;
        scrim = null;
        profile = new JSONObject();
        subBack = null;
        account.reset();
        names.clear();
        messages.clear();
        users.clear();
        online.clear();
        usersLoaded = false;
        usersChanged = null;
    }

    void switchTo(JSONObject account) {
        forgetScreenState();
        server = account.optString("server");
        name = account.optString("name");
        token = account.optString("token");
        prefs.edit().putString("server", server).putString("name", name).putString("token", token).apply();
        tab = 0;
        loadUsersCache();
        startPolling();
        enter = Motion.Enter.ACCOUNT;
        showMain();
    }

    void addAccount() {
        forgetScreenState();
        prefs.edit().remove("token").apply();
        name = "";
        enter = Motion.Enter.ADD_ACCOUNT;
        showLogin();
    }

    void searchDialog() {
        Popup search = open(Popup.Style.DROP);
        if (search == null) return;
        EditText query = popupInput(search.panel, "Поиск по имени", "");
        LinearLayout found = column();
        search.panel.addView(found);
        Runnable update = () -> {
            found.removeAllViews();
            String q = query.getText().toString().trim().toLowerCase();
            int shown = 0;
            for (String user : users) {
                if ((!user.contains(q) && !display(user).toLowerCase().contains(q)) || shown == 5) continue;
                LinearLayout item = row();
                item.setPadding(ui_.dp(6), ui_.dp(8), ui_.dp(6), ui_.dp(8));
                item.setBackground(ui_.pressable(0, 18));
                item.addView(ui_.avatar(display(user), 40, online.contains(user)));
                TextView label = oneLine(ui_.text(display(user), 15, ui_.text, ui_.bold));
                label.setPadding(ui_.dp(12), 0, 0, 0);
                item.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                item.setOnClickListener(v -> {
                    search.dismiss();
                    openChat(user);
                });
                found.addView(item);
                Motion.cascade(item, shown++);
            }
            if (shown == 0) {
                TextView empty = ui_.text(usersLoaded ? "Никого не нашлось" : "Загрузка списка…", 14, ui_.muted, ui_.regular);
                empty.setPadding(ui_.dp(6), ui_.dp(12), 0, ui_.dp(4));
                found.addView(empty);
            }
        };
        query.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                update.run();
            }
        });
        update.run();
        usersChanged = update;
        if (!usersLoaded) loadUsers();
        search.show();
        query.requestFocus();
        query.postDelayed(() -> ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .showSoftInput(query, InputMethodManager.SHOW_IMPLICIT), 200);
    }

    void showChat(String user) {
        subBack = null;
        account.reset();
        if (dock != null) dock.collapse();
        peer = user;
        rows = null;
        lastDay = "";
        LinearLayout root = screen();

        LinearLayout header = row();
        header.setPadding(ui_.dp(8), ui_.dp(8), ui_.dp(8), ui_.dp(8));
        header.setBackground(ui_.round(ui_.card, 30));
        ImageView back = ui_.icon(R.drawable.ic_back, ui_.text, 10, 0);
        back.setOnClickListener(v -> then(v, Motion.Icon.NUDGE_LEFT, 110, this::closeChat));
        header.addView(back, square(44));
        View face = ui_.avatar(display(user), 46, online.contains(user));
        header.addView(face, margins(-2, -2, 4, 0, 0, 0));
        LinearLayout who = column();
        who.setPadding(ui_.dp(12), 0, 0, 0);
        who.addView(oneLine(ui_.text(display(user), 17, ui_.text, ui_.heavy)));
        status = ui_.text(online.contains(user) ? "в сети" : "не в сети", 12, ui_.muted, ui_.regular);
        who.addView(status);
        header.addView(who, new LinearLayout.LayoutParams(0, -2, 1));
        // нажатие на аватарку или имя открывает профиль собеседника
        View.OnClickListener openProfile = v -> act(v, Motion.Icon.RUBBER, () -> account.user(peer, () -> {
            enter = Motion.Enter.BACK;
            showChat(user);
        }));
        face.setOnClickListener(openProfile);
        who.setOnClickListener(openProfile);
        ImageView call = ui_.icon(R.drawable.ic_call, ui_.text, 11, 0);
        call.setOnClickListener(v -> act(v, Motion.Icon.RING, this::soon));
        header.addView(call, square(46));
        root.addView(header, margins(-1, -2, 10, 10, 10, 0));

        chatList = column();
        chatList.setPadding(ui_.dp(12), ui_.dp(8), ui_.dp(12), ui_.dp(8));
        chatScroll = new ScrollView(this);
        chatScroll.addView(chatList);
        root.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bar = row();
        bar.setGravity(Gravity.BOTTOM);
        ImageView camera = ui_.icon(R.drawable.ic_camera, ui_.onAccent, 12, ui_.accent);
        camera.setOnClickListener(v -> act(v, Motion.Icon.SHUTTER, this::soon));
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
        clip.setOnClickListener(v -> act(v, Motion.Icon.SWING, this::soon));
        pill.addView(clip, square(40));
        ImageView emoji = ui_.icon(R.drawable.ic_emoji, ui_.muted, 8, 0);
        emoji.setOnClickListener(v -> act(v, Motion.Icon.WOBBLE, () -> emojiDialog(message)));
        pill.addView(emoji, square(40));
        pill.setMinimumHeight(ui_.dp(50));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, -2, 1);
        pp.setMargins(ui_.dp(8), 0, ui_.dp(8), 0);
        bar.addView(pill, pp);

        ImageView send = ui_.icon(R.drawable.ic_send, ui_.onAccent, 13, ui_.accent);
        send.setOnClickListener(v -> {
            String value = message.getText().toString().trim();
            if (value.isEmpty()) {
                Motion.play(message, Motion.Icon.TILT);
                return;
            }
            Motion.play(v, Motion.Icon.LAUNCH);
            run(() -> Api.call(server, "/send", token, new JSONObject().put("to", user).put("text", value)),
                    result -> message.setText(""));
        });
        bar.addView(send, square(50));
        root.addView(bar, margins(-1, -2, 10, 4, 10, 10));
        FrameLayout layers = new FrameLayout(this);
        layers.addView(root);
        present(layers, root, takeEnter());

        for (JSONObject m : messages) addBubble(m, false);
        loadUsers();
    }

    void emojiDialog(EditText target) {
        Popup picker = open(Popup.Style.BUBBLE);
        if (picker == null) return;
        String[] emoji = {"😊", "😂", "❤️", "👍", "👋", "🔥", "😢", "😮", "💕", "✨"};
        LinearLayout line = null;
        for (int i = 0; i < emoji.length; i++) {
            if (i % 5 == 0) {
                line = row();
                picker.panel.addView(line);
            }
            String value = emoji[i];
            TextView cell = ui_.text(value, 28, ui_.text, ui_.regular);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(0, ui_.dp(10), 0, ui_.dp(10));
            cell.setBackground(ui_.pressable(0, 18));
            cell.setOnClickListener(v -> {
                // окно остаётся открытым, чтобы можно было выбрать несколько
                Motion.play(v, Motion.Icon.HOP);
                target.getText().insert(Math.max(target.getSelectionStart(), 0), value);
            });
            line.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
            Motion.cascade(cell, i);
        }
        picker.show();
    }

    void addBubble(JSONObject m, boolean animate) {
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
        if (animate) Motion.message(bubble, mine);
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    String clock(JSONObject m) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(m.optLong("time") * 1000));
    }

    String day(JSONObject m) {
        long time = m.optLong("time") * 1000;
        if (DateUtils.isToday(time)) return "Сегодня";
        return new SimpleDateFormat("d MMMM", new Locale("ru")).format(new Date(time));
    }

    // ---------- сеть ----------

    void auth(String path, EditText serverInput, EditText nameInput, EditText passInput) {
        String address = serverInput.getText().toString().trim().replaceAll("/+$", "");
        if (!address.contains("://")) {
            // адрес вида 192.168.1.5:8080 локальный, домен в интернете только по HTTPS
            boolean local = address.matches("(localhost|[0-9.]+)(:[0-9]+)?");
            address = (local ? "http://" : "https://") + address;
        }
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
                    loadUsersCache();
                    startPolling();
                    enter = Motion.Enter.WELCOME;
                    showMain();
                });
    }

    void logout() {
        storeAccount(false);
        forgetScreenState();
        prefs.edit().remove("token").apply();
        List<JSONObject> rest = accounts();
        if (rest.isEmpty()) {
            enter = Motion.Enter.GOODBYE;
            showLogin();
        }
        else switchTo(rest.get(rest.size() - 1));
    }

    void run(Task task, Done done) {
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

    /** Запрос не к текущему аккаунту: идёт в своём потоке и молча игнорирует ошибки. */
    void runSide(Task task, Done done) {
        int started = session;
        side.execute(() -> {
            try {
                JSONObject result = task.run();
                ui.post(() -> {
                    if (started != session || isDestroyed()) return;
                    try {
                        done.accept(result);
                    } catch (Exception ignored) {
                        // счётчик необязателен
                    }
                });
            } catch (Exception ignored) {
                // чужой сервер недоступен
            }
        });
    }

    boolean isExpired(Exception e) {
        return token != null && e instanceof Api.ApiException && ((Api.ApiException) e).code == 401;
    }

    /** Отдельный поток: long polling новых сообщений. */
    void startPolling() {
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
                            addBubble(m, fresh.size() <= 3);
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

    LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    LinearLayout screen() {
        LinearLayout l = column();
        l.setBackground(ui_.background());
        return l;
    }

    LinearLayout.LayoutParams square(int size) {
        return new LinearLayout.LayoutParams(ui_.dp(size), ui_.dp(size));
    }

    LinearLayout.LayoutParams margins(int w, int h, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(ui_.dp(left), ui_.dp(top), ui_.dp(right), ui_.dp(bottom));
        return p;
    }

    LinearLayout.LayoutParams spaced(int height, int top) {
        return margins(-1, height < 0 ? height : ui_.dp(height), 0, top, 0, 0);
    }

    TextView oneLine(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    EditText field(LinearLayout parent, String hint, String value, int type) {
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

    TextView wideButton(String label, int color, int textColor, View.OnClickListener click) {
        TextView b = ui_.text(label, 16, textColor, ui_.heavy);
        b.setGravity(Gravity.CENTER);
        b.setBackground(ui_.pressable(color, 27));
        b.setOnClickListener(click);
        return b;
    }

    void soon() {
        toast("Скоро будет");
    }

    /** Плашка в стиле приложения: выскакивает снизу и сама уезжает. */
    void toast(String message) {
        if (message == null || isFinishing() || isDestroyed()) return;
        ViewGroup host = popup != null && popup.active()
                ? popup.root : (ViewGroup) getWindow().getDecorView();
        if (banner != null && banner.getParent() != null) ((ViewGroup) banner.getParent()).removeView(banner);
        TextView view = ui_.text(message, 14, ui_.onAccent, ui_.bold);
        view.setGravity(Gravity.CENTER);
        view.setPadding(ui_.dp(22), ui_.dp(13), ui_.dp(22), ui_.dp(13));
        view.setBackground(ui_.round(ui_.accent, 26));
        view.setElevation(ui_.dp(12));
        WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        boolean onPopup = host != getWindow().getDecorView();
        p.setMargins(ui_.dp(24), ui_.dp(48), ui_.dp(24),
                onPopup ? ui_.dp(24) : ui_.dp(104) + (insets == null ? 0 : insets.getSystemWindowInsetBottom()));
        if (onPopup) p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        host.addView(view, p);
        banner = view;
        view.setAlpha(0);
        view.setTranslationY(ui_.dp(30));
        view.setScaleX(.8f);
        view.animate().alpha(1).translationY(0).scaleX(1).setDuration(320)
                .setInterpolator(new OvershootInterpolator(1.6f))
                .withEndAction(() -> view.animate().alpha(0).translationY(ui_.dp(16)).setStartDelay(1800)
                        .setDuration(220).withEndAction(() -> host.removeView(view)));
    }

    // ---------- переходы ----------

    Motion.Enter takeEnter() {
        Motion.Enter how = enter;
        enter = Motion.Enter.NONE;
        return how;
    }

    /** Показывает новую страницу, при переходе в сторону старая уезжает вместе с ней. */
    void present(FrameLayout frame, View next, Motion.Enter how) {
        View old = page;
        int direction = Motion.direction(how);
        boolean slide = direction != 0 && old != null && old.getParent() != null;
        if (slide) {
            ((ViewGroup) old.getParent()).removeView(old);
            frame.addView(old, 0);
        }
        setContentView(frame);
        page = next;
        if (slide) Motion.slide(next, old, direction);
        else Motion.enter(next, how);
    }

    void openChat(String user) {
        closePopupSoftly();
        enter = Motion.Enter.CHAT;
        showChat(user);
    }

    void closeChat() {
        if (peer == null) return;
        enter = Motion.Enter.BACK;
        showMain();
    }

    void closePopupSoftly() {
        if (popup != null) popup.dismiss();
    }

    /** Анимация и действие сразу. */
    void act(View v, Motion.Icon motion, Runnable action) {
        Motion.play(v, motion);
        action.run();
    }

    /** Действие после того, как анимацию успели увидеть. Повторные нажатия отбрасываются. */
    void then(View v, Motion.Icon motion, int delay, Runnable action) {
        if (waiting) return;
        waiting = true;
        Motion.play(v, motion);
        int started = session;
        ui.postDelayed(() -> {
            waiting = false;
            if (started == session && !isDestroyed()) action.run();
        }, delay);
    }
}
