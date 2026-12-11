package com.openframe.player;

import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import androidx.media3.common.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Schedules Android's installed offline TTS voice against the player's media position. */
public final class OfflineDubPlaybackController implements Player.Listener {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
        }
    };

    private Player player;
    private TextToSpeech textToSpeech;
    private List<OfflineWhisperTranscriber.SpeechCue> cues = new ArrayList<>();
    private CueListener cueListener;
    private int cueIndex;
    private float previousVolume = 1.0f;
    private boolean active;
    private long lastPositionMs;

    public void start(Player player, TextToSpeech tts,
                      List<OfflineWhisperTranscriber.SpeechCue> speechCues,
                      Locale targetLocale, CueListener listener) {
        stop();
        if (player == null || tts == null || speechCues == null || speechCues.isEmpty()) {
            throw new IllegalArgumentException("The player, TTS engine, and translated cues are required.");
        }
        Voice voice = findOfflineVoice(tts, targetLocale);
        if (voice == null) {
            throw new IllegalStateException("No offline voice is installed for " + targetLocale.getDisplayName() + ".");
        }
        int languageStatus = tts.setLanguage(targetLocale);
        if (languageStatus == TextToSpeech.LANG_MISSING_DATA
                || languageStatus == TextToSpeech.LANG_NOT_SUPPORTED) {
            throw new IllegalStateException("Install offline voice data for " + targetLocale.getDisplayName() + ".");
        }
        tts.setVoice(voice);
        tts.setSpeechRate(1.0f);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) { }

            @Override
            public void onDone(String utteranceId) { }

            @Override
            public void onError(String utteranceId) { }
        });

        this.player = player;
        this.textToSpeech = tts;
        this.cues = new ArrayList<>(speechCues);
        this.cueListener = listener;
        this.previousVolume = player.getVolume();
        this.cueIndex = 0;
        this.lastPositionMs = player.getCurrentPosition();
        this.active = true;
        player.addListener(this);
        player.setVolume(Math.min(previousVolume, 0.18f));
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    public void stop() {
        handler.removeCallbacks(ticker);
        if (textToSpeech != null) {
            textToSpeech.stop();
        }
        if (player != null) {
            player.removeListener(this);
            player.setVolume(previousVolume);
        }
        if (active && cueListener != null) {
            cueListener.onStopped();
        }
        active = false;
        player = null;
        textToSpeech = null;
        cueListener = null;
        cues = new ArrayList<>();
        cueIndex = 0;
    }

    public boolean isActive() {
        return active;
    }

    public static boolean hasOfflineVoice(TextToSpeech tts, Locale targetLocale) {
        if (tts == null || targetLocale == null) {
            return false;
        }
        int languageStatus = tts.isLanguageAvailable(targetLocale);
        return languageStatus != TextToSpeech.LANG_MISSING_DATA
                && languageStatus != TextToSpeech.LANG_NOT_SUPPORTED
                && findOfflineVoice(tts, targetLocale) != null;
    }

    @Override
    public void onPositionDiscontinuity(Player.PositionInfo oldPosition,
                                       Player.PositionInfo newPosition,
                                       int reason) {
        if (active && Math.abs(newPosition.positionMs - oldPosition.positionMs) > 500L) {
            textToSpeech.stop();
            cueIndex = findCueIndex(newPosition.positionMs);
        }
    }

    @Override
    public void onPlaybackStateChanged(int playbackState) {
        if (active && playbackState == Player.STATE_ENDED) {
            stop();
        }
    }

    @Override
    public void onIsPlayingChanged(boolean isPlaying) {
        if (active && !isPlaying && player != null && !player.getPlayWhenReady()) {
            textToSpeech.stop();
        }
    }

    private void tick() {
        if (!active || player == null || textToSpeech == null) {
            return;
        }
        if (player.getPlayWhenReady() && player.getPlaybackState() == Player.STATE_READY) {
            long position = player.getCurrentPosition();
            if (Math.abs(position - lastPositionMs) > 2_000L) {
                textToSpeech.stop();
                cueIndex = findCueIndex(position);
            }
            lastPositionMs = position;

            while (cueIndex < cues.size() && cues.get(cueIndex).endMs + 1_000L < position) {
                cueIndex++;
            }
            if (cueIndex < cues.size()) {
                OfflineWhisperTranscriber.SpeechCue cue = cues.get(cueIndex);
                if (cue.startMs <= position + 250L && cue.endMs >= position - 1_500L) {
                    String text = cue.translatedText == null ? "" : cue.translatedText.trim();
                    cueIndex++;
                    if (!text.isEmpty()) {
                        textToSpeech.speak(text, TextToSpeech.QUEUE_ADD, null,
                                "openframe-dub-" + cue.startMs);
                        if (cueListener != null) {
                            cueListener.onCueStarted(text, cue.startMs, cue.endMs);
                        }
                    }
                }
            }
        }
        handler.postDelayed(ticker, 100L);
    }

    private int findCueIndex(long positionMs) {
        for (int i = 0; i < cues.size(); i++) {
            if (cues.get(i).endMs + 500L >= positionMs) {
                return i;
            }
        }
        return cues.size();
    }

    private static Voice findOfflineVoice(TextToSpeech tts, Locale targetLocale) {
        Set<Voice> voices = tts.getVoices();
        if (voices == null) {
            return null;
        }
        Voice best = null;
        for (Voice voice : voices) {
            if (voice == null || voice.isNetworkConnectionRequired()) {
                continue;
            }
            Locale voiceLocale = voice.getLocale();
            if (voiceLocale != null && voiceLocale.getLanguage().equals(targetLocale.getLanguage())) {
                if (best == null || voice.getQuality() > best.getQuality()) {
                    best = voice;
                }
            }
        }
        return best;
    }

    public interface CueListener {
        void onCueStarted(String translatedText, long startMs, long endMs);
        void onStopped();
    }
}
