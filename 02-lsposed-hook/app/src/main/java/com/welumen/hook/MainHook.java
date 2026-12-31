package com.welumen.hook;

import android.app.Activity;
import android.content.Context;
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
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * WeLumen — 微信「lumen 浅色毛玻璃」主题 Hook · libxposed API 102 版。
 *
 * 与旧版（de.robv.android.xposed）的差别：
 *  - 入口改为 extends XposedModule，生命周期回调 onPackageLoaded / onPackageReady
 *  - 打点改为 hook(Executable).intercept(Hooker)；方法里先 chain.proceed() 拿原结果再做事
 *  - 日志改 log(Log.INFO, TAG, msg)
 *  - 打包元数据改 META-INF/xposed/{java_init.list,module.prop,scope.list}
 *
 * 设计还原点（对照 design-ref.html）：
 *  - 全局底色 F7F8FA，层色 F2F3F5，分割线 8% 黑
 *  - 聊天页毛玻璃：绿色径向微光 + FLAG_BLUR_BEHIND
 *  - 气泡：自己 #95EC69，圆角 13dp；对方白底
 *  - 角标 #FA5151、品牌绿 #07C160
 *  - 头像 42dp / 圆角 12dp
 */
public final class MainHook extends XposedModule implements XposedModuleInterface {

    static final String TAG = "WeLumen";

    // ---- 设计调色板 ----
    static final int C_BG        = 0xFFF7F8FA;
    static final int C_LAYER     = 0xFFF2F3F5;
    static final int C_LINE      = 0x14000000;
    static final int C_TXT_1     = 0xFF1D2129;
    static final int C_TXT_2     = 0xFF4E5969;
    static final int C_TXT_3     = 0xFF86909C;
    static final int C_GREEN     = 0xFF07C160;
    static final int C_GREEN_HI  = 0xFF35E08A;
    static final int C_GREEN_LO  = 0xFF059B4C;
    static final int C_RED       = 0xFFFA5151;
    static final int C_BUBBLE_ME = 0xFF95EC69;
    static final int C_WHITE     = 0xFFFFFFFF;

    static final int R_BUBBLE_DP = 13;
    static final int R_AVATAR_DP = 12;
    static final int S_AVATAR_DP = 42;

    /** 模块父类实例的静态引用，供其它类打日志（由 onPackageLoaded 赋值） */
    private static XposedModule SELF;

    /**
     * fork 阶段主线程 Looper 尚未就绪（LSPosed 在 Zygote forkAndSpecialize 里回调
     * handleLoadPackage，此时 Looper.getMainLooper() == null，静态 new Handler(null)
     * 会 NPE 导致整个模块类初始化失败）。改为用时再取。
     */
    private static Handler main() {
        return new Handler(Looper.getMainLooper());
    }

    /** 全局日志：API 102 用 XposedInterface.log(int, tag, msg) */
    static void log(String msg) {
        try {
            if (SELF != null) SELF.log(Log.INFO, TAG, msg);
            else Log.i(TAG, msg);
        } catch (Throwable ignored) {}
    }

    static void log(String msg, Throwable t) {
        try {
            if (SELF != null) SELF.log(Log.ERROR, TAG, msg, t);
            else Log.e(TAG, msg, t);
        } catch (Throwable ignored) {}
    }

