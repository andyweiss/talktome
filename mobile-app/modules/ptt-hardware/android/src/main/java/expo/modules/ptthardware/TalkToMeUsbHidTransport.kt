package expo.modules.ptthardware

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException
import android.os.Build
import android.os.Handler
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * USB HID transport for C-Media CM108/CM119 sound cards with buttons.
 *
 * Claims only the HID interface (force = true detaches the kernel HID driver, so Android no
 * longer handles Vol+/Vol-/Mute itself). The audio interfaces stay with the system.
 *
 * HID input report, byte 0 (measured on a CM108 card):
 *   bit0 0x01 Vol+          press = 01, release = 00 (real hold)
 *   bit1 0x02 Vol-          press = 02, release = 00 (real hold)
 *   bit2 0x04 Playback mute pulse only (no release report)
 *   bit3 0x08 Record mute   pulse only (no release report)
 */
class TalkToMeUsbHidTransport(
  private val context: Context,
  private val handler: Handler,
  private val listener: Listener,
) {
  interface Listener {
    fun onHidButton(deviceId: String, name: String, button: String, pressed: Boolean, raw: String)
    fun onHidStateChanged()
    fun onHidDisconnected(deviceId: String, heldButtons: Set<String>)
    fun onDiagnostic(message: String)
  }

  private class Link(
    val device: UsbDevice,
    var connection: UsbDeviceConnection? = null,
    var intf: UsbInterface? = null,
    var endpoint: UsbEndpoint? = null,
    var thread: Thread? = null,
    var status: String = "connecting",
    var message: String? = null,
    var lastMask: Int = 0,
    val held: MutableSet<String> = mutableSetOf(),
  )

  private val links = mutableMapOf<String, Link>()
  private val running = AtomicBoolean(false)
  private var receiverRegistered = false

  private val permissionReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      if (intent?.action != ACTION_HID_PERMISSION) {
        return
      }
      val device = intent.device() ?: return
      val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
      listener.onDiagnostic("USB HID permission result for ${device.deviceName}: granted=$granted")
      if (granted) {
        open(device)
      } else {
        listener.onDiagnostic("USB HID permission denied for ${device.deviceName}.")
      }
    }
  }

  private val attachReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) {
        return
      }
      val device = intent.device() ?: return
      if (isCm108(device)) {
        listener.onDiagnostic("USB attached: ${displayName(device)}.")
        requestOrOpen(device)
      }
    }
  }

  private val detachReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      if (intent?.action != UsbManager.ACTION_USB_DEVICE_DETACHED) {
        return
      }
      val device = intent.device() ?: return
      close(usbId(device), emitRelease = true)
    }
  }

  fun snapshot(): List<Map<String, Any?>> {
    return links.values.map { link ->
      val payload = mutableMapOf<String, Any?>(
        "id" to usbId(link.device),
        "kind" to "usb",
        "name" to displayName(link.device),
        "status" to link.status,
      )
      link.message?.let { payload["message"] = it }
      payload
    }
  }

  fun start() {
    if (running.getAndSet(true)) {
      scan()
      return
    }
    registerReceivers()
    scan()
  }

  fun stop() {
    running.set(false)
    for (id in links.keys.toList()) {
      close(id, emitRelease = true)
    }
    unregisterReceivers()
  }

  fun owns(id: String): Boolean {
    if (links.containsKey(id)) {
      return true
    }
    val manager = usbManager() ?: return false
    return manager.deviceList.values.any { isCm108(it) && (usbId(it) == id || it.deviceName == id) }
  }

  fun connect(id: String) {
    running.set(true)
    registerReceivers()
    val manager = usbManager() ?: return
    val match = manager.deviceList.values.firstOrNull { isCm108(it) && (usbId(it) == id || it.deviceName == id) }
    if (match == null) {
      listener.onDiagnostic("USB HID device $id is not attached.")
      return
    }
    requestOrOpen(match)
  }

  fun disconnect(id: String?) {
    if (id.isNullOrBlank()) {
      for (item in links.keys.toList()) {
        close(item, emitRelease = true)
      }
      return
    }
    close(id, emitRelease = true)
  }

  private fun scan() {
    val manager = usbManager() ?: return
    for (device in manager.deviceList.values) {
      if (isCm108(device) && hidInterface(device) != null) {
        requestOrOpen(device)
      }
    }
  }

  private fun requestOrOpen(device: UsbDevice) {
    val manager = usbManager() ?: return
    if (manager.hasPermission(device)) {
      listener.onDiagnostic("USB permission already granted for ${displayName(device)}.")
      open(device)
      return
    }
    val flags = if (Build.VERSION.SDK_INT >= 31) {
      PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    } else {
      PendingIntent.FLAG_UPDATE_CURRENT
    }
    val pending = PendingIntent.getBroadcast(
      context,
      device.deviceId,
      Intent(ACTION_HID_PERMISSION).setPackage(context.packageName),
      flags,
    )
    try {
      manager.requestPermission(device, pending)
      listener.onDiagnostic("Requesting USB permission for ${displayName(device)}.")
    } catch (error: Exception) {
      listener.onDiagnostic("USB permission request failed: ${error.message}")
    }
  }

  private fun open(device: UsbDevice) {
    if (links[usbId(device)]?.status == "connected") {
      return
    }
    val manager = usbManager() ?: return
    val found = hidInterface(device)
    if (found == null) {
      listener.onDiagnostic("USB ${displayName(device)} has no HID interrupt-IN interface.")
      return
    }
    val connection = try {
      manager.openDevice(device)
    } catch (error: Exception) {
      listener.onDiagnostic("USB open failed: ${error.message}")
      return
    }
    if (connection == null) {
      listener.onDiagnostic("USB openDevice returned null for ${displayName(device)}.")
      return
    }
    // force = true detaches the kernel HID driver so Android stops handling volume/mute itself.
    if (!connection.claimInterface(found.first, true)) {
      connection.close()
      listener.onDiagnostic("USB could not claim HID interface on ${displayName(device)}.")
      return
    }
    val link = Link(device = device, connection = connection, intf = found.first, endpoint = found.second)
    link.status = "connected"
    links[usbId(device)] = link
    listener.onHidStateChanged()
    listener.onDiagnostic("USB HID connected to ${displayName(device)} (iface ${found.first.id}, claimed with force).")
    val thread = Thread({ readLoop(link) }, "talktome-usbhid-${device.deviceId}")
    link.thread = thread
    thread.start()
  }

  private fun readLoop(link: Link) {
    val connection = link.connection ?: return
    val endpoint = link.endpoint ?: return
    val buffer = ByteArray(endpoint.maxPacketSize.coerceAtLeast(8))
    var failures = 0
    var reports = 0
    var exitReason = "stopped"
    handler.post {
      listener.onDiagnostic(
        "HID read loop start: iface=${link.intf?.id} ep=0x${"%02x".format(endpoint.address)} " +
          "maxPacket=${endpoint.maxPacketSize} interval=${endpoint.interval}",
      )
    }
    // Preferred: keep one interrupt URB queued permanently (no gaps between reads).
    val asyncResult = readAsync(link, connection, endpoint)
    if (asyncResult != null) {
      reports = asyncResult.first
      exitReason = asyncResult.second
      handler.post {
        listener.onDiagnostic("HID read loop ended: $exitReason (running=${running.get()})")
        close(usbId(link.device), emitRelease = true)
      }
      return
    }
    handler.post { listener.onDiagnostic("HID: UsbRequest unavailable, using bulkTransfer polling.") }
    while (running.get() && !Thread.currentThread().isInterrupted) {
      val count = try {
        connection.bulkTransfer(endpoint, buffer, buffer.size, 200)
      } catch (error: Exception) {
        exitReason = "exception ${error.message}"
        break
      }
      if (count < 0) {
        // Timeout on an idle interrupt endpoint is also reported as -1. A removed device
        // is detected by the detach receiver; bail out after a long run of failures.
        failures++
        if (failures == 1 && reports == 0) {
          handler.post { listener.onDiagnostic("HID read: waiting for a button press (timeouts are normal).") }
        }
        if (failures > 50 && !deviceStillAttached(link.device)) {
          exitReason = "device gone"
          break
        }
        continue
      }
      failures = 0
      if (count == 0) {
        continue
      }
      reports++
      val mask = buffer[0].toInt() and 0x0F
      val hex = buffer0Hex(buffer, count)
      handler.post {
        listener.onDiagnostic("HID report #$reports: $hex (mask=0x%02x)".format(mask))
        handleReport(link, mask, hex)
      }
    }
    handler.post {
      listener.onDiagnostic("HID read loop ended: $exitReason (running=${running.get()})")
      close(usbId(link.device), emitRelease = true)
    }
  }

  /** Returns (reportCount, exitReason), or null when UsbRequest cannot be set up. */
  private fun readAsync(
    link: Link,
    connection: UsbDeviceConnection,
    endpoint: UsbEndpoint,
  ): Pair<Int, String>? {
    val request = UsbRequest()
    if (!request.initialize(connection, endpoint)) {
      return null
    }
    val size = endpoint.maxPacketSize.coerceAtLeast(4)
    val buffer = ByteBuffer.allocate(size)
    var reports = 0
    var announcedWaiting = false
    fun queue(): Boolean {
      buffer.clear()
      return if (Build.VERSION.SDK_INT >= 26) request.queue(buffer) else request.queue(buffer, size)
    }
    try {
      if (!queue()) {
        return null
      }
      while (running.get() && !Thread.currentThread().isInterrupted) {
        val finished = try {
          if (Build.VERSION.SDK_INT >= 26) connection.requestWait(1_000) else connection.requestWait()
        } catch (_: TimeoutException) {
          if (!announcedWaiting && reports == 0) {
            announcedWaiting = true
            handler.post { listener.onDiagnostic("HID read (async): waiting for a button press.") }
          }
          if (!deviceStillAttached(link.device)) {
            return reports to "device gone"
          }
          continue
        } catch (error: Exception) {
          return reports to "requestWait exception ${error.message}"
        }
        if (finished == null) {
          return reports to "requestWait returned null"
        }
        if (finished !== request) {
          continue
        }
        reports++
        val bytes = buffer.array().copyOf(size)
        val mask = bytes[0].toInt() and 0x0F
        val hex = buffer0Hex(bytes, size)
        handler.post {
          listener.onDiagnostic("HID report #$reports: $hex (mask=0x%02x)".format(mask))
          handleReport(link, mask, hex)
        }
        if (!queue()) {
          return reports to "re-queue failed"
        }
      }
      return reports to "stopped"
    } finally {
      try {
        request.cancel()
        request.close()
      } catch (_: Exception) {
      }
    }
  }

  private fun handleReport(link: Link, mask: Int, raw: String) {
    if (links[usbId(link.device)] !== link) {
      return
    }
    val id = usbId(link.device)
    val name = displayName(link.device)
    val previous = link.lastMask
    link.lastMask = mask and (BIT_VOL_UP or BIT_VOL_DOWN)
    emitHold(link, id, name, previous, mask, BIT_VOL_UP, BUTTON_VOL_UP, raw)
    emitHold(link, id, name, previous, mask, BIT_VOL_DOWN, BUTTON_VOL_DOWN, raw)
    if (mask and BIT_PLAYBACK_MUTE != 0) {
      pulse(id, name, BUTTON_PLAYBACK_MUTE, raw)
    }
    if (mask and BIT_RECORD_MUTE != 0) {
      pulse(id, name, BUTTON_RECORD_MUTE, raw)
    }
  }

  private fun emitHold(link: Link, id: String, name: String, previous: Int, mask: Int, bit: Int, button: String, raw: String) {
    val was = previous and bit != 0
    val now = mask and bit != 0
    if (was == now) {
      return
    }
    if (now) {
      link.held.add(button)
    } else {
      link.held.remove(button)
    }
    listener.onHidButton(id, name, button, now, raw)
  }

  private fun pulse(id: String, name: String, button: String, raw: String) {
    listener.onHidButton(id, name, button, true, raw)
    handler.postDelayed({ listener.onHidButton(id, name, button, false, raw) }, PULSE_MS)
  }

  private fun close(id: String, emitRelease: Boolean) {
    val link = links.remove(id) ?: return
    try {
      link.intf?.let { link.connection?.releaseInterface(it) }
      link.connection?.close()
    } catch (_: Exception) {
    }
    link.thread?.interrupt()
    listener.onHidStateChanged()
    if (emitRelease) {
      listener.onHidDisconnected(id, link.held.toSet())
    }
    listener.onDiagnostic("USB HID device disconnected.")
  }

  private fun hidInterface(device: UsbDevice): Pair<UsbInterface, UsbEndpoint>? {
    for (index in 0 until device.interfaceCount) {
      val intf = device.getInterface(index)
      if (intf.interfaceClass != UsbConstants.USB_CLASS_HID) {
        continue
      }
      for (endpointIndex in 0 until intf.endpointCount) {
        val endpoint = intf.getEndpoint(endpointIndex)
        if (
          endpoint.direction == UsbConstants.USB_DIR_IN &&
          endpoint.type == UsbConstants.USB_ENDPOINT_XFER_INT
        ) {
          return intf to endpoint
        }
      }
    }
    return null
  }

  private fun isCm108(device: UsbDevice): Boolean = device.vendorId == VENDOR_CMEDIA

  private fun deviceStillAttached(device: UsbDevice): Boolean {
    val manager = usbManager() ?: return false
    return manager.deviceList.values.any { it.deviceId == device.deviceId }
  }

  private fun buffer0Hex(buffer: ByteArray, count: Int): String {
    return buildString {
      for (i in 0 until count.coerceAtMost(8)) {
        if (i > 0) append(' ')
        append("%02x".format(buffer[i].toInt() and 0xff))
      }
    }
  }

  private fun registerReceivers() {
    if (receiverRegistered) {
      return
    }
    ContextCompat.registerReceiver(
      context,
      permissionReceiver,
      IntentFilter(ACTION_HID_PERMISSION),
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    ContextCompat.registerReceiver(
      context,
      attachReceiver,
      IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED),
      ContextCompat.RECEIVER_EXPORTED,
    )
    ContextCompat.registerReceiver(
      context,
      detachReceiver,
      IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED),
      ContextCompat.RECEIVER_EXPORTED,
    )
    receiverRegistered = true
  }

  private fun unregisterReceivers() {
    if (!receiverRegistered) {
      return
    }
    try {
      context.unregisterReceiver(permissionReceiver)
    } catch (_: Exception) {
    }
    try {
      context.unregisterReceiver(attachReceiver)
    } catch (_: Exception) {
    }
    try {
      context.unregisterReceiver(detachReceiver)
    } catch (_: Exception) {
    }
    receiverRegistered = false
  }

  private fun usbManager(): UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager

  private fun displayName(device: UsbDevice): String {
    val product = if (Build.VERSION.SDK_INT >= 21) device.productName?.trim() else null
    return product?.takeIf { it.isNotEmpty() } ?: device.deviceName
  }

  private fun Intent.device(): UsbDevice? {
    return if (Build.VERSION.SDK_INT >= 33) {
      getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
    } else {
      @Suppress("DEPRECATION")
      getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }
  }

  companion object {
    const val ACTION_HID_PERMISSION = "expo.modules.ptthardware.USB_HID_PERMISSION"
    const val VENDOR_CMEDIA = 0x0D8C
    const val BIT_VOL_UP = 0x01
    const val BIT_VOL_DOWN = 0x02
    const val BIT_PLAYBACK_MUTE = 0x04
    const val BIT_RECORD_MUTE = 0x08
    const val BUTTON_VOL_UP = "ptt"
    const val BUTTON_VOL_DOWN = "ptt2"
    const val BUTTON_PLAYBACK_MUTE = "channelUp"
    const val BUTTON_RECORD_MUTE = "channelDown"
    const val PULSE_MS = 60L

    fun usbId(device: UsbDevice): String = "usb:${device.vendorId}:${device.productId}:${device.deviceName}"
  }
}
