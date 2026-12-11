package com.openframe.player;

import android.content.Context;
import android.net.Uri;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Builds translated, time-windowed voice cues without uploading the selected media. */
public final class OfflineAutoDubProcessor {
    private final Context appContext;

    public OfflineAutoDubProcessor(Context context) {
        appContext = context.getApplicationContext();
    }

    public List<OfflineWhisperTranscriber.SpeechCue> process(
            Uri mediaUri,
            String targetLanguage,
            boolean wifiOnly,
            Listener listener,
            OfflineWhisperModelRepository.CancellationSignal cancelled) throws Exception {
        if (mediaUri == null) {
            throw new IllegalArgumentException("Choose a video or audio file first.");
        }
        checkCancelled(cancelled);

        OfflineWhisperModelRepository models = new OfflineWhisperModelRepository(appContext);
        notifyStatus(listener, "Preparing the offline speech model…");
        OfflineWhisperModelRepository.ModelFiles files = models.ensureAvailable(
                (completed, total, currentFile) -> {
                    if (listener != null) {
                        listener.onModelDownloadProgress(completed, total, currentFile);
                    }
                }, cancelled, wifiOnly);

        notifyStatus(listener, "Transcribing on this device…");
        OfflineWhisperTranscriber transcriber = new OfflineWhisperTranscriber();
        List<OfflineWhisperTranscriber.SpeechCue> cues = new ArrayList<>();
        try (OfflineWhisperTranscriber.Session session = transcriber.openSession(files)) {
            new MediaAudioDecoder().decode(appContext, mediaUri,
                    (samples, startMs, endMs) -> {
                        checkCancelled(cancelled);
                        OfflineWhisperTranscriber.SpeechCue cue = session.transcribeWindow(
                                samples, startMs, endMs);
                        if (cue != null) {
                            cues.add(cue);
                            if (listener != null) {
                                listener.onTranscriptionProgress(cues.size(), startMs, endMs);
                            }
                        }
                    },
                    (positionUs, durationUs) -> {
                        if (listener != null) {
                            listener.onAudioDecodeProgress(positionUs, durationUs);
                        }
                    }, cancelled);
        }

        checkCancelled(cancelled);
        if (cues.isEmpty()) {
            throw new IOException("No speech was recognized in this media file.");
        }

        notifyStatus(listener, "Preparing the local translation model…");
        List<String> englishTexts = new ArrayList<>(cues.size());
        for (OfflineWhisperTranscriber.SpeechCue cue : cues) {
            englishTexts.add(cue.englishText);
        }
        LocalOnDeviceTranslator translator = new LocalOnDeviceTranslator();
        List<String> translated = translator.translateEnglish(englishTexts, targetLanguage, wifiOnly,
                new LocalOnDeviceTranslator.ProgressListener() {
                    @Override
                    public void onStatus(String status) {
                        notifyStatus(listener, status);
                    }

                    @Override
                    public void onProgress(int completed, int total) {
                        if (listener != null) {
                            listener.onTranslationProgress(completed, total);
                        }
                    }
                });

        if (translated.size() != cues.size()) {
            throw new IOException("The translation engine returned an incomplete cue list.");
        }
        for (int i = 0; i < cues.size(); i++) {
            cues.get(i).translatedText = translated.get(i);
        }
        return cues;
    }

    private static void checkCancelled(OfflineWhisperModelRepository.CancellationSignal cancelled)
            throws IOException {
        if (cancelled != null && cancelled.isCancelled()) {
            throw new IOException("Offline dubbing cancelled.");
        }
    }

    private static void notifyStatus(Listener listener, String status) {
        if (listener != null) {
            listener.onStatus(status);
        }
    }

    public interface Listener {
        void onStatus(String status);
        void onModelDownloadProgress(long completedBytes, long totalBytes, String currentFile);
        void onAudioDecodeProgress(long positionUs, long durationUs);
        void onTranscriptionProgress(int completedCues, long startMs, long endMs);
        void onTranslationProgress(int completedCues, int totalCues);
    }
}
