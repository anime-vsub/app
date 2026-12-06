package git.shin.animevsub.data.remote.api_hidden

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `pv` (proof-of-view) sinh từ script inline trong HTML player.
 *
 * Fixture là script thật của player 1.35 (mỗi response một biến thể khác nhau:
 * khác seed, khác selector, khác chuỗi phép tính) + giá trị `pv` đúng do trình
 * duyệt tính ra.
 */
class ApiHiddenPvTest {

  private fun fixture(name: String): String = checkNotNull(
    javaClass.classLoader?.getResourceAsStream("pv/$name.html")
  ) { "missing fixture $name" }.use { it.readBytes().toString(Charsets.UTF_8) }

  private fun expected(name: String): String = checkNotNull(
    javaClass.classLoader?.getResourceAsStream("pv/$name.expected")
  ) { "missing expected $name" }.use { it.readBytes().toString(Charsets.UTF_8).trim() }

  @Test
  fun `pv tính đúng cho cả 3 biến thể script`() {
    for (name in listOf("pv1", "pv2", "pv3")) {
      assertEquals("pv sai cho $name", expected(name), ApiHiddenPv.fromHtml(fixture(name)))
    }
  }

  @Test
  fun `pv ba phần gán trực tiếp thì nhận nguyên văn`() {
    val html = """<script>window._avsPv="abc123.def456-ghi789";</script>"""
    assertEquals("abc123.def456-ghi789", ApiHiddenPv.fromHtml(html))
  }

  @Test
  fun `không có script _avsPv thì trả null`() {
    assertEquals(null, ApiHiddenPv.fromHtml("<html><body>no player</body></html>"))
  }
}
