package com.openframe.player;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Downloads the multilingual Whisper Tiny int8 files on demand. Model data is not bundled. */
public final class OfflineWhisperModelRepository {
    private static final String MODEL_REVISION = "65176e2deb88badc814a94058666cadccc29b61c";
    private static final String MODEL_BASE_URL = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/"
            + MODEL_REVISION + "/";
    private static final long ENCODER_BYTES = 12_937_772L;
    private static final long DECODER_BYTES = 89_855_401L;
    private static final long TOKENS_BYTES = 816_730L;
    private static final long TOTAL_BYTES = ENCODER_BYTES + DECODER_BYTES + TOKENS_BYTES;
    private static final String ENCODER_SHA256 = "d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434";
    private static final String DECODER_SHA256 = "d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925";

    private final Context appContext;
    private final File modelDirectory;

    public OfflineWhisperModelRepository(Context context) {
        appContext = context.getApplicationContext();
        modelDirectory = new File(appContext.getFilesDir(), "models/whisper-tiny-int8");
    }

    public ModelFiles ensureAvailable(ProgressListener listener, CancellationSignal cancelled,
                                     boolean wifiOnly) throws IOException {
        if (!modelDirectory.isDirectory() && !modelDirectory.mkdirs()) {
            throw new IOException("Could not create the on-device model folder.");
        }

        Artifact[] artifacts = new Artifact[]{
                new Artifact("tiny-encoder.int8.onnx", ENCODER_BYTES, ENCODER_SHA256),
                new Artifact("tiny-decoder.int8.onnx", DECODER_BYTES, DECODER_SHA256),
                new Artifact("tiny-tokens.txt", TOKENS_BYTES, null)
        };
        long alreadyDownloaded = 0L;
        for (Artifact artifact : artifacts) {
            File destination = new File(modelDirectory, artifact.name);
            if (isValid(destination, artifact)) {
                alreadyDownloaded += artifact.bytes;
            }
        }
        long missingBytes = TOTAL_BYTES - alreadyDownloaded;
        long usable = modelDirectory.getUsableSpace();
        if (missingBytes > 0 && usable > 0 && usable < missingBytes + 16L * 1024L * 1024L) {
            throw new IOException("Not enough free storage remains for the offline speech model.");
        }

        for (Artifact artifact : artifacts) {
            if (cancelled != null && cancelled.isCancelled()) {
                throw new IOException("Model download cancelled.");
            }
            File destination = new File(modelDirectory, artifact.name);
            if (isValid(destination, artifact)) {
                continue;
            }
            download(artifact, destination, alreadyDownloaded, listener, cancelled, wifiOnly);
            alreadyDownloaded += artifact.bytes;
        }
        return new ModelFiles(
                new File(modelDirectory, artifacts[0].name),
                new File(modelDirectory, artifacts[1].name),
                new File(modelDirectory, artifacts[2].name));
    }

    public boolean isAvailable() {
        return isValid(new File(modelDirectory, "tiny-encoder.int8.onnx"),
                    new Artifact("tiny-encoder.int8.onnx", ENCODER_BYTES, ENCODER_SHA256))
                && isValid(new File(modelDirectory, "tiny-decoder.int8.onnx"),
                    new Artifact("tiny-decoder.int8.onnx", DECODER_BYTES, DECODER_SHA256))
                && isValid(new File(modelDirectory, "tiny-tokens.txt"),
                    new Artifact("tiny-tokens.txt", TOKENS_BYTES, null));
    }

    private void download(Artifact artifact, File destination, long completedBefore,
                         ProgressListener listener, CancellationSignal cancelled,
                         boolean wifiOnly) throws IOException {
        File partial = new File(modelDirectory, artifact.name + ".part");
        HttpURLConnection connection = null;
        try {
            enforceWifiPolicy(wifiOnly);
            URL url = new URL(MODEL_BASE_URL + artifact.name);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(90_000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "OpenFrameVideo/1.0");
            connection.setRequestProperty("Accept", "application/octet-stream");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("Model server returned HTTP " + status + " for " + artifact.name + ".");
            }
            int declaredLength = connection.getContentLength();
            if (declaredLength > 0 && declaredLength != artifact.bytes) {
                throw new IOException("Unexpected model file size for " + artifact.name + ".");
            }

            long received = 0L;
            byte[] buffer = new byte[64 * 1024];
            try (InputStream input = new BufferedInputStream(connection.getInputStream());
                 BufferedOutputStream output = new BufferedOutputStream(new FileOutputStream(partial))) {
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (cancelled != null && cancelled.isCancelled()) {
                        throw new IOException("Model download cancelled.");
                    }
                    output.write(buffer, 0, count);
                    received += count;
                    if (listener != null) {
                        listener.onProgress(completedBefore + received, TOTAL_BYTES, artifact.name);
                    }
                }
            }
            if (received != artifact.bytes) {
                throw new IOException("Downloaded model file has an unexpected size: " + artifact.name + ".");
            }
            if (artifact.sha256 != null && !artifact.sha256.equals(sha256(partial))) {
                throw new IOException("Model integrity check failed for " + artifact.name + ". Please retry.");
            }
            if (destination.exists() && !destination.delete()) {
                throw new IOException("Could not replace the old model file " + artifact.name + ".");
            }
            if (!partial.renameTo(destination)) {
                throw new IOException("Could not save model file " + artifact.name + ".");
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
            if (partial.exists()) {
                // An incomplete file is never treated as a usable model.
                partial.delete();
            }
        }
    }

    private void enforceWifiPolicy(boolean wifiOnly) throws IOException {
        if (!wifiOnly) {
            return;
        }
        ConnectivityManager manager = (ConnectivityManager)
                appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo network = manager == null ? null : manager.getActiveNetworkInfo();
        if (network == null || !network.isConnected()
                || network.getType() != ConnectivityManager.TYPE_WIFI) {
            throw new IOException("Wi-Fi-only downloads are enabled. Connect to Wi-Fi or turn off that option.");
        }
    }

    private static boolean isValid(File file, Artifact artifact) {
        if (!file.isFile() || file.length() != artifact.bytes) {
            return false;
        }
        if (artifact.sha256 == null) {
            return true;
        }
        try {
            return artifact.sha256.equals(sha256(file));
        } catch (IOException ignored) {
            return false;
        }
    }

    private static String sha256(File file) throws IOException {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 is unavailable on this device.", impossible);
        }
        byte[] buffer = new byte[64 * 1024];
        try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        StringBuilder result = new StringBuilder(64);
        for (byte value : digest.digest()) {
            result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        }
        return result.toString();
    }

    public interface ProgressListener {
        void onProgress(long completedBytes, long totalBytes, String currentFile);
    }

    public interface CancellationSignal {
        boolean isCancelled();
    }

    public static final class ModelFiles {
        public final File encoder;
        public final File decoder;
        public final File tokens;

        private ModelFiles(File encoder, File decoder, File tokens) {
            this.encoder = encoder;
            this.decoder = decoder;
            this.tokens = tokens;
        }
    }

    private static final class Artifact {
        final String name;
        final long bytes;
        final String sha256;

        Artifact(String name, long bytes, String sha256) {
            this.name = name;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }
}
