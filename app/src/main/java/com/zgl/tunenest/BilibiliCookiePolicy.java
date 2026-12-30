// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from AlgerMusicPlayer Android 7d4bcc1, BilibiliCookiePolicy.java.
// TuneNest 2026-12-17: only keep read-only login information; reject conflicting values.
package com.zgl.tunenest;

import java.io.IOException;

final class BilibiliCookiePolicy {
    private BilibiliCookiePolicy() {}

    static String requireAccountCookie(String input) throws IOException {
        String raw = input.trim();
        if (raw.length() > 32768 || raw.indexOf('\r') >= 0 || raw.indexOf('\n') >= 0)
            throw new IOException("请仅粘贴一行 B 站 Cookie");
        if (raw.regionMatches(true, 0, "Cookie:", 0, 7)) raw = raw.substring(7).trim();
        String session = null;
        for (String segment : raw.split(";")) {
            int equals = segment.indexOf('=');
            if (equals <= 0) continue;
            String name = segment.substring(0, equals).trim();
            if (!name.equals("SESSDATA")) continue;
            String value = segment.substring(equals + 1).trim();
            if (value.isEmpty()) continue;
            if (value.length() > 4096 || !value.matches("[\\x21-\\x7E]+") || value.matches(".*[\\\"\\\\,;].*"))
                throw new IOException("Cookie 格式无效，请重新复制");
            if (session != null && !session.equals(value))
                throw new IOException("请只粘贴一个 B 站账号的 Cookie");
            session = value;
        }
        if (session == null) throw new IOException("缺少 SESSDATA，请复制 B 站登录后的 Cookie");
        return "SESSDATA=" + session;
    }
}
