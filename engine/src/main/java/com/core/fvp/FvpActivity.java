package com.core.fvp;

import com.core.engine.EngineHostDiagnostic;
import com.core.diagnostics.DiagnosticDetails;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.Surface;
import com.core.gl.FilterDisplay;
import com.core.gl.GraphicsFilterChain;
import com.core.ons.SurfaceFilterOutput;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.core.engine.EnginePlayerOrientation;
import com.core.engine.EngineUiText;
import com.core.engine.EngineStartupOverlay;
import com.core.engine.EngineSurfaceReadyProbe;
import com.core.engine.LaunchContract;
import com.core.engine.R;

import java.io.File;
import java.io.IOException;

/**
 * FVPEngine（rfvp）宿主 Activity。
 *
 * <p>宿主模型与上游一致：Java 持有 SurfaceView 生命周期与 Choreographer 主循环，Rust 引擎
 * 经 {@code rfvp_android_*} C ABI 被逐步驱动。差异点：游戏路径/编码/字体设置取自
 * {@link FvpLaunchContract} extras；引擎进程隔离在 {@code :fvp}。
 */
public final class FvpActivity extends AppCompatActivity implements
        SurfaceHolder.Callback,
        Choreographer.FrameCallback,
        View.OnTouchListener {

    @Override
    public void setRequestedOrientation(int requestedOrientation) {
        EnginePlayerOrientation.applyWithSuper(this, super::setRequestedOrientation);
    }

    private static final String TAG = "FvpActivity";

    /** 引擎侧取消/返回键（Windows VK Escape）。 */
    private static final int VK_ESCAPE = 0x1B;

    private static final long BACK_EXIT_WINDOW_MS = 2000L;
    private static final int MAX_FRAME_DT_MS = 250;
    private static final int MAX_FILTER_SLOT_RETRIES = 10;
    private static final long FILTER_SLOT_RETRY_DELAY_MS = 100L;
    private static final long MAX_CUSTOM_FONT_BYTES = 64L * 1024L * 1024L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private EngineStartupOverlay loadingOverlay;
    private EngineSurfaceReadyProbe startupProbe;

    private long handle = 0L;
    private boolean running = false;
    private boolean fatalFailure = false;
    private volatile boolean surfaceReady = false;
    private boolean pendingDirectRebind = false;
    private boolean resumed;
    private boolean windowFocused;
    private long surfaceGeneration;
    private GraphicsFilterChain requestedFilter;
    private SurfaceFilterOutput pendingFilter, boundFilter;
    private int pendingSurfaceW, pendingSurfaceH;
    private int boundSurfaceW, boundSurfaceH;
    private Runnable pendingFilterRetry;
    private boolean touching;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private float touchX, touchY;
    private float inputScaleX = 1, inputScaleY = 1;
    private long lastFrameNs = 0L;

    private String gameRoot;
    private String gameUri;
    private String nls;

    private long lastBackMs = 0L;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EngineHostDiagnostic.bind(this);
        EnginePlayerOrientation.followSensorOnCreate(this);
        super.onCreate(savedInstanceState);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(buildContentView());
        applyImmersive();
        installBackHandling();
        startupProbe = new EngineSurfaceReadyProbe(this, new EngineSurfaceReadyProbe.SurfaceProvider() {
            @Override public Surface currentSurface() {
                return surfaceView.getHolder().getSurface();
            }
            @Override public long currentGeneration() { return surfaceGeneration; }
        }, new EngineSurfaceReadyProbe.Listener() {
            @Override public void onReady(long generation) {
                if (!fatalFailure && !isFinishing() && !isDestroyed() && handle != 0L
                        && generation == surfaceGeneration && loadingOverlay != null) {
                    loadingOverlay.reveal();
                }
            }
            @Override public void onFailure(EngineSurfaceReadyProbe.Failure failure) {
                if (!isFinishing() && !isDestroyed()) {
                    failStartup(0, EngineHostDiagnostic.surfaceFailure(failure));
                }
            }
        });

        FvpLaunchContract.Startup startup = FvpLaunchContract.readStartup(getIntent());
        if (startup == null) {
            failStartup(R.string.engine_fvp_missing_game_dir,
                    EngineHostDiagnostic.ENGINE_GAME_DIRECTORY_INVALID);
            return;
        }
        gameRoot = startup.getGameRoot();
        gameUri = getIntent().getStringExtra(LaunchContract.ROOT_URI);
        nls = startup.getNls();

        // 运行库已由启动编排解压到应用私有目录；缺失说明安装包不完整或解压失败。
        boolean libraryReady;
        try {
            libraryReady = NativeRfvp.prepareEngineLibrary(this);
        } catch (LinkageError error) {
            failStartup(R.string.engine_fvp_init_failed,
                    EngineHostDiagnostic.ENGINE_LIBRARY_UNAVAILABLE,
                    DiagnosticDetails.fromException(error));
            return;
        }
        if (!libraryReady) {
            failStartup(R.string.engine_fvp_init_failed,
                    EngineHostDiagnostic.ENGINE_LIBRARY_UNAVAILABLE);
            return;
        }

        requestedFilter = FilterDisplay.requested(this);
        surfaceView.getHolder().addCallback(this);
        surfaceView.setOnTouchListener(this);
        surfaceView.setFocusable(true);
        surfaceView.setFocusableInTouchMode(true);
        surfaceView.setKeepScreenOn(true);
    }

    private View buildContentView() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        rootLayout.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        loadingOverlay = new EngineStartupOverlay(this);
        loadingOverlay.attachTo(rootLayout);
        return rootLayout;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (isSameGame(intent)) {
            EngineHostDiagnostic.recordAdmission(intent, false);
            return;
        }
        EngineHostDiagnostic.recordAdmission(intent, true);
        // singleInstance：游戏运行中再次收到其他游戏启动请求时不叠加新引擎实例。
        Toast.makeText(this, uiString(R.string.engine_another_game_running),
                Toast.LENGTH_SHORT).show();
    }

    private boolean isSameGame(@Nullable Intent intent) {
        if (intent == null || fatalFailure || isFinishing() || isDestroyed()) {
            return false;
        }
        String candidateUri = intent.getStringExtra(LaunchContract.ROOT_URI);
        if (gameUri != null && !gameUri.isEmpty() && candidateUri != null && !candidateUri.isEmpty()) {
            return gameUri.equals(candidateUri);
        }
        FvpLaunchContract.Startup candidate = FvpLaunchContract.readStartup(intent);
        return candidate != null && gameRoot != null && gameRoot.equals(candidate.getGameRoot());
    }

    @Override
    protected void onResume() {
        super.onResume();
        EnginePlayerOrientation.applyLocked(this);
        resumed = true;
        windowFocused = hasWindowFocus();
        applyImmersive();
        updateStartupProbe();
        maybeStartFrameLoop();
    }

    @Override
    protected void onPause() {
        resumed = false;
        lastBackMs = 0L;
        cancelFilterRetry();
        cancelTouch();
        setFilterActive(false);
        if (startupProbe != null) startupProbe.stop();
        stopFrameLoop();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        cancelFilterRetry();
        if (startupProbe != null) startupProbe.dispose();
        if (loadingOverlay != null) loadingOverlay.dispose();
        stopFrameLoop();
        surfaceGeneration++;
        destroyEngine();
        if (pendingFilter != null) {
            pendingFilter.close();
            pendingFilter = null;
            pendingSurfaceW = 0;
            pendingSurfaceH = 0;
        }
        if (boundFilter != null) {
            boundFilter.close();
            boundFilter = null;
            boundSurfaceW = 0;
            boundSurfaceH = 0;
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        windowFocused = hasFocus;
        if (!hasFocus) {
            cancelTouch();
        }
        updateStartupProbe();
        if (hasFocus) {
            applyImmersive();
        }
    }

    private void applyImmersive() {
        WindowInsetsControllerCompat controller =
                ViewCompat.getWindowInsetsController(getWindow().getDecorView());
        if (controller != null) {
            controller.hide(WindowInsetsCompat.Type.systemBars());
            controller.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    private void installBackHandling() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (fatalFailure) {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    return;
                }
                boolean loading = loadingOverlay != null && loadingOverlay.isLoading();
                long now = SystemClock.uptimeMillis();
                if (lastBackMs != 0L && now - lastBackMs <= BACK_EXIT_WINDOW_MS) {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    return;
                }
                lastBackMs = now;
                if (!loading) {
                    forwardKey(VK_ESCAPE, 0);
                    forwardKey(VK_ESCAPE, 1);
                }
                Toast.makeText(FvpActivity.this,
                        uiString(R.string.engine_fvp_back_again_to_exit),
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void failStartup(int msgRes, EngineHostDiagnostic diagnostic) {
        failStartup(msgRes, diagnostic, null);
    }

    private void failStartup(int msgRes, EngineHostDiagnostic diagnostic, @Nullable DiagnosticDetails details) {
        if (fatalFailure) {
            return;
        }
        fatalFailure = true;
        surfaceReady = false;
        surfaceGeneration++;
        cancelFilterRetry();
        stopFrameLoop();
        cancelTouch();
        if (startupProbe != null) {
            startupProbe.stop();
        }
        if (pendingFilter != null) {
            closePendingFilter();
        }
        if (boundFilter != null) {
            boundFilter.setActive(false);
        }
        CharSequence message = msgRes != 0 ? uiString(msgRes) : null;
        if (loadingOverlay != null) {
            if (diagnostic != null && details != null) {
                diagnostic.record(this, details);
                loadingOverlay.fail(message, null);
            } else {
                loadingOverlay.fail(message, diagnostic);
            }
        } else {
            if (diagnostic != null) {
                if (details != null) {
                    diagnostic.record(this, details);
                } else {
                    diagnostic.record(this);
                }
            }
            if (message != null && message.length() > 0) {
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            }
            finish();
        }
    }

    // ---------- Surface ----------

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        if (fatalFailure || isFinishing() || isDestroyed()) {
            return;
        }
        // Filtered sessions wait for the actual dimensions in surfaceChanged.
        if (requestedFilter == null) {
            int w = surfaceWidth(holder);
            int h = surfaceHeight(holder);
            if (w > 0 && h > 0 && holder.getSurface().isValid()) {
                surfaceGeneration++;
                bindOutput(holder.getSurface(), w, h, null, w, h);
            }
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        if (fatalFailure || width <= 0 || height <= 0 || isFinishing() || isDestroyed()) {
            return;
        }
        if (requestedFilter == null) {
            cancelFilterRetry();
            if (handle == 0L) {
                bindOutput(holder.getSurface(), width, height, null, width, height);
            } else if (!surfaceReady || pendingDirectRebind) {
                if (holder.getSurface().isValid()) {
                    bindOutput(holder.getSurface(), width, height, null, width, height);
                }
            } else {
                NativeRfvp.resize(handle, width, height);
            }
            return;
        }
        if (pendingFilter != null && pendingSurfaceW == width && pendingSurfaceH == height) {
            cancelFilterRetry();
            pendingFilter.setActive(resumed && windowFocused);
            return;
        }
        if (pendingFilter == null && boundFilter != null && surfaceReady
                && boundSurfaceW == width && boundSurfaceH == height) {
            cancelFilterRetry();
            boundFilter.setActive(resumed && windowFocused);
            updateStartupProbe();
            maybeStartFrameLoop();
            return;
        }
        cancelFilterRetry();
        stopFrameLoop();
        cancelTouch();
        surfaceReady = false;
        final long generation = ++surfaceGeneration;
        if (pendingFilter != null) {
            closePendingFilter();
        }
        if (boundFilter != null) {
            boundFilter.setActive(false);
        }
        tryCreateFilter(holder, width, height, generation, 0);
    }

    private void tryCreateFilter(SurfaceHolder holder, int width, int height, long generation, int attempt) {
        if (fatalFailure || surfaceGeneration != generation || isFinishing() || isDestroyed()
                || requestedFilter == null || !holder.getSurface().isValid()) {
            return;
        }
        final int divisor = SurfaceFilterOutput.divisor(requestedFilter, width, height);
        final int producerW = Math.max(1, width / divisor);
        final int producerH = Math.max(1, height / divisor);
        SurfaceFilterOutput created = null;
        try {
            final SurfaceFilterOutput[] self = new SurfaceFilterOutput[1];
            final SurfaceFilterOutput next = new SurfaceFilterOutput(
                    this,
                    rootLayout,
                    requestedFilter,
                    () -> {
                        if (!fatalFailure && !isFinishing() && !isDestroyed()
                                && generation == surfaceGeneration && surfaceReady
                                && loadingOverlay != null && loadingOverlay.isLoading()) {
                            loadingOverlay.reveal();
                        }
                    },
                    () -> {
                        SurfaceFilterOutput current = self[0];
                        if (current != null && !fatalFailure && !isFinishing() && !isDestroyed()
                                && (current == boundFilter || current == pendingFilter)) {
                            SurfaceHolder currentHolder = surfaceView.getHolder();
                            int currentW = surfaceWidth(currentHolder);
                            int currentH = surfaceHeight(currentHolder);
                            int fallbackW = currentW > 0 ? currentW : width;
                            int fallbackH = currentH > 0 ? currentH : height;
                            restoreDirect(currentHolder, fallbackW, fallbackH);
                        }
                    });
            created = next;
            self[0] = next;
            pendingFilter = next;
            pendingSurfaceW = width;
            pendingSurfaceH = height;
            next.setActive(resumed && windowFocused);
            next.prepare(producerW, producerH, producer -> {
                if (fatalFailure || surfaceGeneration != generation || isFinishing() || isDestroyed()
                        || pendingFilter != next || !holder.getSurface().isValid()) {
                    return;
                }
                inputScaleX = producerW / (float) width;
                inputScaleY = producerH / (float) height;
                bindOutput(producer, producerW, producerH, next, width, height);
            });
        } catch (IllegalStateException failure) {
            closeFilterIfSeparate(created);
            if (created == null && isSlotExhausted(failure) && attempt < MAX_FILTER_SLOT_RETRIES) {
                Log.w(TAG, "filter slot busy, retry " + (attempt + 1) + "/" + MAX_FILTER_SLOT_RETRIES);
                scheduleFilterRetry(holder, width, height, generation, attempt + 1);
                return;
            }
            FilterDisplay.recordFallback(this, failure);
            restoreDirect(holder, width, height);
        } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
            closeFilterIfSeparate(created);
            FilterDisplay.recordFallback(this, failure);
            restoreDirect(holder, width, height);
        }
    }

    private static boolean isSlotExhausted(IllegalStateException failure) {
        String message = failure.getMessage();
        return message != null && message.contains("capacity exhausted");
    }

    private void scheduleFilterRetry(SurfaceHolder holder, int width, int height, long generation, int nextAttempt) {
        cancelFilterRetry();
        Runnable retry = () -> {
            pendingFilterRetry = null;
            if (fatalFailure || surfaceGeneration != generation || isFinishing() || isDestroyed()
                    || requestedFilter == null || !holder.getSurface().isValid()) {
                return;
            }
            tryCreateFilter(holder, width, height, generation, nextAttempt);
        };
        pendingFilterRetry = retry;
        mainHandler.postDelayed(retry, FILTER_SLOT_RETRY_DELAY_MS);
    }

    private void cancelFilterRetry() {
        if (pendingFilterRetry != null) {
            mainHandler.removeCallbacks(pendingFilterRetry);
            pendingFilterRetry = null;
        }
    }

    private void restoreDirect(SurfaceHolder holder, int width, int height) {
        if (fatalFailure || isFinishing() || isDestroyed()) {
            return;
        }
        cancelFilterRetry();
        cancelTouch();
        surfaceReady = false;
        requestedFilter = null;
        surfaceGeneration++;
        stopFrameLoop();
        if (pendingFilter != null) {
            closePendingFilter();
        }
        if (holder.getSurface().isValid() && width > 0 && height > 0) {
            bindOutput(holder.getSurface(), width, height, null, width, height);
        } else if (holder.getSurface().isValid()) {
            int targetW = surfaceWidth(holder);
            int targetH = surfaceHeight(holder);
            if (targetW > 0 && targetH > 0) {
                bindOutput(holder.getSurface(), targetW, targetH, null, targetW, targetH);
            } else {
                if (boundFilter != null) {
                    boundFilter.setActive(false);
                }
                pendingDirectRebind = true;
            }
        } else {
            if (boundFilter != null) {
                boundFilter.setActive(false);
            }
            pendingDirectRebind = true;
        }
    }

    private void closePendingFilter() {
        if (pendingFilter != null) {
            SurfaceFilterOutput old = pendingFilter;
            pendingFilter = null;
            pendingSurfaceW = 0;
            pendingSurfaceH = 0;
            old.setActive(false);
            old.close();
        }
    }

    private void closeFilterIfSeparate(@Nullable SurfaceFilterOutput filter) {
        if (filter == null) {
            return;
        }
        if (pendingFilter == filter) {
            closePendingFilter();
        } else {
            filter.setActive(false);
            filter.close();
        }
    }

    private void bindOutput(Surface output, int width, int height, SurfaceFilterOutput next,
                            int targetWidth, int targetHeight) {
        if (fatalFailure || isFinishing() || isDestroyed()) {
            closeFilterIfSeparate(next);
            return;
        }
        if (next == null) {
            inputScaleX = inputScaleY = 1;
        }
        if (handle == 0L) {
            if (!ensureEngine(output, width, height)) {
                closeFilterIfSeparate(next);
                closePendingFilter();
                failStartup(R.string.engine_fvp_init_failed,
                        EngineHostDiagnostic.ENGINE_NATIVE_INITIALIZATION_FAILED);
                return;
            }
        } else {
            if (!NativeRfvp.setSurface(handle, output, width, height)) {
                if (next != null) {
                    closeFilterIfSeparate(next);
                    FilterDisplay.recordFallback(this, new IllegalStateException("Producer handoff failed"));
                    SurfaceHolder holder = surfaceView.getHolder();
                    restoreDirect(holder, surfaceWidth(holder), surfaceHeight(holder));
                } else {
                    closePendingFilter();
                    if (boundFilter != null) {
                        boundFilter.setActive(false);
                    }
                    failStartup(R.string.engine_fvp_init_failed,
                            EngineHostDiagnostic.ENGINE_NATIVE_INITIALIZATION_FAILED);
                }
                return;
            }
            surfaceReady = true;
        }
        // JNI retains the old ANativeWindow until setSurface or destroy. Keep its queue alive too.
        if (boundFilter != null && boundFilter != next) {
            boundFilter.close();
        }
        boundFilter = next;
        boundSurfaceW = next != null ? targetWidth : 0;
        boundSurfaceH = next != null ? targetHeight : 0;
        if (pendingFilter == next) {
            pendingFilter = null;
            pendingSurfaceW = 0;
            pendingSurfaceH = 0;
        }
        pendingDirectRebind = false;
        updateStartupProbe();
        maybeStartFrameLoop();
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        // ANativeWindow 即将失效，但引擎必须存活：切后台不重启游戏，onDestroy 才销毁。
        cancelFilterRetry();
        cancelTouch();
        surfaceReady = false;
        surfaceGeneration++;
        if (pendingFilter != null) {
            closePendingFilter();
        }
        setFilterActive(false);
        if (startupProbe != null) startupProbe.stop();
        stopFrameLoop();
    }

    private int surfaceWidth(SurfaceHolder holder) {
        Rect frame = holder.getSurfaceFrame();
        return frame != null && frame.width() > 0 ? frame.width() : surfaceView.getWidth();
    }

    private int surfaceHeight(SurfaceHolder holder) {
        Rect frame = holder.getSurfaceFrame();
        return frame != null && frame.height() > 0 ? frame.height() : surfaceView.getHeight();
    }

    private boolean ensureEngine(Surface output, int width, int height) {
        if (handle != 0L) {
            return true;
        }
        // 必须先初始化 ndk-context，音频后端（cpal/AAudio）依赖它。
        NativeRfvp.nativeInitAndroidContext(getApplicationContext());

        DisplayMetrics metrics = getResources().getDisplayMetrics();
        double scale = metrics.density;

        long created = NativeRfvp.create(output, width, height, scale, gameRoot, nls);
        if (created == 0L) {
            return false;
        }
        handle = created;
        surfaceReady = true;

        FvpLaunchContract.TextOptions text = FvpLaunchContract.readTextOptions(getIntent());
        boolean textHidpi = text.getTextHidpi();
        boolean systemFont = text.getSystemFont();
        NativeRfvp.setTextHidpi(handle, textHidpi);
        NativeRfvp.setSystemFont(handle, systemFont);
        applyCustomFont();
        Log.i(TAG, "engine created: " + width + "x" + height + " nls=" + nls
                + " hidpi=" + textHidpi + " systemFont=" + systemFont);
        return true;
    }

    /** 应用用户自定义字体（App 私有目录路径）；加载失败静默回退游戏默认字体。 */
    private void applyCustomFont() {
        if (handle == 0L) {
            return;
        }
        String fontPath = FvpLaunchContract.readFontPath(getIntent());
        if (fontPath == null || fontPath.indexOf('\0') >= 0) {
            return;
        }
        File rawFont = new File(fontPath);
        if (!rawFont.isAbsolute()) {
            Log.w(TAG, "custom font rejected: path must be absolute");
            return;
        }
        String resolvedPath;
        try {
            File fontRoot = new File(getFilesDir(), "fonts").getCanonicalFile();
            File chosen = rawFont.getCanonicalFile();
            if (!chosen.toPath().startsWith(fontRoot.toPath()) || chosen.equals(fontRoot)) {
                Log.w(TAG, "custom font rejected: outside app fonts dir");
                return;
            }
            long length = chosen.length();
            if (!chosen.isFile() || !chosen.canRead() || length <= 0L || length > MAX_CUSTOM_FONT_BYTES) {
                Log.w(TAG, "custom font rejected: unreadable or invalid size");
                return;
            }
            resolvedPath = chosen.getPath();
        } catch (IOException | SecurityException e) {
            Log.w(TAG, "custom font validation failed (" + e.getClass().getSimpleName() + "), fall back to game default");
            return;
        }
        int fontId = NativeRfvp.addFont(handle, resolvedPath);
        if (fontId >= 0) {
            NativeRfvp.setForcedFont(handle, fontId);
            Log.i(TAG, "forced font enabled: id=" + fontId);
        } else {
            Log.w(TAG, "custom font load failed, fall back to game default");
        }
    }

    private void destroyEngine() {
        if (handle != 0L) {
            NativeRfvp.destroy(handle);
            handle = 0L;
        }
    }

    // ---------- 帧循环 ----------

    private void maybeStartFrameLoop() {
        if (!fatalFailure && !isFinishing() && !isDestroyed()
                && resumed && !running && handle != 0L && surfaceReady) {
            running = true;
            lastFrameNs = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void setFilterActive(boolean active) {
        if (pendingFilter != null) pendingFilter.setActive(active);
        if (boundFilter != null) boundFilter.setActive(active && surfaceReady);
    }

    private void updateStartupProbe() {
        if (fatalFailure) {
            setFilterActive(false);
            if (startupProbe != null) startupProbe.stop();
            return;
        }
        setFilterActive(resumed && windowFocused);
        if (startupProbe == null) return;
        if (boundFilter == null && resumed && windowFocused && surfaceReady) startupProbe.start();
        else startupProbe.stop();
    }

    private void stopFrameLoop() {
        if (running) {
            running = false;
            lastFrameNs = 0L;
            Choreographer.getInstance().removeFrameCallback(this);
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running || fatalFailure || handle == 0L || !surfaceReady) {
            return;
        }
        if (lastFrameNs == 0L) {
            lastFrameNs = frameTimeNanos;
        }
        long dtNs = frameTimeNanos - lastFrameNs;
        lastFrameNs = frameTimeNanos;
        long dtMsLong = dtNs / 1_000_000L;
        if (dtMsLong < 0L) {
            dtMsLong = 0L;
        } else if (dtMsLong > MAX_FRAME_DT_MS) {
            dtMsLong = MAX_FRAME_DT_MS;
        }
        int dtMs = (int) dtMsLong;

        int status = NativeRfvp.step(handle, dtMs);
        if (status != 0) {
            stopFrameLoop();
            surfaceReady = false;
            if (status < 0) {
                if (loadingOverlay != null && loadingOverlay.isLoading()) {
                    failStartup(R.string.engine_fvp_init_failed,
                            EngineHostDiagnostic.ENGINE_NATIVE_INITIALIZATION_FAILED,
                            new DiagnosticDetails(status));
                } else {
                    fatalFailure = true;
                    EngineHostDiagnostic.ENGINE_NATIVE_RUNTIME_FAILED.record(this, new DiagnosticDetails(status));
                    Toast.makeText(this, uiString(R.string.engine_fvp_init_failed),
                            Toast.LENGTH_LONG).show();
                    finish();
                }
            } else {
                fatalFailure = true;
                finish();
            }
            return;
        }
        Choreographer.getInstance().postFrameCallback(this);
    }

    // ---------- 输入 ----------

    private void cancelTouch() {
        if (touching && handle != 0L) {
            NativeRfvp.touch(handle, 3, touchX, touchY);
        }
        touching = false;
        activePointerId = MotionEvent.INVALID_POINTER_ID;
    }

    @Override
    public boolean onTouch(View view, MotionEvent event) {
        if (fatalFailure || isFinishing() || isDestroyed() || handle == 0L || !surfaceReady || event == null) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (touching) {
                    cancelTouch();
                }
                activePointerId = event.getPointerId(0);
                touching = true;
                touchX = event.getX(0) * inputScaleX;
                touchY = event.getY(0) * inputScaleY;
                NativeRfvp.touch(handle, 0, touchX, touchY);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!touching) {
                    return false;
                }
                int index = event.findPointerIndex(activePointerId);
                if (index < 0) {
                    return false;
                }
                touchX = event.getX(index) * inputScaleX;
                touchY = event.getY(index) * inputScaleY;
                NativeRfvp.touch(handle, 1, touchX, touchY);
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                if (!touching) {
                    return false;
                }
                int actionIndex = event.getActionIndex();
                if (event.getPointerId(actionIndex) == activePointerId) {
                    touchX = event.getX(actionIndex) * inputScaleX;
                    touchY = event.getY(actionIndex) * inputScaleY;
                    touching = false;
                    activePointerId = MotionEvent.INVALID_POINTER_ID;
                    NativeRfvp.touch(handle, 2, touchX, touchY);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (!touching) {
                    return false;
                }
                int index = event.findPointerIndex(activePointerId);
                if (index >= 0) {
                    touchX = event.getX(index) * inputScaleX;
                    touchY = event.getY(index) * inputScaleY;
                }
                touching = false;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                NativeRfvp.touch(handle, 2, touchX, touchY);
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                if (!touching) {
                    return false;
                }
                int index = event.findPointerIndex(activePointerId);
                if (index >= 0) {
                    touchX = event.getX(index) * inputScaleX;
                    touchY = event.getY(index) * inputScaleY;
                }
                touching = false;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                NativeRfvp.touch(handle, 3, touchX, touchY);
                return true;
            }
            default:
                return false;
        }
    }

    private void forwardKey(int vk, int phase) {
        if (fatalFailure || isFinishing() || isDestroyed() || handle == 0L) {
            return;
        }
        NativeRfvp.keyEvent(handle, vk, phase);
    }

    // ---------- 工具 ----------

    private String uiString(int resourceId) {
        return EngineUiText.get(this, resourceId);
    }
}
