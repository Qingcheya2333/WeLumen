package com.welumen.hook;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AnimationUtils;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;



/**
 * WeLumen 动效层 —— 对照 design-ref.html：
 *
 *  1. chat-view.show   : translateX(104%)→0 + opacity .55→1, .42s spring          → chatSlideIn()
 *  2. @keyframes msgSpring: translateY(24px) scale(.90) → overshoot 1.035 → 1, .64s, stagger 58ms → msgSpring()
 *  3. itemRise/menu-drop: 列表项 translateY(14px)+opacity 0→1, .42s, 逐条 60ms 错落 → riseStagger()
 *  4. .day 日期胶囊     : rgba(0,0,0,.06) 圆角 7dp 小字                              → dayPill()
 *
 * 插值器：设计稿 --spring-out cubic-bezier(.175,.885,.32,1.275) ≈ OvershootInterpolator(t=1.275)
 *         设计稿 --spring     cubic-bezier(.22,1.2,.28,1)     ≈ OvershootInterpolator(t=1.1)
 */
public final class EffectsHook {

    static final String TAG = "WeLumen/FX";

    private static final Interpolator SPRING_OUT = new OvershootInterpolator(1.275f);
    private static final Interpolator SPRING     = new OvershootInterpolator(1.1f);

    /** 已播放入场动画的气泡，防止每次 onResume 重复播 */
    private static final Set<View> sprung = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    private EffectsHook() {}

    // ------------------------------------------------------------------
    // 1. 聊天页打开：整个内容区从右侧滑入（对应 .chat-view 的 translateX 104%→0）
    //    微信聊天页是独立 Activity，动画打在 android.R.id.content 上，
    //    不改布局层级、不拦截微信自身的转场。
    // ------------------------------------------------------------------
    public static void chatSlideIn(final Activity act, View decor) {
        try {
            ViewGroup content = (ViewGroup) decor.findViewById(android.R.id.content);
            if (content == null || content.getChildCount() == 0) return;
            final View page = content;
            final int w = decor.getWidth() > 0 ? decor.getWidth()
                                               : act.getResources().getDisplayMetrics().widthPixels;
            // 每次进入该 Activity 都播一次（对应设计稿每次 show）
            page.setAlpha(0.55f);
            page.setTranslationX(w);
            page.post(() -> {
                try {
                    page.animate()
                        .translationX(0f).alpha(1f)
                        .setDuration(420)
                        .setInterpolator(SPRING)
                        .setStartDelay(0)
                        .start();
                } catch (Throwable t) { /* ignore */ }
            });
        } catch (Throwable t) {
            MainHook.log("chatSlideIn: " + t);
        }
    }

    // ------------------------------------------------------------------
    // 2. 气泡 msgSpring：0% translateY(24dp) scale(.90) → 60% overshoot(1.035) → 100% 复位
    //    .64s cubic-bezier(.175,.885,.32,1.275)，delay = index*58ms
    //    ViewPropertyAnimator 的 overshoot 由 OvershootInterpolator 一次性带出。
    // ------------------------------------------------------------------
    public static void msgSpring(View bubble, int index) {
        try {
            if (bubble == null || sprung.contains(bubble)) return;
            sprung.add(bubble);
            float d = MainHook.dp(bubble, 24);
            bubble.setScaleX(0.90f); bubble.setScaleY(0.90f);
            bubble.setAlpha(0f);     bubble.setTranslationY(d);
            bubble.animate()
                  .translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                  .setDuration(640)
                  .setInterpolator(SPRING_OUT)
                  .setStartDelay(Math.min(index, 24) * 58L)
                  .start();
        } catch (Throwable t) {
            MainHook.log("msgSpring: " + t);
        }
    }

    // ------------------------------------------------------------------
    // 3. itemRise / menu-drop：指定容器里每个子 View 依次
    //    alpha 0→1 + translateY(14dp)→0，.42s spring-out，间隔 60ms。
    //    用在：主界面底部 Tab（首次进入）。
    // ------------------------------------------------------------------
    public static void riseStagger(ViewGroup box) {
        try {
            if (box == null) return;
            for (int i = 0; i < box.getChildCount(); i++) {
                View c = box.getChildAt(i);
                float d = MainHook.dp(c, 14);
                c.setAlpha(0f); c.setTranslationY(d);
                c.animate()
                 .alpha(1f).translationY(0f)
                 .setDuration(420)
                 .setInterpolator(SPRING_OUT)
                 .setStartDelay(60 + i * 60L)
                 .start();
            }
        } catch (Throwable t) {
            MainHook.log("riseStagger: " + t);
        }
    }

    /** 定位微信底部 Tab 容器：8.0.81 里真实类名 LauncherUIBottomTabView / MainTabUI */
    public static void tryTabRise(Activity act) {
        try {
            ViewGroup root = (ViewGroup) act.getWindow().getDecorView();
            ViewGroup[] hit = new ViewGroup[1];
            MainHook.walk(root, v -> {
                if (hit[0] != null) return;
                if (!(v instanceof ViewGroup)) return;
                String cn = v.getClass().getName();
                if (cn.contains("LauncherUIBottomTabView") || cn.contains("MainTabUI")) {
                    hit[0] = (ViewGroup) v;
                }
            });
            if (hit[0] == null) {
                // 兜底：子元素 3~6 个的底部 LinearLayout
                MainHook.walk(root, v -> {
                    if (hit[0] != null) return;
                    if (!(v instanceof ViewGroup)) return;
                    ViewGroup vg = (ViewGroup) v;
                    if (vg.getChildCount() >= 3 && vg.getChildCount() <= 6
                            && v instanceof android.widget.LinearLayout) {
                        hit[0] = vg;
                    }
                });
            }
            if (hit[0] != null) {
                MainHook.log("tab container found: " + hit[0].getClass().getName());
                SideRailInstaller.install(act, hit[0]);
            } else {
                MainHook.log("tab container NOT found");
            }
        } catch (Throwable t) {
            MainHook.log("tryTabRise: " + t);
        }
    }

    // ------------------------------------------------------------------
    // 4. .day 日期胶囊：圆角 7dp、底 rgba(0,0,0,.06)、10.5sp #86909C
    //    定位特征：聊天页里 id 名含 time/date 的 TextView
    // ------------------------------------------------------------------
    public static void dayPill(Activity act, TextView tv, String rn) {
        try {
            if (rn == null) return;
            boolean hit = false;
            for (String k : new String[]{"time", "date", "day"}) {
                if (rn.contains(k) && !rn.contains("timeline")) { hit = true; break; }
            }
            if (!hit) return;
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(0x0F000000);                     // rgba(0,0,0,.06)
            g.setCornerRadius(MainHook.dp(tv, 7));
            tv.setBackground(g);
            tv.setTextColor(MainHook.C_TXT_3);
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10.5f);
            tv.setPadding(MainHook.dp(tv, 8), MainHook.dp(tv, 3),
                          MainHook.dp(tv, 8), MainHook.dp(tv, 3));
        } catch (Throwable t) {
            MainHook.log("dayPill: " + t);
        }
    }
}
