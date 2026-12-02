/*
 * Copyright (C) 2023-2024 the risingOS Android Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.wallpapers;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.HardwareRenderer;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.view.WindowManager;

import java.util.Random;

public class WallpaperUtils {

    private static final int RADIAL_BLUR_MAX_DIM = 720;

    private static Bitmap toSoftwareArgb8888(Bitmap bitmap, boolean mutable) {
        if (bitmap == null || bitmap.isRecycled()) {
            return null;
        }
        if (!mutable
                && bitmap.getConfig() == Bitmap.Config.ARGB_8888) {
            return bitmap;
        }
        return bitmap.copy(Bitmap.Config.ARGB_8888, mutable);
    }

    private static void safeRecycle(Bitmap candidate, Bitmap original) {
        if (candidate != null && candidate != original && !candidate.isRecycled()) {
            candidate.recycle();
        }
    }

    public static Bitmap resizeAndCompress(Bitmap bitmap, Context context) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0 || context == null) {
            return bitmap;
        }
        WindowManager wm = context.getSystemService(WindowManager.class);
        if (wm == null) {
            return bitmap;
        }
        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        int screenWidth = bounds.width();
        int screenHeight = bounds.height();
        if (screenWidth <= 0 || screenHeight <= 0) {
            return bitmap;
        }

        if (bitmap.getWidth() >= screenWidth && bitmap.getHeight() >= screenHeight) {
            return bitmap;
        }

        float scale = Math.max(
                (float) screenWidth / bitmap.getWidth(),
                (float) screenHeight / bitmap.getHeight());
        int targetWidth = Math.max(1, Math.round(bitmap.getWidth() * scale));
        int targetHeight = Math.max(1, Math.round(bitmap.getHeight() * scale));
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true);
    }

    public static Bitmap getDimmedBitmap(Bitmap bitmap, int dimLevel) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        float dimFactor = 1 - (Math.max(0, Math.min(dimLevel, 100)) / 100f);
        Bitmap src = toSoftwareArgb8888(bitmap, false);
        if (src == null) return bitmap;
        try {
            Bitmap dimmedBitmap = Bitmap.createBitmap(
                    src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(dimmedBitmap);
            Paint paint = new Paint();
            ColorMatrix colorMatrix = new ColorMatrix();
            colorMatrix.setScale(dimFactor, dimFactor, dimFactor, 1.0f);
            paint.setColorFilter(new ColorMatrixColorFilter(colorMatrix));
            canvas.drawBitmap(src, 0, 0, paint);
            return dimmedBitmap;
        } finally {
            safeRecycle(src, bitmap);
        }
    }

    public static Bitmap getBlurredBitmap(Bitmap bitmap, int radius, Context context) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        float blurRadius = Math.max(1f, Math.min(radius, 150f));

        ImageReader imageReader = ImageReader.newInstance(
                bitmap.getWidth(), bitmap.getHeight(),
                PixelFormat.RGBA_8888, 1,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT);

        HardwareRenderer hardwareRenderer = new HardwareRenderer();
        RenderNode renderNode = new RenderNode("BlurEffect");
        Image image = null;
        HardwareBuffer hardwareBuffer = null;

        try {
            hardwareRenderer.setSurface(imageReader.getSurface());
            hardwareRenderer.setContentRoot(renderNode);
            renderNode.setPosition(0, 0, imageReader.getWidth(), imageReader.getHeight());

            RenderEffect blurEffect = RenderEffect.createBlurEffect(
                    blurRadius, blurRadius, Shader.TileMode.MIRROR);
            renderNode.setRenderEffect(blurEffect);

            RecordingCanvas canvas = renderNode.beginRecording();
            try {
                canvas.drawBitmap(bitmap, 0f, 0f, null);
            } finally {
                renderNode.endRecording();
            }

            hardwareRenderer.createRenderRequest()
                    .setWaitForPresent(true)
                    .syncAndDraw();

            image = imageReader.acquireNextImage();
            if (image == null) {
                return bitmap;
            }
            hardwareBuffer = image.getHardwareBuffer();
            if (hardwareBuffer == null) {
                return bitmap;
            }
            Bitmap wrapped = Bitmap.wrapHardwareBuffer(hardwareBuffer, null);
            if (wrapped == null) {
                return bitmap;
            }
            try {
                Bitmap copy = wrapped.copy(Bitmap.Config.ARGB_8888, false);
                return copy != null ? copy : bitmap;
            } finally {
                wrapped.recycle();
            }
        } finally {
            if (hardwareBuffer != null) {
                hardwareBuffer.close();
            }
            if (image != null) {
                image.close();
            }
            renderNode.discardDisplayList();
            hardwareRenderer.destroy();
            imageReader.close();
        }
    }

    public static Bitmap getFilmGrain(Bitmap bitmap, Context context) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        Bitmap src = toSoftwareArgb8888(bitmap, false);
        if (src == null) return bitmap;
        Bitmap scaled = null;
        Bitmap working = null;
        try {
            WindowManager wm = context != null
                    ? context.getSystemService(WindowManager.class) : null;
            if (wm != null) {
                Rect bounds = wm.getCurrentWindowMetrics().getBounds();
                if (bounds.width() > 0 && bounds.height() > 0
                        && (src.getWidth() > bounds.width() || src.getHeight() > bounds.height())) {
                    scaled = Bitmap.createScaledBitmap(src, bounds.width(), bounds.height(), true);
                }
            }
            Bitmap base = scaled != null ? scaled : src;
            working = base.copy(Bitmap.Config.ARGB_8888, true);
            if (working == null) {
                return bitmap;
            }
            int width = working.getWidth();
            int height = working.getHeight();
            Random random = new Random();
            int[] pixels = new int[width * height];
            working.getPixels(pixels, 0, width, 0, 0, width, height);

            for (int i = 0; i < pixels.length; i++) {
                int pixel = pixels[i];
                int alpha = (pixel >> 24) & 0xff;
                int red = (pixel >> 16) & 0xff;
                int green = (pixel >> 8) & 0xff;
                int blue = pixel & 0xff;

                int noise = random.nextInt(51) - 25;
                red = Math.max(0, Math.min(255, red + noise));
                green = Math.max(0, Math.min(255, green + noise));
                blue = Math.max(0, Math.min(255, blue + noise));

                pixels[i] = (alpha << 24) | (red << 16) | (green << 8) | blue;
            }

            working.setPixels(pixels, 0, width, 0, 0, width, height);
            Bitmap result = working;
            working = null;
            return result;
        } finally {
            safeRecycle(working, bitmap);
            safeRecycle(scaled, bitmap);
            safeRecycle(src, bitmap);
        }
    }

    public static Bitmap getChromaticAberrationEffect(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        Bitmap src = toSoftwareArgb8888(bitmap, false);
        if (src == null) return bitmap;
        try {
            int width = src.getWidth();
            int height = src.getHeight();

            int[] srcPixels = new int[width * height];
            int[] dstPixels = new int[width * height];
            src.getPixels(srcPixels, 0, width, 0, 0, width, height);

            int offset = 5;
            for (int y = 0; y < height; y++) {
                int row = y * width;
                for (int x = 0; x < width; x++) {
                    int redX = Math.max(0, Math.min(width - 1, x - offset));
                    int blueX = Math.min(width - 1, Math.max(0, x + offset));

                    int redPixel = srcPixels[row + redX];
                    int greenPixel = srcPixels[row + x];
                    int bluePixel = srcPixels[row + blueX];

                    int alpha = (greenPixel >> 24) & 0xff;
                    int red = (redPixel >> 16) & 0xff;
                    int green = (greenPixel >> 8) & 0xff;
                    int blue = bluePixel & 0xff;

                    dstPixels[row + x] = (alpha << 24) | (red << 16) | (green << 8) | blue;
                }
            }

            Bitmap result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            result.setPixels(dstPixels, 0, width, 0, 0, width, height);
            return result;
        } finally {
            safeRecycle(src, bitmap);
        }
    }

    public static Bitmap getVignetteEffect(Bitmap bitmap, float intensity) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        Bitmap mutableBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true);
        if (mutableBitmap == null) return bitmap;
        Canvas canvas = new Canvas(mutableBitmap);
        int width = mutableBitmap.getWidth();
        int height = mutableBitmap.getHeight();

        float centerX = width / 2f;
        float centerY = height / 2f;
        float maxRadius = Math.max(1f, (float) Math.sqrt(centerX * centerX + centerY * centerY));

        float clamped = Math.max(0f, Math.min(1f, intensity));
        int vignetteAlpha = (int) (clamped * 255) & 0xff;
        RadialGradient gradient = new RadialGradient(
                centerX, centerY, maxRadius,
                new int[]{0x00000000, (vignetteAlpha << 24)},
                new float[]{0.5f, 1.0f},
                Shader.TileMode.CLAMP);

        Paint paint = new Paint();
        paint.setShader(gradient);
        canvas.drawRect(0, 0, width, height, paint);
        return mutableBitmap;
    }

    public static Bitmap getPixelationEffect(Bitmap bitmap, int pixelSize) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int safePixelSize = Math.max(1, Math.min(pixelSize, Math.min(width, height)));
        int downWidth = Math.max(1, width / safePixelSize);
        int downHeight = Math.max(1, height / safePixelSize);

        Bitmap src = toSoftwareArgb8888(bitmap, false);
        if (src == null) return bitmap;
        Bitmap downscaled = null;
        Bitmap upscaled = null;
        try {
            downscaled = Bitmap.createScaledBitmap(src, downWidth, downHeight, false);
            upscaled = Bitmap.createScaledBitmap(downscaled, width, height, false);
            Bitmap result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            canvas.drawBitmap(upscaled, 0, 0, null);
            return result;
        } finally {
            if (upscaled != null && upscaled != downscaled && upscaled != src && upscaled != bitmap) {
                upscaled.recycle();
            }
            if (downscaled != null && downscaled != src && downscaled != bitmap) {
                downscaled.recycle();
            }
            safeRecycle(src, bitmap);
        }
    }

    private static Bitmap applyColorMatrix(Bitmap bitmap, ColorMatrix colorMatrix) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        Bitmap src = toSoftwareArgb8888(bitmap, false);
        if (src == null) return bitmap;
        try {
            Bitmap result = Bitmap.createBitmap(
                    src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            Paint paint = new Paint();
            paint.setColorFilter(new ColorMatrixColorFilter(colorMatrix));
            canvas.drawBitmap(src, 0, 0, paint);
            return result;
        } finally {
            safeRecycle(src, bitmap);
        }
    }

    public static Bitmap getSaturationEffect(Bitmap bitmap, float saturation) {
        ColorMatrix colorMatrix = new ColorMatrix();
        colorMatrix.setSaturation(saturation);
        return applyColorMatrix(bitmap, colorMatrix);
    }

    public static Bitmap getSepiaEffect(Bitmap bitmap) {
        ColorMatrix colorMatrix = new ColorMatrix();
        colorMatrix.set(new float[]{
            0.393f, 0.769f, 0.189f, 0, 0,
            0.349f, 0.686f, 0.168f, 0, 0,
            0.272f, 0.534f, 0.131f, 0, 0,
            0, 0, 0, 1, 0
        });
        return applyColorMatrix(bitmap, colorMatrix);
    }

    public static Bitmap getSharpenEffect(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        Bitmap mutableBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true);
        if (mutableBitmap == null) return bitmap;
        int width = mutableBitmap.getWidth();
        int height = mutableBitmap.getHeight();
        if (width < 3 || height < 3) {
            return mutableBitmap;
        }

        int[] pixels = new int[width * height];
        mutableBitmap.getPixels(pixels, 0, width, 0, 0, width, height);

        float[] kernel = {
            0, -1, 0,
            -1, 5, -1,
            0, -1, 0
        };

        int[] result = new int[width * height];
        System.arraycopy(pixels, 0, result, 0, pixels.length);

        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                float red = 0, green = 0, blue = 0;

                for (int ky = -1; ky <= 1; ky++) {
                    for (int kx = -1; kx <= 1; kx++) {
                        int pixel = pixels[(y + ky) * width + (x + kx)];
                        float kernelVal = kernel[(ky + 1) * 3 + (kx + 1)];

                        red += ((pixel >> 16) & 0xff) * kernelVal;
                        green += ((pixel >> 8) & 0xff) * kernelVal;
                        blue += (pixel & 0xff) * kernelVal;
                    }
                }

                int alpha = (pixels[y * width + x] >> 24) & 0xff;
                red = Math.max(0, Math.min(255, red));
                green = Math.max(0, Math.min(255, green));
                blue = Math.max(0, Math.min(255, blue));

                result[y * width + x] = (alpha << 24)
                        | ((int) red << 16) | ((int) green << 8) | (int) blue;
            }
        }

        mutableBitmap.setPixels(result, 0, width, 0, 0, width, height);
        return mutableBitmap;
    }

    public static Bitmap getGrayscaleEffect(Bitmap bitmap) {
        ColorMatrix colorMatrix = new ColorMatrix();
        colorMatrix.setSaturation(0);
        return applyColorMatrix(bitmap, colorMatrix);
    }

    public static Bitmap getNegativeEffect(Bitmap bitmap) {
        ColorMatrix colorMatrix = new ColorMatrix(new float[]{
            -1, 0, 0, 0, 255,
            0, -1, 0, 0, 255,
            0, 0, -1, 0, 255,
            0, 0, 0, 1, 0
        });
        return applyColorMatrix(bitmap, colorMatrix);
    }

    public static Bitmap getRadialBlurEffect(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        Bitmap src = toSoftwareArgb8888(bitmap, false);
        if (src == null) return bitmap;
        Bitmap work = null;
        Bitmap blurredWork = null;
        try {
            int origWidth = src.getWidth();
            int origHeight = src.getHeight();
            int maxDim = Math.max(origWidth, origHeight);
            if (maxDim > RADIAL_BLUR_MAX_DIM) {
                float scale = (float) RADIAL_BLUR_MAX_DIM / maxDim;
                int w = Math.max(1, Math.round(origWidth * scale));
                int h = Math.max(1, Math.round(origHeight * scale));
                work = Bitmap.createScaledBitmap(src, w, h, true);
            }
            Bitmap target = work != null ? work : src;
            int width = target.getWidth();
            int height = target.getHeight();

            int[] srcPixels = new int[width * height];
            int[] dstPixels = new int[width * height];
            target.getPixels(srcPixels, 0, width, 0, 0, width, height);

            float centerX = width / 2f;
            float centerY = height / 2f;
            int samples = 10;
            float strength = 0.05f;

            for (int y = 0; y < height; y++) {
                float dirY = y - centerY;
                int row = y * width;
                for (int x = 0; x < width; x++) {
                    float dirX = x - centerX;
                    if (dirX == 0f && dirY == 0f) {
                        dstPixels[row + x] = srcPixels[row + x];
                        continue;
                    }

                    int totalRed = 0, totalGreen = 0, totalBlue = 0, totalAlpha = 0;
                    int count = 0;
                    for (int s = 0; s < samples; s++) {
                        float factor = ((float) s / samples) * strength;
                        int sampleX = (int) (x - dirX * factor);
                        int sampleY = (int) (y - dirY * factor);
                        if (sampleX >= 0 && sampleX < width && sampleY >= 0 && sampleY < height) {
                            int pixel = srcPixels[sampleY * width + sampleX];
                            totalAlpha += (pixel >> 24) & 0xff;
                            totalRed += (pixel >> 16) & 0xff;
                            totalGreen += (pixel >> 8) & 0xff;
                            totalBlue += pixel & 0xff;
                            count++;
                        }
                    }

                    if (count == 0) {
                        dstPixels[row + x] = srcPixels[row + x];
                    } else {
                        dstPixels[row + x] = ((totalAlpha / count) << 24)
                                | ((totalRed / count) << 16)
                                | ((totalGreen / count) << 8)
                                | (totalBlue / count);
                    }
                }
            }

            blurredWork = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            blurredWork.setPixels(dstPixels, 0, width, 0, 0, width, height);
            if (width == origWidth && height == origHeight) {
                Bitmap result = blurredWork;
                blurredWork = null;
                return result;
            }
            return Bitmap.createScaledBitmap(blurredWork, origWidth, origHeight, true);
        } finally {
            safeRecycle(blurredWork, bitmap);
            safeRecycle(work, bitmap);
            safeRecycle(src, bitmap);
        }
    }

    public static Bitmap getPosterizeEffect(Bitmap bitmap, int levels) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        Bitmap mutableBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true);
        if (mutableBitmap == null) return bitmap;
        int width = mutableBitmap.getWidth();
        int height = mutableBitmap.getHeight();
        int[] pixels = new int[width * height];
        mutableBitmap.getPixels(pixels, 0, width, 0, 0, width, height);

        int safeLevels = Math.max(2, Math.min(levels, 255));
        int step = Math.max(1, 256 / safeLevels);

        for (int i = 0; i < pixels.length; i++) {
            int pixel = pixels[i];
            int alpha = (pixel >> 24) & 0xff;
            int red = (pixel >> 16) & 0xff;
            int green = (pixel >> 8) & 0xff;
            int blue = pixel & 0xff;

            red = (red / step) * step;
            green = (green / step) * step;
            blue = (blue / step) * step;

            pixels[i] = (alpha << 24) | (red << 16) | (green << 8) | blue;
        }

        mutableBitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        return mutableBitmap;
    }
}
