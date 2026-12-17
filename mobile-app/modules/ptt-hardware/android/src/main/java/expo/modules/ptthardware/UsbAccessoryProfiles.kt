package expo.modules.ptthardware

/**
 * Known USB accessories whose HID buttons Talk to me understands.
 *
 * A device is only ever touched (permission request, interface claim) when it matches a
 * profile here. Everything else on the USB port is left alone.
 *
 * To support another accessory, add a [Profile]. Matching is by vendor id and an optional
 * product id; serial numbers are deliberately not used, so several headsets of the same
 * type behave as one accessory.
 */
object UsbAccessoryProfiles {
  /** One bit of HID input report byte 0. [pulse] buttons only send a press, no release. */
  data class ButtonBit(val mask: Int, val button: String, val pulse: Boolean)

  data class Profile(
    val id: String,
    val name: String,
    val vendorId: Int,
    /** null = any product of the vendor. */
    val productId: Int?,
    val buttons: List<ButtonBit>,
    /** CM108 GPIO bitmask (GPIO n = bit n-1) driving the tally LED, 0 = none. */
    val ledGpioMask: Int,
  ) {
    val reportMask: Int = buttons.fold(0) { acc, item -> acc or item.mask }
    val holdMask: Int = buttons.filter { !it.pulse }.fold(0) { acc, item -> acc or item.mask }
  }

  /**
   * Default layout of the Talk to me USB headset print (and C-Media CM108 sound cards):
   * 1 PTT, 2 second PTT (target configurable), 3 channel +, 4 channel -.
   * CM108 report bit0 = Vol+, bit1 = Vol-, bit2 = playback mute, bit3 = record mute.
   */
  val CM108_HEADSET = Profile(
    id = "cmedia-cm108",
    name = "C-Media CM108 headset",
    vendorId = 0x0D8C,
    productId = null,
    buttons = listOf(
      ButtonBit(0x01, "ptt", pulse = false),
      ButtonBit(0x02, "ptt2", pulse = false),
      ButtonBit(0x04, "channelUp", pulse = true),
      ButtonBit(0x08, "channelDown", pulse = true),
    ),
    ledGpioMask = 0x04, // GPIO3, the pin Hamlib/Dire Wolf use as well
  )

  val all: List<Profile> = listOf(CM108_HEADSET)

  fun forDevice(vendorId: Int, productId: Int): Profile? =
    all.firstOrNull { it.vendorId == vendorId && (it.productId == null || it.productId == productId) }

  /** Stable accessory id: no serial number and no bus path, so it survives re-plugging. */
  fun accessoryId(vendorId: Int, productId: Int): String = "usb:$vendorId:$productId"

  /** Parses "usb:<vendor>:<product>" (exactly two numbers); null for any other id. */
  fun parseAccessoryId(id: String): Pair<Int, Int>? {
    val parts = id.split(":")
    if (parts.size != 3 || parts[0] != "usb") {
      return null
    }
    val vendor = parts[1].toIntOrNull() ?: return null
    val product = parts[2].toIntOrNull() ?: return null
    return vendor to product
  }
}
