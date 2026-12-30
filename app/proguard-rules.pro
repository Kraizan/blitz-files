# Keep NativeCore and all its methods
-keep class app.blitzfiles.NativeCore {
    <methods>;
}
-keep class app.blitzfiles.NativeOps {
    <methods>;
}

-keep class app.blitzfiles.view.text.NativeText {
    <methods>;
}
-keep class app.blitzfiles.search.NativeSearch {
    <methods>;
}

# Shorter class names, and no run-time null checks in Kotlin code. Keeps the APK under 2 MB.
-repackageclasses
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    static void checkNotNull(java.lang.Object);
    static void checkNotNull(java.lang.Object, java.lang.String);
    static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    static void checkNotNullParameter(java.lang.Object, java.lang.String);
    static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
}
