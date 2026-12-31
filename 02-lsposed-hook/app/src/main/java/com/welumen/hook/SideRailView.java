package com.welumen.hook;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.ValueAnimator;

/**
 * WeLumen 侧栏 —— design-ref.html .rail 的结构级还原（全自绘 View，零子 View）：
 *
 *  - 收起 74dp / 展开 186dp，.6s spring（Overshoot 1.05 ≈ cubic-bezier(.22,1.2,.28,1)）
 *  - 圆角 26dp 白底 + inset 描边 + 投影
 *  - 顶部 34dp 渐变绿 logo（135° 35E08A→07C160→059B4C，圆角 11dp）+ 展开时品牌字
 *  - 4 个导航项：图标 22dp + 展开时 14.5sp 标签；未选中 opacity .6
 *  - .hl 高亮条：15dp 圆角 7% 黑，左侧 3.5dp 渐变竖条，切换时 spring 平移
 *  - 红点/数字角标：#FA5151 圆角 9dp，白描边 2.5dp；收起 x=31dp / 展开 x=150dp 随宽度插值
 *  - 底部 me-card：16dp 圆角 6% 黑，32dp 渐变头像（FFD3A8→FF7A93→8B6CFF）+ 名字 + wxid
 *  - 右缘 .tog 展开按钮：28×36dp，chevron 旋转 180°
 *  - 首次入场：menuDrop（导航整体 -20px 下落 .5s）+ itemRise 逐条浮起（60ms 错落）
 *
 * 图标与文字来自微信原 Tab（安装时捕获），点击直接转发原 Tab performClick → 功能零损失。
 */
public final class SideRailView extends View {

    static final String TAG = "WeLumen/Rail";

    // ---- 尺寸（dp）----
    static final int W_NARROW = 74, W_WIDE = 186;
    static final int RAIL_PAD = 9, RAIL_RADIUS = 26;
    static final int LOGO_SIZE = 34, LOGO_R = 11, LOGO_X = 16, TOP_H = 42, TOP_MB = 12, TOP_Y = 12;
    static final int ITEM_H = 48, ITEM_GAP = 4;
    static final int ICON_CX = 34;                 // 图标中心 x（收起态）
    static final int LBL_X = 58;
    static final int ME_H = 52, ME_MB = 11;
    static final int TOG_W = 28, TOG_H = 36;
    static final int BADGE_R = 9, ACCENT_W = 4;    // 3.5dp→4px 取整

    // ---- 色 ----
    static final int C_RAIL = 0xFFFFFFFF;
    static final int C_RAIL_EDGE = 0x0F000000;     // inset rgba(0,0,0,.06)
    static final int C_HL = 0x12000000;            // rgba(0,0,0,.07)
    static final int C_ME_BG = 0x0F000000;

    // ---- 状态 ----
    private final String[] labels;
    private final Drawable[] icons;
    private final Runnable[] onClick;
    private final int[] badges;                    // -1 = 无
    private float expandP = 0f;                    // 0 收起 → 1 展开
    private int selected = 0;
    private float hlY;                             // 高亮条 y（px），spring 跟随
    private final float[] reveal;                  // 每项入场 0..1
    private float navReveal = 1f;                  // menuDrop 0..1
    private String meName = "微信", meId = "WECHAT · 消息", meLetter = "微";
    private ValueAnimator widthAnim, hlAnim;
    private ShiftListener shiftListener;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private LinearGradient gradGreen, gradAvatar;

    public interface ShiftListener { void onExpand(float p); }

    public SideRailView(Context c, String[] labels, Drawable[] icons,
                        Runnable[] onClick, ShiftListener shift) {
        super(c);
        this.labels = labels; this.icons = icons; this.onClick = onClick;
        this.badges = new int[labels.length];
        java.util.Arrays.fill(badges, -1);
        this.reveal = new float[labels.length];
        java.util.Arrays.fill(reveal, 1f);
        this.shiftListener = shift;
        setLayerType(LAYER_TYPE_SOFTWARE, null);     // shadowLayer 需要软件层
        setClickable(true);
        setFocusable(true);
        post(this::playEntrance);
    }

    public void setMe(String name, String uid) {
        if (name != null && !name.isEmpty()) { meName = name; meLetter = name.substring(0, 1); }
        if (uid != null && !uid.isEmpty()) meId = uid;
        invalidate();
    }

