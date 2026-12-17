package com.blackhuman.app;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/** Окно в стиле приложения вместо системного. У каждого вида своё появление и закрытие. */
final class Popup extends Dialog {
    enum Style {
        SHEET,   // выезжает снизу с пружиной
        DROP,    // падает сверху (поиск)
        MENU,    // разворачивается из угла (меню)
        BUBBLE,  // вырастает над полем ввода (эмодзи)
        ZOOM     // появляется по центру (сообщение)
    }

    final FrameLayout root;
    final LinearLayout panel;
    private final View scrim;
    private final Style style;
    private boolean closing;

    Popup(Activity activity, Ui ui, Style style) {
        super(activity, android.R.style.Theme_Translucent_NoTitleBar);
        this.style = style;
        root = new FrameLayout(activity);
        scrim = new View(activity);
        scrim.setBackgroundColor(style == Style.MENU || style == Style.BUBBLE ? 0x55000000 : 0x99000000);
        scrim.setOnClickListener(v -> dismiss());
        root.addView(scrim);

        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(ui.round(ui.card, 28));
        panel.setClickable(true);
        panel.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));

        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        p.setMargins(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        switch (style) {
            case DROP:
                p.gravity = Gravity.TOP;
                break;
            case MENU:
                p.gravity = Gravity.TOP | Gravity.END;
                p.width = ui.dp(240);
                p.topMargin = ui.dp(60);
                panel.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
                break;
            case BUBBLE:
                p.bottomMargin = ui.dp(72);
                break;
            case ZOOM:
                p.gravity = Gravity.CENTER;
                p.leftMargin = p.rightMargin = ui.dp(32);
                break;
            default:
                break;
        }
        root.addView(panel, p);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(root);
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
    }

    @Override
    public void show() {
        super.show();
        scrim.setAlpha(0);
        scrim.animate().alpha(1).setDuration(220);
        panel.setAlpha(0);
        // ждём размеры панели, чтобы анимировать от нужной точки
        panel.post(() -> {
            if (closing) return;
            switch (style) {
                case SHEET:
                    panel.setTranslationY(panel.getHeight());
                    break;
                case DROP:
                    panel.setTranslationY(-panel.getHeight());
                    break;
                case MENU:
                    panel.setPivotX(panel.getWidth());
                    panel.setPivotY(0);
                    panel.setScaleX(.2f);
                    panel.setScaleY(.2f);
                    break;
                case BUBBLE:
                    panel.setPivotX(panel.getWidth() * .8f);
                    panel.setPivotY(panel.getHeight());
                    panel.setScaleX(.5f);
                    panel.setScaleY(.1f);
                    break;
                case ZOOM:
                    panel.setScaleX(.7f);
                    panel.setScaleY(.7f);
                    break;
            }
            panel.animate().alpha(1).translationY(0).scaleX(1).scaleY(1)
                    .setDuration(style == Style.SHEET ? 420 : 300)
                    .setInterpolator(style == Style.DROP ? new DecelerateInterpolator(2.5f)
                            : new OvershootInterpolator(style == Style.ZOOM ? 2f : .9f));
        });
    }

    /** Закрытие с анимацией; кнопка «Назад» тоже идёт сюда. */
    @Override
    public void dismiss() {
        if (closing || !isShowing()) return;
        closing = true;
        float y = style == Style.SHEET ? panel.getHeight() : style == Style.DROP ? -panel.getHeight() : 0;
        float scale = style == Style.MENU || style == Style.BUBBLE ? .3f : style == Style.ZOOM ? .85f : 1f;
        scrim.animate().alpha(0).setDuration(200);
        panel.animate().alpha(0).translationY(y).scaleX(scale).scaleY(scale).setStartDelay(0)
                .setDuration(200).setInterpolator(new DecelerateInterpolator())
                .withEndAction(this::dismissNow);
    }

    void dismissNow() {
        closing = true;
        if (isShowing()) super.dismiss();
    }

    /** Открыто и не закрывается. */
    boolean active() {
        return isShowing() && !closing;
    }
}
