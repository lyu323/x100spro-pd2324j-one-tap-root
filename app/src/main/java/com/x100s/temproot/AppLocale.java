package com.x100s.temproot;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.util.Locale;

/** 保存并应用 App 内的中英文选择。 */
final class AppLocale {
    static final String ZH = "zh";
    static final String EN = "en";
    private static final String PREFS = "x100sroot";
    private static final String KEY = "language";

    private AppLocale() {}

    static String current(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String saved = prefs.getString(KEY, null);
        if (EN.equals(saved) || ZH.equals(saved)) return saved;
        String systemLanguage = context.getResources().getConfiguration()
                .getLocales().get(0).getLanguage();
        return Locale.ENGLISH.getLanguage().equals(systemLanguage) ? EN : ZH;
    }

    static boolean isEnglish(Context context) {
        return EN.equals(current(context));
    }

    static Context wrap(Context base) {
        Configuration configuration = new Configuration(base.getResources().getConfiguration());
        configuration.setLocale(Locale.forLanguageTag(current(base)));
        return base.createConfigurationContext(configuration);
    }

    static void toggle(Context context) {
        String next = isEnglish(context) ? ZH : EN;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, next).apply();
    }
}
