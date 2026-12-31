package com.welumen.hook;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import de.robv.android.xposed.XposedBridge;

/**
 * 主界面布局重构 —— 把微信 Launcher 界面的视图树拆开重排成设计稿结构：
 *
 *   设计稿:                     重构后:
 *   ┌──────┬──────────┐        ┌──────┬──────────┐
 *   │ rail │ panel    │        │ rail │ panel    │ ← 微信原有内容容器整体移入
 *   │      │ (含头/列)│        │      │          │
 *   └──────┴──────────┘        └──────┴──────────┘
 *
 * 具体拆树步骤：
 *  1. 取 android.R.id.content 的唯一子 View = 微信主界面根布局（竖直 LinearLayout：
 *     [顶栏] [内容 Fragment 容器] [底部 Tab]）
 *  2. 底部 Tab 容器：从父布局 removeView() 彻底摘除 —— 不是 GONE，
 *     摘除后 LinearLayout 重新分配高度，消息区自动顶到底。
 *     原 Tab View 保持 detached 状态继续持有（引用不销毁），
 *     侧栏点击走它的 performClick()，微信内部 findViewById/FragmentManager 不受影响。
 *  3. 顶栏：不摘除（里面挂着搜索/加号/菜单功能），改为原位重构样式：
 *     背景透明化、标题左对齐大字、副标题 kicker「WECHAT · 消息」、高度收敛。
 *  4. 整个根布局包进 shift FrameLayout 平移 railW()，右侧留白由侧栏占位。
 *  5. 兜底：若摘除 Tab 后微信因 LayoutParams 异常崩溃（概率低），fallback 为
 *     GONE + 高度置 0（同样让内容占满）。
 *
 * 与 SideRailInstaller 的差异：原实现 tabBox.setVisibility(GONE) 只藏不摘，
 * 竖直 LinearLayout 仍会给它留 48~56dp 高度 → 底部残留一条空白条；本类彻底移除。
 */
public final class MainLayoutRebuilder {

    static final String TAG = "WeLumen/Rebuild";
    /** 摘除的 Tab 容器引用（侧栏点击转发用） */
    static ViewGroup removedTabBox;

    public static void rebuild(final Activity act, ViewGroup root, ViewGroup tabBox) {
        try {
            if (root == null || tabBox == null) return;
            ViewGroup tabParent = (ViewGroup) tabBox.getParent();
            if (tabParent == null) return;

            // ---- 1. 彻底摘除底部 Tab ----
            try {
                tabParent.removeView(tabBox);
                removedTabBox = tabBox;
                XposedBridge.log(TAG + ": bottom tab removed from tree");
            } catch (Throwable t) {
                // fallback：不摘，压成 0 高
                tabBox.setVisibility(View.GONE);
                LinearLayout.LayoutParams lp0 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0);
                tabBox.setLayoutParams(lp0);
                removedTabBox = tabBox;
                XposedBridge.log(TAG + ": remove failed, fallback to 0-height GONE: " + t);
            }

            // ---- 2. 顶栏原位重构 ----
            restyleTopBar(root);

            // ---- 3. 根布局挂进 shift 容器平移腾位 ----
            // SideRailInstaller 已把 content 包进 shift；这里直接对 root 加右缘留白：
            // root 的 LayoutParams 改为 margin-left = railW，让微信自身重排，
            // 不再额外平移（平移方案会把内容推出屏幕右边）。
            ViewGroup shift = (ViewGroup) root.getParent();
            if (shift != null) {
                FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                mlp.leftMargin = MainHook.dp(root, SideRailView.W_NARROW);
                mlp.rightMargin = MainHook.dp(root, 10);
                mlp.topMargin = MainHook.dp(root, 8);
                mlp.bottomMargin = MainHook.dp(root, 10);
                // 圆角面板：设计稿 .panel 26dp 圆角白底（用 outline clip 由 decorator 处理，
                // 这里直接给 root 套 GradientDrawable 背景 + clipToOutline）
                android.graphics.drawable.GradientDrawable panel =
                    new android.graphics.drawable.GradientDrawable();
                panel.setColor(0xFFFFFFFF);
                panel.setCornerRadius(MainHook.dp(root, 26));
                root.setBackground(panel);
                root.setClipToOutline(true);
                shift.setLayoutParams(mlp);
                shift.setElevation(MainHook.dp(root, 6)); // 面板浮起投影感
            }

            XposedBridge.log(TAG + ": layout rebuilt (rail=" + MainHook.dp(root, SideRailView.W_NARROW) + "px)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + " rebuild: " + t);
        }
    }