    public void setBadge(int i, int count) { badges[i] = count; invalidate(); }
    public void setSelected(int i, boolean animate) {
        if (i == selected) return;
        selected = i;
        float target = itemTop(i);
        if (hlAnim != null) hlAnim.cancel();
        if (animate) {
            hlAnim = ValueAnimator.ofFloat(hlY, target);
            hlAnim.setDuration(500);
            hlAnim.setInterpolator(new OvershootInterpolator(1.2f)); // ≈ --spring
            hlAnim.addUpdateListener(a -> { hlY = (float) a.getAnimatedValue(); invalidate(); });
            hlAnim.start();
        } else { hlY = target; invalidate(); }
    }

    private float railW() { return MainHook.dp(this, W_NARROW) + expandP * (MainHook.dp(this, W_WIDE) - MainHook.dp(this, W_NARROW)); }

    private float itemTop(int i) { return MainHook.dp(this, TOP_Y + TOP_H + TOP_MB) + i * MainHook.dp(this, ITEM_H + ITEM_GAP); }

    // ------------------------------------------------------------------
    // 入场：menuDrop + itemRise
    // ------------------------------------------------------------------
    private void playEntrance() {
        navReveal = 0f;
        java.util.Arrays.fill(reveal, 0f);
        ValueAnimator drop = ValueAnimator.ofFloat(0, 1);
        drop.setDuration(500);
        drop.setInterpolator(new DecelerateInterpolator(1.4f));
        drop.addUpdateListener(a -> { navReveal = (float) a.getAnimatedValue(); invalidate(); });
        drop.start();
        for (int i = 0; i < reveal.length; i++) {
            final int idx = i;
            postDelayed(() -> {
                ValueAnimator rise = ValueAnimator.ofFloat(0, 1);
                rise.setDuration(420);
                rise.setInterpolator(new OvershootInterpolator(1.275f)); // ≈ --spring-out
                rise.addUpdateListener(a -> { reveal[idx] = (float) a.getAnimatedValue(); invalidate(); });
                rise.start();
            }, 60 + i * 60L);
        }
        hlY = itemTop(selected);
    }

    // ------------------------------------------------------------------
    // 展开 / 收起
    // ------------------------------------------------------------------
    public void toggleExpand() {
        if (widthAnim != null) widthAnim.cancel();
        boolean toWide = expandP < 0.5f;
        widthAnim = ValueAnimator.ofFloat(expandP, toWide ? 1f : 0f);
        widthAnim.setDuration(600);
        widthAnim.setInterpolator(new OvershootInterpolator(1.05f));
        widthAnim.addUpdateListener(a -> {
            expandP = (float) a.getAnimatedValue();
            if (shiftListener != null) shiftListener.onExpand(expandP);
            invalidate();
        });
        widthAnim.start();
    }

