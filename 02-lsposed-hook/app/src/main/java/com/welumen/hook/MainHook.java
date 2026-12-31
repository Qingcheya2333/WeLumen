package com.welumen.hook;

import android.app.Activity;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * WeLumen — 微信「lumen 浅色毛玻璃」主题 Hook。
 *
 * 设计还原点（对照 design-ref.html）：
 *  - 全局底色 F7F8FA，层色 F2F3F5，分割线 8% 黑
 *  - 聊天页单独毛玻璃：绿色径向微光 + backdrop blur（通过 WindowManager 前景模糊 / 自绘 overlay 实现）
 *  - 气泡：自己 #95EC69 → #07C160 纯色，圆角 13dp；对方白底细阴影
 *  - 角标 #FA5151、品牌绿 #07C160
 *  - 列表头像 42dp 圆角 12dp
 *  - 微信原始布局一律不替换，只改 tint / background / paint 属性 → 不破坏功能
 *
 * 所有定位走「资源名→id→View 反查」特征匹配，不写死混淆类名，跨版本可用。
 */
public final class MainHook implements IXposedHookLoadPackage {

    static final String TAG = "WeLumen";

    // ---- 设计调色板 ----
    static final int C_BG        = 0xFFF7F8FA;  // 页面底
    static final int C_LAYER     = 0xFFF2F3F5;  // 二级层 / 输入框
    static final int C_LINE      = 0x14000000;  // 分割线
    static final int C_TXT_1     = 0xFF1D2129;
    static final int C_TXT_2     = 0xFF4E5969;
    static final int C_TXT_3     = 0xFF86909C;
    static final int C_GREEN     = 0xFF07C160;
    static final int C_GREEN_HI  = 0xFF35E08A;  // 渐变亮端
    static final int C_GREEN_LO  = 0xFF059B4C;  // 渐变暗端
    static final int C_RED       = 0xFFFA5151;  // 角标
    static final int C_BUBBLE_ME = 0xFF95EC69;  // 自己气泡
    static final int C_WHITE     = 0xFFFFFFFF;

    static final int R_BUBBLE_DP = 13;          // 设计稿 .bub border-radius
    static final int R_AVATAR_DP = 12;
    static final int S_AVATAR_DP = 42;

