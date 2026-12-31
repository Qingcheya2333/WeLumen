package com.welumen.hook;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Field;



/**
 * 侧栏安装器 —— 把微信主界面底部 Tab 替换为 design-ref.html 的左侧竖栏：
 *
 *  1. 定位底部 Tab 容器（tab/bottom 特征 LinearLayout，2~6 个子项）
 *  2. 从每个原 Tab 子 View 捕获：图标 Drawable、文字、角标
 *  3. 用外层 FrameLayout 把根布局整体右移 railW()，腾出左侧空间
 *  4. 挂 SideRailView 到 DecorView 左缘，点击项转发原 Tab performClick()
 *  5. 展开动画时内容区宽度随 expandP 联动（ShiftListener）
 *  6. 原 Tab 容器 GONE 保底（不再显示），点击逻辑仍由捕获的 Runnable 走原链路
 *
 * 不改微信 Fragment 管理 / 消息逻辑；Tab 切换走原 performClick，功能零损失。
 */
public final class SideRailInstaller {

    static final String TAG = "WeLumen/RailInstall";
    private static final java.util.Map<Activity, SideRailView> installed =
        new java.util.concurrent.ConcurrentHashMap<>();

    public static void install(final Activity act, ViewGroup tabBoxInit) {
        try {
            ViewGroup tabBox = tabBoxInit;
            if (act == null || tabBox == null || installed.containsKey(act)) return;
            // 微信 8.0.81：LauncherUIBottomTabView 只有一个子 View（真正装 4 个 Tab 的那一行），
            // 参考 DXWeChat 的 getNativeTabSlot 逻辑，下钻一层拿真正的 Tab 行。
            MainHook.log("install: tabBox=" + tabBox.getClass().getName()
                + " children=" + tabBox.getChildCount());
            final ViewGroup outerTabBox = tabBox;
            if (tabBox.getChildCount() == 1) {
                View only = tabBox.getChildAt(0);
                if (only instanceof ViewGroup && ((ViewGroup) only).getChildCount() >= 2) {
                    MainHook.log("install: descend into " + only.getClass().getName()
                        + " children=" + ((ViewGroup) only).getChildCount());
                    tabBox = (ViewGroup) only;
                }
            }
            int childCount = tabBox.getChildCount();
            MainHook.log("install: tabBox=" + tabBox.getClass().getName()
                + " children=" + childCount + " tabBoxParent="
                + (tabBox.getParent() == null ? "null" : tabBox.getParent().getClass().getSimpleName()));
            if (childCount < 2 || childCount > 10) {
                MainHook.log("install: children out of range " + childCount + " -> skip");
                return;
            }

            final int n = childCount;
            final String[] labels = new String[n];
            final android.graphics.drawable.Drawable[] icons = new android.graphics.drawable.Drawable[n];
            final Runnable[] clicks = new Runnable[n];

            for (int i = 0; i < n; i++) {
                final int idx = i;
                final View tab = tabBox.getChildAt(i);
                // 捕获点击：包装 performClick
                clicks[idx] = () -> {
                    try { tab.performClick(); } catch (Throwable t) {
                        MainHook.log("click[" + idx + "]: " + t);
                    }
                };
                // 捕获图标/文字：扫子树取第一个非空 Drawable 与 TextView
                if (tab instanceof ViewGroup) {
                    MainHook.walk((ViewGroup) tab, v -> {
                        if (icons[idx] == null && v instanceof android.widget.ImageView) {
                            android.graphics.drawable.Drawable d =
                                ((android.widget.ImageView) v).getDrawable();
                            if (d != null) icons[idx] = d;
                        }
                        if (labels[idx] == null && v instanceof TextView) {
                            CharSequence cs = ((TextView) v).getText();
                            if (cs != null && cs.length() > 0) labels[idx] = cs.toString();
                        }
                    });
                } else if (tab instanceof TextView) {
                    CharSequence cs = ((TextView) tab).getText();
                    if (cs != null) labels[idx] = cs.toString();
                }
                if (labels[idx] == null) labels[idx] = "Tab" + (idx + 1);
            }

            // ---- 内容区右移腾位 ----
            final ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
            ViewGroup content = (ViewGroup) decor.findViewById(android.R.id.content);
            MainHook.log("install: decor=" + decor.getClass().getName()
                + " content=" + (content == null ? "null" : "found")
                + " contentParent=" + (content == null || content.getParent() == null
                    ? "null" : content.getParent().getClass().getName()));
            if (content == null || content.getParent() == null) {
                MainHook.log("install: content or parent missing -> skip");
                return;
            }
            final ViewGroup contentParent = (ViewGroup) content.getParent();

            // 外包一层 FrameLayout 用于平移（不改动微信内部层级引用）
            FrameLayout shift = new FrameLayout(act);
            contentParent.removeView(content);
            contentParent.addView(shift, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            shift.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            final SideRailView[] railRef = new SideRailView[1];
            railRef[0] = new SideRailView(act, labels, icons, clicks,
                p -> {
                    float w = MainHook.dp(railRef[0], SideRailView.W_NARROW)
                            + p * (MainHook.dp(railRef[0], SideRailView.W_WIDE) - MainHook.dp(railRef[0], SideRailView.W_NARROW));
                    // 重构模式：margin-left 联动（内容被挤压而非平移，对齐设计稿 .panel 变宽）
                    ViewGroup.LayoutParams lp = shift.getLayoutParams();
                    if (lp != null && lp instanceof FrameLayout.LayoutParams) {
                        ((FrameLayout.LayoutParams) lp).leftMargin = (int) w;
                        shift.setLayoutParams(lp);
                    } else {
                        shift.setTranslationX(w);
                    }
                });
            final SideRailView rail = railRef[0];
            installed.put(act, rail);

            // rail 挂到 decor 左缘（覆盖全高）
            ViewGroup.LayoutParams rlp = new ViewGroup.LayoutParams(
                (int) MainHook.dp(rail, SideRailView.W_NARROW),
                ViewGroup.LayoutParams.MATCH_PARENT);
            decor.addView(rail, 0, rlp);
            shift.setTranslationX(rail.getMeasuredWidth());

            // 同步选中态：原 Tab 点击时如果 rail 没收到（比如微信内部 tab 切换代码路径），
            // 用 ViewTreeObserver 监听原 Tab 选中态字段变化太脆弱，退而求其次：
            // 微信原 Tab 切换最终会改每个 tab 的 alpha/selected drawable，这里每 800ms 轮询一次校正选中序号
            final ViewGroup syncBox = tabBox;
            final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            final Runnable sync = new Runnable() {
                @Override public void run() {
                    try {
                        SideRailView r = installed.get(act);
                        if (r == null) return;
                        int sel = detectSelected(syncBox);
                        if (sel >= 0) r.setSelected(sel, false);
                        for (int i = 0; i < syncBox.getChildCount(); i++) {
                            r.setBadge(i, detectBadge(syncBox.getChildAt(i)));
                        }
                    } catch (Throwable ignored) {}
                    h.postDelayed(this, 800);
                }
            };
            h.postDelayed(sync, 800);

            // ---- 布局重构：彻底摘除底部 Tab + 重排（MainLayoutRebuilder）----
            boolean rebuilt = MainLayoutRebuilder.tryRebuild(act, outerTabBox);
            if (!rebuilt) {
                // 重构失败兜底：至少压成 0 高让内容占满
                outerTabBox.setVisibility(View.GONE);
            }

            // ---- 内容区右移腾位 ----
            // 重构成功时 MainLayoutRebuilder 已给 shift 设 leftMargin = railW；
            // 失败时退回平移方案。

            MainHook.log("rail installed, " + n + " tabs captured");
        } catch (Throwable t) {
            MainHook.log("install: " + t);
        }
    }

    /** 探测当前选中 Tab：选中项一般 alpha 更高 / 文字色为主色 */
    static int detectSelected(ViewGroup box) {
        int best = -1; float bestA = -1f;
        for (int i = 0; i < box.getChildCount(); i++) {
            View c = box.getChildAt(i);
            float a = c.getAlpha();
            if (a > bestA) { bestA = a; best = i; }
        }
        return bestA > 0f ? best : -1;
    }

    /** 探测角标：8.0.81 资源名混淆 → 按尺寸判定：Tab 子树里可见的小尺寸 TextView */
    static int detectBadge(View tab) {
        if (!(tab instanceof ViewGroup)) return -1;
        final int[] cnt = {-1};
        MainHook.walk((ViewGroup) tab, v -> {
            if (cnt[0] >= 0) return;
            if (!(v instanceof TextView)) return;
            TextView tv = (TextView) v;
            if (tv.getVisibility() != View.VISIBLE) return;
            int w = tv.getWidth(), h = tv.getHeight();
            if (w <= 0 || h <= 0) return;
            int max = MainHook.dp(tv, 26);
            if (w > max || h > max) return;
            CharSequence cs = tv.getText();
            if (cs != null && cs.length() > 0) {
                try { cnt[0] = Integer.parseInt(cs.toString().trim()); }
                catch (NumberFormatException ignored) { cnt[0] = 1; }
            } else {
                cnt[0] = 1; // 红点无数字
            }
        });
        return cnt[0];
    }

    public static void uninstall(Activity act) {
        SideRailView r = installed.remove(act);
        if (r != null && r.getParent() instanceof ViewGroup) {
            ((ViewGroup) r.getParent()).removeView(r);
        }
    }
}
