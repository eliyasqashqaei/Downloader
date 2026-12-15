package com.eliyas.universaldownloader;

import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small UI/format helpers. */
public final class Ui {

    private static final char[] FA_DIGITS = {'۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹'};
    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s\"'<>]+");
    private static final Pattern SPOTIFY_PATTERN = Pattern.compile("spotify:(?:track|album|playlist):[A-Za-z0-9]+");

    private Ui() {
    }

    /** Apply the Persian font to every TextView in the tree; keeps bold style. */
    public static void applyFonts(View root, Typeface regular, Typeface bold) {
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            Typeface current = tv.getTypeface();
            boolean isBold = current != null && current.isBold();
            tv.setTypeface(isBold ? bold : regular);
        } else if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                applyFonts(group.getChildAt(i), regular, bold);
            }
        }
    }

    /** Replace ASCII digits with Persian digits. */
    public static String fa(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(FA_DIGITS[c - '0']);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return fa(String.valueOf(bytes)) + " بایت";
        double kb = bytes / 1024.0;
        if (kb < 1024) return fa(String.format(Locale.US, "%.0f", kb)) + " کیلوبایت";
        double mb = kb / 1024.0;
        if (mb < 1024) return fa(String.format(Locale.US, "%.1f", mb)) + " مگابایت";
        return fa(String.format(Locale.US, "%.2f", mb / 1024.0)) + " گیگابایت";
    }

    public static String formatDuration(long seconds) {
        if (seconds < 0) return "--:--";
        if (seconds >= 3600) {
            return fa(String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, (seconds % 3600) / 60, seconds % 60));
        }
        long m = seconds / 60;
        long s = seconds % 60;
        return fa(String.format(Locale.US, "%02d:%02d", m, s));
    }

    /** Download speed, e.g. "۱٫۲ مگابایت/ثانیه". */
    public static String formatSpeed(double bytesPerSecond) {
        if (bytesPerSecond <= 0) return "";
        if (bytesPerSecond < 1024) return fa(String.format(Locale.US, "%.0f", bytesPerSecond)) + " بایت/ثانیه";
        double kb = bytesPerSecond / 1024.0;
        if (kb < 1024) return fa(String.format(Locale.US, "%.0f", kb)) + " کیلوبایت/ثانیه";
        return fa(String.format(Locale.US, "%.1f", kb / 1024.0)) + " مگابایت/ثانیه";
    }

    public static String formatTime(long millis) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US);
        return fa(f.format(new Date(millis)));
    }

    /** Find the first web link (or spotify:track link) inside shared text. */
    public static String extractUrl(String text) {
        if (text == null) return null;
        Matcher m = URL_PATTERN.matcher(text);
        if (m.find()) {
            String u = m.group();
            String trailing = ".,;:!?)]}»،؛";
            while (u.length() > 0 && trailing.indexOf(u.charAt(u.length() - 1)) >= 0) {
                u = u.substring(0, u.length() - 1);
            }
            return u;
        }
        Matcher s = SPOTIFY_PATTERN.matcher(text);
        if (s.find()) return s.group();
        return null;
    }
}
