package android.os;

/**
 * For the PC tests only: Android's stub reports version 0, and the ADB library picks its TLS setup by
 * version (Android 9+ uses TLS 1.3 like the phone). This copy comes first on the test classpath.
 */
public class Build {
    public static final String MODEL = "test";
    public static class VERSION {
        public static final int SDK_INT = 34;
        public static final String RELEASE = "14";
    }
    public static class VERSION_CODES {
        public static final int KITKAT = 19, LOLLIPOP = 21, M = 23, N = 24, O = 26, P = 28, Q = 29, R = 30, S = 31, TIRAMISU = 33, UPSIDE_DOWN_CAKE = 34;
    }
}
