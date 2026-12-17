package com.blackhuman.app;

import android.animation.Keyframe;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * Анимации: у каждого действия своя. Значки всегда возвращаются в исходное положение.
 * Настройка телефона «отключить анимации» учитывается системой автоматически.
 */
final class Motion {
    enum Icon {
        SHUTTER, SWING, WOBBLE, RING, FLIP, QUARTER, LOOK, SPIN, NUDGE_LEFT, LAUNCH, HOP,
        TILT, BOUNCE, TURN, PULSE, OPEN, SQUASH, BLINK, GLOBE, RUBBER
    }

    enum Enter { NONE, TAB_LEFT, TAB_RIGHT, CHAT, BACK, WELCOME, GOODBYE, ACCOUNT, ADD_ACCOUNT }

    private Motion() {
    }

    static void play(View v, Icon kind) {
        float d = v.getResources().getDisplayMetrics().density;
        unclip(v);
        switch (kind) {
            case SHUTTER:
                run(v, 260, keys("scaleX", 1, .6f, 1.12f, 1), keys("scaleY", 1, .6f, 1.12f, 1),
                        keys("alpha", 1, .4f, 1, 1));
                break;
            case SWING:
                run(v, 520, keys("rotation", 0, 28, -20, 12, -6, 0));
                break;
            case WOBBLE:
                run(v, 480, keys("scaleX", 1, 1.3f, .85f, 1.1f, 1), keys("scaleY", 1, .8f, 1.2f, .95f, 1));
                break;
            case RING:
                run(v, 560, keys("rotation", 0, -18, 18, -18, 18, -10, 10, 0));
                break;
            case FLIP:
                run(v, 420, keys("rotationY", 0, 180, 360));
                break;
            case QUARTER:
                run(v, 340, keys("rotation", 0, 90, 90, 0));
                break;
            case LOOK:
                run(v, 420, keys("translationX", 0, 4 * d, -3 * d, 0), keys("translationY", 0, -3 * d, 3 * d, 0),
                        keys("rotation", 0, 15, -10, 0));
                break;
            case SPIN:
                run(v, 500, keys("rotation", 0, 360));
                break;
            case NUDGE_LEFT:
                run(v, 220, keys("translationX", 0, -8 * d, 0));
                break;
            case LAUNCH:
                run(v, 360, keys("translationX", 0, 14 * d, -10 * d, 0), keys("translationY", 0, -10 * d, 6 * d, 0),
                        keys("alpha", 1, 0, 0, 1));
                break;
            case HOP:
                run(v, 460, keys("translationY", 0, -10 * d, 0, -4 * d, 0));
                break;
            case TILT:
                run(v, 380, keys("rotation", 0, -30, 12, 0), keys("translationX", 0, -3 * d, 3 * d, 0));
                break;
            case BOUNCE:
                run(v, 400, keys("scaleX", 1, 1.35f, .9f, 1), keys("scaleY", 1, 1.35f, .9f, 1));
                break;
            case TURN:
                run(v, 480, keys("rotation", 0, -90, -90, 0));
                break;
            case PULSE:
                run(v, 520, keys("scaleX", 1, 1.25f, 1, 1.25f, 1), keys("scaleY", 1, 1.25f, 1, 1.25f, 1));
                break;
            case OPEN:
                v.setPivotY(v.getHeight());
                run(v, 420, keys("rotationX", 0, -45, 10, 0));
                break;
            case SQUASH:
                run(v, 380, keys("scaleY", 1, .55f, 1.12f, 1), keys("scaleX", 1, 1.18f, .95f, 1));
                break;
            case BLINK:
                run(v, 600, keys("alpha", 1, .2f, 1, .2f, 1));
                break;
            case GLOBE:
                run(v, 560, keys("rotationY", 0, 360), keys("rotation", 0, -12, 0));
                break;
            case RUBBER:
                run(v, 420, keys("scaleX", 1, 1.14f, .95f, 1), keys("scaleY", 1, .86f, 1.04f, 1));
                break;
        }
    }

    /**
     * Увеличенный или сдвинутый значок выходит за свою рамку. Без этого родитель срезает
     * ему бока и круг выглядит квадратным. Списки с прокруткой не трогаем.
     */
    private static void unclip(View v) {
        ViewParent parent = v.getParent();
        for (int level = 0; level < 4 && parent instanceof ViewGroup; level++) {
            if (parent instanceof ScrollView || parent instanceof HorizontalScrollView) return;
            ViewGroup group = (ViewGroup) parent;
            group.setClipChildren(false);
            group.setClipToPadding(false);
            parent = group.getParent();
        }
    }

