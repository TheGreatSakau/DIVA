package com.streamvault.tv.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PointF;
import android.media.FaceDetector;

import androidx.annotation.NonNull;

import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Subject- and face-aware hero banner crop transformation for Glide.
 * Detects faces (with headroom so heads/eyes are never sliced off) and falls back
 * to upper-weighted visual saliency so the main subject stays cleanly framed inside
 * wide cinema TV hero cards.
 */
public class SmartSubjectCropTransformation extends BitmapTransformation {

    private static final String ID = "com.streamvault.tv.ui.SmartSubjectCropTransformation.v1";
    private static final byte[] ID_BYTES = ID.getBytes(StandardCharsets.UTF_8);

    @Override
    protected Bitmap transform(@NonNull BitmapPool pool, @NonNull Bitmap toTransform, int outWidth, int outHeight) {
        if (toTransform == null || outWidth <= 0 || outHeight <= 0) {
            return toTransform;
        }
        int srcW = toTransform.getWidth();
        int srcH = toTransform.getHeight();
        if (srcW == outWidth && srcH == outHeight) {
            return toTransform;
        }

        float scale;
        float dx = 0f;
        float dy = 0f;

        if (srcW * outHeight > outWidth * srcH) {
            // Source is wider than target: crop horizontally (center)
            scale = (float) outHeight / (float) srcH;
            dx = (outWidth - srcW * scale) * 0.5f;
        } else {
            // Source is taller than target (16:9 backdrop inside wider hero banner):
            // smart vertical crop preserving faces & upper-third subjects!
            scale = (float) outWidth / (float) srcW;
            float scaledH = srcH * scale;
            float excessH = Math.max(0f, scaledH - outHeight);
            float cropTopFraction = computeSmartVerticalCropFraction(toTransform, outHeight / scaledH);
            dy = -excessH * cropTopFraction;
        }

        Bitmap result = pool.get(outWidth, outHeight, Bitmap.Config.ARGB_8888);
        result.setHasAlpha(toTransform.hasAlpha());
        Canvas canvas = new Canvas(result);
        Matrix matrix = new Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate(dx, dy);
        Paint paint = new Paint(Paint.DITHER_FLAG | Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(toTransform, matrix, paint);
        return result;
    }

    /**
     * Returns a fraction in [0f, 1f] indicating where the visible vertical window starts
     * within the excess vertical space (0f = top-aligned, 0.5f = center, 1f = bottom-aligned).
     */
    private float computeSmartVerticalCropFraction(Bitmap src, float visibleHeightFraction) {
        float maxStartRatio = Math.max(0.001f, 1f - visibleHeightFraction);
        try {
            // Downscale quickly to <= 240px wide (even width required for FaceDetector)
            int thumbW = Math.min(240, src.getWidth());
            thumbW = (thumbW / 2) * 2;
            if (thumbW < 32) return 0.16f;
            int thumbH = Math.max(18, Math.round(src.getHeight() * ((float) thumbW / src.getWidth())));

            Bitmap rgb565 = Bitmap.createBitmap(thumbW, thumbH, Bitmap.Config.RGB_565);
            Canvas c = new Canvas(rgb565);
            Matrix m = new Matrix();
            m.setScale((float) thumbW / src.getWidth(), (float) thumbH / src.getHeight());
            c.drawBitmap(src, m, new Paint(Paint.FILTER_BITMAP_FLAG));

            // 1. Face detection (works great on live-action & many animated posters/backdrops)
            FaceDetector.Face[] faces = new FaceDetector.Face[4];
            FaceDetector detector = new FaceDetector(thumbW, thumbH, faces.length);
            int found = detector.findFaces(rgb565, faces);

            float bestHeadTop = 1f;
            float weightedCenterSum = 0f;
            float weightSum = 0f;
            int validFaces = 0;

            for (int i = 0; i < found; i++) {
                FaceDetector.Face f = faces[i];
                if (f != null && f.confidence() >= 0.35f) {
                    PointF mid = new PointF();
                    f.getMidPoint(mid);
                    float eyeDist = Math.max(thumbH * 0.04f, f.eyesDistance());
                    // Generous headroom above eyes (~2.1x eye distance covers forehead & hair)
                    float headTopRatio = Math.max(0f, (mid.y - eyeDist * 2.1f) / thumbH);
                    float faceCenterRatio = (mid.y + eyeDist * 0.3f) / thumbH;
                    float w = f.confidence() * eyeDist;
                    bestHeadTop = Math.min(bestHeadTop, headTopRatio);
                    weightedCenterSum += faceCenterRatio * w;
                    weightSum += w;
                    validFaces++;
                }
            }

            if (validFaces > 0 && weightSum > 0f) {
                rgb565.recycle();
                float faceCenter = weightedCenterSum / weightSum;
                // Place faces comfortably in the upper-middle (~38% down from top of visible window)
                float desiredStart = faceCenter - (visibleHeightFraction * 0.38f);
                // Strictly keep the highest detected head top inside frame with ~4% margin
                float maxAllowedStartForHead = Math.max(0f, bestHeadTop - 0.04f);
                float finalStart = Math.min(desiredStart, maxAllowedStartForHead);
                return clamp01(finalStart / maxStartRatio);
            }

            // 2. Fallback for stylized animation / sci-fi scenes: upper-weighted detail/edge saliency
            int[] pixels = new int[thumbW * thumbH];
            rgb565.getPixels(pixels, 0, thumbW, 0, 0, thumbW, thumbH);
            rgb565.recycle();

            int bands = 12;
            float[] bandEnergy = new float[bands];
            for (int y = 1; y < thumbH - 1; y++) {
                int band = Math.min(bands - 1, (y * bands) / thumbH);
                int row = y * thumbW;
                float rowSum = 0f;
                // Focus slightly more on center-to-right main subject zone (x: 15%..95%)
                int xStart = (int) (thumbW * 0.15f);
                int xEnd = (int) (thumbW * 0.95f);
                for (int x = xStart; x < xEnd; x += 2) {
                    int p = pixels[row + x];
                    int pr = pixels[row + Math.min(thumbW - 1, x + 2)];
                    int pd = pixels[row + thumbW + x];
                    int lum = (((p >> 16) & 0xFF) * 3 + ((p >> 8) & 0xFF) * 6 + (p & 0xFF)) / 10;
                    int lumR = (((pr >> 16) & 0xFF) * 3 + ((pr >> 8) & 0xFF) * 6 + (pr & 0xFF)) / 10;
                    int lumD = (((pd >> 16) & 0xFF) * 3 + ((pd >> 8) & 0xFF) * 6 + (pd & 0xFF)) / 10;
                    rowSum += Math.abs(lum - lumR) + Math.abs(lum - lumD);
                }
                bandEnergy[band] += rowSum;
            }

            // Strongly favor keeping top/upper-third subjects intact (characters' heads live in bands 0..5)
            float energyWeightedY = 0f;
            float totalEnergy = 0f;
            for (int b = 0; b < bands; b++) {
                float bandCenter = (b + 0.5f) / bands;
                // Upper-bias prior: bands near top-third get higher weight than bottom floor/legs
                float upperPrior = (b <= 5) ? 1.45f : 0.70f;
                float e = bandEnergy[b] * upperPrior;
                energyWeightedY += bandCenter * e;
                totalEnergy += e;
            }

            if (totalEnergy > 0f) {
                float saliencyY = energyWeightedY / totalEnergy;
                // Bias start toward top so stylized heads (like Spider-Verse) are never sliced off
                float desiredStart = saliencyY - (visibleHeightFraction * 0.48f);
                // Cap maximum top crop at 0.25 of excess so the upper 20% headroom is always preserved
                return Math.min(0.25f, clamp01(desiredStart / maxStartRatio));
            }
        } catch (Throwable ignored) {
            // Safe fallback
        }
        return 0.12f;
    }

    private float clamp01(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SmartSubjectCropTransformation;
    }

    @Override
    public int hashCode() {
        return ID.hashCode();
    }

    @Override
    public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
        messageDigest.update(ID_BYTES);
    }
}
