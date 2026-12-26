# Entry point launched by app_process from the installed application classpath.
-keep class com.shilapi.xcertplay.hud.BydAmbientLightTool {
    public static void main(java.lang.String[]);
}
-keep class com.shilapi.xcertplay.hud.BydCallPopupTool {
    public static void main(java.lang.String[]);
}
-keep class com.shilapi.xcertplay.transport.IphoneUsbGrantTool {
    public static void main(java.lang.String[]);
}

# JNI resolves these by fully qualified name, including the exception constructor.
-keep class com.shilapi.xcertplay.transport.LinuxI2cNative { *; }
-keep class com.shilapi.xcertplay.transport.LinuxI2cNativeException { *; }
