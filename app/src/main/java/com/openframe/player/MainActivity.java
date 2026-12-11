package com.openframe.player;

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
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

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

public final class MainActivity extends ComponentActivity {
    private final ExecutorService libraryExecutor = Executors.newSingleThreadExecutor();
    private final List<MediaEntry> libraryItems = new ArrayList<>();
    private final float[] playbackSpeeds = {1.0f, 1.25f, 1.5f, 2.0f};

    private ExoPlayer player;
    private PlayerView playerView;
    private TextView statusText;
    private TextView libraryHeading;
    private LinearLayout libraryRows;
    private EditText searchField;
    private Button speedButton;
    private ActivityResultLauncher<String[]> mediaPicker;
    private ActivityResultLauncher<String[]> subtitlePicker;
    private ActivityResultLauncher<String[]> permissionRequest;
    private Uri currentUri;
    private Uri currentSubtitleUri;
    private String currentTitle = "";
    private int speedIndex;
    private SharedPreferences preferences;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences("player_state", MODE_PRIVATE);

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
        root.addView(playerActions);

        playerView = new PlayerView(this);
        playerView.setUseController(true);
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setBackgroundColor(Color.BLACK);
        root.addView(playerView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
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
    protected void onPause() {
        if (player != null && currentUri != null) {
            preferences.edit().putLong(resumeKey(currentUri), player.getCurrentPosition()).apply();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        releasePlayer();
        libraryExecutor.shutdownNow();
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
