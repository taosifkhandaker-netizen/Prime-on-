package com.usbtracker.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.hardware.usb.UsbDevice
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Date
import java.util.Locale
import java.security.MessageDigest

data class UsbSnapshot(
    val key: String,
    val label: String,
    val vendorId: Int,
    val productId: Int,
    val deviceClass: Int,
    val devicePath: String
)

data class UsbSession(
    val id: Long,
    val key: String,
    val label: String,
    val vendorId: Int,
    val productId: Int,
    val deviceClass: Int,
    val connectedAt: Long,
    val disconnectedAt: Long?,
    val estimatedDisconnect: Boolean,
    val note: String
)

data class UsbStats(
    val today: Int,
    val week: Int,
    val month: Int,
    val lifetime: Int,
    val uniqueModels: Int,
    val currentlyConnected: Int
)

data class DeviceSummary(
    /** Identity key for one observed USB device (serial when exposed, otherwise USB port/path). */
    val deviceKey: String,
    val label: String,
    val vendorId: Int,
    val productId: Int,
    val today: Int,
    val week: Int,
    val month: Int,
    val lifetime: Int,
    val currentlyConnected: Int
)

data class DeviceDurationStats(
    val todayMillis: Long,
    val monthMillis: Long,
    val lifetimeMillis: Long,
    val currentlyConnected: Boolean
)

data class PowerSession(
    val id: Long,
    val sourceType: String,
    val connectedAt: Long,
    val disconnectedAt: Long?,
    val estimated: Boolean,
    val note: String
)

data class PowerStats(
    val today: Int,
    val week: Int,
    val month: Int,
    val lifetime: Int,
    val usb: Int,
    val ac: Int,
    val wireless: Int,
    val other: Int,
    val currentlyConnected: Boolean
)

data class PowerHistoryClearPreview(
    val sessions: Int,
    val boundarySessions: Int
)

object UsbDeviceInfo {
    fun from(device: UsbDevice): UsbSnapshot {
        val path = device.deviceName ?: "usb-device"
        val vid = device.vendorId
        val pid = device.productId
        val label = try {
            device.productName?.takeIf { it.isNotBlank() }
        } catch (_: SecurityException) {
            null
        } ?: classLabel(effectiveClass(device))

        // Android may expose the hardware serial only after USB permission is granted.
        // Use it when available; otherwise identify this observed device by its current
        // USB bus path plus VID/PID. The path fallback is not guaranteed to survive
        // re-enumeration, so the UI explicitly identifies that limitation.
        val serial = try { device.serialNumber?.trim()?.takeIf { it.isNotEmpty() } }
            catch (_: SecurityException) { null }
        val identityKey = if (serial != null) {
            "serial|$vid|$pid|${serialFingerprint(serial)}"
        } else {
            // Keep the pre-v1.8.15 fallback key format so already-open sessions
            // remain continuous across an in-place app update.
            "$path|$vid|$pid"
        }

        return UsbSnapshot(
            key = identityKey,
            label = label,
            vendorId = vid,
            productId = pid,
            deviceClass = effectiveClass(device),
            devicePath = path
        )
    }

    private fun serialFingerprint(serial: String): String = MessageDigest.getInstance("SHA-256")
        .digest(serial.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(Locale.US, byte.toInt() and 0xff) }

    private fun effectiveClass(device: UsbDevice): Int {
        if (device.deviceClass != 0) return device.deviceClass
        for (i in 0 until device.interfaceCount) {
            val c = device.getInterface(i).interfaceClass
            if (c != 0) return c
        }
        return 0
    }

    fun classLabel(value: Int): String = when (value) {
        1 -> "USB audio device"
        2 -> "Communications device"
        3 -> "Keyboard / mouse / HID"
        6 -> "Imaging device"
        7 -> "Printer"
        8 -> "USB storage"
        9 -> "USB hub"
        10 -> "CDC data device"
        11 -> "Smart-card device"
        14 -> "USB video device"
        255 -> "Vendor-specific device"
        else -> "USB device"
    }
}

class UsbDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        createUsbSessionsTable(db)
        createPowerSessionsTable(db)
    }

    private fun createUsbSessionsTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                device_key TEXT NOT NULL,
                label TEXT NOT NULL,
                vendor_id INTEGER NOT NULL,
                product_id INTEGER NOT NULL,
                device_class INTEGER NOT NULL,
                connected_at INTEGER NOT NULL,
                disconnected_at INTEGER,
                estimated_disconnect INTEGER NOT NULL DEFAULT 0,
                note TEXT NOT NULL DEFAULT ''
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_connected_at ON sessions(connected_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_device_key ON sessions(device_key)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_model ON sessions(vendor_id, product_id, connected_at)")
    }

    private fun createPowerSessionsTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS power_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source_type TEXT NOT NULL,
                connected_at INTEGER NOT NULL,
                disconnected_at INTEGER,
                estimated INTEGER NOT NULL DEFAULT 0,
                note TEXT NOT NULL DEFAULT ''
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_power_connected_at ON power_sessions(connected_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Additive migration: preserve all existing USB history from v1.
        if (oldVersion < 2) createPowerSessionsTable(db)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_model ON sessions(vendor_id, product_id, connected_at)")
    }

    @Synchronized
    fun syncDevices(present: Collection<UsbSnapshot>, timestamp: Long, firstScanAfterStart: Boolean) {
        val presentByKey = present.associateBy { it.key }
        val open = getOpenSessions()
        val presentKeys = presentByKey.keys

        for (session in open) {
            if (session.key !in presentKeys) {
                closeSession(session.key, timestamp, estimated = firstScanAfterStart,
                    note = if (firstScanAfterStart) "Unplug time estimated after monitoring interruption" else "")
            }
        }

        val stillOpen = getOpenSessions().map { it.key }.toHashSet()
        for (snapshot in presentByKey.values) {
            if (snapshot.key !in stillOpen) {
                insertConnection(snapshot, timestamp,
                    if (firstScanAfterStart) "Detected when monitoring started; plug-in may have occurred earlier" else "")
            }
        }
    }

    @Synchronized
    private fun insertConnection(snapshot: UsbSnapshot, timestamp: Long, note: String) {
        val values = ContentValues().apply {
            put("device_key", snapshot.key)
            put("label", snapshot.label)
            put("vendor_id", snapshot.vendorId)
            put("product_id", snapshot.productId)
            put("device_class", snapshot.deviceClass)
            put("connected_at", timestamp)
            putNull("disconnected_at")
            put("estimated_disconnect", 0)
            put("note", note)
        }
        check(writableDatabase.insertOrThrow("sessions", null, values) > 0L) {
            "Could not persist USB connection session"
        }
    }

    @Synchronized
    private fun closeSession(key: String, timestamp: Long, estimated: Boolean, note: String) {
        val values = ContentValues().apply {
            put("disconnected_at", timestamp)
            put("estimated_disconnect", if (estimated) 1 else 0)
            if (note.isNotBlank()) put("note", note)
        }
        writableDatabase.update("sessions", values, "device_key = ? AND disconnected_at IS NULL", arrayOf(key))
    }

    /** Record charger/power source events independently from USB host peripherals. */
    @Synchronized
    fun syncPowerState(sourceType: String?, timestamp: Long, estimated: Boolean = false, note: String = "") {
        val db = writableDatabase
        var openId: Long? = null
        var openType: String? = null
        db.query("power_sessions", arrayOf("id", "source_type"), "disconnected_at IS NULL", null,
            null, null, "connected_at DESC", "1").use { c ->
            if (c.moveToFirst()) {
                openId = c.getLong(0)
                openType = c.getString(1)
            }
        }

        if (sourceType == null) {
            if (openId != null) {
                val values = ContentValues().apply {
                    put("disconnected_at", timestamp)
                    put("estimated", if (estimated) 1 else 0)
                    if (note.isNotBlank()) put("note", note)
                }
                db.update("power_sessions", values, "id = ?", arrayOf(openId.toString()))
            }
            return
        }

        if (openId != null && openType == sourceType) return
        if (openId != null) {
            val close = ContentValues().apply {
                put("disconnected_at", timestamp)
                put("estimated", 1)
                put("note", "Power source type changed while connected")
            }
            db.update("power_sessions", close, "id = ?", arrayOf(openId.toString()))
        }

        val values = ContentValues().apply {
            put("source_type", sourceType)
            put("connected_at", timestamp)
            putNull("disconnected_at")
            put("estimated", if (estimated) 1 else 0)
            put("note", note)
        }
        check(db.insertOrThrow("power_sessions", null, values) > 0L) {
            "Could not persist power-source session"
        }
    }

    /** Counts complete charging/power-source sessions overlapping the selected dates. */
    @Synchronized
    fun previewPowerHistoryClearBetween(
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): PowerHistoryClearPreview {
        require(startInclusive > 0L && endExclusive > startInclusive)
        val overlap = "connected_at<? AND COALESCE(disconnected_at,?)>?"
        val args = arrayOf(endExclusive.toString(), now.toString(), startInclusive.toString())
        fun count(where: String, queryArgs: Array<String>): Int =
            readableDatabase.rawQuery("SELECT COUNT(*) FROM power_sessions WHERE $where", queryArgs).use { c ->
                if (c.moveToFirst()) c.getLong(0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 0
            }
        return PowerHistoryClearPreview(
            sessions = count(overlap, args),
            boundarySessions = count(
                "$overlap AND (connected_at<? OR COALESCE(disconnected_at,?)>?)",
                args + arrayOf(startInclusive.toString(), now.toString(), endExclusive.toString())
            )
        )
    }

    /** Deletes whole charging sessions that overlap the selected dates; USB peripheral records remain untouched. */
    @Synchronized
    fun clearPowerSessionsBetween(
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): PowerHistoryClearPreview {
        val preview = previewPowerHistoryClearBetween(startInclusive, endExclusive, now)
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(
                "power_sessions",
                "connected_at<? AND COALESCE(disconnected_at,?)>?",
                arrayOf(endExclusive.toString(), now.toString(), startInclusive.toString())
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return preview
    }

    /** Clears charging/power-source history only. USB peripheral sessions are deliberately preserved. */
    @Synchronized
    fun clearChargingHistory() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("power_sessions", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun getOpenSessions(): List<UsbSession> = querySessions(
        "disconnected_at IS NULL", emptyArray(), "connected_at DESC", 100
    )

    @Synchronized
    fun getRecentSessions(limit: Int = 25): List<UsbSession> =
        querySessions(null, emptyArray(), "connected_at DESC", limit)

    @Synchronized
    fun getRecentSessionsForDevice(deviceKey: String, limit: Int = 25): List<UsbSession> =
        querySessions("device_key = ?", arrayOf(deviceKey), "connected_at DESC", limit)

    /** Kept for callers from older source integrations; current UI selects individual devices. */
    @Synchronized
    fun getRecentSessionsForModel(vendorId: Int, productId: Int, limit: Int = 25): List<UsbSession> =
        querySessions("vendor_id = ? AND product_id = ?", arrayOf(vendorId.toString(), productId.toString()), "connected_at DESC", limit)

    private fun querySessions(selection: String?, args: Array<String>, order: String, limit: Int): List<UsbSession> {
        val result = mutableListOf<UsbSession>()
        readableDatabase.query("sessions", null, selection, args, null, null, order, limit.toString()).use { cursor ->
            while (cursor.moveToNext()) {
                val disconnectedIndex = cursor.getColumnIndexOrThrow("disconnected_at")
                result += UsbSession(
                    id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                    key = cursor.getString(cursor.getColumnIndexOrThrow("device_key")),
                    label = cursor.getString(cursor.getColumnIndexOrThrow("label")),
                    vendorId = cursor.getInt(cursor.getColumnIndexOrThrow("vendor_id")),
                    productId = cursor.getInt(cursor.getColumnIndexOrThrow("product_id")),
                    deviceClass = cursor.getInt(cursor.getColumnIndexOrThrow("device_class")),
                    connectedAt = cursor.getLong(cursor.getColumnIndexOrThrow("connected_at")),
                    disconnectedAt = if (cursor.isNull(disconnectedIndex)) null else cursor.getLong(disconnectedIndex),
                    estimatedDisconnect = cursor.getInt(cursor.getColumnIndexOrThrow("estimated_disconnect")) != 0,
                    note = cursor.getString(cursor.getColumnIndexOrThrow("note")) ?: ""
                )
            }
        }
        return result
    }

    @Synchronized
    fun getDeviceSummaries(now: Long = System.currentTimeMillis()): List<DeviceSummary> {
        val (today, week, month) = periodStarts(now)
        // Group by device_key, not VID/PID: two physical units of the same model must
        // have separate connection-duration histories whenever Android distinguishes them.
        val sql = """SELECT s.device_key, s.vendor_id, s.product_id,
            (SELECT latest.label FROM sessions latest
             WHERE latest.device_key = s.device_key
             ORDER BY latest.connected_at DESC LIMIT 1) AS device_label,
            SUM(CASE WHEN s.connected_at >= ? THEN 1 ELSE 0 END) AS today_count,
            SUM(CASE WHEN s.connected_at >= ? THEN 1 ELSE 0 END) AS week_count,
            SUM(CASE WHEN s.connected_at >= ? THEN 1 ELSE 0 END) AS month_count,
            COUNT(*) AS total_count,
            SUM(CASE WHEN s.disconnected_at IS NULL THEN 1 ELSE 0 END) AS open_count,
            MAX(s.connected_at) AS last_seen
            FROM sessions s GROUP BY s.device_key
            ORDER BY last_seen DESC, device_label COLLATE NOCASE"""
        val result = mutableListOf<DeviceSummary>()
        readableDatabase.rawQuery(sql, arrayOf(today.toString(), week.toString(), month.toString())).use { c ->
            while (c.moveToNext()) {
                result += DeviceSummary(
                    deviceKey = c.getString(0), label = c.getString(3) ?: "USB device",
                    vendorId = c.getInt(1), productId = c.getInt(2), today = c.getInt(4),
                    week = c.getInt(5), month = c.getInt(6), lifetime = c.getInt(7),
                    currentlyConnected = c.getInt(8)
                )
            }
        }
        return result
    }

    /**
     * Returns cumulative connected duration for one observed device identity. Every
     * session contributes only its overlap with the requested local-calendar window.
     * Open sessions are measured up to now, so a live USB connection updates correctly.
     */
    @Synchronized
    fun getDeviceDurationStats(deviceKey: String, now: Long = System.currentTimeMillis()): DeviceDurationStats {
        val zone = ZoneId.systemDefault()
        val localDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val todayStart = localDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val monthStart = localDate.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val db = readableDatabase

        fun overlapDuration(startInclusive: Long): Long {
            // Android rawQuery binds selection arguments as TEXT. SQLite column
            // affinity does not apply inside scalar MIN/MAX functions, so an
            // uncast timestamp parameter can be ordered as TEXT after INTEGER.
            // That made an open session appear to have started at midnight (and
            // a closed session could contribute zero). Cast every timestamp
            // operand to INTEGER before doing scalar comparisons/arithmetic.
            val sql = """SELECT COALESCE(SUM(
                CASE
                    WHEN MIN(CAST(COALESCE(disconnected_at, ?) AS INTEGER), CAST(? AS INTEGER))
                         > MAX(CAST(connected_at AS INTEGER), CAST(? AS INTEGER))
                    THEN MIN(CAST(COALESCE(disconnected_at, ?) AS INTEGER), CAST(? AS INTEGER))
                         - MAX(CAST(connected_at AS INTEGER), CAST(? AS INTEGER))
                    ELSE 0
                END
                ), 0)
                FROM sessions
                WHERE device_key = ?
                  AND connected_at < CAST(? AS INTEGER)
                  AND CAST(COALESCE(disconnected_at, ?) AS INTEGER) > CAST(? AS INTEGER)""".trimIndent()
            val args = arrayOf(
                now.toString(), now.toString(), startInclusive.toString(),
                now.toString(), now.toString(), startInclusive.toString(),
                deviceKey, now.toString(), now.toString(), startInclusive.toString()
            )
            return db.rawQuery(sql, args).use { if (it.moveToFirst()) it.getLong(0).coerceAtLeast(0L) else 0L }
        }

        val lifetime = db.rawQuery(
            """SELECT COALESCE(SUM(
                CASE WHEN CAST(COALESCE(disconnected_at, ?) AS INTEGER) > connected_at
                     THEN CAST(COALESCE(disconnected_at, ?) AS INTEGER) - connected_at
                     ELSE 0 END
                ), 0) FROM sessions WHERE device_key = ?""".trimIndent(),
            arrayOf(now.toString(), now.toString(), deviceKey)
        ).use { if (it.moveToFirst()) it.getLong(0).coerceAtLeast(0L) else 0L }
        val connected = db.rawQuery(
            "SELECT EXISTS(SELECT 1 FROM sessions WHERE device_key = ? AND disconnected_at IS NULL)",
            arrayOf(deviceKey)
        ).use { it.moveToFirst() && it.getInt(0) != 0 }

        return DeviceDurationStats(
            todayMillis = overlapDuration(todayStart),
            monthMillis = overlapDuration(monthStart),
            lifetimeMillis = lifetime,
            currentlyConnected = connected
        )
    }

    @Synchronized
    fun getRecentPowerSessions(limit: Int = 8): List<PowerSession> {
        val result = mutableListOf<PowerSession>()
        readableDatabase.query("power_sessions", null, null, null, null, null,
            "connected_at DESC", limit.toString()).use { c ->
            while (c.moveToNext()) {
                val endIndex = c.getColumnIndexOrThrow("disconnected_at")
                result += PowerSession(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    sourceType = c.getString(c.getColumnIndexOrThrow("source_type")),
                    connectedAt = c.getLong(c.getColumnIndexOrThrow("connected_at")),
                    disconnectedAt = if (c.isNull(endIndex)) null else c.getLong(endIndex),
                    estimated = c.getInt(c.getColumnIndexOrThrow("estimated")) != 0,
                    note = c.getString(c.getColumnIndexOrThrow("note")) ?: ""
                )
            }
        }
        return result
    }

    @Synchronized
    fun getPowerStats(now: Long = System.currentTimeMillis()): PowerStats {
        val (today, week, month) = periodStarts(now)
        fun count(where: String, args: Array<String>? = null): Int {
            readableDatabase.rawQuery("SELECT COUNT(*) FROM power_sessions $where", args).use {
                return if (it.moveToFirst()) it.getInt(0) else 0
            }
        }
        return PowerStats(
            today = count("WHERE connected_at >= ?", arrayOf(today.toString())),
            week = count("WHERE connected_at >= ?", arrayOf(week.toString())),
            month = count("WHERE connected_at >= ?", arrayOf(month.toString())),
            lifetime = count(""),
            usb = count("WHERE source_type = ?", arrayOf("USB power")),
            ac = count("WHERE source_type = ?", arrayOf("AC power")),
            wireless = count("WHERE source_type = ?", arrayOf("Wireless power")),
            other = count("WHERE source_type = ?", arrayOf("Other power")),
            currentlyConnected = count("WHERE disconnected_at IS NULL") > 0
        )
    }

    private fun periodStarts(now: Long): Triple<Long, Long, Long> {
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val today = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val weekDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
        val week = weekDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val month = date.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return Triple(today, week, month)
    }

    @Synchronized
    fun getStats(now: Long = System.currentTimeMillis()): UsbStats {
        val (today, week, month) = periodStarts(now)
        fun countSince(start: Long?): Int {
            val sql = if (start == null) "SELECT COUNT(*) FROM sessions" else
                "SELECT COUNT(*) FROM sessions WHERE connected_at >= ?"
            readableDatabase.rawQuery(sql, if (start == null) null else arrayOf(start.toString())).use {
                return if (it.moveToFirst()) it.getInt(0) else 0
            }
        }
        val unique = readableDatabase.rawQuery(
            "SELECT COUNT(DISTINCT CAST(vendor_id AS TEXT) || ':' || CAST(product_id AS TEXT)) FROM sessions", null
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        return UsbStats(
            today = countSince(today), week = countSince(week), month = countSince(month),
            lifetime = countSince(null), uniqueModels = unique, currentlyConnected = getOpenSessions().size
        )
    }

    @Synchronized
    fun writeCsv(output: OutputStream) {
        val timestampFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        fun q(value: String): String = "\"${value.replace("\"", "\"\"")}\""
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.appendLine("record_type,device_or_source,connected_at,disconnected_at,duration_seconds,vendor_id,product_id,device_class,current_or_connected,estimated,note")
        for (session in querySessions(null, emptyArray(), "connected_at ASC", Int.MAX_VALUE)) {
            val end = session.disconnectedAt ?: System.currentTimeMillis()
            val fields = listOf(
                "USB peripheral", session.label, timestampFormat.format(Date(session.connectedAt)),
                session.disconnectedAt?.let { timestampFormat.format(Date(it)) } ?: "",
                (((end - session.connectedAt).coerceAtLeast(0L)) / 1000L).toString(),
                session.vendorId.toString(), session.productId.toString(), session.deviceClass.toString(),
                if (session.disconnectedAt == null) "yes" else "no",
                if (session.estimatedDisconnect) "yes" else "no", session.note
            )
            writer.appendLine(fields.joinToString(",") { q(it) })
        }
        for (session in getRecentPowerSessions(Int.MAX_VALUE).reversed()) {
            val end = session.disconnectedAt ?: System.currentTimeMillis()
            val fields = listOf(
                "Charging connection", session.sourceType, timestampFormat.format(Date(session.connectedAt)),
                session.disconnectedAt?.let { timestampFormat.format(Date(it)) } ?: "",
                (((end - session.connectedAt).coerceAtLeast(0L)) / 1000L).toString(),
                "", "", "", if (session.disconnectedAt == null) "yes" else "no",
                if (session.estimated) "yes" else "no", session.note
            )
            writer.appendLine(fields.joinToString(",") { q(it) })
        }
        writer.flush()
    }

    companion object {
        private const val DB_NAME = "usb_counter.db"
        private const val DB_VERSION = 2

        fun formatDuration(millis: Long): String {
            val seconds = millis.coerceAtLeast(0L) / 1000L
            val days = seconds / 86400
            val hours = (seconds % 86400) / 3600
            val minutes = (seconds % 3600) / 60
            return when {
                days > 0 -> "${days}d ${hours}h"
                hours > 0 -> "${hours}h ${minutes}m"
                seconds > 0 && minutes == 0L -> "<1m"
                else -> "${minutes}m"
            }
        }
    }
}
