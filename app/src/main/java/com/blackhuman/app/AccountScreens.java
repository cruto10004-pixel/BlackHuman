package com.blackhuman.app;

import android.graphics.Color;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Вложенные страницы: «Аккаунт», профиль собеседника и личный канал. */
final class AccountScreens {
    private static final String[] MONTHS = {"янв.", "фев.", "мар.", "апр.", "мая", "июн.",
            "июл.", "авг.", "сен.", "окт.", "нояб.", "дек."};

    private final MainActivity app;

    // поля открытого экрана «Аккаунт»; null, когда он закрыт
    private EditText first, last, bio;
    private ImageView done;
    private boolean saveFailed;

    AccountScreens(MainActivity app) {
        this.app = app;
    }

    void reset() {
        first = last = bio = null;
        done = null;
        saveFailed = false;
    }

    private Ui ui() {
        return app.ui_;
    }

    // ---------- «Аккаунт» ----------

    /** Открывается только со свежими данными, чтобы не затереть профиль пустыми полями. */
    void open() {
        app.run(() -> Api.call(app.server, "/profile", app.token, null), result -> {
            if (!result.has("first")) {
                app.notice("Обнови сервер", "В Termux останови сервер, выполни git pull и запусти снова.");
                return;
            }
            app.profile = result;
            app.enter = Motion.Enter.CHAT;
            show(0);
        });
    }

