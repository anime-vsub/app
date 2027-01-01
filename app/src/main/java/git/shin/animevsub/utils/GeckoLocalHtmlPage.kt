package git.shin.animevsub.utils

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Serves a single synthetic HTML document from loopback so Gecko can render it
 * under a real HTTP origin. This replaces WebView's `loadDataWithBaseURL` and
 * the locally intercepted `/__avs_anchor__` wrapper: Gecko content scripts
 * still run on the page and the embedded player can live in a cross-origin
 * iframe.
 */
internal class GeckoLocalHtmlPage(private val html: String) : Closeable {
  private val bytes = html.toByteArray(Charsets.UTF_8)
  private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
  private val worker = thread(
    name = "avs-gecko-local-page",
    isDaemon = true
  ) {
    while (!server.isClosed) {
      val socket = try {
        server.accept()
      } catch (_: Exception) {
        break
      }
      thread(name = "avs-gecko-local-req", isDaemon = true) {
        try {
          socket.use { client ->
            client.soTimeout = 2000
            val input = client.getInputStream()
            val buffer = ByteArray(1024)
            runCatching { input.read(buffer) }
            val header = "HTTP/1.1 200 OK\r\n" +
              "Content-Type: text/html; charset=utf-8\r\n" +
              "Content-Length: ${bytes.size}\r\n" +
              "Cache-Control: no-store\r\n" +
              "Connection: close\r\n\r\n"
            val output = client.getOutputStream()
            output.write(header.toByteArray(Charsets.US_ASCII))
            output.write(bytes)
            output.flush()
          }
        } catch (_: Exception) {
          // The page is best-effort; a probe connection may close early.
        }
      }
    }
  }

  val url: String get() = "http://127.0.0.1:${server.localPort}/__avs_page__"

  override fun close() {
    runCatching { server.close() }
  }
}
