package com.blackhuman.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.graphics.Paint;

/**
 * Нижняя панель с «резиновой» пилюлей. Два края пилюли — отдельные пружины: передний жёсткий,
 * задний вялый, поэтому при переключении она растягивается. Повторное нажатие на активную
 * вкладку превращает панель в карточку.
 */
final class RubberDock extends FrameLayout {
    interface Host {
        void onTab(int index);

        /** Наполнить карточку для вкладки. */
        void fillCard(int index, LinearLayout card);

        void onExpanded(boolean expanded);
    }

    private static final int TAB_W = 78, TAB_H = 47, GAP = 4;
    private static final int PAD = 8;   // сумма полей панели вокруг значков (по 4 dp сверху и снизу)
    private static final int SIDE = 6;   // поля по бокам значков, чтобы пилюле было куда качнуться

    private static final class Spring {
        float x, v, t, k, c;

        Spring(float x, float k, float c) {
            this.x = t = x;
            this.k = k;
            this.c = c;
        }

        void tune(float stiffness, float damping) {
            k = stiffness;
            c = damping;
        }

        void step(float dt) {
            v += (-k * (x - t) - c * v) * dt;
            x += v * dt;
        }

        boolean resting() {
            return Math.abs(x - t) < 0.3f && Math.abs(v) < 3f;
        }
    }

    private final Ui ui;
    private final Host host;
    private final String[] labels;
    private final int count, tabsWidth;
    private final Drawable[] icons;
    private final LinearLayout card;
    private final Tabs tabs;
    private final Spring left, right, width, height;
    private final Spring[] pops;
    private int active;
    private boolean expanded, running;
    private long last;

