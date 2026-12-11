package com.openframe.player;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Decodes only the selected media's audio track and emits bounded mono PCM chunks. */
public final class MediaAudioDecoder {
    private static final long CODEC_TIMEOUT_US = 10_000L;
    private static final int CHUNK_SECONDS = 10;

    public void decode(Context context, Uri mediaUri, ChunkListener chunkListener,
                       ProgressListener progressListener,
                       OfflineWhisperModelRepository.CancellationSignal cancelled) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        boolean decoderStarted = false;
        try {
            extractor.setDataSource(context, mediaUri, null);
            int audioTrack = findAudioTrack(extractor);
            if (audioTrack < 0) {
                throw new IOException("This media file does not contain an audio track.");
            }
            MediaFormat inputFormat = extractor.getTrackFormat(audioTrack);
            String mime = inputFormat.getString(MediaFormat.KEY_MIME);
            if (mime == null) {
                throw new IOException("The audio format could not be identified.");
            }
            long durationUs = inputFormat.containsKey(MediaFormat.KEY_DURATION)
                    ? inputFormat.getLong(MediaFormat.KEY_DURATION) : 0L;
            extractor.selectTrack(audioTrack);
            decoder = MediaCodec.createDecoderByType(mime);
            decoder.configure(inputFormat, null, null, 0);
            decoder.start();
            decoderStarted = true;

            ChunkWriter chunkWriter = new ChunkWriter(chunkListener);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputEnded = false;
            boolean outputEnded = false;
            int sampleRate = inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 0;
            int channelCount = inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 0;
            int pcmEncoding = AudioFormat.ENCODING_PCM_16BIT;
            double resamplePosition = 0.0;

            while (!outputEnded) {
                checkCancelled(cancelled);
                if (!inputEnded) {
                    int inputIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US);
                    if (inputIndex >= 0) {
                        ByteBuffer inputBuffer = decoder.getInputBuffer(inputIndex);
                        if (inputBuffer == null) {
                            throw new IOException("The audio decoder did not provide an input buffer.");
                        }
                        inputBuffer.clear();
                        int sampleSize = extractor.readSampleData(inputBuffer, 0);
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, 0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEnded = true;
                        } else {
                            long presentationTimeUs = Math.max(0L, extractor.getSampleTime());
                            decoder.queueInputBuffer(inputIndex, 0, sampleSize, presentationTimeUs, 0);
                            extractor.advance();
                        }
                    }
                }

                int outputIndex = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US);
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outputFormat = decoder.getOutputFormat();
                    if (outputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (outputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channelCount = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                    if (Build.VERSION.SDK_INT >= 24 && outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    }
                    resamplePosition = 0.0;
                } else if (outputIndex >= 0) {
                    ByteBuffer outputBuffer = decoder.getOutputBuffer(outputIndex);
                    if (outputBuffer == null) {
                        decoder.releaseOutputBuffer(outputIndex, false);
                        throw new IOException("The audio decoder returned an empty buffer.");
                    }
                    if (info.size > 0) {
                        if (sampleRate <= 0 || channelCount <= 0) {
                            decoder.releaseOutputBuffer(outputIndex, false);
                            throw new IOException("The decoded audio format is incomplete.");
                        }
                        outputBuffer.position(info.offset);
                        outputBuffer.limit(info.offset + info.size);
                        float[] mono = decodeMono(outputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN),
                                channelCount, pcmEncoding);
                        resamplePosition = resampleIntoChunks(mono, sampleRate, resamplePosition, chunkWriter);
                    }
                    decoder.releaseOutputBuffer(outputIndex, false);
                    if (progressListener != null && durationUs > 0L) {
                        progressListener.onProgress(Math.min(info.presentationTimeUs, durationUs), durationUs);
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputEnded = true;
                    }
                }
            }
            chunkWriter.flush();
        } catch (IOException error) {
            throw error;
        } catch (Exception error) {
            throw new IOException("Could not decode audio from the selected media.", error);
        } finally {
            if (decoder != null) {
                if (decoderStarted) {
                    try {
                        decoder.stop();
                    } catch (RuntimeException ignored) {
                        // The decoder can already be stopped after a device codec error.
                    }
                }
                decoder.release();
            }
            extractor.release();
        }
    }

    private static int findAudioTrack(MediaExtractor extractor) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                return i;
            }
        }
        return -1;
    }

    private static float[] decodeMono(ByteBuffer buffer, int channels, int encoding) throws IOException {
        int bytesPerSample = encoding == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
        int frameBytes = bytesPerSample * channels;
        int frames = buffer.remaining() / frameBytes;
        if (frames <= 0) {
            return new float[0];
        }
        float[] mono = new float[frames];
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        for (int frame = 0; frame < frames; frame++) {
            double sum = 0.0;
            for (int channel = 0; channel < channels; channel++) {
                float sample;
                if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                    sample = buffer.getFloat();
                } else {
                    sample = buffer.getShort() / 32768.0f;
                }
                sum += Math.max(-1.0f, Math.min(1.0f, sample));
            }
            mono[frame] = (float) (sum / channels);
        }
        return mono;
    }

    private static double resampleIntoChunks(float[] input, int inputRate, double nextPosition,
                                              ChunkWriter writer) throws IOException {
        if (input.length < 2 || inputRate == OfflineWhisperTranscriber.SAMPLE_RATE) {
            for (float sample : input) {
                writer.add(sample);
            }
            return 0.0;
        }
        double step = (double) inputRate / OfflineWhisperTranscriber.SAMPLE_RATE;
        while (nextPosition < input.length) {
            int lower = (int) nextPosition;
            int upper = Math.min(lower + 1, input.length - 1);
            float fraction = (float) (nextPosition - lower);
            float sample = input[lower] * (1.0f - fraction) + input[upper] * fraction;
            writer.add(sample);
            nextPosition += step;
        }
        return nextPosition - input.length;
    }

    private static void checkCancelled(OfflineWhisperModelRepository.CancellationSignal cancelled)
            throws IOException {
        if (cancelled != null && cancelled.isCancelled()) {
            throw new IOException("Offline dubbing cancelled.");
        }
    }

    public interface ChunkListener {
        void onChunk(float[] monoPcm16k, long startMs, long endMs) throws IOException;
    }

    public interface ProgressListener {
        void onProgress(long positionUs, long durationUs);
    }

    private static final class ChunkWriter {
        private final ChunkListener listener;
        private final float[] buffer = new float[CHUNK_SECONDS * OfflineWhisperTranscriber.SAMPLE_RATE];
        private int size;
        private long totalSamples;

        ChunkWriter(ChunkListener listener) {
            this.listener = listener;
        }

        void add(float sample) throws IOException {
            buffer[size++] = sample;
            if (size == buffer.length) {
                emit();
            }
        }

        void flush() throws IOException {
            if (size > 0) {
                emit();
            }
        }

        private void emit() throws IOException {
            long startMs = totalSamples * 1000L / OfflineWhisperTranscriber.SAMPLE_RATE;
            long endMs = (totalSamples + size) * 1000L / OfflineWhisperTranscriber.SAMPLE_RATE;
            float[] chunk = Arrays.copyOf(buffer, size);
            totalSamples += size;
            size = 0;
            listener.onChunk(chunk, startMs, endMs);
        }
    }
}
