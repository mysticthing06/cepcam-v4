package com.cepcam.ipwebcam

import android.util.Base64
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class MjpegHttpServer(
    private val port: Int,
    private val username: String?,
    private val password: String?,
    private val getTargetFps: () -> Int,
    private val onViewerCountChanged: (Int) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val viewerCount = AtomicInteger(0)
    private val latestFrame = AtomicReference<ByteArray?>(null)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    fun updateFrame(jpeg: ByteArray) {
        latestFrame.set(jpeg)
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        executor.execute {
            try {
                val ss = ServerSocket(port)
                serverSocket = ss
                while (running.get()) {
                    val client = ss.accept()
                    executor.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                running.set(false)
            }
        }
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        executor.shutdownNow()
    }

    private fun isAuthorized(authHeader: String?): Boolean {
        if (username.isNullOrEmpty() || password.isNullOrEmpty()) return true
        if (authHeader == null || !authHeader.startsWith("Basic ", ignoreCase = true)) return false
        return try {
            val decoded = String(Base64.decode(authHeader.substring(6).trim(), Base64.DEFAULT))
            decoded == "$username:$password"
        } catch (_: Exception) {
            false
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 10000
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                val path = if (parts.size >= 2) parts[1].substringBefore("?") else "/"

                var authHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Authorization:", ignoreCase = true)) {
                        authHeader = line.substringAfter(":").trim()
                    }
                }

                val out = s.getOutputStream()
                if (!isAuthorized(authHeader)) {
                    val body = "Yetkisiz erisim."
                    out.write(
                        ("HTTP/1.1 401 Unauthorized\r\n" +
                            "WWW-Authenticate: Basic realm=\"CepCam\"\r\n" +
                            "Content-Type: text/plain; charset=utf-8\r\n" +
                            "Content-Length: ${body.toByteArray().size}\r\n" +
                            "Connection: close\r\n\r\n" + body).toByteArray()
                    )
                    out.flush()
                    return
                }

                when (path) {
                    "/video", "/stream", "/mjpeg" -> streamMjpeg(out)
                    "/shot.jpg", "/snapshot" -> sendSnapshot(out)
                    else -> sendWebPage(out)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun sendWebPage(out: OutputStream) {
        val html = """<!DOCTYPE html>
<html lang="tr"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>CepCam Canli Izleme</title>
<style>
body{margin:0;background:#0b1120;color:#f1f5f9;font-family:system-ui,sans-serif;display:flex;flex-direction:column;align-items:center;padding:16px}
h1{font-size:18px;margin:8px 0 12px}
img{width:100%;max-width:960px;border-radius:14px;background:#000;box-shadow:0 16px 40px rgba(0,0,0,.5)}
.box{margin-top:12px;background:#162033;border:1px solid #2b3b55;border-radius:12px;padding:12px;max-width:960px;width:100%;box-sizing:border-box;font-size:13px;line-height:1.6}
.row{display:flex;gap:10px;margin-top:12px;flex-wrap:wrap;justify-content:center}
a{background:#0ea5e9;color:#fff;text-decoration:none;padding:9px 14px;border-radius:10px;font-weight:600;font-size:14px}
a.alt{background:#1e293b}
</style></head><body>
<h1>CepCam Canli Kamera</h1>
<img src="/video" alt="Canli Yayin">
<div class="box">
  <b>NVR / VLC / OBS / iSpy / Agent DVR Ayarlari:</b><br>
  Protokol: <b>HTTP / MJPEG</b> &bull; Video Yolu: <b>/video</b> &bull; Fotograf: <b>/shot.jpg</b> &bull; Port: <b>$port</b>
</div>
<div class="row">
  <a href="/video" target="_blank">Doğrudan MJPEG (/video)</a>
  <a class="alt" href="/shot.jpg" target="_blank">Anlık Fotoğraf (/shot.jpg)</a>
</div></body></html>"""
        val bytes = html.toByteArray(Charsets.UTF_8)
        out.write(
            ("HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray()
        )
        out.write(bytes)
        out.flush()
    }

    private fun sendSnapshot(out: OutputStream) {
        val frame = latestFrame.get()
        if (frame == null) {
            out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            return
        }
        out.write(
            ("HTTP/1.1 200 OK\r\n" +
                "Content-Type: image/jpeg\r\n" +
                "Cache-Control: no-store\r\n" +
                "Content-Length: ${frame.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray()
        )
        out.write(frame)
        out.flush()
    }

    private fun streamMjpeg(out: OutputStream) {
        val boundary = "cepcamframe"
        val count = viewerCount.incrementAndGet()
        onViewerCountChanged(count)
        try {
            out.write(
                ("HTTP/1.1 200 OK\r\n" +
                    "Cache-Control: no-cache, no-store, must-revalidate\r\n" +
                    "Pragma: no-cache\r\n" +
                    "Connection: close\r\n" +
                    "Content-Type: multipart/x-mixed-replace; boundary=$boundary\r\n\r\n").toByteArray()
            )
            out.flush()

            var lastSent: ByteArray? = null
            while (running.get()) {
                val frame = latestFrame.get()
                if (frame != null && frame !== lastSent) {
                    val header = ("--$boundary\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Content-Length: ${frame.size}\r\n\r\n").toByteArray()
                    out.write(header)
                    out.write(frame)
                    out.write("\r\n".toByteArray())
                    out.flush()
                    lastSent = frame
                }
                val fps = getTargetFps().coerceIn(1, 30)
                Thread.sleep((1000L / fps).coerceAtLeast(30L))
            }
        } finally {
            val remaining = viewerCount.decrementAndGet().coerceAtLeast(0)
            onViewerCountChanged(remaining)
        }
    }
}