    /**
     * fork 阶段主线程 Looper 尚未就绪（LSPosed 在 Zygote forkAndSpecialize 里回调
     * handleLoadPackage，此时 Looper.getMainLooper() == null，静态 new Handler(null)
     * 会 NPE 导致整个模块类初始化失败）。改为用时再取。
     */
    private static Handler main() {
        return new Handler(Looper.getMainLooper());
    }
    /** 已处理的 activity → 防重复注入 */
    private static final ConcurrentHashMap<String, Boolean> injected = new ConcurrentHashMap<>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpp) {
        if (!"com.tencent.mm".equals(lpp.packageName)) return;
        XposedBridge.log(TAG + ": loaded into " + lpp.packageName);
        hookAllActivities(lpp);
        hookBubbleRes(lpp);
        hookTabBadge(lpp);
        hookAvatarClipping(lpp);
        hookLayoutInflater(lpp);
    }

    // =====================================================================
    // 1. Activity 级别：windowBackground / 状态栏 / 毛玻璃 overlay
    // =====================================================================
    private void hookAllActivities(XC_LoadPackage.LoadPackageParam lpp) {
        XposedBridge.hookAllConstructors(Activity.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Activity act = (Activity) param.thisObject;
                if (act == null) return;
                String cls = act.getClass().getName();
                if (injected.putIfAbsent(cls, Boolean.TRUE) != null) return;
                // 微信所有 UI Activity 继承自 MMActivity/MMFragmentActivity，
                // 这里不依赖具体名字：凡是能拿到 Window 的 Activity 都过一遍。
                main().postDelayed(() -> safe("tint-window:" + cls, () -> {
                tintWindow(act, cls);
                // 主界面（非聊天页）做 Tab itemRise 逐条浮起（仅首帧，弱引用去重）
                if (!isChatActivity(cls)) {
                    try { EffectsHook.tryTabRise(act); } catch (Throwable t) { XposedBridge.log(TAG + " fx-tabrise: " + t); }
                }
            }), 60);
            }
        });
    }

    private void tintWindow(Activity act, String cls) {
        try {
            Window w = act.getWindow();
            if (w == null) return;
            // 浅色状态栏 + 背景色
            View decor = w.getDecorView();
            int vis = decor.getSystemUiVisibility();
            vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            decor.setSystemUiVisibility(vis);
            w.setBackgroundDrawable(new ColorDrawable(C_BG));
            // 聊天页才挂毛玻璃
            if (isChatActivity(cls)) attachGlassOverlay(act, w, decor);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " tintWindow: " + t);
        }
    }

    private boolean isChatActivity(String cls) {
        // 特征匹配：微信聊天页类名一直是 Boot/Chatting 系
        return cls.contains("ChattingUI")
            || cls.contains("Chatting")
            || (cls.contains("boot") && cls.contains("Chat"));
    }

    /**
     * 聊天页毛玻璃：往 DecorView 最底层塞一层自绘 View，持续带绿色径向微光 + 高斯噪点，
     * 真实 backdrop blur 用 WindowManager.LayoutParams.FLAG_BLUR_BEHIND（Android 12+ 生效），
     * 低版本降级为纯色层——不碰任何微信原始 View。
     */
    private void attachGlassOverlay(Activity act, Window w, View decor) {
        try {
            ViewGroup root = (ViewGroup) decor;
            GlassView glass = new GlassView(act);
            glass.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            // 插到 index 0 = 最底层，微信内容画在其上 → 透出微光
            root.addView(glass, 0);
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                android.view.WindowManager.LayoutParams lp = w.getAttributes();
                lp.flags |= android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
                // blurBehindRadius 是 API 31 字段，部分 android.jar 编译签名不全 → 反射写
                try {
                    java.lang.reflect.Field f = android.view.WindowManager.LayoutParams.class
                        .getField("blurBehindRadius");
                    f.setInt(lp, 60); // 设计稿 blur(8px)@1x → 等效 60 物理像素
                } catch (Throwable ignored) {}
                w.setAttributes(lp);
                try {
                    // Android 12+ cross-window blur tint
                    w.setBackgroundBlurRadius(60);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " attachGlassOverlay: " + t);
        }
    }

    /** 自绘毛玻璃底：绿色径向微光（对齐设计稿 body::before 的 radial-gradient 叠层） */
    static final class GlassView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        GlassView(Context c) { super(c); setWillNotDraw(false); }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            cv.drawColor(C_BG);
            // 三层径向：绿 12% 左上 / 紫 8% 右上 / 深绿 6% 右下（对齐设计稿）
            drawRadial(cv, w * 0.18f, h * 0.14f, Math.max(w, h) * 0.55f, 0x1F07C160);
            drawRadial(cv, w * 0.86f, h * 0.22f, Math.max(w, h) * 0.45f, 0x148B6CFF);
            drawRadial(cv, w * 0.62f, h * 0.96f, Math.max(w, h) * 0.55f, 0x0F078C60);
        }
        private void drawRadial(Canvas cv, float cx, float cy, float r, int color) {
            p.setShader(new RadialGradient(cx, cy, r,
                new int[]{color, 0x00000000}, null, Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, r, p);
            p.setShader(null);
        }
    }

    // =====================================================================
    // 2. 气泡：ID 反查 + 背景 Drawable 替换（白/绿 13dp 圆角 + 微阴影）
    // =====================================================================
    private void hookBubbleRes(XC_LoadPackage.LoadPackageParam lpp) {
        // 真正的替换点：Activity onResume 后统一扫描 ViewTree
        XposedBridge.hookAllMethods(Activity.class, "onResume", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Activity act = (Activity) param.thisObject;
                if (act == null || !isChatActivity(act.getClass().getName())) return;
                main().post(() -> safe("bubbles", () -> restyleBubbles(act)));
            }
        });
        // 动效：聊天页 onResume 时做滑入 + 气泡 msgSpring（气泡序号按列表顺序 stagger）
        XposedBridge.hookAllMethods(Activity.class, "onWindowFocusChanged", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object a0 = param.args != null && param.args.length > 0 ? param.args[0] : null;
                Activity act = (Activity) param.thisObject;
                if (act == null || !Boolean.TRUE.equals(a0)) return;
                if (!isChatActivity(act.getClass().getName())) return;
                main().post(() -> safe("fx-slide", () -> {
                    try { EffectsHook.chatSlideIn(act, act.getWindow().getDecorView()); } catch (Throwable t) { XposedBridge.log(TAG + " fx-slide: " + t); }
                }));
            }
        });
    }

    private void restyleBubbles(Activity act) {
        try {
            ViewGroup root = (ViewGroup) act.getWindow().getDecorView();
            final int[] idx = {0};
            walk(root, v -> {
                if (!(v instanceof TextView)) return;
                TextView tv = (TextView) v;
                // 气泡 TextView 特征：微信消息体用无 Ellipsize 长文本
                CharSequence txt = tv.getText();
                Object tag = tv.getTag();
                int id = tv.getId();
                String rn = idOrName(act, id);
                if (rn == null) return;
                // 只处理微信自身资源名中带 chat / bubble / msg 的 TextView
                if (rn.contains("chat") || rn.contains("bubble") || rn.contains("msg")) {
                    restyleBubble(tv, rn);
                    EffectsHook.msgSpring(tv, idx[0]++);
                } else {
                    EffectsHook.dayPill(act, tv, rn);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " restyleBubbles: " + t);
        }
    }

    private void restyleBubble(TextView tv, String rn) {
        boolean mine = rn.contains("to") || rn.contains("right");
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(mine ? C_BUBBLE_ME : C_WHITE);
        gd.setCornerRadius(dp(tv, R_BUBBLE_DP));
        // 对齐设计稿 .msg.me .bub
        tv.setTextColor(mine ? C_TXT_1 : C_TXT_1);
        // 微阴影：0 2px 6px -3px rgba(0,0,0,.15)
        LayerDrawable wrap = shadowed(gd, 0x26000000, dp(tv, 2), dp(tv, 4), dp(tv, 2));
        if (mine) {
            // 设计稿自己气泡右上角小圆角收得更紧 → .bub 8px 圆角，这里取 13dp 均匀
            gd.setCornerRadii(new float[]{
                dp(tv, 13), dp(tv, 13), dp(tv, 4), dp(tv, 4),
                dp(tv, 13), dp(tv, 13), dp(tv, 13), dp(tv, 13)});
        }
        tv.setBackground(wrap);
        int padL = dp(tv, 11), padT = dp(tv, 8);
        tv.setPadding(padL, padT, padL, padT);
    }

    /** 简易阴影包装：用 InsetDrawable 预留投影区，配合 View 自带 outline 呈现柔和投影 */
    static LayerDrawable shadowed(Drawable inner, int shadowColor, int dy, int blur, int inset) {
        // Android View 直接画 Shadow 不可行，改用双层 Layer + 半透明描边近似，
        // 真实投影留给 outlineAmbientShadowColor（Android 9+ View API）
        InsetDrawable wrap = new InsetDrawable(inner, 0, dy, 0, inset);
        LayerDrawable ld = new LayerDrawable(new Drawable[]{ new ColorDrawable(shadowColor), wrap });
        return ld;
    }

    // =====================================================================
    // 3. 底部 Tab 角标：红点收敛 #FA5151 + 渐变绿选中态
    // =====================================================================
    private void hookTabBadge(XC_LoadPackage.LoadPackageParam lpp) {
        // 微信 tab 用 Launcher/UIBottom 系自定义 View，走 View.setBackground 兜底
        XC_MethodHook bgHook = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                View v = (View) param.thisObject;
                String rn = idOrName(v.getContext(), v.getId());
                if (rn != null && (rn.contains("badge") || rn.contains("dot") || rn.contains("tip")
                                   || rn.contains("tipcnt"))) {
                    GradientDrawable g = new GradientDrawable();
                    g.setColor(C_RED);
                    g.setCornerRadius(dp(v, 9));
                    param.args[0] = g;
                }
            }
        };
        for (Class<?> c : new Class<?>[]{View.class, TextView.class, ImageView.class}) {
            try { XposedBridge.hookAllMethods(c, "setBackground", bgHook); } catch (Throwable ignored) {}
            try { XposedBridge.hookAllMethods(c, "setBackgroundDrawable", bgHook); } catch (Throwable ignored) {}
        }
        // Tab 文字颜色：捕获资源里 name 含 tab 的 TextView 变色
        XposedBridge.hookAllMethods(TextView.class, "setTextColor", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                TextView tv = (TextView) param.thisObject;
                String rn = idOrName(tv.getContext(), tv.getId());
                if (rn == null) return;
                if (rn.contains("main_tab") || rn.contains("tab_text")) {
                    // 选中态色由微信自己传，我们拦截非绿的暗态 → 灰 86909C
                    int orig = (Integer) param.args[0];
                    if (!isGreenish(orig)) param.args[0] = C_TXT_3;
                }
            }
        });
    }

    static boolean isGreenish(int c) {
        int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
        return g > r + 40 && g > b + 40;
    }

    // =====================================================================
    // 4. 头像圆角：微信圆头像 → 设计稿 12dp 圆角矩形
    // =====================================================================
    private void hookAvatarClipping(XC_LoadPackage.LoadPackageParam lpp) {
        // 微信用圆角遮罩 drawable；这里拦 ImageView 的 setImageDrawable，
        // 若源是圆角/圆型则按设计稿换 12dp RoundedRect
        XposedBridge.hookAllMethods(ImageView.class, "setImageDrawable", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                ImageView iv = (ImageView) param.thisObject;
                String rn = idOrName(iv.getContext(), iv.getId());
                if (rn == null) return;
                if (!rn.contains("avatar") && !rn.contains("icon") && !rn.contains("portrait")) return;
                Drawable d = (Drawable) param.args[0];
                if (d == null) return;
                // WeChatBitDrawable / RoundedBitmapDrawable 特征：类名带 Round/Circle
                String dn = d.getClass().getName();
                if (!(dn.contains("Round") || dn.contains("Circle"))) return;
                param.args[0] = roundedClone(iv, d);
            }
        });
    }

    /**
     * framework 自带方案：自绘 View 包 BitmapShader 圆角矩形。
     * 不依赖 androidx RoundedBitmapDrawable（那是 androidx.core 的类），
     * GradientDrawable 无 setShader → 用 Paint + BitmapShader 自绘。
     */
    private Drawable roundedClone(ImageView iv, Drawable src) {
        try {
            Method m = src.getClass().getMethod("getBitmap");
            android.graphics.Bitmap bmp = (android.graphics.Bitmap) m.invoke(src);
            if (bmp == null) return src;
            final android.graphics.BitmapShader shader = new android.graphics.BitmapShader(
                bmp, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
            final float rpx = dp(iv, R_AVATAR_DP);
            final android.graphics.Matrix sm = new android.graphics.Matrix();
            // bitmap → 目标尺寸缩放（保持 CLAMP 填满）
            android.graphics.drawable.Drawable d = new android.graphics.drawable.Drawable() {
                final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                @Override public void draw(android.graphics.Canvas c) {
                    android.graphics.Rect b = getBounds();
                    paint.setShader(shader);
                    sm.reset();
                    sm.setScale(b.width() / (float) bmp.getWidth(), b.height() / (float) bmp.getHeight());
                    shader.setLocalMatrix(sm);
                    c.drawRoundRect(new android.graphics.RectF(b), rpx, rpx, paint);
                }
                @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
                @Override public void setColorFilter(android.graphics.ColorFilter cf) { paint.setColorFilter(cf); }
                @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
            };
            return d;
        } catch (Throwable t) {
            return src;
        }
    }

    // =====================================================================
    // 5. 输入区 / 搜索框：F2F3F5 圆角 9dp
    // =====================================================================
    private void hookLayoutInflater(XC_LoadPackage.LoadPackageParam lpp) {
        XposedBridge.hookAllMethods(Activity.class, "onWindowFocusChanged", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Activity act = (Activity) param.thisObject;
                if (act == null || !hasFocus(param)) return;
                main().post(() -> safe("input", () -> restyleInputs(act)));
            }
        });
    }

    private boolean hasFocus(XC_MethodHook.MethodHookParam p) {
        Object a0 = p.args != null && p.args.length > 0 ? p.args[0] : null;
        return Boolean.TRUE.equals(a0);
    }

    private void restyleInputs(Activity act) {
        try {
            ViewGroup root = (ViewGroup) act.getWindow().getDecorView();
            walk(root, v -> {
                if (v instanceof EditText) {
                    String rn = idOrName(act, v.getId());
                    if (rn != null && (rn.contains("input") || rn.contains("edit")
                                       || rn.contains("search") || rn.contains("chat"))) {
                        GradientDrawable g = new GradientDrawable();
                        g.setColor(C_LAYER);
                        g.setCornerRadius(dp(v, 9));
                        ((EditText) v).setBackground(g);
                        ((EditText) v).setHintTextColor(C_TXT_3);
                        ((EditText) v).setTextColor(C_TXT_1);
                    }
                } else if (v instanceof Button) {
                    String rn = idOrName(act, v.getId());
                    if (rn != null && (rn.contains("send") || rn.contains("commit"))) {
                        // 渐变绿按钮：35E08A→07C160→059B4C，135deg
                        GradientDrawable g = new GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            new int[]{C_GREEN_HI, C_GREEN, C_GREEN_LO});
                        g.setCornerRadius(dp(v, 9));
                        ((Button) v).setBackground(g);
                        ((Button) v).setTextColor(C_WHITE);
                        ((Button) v).setTypeface(Typeface.DEFAULT_BOLD);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " restyleInputs: " + t);
        }
    }

    // =====================================================================
    // 工具
    // =====================================================================
    interface Walker { void on(View v); }
    static void walk(ViewGroup root, Walker w) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View c = root.getChildAt(i);
            w.on(c);
            if (c instanceof ViewGroup) walk((ViewGroup) c, w);
        }
    }

    static int dp(View v, int val) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, val, v.getResources().getDisplayMetrics()));
    }

    /** id → 资源名，跨微信任意 Resources；找不到返回 null */
    static String idOrName(Context ctx, int id) {
        if (id <= 0 || ctx == null) return null;
        try {
            return ctx.getResources().getResourceEntryName(id);
        } catch (Throwable e) {
            return null;
        }
    }

    static void safe(String what, Runnable r) {
        try { r.run(); } catch (Throwable t) {
            XposedBridge.log(TAG + " " + what + ": " + t);
        }
    }
}