    /** -1: новая страница приходит слева, 1: справа, 0: переход без пролистывания. */
    static int direction(Enter kind) {
        if (kind == Enter.TAB_RIGHT || kind == Enter.CHAT) return 1;
        if (kind == Enter.TAB_LEFT || kind == Enter.BACK) return -1;
        return 0;
    }

    /** Обе страницы едут вместе: старая уходит в сторону, новая занимает её место. */
    static void slide(View incoming, View outgoing, int direction) {
        float w = incoming.getResources().getDisplayMetrics().widthPixels;
        float from = outgoing.getTranslationX();
        outgoing.animate().cancel();
        incoming.setTranslationX(from + direction * w);
        incoming.animate().translationX(0).setDuration(340).setInterpolator(new DecelerateInterpolator(1.8f));
        outgoing.animate().translationX(-direction * w).setStartDelay(0).setDuration(340)
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .withEndAction(() -> {
                    ViewGroup parent = (ViewGroup) outgoing.getParent();
                    if (parent != null) parent.removeView(outgoing);
                });
    }

    /** Появление экрана после перехода. */
    static void enter(View v, Enter kind) {
        float d = v.getResources().getDisplayMetrics().density;
        long time = 320;
        switch (kind) {
            case NONE:
            case TAB_LEFT:
            case TAB_RIGHT:
            case CHAT:
            case BACK:
                return;   // эти переходы делает slide()
            case WELCOME:
                v.setScaleX(1.12f);
                v.setScaleY(1.12f);
                v.setAlpha(0);
                time = 460;
                break;
            case GOODBYE:
                v.setTranslationY(-60 * d);
                v.setAlpha(0);
                time = 420;
                break;
            case ACCOUNT:
                v.setCameraDistance(8000 * d);
                v.setRotationY(-70);
                v.setAlpha(0);
                time = 480;
                break;
            case ADD_ACCOUNT:
                v.setTranslationY(220 * d);
                v.setAlpha(0);
                time = 420;
                break;
        }
        v.animate().translationX(0).translationY(0).scaleX(1).scaleY(1).rotationY(0).alpha(1)
                .setDuration(time).setInterpolator(new DecelerateInterpolator(2.2f));
    }

    /** Строки списка выезжают по очереди. */
    static void cascade(View v, int index) {
        float d = v.getResources().getDisplayMetrics().density;
        v.setAlpha(0);
        v.setTranslationY(22 * d);
        v.animate().alpha(1).translationY(0).setStartDelay(Math.min(index, 12) * 32L).setDuration(300)
                .setInterpolator(new DecelerateInterpolator(2f));
    }

    /** Своё сообщение вылетает от кнопки отправки, чужое выпрыгивает слева. */
    static void message(View v, boolean mine) {
        float d = v.getResources().getDisplayMetrics().density;
        v.setAlpha(0);
        v.setScaleX(mine ? .4f : .85f);
        v.setScaleY(mine ? .4f : .85f);
        v.setTranslationY(mine ? 60 * d : 0);
        v.setTranslationX(mine ? 40 * d : -80 * d);
        v.post(() -> {
            v.setPivotX(mine ? v.getWidth() : 0);
            v.setPivotY(v.getHeight());
            v.animate().alpha(1).scaleX(1).scaleY(1).translationX(0).translationY(0)
                    .setDuration(mine ? 340 : 420)
                    .setInterpolator(new OvershootInterpolator(mine ? 1.1f : 1.8f));
        });
    }

    private static PropertyValuesHolder keys(String property, float... values) {
        Keyframe[] frames = new Keyframe[values.length];
        for (int i = 0; i < values.length; i++) {
            frames[i] = Keyframe.ofFloat((float) i / (values.length - 1), values[i]);
        }
        return PropertyValuesHolder.ofKeyframe(property, frames);
    }

    private static void run(View v, long time, PropertyValuesHolder... holders) {
        Object old = v.getTag(R.id.motion);
        if (old instanceof ObjectAnimator) ((ObjectAnimator) old).end();
        ObjectAnimator a = ObjectAnimator.ofPropertyValuesHolder(v, holders);
        a.setDuration(time);
        v.setTag(R.id.motion, a);
        a.start();
    }
}
