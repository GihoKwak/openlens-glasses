package io.hyeok.openlens.android.ble

import org.junit.Assert.assertEquals
import org.junit.Test

class DevicePickerOrderTest {
    private fun d(name: String, mac: String, rssi: Int = 0, ours: Boolean = false) =
        ScannedGlass(name, mac, rssi, ours)

    @Test
    fun keepsEveryDeviceWhenManyArePaired() {
        val bonded = (1..15).map { d("Buds $it", "00:00:00:00:00:%02X".format(it)) }
        val glasses = d("Zeta Glasses", "AA:BB:CC:DD:EE:FF")
        val out = orderDevicesForPicker(bonded + glasses, emptyList(), null)
        assertEquals(16, out.size)
        assertEquals(glasses.mac, out.first().mac)
    }

    @Test
    fun serviceAdvertiserBeatsPairedNoise() {
        val bonded = listOf(d("Car", "11:11:11:11:11:11"), d("Watch", "22:22:22:22:22:22"))
        val scanned = listOf(d("", "33:33:33:33:33:33", rssi = -80, ours = true), d("TV", "44:44:44:44:44:44", -40))
        val out = orderDevicesForPicker(bonded, scanned, null)
        assertEquals("33:33:33:33:33:33", out.first().mac)
        assertEquals("44:44:44:44:44:44", out.last().mac)
    }

    @Test
    fun savedDeviceFirstAndMergedCaseInsensitively() {
        val bonded = listOf(d("Car", "11:11:11:11:11:11"), d("Mine", "aa:aa:aa:aa:aa:aa"))
        val scanned = listOf(d("Mine adv", "AA:AA:AA:AA:AA:AA", -50, ours = true), d("Lens X", "55:55:55:55:55:55"))
        val out = orderDevicesForPicker(bonded, scanned, "AA:AA:AA:AA:AA:AA")
        assertEquals(3, out.size)
        assertEquals("Mine", out[0].name)
        assertEquals(true, out[0].advertisesService)
        assertEquals("Lens X", out[1].name)
    }
}
