package app.dac.sync

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import kotlin.concurrent.thread

/**
 * Bluetooth sync without pairing: BLE to find each other, an LE L2CAP channel to talk.
 *
 * Each phone advertises a tiny beacon (manufacturer data, company id 0xFFFF = the
 * Bluetooth SIG's id for testing/private use): "DAC" + its 4-byte instance id + the
 * L2CAP PSM it listens on. Phones scan for that beacon and open an *insecure* L2CAP
 * channel to the advertiser: no pairing dialog. The Rust sync session on top is
 * encrypted and authenticated by the group secret anyway, exactly as over Wi-Fi.
 *
 * Needs Android 10+ (LE L2CAP channels arrived in API 29).
 */
class BluetoothLink(
    private val ctx: Context,
    private val instance: String,
    private val onPeer: (id: String, device: BluetoothDevice, psm: Int) -> Unit,
    private val onIncoming: (link: Watched, address: String?) -> Unit,
) {
    enum class Status { UNSUPPORTED, NO_PERMISSION, OFF, ON }

    private val adapter: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private var server: BluetoothServerSocket? = null
    private var advertising: AdvertiseCallback? = null
    private var scanning: ScanCallback? = null

    fun status(): Status = when {
        Build.VERSION.SDK_INT < 29 || adapter == null -> Status.UNSUPPORTED
        !hasPermissions(ctx) -> Status.NO_PERMISSION
        !adapter.isEnabled -> Status.OFF
        else -> Status.ON
    }

    @SuppressLint("MissingPermission") // checked by status()
    fun start(): Status {
        val s = status()
        if (s != Status.ON || server != null) return s
        val a = adapter!!
        try {
            val ss = a.listenUsingInsecureL2capChannel()
            server = ss
            thread(name = "dac-bt-accept", isDaemon = true) {
                while (true) {
                    val sock = runCatching { ss.accept() }.getOrNull() ?: break
                    onIncoming(watched(sock), runCatching { sock.remoteDevice.address }.getOrNull())
                }
            }
            advertise(a, ss.psm)
            scan(a)
        } catch (e: Exception) {
            Log.w("dac-bt", "bluetooth start failed", e)
            stop()
        }
        return status()
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        runCatching { advertising?.let { adapter?.bluetoothLeAdvertiser?.stopAdvertising(it) } }
        runCatching { scanning?.let { adapter?.bluetoothLeScanner?.stopScan(it) } }
        runCatching { server?.close() }
        advertising = null
        scanning = null
        server = null
    }

    /**
     * Open a channel to a peer found by the scan. Blocking; call off the main thread. Connecting
     * is watched too, so a peer that walked out of range can't hang it.
     */
    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice, psm: Int): Watched {
        val sock = device.createInsecureL2capChannel(psm)
        val w = watched(sock)
        try {
            w.waiting { sock.connect() }
        } catch (e: Exception) {
            w.close()
            throw e
        }
        return w
    }

    private fun watched(sock: BluetoothSocket) = Watched(sock, { sock.inputStream }, { sock.outputStream })

    @SuppressLint("MissingPermission")
    private fun advertise(a: BluetoothAdapter, psm: Int) {
        val adv = a.bluetoothLeAdvertiser ?: return
        val payload = MAGIC + hexBytes(instance) + byteArrayOf((psm shr 8).toByte(), psm.toByte())
        val cb = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) { Log.w("dac-bt", "advertise failed $errorCode") }
        }
        adv.startAdvertising(
            AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true)
                .build(),
            AdvertiseData.Builder().setIncludeDeviceName(false).addManufacturerData(COMPANY, payload).build(),
            cb,
        )
        advertising = cb
    }

    @SuppressLint("MissingPermission")
    private fun scan(a: BluetoothAdapter) {
        val scanner = a.bluetoothLeScanner ?: return
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord?.getManufacturerSpecificData(COMPANY) ?: return
                if (data.size < 9 || !data.copyOfRange(0, 3).contentEquals(MAGIC)) return
                val id = data.copyOfRange(3, 7).joinToString("") { "%02x".format(it) }
                if (id == instance) return
                val psm = ((data[7].toInt() and 0xff) shl 8) or (data[8].toInt() and 0xff)
                onPeer(id, result.device, psm)
            }
        }
        scanner.startScan(
            listOf(ScanFilter.Builder().setManufacturerData(COMPANY, MAGIC, byteArrayOf(-1, -1, -1)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            cb,
        )
        scanning = cb
    }

    companion object {
        private const val COMPANY = 0xFFFF
        private val MAGIC = "DAC".toByteArray()

        /** What to ask for, by Android version. */
        fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        fun hasPermissions(ctx: Context) = permissions().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        private fun hexBytes(hex: String) = ByteArray(4) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}
