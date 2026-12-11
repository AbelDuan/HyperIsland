package com.android.systemui.faceisland;

import android.animation.Animator;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** 代理人脸 Lottie 监听器，保留原回调并观察播放结束原因。 */
public final class FaceIslandLottieListener implements Animator.AnimatorListener {
    private static final WeakHashMap<Animator.AnimatorListener, FaceIslandLottieListener> WRAPPERS =
            new WeakHashMap<Animator.AnimatorListener, FaceIslandLottieListener>();

    private final WeakReference<Object> view;
    private final Animator.AnimatorListener delegate;
    private boolean cancelled;

    private FaceIslandLottieListener(Object view, Animator.AnimatorListener delegate) {
        this.view = new WeakReference<Object>(view);
        this.delegate = delegate;
    }

    /** 仅为已识别人脸资源的 Lottie 视图创建代理。 */
    public static Object wrap(Object view, Object listener) {
        if (!(listener instanceof Animator.AnimatorListener)
                || !FaceIslandRuntimeTrace.isFaceLottieView(view)) return listener;
        if (listener instanceof FaceIslandLottieListener) return listener;
        Animator.AnimatorListener original = (Animator.AnimatorListener) listener;
        synchronized (WRAPPERS) {
            FaceIslandLottieListener wrapper = WRAPPERS.get(original);
            if (wrapper == null) {
                wrapper = new FaceIslandLottieListener(view, original);
                WRAPPERS.put(original, wrapper);
            }
            return wrapper;
        }
    }

    /** 移除监听器时还原同一个代理对象，避免原版 remove 失效。 */
    public static Object unwrap(Object listener) {
        if (!(listener instanceof Animator.AnimatorListener)
                || listener instanceof FaceIslandLottieListener) return listener;
        synchronized (WRAPPERS) {
            FaceIslandLottieListener wrapper = WRAPPERS.get(listener);
            return wrapper == null ? listener : wrapper;
        }
    }

    @Override
    public void onAnimationStart(Animator animation) {
        cancelled = false;
        delegate.onAnimationStart(animation);
    }

    @Override
    public void onAnimationEnd(Animator animation) {
        Object target = view.get();
        try {
            delegate.onAnimationEnd(animation);
        } finally {
            FaceIslandRuntimeTrace.lottieEnd(target, cancelled);
            if (!cancelled) FaceIslandHooks.onNativeLottieFinished(target);
        }
    }

    @Override
    public void onAnimationCancel(Animator animation) {
        cancelled = true;
        try {
            delegate.onAnimationCancel(animation);
        } finally {
            FaceIslandRuntimeTrace.lottieEnd(view.get(), true);
        }
    }

    @Override
    public void onAnimationRepeat(Animator animation) {
        delegate.onAnimationRepeat(animation);
    }
}
