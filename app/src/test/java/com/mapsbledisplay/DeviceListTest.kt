package com.mapsbledisplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceListTest {

    private val auto = SavedDevice("AA:BB:CC:DD:3F:2A", "Rad", ConnectMode.AUTO, 10)
    private val newer = SavedDevice("AA:BB:CC:DD:91:C7", "", ConnectMode.AUTO, 20)
    private val manual = SavedDevice("AA:BB:CC:DD:00:01", "Auto", ConnectMode.MANUAL, 30)
    private val never = SavedDevice("AA:BB:CC:DD:00:02", "", ConnectMode.NEVER, 40)
    private val all = listOf(auto, newer, manual, never)

    @Test fun savedAndReadBackUnchanged() =
        assertEquals(all, DeviceList.decode(DeviceList.encode(all)))

    @Test fun emptyAndBrokenTextGiveNoDevices() {
        assertEquals(emptyList<SavedDevice>(), DeviceList.decode(""))
        assertEquals(emptyList<SavedDevice>(), DeviceList.decode("Unsinn"))
    }

    @Test fun unknownModeDoesNotConnectByItself() =
        assertEquals(ConnectMode.MANUAL, DeviceList.decode("AA\tX\t0\t")[0].mode)

    @Test fun automaticOnlyAutoDevicesLastUsedFirst() =
        assertEquals(listOf(newer.address, auto.address), DeviceList.allowed(all, byUser = false))

    @Test fun userMayAlsoConnectManualButNeverNever() =
        assertEquals(
            listOf(manual.address, newer.address, auto.address),
            DeviceList.allowed(all, byUser = true)
        )

    @Test fun unknownDeviceIsNeverPicked() =
        assertNull(DeviceList.pick(all, listOf("11:22:33:44:55:66", never.address), true))

    @Test fun picksLastUsedOfVisibleOnes() =
        assertEquals(
            newer.address,
            DeviceList.pick(all, listOf(auto.address, newer.address.lowercase()), false)
        )

    @Test fun shortIdIsEndOfAddress() = assertEquals("3F2A", DeviceList.shortId(auto.address))
}
