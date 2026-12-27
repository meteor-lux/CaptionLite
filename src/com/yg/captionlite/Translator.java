package com.yg.captionlite;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Tiny free translation client backed by MyMemory.
 * No API key is needed. The anonymous quota is enough for short subtitle sentences.
 *
 * Japanese uses the Traditional Chinese target which gives noticeably better
 * results on MyMemory; Android's ICU transliterator then converts it to Simplified.
 */
final class Translator {
    private Translator() {}

    static String translate(String text, String langPair) throws IOException {
        if (text == null) throw new IOException("empty text");
        text = text.trim();
        if (text.isEmpty()) return "";
        // MyMemory limits the query size; subtitle segments are short, but cut long ones.
        if (text.length() > 120) text = text.substring(0, 120);

        String urlStr = "https://api.mymemory.translated.net/get?q="
                + URLEncoder.encode(text, "UTF-8")
                + "&langpair=" + URLEncoder.encode(langPair, "UTF-8");

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(9000);
        conn.setRequestProperty("User-Agent", "CaptionLite/0.2 (Android)");
        conn.setRequestProperty("Accept", "application/json");

        try {
            int code = conn.getResponseCode();
            InputStream in = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) throw new IOException("HTTP " + code);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            in.close();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);

            JSONObject json = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            JSONObject rd = json.optJSONObject("responseData");
            String result = rd != null ? rd.optString("translatedText", "") : "";
            if (result == null) result = "";
            result = result.trim();
            if (result.isEmpty() || result.contains("MYMEMORY WARNING")) {
                throw new IOException("translation unavailable");
            }
            if ("ja|zh-TW".equals(langPair)) result = toSimplified(result);
            return result;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("translation parse error: " + e.getMessage());
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Convert Traditional Chinese to Simplified Chinese with Android's ICU data.
     * api 29+ exposes android.icu.text.Transliterator; reflection keeps older
     * Android versions from failing verification. When unavailable the original
     * text is returned.
     */
    private static String toSimplified(String text) {
        try {
            Class<?> cls = Class.forName("android.icu.text.Transliterator");
            Object trans = cls.getMethod("getInstance", String.class)
                    .invoke(null, "Traditional-Simplified");
            Object out = cls.getMethod("transliterate", String.class).invoke(trans, text);
            if (out instanceof String) return (String) out;
        } catch (Throwable ignored) {
        }
        return text;
    }
}
