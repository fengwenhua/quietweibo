package com.quietweibo.app.hooks;

import android.app.Activity;
import android.content.res.Resources;
import android.view.View;

import com.quietweibo.app.Feature;
import com.quietweibo.app.HookState;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * AD-11 视频/直播悬浮广告。
 *
 * <p>微博的悬浮广告由 {@code com.sina.weibo.floatvideo.AdVisionFloatManager}
 * 管理，实际 View 由 {@code com.sina.weibo.biz.AdVisionFloatHandler#getView} 创建。
 * {@code FloatingWindowManagerImp} 对 {@code getView} 返回 null 有显式判断
 * （“拿不到 View 就不挂悬浮窗”），因此返回 null 是框架自带的降级路径。
 *
 * <p>另外 {@code com.sina.weibo.extlibui.floatview.FloatViewFactory} 用
 * type=1 注册了 5 种 AdFloatInfo 视图；其它 type（音频、收藏、商品等）不受影响。
 */
final class FloatAdHooks {

    /**
     * 微博 16.10.3 的 DEX 类名是混淆后的 {@code com.sina.weibo.biz.e}；
     * jadx 通过 Kotlin Metadata 把它显示成 AdVisionFloatHandler。两个名字都试，
     * 兼容未来恢复原名或再次混淆。
     */
    private static final String[] HANDLER_NAMES = {
            "com.sina.weibo.biz.e",
            "com.sina.weibo.biz.AdVisionFloatHandler",
    };
    private static final String[] MANAGER_NAMES = {
            "com.sina.weibo.floatvideo.b",
            "com.sina.weibo.floatvideo.AdVisionFloatManager",
    };
    private static final String FACTORY = "com.sina.weibo.extlibui.floatview.FloatViewFactory";
    private static final String FLOAT_INFO =
            "com.sina.weibo.modules.story.interfaces.FloatDataInfo";

    /** FloatViewFactory 里广告浮窗的类型是 1。 */
    private static final int TYPE_AD = 1;

    private FloatAdHooks() {
    }

    static void install(XposedModule module, ClassLoader cl) {
        Feature f = Feature.FLOAT_AD;
        try {
            Class<?> handler = findFirst(module, f, cl, HANDLER_NAMES);
            if (handler != null) {
                Method getView = HookKit.findMethodQuiet(handler, "a",
                        Activity.class, int.class, int.class);
                HookKit.install(module, f, "AdVisionFloatHandler#a", getView,
                        HookKit.constValue(module, f, "AdVisionFloatHandler#a -> null", null));
            }

            Class<?> factory = HookKit.findClassOptional(module, f, cl, FACTORY);
            Class<?> floatInfo = classOrNull(cl, FLOAT_INFO);
            if (factory != null && floatInfo != null) {
                Method getView = HookKit.findMethodQuiet(factory, "getFloatView",
                        android.content.Context.class, floatInfo);
                HookKit.install(module, f, "FloatViewFactory#getFloatView", getView,
                        rejectAdType(module, f));

                Method getModel = HookKit.findMethodQuiet(factory, "getFloatViewModel",
                        android.content.Context.class, floatInfo);
                HookKit.install(module, f, "FloatViewFactory#getFloatViewModel", getModel,
                        rejectAdType(module, f));
            }

            Class<?> manager = findOptionalFirst(module, f, cl, MANAGER_NAMES);
            if (manager != null) {
                Method show = HookKit.findMethodQuiet(manager, "j");
                HookKit.install(module, f, "AdVisionFloatManager#j", show,
                        HookKit.skipVoid(module, f, "AdVisionFloatManager#j skipped"));
            }

            // 新版首页右下角“必得红包/点击激活”等 AdFloating* 悬浮广告。
            // 这些类的 DEX 真名可能是短混淆名，按 floating 包 + h() 结构扫描。
            int floating = installFloatingCanShow(module, f, cl);

            // 另一套“微博红包/必得”浮层：StreamFloatRpViewCenterV2 -> StreamRpView。
            Class<?> streamRp = HookKit.findClassOptional(module, f, cl,
                    "com.sina.weibo.cm.a.f");
            if (streamRp != null) {
                for (String method : new String[]{"c", "d"}) {
                    Method create = HookKit.findMethodQuiet(streamRp, method,
                            android.content.Context.class);
                    HookKit.install(module, f, "StreamFloatRpViewCenter#" + method,
                            create, HookKit.skipVoid(module, f,
                                    "StreamFloatRpViewCenter#" + method + " skipped"));
                }
            }

            // WBox 图片悬浮（float_wbox_container）也可能承载红包/任务浮层。
            Class<?> wbxFloat = HookKit.findClassOptional(module, f, cl,
                    "com.sina.weibo.business.wbox.pic.WBXAdPicFloatView");
            if (wbxFloat != null) {
                Method valid = HookKit.findMethodQuiet(wbxFloat, "isValid");
                if (valid == null) {
                    // Kotlin 的 isValid 在 DEX 里可能被混淆成 d()。
                    valid = HookKit.findMethodQuiet(wbxFloat, "d");
                }
                HookKit.install(module, f, "WBXAdPicFloatView#isValid", valid,
                        HookKit.constBool(module, f, "WBXAdPicFloatView#isValid -> false", false));
            }
            // 另一套首页右下角红包浮层：com.sina.weibo.view.FloatingWindow
            // 由 FloatingWindowManagerImp 统一挂载，内部子 View 带红包布局的专属 id。
            // 只在确认是红包布局时隐藏，避免误伤直播/通知等正常悬浮窗。
            installFloatingWindowRedPacket(module, f, cl);

            HookState.note(f, "悬浮广告：AdVisionFloatHandler#getView + FloatViewFactory(type=1)"
                    + " + AdFloating#h " + floating + " 个 + StreamRp + WBox + FloatingWindow(红包)");
        } catch (Throwable t) {
            HookKit.error(module, f.id + " install aborted", t);
            HookState.note(f, "安装异常");
        }
    }

    /**
     * FloatDataInfo#getType() == 1 时返回 null（不创建广告浮窗），其余类型 proceed。
     * 读取失败按非广告处理，绝不影响音频/收藏/商品浮窗。
     */
    private static XposedInterface.Hooker rejectAdType(XposedModule module, Feature f) {
        return chain -> {
            try {
                Object info = chain.getArg(1);
                if (info != null) {
                    Method getType = info.getClass().getMethod("getType");
                    Object type = getType.invoke(info);
                    if (type instanceof Integer && ((Integer) type).intValue() == TYPE_AD) {
                        HookKit.hit(module, f, "ad FloatView type=1 blocked");
                        return null;
                    }
                }
            } catch (Throwable ignored) {
                // 读不到类型就放行。
            }
            return chain.proceed();
        };
    }

    /**
     * 隐藏 {@code FloatingWindow} 里承载的“必得 xx 元 / 点击激活”红包浮层。
     *
     * <p>这个浮层不是广告 SDK View，而是微博自己的通用悬浮窗容器，子布局里固定包含
     * {@code init_amount_tv}、{@code init_rp_layout_rl} 等红包专属 id。这里不按类名
     * 或文案判断，只按子 View id 判断，因此直播、通知等正常 FloatingWindow 不会被误伤。
     */
    private static void installFloatingWindowRedPacket(XposedModule module, Feature f,
                                                       ClassLoader cl) {
        Class<?> cls = classOrNull(cl, "com.sina.weibo.view.FloatingWindow");
        if (cls == null) {
            HookKit.warn(module, f.id + " skip: optional class not found "
                    + "com.sina.weibo.view.FloatingWindow");
            return;
        }
        Method layout = HookKit.findMethodQuiet(cls, "onLayout",
                boolean.class, int.class, int.class, int.class, int.class);
        HookKit.install(module, f, "FloatingWindow#onLayout", layout, chain -> {
            try {
                Object result = chain.proceed();
                hideRedPacketWindow(module, f, chain.getThisObject());
                return result;
            } catch (Throwable t) {
                HookKit.error(module, f.id + " intercept error FloatingWindow#onLayout", t);
                return chain.proceed();
            }
        });
    }

    private static void hideRedPacketWindow(XposedModule module, Feature f, Object obj) {
        if (!(obj instanceof View)) {
            return;
        }
        View view = (View) obj;
        try {
            if (view.getVisibility() == View.GONE) {
                return;
            }
            Resources res = view.getResources();
            String pkg = view.getContext().getPackageName();
            int amountId = res.getIdentifier("init_amount_tv", "id", pkg);
            int layoutId = res.getIdentifier("init_rp_layout_rl", "id", pkg);
            if (amountId == 0 || layoutId == 0
                    || view.findViewById(amountId) == null
                    || view.findViewById(layoutId) == null) {
                return;
            }
            HookKit.hit(module, f, "FloatingWindow red packet hidden");
            view.setVisibility(View.GONE);
        } catch (Throwable t) {
            HookKit.warn(module, f.id + " FloatingWindow red packet check failed: " + t);
        }
    }

    private static int installFloatingCanShow(XposedModule module, Feature f, ClassLoader cl) {
        int count = 0;
        try {
            for (String name : DexInventory.classNames(cl)) {
                if (!name.startsWith("com.sina.weibo.business.floating.")
                        || name.contains("$")) {
                    continue;
                }
                Class<?> cls = classOrNull(cl, name);
                if (cls == null || cls.isInterface()) {
                    continue;
                }
                Method canShow = HookKit.findMethodQuiet(cls, "h");
                if (canShow == null || canShow.getReturnType() != boolean.class
                        || canShow.getParameterTypes().length != 0) {
                    continue;
                }
                if (HookKit.install(module, f, "AdFloating#" + simpleName(name) + "#h", canShow,
                        HookKit.constBool(module, f,
                                "AdFloating#" + simpleName(name) + "#h -> false", false))) {
                    count++;
                }
            }
        } catch (Throwable t) {
            HookKit.warn(module, f.id + " floating scan failed: " + t);
        }
        return count;
    }

    private static String simpleName(String name) {
        int i = name.lastIndexOf('.');
        return i >= 0 ? name.substring(i + 1) : name;
    }

    private static Class<?> findFirst(XposedModule module, Feature f, ClassLoader cl,
                                      String[] names) {
        Class<?> cls = findOptionalFirst(module, f, cl, names);
        if (cls == null) {
            HookKit.warn(module, f.id + " skip: class not found " + String.join("/", names));
            HookState.markNotFoundCritical(f, "未找到悬浮广告 Handler");
        }
        return cls;
    }

    private static Class<?> findOptionalFirst(XposedModule module, Feature f, ClassLoader cl,
                                              String[] names) {
        for (String name : names) {
            try {
                return Class.forName(name, false, cl);
            } catch (Throwable ignored) {
                // 试下一个候选名
            }
        }
        return null;
    }

    private static Class<?> classOrNull(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }
}
