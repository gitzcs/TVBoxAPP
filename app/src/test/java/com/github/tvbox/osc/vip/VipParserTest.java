package com.github.tvbox.osc.vip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import xyz.doikki.videoplayer.exo.ExoMediaSourceHelper;

/**
 * VIP 视频链接解析纯函数与加密协议单元测试。
 */
public class VipParserTest {

    @Test
    public void recognizesMajorPlatformsFromUserscript() {
        assertEquals("腾讯视频", VipPlatform.matchPlatformName("https://v.qq.com/x/cover/mzc002001bk7moh/a4103peho1d.html"));
        assertTrue(VipPlatform.isSupportedVipPage("https://v.qq.com/x/cover/mzc002001bk7moh/a4103peho1d.html"));
        assertEquals("腾讯视频", VipPlatform.matchPlatformName("https://m.v.qq.com/x/m/play?vid=a4103peho1d"));
        assertTrue(VipPlatform.isSupportedVipPage("https://m.v.qq.com/x/m/play?vid=a4103peho1d"));

        assertEquals("爱奇艺", VipPlatform.matchPlatformName("https://www.iqiyi.com/v_19rr7f4600.html"));
        assertTrue(VipPlatform.isSupportedVipPage("https://www.iqiyi.com/v_19rr7f4600.html"));

        assertEquals("优酷视频", VipPlatform.matchPlatformName("https://v.youku.com/v_show/id_XNjAx.html"));
        assertTrue(VipPlatform.isSupportedVipPage("https://v.youku.com/v_show/id_XNjAx.html"));

        assertEquals("芒果TV", VipPlatform.matchPlatformName("https://www.mgtv.com/b/12345/67890.html"));
        assertTrue(VipPlatform.isSupportedVipPage("https://www.mgtv.com/b/12345/67890.html"));

        assertEquals("哔哩哔哩", VipPlatform.matchPlatformName("https://www.bilibili.com/bangumi/play/ss28228"));
        assertTrue(VipPlatform.isSupportedVipPage("https://www.bilibili.com/bangumi/play/ss28228"));

        assertEquals("搜狐视频", VipPlatform.matchPlatformName("https://tv.sohu.com/v/MjAyN.html"));
        assertEquals("PPTV", VipPlatform.matchPlatformName("https://v.pptv.com/show/abc.html"));
        assertEquals("1905电影网", VipPlatform.matchPlatformName("https://www.1905.com/play/12345.shtml"));
        assertEquals("", VipPlatform.matchPlatformName("https://example.com/a.html"));
        assertFalse(VipPlatform.isSupportedVipPage("https://example.com/a.html"));
    }

    @Test
    public void extractsAndNormalizesUrlFromShareText() {
        String shareText = "【庆余年第二季】https://v.qq.com/x/cover/mzc002001bk7moh/a4103peho1d.html，复制打开腾讯视频观看！";
        assertEquals("https://v.qq.com/x/cover/mzc002001bk7moh/a4103peho1d.html",
                VipUrlParser.extractUrl(shareText));

        String coverWithVid = "https://v.qq.com/x/cover/mzc002001bk7moh.html?vid=a4103peho1d&ptag=1";
        assertEquals("https://v.qq.com/x/cover/mzc002001bk7moh/a4103peho1d.html",
                VipUrlParser.normalizePlatformUrl(coverWithVid));
    }

    @Test
    public void detectsDirectStreamAndFormatKind() {
        assertTrue(VipUrlParser.isDirectStreamUrl("https://cdn.example.com/live/index.m3u8?token=abc"));
        assertTrue(VipUrlParser.isDirectStreamUrl("https://cdn.example.com/vod/movie.mp4"));
        assertTrue(VipUrlParser.isDirectStreamUrl("https://cdn.example.com/stream/manifest.mpd"));
        assertFalse(VipUrlParser.isDirectStreamUrl("https://v.qq.com/x/cover/abc/def.html"));
        assertFalse(VipUrlParser.isDirectStreamUrl("https://aibox.eu.org/?url=https://cdn.example.com/a.m3u8"));

        assertEquals("hls", VipUrlParser.inferFormatKind("https://svip.example.com/a.m3u8?x=1", ""));
        assertEquals("hls", VipUrlParser.inferFormatKind("https://svip.example.com/x", "hls"));
        assertEquals("dash", VipUrlParser.inferFormatKind("https://cdn.example.com/a.mpd", ""));
        assertEquals("mp4", VipUrlParser.inferFormatKind("https://cdn.example.com/a.mp4", ""));
    }

    @Test
    public void extractsApiBaseFromAiboxHtmlAndRoundTripsBase64Url() {
        String encoded = VipParseClient.base64UrlNoPad(
                "https://rock-star-gta6-v1.aibox.eu.org/gta6_api/".getBytes(Charset.forName("UTF-8")));
        String html = "<head><meta name=\"x-r2\" content=\"" + encoded + "\"></head>";
        assertEquals("https://rock-star-gta6-v1.aibox.eu.org/gta6_api",
                VipParseClient.extractApiBaseFromHtml(html));

        byte[] raw = new byte[65];
        raw[0] = 0x04;
        for (int i = 1; i < 65; i++) raw[i] = (byte) (i * 3);
        String b64 = VipParseClient.base64UrlNoPad(raw);
        assertFalse(b64.contains("="));
        assertFalse(b64.contains("+"));
        assertFalse(b64.contains("/"));
        assertTrue(Arrays.equals(raw, VipParseClient.decodeBase64Url(b64)));
    }

