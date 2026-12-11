package com.openframe.player;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.nl.translate.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** On-device English-to-target translation. It makes no per-translation cloud API request. */
public final class LocalOnDeviceTranslator {
    public static final String TARGET_HINDI = TranslateLanguage.HINDI;
    public static final String TARGET_GUJARATI = TranslateLanguage.GUJARATI;

    public List<String> translateEnglish(List<String> texts, String targetLanguage,
                                         boolean wifiOnly, ProgressListener listener) throws Exception {
        if (!TARGET_HINDI.equals(targetLanguage) && !TARGET_GUJARATI.equals(targetLanguage)) {
            throw new IllegalArgumentException("Choose Hindi or Gujarati as the dubbing language.");
        }

        TranslatorOptions options = new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(targetLanguage)
                .build();
        Translator translator = Translation.getClient(options);
        try {
            if (listener != null) {
                listener.onStatus("Checking the local translation model…");
            }
            DownloadConditions.Builder conditions = new DownloadConditions.Builder();
            if (wifiOnly) {
                conditions.requireWifi();
            }
            Tasks.await(translator.downloadModelIfNeeded(conditions.build()), 15, TimeUnit.MINUTES);

            List<String> translated = new ArrayList<>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                String text = texts.get(i) == null ? "" : texts.get(i).trim();
                if (text.isEmpty()) {
                    translated.add("");
                } else {
                    translated.add(Tasks.await(translator.translate(text), 60, TimeUnit.SECONDS));
                }
                if (listener != null) {
                    listener.onProgress(i + 1, texts.size());
                }
            }
            return translated;
        } finally {
            translator.close();
        }
    }

    public interface ProgressListener {
        void onStatus(String status);
        void onProgress(int completed, int total);
    }
}