    RubberDock(Context context, Ui ui, int[] iconIds, String[] labels, int selected, Host host) {
        super(context);
        this.ui = ui;
        this.host = host;
        this.labels = labels;
        count = iconIds.length;
        active = selected;
        tabsWidth = count * TAB_W + (count - 1) * GAP;
        icons = new Drawable[count];
        pops = new Spring[count];
        for (int i = 0; i < count; i++) {
            icons[i] = context.getDrawable(iconIds[i]).mutate();
            pops[i] = new Spring(1000, 520, 16);   // масштаб × 1000
        }
        left = new Spring(center(selected) - TAB_W / 2f, 640, 38);
        right = new Spring(center(selected) + TAB_W / 2f, 640, 38);
        width = new Spring(tabsWidth + PAD, 340, 21);
        height = new Spring(TAB_H + PAD, 230, 21);

        setBackground(ui.round(ui.card, 34));
        setClipToOutline(true);
        setElevation(ui.dp(8));
        setClickable(true);

        card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(10));
        card.setVisibility(INVISIBLE);
        addView(card, new LayoutParams(cardWidth(), -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        tabs = new Tabs(context);
        LayoutParams p = new LayoutParams(ui.dp(tabsWidth + 2 * SIDE), ui.dp(TAB_H), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        p.bottomMargin = ui.dp(PAD / 2);
        addView(tabs, p);
    }

    /** Начальные параметры для родительского FrameLayout. */
    LayoutParams dockParams() {
        LayoutParams p = new LayoutParams(ui.dp(width.x), ui.dp(height.x), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        p.bottomMargin = ui.dp(8);
        return p;
    }

    private int cardWidth() {
        float screen = getResources().getDisplayMetrics().widthPixels;
        return Math.min(ui.dp(340), (int) screen - ui.dp(24));
    }

    private static float center(int i) {
        return TAB_W / 2f + i * (TAB_W + GAP);
    }

    boolean isExpanded() {
        return expanded;
    }

    void select(int index) {
        if (index == active) return;
        int direction = index > active ? 1 : -1;
        moveTo(center(index), direction, false);
        active = index;
        pops[index].v -= 3200;
        if (expanded) showCard();
        start();
    }

    void collapse() {
        if (!expanded) return;
        expanded = false;
        width.t = tabsWidth + PAD;
        width.tune(300, 20);
        height.t = TAB_H + PAD;
        height.tune(420, 30);
        card.animate().alpha(0).setDuration(140).withEndAction(() -> {
            if (!expanded) card.setVisibility(INVISIBLE);
        });
        host.onExpanded(false);
        start();
    }

    private void expand() {
        expanded = true;
        width.tune(340, 21);
        height.tune(230, 21);
        showCard();
        host.onExpanded(true);
        start();
    }

    /** Перечитать содержимое открытой карточки. */
    void refreshCard(boolean animate) {
        if (!expanded) return;
        card.removeAllViews();
        host.fillCard(active, card);
        card.measure(MeasureSpec.makeMeasureSpec(cardWidth(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        width.t = cardWidth() / getResources().getDisplayMetrics().density;
        height.t = TAB_H + PAD + card.getMeasuredHeight() / getResources().getDisplayMetrics().density;
        for (int i = 0; animate && i < card.getChildCount(); i++) {
            View child = card.getChildAt(i);
            child.setAlpha(0);
            child.setTranslationY(ui.dp(10));
            child.animate().alpha(1).translationY(0).setStartDelay(70 + i * 45L).setDuration(320);
        }
        start();
    }

    private void showCard() {
        card.animate().cancel();
        card.setAlpha(1);
        card.setVisibility(VISIBLE);
        refreshCard(true);
    }

    private void moveTo(float c, int direction, boolean drag) {
        float[] lead = drag ? new float[]{1100, 56} : new float[]{640, 38};
        float[] trail = drag ? new float[]{320, 26} : new float[]{150, 16};
        float[] l = direction > 0 ? trail : lead, r = direction > 0 ? lead : trail;
        if (direction == 0) l = r = new float[]{600, 44};   // на месте: края равноправны
        left.tune(l[0], l[1]);
        right.tune(r[0], r[1]);
        left.t = c - TAB_W / 2f;
        right.t = c + TAB_W / 2f;
    }

    private void start() {
        if (running) return;
        running = true;
        last = 0;
        Choreographer.getInstance().postFrameCallback(this::frame);
    }

    private void frame(long now) {
        float dt = last == 0 ? 1 / 60f : Math.min((now - last) / 1e9f, 1 / 30f);
        last = now;
        boolean resting = true;
        for (int i = 0; i < 4; i++) {
            left.step(dt / 4);
            right.step(dt / 4);
            width.step(dt / 4);
            height.step(dt / 4);
            for (Spring s : pops) s.step(dt / 4);
        }
        for (Spring s : pops) resting &= s.resting();
        resting &= left.resting() && right.resting() && width.resting() && height.resting();
        if (resting) {
            for (Spring s : new Spring[]{left, right, width, height}) s.x = s.t;
            for (Spring s : pops) s.x = s.t;
        }
        android.view.ViewGroup.LayoutParams p = getLayoutParams();
        if (p != null) {
            p.width = ui.dp(width.x);
            p.height = ui.dp(Math.max(height.x, 40));
            setLayoutParams(p);
        }
        tabs.invalidate();
        if (resting) running = false;
        else Choreographer.getInstance().postFrameCallback(this::frame);
    }

    /** Значки и пилюля. Внутри пилюли значки перекрашиваются в белый. */
    private final class Tabs extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path pill = new Path();
        private float downX, lastX;
        private boolean dragging;
        private int direction;

        Tabs(Context context) {
            super(context);
            text.setTypeface(ui.bold);
            text.setTextSize(ui.dp(11));
            text.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.translate(ui.dp(SIDE), 0);
            // пружина проскакивает цель: у стенки края останавливаются, форма остаётся круглой
            float min = -2, max = tabsWidth + 2;
            float l = Math.max(min, Math.min(left.x, right.x));
            float r = Math.min(max, Math.max(left.x, right.x));
            l = Math.min(l, max - 24);
            float w = Math.max(r - l, 24);
            // чем длиннее пилюля, тем она тоньше
            float h = TAB_H * Math.max(0.66f, Math.min(1.1f, (float) (1 / Math.sqrt(w / TAB_W))));
            h = Math.min(h, TAB_H);
            float top = (TAB_H - h) / 2;
            pill.reset();
            pill.addRoundRect(ui.dp(l), ui.dp(top), ui.dp(l + w), ui.dp(top + h),
                    ui.dp(h / 2), ui.dp(h / 2), Path.Direction.CW);

            drawIcons(canvas, ui.muted);
            paint.setColor(ui.accent);
            canvas.drawPath(pill, paint);
            canvas.save();
            canvas.clipPath(pill);
            drawIcons(canvas, ui.onAccent);
            canvas.restore();
        }

        private void drawIcons(Canvas canvas, int color) {
            for (int i = 0; i < count; i++) {
                int half = ui.dp(11 * pops[i].x / 1000f);
                int x = ui.dp(center(i)), y = ui.dp(17);
                icons[i].setTint(color);
                icons[i].setBounds(x - half, y - half, x + half, y + half);
                icons[i].draw(canvas);
                text.setColor(color);
                canvas.drawText(labels[i], x, ui.dp(40), text);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float density = getResources().getDisplayMetrics().density;
            // координаты экрана: сама панель двигается во время анимации
            float raw = e.getRawX();
            int[] at = new int[2];
            getLocationOnScreen(at);
            float x = (raw - at[0]) / density - SIDE;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = raw;
                    lastX = x;
                    dragging = false;
                    direction = 0;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && Math.abs(raw - downX) > 8 * density) dragging = true;
                    if (dragging) {
                        if (Math.abs(x - lastX) > 0.5f) direction = x > lastX ? 1 : -1;
                        lastX = x;
                        moveTo(Math.max(center(0), Math.min(center(count - 1), x)), direction, true);
                        start();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    boolean wasDragging = dragging;
                    dragging = false;
                    int index = Math.round((x - TAB_W / 2f) / (TAB_W + GAP) + (wasDragging ? direction * 0.18f : 0));
                    index = Math.max(0, Math.min(count - 1, index));
                    if (index != active) {
                        RubberDock.this.select(index);
                        // экран перестраиваем после обработки касания, иначе Android пришлёт отмену
                        int chosen = index;
                        post(() -> host.onTab(chosen));
                    } else if (wasDragging) {
                        moveTo(center(active), 0, false);
                        start();
                    } else if (expanded) {
                        collapse();
                    } else {
                        expand();
                    }
                    performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) {
                        dragging = false;
                        moveTo(center(active), 0, false);
                        start();
                    }
                    return true;
                default:
                    return false;
            }
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }
    }
}