    /**
     * 顶栏重构：透明背景 + 大标题 + kicker。
     * 定位特征：竖直根布局的第一个子 View（微信主界面顶栏永远是第一个孩子），
     * 或者 id 资源名含 title/toolbar/actionbar/head。
     */
    private static void restyleTopBar(ViewGroup root) {
        try {
            if (root.getChildCount() == 0) return;
            View top = root.getChildAt(0);
            String rn = MainHook.idOrName(root.getContext(), top.getId());
            boolean isTop = (rn != null && (rn.contains("title") || rn.contains("toolbar")
                         || rn.contains("actionbar") || rn.contains("head")))
                         || top instanceof android.widget.LinearLayout;
            if (!isTop) return;

            top.setBackground(null); // 透明，透出 panel 白底
            if (!(top instanceof ViewGroup)) return;
            ViewGroup bar = (ViewGroup) top;

            // 标题字重构：大字 21sp 800 weight 左对齐（设计稿 .p-head h2）
            TextView big = null;
            for (int i = 0; i < bar.getChildCount(); i++) {
                View c = bar.getChildAt(i);
                if (c instanceof TextView && MainHook.idOrName(bar.getContext(), c.getId()) != null) {
                    String crn = MainHook.idOrName(bar.getContext(), c.getId());
                    if (crn.contains("title")) { big = (TextView) c; break; }
                }
            }
            if (big == null) {
                // 找最大字号的 TextView 当标题
                float best = 0;
                for (int i = 0; i < bar.getChildCount(); i++) {
                    View c = bar.getChildAt(i);
                    if (c instanceof TextView) {
                        float sz = ((TextView) c).getTextSize();
                        if (sz > best) { best = sz; big = (TextView) c; }
                    }
                }
            }
            if (big != null) {
                big.setTextColor(MainHook.C_TXT_1);
                big.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 21);
                big.setTypeface(android.graphics.Typeface.create(
                    android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));
                big.setLetterSpacing(-0.04f);
            }
            // kicker 副标题：若顶栏无副标题则插入「WECHAT · 消息」小字
            boolean hasKicker = false;
            for (int i = 0; i < bar.getChildCount(); i++) {
                View c = bar.getChildAt(i);
                if (c instanceof TextView) {
                    CharSequence cs = ((TextView) c).getText();
                    if (cs != null && cs.toString().contains("WECHAT")) { hasKicker = true; break; }
                }
            }
            if (!hasKicker && big != null && bar instanceof LinearLayout) {
                TextView kicker = new TextView(bar.getContext());
                kicker.setText("WECHAT · 消息");
                kicker.setTextColor(MainHook.C_TXT_3);
                kicker.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11.5f);
                kicker.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                kicker.setLetterSpacing(0.02f);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                klp.topMargin = MainHook.dp(bar, 2);
                int idx = bar.indexOfChild(big);
                bar.addView(kicker, Math.max(0, idx), klp);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " restyleTopBar: " + t);
        }
    }

    /** 供 SideRailInstaller 调用的入口：优先走摘树重构 */
    public static boolean tryRebuild(Activity act, ViewGroup tabBox) {
        try {
            ViewGroup content = (ViewGroup) act.getWindow().getDecorView()
                .findViewById(android.R.id.content);
            if (content == null || content.getChildCount() == 0) return false;
            View rootV = content.getChildAt(0);
            if (!(rootV instanceof ViewGroup)) return false;
            // 确认 tabBox 还挂在树上
            if (tabBox.getParent() == null) return false;
            rebuild(act, (ViewGroup) rootV, tabBox);
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + " tryRebuild: " + t);
            return false;
        }
    }
}
