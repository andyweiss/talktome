# TalkToMeForegroundService (foreground-service module) reaches this class only by reflection,
# so the modules stay independent. Without this rule R8 removes or renames it in release builds
# and hardware PTT receivers never move onto the foreground service.
-keep class expo.modules.ptthardware.PttHardwareHost {
  public static void attachService(android.app.Service);
  public static void detachService(android.app.Service);
}