    // =====================================================================
    // 生命周期（API 102）：
    //  onModuleLoaded  —— 模块在进程里被创建（此时只能拿进程名）
    //  onPackageReady  —— 包 ClassLoader 就绪，开始挂 Hook
    // =====================================================================
    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        super.onModuleLoaded(param);
        SELF = this;
        log("module loaded in process " + param.getProcessName());
    }

    private volatile boolean installed = false;

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        super.onPackageReady(param);
        if (!"com.tencent.mm".equals(param.getPackageName())) return;
        if (installed) return;
        installed = true;
        SELF = this;
        log("WeLumen(API102) package ready: " + param.getPackageName());
        try {
            hookAllActivities(param.getClassLoader());
            hookBubbleRes();
            hookTabBadge();
            hookAvatarClipping();
            hookLayoutInflater();
        } catch (Throwable t) {
            log("onPackageReady failed", t);
        }
    }

    // =====================================================================
    // 工具：把一个方法的所有重载都挂上 Hooker
    // =====================================================================
    private static Constructor<?>[] ctorsOf(Class<?> c) {
        return c.getDeclaredConstructors();
    }

    private static Method[] methodsNamed(Class<?> c, String name) {
        java.util.List<Method> out = new java.util.ArrayList<>();
        for (Method m : c.getDeclaredMethods()) if (m.getName().equals(name)) out.add(m);
        return out.toArray(new Method[0]);
    }

    /** 挂一个「方法正常执行后」的钩子：先 proceed 拿原结果，再跑 after；不改结果 */
    private void hookAfter(Executable exe, final java.util.function.BiConsumer<Object, Object[]> after) {
        try {
            hook(exe).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept((XposedInterface.Hooker) chain -> {
                    Object result = chain.proceed();
                    try {
                        after.accept(chain.getThisObject(),
                            chain.getArgs().toArray(new Object[0]));
                    } catch (Throwable t) {
                        log("hookAfter callback failed", t);
                    }
                    return result;
                });
        } catch (Throwable t) {
            log("hookAfter failed on " + exe, t);
        }
    }

    /**
     * 挂一个「改参数」的钩子（API 102 的 chain.getArgs() 不可变，改参数必须走 proceed(newArgs)）。
     * mapper 返回 null = 不改参数；返回新数组 = 用新参数继续调用原方法。
     * 注意：绝对不要在回调里再调用被 Hook 的同一个方法（会递归进同一个 hook 死循环）。
     */
    private void hookBeforeArgs(Executable exe, final java.util.function.Function<Object[], Object[]> mapper) {
        try {
            hook(exe).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept((XposedInterface.Hooker) chain -> {
                    Object[] orig = chain.getArgs().toArray(new Object[0]);
                    Object[] next = orig;
                    try {
                        Object[] m = mapper.apply(orig);
                        if (m != null) next = m;
                    } catch (Throwable t) {
                        log("hookBeforeArgs callback failed", t);
                    }
                    return chain.proceed(next);
                });
        } catch (Throwable t) {
            log("hookBeforeArgs failed on " + exe, t);
        }
    }

    /** 同上，但把 thisObject 一起交给 mapper（用于按 View id 判断要不要改参数） */
    private void hookBeforeArgsWithThis(Executable exe,
            final java.util.function.BiFunction<Object, Object[], Object[]> mapper) {
        try {
            hook(exe).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept((XposedInterface.Hooker) chain -> {
                    Object self = chain.getThisObject();
                    Object[] orig = chain.getArgs().toArray(new Object[0]);
                    Object[] next = orig;
                    try {
                        Object[] m = mapper.apply(self, orig);
                        if (m != null) next = m;
                    } catch (Throwable t) {
                        log("hookBeforeArgsWithThis callback failed", t);
                    }
                    return chain.proceed(next);
                });
        } catch (Throwable t) {
            log("hookBeforeArgsWithThis failed on " + exe, t);
        }
    }

    // =====================================================================
    // 1. Activity：onResume 时给 window 调色 + 挂毛玻璃；聊天页额外重绘气泡
    //    （不用构造器 Hook：API 102 下构造器回调里 chain.getThisObject 的时机语义
    //      与旧 API 不同，改用 onResume 的 getThisObject 一定拿到实例）
    // =====================================================================
    private void hookAllActivities(ClassLoader cl) {
        for (Method m : methodsNamed(Activity.class, "onResume")) {
            hookAfter(m, (self, args) -> {
                if (!(self instanceof Activity)) return;
                Activity act = (Activity) self;
                String cls = act.getClass().getName();
                main().post(() -> safe("onResume:" + cls, () -> {
                    tintWindow(act, cls);
                    if (isChatActivity(cls)) {
                        restyleBubbles(act);
                    } else if (isLauncherActivity(cls)) {
                        try { EffectsHook.tryTabRise(act); } catch (Throwable t) { log("fx-tabrise: " + t); }
                    }
                }));
            });
        }
    }

    private void tintWindow(Activity act, String cls) {
        try {
            Window w = act.getWindow();
            if (w == null) return;
            View decor = w.getDecorView();
            int vis = decor.getSystemUiVisibility();
            vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            decor.setSystemUiVisibility(vis);
            w.setBackgroundDrawable(new ColorDrawable(C_BG));
            if (isChatActivity(cls)) attachGlassOverlay(act, w, decor);
        } catch (Throwable t) {
            log("tintWindow: " + t);
        }
    }

    private boolean isChatActivity(String cls) {
        return cls.contains("ChattingUI") || cls.contains("ChattingUIFragment")
            || cls.contains("Chatting");
    }

    /** 微信主界面（LauncherUI 系）—— 侧栏/重构的挂载点 */
    private boolean isLauncherActivity(String cls) {
        return cls.contains("LauncherUI");
    }

    private void attachGlassOverlay(Activity act, Window w, View decor) {
        try {
            ViewGroup root = (ViewGroup) decor;
            if (root.findViewWithTag("welumen-glass") != null) return; // onResume 多次触发时只插一次
            GlassView glass = new GlassView(act);
            glass.setTag("welumen-glass");
            glass.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(glass, 0);
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                android.view.WindowManager.LayoutParams lp = w.getAttributes();
                lp.flags |= android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
                try {
                    Field f = android.view.WindowManager.LayoutParams.class
                        .getField("blurBehindRadius");
                    f.setInt(lp, 60);
                } catch (Throwable ignored) {}
                w.setAttributes(lp);
                try { w.setBackgroundBlurRadius(60); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            log("attachGlassOverlay: " + t);
        }
    }

    static final class GlassView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        GlassView(Context c) { super(c); setWillNotDraw(false); }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            cv.drawColor(C_BG);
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
    // 2. 气泡 + 聊天页动效
    // =====================================================================
    private void hookBubbleRes() {
        for (Method m : methodsNamed(Activity.class, "onWindowFocusChanged")) {
            hookAfter(m, (self, args) -> {
                if (!(self instanceof Activity)) return;
                Activity act = (Activity) self;
                if (args.length < 1 || !Boolean.TRUE.equals(args[0])) return;
                if (!isChatActivity(act.getClass().getName())) return;
                main().post(() -> safe("fx-slide", () -> {
                    try { EffectsHook.chatSlideIn(act, act.getWindow().getDecorView()); }
                    catch (Throwable t) { log("fx-slide: " + t); }
                }));
            });
        }
    }

    private void restyleBubbles(Activity act) {
        try {
            ViewGroup root = (ViewGroup) act.getWindow().getDecorView();
            final int[] idx = {0};
            walk(root, v -> {
                if (!(v instanceof TextView)) return;
                TextView tv = (TextView) v;
                // 8.0.81 资源名混淆 → 按祖先类名识别消息行（ChattingItem*）
                if (findAncestorByClass(tv, "ChattingItem") == null) return;
                if (!isBubbleLike(tv)) return;
                restyleBubble(tv);
                EffectsHook.msgSpring(tv, idx[0]++);
            });
            log("restyleBubbles matched=" + idx[0]);
        } catch (Throwable t) {
            log("restyleBubbles: " + t);
        }
    }

    /** 沿父链找类名含 needle 的 ViewGroup（不依赖混淆资源名） */
    static ViewGroup findAncestorByClass(View v, String needle) {
        android.view.ViewParent p = v.getParent();
        int guard = 0;
        while (p != null && guard++ < 64) {
            if (p instanceof ViewGroup && p.getClass().getName().contains(needle))
                return (ViewGroup) p;
            p = p.getParent();
        }
        return null;
    }

    private boolean isBubbleLike(TextView tv) {
        CharSequence cs = tv.getText();
        if (cs == null || cs.length() == 0) return false;
        android.view.ViewParent p = tv.getParent();
        if (!(p instanceof View)) return false;
        View pv = (View) p;
        if (pv.getBackground() == null) return false;
        return pv.getWidth() > 0 && pv.getWidth() < dp(tv, 300);
    }

    /** 无资源名版气泡绘制：按屏幕左右位置判断自己/对方 */
    private void restyleBubble(TextView tv) {
        int[] loc = new int[2];
        tv.getLocationOnScreen(loc);
        int screenW = tv.getResources().getDisplayMetrics().widthPixels;
        boolean mine = loc[0] > screenW / 2;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(mine ? C_BUBBLE_ME : C_WHITE);
        gd.setCornerRadius(dp(tv, R_BUBBLE_DP));
        tv.setTextColor(C_TXT_1);
        LayerDrawable wrap = shadowed(gd, 0x26000000, dp(tv, 2), dp(tv, 4), dp(tv, 2));
        if (mine) {
            gd.setCornerRadii(new float[]{
                dp(tv, 13), dp(tv, 13), dp(tv, 4), dp(tv, 4),
                dp(tv, 13), dp(tv, 13), dp(tv, 13), dp(tv, 13)});
        }
        tv.setBackground(wrap);
        int padL = dp(tv, 11), padT = dp(tv, 8);
        tv.setPadding(padL, padT, padL, padT);
    }

    static LayerDrawable shadowed(Drawable inner, int shadowColor, int dy, int blur, int inset) {
        InsetDrawable wrap = new InsetDrawable(inner, 0, dy, 0, inset);
        return new LayerDrawable(new Drawable[]{ new ColorDrawable(shadowColor), wrap });
    }

    // =====================================================================
    // 3. 角标 + Tab 文字色
    // =====================================================================
    private void hookTabBadge() {
        // 资源名混淆 → 结构判定：小尺寸非 ImageView 的 View 视作红点/角标
        for (Method m : methodsNamed(View.class, "setBackground")) {
            hookBeforeArgsWithThis(m, (self, args) -> {
                if (!(self instanceof View) || args.length < 1) return null;
                View v = (View) self;
                if (!looksLikeBadge(v)) return null;
                GradientDrawable g = new GradientDrawable();
                g.setColor(C_RED);
                g.setCornerRadius(dp(v, 9));
                return new Object[]{ g };
            });
        }
    }

    private boolean looksLikeBadge(View v) {
        int w = v.getWidth(), h = v.getHeight();
        if (w <= 0 || h <= 0) return false;
        int max = dp(v, 22);
        if (w > max || h > max) return false;
        if (v instanceof ImageView) return false;
        return true;
    }

    static boolean isGreenish(int c) {
        int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
        return g > r + 40 && g > b + 40;
    }

    // =====================================================================
    // 4. 头像圆角
    // =====================================================================
    private void hookAvatarClipping() {
        for (Method m : methodsNamed(ImageView.class, "setImageDrawable")) {
            hookBeforeArgsWithThis(m, (self, args) -> {
                if (!(self instanceof ImageView) || args.length < 1) return null;
                ImageView iv = (ImageView) self;
                // 资源名混淆 → 用尺寸判定：头像 36~64dp 正方形，或父类名带 Avatar
                boolean avatarSize = iv.getLayoutParams() != null
                    && iv.getLayoutParams().width >= dp(iv, 36)
                    && iv.getLayoutParams().width <= dp(iv, 64)
                    && iv.getLayoutParams().height == iv.getLayoutParams().width;
                boolean parentHint = false;
                android.view.ViewParent p = iv.getParent();
                int g = 0;
                while (p != null && g++ < 4) {
                    if (p.getClass().getName().contains("Avatar")) { parentHint = true; break; }
                    p = p.getParent();
                }
                if (!avatarSize && !parentHint) return null;
                Drawable d = (Drawable) args[0];
                if (d == null) return null;
                String dn = d.getClass().getName();
                if (!(dn.contains("Round") || dn.contains("Circle"))) return null;
                return new Object[]{ roundedClone(iv, d) };
            });
        }
    }

    private Drawable roundedClone(ImageView iv, Drawable src) {
        try {
            Method m = src.getClass().getMethod("getBitmap");
            android.graphics.Bitmap bmp = (android.graphics.Bitmap) m.invoke(src);
            if (bmp == null) return src;
            final android.graphics.BitmapShader shader = new android.graphics.BitmapShader(
                bmp, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
            final float rpx = dp(iv, R_AVATAR_DP);
            final android.graphics.Matrix sm = new android.graphics.Matrix();
            return new android.graphics.drawable.Drawable() {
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
        } catch (Throwable t) {
            return src;
        }
    }

    // =====================================================================
    // 5. 输入区 / 搜索框
    // =====================================================================
    private void hookLayoutInflater() {
        for (Method m : methodsNamed(Activity.class, "onWindowFocusChanged")) {
            hookAfter(m, (self, args) -> {
                if (!(self instanceof Activity)) return;
                Activity act = (Activity) self;
                if (args.length < 1 || !Boolean.TRUE.equals(args[0])) return;
                main().post(() -> safe("input", () -> restyleInputs(act)));
            });
        }
    }

    private void restyleInputs(Activity act) {
        try {
            ViewGroup root = (ViewGroup) act.getWindow().getDecorView();
            walk(root, v -> {
                if (v instanceof EditText) {
                    GradientDrawable g = new GradientDrawable();
                    g.setColor(C_LAYER);
                    g.setCornerRadius(dp(v, 9));
                    ((EditText) v).setBackground(g);
                    ((EditText) v).setHintTextColor(C_TXT_3);
                    ((EditText) v).setTextColor(C_TXT_1);
                } else if (v instanceof Button) {
                    Button b = (Button) v;
                    CharSequence t = b.getText();
                    String txt = t != null ? t.toString() : "";
                    if (txt.contains("发送") || txt.toLowerCase().contains("send")) {
                        GradientDrawable g = new GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            new int[]{C_GREEN_HI, C_GREEN, C_GREEN_LO});
                        g.setCornerRadius(dp(v, 9));
                        b.setBackground(g);
                        b.setTextColor(C_WHITE);
                        b.setTypeface(Typeface.DEFAULT_BOLD);
                    }
                }
            });
        } catch (Throwable t) {
            log("restyleInputs: " + t);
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
            log(TAG + " " + what + ": " + t);
        }
    }
}
