package com.likhon.brokenphone.ble

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import com.likhon.brokenphone.protocol.ProtocolConstants
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class BleBeaconInfo(
    val pcEnabled: Boolean,
    val micNeeded: Boolean,
    val hasTailscale: Boolean,
    val lanIp: String,
    val udpPort: Int,
    val rssi: Int,
    val seenAtMs: Long = System.currentTimeMillis()
)

object BleBeaconParser {
    fun parse(result: ScanResult): BleBeaconInfo? {
        val mfg = result.scanRecord?.getManufacturerSpecificData(ProtocolConstants.BLE_COMPANY_ID)
            ?: return null
        if (mfg.size < 15) return null
        if (mfg[0] != 'B'.code.toByte() || mfg[1] != 'P'.code.toByte() ||
            mfg[2] != 'H'.code.toByte() || mfg[3] != 'N'.code.toByte()
        ) return null
        if (mfg[4] != ProtocolConstants.VERSION) return null

        val flags = mfg[5].toInt() and 0xFF
        val pcEnabled = (flags and 0x01) != 0
        val micNeeded = (flags and 0x02) != 0
        val hasTailscale = (flags and 0x04) != 0

        val ip = "${mfg[6].toInt() and 0xFF}.${mfg[7].toInt() and 0xFF}.${mfg[8].toInt() and 0xFF}.${mfg[9].toInt() and 0xFF}"
        val lanIp = if (ip == "0.0.0.0") "" else ip
        val port = ByteBuffer.wrap(mfg, 10, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF

        return BleBeaconInfo(
            pcEnabled = pcEnabled,
            micNeeded = micNeeded,
            hasTailscale = hasTailscale,
            lanIp = lanIp,
            udpPort = if (port > 0) port else ProtocolConstants.DEFAULT_UDP_PORT,
            rssi = result.rssi
        )
    }
}

/**
 * Registers a hardware-offloaded PendingIntent BLE ScanFilter matching BrokenPhone's "BPHN" beacon.
 * Consumes virtually 0% CPU while you are out at university; wakes BrokenPhoneService immediately
 * when you walk back into your room near your awake laptop — even if your phone is offline.
 */
object BleBeaconScanner {
    const val ACTION_BLE_BEACON_FOUND = "com.likhon.brokenphone.ACTION_BLE_BEACON_FOUND"

    @SuppressLint("MissingPermission")
    fun startPassiveScan(context: Context): Boolean {
        return try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
            val adapter = bm.adapter ?: return false
            if (!adapter.isEnabled) return false
            val scanner = adapter.bluetoothLeScanner ?: return false

            val filter = ScanFilter.Builder()
                .setManufacturerData(
                    ProtocolConstants.BLE_COMPANY_ID,
                    byteArrayOf('B'.code.toByte(), 'P'.code.toByte(), 'H'.code.toByte(), 'N'.code.toByte()),
                    byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
                )
                .build()

            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
                .setReportDelay(0)
                .build()

            scanner.startScan(listOf(filter), settings, buildPendingIntent(context))
            true
        } catch (_: Throwable) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopPassiveScan(context: Context) {
        try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
            val scanner = bm.adapter?.bluetoothLeScanner ?: return
            scanner.stopScan(buildPendingIntent(context))
        } catch (_: Throwable) {
        }
    }

    private fun buildPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context.applicationContext, BleScanReceiver::class.java).apply {
            action = ACTION_BLE_BEACON_FOUND
        }
        return PendingIntent.getBroadcast(
            context.applicationContext,
            4871,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
    }
}