    @Test
    public void hkdfMatchesRfc5869TestCase1() throws Exception {
        // RFC 5869 Appendix A.1 (first 32 bytes OKM)
        byte[] ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b");
        byte[] salt = hex("000102030405060708090a0b0c");
        byte[] info = hex("f0f1f2f3f4f5f6f7f8f9");
        byte[] okm = VipParseClient.hkdfSha256(ikm, salt, info, 32);
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf", toHex(okm));
    }

    @Test
    public void decodesEncryptedAndGzippedSoPlayerResponses() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair clientKp = kpg.generateKeyPair();

        String sampleJson = "{\"platform\":\"qq\",\"line\":{\"id\":1,\"label\":\"官方A\",\"selected\":true,"
                + "\"url\":\"https://svip.example.com/video/index.m3u8?auth_key=1\",\"url_kind\":\"hls\"},"
                + "\"line_options\":[{\"id\":1,\"label\":\"官方A\",\"selected\":true,"
                + "\"url\":\"https://svip.example.com/video/index.m3u8?auth_key=1\",\"url_kind\":\"hls\"}],"
                + "\"episode_ref\":\"e1_test\"}";

        // flag=0 明文加密体
        byte[] encPlain = encryptSoServerPayload((byte) 0, sampleJson.getBytes(Charset.forName("UTF-8")), clientKp);
        String decodedPlain = VipParseClient.decodeSoPlayerResponse(encPlain, clientKp);
        assertEquals(sampleJson, decodedPlain);

        // flag=1 gzip 加密体
        ByteArrayOutputStream gzBuf = new ByteArrayOutputStream();
        GZIPOutputStream gos = new GZIPOutputStream(gzBuf);
        gos.write(sampleJson.getBytes(Charset.forName("UTF-8")));
        gos.close();
        byte[] encGzip = encryptSoServerPayload((byte) 1, gzBuf.toByteArray(), clientKp);
        String decodedGzip = VipParseClient.decodeSoPlayerResponse(encGzip, clientKp);
        assertEquals(sampleJson, decodedGzip);

        // 验证完整 JSON 提取与 TVBox-Format 注入
        VipParseClient.ParseResult res = VipParseClient.parseAiboxResponse(
                "https://v.qq.com/x/cover/mzc002001bk7moh/a4103peho1d.html", 200, decodedPlain);
        assertTrue(res.ok);
        assertEquals("https://svip.example.com/video/index.m3u8?auth_key=1", res.url);
        assertEquals("hls", res.urlKind);
        assertEquals("hls", res.headers.get(ExoMediaSourceHelper.HEADER_FORMAT));
        assertEquals("aibox · 官方A", res.lineLabel);
        assertEquals("qq", res.platform);
        assertEquals("e1_test", res.episodeRef);
        assertNotNull(res.headers.get("User-Agent"));
    }

    @Test
    public void parsesAiboxErrorAndGenericJson() {
        VipParseClient.ParseResult err = VipParseClient.parseAiboxResponse(
                "https://v.qq.com/x/cover/a/b.html", 400,
                "{\"error\":{\"code\":\"no_parser\",\"message\":\"暂不支持该站点\"}}");
        assertFalse(err.ok);
        assertEquals("暂不支持该站点", err.message);

        VipParseClient.ParseResult generic = VipParseClient.parseGenericJson(
                "https://www.bilibili.com/bangumi/play/ss28228", "测试JSON线",
                "{\"code\":200,\"data\":{\"url\":\"https://cdn.example.com/play/ep1.m3u8\","
                        + "\"header\":{\"Referer\":\"https://www.bilibili.com/\"}}}");
        assertTrue(generic.ok);
        assertEquals("https://cdn.example.com/play/ep1.m3u8", generic.url);
        assertEquals("hls", generic.headers.get(ExoMediaSourceHelper.HEADER_FORMAT));
        assertEquals("https://www.bilibili.com/", generic.headers.get("Referer"));
    }

    /** 模拟服务端用客户端公钥生成 application/vnd.soplayer.v1 加密响应体。 */
    private static byte[] encryptSoServerPayload(byte flag, byte[] plain, KeyPair clientKp) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair serverKp = kpg.generateKeyPair();

        javax.crypto.KeyAgreement ka = javax.crypto.KeyAgreement.getInstance("ECDH");
        ka.init(serverKp.getPrivate());
        ka.doPhase(clientKp.getPublic(), true);
        byte[] shared = ka.generateSecret();
        byte[] aesKey = VipParseClient.hkdfSha256(shared, new byte[0],
                "SoPlayer response v1".getBytes(Charset.forName("UTF-8")), 32);

        byte[] srvPub = VipParseClient.encodeUncompressedPoint(
                ((java.security.interfaces.ECPublicKey) serverKp.getPublic()).getW());
        byte[] iv = new byte[12];
        for (int i = 0; i < 12; i++) iv[i] = (byte) (i + 1);

        byte[] aad = new byte[78];
        aad[0] = flag;
        System.arraycopy(srvPub, 0, aad, 1, 65);
        System.arraycopy(iv, 0, aad, 66, 12);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad);
        byte[] ct = cipher.doFinal(plain);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(aad);
        out.write(ct);
        return out.toByteArray();
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
