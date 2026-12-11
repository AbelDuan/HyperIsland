package android.hardware.face;

/** 只供模块编译使用的系统隐藏类签名，不会进入最终 APK。 */
public final class FaceManager {
    public static class AuthenticationResult {
    }

    public static abstract class AuthenticationCallback {
        public void onAuthenticationAcquired(int code) {
        }

        public void onAuthenticationError(int code, CharSequence text) {
        }

        public void onAuthenticationFailed() {
        }

        public void onAuthenticationHelp(int code, CharSequence text) {
        }

        public void onAuthenticationSucceeded(AuthenticationResult result) {
        }
    }
}
