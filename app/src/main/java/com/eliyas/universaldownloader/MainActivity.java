package com.eliyas.universaldownloader;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.yausername.youtubedl_android.YoutubeDL;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_STORAGE = 101;
    private static final String[] QUALITY_VALUES = {"1080", "720", "480", "360", "best"};
    private static final String[] FORMAT_VALUES = {"mp3", "m4a"};
    private static final String[] FORMAT_LABELS = {"MP3 (پیشنهادی)", "M4A (AAC)"};

    private Typeface regularFont;
    private Typeface boldFont;

    private EditText urlInput;
    private RadioButton rbVideo;
    private RadioButton rbAudio;
    private LinearLayout videoQualityBox;
    private LinearLayout audioFormatBox;
    private Spinner qualitySpinner;
    private Spinner formatSpinner;
    private Button downloadButton;

    private LinearLayout progressCard;
    private TextView statusText;
    private ProgressBar downloadProgress;
    private TextView percentText;
    private TextView etaText;
    private Button cancelButton;

    private LinearLayout resultCard;
    private TextView resultFile;
    private Button openButton;
    private Button shareButton;

    private LinearLayout errorCard;
    private TextView errorText;
    private TextView errorDetailsButton;

    private TextView engineStatus;
    private Button updateButton;

    private LinearLayout historyContainer;
    private TextView emptyHistory;
    private Button clearHistoryButton;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<HistoryItem> history = new ArrayList<>();

    private volatile boolean busy = false;
    private volatile boolean cancelRequested = false;
    private volatile boolean updatingEngine = false;
    private String currentProcessId = null;
    private String lastSavedUri = null;
    private String lastSavedMime = null;
    private String lastClipUrl = null;
    private boolean engineReady = false;

    /** Engine warm-up messages shown in the engine status row. */
    private final Downloader.Listener initListener = new Downloader.Listener() {
        @Override
        public void onStatus(String message) {
            ui.post(() -> {
                if (!engineReady) engineStatus.setText(message);
            });
        }

        @Override
        public void onProgress(ProgressTracker.Update update) {
        }

        @Override
        public void onSuccess(MediaSaver.Saved file) {
        }

        @Override
        public void onError(String userMessage, String detail) {
        }

        @Override
        public void onCanceled() {
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        regularFont = Typeface.create("sans-serif", Typeface.NORMAL);
        boldFont = Typeface.create("sans-serif-medium", Typeface.BOLD);
        Ui.applyFonts(findViewById(android.R.id.content), regularFont, boldFont);

        bindViews();
        setupSpinners();
        setupListeners();

        history.addAll(HistoryStore.load(this));
        renderHistory();
        handleSharedIntent(getIntent());
        Downloader.addInitListener(initListener);
        startEngineInit();
    }

    @Override
    protected void onDestroy() {
        Downloader.removeInitListener(initListener);
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleSharedIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        autoFillFromClipboard();
    }

    private void bindViews() {
        urlInput = findViewById(R.id.urlInput);
        rbVideo = findViewById(R.id.rbVideo);
        rbAudio = findViewById(R.id.rbAudio);
        videoQualityBox = findViewById(R.id.videoQualityBox);
        audioFormatBox = findViewById(R.id.audioFormatBox);
        qualitySpinner = findViewById(R.id.qualitySpinner);
        formatSpinner = findViewById(R.id.formatSpinner);
        downloadButton = findViewById(R.id.downloadButton);

        progressCard = findViewById(R.id.progressCard);
        statusText = findViewById(R.id.statusText);
        downloadProgress = findViewById(R.id.downloadProgress);
        percentText = findViewById(R.id.percentText);
        etaText = findViewById(R.id.etaText);
        cancelButton = findViewById(R.id.cancelButton);

        resultCard = findViewById(R.id.resultCard);
        resultFile = findViewById(R.id.resultFile);
        openButton = findViewById(R.id.openButton);
        shareButton = findViewById(R.id.shareButton);

        errorCard = findViewById(R.id.errorCard);
        errorText = findViewById(R.id.errorText);
        errorDetailsButton = findViewById(R.id.errorDetailsButton);

        engineStatus = findViewById(R.id.engineStatus);
        updateButton = findViewById(R.id.updateButton);

        historyContainer = findViewById(R.id.historyContainer);
        emptyHistory = findViewById(R.id.emptyHistory);
        clearHistoryButton = findViewById(R.id.clearHistoryButton);
    }

    private void setupSpinners() {
        String[] qualityLabels = {
                getString(R.string.quality_1080),
                getString(R.string.quality_720),
                getString(R.string.quality_480),
                getString(R.string.quality_360),
                getString(R.string.quality_best)
        };
        ArrayAdapter<String> qualityAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, qualityLabels);
        qualityAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        qualitySpinner.setAdapter(qualityAdapter);
        qualitySpinner.setSelection(0, false);

        ArrayAdapter<String> formatAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, FORMAT_LABELS);
        formatAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        formatSpinner.setAdapter(formatAdapter);
        formatSpinner.setSelection(0, false);
    }

    private void setupListeners() {
        findViewById(R.id.pasteButton).setOnClickListener(v -> {
            String clip = readClipboard();
            String url = Ui.extractUrl(clip);
            if (url == null) {
                Toast.makeText(this, R.string.err_no_clipboard, Toast.LENGTH_SHORT).show();
                return;
            }
            fillUrl(url);
        });

        ((RadioGroup) findViewById(R.id.modeGroup)).setOnCheckedChangeListener((group, checkedId) -> {
            boolean audio = checkedId == R.id.rbAudio;
            videoQualityBox.setVisibility(audio ? View.GONE : View.VISIBLE);
            audioFormatBox.setVisibility(audio ? View.VISIBLE : View.GONE);
        });

        downloadButton.setOnClickListener(v -> onDownloadClicked());
        cancelButton.setOnClickListener(v -> cancelDownload());

        openButton.setOnClickListener(v -> openMedia(lastSavedUri, lastSavedMime));
        shareButton.setOnClickListener(v -> shareMedia(lastSavedUri, lastSavedMime));

        updateButton.setOnClickListener(v -> onUpdateClicked());
        clearHistoryButton.setOnClickListener(v -> {
            history.clear();
            HistoryStore.clear(this);
            renderHistory();
            Toast.makeText(this, R.string.toast_history_cleared, Toast.LENGTH_SHORT).show();
        });

        urlInput.setOnEditorActionListener((v, actionId, event) -> {
            onDownloadClicked();
            return true;
        });
    }

    // ------------------------------------------------------------ Share / clipboard

    private void handleSharedIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String url = Ui.extractUrl(text == null ? null : text.toString());
        if (url == null) {
            CharSequence subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT);
            url = Ui.extractUrl(subject == null ? null : subject.toString());
        }
        if (url != null) {
            lastClipUrl = url;
            fillUrl(url);
        }
    }

    private void fillUrl(String url) {
        urlInput.setText(url);
        urlInput.setSelection(urlInput.getText().length());
        errorCard.setVisibility(View.GONE);
        resultCard.setVisibility(View.GONE);
    }

    private String readClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            CharSequence text = clip.getItemAt(0).coerceToText(this);
            return text == null ? null : text.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private void autoFillFromClipboard() {
        if (busy) return;
        if (!TextUtils.isEmpty(urlInput.getText().toString().trim())) return;
        String url = Ui.extractUrl(readClipboard());
        if (url != null && !url.equals(lastClipUrl)) {
            lastClipUrl = url;
            fillUrl(url);
            Toast.makeText(this, R.string.clipboard_filled, Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------ Engine

    private void startEngineInit() {
        if (Downloader.isReady()) {
            engineReady = true;
            updateEngineLabel(getString(R.string.engine_ready), Downloader.engineVersion(this));
            return;
        }
        engineStatus.setText(R.string.engine_loading);
        Downloader.warmUpAsync(getApplicationContext());
        new Thread(() -> {
            try {
                Downloader.ensureInit(getApplicationContext(), null);
                String version = Downloader.engineVersion(getApplicationContext());
                ui.post(() -> {
                    engineReady = true;
                    updateEngineLabel(getString(R.string.engine_ready), version);
                });
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                ui.post(() -> engineStatus.setText("موتور دانلود آماده نشد: " + msg));
            }
        }, "engine-init").start();
    }

    private void updateEngineLabel(String prefix, String version) {
        engineStatus.setText(prefix + " • yt-dlp " + (version == null ? "?" : version));
    }

    private void onUpdateClicked() {
        if (updatingEngine) return;
        updatingEngine = true;
        updateButton.setEnabled(false);
        engineStatus.setText(R.string.engine_update_starting);
        new Thread(() -> {
            String message;
            boolean ok = false;
            try {
                boolean changed = EngineUpdater.manualUpdate(getApplicationContext());
                message = getString(changed ? R.string.engine_updated : R.string.engine_up_to_date);
                ok = true;
            } catch (Throwable t) {
                message = getString(R.string.engine_update_failed);
            }
            final String msg = message;
            final boolean success = ok;
            ui.post(() -> {
                updatingEngine = false;
                updateButton.setEnabled(true);
                if (success) {
                    engineReady = true;
                    updateEngineLabel(msg, Downloader.engineVersion(getApplicationContext()));
                } else {
                    engineStatus.setText(msg);
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            });
        }, "engine-update").start();
    }

    // ------------------------------------------------------------ Download

    private void onDownloadClicked() {
        if (busy) {
            Toast.makeText(this, R.string.msg_replace_running, Toast.LENGTH_SHORT).show();
            return;
        }
        String raw = urlInput.getText().toString().trim();
        String extracted = Ui.extractUrl(raw);
        if (extracted != null) raw = extracted;

        if (raw.isEmpty()) {
            showError(getString(R.string.err_empty_link), null);
            return;
        }
        if (!raw.startsWith("http://") && !raw.startsWith("https://") && !raw.startsWith("spotify:")) {
            showError(getString(R.string.err_bad_link), null);
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            Toast.makeText(this, R.string.err_permission_storage, Toast.LENGTH_LONG).show();
            return;
        }

        hideKeyboard();
        startDownload(raw);
    }

    private void startDownload(String url) {
        busy = true;
        cancelRequested = false;
        currentProcessId = "dl-" + System.currentTimeMillis();

        downloadButton.setEnabled(false);
        errorCard.setVisibility(View.GONE);
        resultCard.setVisibility(View.GONE);
        progressCard.setVisibility(View.VISIBLE);
        downloadProgress.setIndeterminate(false);
        downloadProgress.setProgress(0);
        percentText.setText(R.string.percent_unknown);
        etaText.setText(R.string.eta_calculating);
        statusText.setText(R.string.status_preparing);
        cancelButton.setEnabled(true);

        final boolean audioOnly = rbAudio.isChecked();
        int qi = qualitySpinner.getSelectedItemPosition();
        if (qi < 0 || qi >= QUALITY_VALUES.length) qi = 0;
        int fi = formatSpinner.getSelectedItemPosition();
        if (fi < 0 || fi >= FORMAT_VALUES.length) fi = 0;
        final String height = QUALITY_VALUES[qi];
        final String format = FORMAT_VALUES[fi];
        final String processId = currentProcessId;

        Downloader.Listener listener = new Downloader.Listener() {
            @Override
            public void onStatus(String message) {
                ui.post(() -> {
                    if (busy) statusText.setText(message);
                });
            }

            @Override
            public void onProgress(ProgressTracker.Update update) {
                ui.post(() -> updateProgress(update));
            }

            @Override
            public void onSuccess(MediaSaver.Saved file) {
                ui.post(() -> onDownloadSuccess(file));
            }

            @Override
            public void onError(String userMessage, String detail) {
                ui.post(() -> {
                    if (cancelRequested) {
                        onDownloadCanceled();
                    } else {
                        onDownloadFailed(userMessage, detail);
                    }
                });
            }

            @Override
            public void onCanceled() {
                ui.post(() -> onDownloadCanceled());
            }
        };

        new Thread(() -> Downloader.download(getApplicationContext(), url, audioOnly,
                height, format, processId, listener), "download-" + processId).start();
    }

    private void updateProgress(ProgressTracker.Update u) {
        if (!busy || u == null) return;
        boolean downloadPhase = u.phase == ProgressTracker.PHASE_DOWNLOAD_VIDEO
                || u.phase == ProgressTracker.PHASE_DOWNLOAD_AUDIO
                || u.phase == ProgressTracker.PHASE_DOWNLOAD;

        switch (u.phase) {
            case ProgressTracker.PHASE_PREPARING:
                statusText.setText(R.string.status_preparing);
                break;
            case ProgressTracker.PHASE_SEARCH:
                statusText.setText(R.string.status_search_phase);
                break;
            case ProgressTracker.PHASE_DOWNLOAD_VIDEO:
                statusText.setText(R.string.status_download_video);
                break;
            case ProgressTracker.PHASE_DOWNLOAD_AUDIO:
                statusText.setText(R.string.status_download_audio);
                break;
            case ProgressTracker.PHASE_DOWNLOAD:
                statusText.setText(R.string.status_downloading);
                break;
            case ProgressTracker.PHASE_MERGE:
                statusText.setText(R.string.status_merging);
                break;
            case ProgressTracker.PHASE_CONVERT: {
                String fmt = (u.detail == null || u.detail.isEmpty()) ? "" : u.detail.toUpperCase(Locale.US);
                if (fmt.isEmpty()) statusText.setText(R.string.status_converting);
                else statusText.setText(getString(R.string.status_converting_to, fmt));
                break;
            }
            case ProgressTracker.PHASE_FINALIZE:
                statusText.setText(R.string.status_finalizing);
                break;
            case ProgressTracker.PHASE_SAVING:
                statusText.setText(R.string.status_saving);
                break;
            default:
                break;
        }

        if (downloadPhase && u.percent >= 0f) {
            if (downloadProgress.isIndeterminate()) downloadProgress.setIndeterminate(false);
            int pct = Math.round(Math.max(0f, Math.min(1f, u.percent)) * 100f);
            downloadProgress.setProgress(pct);
            percentText.setText(Ui.fa(String.valueOf(pct)) + "٪");
            StringBuilder sb = new StringBuilder();
            if (u.etaSeconds > 0) {
                sb.append(getString(R.string.eta_remaining, Ui.formatDuration(u.etaSeconds)));
            } else if (u.etaSeconds == 0) {
                sb.append(getString(R.string.eta_part_done));
            } else {
                sb.append(getString(R.string.eta_calculating));
            }
            if (u.speed > 0) {
                sb.append(" • ").append(getString(R.string.eta_speed, Ui.formatSpeed(u.speed)));
            }
            etaText.setText(sb.toString());
        } else {
            // No real percent for this phase (merge, convert, saving, or unknown size).
            if (!downloadProgress.isIndeterminate()) downloadProgress.setIndeterminate(true);
            if (downloadPhase && u.downloaded >= 0) {
                percentText.setText(Ui.formatSize(u.downloaded));
                if (u.speed > 0) etaText.setText(getString(R.string.eta_speed, Ui.formatSpeed(u.speed)));
                else etaText.setText(R.string.eta_calculating);
            } else if (downloadPhase) {
                percentText.setText(R.string.percent_unknown);
                etaText.setText(R.string.eta_calculating);
            } else {
                percentText.setText(R.string.percent_unknown);
                etaText.setText(R.string.eta_please_wait);
            }
        }
    }

    private void cancelDownload() {
        if (!busy || cancelRequested) return;
        cancelRequested = true;
        cancelButton.setEnabled(false);
        statusText.setText(R.string.status_canceling);
        final String pid = currentProcessId;
        new Thread(() -> {
            try {
                if (pid != null) YoutubeDL.getInstance().destroyProcessById(pid);
            } catch (Throwable ignored) {
            }
        }, "cancel-" + pid).start();
    }

    private void onDownloadSuccess(MediaSaver.Saved file) {
        busy = false;
        cancelRequested = false;
        currentProcessId = null;
        downloadButton.setEnabled(true);
        downloadProgress.setIndeterminate(false);
        progressCard.setVisibility(View.GONE);
        errorCard.setVisibility(View.GONE);
        resultCard.setVisibility(View.VISIBLE);

        lastSavedUri = file.storedUri();
        lastSavedMime = file.mime;

        String folder = (file.audio ? "Music/" : "Movies/") + MediaSaver.SUBFOLDER;
        resultFile.setText(file.name + "\n" + getString(R.string.result_saved_to) + " " + folder);

        HistoryItem item = new HistoryItem();
        item.title = stripExtension(file.name);
        item.uri = lastSavedUri;
        item.mime = file.mime;
        item.audio = file.audio;
        item.size = file.size;
        item.time = System.currentTimeMillis();
        history.add(0, item);
        HistoryStore.save(this, history);
        renderHistory();

        Toast.makeText(this, R.string.toast_saved, Toast.LENGTH_SHORT).show();
    }

    private void onDownloadFailed(String userMessage, String detail) {
        busy = false;
        cancelRequested = false;
        currentProcessId = null;
        downloadButton.setEnabled(true);
        downloadProgress.setIndeterminate(false);
        progressCard.setVisibility(View.GONE);
        showError(userMessage, detail);
    }

    private void onDownloadCanceled() {
        busy = false;
        cancelRequested = false;
        currentProcessId = null;
        downloadButton.setEnabled(true);
        downloadProgress.setIndeterminate(false);
        progressCard.setVisibility(View.GONE);
        Toast.makeText(this, R.string.status_canceled, Toast.LENGTH_SHORT).show();
    }

    private void showError(String message, String detail) {
        errorCard.setVisibility(View.VISIBLE);
        resultCard.setVisibility(View.GONE);
        errorText.setText(message);
        final String d = detail == null ? null : detail.trim();
        if (d != null && !d.isEmpty() && !d.equals(message)) {
            errorDetailsButton.setVisibility(View.VISIBLE);
            errorDetailsButton.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle(R.string.err_details)
                    .setMessage(d)
                    .setPositiveButton("باشه", null)
                    .show());
        } else {
            errorDetailsButton.setVisibility(View.GONE);
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0) return name;
        return name.substring(0, dot);
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(urlInput.getWindowToken(), 0);
            urlInput.clearFocus();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ History

    private void renderHistory() {
        historyContainer.removeAllViews();
        boolean empty = history.isEmpty();
        emptyHistory.setVisibility(empty ? View.VISIBLE : View.GONE);
        clearHistoryButton.setVisibility(empty ? View.GONE : View.VISIBLE);
        for (HistoryItem item : history) {
            View row = getLayoutInflater().inflate(R.layout.item_history, historyContainer, false);
            ImageView icon = row.findViewById(R.id.itemIcon);
            TextView title = row.findViewById(R.id.itemTitle);
            TextView meta = row.findViewById(R.id.itemMeta);
            Button open = row.findViewById(R.id.itemOpen);
            Button share = row.findViewById(R.id.itemShare);
            Button delete = row.findViewById(R.id.itemDelete);

            icon.setImageResource(item.audio ? R.drawable.ic_music : R.drawable.ic_video);
            title.setText(item.title);
            String type = getString(item.audio ? R.string.type_audio : R.string.type_video);
            String metaText = type + " • " + Ui.formatSize(item.size);
            if (item.time > 0) metaText += " • " + Ui.formatTime(item.time);
            meta.setText(metaText);

            open.setOnClickListener(v -> openMedia(item.uri, item.mime));
            share.setOnClickListener(v -> shareMedia(item.uri, item.mime));
            delete.setOnClickListener(v -> {
                history.remove(item);
                HistoryStore.save(this, history);
                renderHistory();
                Toast.makeText(this, R.string.history_removed, Toast.LENGTH_SHORT).show();
            });

            Ui.applyFonts(row, regularFont, boldFont);
            historyContainer.addView(row);
        }
    }

    // ------------------------------------------------------------ Open / share

    private void openMedia(String storedUri, String mime) {
        Uri uri = MediaSaver.toContentUri(this, storedUri);
        if (uri == null) {
            Toast.makeText(this, R.string.err_no_file, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, mime == null ? "*/*" : mime);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.btn_open)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.toast_no_app, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, R.string.toast_no_app, Toast.LENGTH_SHORT).show();
        }
    }

    private void shareMedia(String storedUri, String mime) {
        Uri uri = MediaSaver.toContentUri(this, storedUri);
        if (uri == null) {
            Toast.makeText(this, R.string.err_no_file, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(mime == null ? "*/*" : mime);
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.toast_share_title)));
        } catch (Exception e) {
            Toast.makeText(this, R.string.toast_no_app, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // The user presses Download again after granting; nothing else to do here.
    }
}
