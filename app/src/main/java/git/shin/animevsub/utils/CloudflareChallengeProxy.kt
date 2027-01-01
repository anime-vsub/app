package git.shin.animevsub.utils

import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Local SOCKS5 proxy for Cloudflare challenge hosts.
 *
 * `brunhild.challenges.cloudflare.com` (the Turnstile API host) publishes
 * AAAA records only, so it is unreachable on IPv4-only networks. Cloudflare's
 * edge serves the same hostname from the IPv4 anycast addresses of its
 * sibling `challenges.cloudflare.com`; this proxy accepts the CONNECT hostname
 * from Gecko (TLS SNI stays end-to-end) and dials an IPv4 edge when the target
 * has no IPv4 record of its own.
 */
object CloudflareChallengeProxy {
  private const val TAG = "AvsCore"
  private const val FALLBACK_HOST = "challenges.cloudflare.com"
  private const val CONNECT_TIMEOUT_MS = 12_000
  private const val BUFFER_SIZE = 16 * 1024

  @Volatile
  private var server: ServerSocket? = null

  @Volatile
  private var port: Int = 0

  @Synchronized
  fun ensureStarted(): Int {
    if (port > 0 && server?.isClosed == false) return port
    return try {
      val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
      server = socket
      port = socket.localPort
      thread(name = "avs-cf-proxy-accept", isDaemon = true) { acceptLoop(socket) }
      Log.i(TAG, "cloudflare challenge fallback proxy on 127.0.0.1:$port")
      port
    } catch (e: Exception) {
      Log.w(TAG, "cloudflare challenge fallback proxy start failed: ${e.message}")
      0
    }
  }

  private fun acceptLoop(server: ServerSocket) {
    while (!server.isClosed) {
      val client = try {
        server.accept()
      } catch (e: Exception) {
        break
      }
      thread(name = "avs-cf-proxy-conn", isDaemon = true) { handle(client) }
    }
  }

  private fun handle(client: Socket) {
    var upstream: Socket? = null
    try {
      client.tcpNoDelay = true
      client.soTimeout = CONNECT_TIMEOUT_MS
      val input = client.getInputStream()
      val output = client.getOutputStream()

      // SOCKS5 greeting: version, nmethods, methods -> no authentication.
      if (input.read() != 5) return
      val methodCount = input.read()
      if (methodCount <= 0) return
      val methods = ByteArray(methodCount)
      if (!readFully(input, methods)) return
      output.write(byteArrayOf(5, 0))
      output.flush()

      // SOCKS5 request: version, cmd, reserved, address type, address, port.
      if (input.read() != 5) return
      val cmd = input.read()
      if (input.read() != 0) return
      val host = when (val atyp = input.read()) {
        1 -> {
          val bytes = ByteArray(4)
          if (!readFully(input, bytes)) return
          InetAddress.getByAddress(bytes).hostAddress ?: return
        }
        3 -> {
          val length = input.read()
          if (length <= 0) return
          val bytes = ByteArray(length)
          if (!readFully(input, bytes)) return
          String(bytes, Charsets.UTF_8)
        }
        4 -> {
          val bytes = ByteArray(16)
          if (!readFully(input, bytes)) return
          InetAddress.getByAddress(bytes).hostAddress ?: return
        }
        else -> {
          Log.d(TAG, "challenge proxy unsupported address type $atyp")
          return
        }
      }
      val portHigh = input.read()
      val portLow = input.read()
      if (portHigh < 0 || portLow < 0) return
      val targetPort = (portHigh shl 8) or portLow

      if (cmd != 1) {
        writeReply(output, 7)
        return
      }
      val target = resolveTarget(host)
      if (target == null) {
        Log.w(TAG, "challenge proxy resolve failed host=$host")
        writeReply(output, 4)
        return
      }
      val socket = Socket()
      upstream = socket
      socket.tcpNoDelay = true
      try {
        socket.connect(InetSocketAddress(target, targetPort), CONNECT_TIMEOUT_MS)
      } catch (e: Exception) {
        Log.w(
          TAG,
          "challenge proxy connect failed host=$host target=${target.hostAddress}:$targetPort " +
            "${e.javaClass.simpleName}:${e.message}"
        )
        writeReply(output, 5)
        return
      }
      writeReply(output, 0)
      client.soTimeout = 0
      thread(name = "avs-cf-proxy-client", isDaemon = true) {
        pipe(input, socket.getOutputStream())
        runCatching { socket.shutdownOutput() }
      }
      pipe(socket.getInputStream(), output)
    } catch (e: Exception) {
      // Drop the proxy connection; Gecko surfaces the network failure itself.
    } finally {
      runCatching { upstream?.close() }
      runCatching { client.close() }
    }
  }

  private fun resolveTarget(host: String): InetAddress? {
    val addresses = runCatching { InetAddress.getAllByName(host) }.getOrDefault(emptyArray())
    addresses.firstOrNull { it is Inet4Address }?.let { return it }
    if (host.trimEnd('.').lowercase().endsWith(".challenges.cloudflare.com") ||
      host.trimEnd('.').lowercase() == "challenges.cloudflare.com"
    ) {
      // Cloudflare publishes AAAA-only names such as brunhild with its IPv4
      // edge encoded in the final 32 bits of the address (2606:4700::6812:1192
      // corresponds to 104.18.17.146). Dialing that IPv4 edge directly keeps
      // TLS SNI end-to-end and avoids IPv4-only networks falling back to an
      // unrelated hostname's edge.
      val v6 = addresses.firstOrNull { it.address?.size == 16 }?.address
      if (v6 != null) {
        val v4 = v6.copyOfRange(12, 16)
        runCatching { InetAddress.getByAddress(v4) }.getOrNull()?.let { return it }
      }
      val fallback = runCatching { InetAddress.getAllByName(FALLBACK_HOST) }.getOrNull()
      fallback?.firstOrNull { it is Inet4Address }?.let { return it }
    }
    return addresses.firstOrNull()
  }

  private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
    var offset = 0
    while (offset < buffer.size) {
      val read = input.read(buffer, offset, buffer.size - offset)
      if (read < 0) return false
      offset += read
    }
    return true
  }

  private fun writeReply(output: OutputStream, code: Int) {
    output.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
    output.flush()
  }

  private fun pipe(source: InputStream, sink: OutputStream) {
    val buffer = ByteArray(BUFFER_SIZE)
    while (true) {
      val read = try {
        source.read(buffer)
      } catch (e: Exception) {
        -1
      }
      if (read <= 0) return
      try {
        sink.write(buffer, 0, read)
        sink.flush()
      } catch (e: Exception) {
        return
      }
    }
  }
}
