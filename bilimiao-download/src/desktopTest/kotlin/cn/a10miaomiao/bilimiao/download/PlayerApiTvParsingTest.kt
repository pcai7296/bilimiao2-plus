package cn.a10miaomiao.bilimiao.download

import com.a10miaomiao.bilimiao.comm.apis.PlayerAPI
import com.a10miaomiao.bilimiao.comm.entity.ResponseData
import com.a10miaomiao.bilimiao.comm.miao.MiaoJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * TV 接口的音频流不返回 codecid/width/height/frame_rate，验证模型默认值能兼容反序列化。
 */
class PlayerApiTvParsingTest {

    @Test
    fun tvAudioDashWithoutVideoFieldsCanBeParsed() {
        val json = """
            {
              "code": 0,
              "message": "OK",
              "ttl": 1,
              "data": {
                "quality": 64,
                "accept_quality": [80, 64, 32],
                "accept_description": ["高清 1080P", "高清 720P", "清晰 480P"],
                "dash": {
                  "duration": 10,
                  "min_buffer_time": 1.0,
                  "video": [{
                    "id": 80,
                    "base_url": "https://example.com/video.m4s",
                    "backup_url": [],
                    "bandwidth": 1000,
                    "mime_type": "video/mp4",
                    "codecs": "avc1.640028",
                    "width": 1920,
                    "height": 1080,
                    "frame_rate": "30",
                    "codecid": 7,
                    "segment_base": {"initialization": "0-1", "index_range": "2-3"}
                  }],
                  "audio": [{
                    "id": 30280,
                    "base_url": "https://example.com/audio.m4s",
                    "backup_url": null,
                    "bandwidth": 1000,
                    "mime_type": "audio/mp4",
                    "codecs": "mp4a.40.2",
                    "segment_base": {"initialization": "0-1", "index_range": "2-3"}
                  }]
                }
              }
            }
        """.trimIndent()
        val res = MiaoJson.fromJson<ResponseData<PlayerAPI.PlayurlData>>(json)
        val data = res.requireData()
        val dash = data.dash
        assertNotNull(dash)
        assertEquals(80, dash!!.video.first().id)
        assertEquals(30280, dash.audio!!.first().id)
        assertEquals(0, dash.audio!!.first().width)
        assertEquals(0, dash.audio!!.first().height)
        assertEquals("", dash.audio!!.first().frame_rate)
    }
}