    private void show(int scrollTo) {
        reset();
        TextView title = ui().text("Аккаунт", 19, ui().text, ui().heavy);
        LinearLayout content = app.column();
        done = ui().icon(R.drawable.ic_check, ui().onAccent, 11, ui().accent);
        done.setOnClickListener(v -> app.act(v, Motion.Icon.BOUNCE, () -> save(new JSONObject(), () -> {
            done.setVisibility(View.INVISIBLE);
            app.toast("Сохранено ✓");
        })));
        done.setVisibility(View.INVISIBLE);

        content.addView(app.section("Ваше имя"));
        first = input(content, "Имя", app.profile.optString("first"), 32);
        divider(content);
        last = input(content, "Фамилия", app.profile.optString("last"), 32);
        divider(content);

        content.addView(app.section("О себе"));
        LinearLayout bioRow = app.row();
        bio = input(null, "Расскажи о себе", app.profile.optString("bio"), 300);
        bio.setSingleLine(false);
        bio.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        bioRow.addView(bio, new LinearLayout.LayoutParams(0, -2, 1));
        TextView counter = ui().text(String.valueOf(300 - bio.length()), 14, 0xFFE5534B, ui().heavy);
        counter.setPadding(0, 0, ui().dp(14), ui().dp(8));
        bioRow.setGravity(Gravity.BOTTOM);
        bioRow.addView(counter);
        content.addView(bioRow);

        TextWatcher watcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                counter.setText(String.valueOf(300 - bio.length()));
                done.setVisibility(dirty().length() > 0 ? View.VISIBLE : View.INVISIBLE);
            }
        };
        first.addTextChangedListener(watcher);
        last.addTextChangedListener(watcher);
        bio.addTextChangedListener(watcher);

        hint(content, "Раздел «О себе» " + seenBy("see_bio") + ".  Изменить ›", v -> visibility("see_bio", "Кто видит «О себе»"));

        content.addView(app.section("Информация о вас"));
        String phone = app.profile.optString("phone");
        app.option(content, R.drawable.ic_call, 0xFF3DBB4A, Motion.Icon.RING,
                phone.isEmpty() ? "Добавить номер" : phone,
                "Телефон · " + seenBy("see_phone"), this::editPhone);
        app.option(content, R.drawable.ic_at, 0xFFEC9A1E, Motion.Icon.SPIN, "@" + app.name,
                "Имя пользователя", this::editUsername);
        String birthday = app.profile.optString("birthday");
        app.option(content, R.drawable.ic_cake, 0xFF2196E8, Motion.Icon.HOP,
                birthday.isEmpty() ? "Не указан" : pretty(birthday), "День рождения", this::editBirthday);
        hint(content, "Нажми, чтобы выбрать, кто видит день рождения. Сейчас " + seenBy("see_birthday") + ".",
                v -> visibility("see_birthday", "Кто видит день рождения"));
        hint(content, "Номер " + seenBy("see_phone") + ".  Изменить ›",
                v -> visibility("see_phone", "Кто видит номер"));

        String channel = app.profile.optString("channel");
        app.option(content, R.drawable.ic_campaign, 0xFFEC9A1E, Motion.Icon.TILT, "Личный канал",
                channel.isEmpty() ? "Создать" : channel, () -> save(new JSONObject(), this::openOwnChannel));
        boolean auto = app.profile.optString("auto_on").equals("1");
        app.option(content, R.drawable.ic_robot, 0xFFB266E0, Motion.Icon.PULSE, "Автоответчик",
                auto ? "Включён" : "Выключен", this::editAutoReply);
        hint(content, "Отвечает на входящие за тебя, не чаще раза в час каждому собеседнику.", null);

        app.option(content, R.drawable.ic_personadd, ui().accent, Motion.Icon.BOUNCE, "Добавить аккаунт",
                "Ещё один вход на этом телефоне", () -> save(new JSONObject(), app::addAccount));
        for (JSONObject account : app.accounts()) {
            if (account.optString("token").equals(app.token)) continue;
            accountRow(content, account);
        }

        LinearLayout exit = app.row();
        exit.setPadding(ui().dp(10), ui().dp(14), ui().dp(10), ui().dp(14));
        exit.setBackground(ui().pressable(0, 20));
        ImageView exitIcon = new ImageView(app);
        exitIcon.setImageResource(R.drawable.ic_logout);
        exitIcon.setColorFilter(0xFFE5534B);
        exit.addView(exitIcon, app.square(40));
        TextView exitText = ui().text("Выход", 16, 0xFFE5534B, ui().heavy);
        exitText.setPadding(ui().dp(18), 0, 0, 0);
        exit.addView(exitText);
        exit.setOnClickListener(v -> app.act(exitIcon, Motion.Icon.NUDGE_LEFT, this::confirmLogout));
        content.addView(exit);

        ScrollView scroll = page(title, done, () -> {
            if (dirty().length() == 0 || saveFailed) leave();
            else {
                saveFailed = true;   // если сервер недоступен, второе «Назад» всё равно выйдет
                save(new JSONObject(), this::leave);
            }
        }, content);
        scroll.post(() -> scroll.scrollTo(0, scrollTo));
    }

    private void leave() {
        reset();
        app.enter = Motion.Enter.BACK;
        app.showMain();
    }

    private void accountRow(LinearLayout content, JSONObject account) {
        String other = account.optString("name");
        LinearLayout item = app.row();
        item.setPadding(ui().dp(11), ui().dp(8), ui().dp(10), ui().dp(8));
        item.setBackground(ui().pressable(0, 20));
        View picture = ui().avatar(other, 38, false);
        item.addView(picture);
        TextView label = app.oneLine(ui().text(other, 16, ui().text, ui().heavy));
        label.setPadding(ui().dp(19), 0, 0, 0);
        item.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        TextView badge = ui().text("", 12, ui().onAccent, ui().bold);
        badge.setPadding(ui().dp(8), ui().dp(3), ui().dp(8), ui().dp(3));
        badge.setBackground(ui().round(ui().accent, 20));
        badge.setVisibility(View.GONE);
        item.addView(badge);
        ImageView next = new ImageView(app);
        next.setImageResource(R.drawable.ic_next);
        next.setColorFilter(ui().muted);
        item.addView(next, app.square(24));
        item.setOnClickListener(v -> app.then(picture, Motion.Icon.FLIP, 240,
                () -> save(new JSONObject(), () -> app.switchTo(account))));
        content.addView(item);

        // сколько непрочитанных у другого аккаунта
        app.runSide(() -> {
            JSONObject result = new JSONObject().put("count", 0);
            try {
                JSONArray all = Api.call(account.optString("server"), "/messages?peek=1&after=0",
                        account.optString("token"), null).getJSONArray("messages");
                int count = 0;
                for (int i = 0; i < all.length(); i++) {
                    JSONObject m = all.getJSONObject(i);
                    String from = m.optString("from");
                    String key = "read:" + account.optString("server") + ":" + other + ":" + from;
                    if (!from.equals(other) && m.optLong("id") > app.prefs.getLong(key, 0)) count++;
                }
                result.put("count", count);
            } catch (Exception ignored) {
                // чужой сервер или просроченный вход: просто без счётчика
            }
            return result;
        }, result -> {
            if (result.optInt("count") > 0) {
                badge.setText(String.valueOf(result.optInt("count")));
                badge.setVisibility(View.VISIBLE);
            }
        });
    }

    /** Изменённые, но ещё не сохранённые поля. */
    private JSONObject dirty() {
        JSONObject data = new JSONObject();
        if (first == null) return data;
        try {
            EditText[] inputs = {first, last, bio};
            String[] keys = {"first", "last", "bio"};
            for (int i = 0; i < keys.length; i++) {
                String value = inputs[i].getText().toString().trim();
                if (!value.equals(app.profile.optString(keys[i]))) data.put(keys[i], value);
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return data;
    }

    /** Сохраняет extra вместе с набранным в полях. */
    private void save(JSONObject extra, Runnable after) {
        JSONObject data = dirty();
        try {
            for (java.util.Iterator<String> it = extra.keys(); it.hasNext(); ) {
                String key = it.next();
                data.put(key, extra.get(key));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        if (data.length() == 0) {
            after.run();
            return;
        }
        app.run(() -> Api.call(app.server, "/profile", app.token, data), result -> {
            app.profile = result;
            after.run();
        });
    }

    /** Сохранить из окна и перерисовать экран на том же месте. */
    private void apply(Popup window, String key, String value) {
        JSONObject extra = new JSONObject();
        try {
            extra.put(key, value);
        } catch (JSONException e) {
            return;
        }
        save(extra, () -> {
            window.dismiss();
            redraw();
            app.toast("Сохранено ✓");
        });
    }

    private void redraw() {
        if (first == null) return;
        View page = app.page;
        int y = page instanceof LinearLayout && ((LinearLayout) page).getChildCount() > 1
                ? ((LinearLayout) page).getChildAt(1).getScrollY() : 0;
        show(y);
    }

    // ---------- окна экрана «Аккаунт» ----------

    private String seenBy(String key) {
        return app.profile.optString(key).equals("all") ? "виден всем" : "никому не виден";
    }

    private void visibility(String key, String title) {
        Popup window = app.open(Popup.Style.SHEET);
        if (window == null) return;
        window.panel.addView(app.heading(title));
        String[] values = {"all", "nobody"};
        String[] labels = {"Все", "Никто"};
        for (int i = 0; i < values.length; i++) {
            String value = values[i];
            boolean chosen = app.profile.optString(key).equals(value);
            window.panel.addView(app.wideButton(labels[i] + (chosen ? "  ✓" : ""),
                    chosen ? ui().accent : ui().chip, chosen ? ui().onAccent : ui().text,
                    v -> apply(window, key, value)), app.spaced(50, 8));
        }
        window.show();
    }

    private void editPhone() {
        textSheet("Номер телефона", app.profile.optString("phone"), InputType.TYPE_CLASS_PHONE, 24,
                (window, value) -> apply(window, "phone", value));
    }

    private void editUsername() {
        textSheet("Имя пользователя", app.name, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                24, (window, value) -> save(new JSONObject(), () -> {
                    JSONObject data = new JSONObject();
                    try {
                        data.put("name", value);
                    } catch (JSONException e) {
                        return;
                    }
                    app.run(() -> Api.call(app.server, "/username", app.token, data), result -> {
                        window.dismiss();
                        app.adoptName(result.getString("name"));
                        redraw();
                        app.toast("Теперь ты @" + app.name);
                    });
                }));
    }

    private interface Submit {
        void accept(Popup window, String value);
    }

    private void textSheet(String title, String value, int type, int limit, Submit submit) {
        Popup window = app.open(Popup.Style.SHEET);
        if (window == null) return;
        window.panel.addView(app.heading(title));
        EditText field = app.popupInput(window.panel, title, value);
        field.setInputType(type);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        window.panel.addView(app.wideButton("Сохранить", ui().accent, ui().onAccent,
                v -> submit.accept(window, field.getText().toString().trim())), app.spaced(50, 14));
        window.show();
    }

    private static int[] parse(String birthday) {
        String[] parts = birthday.split("\\.");
        try {
            if (parts.length == 3) {
                int d = Integer.parseInt(parts[0]), m = Integer.parseInt(parts[1]), y = Integer.parseInt(parts[2]);
                if (d >= 1 && d <= 31 && m >= 1 && m <= 12 && y >= 1900) return new int[]{d, m, y};
            }
        } catch (NumberFormatException ignored) {
            // старое значение, введённое свободным текстом
        }
        return null;
    }

    static String pretty(String birthday) {
        int[] date = parse(birthday);
        return date == null ? birthday : date[0] + " " + MONTHS[date[1] - 1] + " " + date[2];
    }

    private void editBirthday() {
        Popup window = app.open(Popup.Style.SHEET);
        if (window == null) return;
        window.panel.addView(app.heading("День рождения"));
        int year = Calendar.getInstance().get(Calendar.YEAR);
        int[] now = parse(app.profile.optString("birthday"));
        if (now == null) now = new int[]{1, 1, 2000};

        LinearLayout wheels = app.row();
        NumberPicker day = wheel(wheels, 1, 31, now[0]);
        NumberPicker month = wheel(wheels, 1, 12, now[1]);
        month.setDisplayedValues(MONTHS);
        NumberPicker yearWheel = wheel(wheels, 1900, year, Math.min(now[2], year));
        NumberPicker.OnValueChangeListener fit = (picker, from, to) -> {
            Calendar c = Calendar.getInstance();
            c.clear();
            c.set(yearWheel.getValue(), month.getValue() - 1, 1);
            day.setMaxValue(c.getActualMaximum(Calendar.DAY_OF_MONTH));
        };
        month.setOnValueChangedListener(fit);
        yearWheel.setOnValueChangedListener(fit);
        fit.onValueChange(month, 0, 0);
        window.panel.addView(wheels);

        window.panel.addView(app.wideButton("Сохранить", ui().accent, ui().onAccent,
                v -> apply(window, "birthday", String.format(Locale.US, "%d.%d.%d",
                        day.getValue(), month.getValue(), yearWheel.getValue()))), app.spaced(50, 12));
        window.panel.addView(app.wideButton("Убрать дату", ui().chip, ui().text,
                v -> apply(window, "birthday", "")), app.spaced(48, 8));
        window.show();
    }

    private NumberPicker wheel(LinearLayout parent, int min, int max, int value) {
        NumberPicker picker = new NumberPicker(app);
        picker.setMinValue(min);
        picker.setMaxValue(max);
        picker.setValue(value);
        picker.setDescendantFocusability(NumberPicker.FOCUS_BLOCK_DESCENDANTS);
        parent.addView(picker, new LinearLayout.LayoutParams(0, -2, 1));
        return picker;
    }

    private void editAutoReply() {
        Popup window = app.open(Popup.Style.SHEET);
        if (window == null) return;
        window.panel.addView(app.heading("Автоответчик"));
        EditText text = app.popupInput(window.panel, "Что отвечать", app.profile.optString("auto_text"));
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(300)});
        boolean on = app.profile.optString("auto_on").equals("1");
        window.panel.addView(app.wideButton(on ? "Сохранить" : "Включить", ui().accent, ui().onAccent, v -> {
            String value = text.getText().toString().trim();
            if (value.isEmpty()) {
                Motion.play(text, Motion.Icon.TILT);
                return;
            }
            JSONObject extra = new JSONObject();
            try {
                extra.put("auto_on", "1").put("auto_text", value);
            } catch (JSONException e) {
                return;
            }
            save(extra, () -> {
                window.dismiss();
                redraw();
                app.toast("Автоответчик включён");
            });
        }), app.spaced(50, 14));
        if (on) {
            window.panel.addView(app.wideButton("Выключить", ui().chip, ui().text,
                    v -> apply(window, "auto_on", "")), app.spaced(48, 8));
        }
        window.show();
    }

    private void confirmLogout() {
        Popup window = app.open(Popup.Style.ZOOM);
        if (window == null) return;
        window.panel.addView(app.heading("Выйти из аккаунта?"));
        window.panel.addView(app.wideButton("Выйти", 0xFFE5534B, Color.WHITE, v -> app.logout()), app.spaced(50, 10));
        window.panel.addView(app.wideButton("Отмена", ui().chip, ui().text, v -> window.dismiss()), app.spaced(48, 8));
        window.show();
    }

    // ---------- канал ----------

    private void openOwnChannel() {
        channel(app.name, () -> {
            app.enter = Motion.Enter.BACK;
            show(0);
        });
    }

    /** Личный канал: свой можно создать и писать в него, чужой только читать. */
    void channel(String owner, Runnable back) {
        app.run(() -> Api.call(app.server, "/channel?owner=" + URLEncoder.encode(owner, "UTF-8"), app.token, null),
                result -> {
                    app.enter = Motion.Enter.CHAT;
                    showChannel(owner, result, back);
                });
    }

    private void showChannel(String owner, JSONObject data, Runnable back) {
        reset();
        boolean mine = owner.equals(app.name);
        String title = data.optString("title");
        TextView heading = ui().text(title.isEmpty() ? "Канал" : title, 19, ui().text, ui().heavy);
        LinearLayout content = app.column();

        if (title.isEmpty()) {
            hint(content, mine ? "Канала пока нет. Придумай название, и он появится в профиле."
                    : "У пользователя нет канала.", null);
            if (mine) {
                content.addView(app.wideButton("Создать канал", ui().accent, ui().onAccent,
                        v -> renameChannel("", back)), app.spaced(52, 12));
            }
        } else {
            if (mine) {
                content.addView(app.wideButton("Новая запись", ui().accent, ui().onAccent,
                        v -> newPost(back)), app.spaced(52, 4));
                content.addView(app.wideButton("Название или удаление", ui().chip, ui().text,
                        v -> renameChannel(title, back)), app.spaced(48, 8));
            }
            JSONArray posts = data.optJSONArray("posts");
            if (posts == null || posts.length() == 0) hint(content, "Записей пока нет.", null);
            for (int i = 0; posts != null && i < posts.length(); i++) {
                JSONObject post = posts.optJSONObject(i);
                LinearLayout card = app.column();
                card.setPadding(ui().dp(16), ui().dp(12), ui().dp(16), ui().dp(10));
                card.setBackground(ui().round(ui().card, 22));
                card.addView(ui().text(post.optString("text"), 15, ui().text, ui().bold));
                card.addView(ui().text(new SimpleDateFormat("d MMMM, HH:mm", new Locale("ru"))
                        .format(new Date(post.optLong("time") * 1000)), 11, ui().muted, ui().regular));
                content.addView(card, app.spaced(-2, 10));
            }
        }
        page(heading, null, back == null ? this::leave : back, content);
    }

    private void reloadChannel(Runnable back) {
        app.run(() -> Api.call(app.server, "/channel?owner=" + URLEncoder.encode(app.name, "UTF-8"), app.token, null),
                result -> showChannel(app.name, result, back));
    }

    private void renameChannel(String current, Runnable back) {
        textSheet("Название канала", current, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 48,
                (window, value) -> {
                    JSONObject extra = new JSONObject();
                    try {
                        extra.put("channel", value);
                    } catch (JSONException e) {
                        return;
                    }
                    save(extra, () -> {
                        window.dismiss();
                        reloadChannel(back);
                    });
                });
        if (!current.isEmpty()) app.toast("Пустое название удалит канал");
    }

    private void newPost(Runnable back) {
        textSheet("Новая запись", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 2000,
                (window, value) -> {
                    if (value.isEmpty()) return;
                    JSONObject data = new JSONObject();
                    try {
                        data.put("text", value);
                    } catch (JSONException e) {
                        return;
                    }
                    app.run(() -> Api.call(app.server, "/post", app.token, data), result -> {
                        window.dismiss();
                        reloadChannel(back);
                    });
                });
    }

    // ---------- профиль собеседника ----------

    void user(String user, Runnable back) {
        app.run(() -> Api.call(app.server, "/user?name=" + URLEncoder.encode(user, "UTF-8"), app.token, null),
                result -> {
                    app.enter = Motion.Enter.CHAT;
                    showUser(result, back);
                });
    }

    private void showUser(JSONObject data, Runnable back) {
        reset();
        String user = data.optString("name");
        String display = data.optString("display", user);
        LinearLayout content = app.column();
        LinearLayout.LayoutParams p = app.margins(-2, -2, 0, 8, 0, 0);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(ui().avatar(display, 108, false), p);
        TextView name = ui().text(display, 25, ui().text, ui().heavy);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, ui().dp(12), 0, ui().dp(12));
        content.addView(name);
        info(content, "@" + user, "Имя пользователя");
        info(content, data.optString("bio"), "О себе");
        info(content, data.optString("phone"), "Телефон");
        info(content, pretty(data.optString("birthday")), "День рождения");
        if (!data.optString("channel").isEmpty()) {
            app.option(content, R.drawable.ic_campaign, 0xFFEC9A1E, Motion.Icon.TILT, data.optString("channel"),
                    "Личный канал", () -> channel(user, () -> {
                        app.enter = Motion.Enter.BACK;
                        showUser(data, back);
                    }));
        }
        page(ui().text(display, 19, ui().text, ui().heavy), null, back, content);
    }

    private void info(LinearLayout content, String value, String label) {
        if (value.isEmpty()) return;
        LinearLayout box = app.column();
        box.setPadding(ui().dp(14), ui().dp(9), ui().dp(14), ui().dp(9));
        box.addView(ui().text(value, 16, ui().text, ui().heavy));
        box.addView(ui().text(label, 13, ui().muted, ui().regular));
        content.addView(box);
    }

    // ---------- общее ----------

    /** Страница с кнопкой «назад», заголовком по центру и прокруткой. */
    private ScrollView page(TextView title, View action, Runnable back, LinearLayout content) {
        LinearLayout root = app.screen();
        LinearLayout bar = app.row();
        bar.setPadding(ui().dp(12), ui().dp(10), ui().dp(12), ui().dp(6));
        ImageView arrow = ui().icon(R.drawable.ic_back, ui().text, 11, ui().card);
        arrow.setOnClickListener(v -> app.then(v, Motion.Icon.NUDGE_LEFT, 90, back));
        bar.addView(arrow, app.square(46));
        title.setGravity(Gravity.CENTER);
        app.oneLine(title);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(action != null ? action : new View(app), app.square(46));
        root.addView(bar);

        ScrollView scroll = new ScrollView(app);
        content.setPadding(ui().dp(8), ui().dp(4), ui().dp(8), ui().dp(32));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        app.showSubpage(root, back);
        return scroll;
    }

    private EditText input(LinearLayout parent, String hint, String value, int limit) {
        EditText e = new EditText(app);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        e.setText(value);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        e.setTextColor(ui().text);
        e.setHintTextColor(ui().muted);
        e.setTypeface(ui().heavy);
        e.setTextSize(16);
        e.setBackground(null);
        e.setPadding(ui().dp(14), ui().dp(10), ui().dp(14), ui().dp(10));
        if (parent != null) parent.addView(e);
        return e;
    }

    private void divider(LinearLayout content) {
        View line = new View(app);
        line.setBackgroundColor(ui().chip);
        LinearLayout.LayoutParams p = app.margins(-1, 1, 14, 0, 14, 0);
        p.height = Math.max(1, ui().dp(1));
        content.addView(line, p);
    }

    private void hint(LinearLayout content, String text, View.OnClickListener click) {
        TextView t = ui().text(text, 13, ui().muted, ui().bold);
        t.setPadding(ui().dp(14), ui().dp(8), ui().dp(14), ui().dp(12));
        if (click != null) {
            t.setBackground(ui().pressable(0, 16));
            t.setOnClickListener(v -> app.act(v, Motion.Icon.RUBBER, () -> click.onClick(v)));
        }
        content.addView(t);
    }
}
