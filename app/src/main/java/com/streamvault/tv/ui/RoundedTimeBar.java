package com.streamvault.tv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.TimeBar;

/**
 * Smooth full-pill rounded seek bar extending Media3 DefaultTimeBar.
 * Draws silky anti-aliased rounded pill ends on the unplayed, buffered, and played tracks
 * along with a smooth circular scrubber orb, while retaining 100% of DefaultTimeBar's
 * touch/drag and ExoPlayer TimeBar bindings.
 */
@OptIn(markerClass = UnstableApi.class)
public class RoundedTimeBar extends DefaultTimeBar {

    private final Paint unplayedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bufferedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint playedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrubberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrubberShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final RectF bufferedRect = new RectF();
    private final RectF playedRect = new RectF();

    private long mDuration = C.TIME_UNSET;
    private long mPosition = 0;
    private long mBufferedPosition = 0;
    private boolean mScrubbing = false;
    private long mScrubPosition = 0;

    private float density;
    private float normalBarHeightPx;
    private float focusedBarHeightPx;
    private float scrubberPaddingPx;
    private float normalThumbRadiusPx;
    private float focusedThumbRadiusPx;
    private float draggedThumbRadiusPx;

    public RoundedTimeBar(Context context) {
        this(context, null);
    }

    public RoundedTimeBar(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public RoundedTimeBar(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        density = getResources().getDisplayMetrics().density;
        normalBarHeightPx = 5.5f * density;
        focusedBarHeightPx = 8.5f * density;
        scrubberPaddingPx = 11f * density;
        normalThumbRadiusPx = 6.5f * density;
        focusedThumbRadiusPx = 10f * density;
        draggedThumbRadiusPx = 11.5f * density;

        unplayedPaint.setColor(0x3DFFFFFF);
        bufferedPaint.setColor(0x55FFFFFF);
        playedPaint.setColor(0xFFE50914);
        scrubberPaint.setColor(Color.WHITE);
        scrubberShadowPaint.setColor(0x66000000);

        setWillNotDraw(false);

        addListener(new TimeBar.OnScrubListener() {
            @Override
            public void onScrubStart(TimeBar timeBar, long position) {
                mScrubbing = true;
                mScrubPosition = position;
                invalidate();
            }

            @Override
            public void onScrubMove(TimeBar timeBar, long position) {
                mScrubPosition = position;
                invalidate();
            }

            @Override
            public void onScrubStop(TimeBar timeBar, long position, boolean canceled) {
                mScrubbing = false;
                if (!canceled) {
                    mPosition = position;
                }
                invalidate();
            }
        });
    }

    @Override
    public void setDuration(long duration) {
        super.setDuration(duration);
        mDuration = duration;
        invalidate();
    }

    @Override
    public void setPosition(long position) {
        super.setPosition(position);
        mPosition = position;
        if (mScrubbing) {
            mScrubPosition = position;
        }
        invalidate();
    }

    @Override
    public void setBufferedPosition(long bufferedPosition) {
        super.setBufferedPosition(bufferedPosition);
        mBufferedPosition = bufferedPosition;
        invalidate();
    }

    @Override
    public void onDraw(Canvas canvas) {
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;

        float left = getPaddingLeft() + scrubberPaddingPx;
        float right = width - getPaddingRight() - scrubberPaddingPx;
        float trackWidth = Math.max(1f, right - left);
        float centerY = height / 2f;

        boolean active = isFocused() || mScrubbing || isPressed();
        float barHeight = active ? focusedBarHeightPx : normalBarHeightPx;
        float radius = barHeight / 2f;
        float top = centerY - radius;
        float bottom = centerY + radius;

        // 1. Full-pill rounded unplayed track
        trackRect.set(left, top, right, bottom);
        canvas.drawRoundRect(trackRect, radius, radius, unplayedPaint);

        if (mDuration > 0 && mDuration != C.TIME_UNSET) {
            // 2. Full-pill rounded buffered portion
            float bufferedFraction = clamp01((float) mBufferedPosition / (float) mDuration);
            float bufferedRight = left + trackWidth * bufferedFraction;
            if (bufferedRight > left) {
                bufferedRect.set(left, top, Math.max(left + barHeight, bufferedRight), bottom);
                canvas.drawRoundRect(bufferedRect, radius, radius, bufferedPaint);
            }

            // 3. Full-pill rounded played portion (solid #E50914 — pops thicker on focus without fading)
            playedPaint.setColor(0xFFE50914);
            long displayPos = mScrubbing ? mScrubPosition : mPosition;
            float playedFraction = clamp01((float) displayPos / (float) mDuration);
            float thumbX = left + trackWidth * playedFraction;
            if (thumbX > left) {
                playedRect.set(left, top, Math.max(left + barHeight, thumbX), bottom);
                canvas.drawRoundRect(playedRect, radius, radius, playedPaint);
            }

            // 4. Smooth anti-aliased circular scrubber orb with soft elevation shadow
            float thumbRadius = mScrubbing ? draggedThumbRadiusPx : (isFocused() ? focusedThumbRadiusPx : normalThumbRadiusPx);
            canvas.drawCircle(thumbX, centerY + (1.2f * density), thumbRadius + (1.2f * density), scrubberShadowPaint);
            canvas.drawCircle(thumbX, centerY, thumbRadius, scrubberPaint);
        }
    }

    private float clamp01(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }
}
