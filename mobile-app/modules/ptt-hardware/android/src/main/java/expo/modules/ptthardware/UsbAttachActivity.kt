package expo.modules.ptthardware

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Invisible activity started by Android when a C-Media USB device is plugged in.
 * Choosing "always open Talk to me" for the device grants the app a persistent USB
 * permission, so no permission dialog is needed later.
 */
class UsbAttachActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val launch = packageManager.getLaunchIntentForPackage(packageName)
    if (launch != null) {
      launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
      try {
        startActivity(launch)
      } catch (_: Exception) {
      }
    }
    finish()
  }
}
