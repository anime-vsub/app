package git.shin.animevsub.data.remote.api_hidden

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `pv` (proof-of-view) generated from the inline script in the player HTML.
 *
 * Fixtures are real player 1.35 scripts (each response is a different
 * variant: different seeds, selectors, computation chains) plus the
 * correct `pv` value a browser computes. pv4 is the layout variant:
 * its third part comes from offset* metrics of absolutely positioned
 * divs styled by an inline `<style>` block, evaluated statically here.
 */
class ApiHiddenPvTest {

  private fun fixture(name: String): String = checkNotNull(
    javaClass.classLoader?.getResourceAsStream("pv/$name.html")
  ) { "missing fixture $name" }.use { it.readBytes().toString(Charsets.UTF_8) }

  private fun expected(name: String): String = checkNotNull(
    javaClass.classLoader?.getResourceAsStream("pv/$name.expected")
  ) { "missing expected $name" }.use { it.readBytes().toString(Charsets.UTF_8).trim() }

  private fun resourceText(path: String): String = checkNotNull(
    javaClass.classLoader?.getResourceAsStream(path)
  ) { "missing resource $path" }.use { it.readBytes().toString(Charsets.UTF_8).trim() }

  @Test
  fun `pv tính đúng cho cả 3 biến thể script`() {
    for (name in listOf("pv1", "pv2", "pv3")) {
      assertEquals("pv sai cho $name", expected(name), ApiHiddenPv.fromHtml(fixture(name))?.pv)
    }
  }

  @Test
  fun `pv layout ba phần tính đúng tĩnh kèm sk đã transform`() {
    val token = resourceText("pv/pv4.token")
    val result = ApiHiddenPv.fromHtml(fixture("pv4"), token)
    assertEquals(expected("pv4"), result?.pv)
    assertEquals(resourceText("pv/pv4-sk.expected"), result?.skTransformed)
  }

  @Test
  fun `pv ba phần gán trực tiếp thì nhận nguyên văn`() {
    val html = """<script>window._avsPv="abc123.def456-ghi789";</script>"""
    assertEquals("abc123.def456-ghi789", ApiHiddenPv.fromHtml(html)?.pv)
  }

  @Test
  fun `không có script _avsPv thì trả null`() {
    assertEquals(null, ApiHiddenPv.fromHtml("<html><body>no player</body></html>"))
  }
}
