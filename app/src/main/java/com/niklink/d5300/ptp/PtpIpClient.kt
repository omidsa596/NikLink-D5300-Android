package com.niklink.d5300.ptp

import android.content.ContentValues
import android.content.Context
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

data class CameraPhoto(
    val handle: Int,
    val filename: String,
    val formatCode: Int,
    val isRaw: Boolean,
    val sizeBytes: Long,
    val captureDate: String,
    val width: Int,
    val height: Int,
) {
    val sizeMB: Double get() = sizeBytes / (1024.0 * 1024.0)
    val formatLabel: String get() = if (isRaw) "NEF" else "JPEG"
}

/**
 * کلاینت بومی PTP/IP برای دوربین Nikon D5300
 * آدرس پیش‌فرض هات‌اسپات دوربین: 192.168.1.1:15740
 */
class PtpIpClient(
    private val host: String = "192.168.1.1",
    private val port: Int = 15740,
    private val friendlyName: String = "NikLink Android",
    private val wifiNetwork: Network? = null,
) {
    private var cmdSocket: Socket? = null
    private var cmdIn: BufferedInputStream? = null
    private var cmdOut: BufferedOutputStream? = null

    private var eventSocket: Socket? = null
    private var eventIn: BufferedInputStream? = null
    private var eventOut: BufferedOutputStream? = null

    private var connectionNumber: Int = 0
    private var transactionId: Int = 1

    private fun createBoundSocket(): Socket {
        val socket = Socket()
        wifiNetwork?.bindSocket(socket)
        socket.tcpNoDelay = true
        socket.receiveBufferSize = 256 * 1024
        return socket
    }

    suspend fun connect() = withContext(Dispatchers.IO) {
        disconnect()
        // 1. اتصال کانال دستور (Command Channel)
        val cSock = createBoundSocket()
        cSock.connect(InetSocketAddress(host, port), 8000)
        cSock.soTimeout = 15000
        cmdSocket = cSock
        cmdIn = BufferedInputStream(cSock.getInputStream(), 128 * 1024)
        cmdOut = BufferedOutputStream(cSock.getOutputStream(), 16 * 1024)

        val guid = UUID.randomUUID()
        sendInitCommandRequest(guid)
        val initAck = readPacket(cmdIn!!)
        require(initAck.type == PKT_INIT_COMMAND_ACK) {
            "پاسخ نامعتبر از دوربین هنگام InitCommandRequest (type=${initAck.type})"
        }
        connectionNumber = ByteBuffer.wrap(initAck.payload, 0, 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .int

        // 2. اتصال کانال رویداد (Event Channel)
        val eSock = createBoundSocket()
        eSock.connect(InetSocketAddress(host, port), 8000)
        eSock.soTimeout = 15000
        eventSocket = eSock
        eventIn = BufferedInputStream(eSock.getInputStream(), 16 * 1024)
        eventOut = BufferedOutputStream(eSock.getOutputStream(), 4 * 1024)

        sendInitEventRequest(connectionNumber)
        val eventAck = readPacket(eventIn!!)
        require(eventAck.type == PKT_INIT_EVENT_ACK) {
            "پاسخ نامعتبر از دوربین هنگام InitEventRequest (type=${eventAck.type})"
        }

        // 3. باز کردن نشست PTP (OpenSession)
        val sessionResp = executeCommand(OP_OPEN_SESSION, intArrayOf(1))
        require(sessionResp.responseCode == RESP_OK || sessionResp.responseCode == RESP_SESSION_ALREADY_OPEN) {
            "خطا در باز کردن نشست دوربین: 0x${sessionResp.responseCode.toString(16)}"
        }
    }

    suspend fun listPhotos(): List<CameraPhoto> = withContext(Dispatchers.IO) {
        val handlesResp = executeCommand(
            OP_GET_OBJECT_HANDLES,
            intArrayOf(ALL_STORAGES, 0, 0)
        )
        require(handlesResp.responseCode == RESP_OK) {
            "خطا در دریافت لیست فایل‌ها: 0x${handlesResp.responseCode.toString(16)}"
        }

        val handles = parseUInt32Array(handlesResp.data)
        val results = mutableListOf<CameraPhoto>()

        for (handle in handles) {
            val infoResp = executeCommand(OP_GET_OBJECT_INFO, intArrayOf(handle))
            if (infoResp.responseCode != RESP_OK || infoResp.data.size < 52) continue
            val parsed = parseObjectInfo(handle, infoResp.data) ?: continue
            val lower = parsed.filename.lowercase()
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".nef")) {
                results.add(parsed)
            }
        }
        results.sortedByDescending { it.captureDate }
    }

    suspend fun getThumbnail(handle: Int): ByteArray = withContext(Dispatchers.IO) {
        val resp = executeCommand(OP_GET_THUMB, intArrayOf(handle))
        require(resp.responseCode == RESP_OK) {
            "خطا در دریافت بندانگشتی: 0x${resp.responseCode.toString(16)}"
        }
        resp.data
    }

    /**
     * دانلود کامل فایل اصلی (JPEG یا 14-bit RAW .NEF) به‌صورت جریانی (Streaming)
     * و ذخیره مستقیم در پوشه Pictures/NikonD5300 با MediaStore بدون هیچ افت کیفیت
     */
    suspend fun downloadToGallery(
        context: Context,
        photo: CameraPhoto,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
    ): Uri? = withContext(Dispatchers.IO) {
        val txId = transactionId++
        sendCommandPacket(OP_GET_OBJECT, txId, intArrayOf(photo.handle))

        val resolver = context.contentResolver
        val mime = if (photo.isRaw) "image/x-nikon-nef" else "image/jpeg"
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI.takeIf { photo.isRaw }
                ?: MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, photo.filename)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val baseDir = if (photo.isRaw) Environment.DIRECTORY_DOWNLOADS else Environment.DIRECTORY_PICTURES
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$baseDir/NikonD5300")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val targetUri = resolver.insert(collection, values)
            ?: throw IllegalStateException("امکان ایجاد فایل در حافظه گوشی نیست.")

        var success = false
        try {
            resolver.openOutputStream(targetUri)?.use { out ->
                val totalRead = streamDataPacketsToOutput(out, photo.sizeBytes, onProgress)
                val endPkt = readPacket(cmdIn!!)
                val respCode = ByteBuffer.wrap(endPkt.payload, 0, 2)
                    .order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                success = (respCode == RESP_OK && totalRead > 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val finish = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(targetUri, finish, null, null)
            }
            if (!success) {
                resolver.delete(targetUri, null, null)
                null
            } else {
                targetUri
            }
        } catch (e: Exception) {
            resolver.delete(targetUri, null, null)
            throw e
        }
    }

    fun disconnect() {
        runCatching {
            if (cmdOut != null) {
                executeCommandSync(OP_CLOSE_SESSION, intArrayOf())
            }
        }
        runCatching { cmdSocket?.close() }
        runCatching { eventSocket?.close() }
        cmdSocket = null
        eventSocket = null
        cmdIn = null
        cmdOut = null
        eventIn = null
        eventOut = null
    }

    private fun sendInitCommandRequest(guid: UUID) {
        val nameBytes = (friendlyName + "\u0000").toByteArray(Charsets.UTF_16LE)
        val payload = ByteBuffer.allocate(16 + nameBytes.size + 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(guid.mostSignificantBits)
            .putLong(guid.leastSignificantBits)
            .put(nameBytes)
            .putInt(0x00010000) // protocol version 1.0
            .array()
        writePacket(cmdOut!!, PKT_INIT_COMMAND_REQ, payload)
    }

    private fun sendInitEventRequest(connId: Int) {
        val payload = ByteBuffer.allocate(4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(connId)
            .array()
        writePacket(eventOut!!, PKT_INIT_EVENT_REQ, payload)
    }

    private fun sendCommandPacket(opCode: Int, txId: Int, params: IntArray) {
        val buf = ByteBuffer.allocate(4 + 2 + 4 + params.size * 4)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(1) // data phase: no data out
        buf.putShort(opCode.toShort())
        buf.putInt(txId)
        for (p in params) buf.putInt(p)
        writePacket(cmdOut!!, PKT_CMD_REQ, buf.array())
    }

    private fun executeCommand(opCode: Int, params: IntArray): PtpResponse =
        executeCommandSync(opCode, params)

    private fun executeCommandSync(opCode: Int, params: IntArray): PtpResponse {
        val txId = transactionId++
        sendCommandPacket(opCode, txId, params)
        val dataOut = ByteArrayOutputStream()
        while (true) {
            val pkt = readPacket(cmdIn!!)
            when (pkt.type) {
                PKT_START_DATA -> {
                    // 4 byte txId + 8 byte totalLength
                }
                PKT_DATA, PKT_END_DATA -> {
                    if (pkt.payload.size > 4) {
                        dataOut.write(pkt.payload, 4, pkt.payload.size - 4)
                    }
                }
                PKT_CMD_RESP -> {
                    val code = ByteBuffer.wrap(pkt.payload, 0, 2)
                        .order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                    return PtpResponse(code, dataOut.toByteArray())
                }
            }
        }
    }

    private fun streamDataPacketsToOutput(
        out: OutputStream,
        expectedTotal: Long,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        var totalWritten = 0L
        var declaredTotal = expectedTotal
        val input = cmdIn!!
        val header = ByteArray(8)
        val buffer = ByteArray(64 * 1024)

        while (true) {
            readFully(input, header, 8)
            val hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val length = hb.int.toLong() and 0xFFFFFFFFL
            val type = hb.int
            val payloadLen = (length - 8).coerceAtLeast(0L)

            if (type == PKT_START_DATA && payloadLen >= 12) {
                val meta = ByteArray(payloadLen.toInt())
                readFully(input, meta, meta.size)
                val mb = ByteBuffer.wrap(meta).order(ByteOrder.LITTLE_ENDIAN)
                mb.int // txId
                val sizeFromCam = mb.long
                if (sizeFromCam > 0) declaredTotal = sizeFromCam
            } else if (type == PKT_DATA || type == PKT_END_DATA) {
                // Skip 4-byte transactionId
                val txBuf = ByteArray(4)
                readFully(input, txBuf, 4)
                var remaining = payloadLen - 4
                while (remaining > 0) {
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val n = input.read(buffer, 0, toRead)
                    if (n <= 0) throw IllegalStateException("اتصال با دوربین قطع شد.")
                    out.write(buffer, 0, n)
                    remaining -= n
                    totalWritten += n
                    onProgress(totalWritten, declaredTotal)
                }
                if (type == PKT_END_DATA) {
                    out.flush()
                    return totalWritten
                }
            } else {
                // Discard unknown packet payload safely
                var skipRem = payloadLen
                while (skipRem > 0) {
                    val skipped = input.skip(skipRem)
                    if (skipped <= 0) break
                    skipRem -= skipped
                }
            }
        }
    }

    private fun writePacket(out: BufferedOutputStream, type: Int, payload: ByteArray) {
        val header = ByteBuffer.allocate(8)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(payload.size + 8)
            .putInt(type)
            .array()
        out.write(header)
        out.write(payload)
        out.flush()
    }

    private fun readPacket(input: BufferedInputStream): RawPacket {
        val header = ByteArray(8)
        readFully(input, header, 8)
        val hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val length = hb.int
        val type = hb.int
        val payloadLen = (length - 8).coerceAtLeast(0)
        val payload = ByteArray(payloadLen)
        if (payloadLen > 0) {
            readFully(input, payload, payloadLen)
        }
        return RawPacket(type, payload)
    }

    private fun readFully(input: BufferedInputStream, target: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val read = input.read(target, offset, length - offset)
            if (read == -1) throw IllegalStateException("ارتباط TCP با دوربین D5300 بسته شد.")
            offset += read
        }
    }

    private fun parseUInt32Array(data: ByteArray): IntArray {
        if (data.size < 4) return IntArray(0)
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.int.coerceAtMost((data.size - 4) / 4)
        return IntArray(count) { bb.int }
    }

    private fun parseObjectInfo(handle: Int, data: ByteArray): CameraPhoto? {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        bb.int // storageId
        val formatCode = bb.short.toInt() and 0xFFFF
        bb.short // protectionStatus
        val compressedSize = bb.int.toLong() and 0xFFFFFFFFL
        bb.short // thumbFormat
        bb.int // thumbCompressedSize
        bb.int // thumbPixWidth
        bb.int // thumbPixHeight
        val imageWidth = bb.int
        val imageHeight = bb.int
        bb.int // imageBitDepth
        bb.int // parentObject
        bb.short // associationType
        bb.int // associationDesc
        bb.int // sequenceNumber

        val filename = readPtpString(bb)
        val captureDate = readPtpString(bb)
        val isRaw = filename.endsWith(".NEF", ignoreCase = true) || formatCode == 0xB101

        if (filename.isBlank()) return null
        return CameraPhoto(
            handle = handle,
            filename = filename,
            formatCode = formatCode,
            isRaw = isRaw,
            sizeBytes = compressedSize,
            captureDate = captureDate,
            width = imageWidth,
            height = imageHeight,
        )
    }

    private fun readPtpString(bb: ByteBuffer): String {
        if (!bb.hasRemaining()) return ""
        val numChars = bb.get().toInt() and 0xFF
        if (numChars == 0) return ""
        val chars = CharArray(numChars)
        for (i in 0 until numChars) {
            if (bb.remaining() < 2) break
            chars[i] = bb.short.toInt().toChar()
        }
        return String(chars).trimEnd('\u0000')
    }

    private data class RawPacket(val type: Int, val payload: ByteArray)
    private data class PtpResponse(val responseCode: Int, val data: ByteArray)

    companion object {
        private const val PKT_INIT_COMMAND_REQ = 1
        private const val PKT_INIT_COMMAND_ACK = 2
        private const val PKT_INIT_EVENT_REQ = 3
        private const val PKT_INIT_EVENT_ACK = 4
        private const val PKT_CMD_REQ = 6
        private const val PKT_CMD_RESP = 7
        private const val PKT_START_DATA = 9
        private const val PKT_DATA = 10
        private const val PKT_END_DATA = 12

        private const val OP_OPEN_SESSION = 0x1002
        private const val OP_CLOSE_SESSION = 0x1003
        private const val OP_GET_OBJECT_HANDLES = 0x1007
        private const val OP_GET_OBJECT_INFO = 0x1008
        private const val OP_GET_OBJECT = 0x1009
        private const val OP_GET_THUMB = 0x100A

        private const val RESP_OK = 0x2001
        private const val RESP_SESSION_ALREADY_OPEN = 0x201E
        private const val ALL_STORAGES = 0xFFFFFFFF.toInt()
    }
}