    // ------------------------------------------------------------------
    // 绘制
    // ------------------------------------------------------------------
    @Override protected void onDraw(Canvas cv) {
        float w = railW(), h = getHeight();
        float r = MainHook.dp(this, RAIL_RADIUS);

        // 投影 + 白底圆角 + inset 描边
        p.setShadowLayer(MainHook.dp(this, 8), 0, MainHook.dp(this, 4), 0x1E000000);
        p.setShader(null); p.setColor(C_RAIL);
        RectF body = new RectF(0, 0, w, h);
        cv.drawRoundRect(body, r, r, p);
        p.setShadowLayer(0, 0, 0, 0);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(MainHook.dp(this, 1));
        stroke.setColor(C_RAIL_EDGE);
        cv.drawRoundRect(body, r, r, stroke);

        // 裁剪到圆角内画内容（API 30+ 用 clipRoundRect，低版本用 clipPath）
        int save = cv.save();
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            cv.clipRoundRect(body, r, r);
        } else {
            android.graphics.Path pp = new android.graphics.Path();
            pp.addRoundRect(body, r, r, android.graphics.Path.Direction.CW);
            cv.clipPath(pp);
        }
        drawContent(cv, w, h);
        cv.restoreToCount(save);
    }

    private void drawContent(Canvas cv, float w, float h) {
        int d1 = MainHook.dp(this, 1);
        float wide = expandP;

        // ---- logo ----
        if (gradGreen == null) {
            gradGreen = new LinearGradient(0, 0, MainHook.dp(this, LOGO_SIZE), MainHook.dp(this, LOGO_SIZE),
                MainHook.C_GREEN_HI, MainHook.C_GREEN, Shader.TileMode.CLAMP);
        }
        p.setShader(gradGreen);
        RectF logo = new RectF(MainHook.dp(this, LOGO_X), MainHook.dp(this, TOP_Y),
            MainHook.dp(this, LOGO_X + LOGO_SIZE), MainHook.dp(this, TOP_Y + LOGO_SIZE));
        cv.drawRoundRect(logo, MainHook.dp(this, LOGO_R), MainHook.dp(this, LOGO_R), p);
        p.setShader(null);
        drawWechatMark(cv, logo.centerX(), logo.centerY(), MainHook.dp(this, LOGO_SIZE) * 0.28f);

        // ---- 品牌字（展开时）----
        if (wide > 0.01f) {
            txt.reset();
            txt.setColor(MainHook.C_TXT_1);
            txt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            txt.setTextSize(sp(15.5f));
            txt.setAlpha((float) (Math.min(1, wide * 1.6) * 255));
            cv.drawText("微信", logo.right + MainHook.dp(this, 9), logo.centerY() + sp(15.5f) * 0.35f, txt);
        }

        // ---- .hl 高亮条 + 渐变竖条 ----
        float iy = hlY + (1f - navReveal) * -MainHook.dp(this, 20); // menuDrop 整体下落
        p.setColor(C_HL);
        RectF hl = new RectF(0, iy, w, iy + MainHook.dp(this, ITEM_H));
        cv.drawRoundRect(hl, MainHook.dp(this, 15), MainHook.dp(this, 15), p);
        if (gradGreen == null) { /* 已建 */ }
        p.setShader(gradGreen);
        RectF accent = new RectF(0, iy + MainHook.dp(this, 12), MainHook.dp(this, ACCENT_W), iy + MainHook.dp(this, ITEM_H - 12));
        cv.drawRoundRect(accent, MainHook.dp(this, 2), MainHook.dp(this, 2), p);
        p.setShader(null);

        // ---- 导航项 ----
        for (int i = 0; i < labels.length; i++) {
            float top = itemTop(i) + (1f - navReveal) * -MainHook.dp(this, 20);
            float rv = reveal[i];
            float ity = top + (1f - rv) * MainHook.dp(this, 14);   // itemRise 14dp 浮起
            int alpha = (int) (rv * 255);

            float cx = MainHook.dp(this, ICON_CX);
            Drawable ic = icons[i];
            if (ic != null) {
                int s = MainHook.dp(this, 22);
                int a = (int) (alpha * (i == selected ? 1f : 0.6f)); // opacity .6
                ic.setAlpha(a);
                ic.setBounds((int) (cx - s / 2), (int) (ity + MainHook.dp(this, ITEM_H) / 2 - s / 2),
                             (int) (cx + s / 2), (int) (ity + MainHook.dp(this, ITEM_H) / 2 + s / 2));
                ic.draw(cv);
            }
            if (wide > 0.01f) {
                txt.reset();
                txt.setColor(MainHook.C_TXT_1);
                txt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                txt.setTextSize(sp(14.5f));
                txt.setAlpha((int) (alpha * Math.min(1, wide * 1.6)));
                cv.drawText(labels[i], MainHook.dp(this, LBL_X),
                        ity + MainHook.dp(this, ITEM_H) / 2 + sp(14.5f) * 0.35f, txt);
            }

            // ---- 角标 ----
            int b = badges[i];
            if (b > 0) {
                float bx = MainHook.dp(this, 31) + wide * (MainHook.dp(this, 150) - MainHook.dp(this, 31));
                float by = ity + MainHook.dp(this, 8);
                p.setColor(MainHook.C_RED);
                float bw = b > 99 ? MainHook.dp(this, 26) : MainHook.dp(this, 17);
                RectF bp = new RectF(bx - bw / 2, by - MainHook.dp(this, BADGE_R), bx + bw / 2, by + MainHook.dp(this, BADGE_R));
                cv.drawRoundRect(bp, MainHook.dp(this, BADGE_R), MainHook.dp(this, BADGE_R), p);
                // 白描边 2.5dp
                stroke.setStrokeWidth(MainHook.dp(this, 2.5f > 2 ? 3 : 3));
                stroke.setColor(C_RAIL);
                cv.drawRoundRect(bp, MainHook.dp(this, BADGE_R), MainHook.dp(this, BADGE_R), stroke);
                if (wide > 0.05f || b <= 99) {
                    txt.reset();
                    txt.setColor(0xFFFFFFFF);
                    txt.setTypeface(Typeface.DEFAULT_BOLD);
                    txt.setTextSize(sp(10.5f));
                    txt.setTextAlign(Paint.Align.CENTER);
                    cv.drawText(b > 99 ? "99+" : String.valueOf(b), bp.centerX(), bp.centerY() + sp(10.5f) * 0.35f, txt);
                    txt.setTextAlign(Paint.Align.LEFT);
                }
            }
        }

        // ---- me-card ----
        float meTop = h - MainHook.dp(this, ME_MB + ME_H);
        p.setColor(C_ME_BG);
        RectF me = new RectF(MainHook.dp(this, RAIL_PAD), meTop, w - MainHook.dp(this, RAIL_PAD), meTop + MainHook.dp(this, ME_H));
        cv.drawRoundRect(me, MainHook.dp(this, 16), MainHook.dp(this, 16), p);
        if (gradAvatar == null) {
            gradAvatar = new LinearGradient(me.left, meTop, me.left + MainHook.dp(this, 32), meTop + MainHook.dp(this, 32),
                0xFFFFD3A8, 0xFF8B6CFF, Shader.TileMode.CLAMP);
        }
        p.setShader(gradAvatar);
        RectF av = new RectF(me.left + MainHook.dp(this, 8), meTop + MainHook.dp(this, 10),
            me.left + MainHook.dp(this, 8 + 32), meTop + MainHook.dp(this, 10 + 32));
        cv.drawRoundRect(av, MainHook.dp(this, 10), MainHook.dp(this, 10), p);
        p.setShader(null);
        txt.reset();
        txt.setColor(0xFFFFFFFF); txt.setTypeface(Typeface.DEFAULT_BOLD); txt.setTextSize(sp(13));
        txt.setTextAlign(Paint.Align.CENTER);
        cv.drawText(meLetter, av.centerX(), av.centerY() + sp(13) * 0.35f, txt);
        txt.setTextAlign(Paint.Align.LEFT);
        if (wide > 0.01f) {
            int a = (int) (Math.min(1, wide * 1.6) * 255);
            txt.setColor(MainHook.C_TXT_1); txt.setTextSize(sp(13)); txt.setAlpha(a);
            cv.drawText(meName, av.right + MainHook.dp(this, 9), av.centerY() - sp(11) * 0.55f, txt);
            txt.setColor(MainHook.C_TXT_3); txt.setTextSize(sp(10.5f));
            cv.drawText(meId, av.right + MainHook.dp(this, 9), av.centerY() + sp(11) * 0.85f, txt);
        }

        // ---- .tog 展开 chevron ----
        txt.reset();
        txt.setColor(0x66000000);
        txt.setTextSize(sp(15));
        txt.setTextAlign(Paint.Align.CENTER);
        float tx = w - MainHook.dp(this, 6);
        float ty = MainHook.dp(this, TOP_Y + 18);
        cv.save();
        cv.rotate(180f * wide, tx, ty);   // 展开时 chevron 转 180°
        drawChevron(cv, tx, ty, MainHook.dp(this, 6), txt);
        cv.restore();
        txt.setTextAlign(Paint.Align.LEFT);
    }

    /** 微信双气泡 logo 简化形 */
    private void drawWechatMark(Canvas cv, float cx, float cy, float s) {
        p.setColor(0xFFFFFFFF);
        cv.drawOval(cx - s, cy - s * 0.75f, cx + s * 0.2f, cy + s * 0.55f, p);
        cv.drawOval(cx - s * 0.2f, cy - s * 0.55f, cx + s, cy + s * 0.75f, p);
    }

    private void drawChevron(Canvas cv, float cx, float cy, float s, Paint t) {
        Path path = new Path();
        path.moveTo(cx - s * 0.4f, cy - s);
        path.lineTo(cx + s * 0.4f, cy);
        path.lineTo(cx - s * 0.4f, cy + s);
        Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
        pp.setStyle(Paint.Style.STROKE);
        pp.setStrokeWidth(MainHook.dp(this, 2.5f > 2 ? 3 : 3));
        pp.setStrokeCap(Paint.Cap.ROUND);
        pp.setColor(t.getColor());
        cv.drawPath(path, pp);
    }

    // ------------------------------------------------------------------
    // 触摸：命中导航项 / 展开按钮
    // ------------------------------------------------------------------
    @Override public boolean onTouchEvent(MotionEvent ev) {
        if (ev.getAction() != MotionEvent.ACTION_UP) return true;
        float x = ev.getX(), y = ev.getY();
        float w = railW();
        // tog：右缘 28×36
        if (x > w - MainHook.dp(this, TOG_W) && y < MainHook.dp(this, TOP_Y + 36)) {
            toggleExpand();
            return true;
        }
        // 导航项
        for (int i = 0; i < labels.length; i++) {
            float top = itemTop(i);
            if (y >= top && y < top + MainHook.dp(this, ITEM_H + ITEM_GAP)) {
                setSelected(i, true);
                if (onClick[i] != null) onClick[i].run();
                return true;
            }
        }
        return true;
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension((int) railW(), MeasureSpec.getSize(hSpec));
    }

    private float sp(float v) {
        return android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }
}
