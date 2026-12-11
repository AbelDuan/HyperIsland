package io.github.hyperisland.xposed.utils;

import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;

/**
 * 包加载参数的兼容读取。
 *
 * <p>LSPosed 会在 ``LoadedApk`` 还没挂好 ClassLoader 的时候重入回调 ``onPackageLoaded``：
 * 别的模块在这个回调里调用 ``createPackageContext`` 就会重新构造 LoadedApk，于是所有模块又收到
 * 一次回调，此时 ``getDefaultClassLoader()`` 返回 null。Kotlin 侧读这个属性会插入非空断言直接抛
 * NPE，所以放在 Java 里读，把 null 如实交回调用方判断。</p>
 */
public final class ParamCompat {

    private ParamCompat() {
    }

    /** 返回目标进程的类加载器；尚未就绪时返回 null。 */
    public static ClassLoader defaultClassLoaderOrNull(PackageLoadedParam param) {
        return param == null ? null : param.getDefaultClassLoader();
    }
}
