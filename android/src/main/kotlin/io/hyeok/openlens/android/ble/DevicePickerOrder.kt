package io.hyeok.openlens.android.ble

private val GLASSES_NAME_HINTS = listOf("glass", "lens", "안경")

/**
 * Merges bonded and scanned devices into one picker list, glasses first:
 * the saved device, then anything advertising the OpenLens service, then names that look like
 * glasses, then other paired devices by name, then other scan results by signal strength.
 * Nothing is dropped: a phone with many paired devices must still be able to reach the glasses.
 */
fun orderDevicesForPicker(
    bonded: List<ScannedGlass>,
    scanned: List<ScannedGlass>,
    savedMac: String?,
): List<ScannedGlass> {
    val scannedByMac = scanned.associateBy { it.mac.uppercase() }
    val bondedMacs = bonded.map { it.mac.uppercase() }.toSet()
    // A bonded device seen in the scan keeps its bonded name but gains the scan's flags and RSSI.
    val merged = LinkedHashMap<String, ScannedGlass>()
    for (b in bonded) {
        val key = b.mac.uppercase()
        val s = scannedByMac[key]
        merged[key] = if (s == null) b else b.copy(
            name = b.name.ifBlank { s.name },
            rssi = s.rssi,
            advertisesService = s.advertisesService,
        )
    }
    for (s in scanned) merged.putIfAbsent(s.mac.uppercase(), s)

    val saved = savedMac?.uppercase().orEmpty()
    fun rank(d: ScannedGlass): Int {
        val key = d.mac.uppercase()
        val name = d.name.lowercase()
        return when {
            saved.isNotEmpty() && key == saved -> 0
            d.advertisesService -> 1
            GLASSES_NAME_HINTS.any { it in name } -> 2
            key in bondedMacs -> 3
            else -> 4
        }
    }
    return merged.values.sortedWith(
        compareBy<ScannedGlass> { rank(it) }
            .thenByDescending { if (it.mac.uppercase() in bondedMacs) 0 else it.rssi }
            .thenBy { it.name.lowercase() },
    )
}
