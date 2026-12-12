# kotlinx.serialization classes (Agent, navigation keys, Hermes models) keep
# their generated serializers through the library's own consumer rules.

# commonmark looks up nothing reflectively; its optional extensions are
# referenced directly. Nothing to keep.

# Release builds log nothing: no message, URL or key can reach logcat.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static boolean isLoggable(java.lang.String, int);
}
