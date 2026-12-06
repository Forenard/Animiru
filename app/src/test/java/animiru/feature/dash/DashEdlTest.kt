package animiru.feature.dash

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DashEdlTest {

    private val mpdUrl = "https://cdn.example.com/video/abc/manifest.mpd"

    private fun mpd(videoTimeline: String, extra: String = "") = """
        <?xml version="1.0" encoding="utf-8"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT13S">
          $extra
          <Period id="0" start="PT0.0S">
            <AdaptationSet id="0" contentType="video">
              <Representation id="0" mimeType="video/mp4" bandwidth="487186">
                <SegmentTemplate timescale="12288" initialization="stream_init${'$'}RepresentationID${'$'}.m4s"
                    media="${'$'}RepresentationID${'$'}-seg_${'$'}Number%08d${'$'}.m4s" startNumber="1">
                  <SegmentTimeline>$videoTimeline</SegmentTimeline>
                </SegmentTemplate>
              </Representation>
            </AdaptationSet>
            <AdaptationSet id="1" contentType="audio">
              <Representation id="1" mimeType="audio/mp4" bandwidth="96000">
                <SegmentTemplate timescale="44100" initialization="stream_init${'$'}RepresentationID${'$'}.m4s"
                    media="${'$'}RepresentationID${'$'}-seg_${'$'}Number%08d${'$'}.m4s" startNumber="1">
                  <SegmentTimeline><S t="0" d="220500" /></SegmentTimeline>
                </SegmentTemplate>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    private fun esc(s: String) = "%${s.length}%$s"

    @Test
    fun `converts SegmentTimeline with repeats into mp4_dash streams`() {
        val edl = DashEdl.fromMpd(mpd("""<S t="0" d="61440" r="1" /><S d="29696" />"""), mpdUrl)

        val base = "https://cdn.example.com/video/abc/"
        val expected = "edl://" +
            "!new_stream;!mp4_dash,init=" + esc(base + "stream_init0.m4s") +
            ";" + esc(base + "0-seg_00000001.m4s") + ",length=5.0" +
            ";" + esc(base + "0-seg_00000002.m4s") + ",length=5.0" +
            ";" + esc(base + "0-seg_00000003.m4s") + ",length=" + 29696.0 / 12288 +
            ";!new_stream;!mp4_dash,init=" + esc(base + "stream_init1.m4s") +
            ";" + esc(base + "1-seg_00000001.m4s") + ",length=5.0"
        assertEquals(expected, edl)
    }

    @Test
    fun `falls back for unsupported manifests`() {
        assertNull(DashEdl.fromMpd(mpd("""<S t="0" d="61440" r="-1" />"""), mpdUrl))
        assertNull(DashEdl.fromMpd(mpd("""<S d="61440" />""", "<BaseURL>https://other/</BaseURL>"), mpdUrl))
        assertNull(DashEdl.fromMpd("not xml", mpdUrl))
    }
}
