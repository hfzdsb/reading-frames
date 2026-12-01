package com.framesampling.readings;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private static final int PICK_VIDEO = 70;
    private static final int SAVE_ZIP = 71;
    private static final int BG = 0xFFF1F5F2;
    private static final int INK = 0xFF142925;
    private static final int SUBTLE = 0xFF4F655C;
    private static final int GREEN = 0xFF006552;
    private static final int PALE = 0xFFE5F2EA;
    private static final int BORDER = 0xFFD9E4DC;

    private enum Phase { IDLE, OPENING, EXTRACTING, SAVING }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Phase phase = Phase.IDLE;
    private AtomicBoolean stopping;
    private Uri videoToRestore;
    private FrameSampling.Video video;
    private FrameSampling.Export result;
    private ScrollView scroll;
    private EditText startEdit;
    private EditText endEdit;
    private TextView sourceName;
    private TextView sourceDuration;
    private TextView rangeInfo;
    private TextView status;
    private TextView resultInfo;
    private Button pick;
    private Button extract;
    private Button cancel;
    private Button toPhotos;
    private Button toZip;
    private Button share;
    private ProgressBar progress;
    private LinearLayout resultCard;
    private ImageView preview;

    @Override protected void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        buildScreen();
        if (savedState != null) {
            startEdit.setText(savedState.getString("start", ""));
            endEdit.setText(savedState.getString("end", ""));
            File archive = ArchiveProvider.findArchive(this, savedState.getString("result"));
            if (archive != null) {
                result = new FrameSampling.Export(archive, savedState.getLong("count"), null);
            }
            String savedVideo = savedState.getString("video");
            if (savedVideo != null) videoToRestore = Uri.parse(savedVideo);
        }
        refresh();
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        restoreVideoIfIdle();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("start", startEdit.getText().toString());
        state.putString("end", endEdit.getText().toString());
        if (video != null) state.putString("video", video.uri.toString());
        if (result != null) {
            state.putString("result", result.file.getName());
            state.putLong("count", result.count);
        }
    }

    @Override protected void onDestroy() {
        if (stopping != null) stopping.set(true);
        worker.shutdownNow();
        super.onDestroy();
    }

    private void buildScreen() {
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);

        LinearLayout screen = vertical();
        screen.setPadding(dp(22), dp(24), dp(22), dp(32));
        screen.setFocusableInTouchMode(true);
        scroll.addView(screen, new ScrollView.LayoutParams(-1, -2));

        LinearLayout heading = horizontal();
        heading.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_frames);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        heading.addView(mark, new LinearLayout.LayoutParams(dp(46), dp(46)));
        TextView title = text("示数取帧", 29, INK, true);
        LinearLayout.LayoutParams titleLayout = new LinearLayout.LayoutParams(-2, -2);
        titleLayout.setMarginStart(dp(13));
        heading.addView(title, titleLayout);
        add(screen, heading, 0);
        add(screen, text("每隔 5 秒从视频取一张带时间的画面", 15, SUBTLE, false), 10);

        LinearLayout sourceCard = card();
        add(sourceCard, text("视频", 17, INK, true), 0);
        sourceName = text("选择相册或文件中的视频", 15, SUBTLE, false);
        sourceName.setMaxLines(2);
        sourceName.setEllipsize(TextUtils.TruncateAt.END);
        add(sourceCard, sourceName, 7);
        sourceDuration = text("", 13, SUBTLE, false);
        add(sourceCard, sourceDuration, 4);
        pick = button("选择视频", false, this::pickVideo);
        add(sourceCard, pick, 13);
        add(screen, sourceCard, 23);

        LinearLayout rangeCard = card();
        add(rangeCard, text("取帧范围", 17, INK, true), 0);
        LinearLayout fields = horizontal();
        startEdit = timeField(fields, "起始秒数", "0", 0);
        endEdit = timeField(fields, "结束秒数", "片尾", 12);
        add(rangeCard, fields, 12);
        rangeInfo = text("", 13, SUBTLE, false);
        add(rangeCard, rangeInfo, 9);
        add(screen, rangeCard, 12);

        extract = button("开始取帧", true, this::startExtraction);
        extract.setMinHeight(dp(54));
        add(screen, extract, 16);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setContentDescription("处理进度");
        add(screen, progress, 11);
        status = text("", 14, SUBTLE, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(screen, status, 6);
        cancel = button("取消取帧", false, this::cancelExtraction);
        add(screen, cancel, 10);

        resultCard = card();
        add(resultCard, text("取帧结果", 18, INK, true), 0);
        resultInfo = text("", 14, SUBTLE, false);
        add(resultCard, resultInfo, 5);
        preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setMaxHeight(dp(210));
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setBackground(shape(INK, 12, Color.TRANSPARENT));
        preview.setClipToOutline(true);
        preview.setContentDescription("第一张取帧图预览");
        add(resultCard, preview, 12);
        toPhotos = button("保存图片到相册", true, this::savePhotos);
        add(resultCard, toPhotos, 14);
        LinearLayout zipActions = horizontal();
        toZip = button("保存 ZIP", false, this::pickZipDestination);
        share = button("分享 ZIP", false, this::shareZip);
        addWeighted(zipActions, toZip, 0);
        addWeighted(zipActions, share, 10);
        add(resultCard, zipActions, 10);
        add(screen, resultCard, 14);

        setContentView(scroll);
        screen.requestFocus();
    }

    private void pickVideo() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("video/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        launchPicker(picker, PICK_VIDEO, "找不到系统文件选择器。");
    }

    private void pickZipDestination() {
        if (!hasArchive()) return;
        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, result.file.getName());
        launchPicker(picker, SAVE_ZIP, "找不到系统文件选择器。");
    }

    private void launchPicker(Intent intent, int request, String error) {
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException e) {
            showStatus(error, true);
        }
    }

    @Override protected void onActivityResult(int request, int resultCode, Intent data) {
        super.onActivityResult(request, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == PICK_VIDEO) {
            videoToRestore = null;
            openVideo(uri, false);
        } else if (request == SAVE_ZIP && hasArchive()) {
            File archive = result.file;
            runJob(Phase.SAVING, "正在保存 ZIP…", "保存 ZIP 失败，请检查存储空间后重试。", () -> {
                FrameSampling.saveZip(getContentResolver(), archive, uri);
                publish(() -> showSaved("ZIP 已保存。"));
            });
        }
    }

    private void restoreVideoIfIdle() {
        if (videoToRestore != null && phase == Phase.IDLE) {
            Uri source = videoToRestore;
            videoToRestore = null;
            openVideo(source, true);
        }
    }

    private void openVideo(Uri uri, boolean restore) {
        runJob(Phase.OPENING, "正在读取视频…", "打不开该视频，请选择手机中可播放的视频文件。", () -> {
            FrameSampling.Video selected = FrameSampling.inspect(getApplicationContext(), uri);
            publish(() -> {
                video = selected;
                if (!restore) {
                    result = null;
                    startEdit.setText("");
                    endEdit.setText("");
                }
                finishJob("", false);
            });
        });
    }

    private void startExtraction() {
        if (video == null || phase != Phase.IDLE) return;
        FrameSampling.Range range;
        try {
            range = selectedRange();
        } catch (IllegalArgumentException e) {
            showStatus(e.getMessage(), true);
            return;
        }
        InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(startEdit.getWindowToken(), 0);
        FrameSampling.Video selected = video;
        AtomicBoolean stop = new AtomicBoolean();
        stopping = stop;
        runJob(Phase.EXTRACTING, "正在取帧 0 / " + range.count, "取帧失败，请检查视频和剩余空间后重试。", () -> {
            FrameSampling.Export output = FrameSampling.extract(
                    getApplicationContext(), selected, range, stop,
                    (done, total) -> reportProgress("正在取帧", done, total));
            publish(() -> {
                result = output;
                finishJob("", false);
                resultCard.post(() -> scroll.smoothScrollTo(0, resultCard.getTop()));
            });
        });
    }

    private void cancelExtraction() {
        if (stopping == null) return;
        stopping.set(true);
        cancel.setEnabled(false);
        showStatus("正在取消…", false);
    }

    private void savePhotos() {
        if (!hasArchive()) return;
        FrameSampling.Export output = result;
        runJob(Phase.SAVING, "正在保存图片…", "保存图片失败，请检查存储空间后重试。", () -> {
            FrameSampling.savePhotos(getContentResolver(), output,
                    (done, total) -> reportProgress("正在保存图片", done, total));
            publish(() -> showSaved("已保存 " + output.count + " 张图片到相册。"));
        });
    }

    private void shareZip() {
        if (!hasArchive()) return;
        Uri uri = ArchiveProvider.uriFor(result.file);
        Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newUri(getContentResolver(), result.file.getName(), uri));
        try {
            startActivity(Intent.createChooser(send, "分享取帧图片"));
        } catch (ActivityNotFoundException e) {
            showStatus("请先保存 ZIP，再从文件管理器分享。", true);
        }
    }

    private boolean hasArchive() {
        if (result != null && result.file.isFile()) return true;
        result = null;
        refresh();
        showStatus("找不到取帧结果，请重新取帧。", true);
        return false;
    }

    private FrameSampling.Range selectedRange() {
        return FrameSampling.Range.from(startEdit.getText().toString(), endEdit.getText().toString(), video.durationMs);
    }

    private interface Job { void run() throws IOException; }

    private void runJob(Phase next, String initial, String errorMessage, Job job) {
        phase = next;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        progress.setIndeterminate(true);
        progress.setProgress(0);
        showStatus(initial, false);
        refresh();
        worker.execute(() -> {
            try {
                job.run();
            } catch (CancellationException cancelled) {
                publish(() -> finishJob("已取消取帧。", false));
            } catch (FrameSampling.FrameException frameError) {
                publish(() -> finishJob("无法读取视频 " + FrameSampling.timecode(frameError.videoTimeMs)
                        + " 处的画面，请检查这一段视频。", true));
            } catch (IOException | RuntimeException e) {
                Log.w("ReadingFrames", "Local video or file operation failed", e);
                publish(() -> finishJob(errorMessage, true));
            }
        });
    }

    private void reportProgress(String label, long completed, long total) {
        publish(() -> {
            if (stopping != null && stopping.get()) return;
            progress.setIndeterminate(false);
            progress.setProgress((int) (1000 * completed / total));
            showStatus(label + " " + completed + " / " + total, false);
        });
    }

    private void publish(Runnable action) {
        runOnUiThread(() -> {
            if (!isDestroyed() && !isFinishing()) action.run();
        });
    }

    private void finishJob(String message, boolean error) {
        phase = Phase.IDLE;
        stopping = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        showStatus(message, error);
        refresh();
        restoreVideoIfIdle();
    }

    private void showSaved(String message) {
        finishJob(message, false);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void showStatus(String message, boolean error) {
        status.setText(message);
        status.setTextColor(error ? 0xFF982C26 : SUBTLE);
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void refresh() {
        boolean idle = phase == Phase.IDLE;
        boolean hasVideo = video != null;
        enable(pick, idle);
        pick.setText(hasVideo ? "更换视频" : "选择视频");
        startEdit.setEnabled(idle && hasVideo);
        endEdit.setEnabled(idle && hasVideo);
        enable(extract, idle && hasVideo);
        sourceName.setText(hasVideo ? video.name : "选择相册或文件中的视频");
        sourceName.setTextColor(hasVideo ? INK : SUBTLE);
        sourceDuration.setVisibility(hasVideo ? View.VISIBLE : View.GONE);
        if (hasVideo) sourceDuration.setText("时长 " + FrameSampling.timecode(video.durationMs));
        refreshRange();
        progress.setVisibility(idle ? View.GONE : View.VISIBLE);
        cancel.setVisibility(phase == Phase.EXTRACTING ? View.VISIBLE : View.GONE);
        cancel.setEnabled(stopping != null && !stopping.get());
        resultCard.setVisibility(result == null ? View.GONE : View.VISIBLE);
        enable(toPhotos, idle);
        enable(toZip, idle);
        enable(share, idle);
        if (result == null) {
            preview.setImageDrawable(null);
        } else {
            preview.setVisibility(result.preview == null ? View.GONE : View.VISIBLE);
            preview.setImageBitmap(result.preview);
            resultInfo.setText(result.count + " 张 JPG  ·  " + Formatter.formatShortFileSize(this, result.file.length()));
        }
    }

    private void refreshRange() {
        if (rangeInfo == null) return;
        rangeInfo.setVisibility(video == null ? View.GONE : View.VISIBLE);
        if (video == null) return;
        try {
            rangeInfo.setText("预计导出 " + selectedRange().count + " 张");
            rangeInfo.setTextColor(SUBTLE);
        } catch (IllegalArgumentException e) {
            rangeInfo.setText(e.getMessage());
            rangeInfo.setTextColor(0xFF982C26);
        }
    }

    private EditText timeField(LinearLayout row, String label, String hint, int margin) {
        LinearLayout field = vertical();
        TextView fieldLabel = text(label, 13, SUBTLE, false);
        add(field, fieldLabel, 0);
        EditText edit = new EditText(this);
        edit.setId(View.generateViewId());
        fieldLabel.setLabelFor(edit.getId());
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        edit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(14)});
        edit.setHint(hint);
        edit.setTextSize(16);
        edit.setTextColor(INK);
        edit.setHintTextColor(SUBTLE);
        edit.setBackground(shape(BG, 12, BORDER));
        edit.setMinHeight(dp(48));
        edit.setPadding(dp(12), dp(4), dp(12), dp(4));
        add(field, edit, 5);
        addWeighted(row, field, margin);
        edit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refreshRange(); }
        });
        return edit;
    }

    private LinearLayout card() {
        LinearLayout card = vertical();
        card.setPadding(dp(16), dp(15), dp(16), dp(16));
        card.setBackground(shape(Color.WHITE, 18, BORDER));
        return card;
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        return view;
    }

    private Button button(String title, boolean filled, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setTextColor(filled ? Color.WHITE : GREEN);
        button.setMinHeight(dp(48));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setStateListAnimator(null);
        button.setPadding(dp(12), dp(5), dp(12), dp(5));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(filled ? 0x38FFFFFF : 0x19006552),
                shape(filled ? GREEN : PALE, 13, Color.TRANSPARENT), null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void enable(Button button, boolean enabled) {
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.5f);
    }

    private GradientDrawable shape(int fill, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) shape.setStroke(dp(1), stroke);
        return shape;
    }

    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private void addWeighted(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1f);
        params.setMarginStart(dp(margin));
        parent.addView(child, params);
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }
}
