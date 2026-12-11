package com.openframe.player;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Runs multilingual Whisper locally and asks it to return English translation text. */
public final class OfflineWhisperTranscriber {
    public static final int SAMPLE_RATE = 16_000;
    private static final int WINDOW_SECONDS = 10;

    public Session openSession(OfflineWhisperModelRepository.ModelFiles modelFiles) throws IOException {
        if (modelFiles == null || !modelFiles.encoder.isFile() || !modelFiles.decoder.isFile()
                || !modelFiles.tokens.isFile()) {
            throw new IOException("The offline speech model is incomplete. Download it before transcription.");
        }

        OfflineWhisperModelConfig whisper = new OfflineWhisperModelConfig();
        whisper.setEncoder(modelFiles.encoder.getAbsolutePath());
        whisper.setDecoder(modelFiles.decoder.getAbsolutePath());
        whisper.setLanguage(""); // Empty language lets multilingual Whisper detect the spoken language.
        whisper.setTask("translate"); // Whisper's local translation task produces English text.
        whisper.setEnableTokenTimestamps(true);
        whisper.setEnableSegmentTimestamps(true);

        OfflineModelConfig model = new OfflineModelConfig();
        model.setWhisper(whisper);
        model.setTokens(modelFiles.tokens.getAbsolutePath());
        model.setModelType("whisper");
        model.setNumThreads(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors())));
        model.setProvider("cpu");

        OfflineRecognizerConfig config = new OfflineRecognizerConfig();
        config.setModelConfig(model);
        try {
            return new Session(new OfflineRecognizer(null, config));
        } catch (RuntimeException error) {
            throw new IOException("Could not start the offline speech model on this device.", error);
        }
    }

    public List<SpeechCue> transcribeEnglish(float[] monoPcm16k,
                                             OfflineWhisperModelRepository.ModelFiles modelFiles,
                                             ProgressListener listener,
                                             OfflineWhisperModelRepository.CancellationSignal cancelled)
            throws IOException {
        if (monoPcm16k == null || monoPcm16k.length == 0) {
            return new ArrayList<>();
        }
        int windowSamples = WINDOW_SECONDS * SAMPLE_RATE;
        int chunkCount = (monoPcm16k.length + windowSamples - 1) / windowSamples;
        List<SpeechCue> cues = new ArrayList<>();
        try (Session session = openSession(modelFiles)) {
            for (int chunkIndex = 0; chunkIndex < chunkCount; chunkIndex++) {
                if (cancelled != null && cancelled.isCancelled()) {
                    throw new IOException("Offline transcription cancelled.");
                }
                int start = chunkIndex * windowSamples;
                int end = Math.min(monoPcm16k.length, start + windowSamples);
                float[] window = Arrays.copyOfRange(monoPcm16k, start, end);
                SpeechCue cue = session.transcribeWindow(window,
                        (long) start * 1000L / SAMPLE_RATE,
                        (long) end * 1000L / SAMPLE_RATE);
                if (cue != null) {
                    cues.add(cue);
                }
                if (listener != null) {
                    listener.onProgress(chunkIndex + 1, chunkCount);
                }
            }
        }
        return cues;
    }

    public interface ProgressListener {
        void onProgress(int completedWindows, int totalWindows);
    }

    public static final class Session implements AutoCloseable {
        private final OfflineRecognizer recognizer;
        private boolean closed;

        private Session(OfflineRecognizer recognizer) {
            this.recognizer = recognizer;
        }

        public SpeechCue transcribeWindow(float[] monoPcm16k, long startMs, long endMs) throws IOException {
            if (closed) {
                throw new IOException("The offline speech session has already closed.");
            }
            if (monoPcm16k == null || monoPcm16k.length == 0) {
                return null;
            }
            OfflineStream stream = recognizer.createStream();
            try {
                stream.acceptWaveform(monoPcm16k, SAMPLE_RATE);
                recognizer.decode(stream);
                OfflineRecognizerResult result = recognizer.getResult(stream);
                String text = result.getText() == null ? "" : result.getText().trim();
                return text.isEmpty() ? null : new SpeechCue(startMs, endMs, text);
            } catch (RuntimeException error) {
                throw new IOException("Offline speech recognition failed for an audio segment.", error);
            } finally {
                stream.release();
            }
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                recognizer.release();
            }
        }
    }

    public static final class SpeechCue {
        public final long startMs;
        public final long endMs;
        public final String englishText;
        public String translatedText;

        SpeechCue(long startMs, long endMs, String englishText) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.englishText = englishText;
            this.translatedText = "";
        }
    }
}
