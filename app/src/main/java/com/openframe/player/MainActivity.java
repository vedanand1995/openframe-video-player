package com.openframe.player;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.Manifest;
import android.content.ContentUris;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.speech.tts.TextToSpeech;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends ComponentActivity {
    private final ExecutorService libraryExecutor = Executors.newSingleThreadExecutor();
    private final List<MediaEntry> libraryItems = new ArrayList<>();
    private final float[] playbackSpeeds = {1.0f, 1.25f, 1.5f, 2.0f};
    private final ExecutorService dubbingExecutor = Executors.newSingleThreadExecutor();
    private final OfflineDubPlaybackController dubPlaybackController = new OfflineDubPlaybackController();

    private ExoPlayer player;
    private PlayerView playerView;
    private TextView statusText;
    private TextView dubCaption;
    private TextView libraryHeading;
    private LinearLayout libraryRows;
    private EditText searchField;
    private Button speedButton;
    private Button dubButton;
    private ActivityResultLauncher<String[]> mediaPicker;
    private ActivityResultLauncher<String[]> subtitlePicker;
    private ActivityResultLauncher<String[]> permissionRequest;
    private Uri currentUri;
    private Uri currentSubtitleUri;
    private String currentTitle = "";
    private int speedIndex;
    private SharedPreferences preferences;
    private TextToSpeech textToSpeech;
    private boolean ttsReady;
    private boolean activityPaused;
    private AtomicBoolean dubCancellation;
    private ProgressDialog dubProgressDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences("player_state", MODE_PRIVATE);
        textToSpeech = new TextToSpeech(getApplicationContext(), status ->
                ttsReady = status == TextToSpeech.SUCCESS);

        mediaPicker = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(), this::onMediaSelected);
        subtitlePicker = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(), this::onSubtitleSelected);
        permissionRequest = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(), this::onPermissionsResult);

        buildScreen();
        loadLibraryOrRequestPermission();
    }

    private void buildScreen() {
        int background = Color.rgb(16, 19, 27);
        int foreground = Color.rgb(242, 245, 248);
        int muted = Color.rgb(164, 174, 187);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(background);
        root.setPadding(dp(16), dp(20), dp(16), dp(12));

        TextView title = new TextView(this);
        title.setText(R.string.home_title);
        title.setTextColor(foreground);
        title.setTextSize(24);
        title.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        Button openButton = new Button(this);
        openButton.setText(R.string.open_media);
        openButton.setOnClickListener(view -> mediaPicker.launch(new String[]{"video/*", "audio/*"}));
        actions.addView(openButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button refreshButton = new Button(this);
        refreshButton.setText(R.string.refresh_library);
        refreshButton.setOnClickListener(view -> loadLibraryOrRequestPermission());
        actions.addView(refreshButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(actions);

        searchField = new EditText(this);
        searchField.setSingleLine(true);
        searchField.setHint(R.string.search_media);
        searchField.setTextColor(foreground);
        searchField.setHintTextColor(muted);
        searchField.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                renderLibrary(s.toString());
            }

            @Override
            public void afterTextChanged(android.text.Editable s) { }
        });
        root.addView(searchField, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        libraryHeading = new TextView(this);
        libraryHeading.setText(R.string.library_loading);
        libraryHeading.setTextColor(muted);
        libraryHeading.setTextSize(14);
        root.addView(libraryHeading, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView libraryScroll = new ScrollView(this);
        libraryRows = new LinearLayout(this);
        libraryRows.setOrientation(LinearLayout.VERTICAL);
        libraryScroll.addView(libraryRows, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(libraryScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(170)));

        statusText = new TextView(this);
        statusText.setText(R.string.player_ready);
        statusText.setTextColor(muted);
        statusText.setTextSize(13);
        statusText.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(statusText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout playerActions = new LinearLayout(this);
        playerActions.setGravity(Gravity.CENTER_VERTICAL);
        playerActions.setOrientation(LinearLayout.HORIZONTAL);

        Button subtitleButton = new Button(this);
        subtitleButton.setText(R.string.load_subtitle);
        subtitleButton.setOnClickListener(view -> {
            if (currentUri != null) {
                subtitlePicker.launch(new String[]{"text/*", "application/x-subrip", "application/octet-stream"});
            } else {
                statusText.setText(R.string.select_media_first);
            }
        });
        playerActions.addView(subtitleButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        speedButton = new Button(this);
        updateSpeedLabel();
        speedButton.setOnClickListener(view -> cyclePlaybackSpeed());
        playerActions.addView(speedButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dubButton = new Button(this);
        dubButton.setText(R.string.auto_dub);
        dubButton.setOnClickListener(view -> {
            if (dubPlaybackController.isActive()) {
                stopAutoDub();
            } else {
                showAutoDubOptions();
            }
        });
        playerActions.addView(dubButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(playerActions);

        playerView = new PlayerView(this);
        playerView.setUseController(true);
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setBackgroundColor(Color.BLACK);
        dubCaption = new TextView(this);
        dubCaption.setTextColor(Color.WHITE);
        dubCaption.setTextSize(18);
        dubCaption.setGravity(Gravity.CENTER);
        dubCaption.setPadding(dp(12), dp(8), dp(12), dp(8));
        dubCaption.setBackgroundColor(Color.argb(190, 0, 0, 0));
        dubCaption.setVisibility(View.GONE);
        FrameLayout.LayoutParams captionLayout = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        captionLayout.setMargins(dp(12), 0, dp(12), dp(36));
        playerView.addView(dubCaption, captionLayout);
        root.addView(playerView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void showAutoDubOptions() {
        if (currentUri == null || player == null) {
            statusText.setText(R.string.auto_dub_missing_media);
            return;
        }
        if (!ttsReady) {
            statusText.setText(R.string.auto_dub_tts_not_ready);
            return;
        }

        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setPadding(dp(20), dp(8), dp(20), dp(8));

        TextView intro = new TextView(this);
        intro.setText(R.string.auto_dub_dialog_intro);
        options.addView(intro, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Spinner targetSpinner = new Spinner(this);
        String[] targets = {getString(R.string.auto_dub_hindi), getString(R.string.auto_dub_gujarati)};
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, targets);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        targetSpinner.setAdapter(adapter);
        options.addView(targetSpinner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        CheckBox wifiOnly = new CheckBox(this);
        wifiOnly.setText(R.string.auto_dub_wifi_only);
        wifiOnly.setChecked(true);
        options.addView(wifiOnly, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setTitle(R.string.auto_dub_title)
                .setView(options)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String language = targetSpinner.getSelectedItemPosition() == 0
                            ? LocalOnDeviceTranslator.TARGET_HINDI
                            : LocalOnDeviceTranslator.TARGET_GUJARATI;
                    Locale locale = localeFor(language);
                    if (!OfflineDubPlaybackController.hasOfflineVoice(textToSpeech, locale)) {
                        String message = getString(R.string.auto_dub_no_offline_voice,
                                locale.getDisplayName());
                        statusText.setText(message);
                        new AlertDialog.Builder(this)
                                .setMessage(message)
                                .setPositiveButton(android.R.string.ok, null)
                                .show();
                        return;
                    }
                    beginOfflineDub(language, wifiOnly.isChecked());
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private Locale localeFor(String targetLanguage) {
        return "hi".equals(targetLanguage) ? new Locale("hi", "IN") : new Locale("gu", "IN");
    }

    private void beginOfflineDub(String targetLanguage, boolean wifiOnly) {
        if (currentUri == null || player == null) {
            statusText.setText(R.string.auto_dub_missing_media);
            return;
        }
        stopAutoDub();
        Uri selectedUri = currentUri;
        boolean resumeAfterProcessing = player.getPlayWhenReady();
        if (resumeAfterProcessing) {
            player.pause();
        }

        AtomicBoolean cancellation = new AtomicBoolean(false);
        dubCancellation = cancellation;
        ProgressDialog progress = new ProgressDialog(this);
        dubProgressDialog = progress;
        progress.setTitle(R.string.auto_dub_progress_title);
        progress.setMessage(getString(R.string.auto_dub_progress_wait));
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progress.setMax(1000);
        progress.setProgress(0);
        progress.setCancelable(true);
        progress.setCanceledOnTouchOutside(false);
        progress.setButton(ProgressDialog.BUTTON_NEGATIVE, getString(R.string.auto_dub_cancel),
                (dialog, which) -> {
                    cancellation.set(true);
                    progress.setMessage(getString(R.string.auto_dub_stopped));
                });
        progress.setOnCancelListener(dialog -> cancellation.set(true));
        progress.show();

        dubbingExecutor.execute(() -> {
            try {
                OfflineAutoDubProcessor processor = new OfflineAutoDubProcessor(this);
                List<OfflineWhisperTranscriber.SpeechCue> cues = processor.process(
                        selectedUri, targetLanguage, wifiOnly,
                        new OfflineAutoDubProcessor.Listener() {
                            @Override
                            public void onStatus(String status) {
                                runOnUiThread(() -> updateDubProgressMessage(progress, status));
                            }

                            @Override
                            public void onModelDownloadProgress(long completed, long total, String file) {
                                int percent = total <= 0L ? 0 : (int) Math.min(100L, completed * 100L / total);
                                runOnUiThread(() -> {
                                    if (dubProgressDialog == progress && progress.isShowing()) {
                                        progress.setMessage(getString(R.string.auto_dub_model_progress, percent, file));
                                        progress.setProgress(percent * 10);
                                    }
                                });
                            }

                            @Override
                            public void onAudioDecodeProgress(long positionUs, long durationUs) {
                                if (durationUs > 0L) {
                                    int percent = (int) Math.min(100L, positionUs * 100L / durationUs);
                                    runOnUiThread(() -> {
                                        if (dubProgressDialog == progress && progress.isShowing()) {
                                            progress.setProgress(percent * 10);
                                            progress.setMessage(getString(R.string.auto_dub_transcribing));
                                        }
                                    });
                                }
                            }

                            @Override
                            public void onTranscriptionProgress(int completed, long startMs, long endMs) {
                                runOnUiThread(() -> updateDubProgressMessage(progress,
                                        getString(R.string.auto_dub_transcribed, completed)));
                            }

                            @Override
                            public void onTranslationProgress(int completed, int total) {
                                runOnUiThread(() -> updateDubProgressMessage(progress,
                                        getString(R.string.auto_dub_translation_progress, completed, total)));
                            }
                        }, cancellation::get);

                runOnUiThread(() -> {
                    dismissDubProgress(progress);
                    if (cancellation.get() || !selectedUri.equals(currentUri) || player == null) {
                        return;
                    }
                    Locale locale = localeFor(targetLanguage);
                    try {
                        dubPlaybackController.start(player, textToSpeech, cues, locale,
                                new OfflineDubPlaybackController.CueListener() {
                                    @Override
                                    public void onCueStarted(String translatedText, long startMs, long endMs) {
                                        dubCaption.setText(translatedText);
                                        dubCaption.setVisibility(View.VISIBLE);
                                        statusText.setText(R.string.auto_dub_speaking);
                                    }

                                    @Override
                                    public void onStopped() {
                                        dubCaption.setVisibility(View.GONE);
                                        dubButton.setText(R.string.auto_dub);
                                        statusText.setText(R.string.auto_dub_stopped);
                                    }
                                });
                        dubButton.setText(R.string.auto_dub_stop);
                        if (resumeAfterProcessing && !activityPaused) {
                            player.play();
                        }
                        statusText.setText(R.string.auto_dub_speaking);
                    } catch (RuntimeException error) {
                        if (resumeAfterProcessing && !activityPaused) {
                            player.play();
                        }
                        showAutoDubError(error, locale);
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    dismissDubProgress(progress);
                    if (resumeAfterProcessing && !activityPaused && player != null
                            && selectedUri.equals(currentUri)) {
                        player.play();
                    }
                    statusText.setText(getString(R.string.auto_dub_error,
                            error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
                });
            }
        });
    }

    private void updateDubProgressMessage(ProgressDialog progress, String message) {
        if (dubProgressDialog == progress && progress.isShowing()) {
            progress.setMessage(message);
        }
    }

    private void dismissDubProgress(ProgressDialog progress) {
        if (progress != null && progress.isShowing()) {
            progress.dismiss();
        }
        if (dubProgressDialog == progress) {
            dubProgressDialog = null;
        }
    }

    private void showAutoDubError(RuntimeException error, Locale locale) {
        String message = error.getMessage() == null ? "" : error.getMessage();
        if (message.startsWith("No offline voice") || message.startsWith("Install offline voice")) {
            statusText.setText(getString(R.string.auto_dub_no_offline_voice, locale.getDisplayName()));
            new AlertDialog.Builder(this)
                    .setMessage(getString(R.string.auto_dub_no_offline_voice, locale.getDisplayName()))
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        } else {
            statusText.setText(getString(R.string.auto_dub_error, message));
        }
    }

    private void stopAutoDub() {
        if (dubCancellation != null) {
            dubCancellation.set(true);
            dubCancellation = null;
        }
        if (dubProgressDialog != null) {
            ProgressDialog progress = dubProgressDialog;
            dubProgressDialog = null;
            if (progress.isShowing()) {
                progress.dismiss();
            }
        }
        dubPlaybackController.stop();
        if (dubCaption != null) {
            dubCaption.setVisibility(View.GONE);
        }
        if (dubButton != null) {
            dubButton.setText(R.string.auto_dub);
        }
    }

    private void onMediaSelected(Uri uri) {
        if (uri != null) {
            playMedia(uri, queryDisplayName(uri));
        }
    }

    private void onSubtitleSelected(Uri uri) {
        if (uri == null || currentUri == null || player == null) {
            return;
        }
        long position = player.getCurrentPosition();
        boolean wasPlaying = player.getPlayWhenReady();
        currentSubtitleUri = uri;
        player.setMediaItem(buildMediaItem(), position);
        player.prepare();
        player.setPlayWhenReady(wasPlaying);
        statusText.setText(R.string.subtitle_loaded);
    }

    private void playMedia(Uri uri, String title) {
        stopAutoDub();
        currentUri = uri;
        currentTitle = title;
        currentSubtitleUri = null;
        speedIndex = 0;
        updateSpeedLabel();

        releasePlayer();
        player = new ExoPlayer.Builder(this).build();
        playerView.setPlayer(player);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(PlaybackException error) {
                statusText.setText(R.string.playback_error);
            }

            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_READY) {
                    statusText.setText(currentTitle);
                }
            }
        });

        player.setMediaItem(buildMediaItem());
        player.prepare();
        long resumePosition = preferences.getLong(resumeKey(uri), 0L);
        if (resumePosition > 0L) {
            player.seekTo(resumePosition);
        }
        player.play();
        statusText.setText(getString(R.string.loading_media, title));
    }

    private MediaItem buildMediaItem() {
        MediaItem.Builder builder = new MediaItem.Builder().setUri(currentUri);
        if (currentSubtitleUri != null) {
            String mimeType = subtitleMimeType(currentSubtitleUri);
            MediaItem.SubtitleConfiguration subtitle = new MediaItem.SubtitleConfiguration.Builder(currentSubtitleUri)
                    .setMimeType(mimeType)
                    .setLanguage("und")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build();
            builder.setSubtitleConfigurations(Collections.singletonList(subtitle));
        }
        return builder.build();
    }

    private String subtitleMimeType(Uri uri) {
        String name = queryDisplayName(uri).toLowerCase(Locale.ROOT);
        if (name.endsWith(".vtt")) {
            return MimeTypes.TEXT_VTT;
        }
        return MimeTypes.APPLICATION_SUBRIP;
    }

    private void cyclePlaybackSpeed() {
        speedIndex = (speedIndex + 1) % playbackSpeeds.length;
        if (player != null) {
            player.setPlaybackSpeed(playbackSpeeds[speedIndex]);
        }
        updateSpeedLabel();
    }

    private void updateSpeedLabel() {
        if (speedButton != null) {
            speedButton.setText(getString(R.string.playback_speed, playbackSpeeds[speedIndex]));
        }
    }

    private void loadLibraryOrRequestPermission() {
        if (!hasAnyMediaPermission()) {
            libraryHeading.setText(R.string.library_permission_needed);
            permissionRequest.launch(requiredMediaPermissions());
            return;
        }
        libraryHeading.setText(R.string.library_loading);
        libraryExecutor.execute(() -> {
            List<MediaEntry> entries = new ArrayList<>();
            if (hasVideoPermission()) {
                entries.addAll(queryMedia(true));
            }
            if (hasAudioPermission()) {
                entries.addAll(queryMedia(false));
            }
            runOnUiThread(() -> {
                libraryItems.clear();
                libraryItems.addAll(entries);
                renderLibrary(searchField.getText().toString());
            });
        });
    }

    private String[] requiredMediaPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private boolean hasAnyMediaPermission() {
        return hasVideoPermission() || hasAudioPermission();
    }

    private boolean hasVideoPermission() {
        String permission = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_VIDEO : Manifest.permission.READ_EXTERNAL_STORAGE;
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasAudioPermission() {
        String permission = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void onPermissionsResult(Map<String, Boolean> results) {
        if (hasAnyMediaPermission()) {
            loadLibraryOrRequestPermission();
        } else {
            libraryHeading.setText(R.string.library_permission_denied);
        }
    }

    private List<MediaEntry> queryMedia(boolean video) {
        List<MediaEntry> result = new ArrayList<>();
        Uri collection = video
                ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] columns = video
                ? new String[]{MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.DURATION}
                : new String[]{MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.DURATION};
        String sort = video
                ? MediaStore.Video.Media.DATE_ADDED + " DESC"
                : MediaStore.Audio.Media.DATE_ADDED + " DESC";
        try (Cursor cursor = getContentResolver().query(collection, columns, null, null, sort)) {
            if (cursor != null) {
                int idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
                int nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
                int durationColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION);
                while (cursor.moveToNext()) {
                    long id = cursor.getLong(idColumn);
                    Uri uri = ContentUris.withAppendedId(collection, id);
                    String name = cursor.getString(nameColumn);
                    long duration = cursor.getLong(durationColumn);
                    result.add(new MediaEntry(uri, name == null ? getString(R.string.untitled_media) : name,
                            duration, video));
                }
            }
        } catch (SecurityException ignored) {
            // The user may grant access to only one media category.
        }
        return result;
    }

    private void renderLibrary(String query) {
        if (libraryRows == null) {
            return;
        }
        libraryRows.removeAllViews();
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int visibleCount = 0;
        for (MediaEntry entry : libraryItems) {
            if (!entry.title.toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            TextView row = new TextView(this);
            row.setText(getString(R.string.media_row, entry.title,
                    entry.video ? getString(R.string.video_label) : getString(R.string.audio_label),
                    formatDuration(entry.durationMs)));
            row.setTextColor(Color.rgb(242, 245, 248));
            row.setTextSize(14);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            row.setBackgroundColor(visibleCount % 2 == 0
                    ? Color.rgb(24, 29, 39) : Color.rgb(19, 23, 32));
            row.setOnClickListener(view -> playMedia(entry.uri, entry.title));
            libraryRows.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            visibleCount++;
        }
        libraryHeading.setText(getString(R.string.library_count, visibleCount));
        if (visibleCount == 0) {
            TextView empty = new TextView(this);
            empty.setText(libraryItems.isEmpty() ? R.string.library_empty : R.string.library_no_match);
            empty.setTextColor(Color.LTGRAY);
            empty.setPadding(dp(10), dp(10), dp(10), dp(10));
            libraryRows.addView(empty);
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) {
                    String value = cursor.getString(column);
                    if (value != null) {
                        return value;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Some document providers do not expose a display name.
        }
        String segment = uri.getLastPathSegment();
        return segment == null ? getString(R.string.untitled_media) : segment;
    }

    private String resumeKey(Uri uri) {
        return "position:" + uri.toString();
    }

    private String formatDuration(long durationMs) {
        long totalSeconds = Math.max(0L, durationMs / 1000L);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        return hours > 0
                ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
                : String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void releasePlayer() {
        if (player != null) {
            playerView.setPlayer(null);
            player.release();
            player = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityPaused = false;
    }

    @Override
    protected void onPause() {
        activityPaused = true;
        if (player != null && currentUri != null) {
            preferences.edit().putLong(resumeKey(currentUri), player.getCurrentPosition()).apply();
        }
        stopAutoDub();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopAutoDub();
        releasePlayer();
        libraryExecutor.shutdownNow();
        dubbingExecutor.shutdownNow();
        if (textToSpeech != null) {
            textToSpeech.shutdown();
            textToSpeech = null;
        }
        super.onDestroy();
    }

    private static final class MediaEntry {
        final Uri uri;
        final String title;
        final long durationMs;
        final boolean video;

        MediaEntry(Uri uri, String title, long durationMs, boolean video) {
            this.uri = uri;
            this.title = title;
            this.durationMs = durationMs;
            this.video = video;
        }
    }
}
