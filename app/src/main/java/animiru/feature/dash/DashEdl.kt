package animiru.feature.dash

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

/**
 * DASHのMPDを、mpvのEDL (`!mp4_dash`) に変換する。
 *
 * mpv-android-libのFFmpeg (dashdec 2026-12-06の修正前) は、読み込み中のDASHを止めると
 * demuxスレッドが空回りし続ける。EDLならFFmpegのdashdecを通らない。
 *
 * shortcut: 1つのPeriodで、SegmentTemplate + SegmentTimeline (r>=0) の静的なMPDだけを扱う。
 * それ以外はnullを返し、呼び出し側は元のURLをそのまま再生する。
 * mpv-android-libがその修正を含むFFmpegになったら、この変換ごと消す。
 */
object DashEdl {

    fun fromMpd(xml: String, mpdUrl: String): String? = runCatching { convert(xml, mpdUrl) }.getOrNull()

    private fun convert(xml: String, mpdUrl: String): String? {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
        val mpd = factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray())).documentElement
        if (mpd.getAttribute("type") == "dynamic") return null
        val periods = mpd.children("Period")
        if (periods.size != 1 || mpd.children("BaseURL").isNotEmpty()) return null
        val period = periods.single()
        if (period.children("BaseURL").isNotEmpty()) return null

        // 映像と音声それぞれ、最初のAdaptationSetの最も高いビットレートを使う
        val streams = listOf("video", "audio").mapNotNull { type ->
            val set =
                period.children("AdaptationSet").firstOrNull { it.contentType() == type } ?: return@mapNotNull null
            val rep = set.children("Representation").maxByOrNull { it.getAttribute("bandwidth").toLongOrNull() ?: 0 }
                ?: return@mapNotNull null
            stream(set, rep, mpdUrl) ?: return null
        }
        if (streams.isEmpty()) return null
        return "edl://" + streams.joinToString(";") { "!new_stream;$it" }
    }

    private fun stream(set: Element, rep: Element, mpdUrl: String): String? {
        val template = (rep.children("SegmentTemplate") + set.children("SegmentTemplate")).firstOrNull() ?: return null
        val timeline = template.children("SegmentTimeline").singleOrNull() ?: return null
        val timescale = template.getAttribute("timescale").toLongOrNull() ?: 1
        val init = template.getAttribute("initialization").ifEmpty { return null }
        val media = template.getAttribute("media").ifEmpty { return null }
        val id = rep.getAttribute("id")
        val bandwidth = rep.getAttribute("bandwidth")

        fun url(path: String, number: Long, time: Long): String {
            val filled = TEMPLATE.replace(path) { m ->
                val value = when (m.groupValues[1]) {
                    "RepresentationID" -> return@replace id
                    "Bandwidth" -> bandwidth.toLong()
                    "Number" -> number
                    "Time" -> time
                    else -> return@replace m.value
                }
                m.groupValues[2].ifEmpty { "%d" }.format(value)
            }
            return URI(mpdUrl).resolve(filled).toString()
        }

        val parts = mutableListOf("!mp4_dash,init=" + escape(url(init, 0, 0)))
        var number = template.getAttribute("startNumber").toLongOrNull() ?: 1
        var time = 0L
        for (s in timeline.children("S")) {
            s.getAttribute("t").toLongOrNull()?.let { time = it }
            val d = s.getAttribute("d").toLongOrNull() ?: return null
            val repeat = s.getAttribute("r").toLongOrNull() ?: 0
            if (repeat < 0) return null
            repeat(repeat.toInt() + 1) {
                parts += escape(url(media, number, time)) + ",length=" + d.toDouble() / timescale
                number++
                time += d
            }
        }
        return parts.joinToString(";")
    }

    // EDLの値は %バイト数%値 で書けば区切り文字を含んでもよい
    private fun escape(s: String) = "%${s.toByteArray().size}%$s"

    private fun Element.contentType(): String =
        getAttribute("contentType").ifEmpty { getAttribute("mimeType").substringBefore("/") }.ifEmpty {
            children("Representation").firstOrNull()?.getAttribute("mimeType")?.substringBefore("/").orEmpty()
        }

    private fun Element.children(name: String): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == name }

    private val TEMPLATE = Regex("""\$(RepresentationID|Number|Time|Bandwidth)(%0\d+d)?\$""")
}
