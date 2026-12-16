package com.blackhuman.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** Палитра, шрифт и общие элементы. Тема берётся из настроек телефона. */
final class Ui {
    final Context context;
    final boolean dark;
    final int bg, blob, card, chip, text, muted, accent, accentSoft, mine, mineText, theirs;
    final Typeface regular, bold, heavy;

    Ui(Context context) {
        this.context = context;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        bg = dark ? 0xFF15111F : 0xFFF1EAFD;
        blob = dark ? 0x1F8B5CF6 : 0x228B5CF6;
        card = dark ? 0xFF201A2F : 0xFFF9F5FF;
        chip = dark ? 0xFF2A2240 : 0xFFE6DAFC;
        text = dark ? 0xFFF2EDFF : 0xFF25104F;
        muted = dark ? 0xFF9D91BC : 0xFF7C6AA8;
        accent = dark ? 0xFF9D6BFF : 0xFF7C4DFF;
        accentSoft = dark ? 0xFF3A2B63 : 0xFFD9C8FC;
        mine = dark ? 0xFF9366F5 : 0xFFCBB4FA;
        mineText = dark ? 0xFFFFFFFF : 0xFF25104F;
        theirs = dark ? 0xFF262036 : 0xFFFBF8FF;
        regular = font(600);
        bold = font(700);
        heavy = font(800);
    }

    private Typeface font(int weight) {
        return new Typeface.Builder(context.getAssets(), "montserrat.ttf")
                .setFontVariationSettings("'wght' " + weight)
                .build();
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    TextView text(String value, float size, int color, Typeface face) {
        TextView t = new TextView(context);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTypeface(face);
        return t;
    }

    GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    /** Фон с нажатием (рябь). */
    Drawable pressable(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x338B5CF6), round(color, radius), round(-1, radius));
    }

    ImageView icon(int resource, int color, float padding, int background) {
        ImageView v = new ImageView(context);
        v.setImageResource(resource);
        v.setColorFilter(color);
        v.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        v.setBackground(pressable(background, 100));
        return v;
    }

    /** Круг с первой буквой имени и зелёной точкой, если пользователь в сети. */
    View avatar(String name, float size, boolean online) {
        int[][] colors = {{0xFFA78BFA, 0xFF6D3FE0}, {0xFFF0A6CA, 0xFFB5479A}, {0xFF7DD3A8, 0xFF2E9E6B},
                {0xFF93B4FF, 0xFF4A62D8}, {0xFFFFC38A, 0xFFE07A3F}};
        FrameLayout frame = new FrameLayout(context);
        String letter = name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase();
        TextView circle = text(letter, size * 0.4f, 0xFFFFFFFF, heavy);
        circle.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                colors[Math.floorMod(name.hashCode(), colors.length)]);
        d.setShape(GradientDrawable.OVAL);
        circle.setBackground(d);
        frame.addView(circle, new FrameLayout.LayoutParams(dp(size), dp(size)));
        if (online) {
            View dot = new View(context);
            GradientDrawable green = round(0xFF43C463, 100);
            green.setStroke(dp(2), bg);
            dot.setBackground(green);
            frame.addView(dot, new FrameLayout.LayoutParams(dp(size * 0.27f), dp(size * 0.27f),
                    Gravity.BOTTOM | Gravity.END));
        }
        return frame;
    }

    /** Фон экрана с мягкими кругами. */
    Drawable background() {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas c) {
                float w = getBounds().width(), h = getBounds().height();
                c.drawColor(bg);
                paint.setColor(blob);
                c.drawCircle(w * 0.95f, h * 0.04f, w * 0.38f, paint);
                c.drawCircle(w * 0.05f, h * 0.42f, w * 0.30f, paint);
                c.drawCircle(w * 0.90f, h * 0.80f, w * 0.45f, paint);
            }

            @Override
            public void setAlpha(int alpha) {
            }

            @Override
            public void setColorFilter(ColorFilter filter) {
            }

            @Override
            public int getOpacity() {
                return PixelFormat.OPAQUE;
            }
        };
    }
}
