/*
 *  Copyright (C) 2018 The OmniROM Project
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package com.android.systemui.android.header;

import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.ImageDecoder;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Calendar;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.android.internal.util.expressiveos.ImageHelper;
import com.android.systemui.res.R;

public class FileHeaderProvider implements
        StatusBarHeaderMachine.IStatusBarHeaderProvider {

    public static final String TAG = "FileHeaderProvider";
    private static final boolean DEBUG = false;
    private static final String HEADER_FILE_NAME = "custom_file_header_image";

    private Context mContext;
    private volatile Drawable mImage;
    private final ExecutorService mIoExecutor = Executors.newSingleThreadExecutor();

    public FileHeaderProvider(Context context) {
        mContext = context;
    }

    @Override
    public String getName() {
        return "file";
    }

    @Override
    public void settingsChanged(Uri uri) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            mIoExecutor.execute(() -> {
                applySettingsChanged(uri);
                Intent intent = new Intent(StatusBarHeaderMachine.STATUS_BAR_HEADER_UPDATE_ACTION);
                intent.setPackage(mContext.getPackageName());
                mContext.sendBroadcast(intent);
            });
            return;
        }
        applySettingsChanged(uri);
    }

    private void applySettingsChanged(Uri uri) {
        final boolean customHeader = Settings.System.getIntForUser(mContext.getContentResolver(),
                Settings.System.STATUS_BAR_CUSTOM_HEADER, 0,
                UserHandle.USER_CURRENT) == 1;

        if (uri != null && uri.equals(Settings.System.getUriFor(
                Settings.System.STATUS_BAR_FILE_HEADER_IMAGE))) {
            String imageUri = Settings.System.getStringForUser(mContext.getContentResolver(),
                    Settings.System.STATUS_BAR_FILE_HEADER_IMAGE,
                    UserHandle.USER_CURRENT);
            if (imageUri != null) {
                saveHeaderImage(Uri.parse(imageUri));
            }
        }
        mImage = null;
        if (customHeader) {
            loadHeaderImage();
        }
    }

    @Override
    public void enableProvider() {
        settingsChanged(null);
    }

    @Override
    public void disableProvider() {
    }

    private void saveHeaderImage(Uri imageUri) {
        if (DEBUG) Log.i(TAG, "Save header image " + imageUri);

        if (imageUri == null) {
            Log.e(TAG, "Image URI is null");
            return;
        }

        File file = new File(mContext.getFilesDir(), HEADER_FILE_NAME);
        try (InputStream imageStream = mContext.getContentResolver().openInputStream(imageUri);
             FileOutputStream output = new FileOutputStream(file)) {

            if (imageStream == null) {
                Log.e(TAG, "Unable to open input stream for URI: " + imageUri);
                return;
            }
            byte[] buffer = new byte[8 * 1024];
            int read;

            while ((read = imageStream.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            output.flush();
            if (DEBUG) Log.i(TAG, "Saved header image " + file.getAbsolutePath());
        } catch (Exception e) {
            Log.e(TAG, "Save header image failed for URI: " + imageUri, e);
        }
    }

    private void loadHeaderImage() {
        File file = new File(mContext.getFilesDir(), HEADER_FILE_NAME);
        if (file.exists()) {
            if (DEBUG) Log.i(TAG, "Load header image");
            try {
                DisplayMetrics dm = mContext.getResources().getDisplayMetrics();
                final int maxWidth = Math.max(dm.widthPixels, dm.heightPixels);
                final int maxHeight = Math.max(1, maxWidth / 2);
                ImageDecoder.Source source = ImageDecoder.createSource(file);
                mImage = ImageDecoder.decodeDrawable(source, (decoder, info, s) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int srcW = info.getSize().getWidth();
                    int srcH = info.getSize().getHeight();
                    if (srcW > maxWidth || srcH > maxHeight) {
                        float scale = Math.min(
                                (float) maxWidth / srcW,
                                (float) maxHeight / srcH);
                        decoder.setTargetSize(
                                Math.max(1, Math.round(srcW * scale)),
                                Math.max(1, Math.round(srcH * scale)));
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Failed to decode header image", e);
            }
        }
    }

    @Override
    public Drawable getCurrent(final Calendar now) {
        return mImage;
    }
}
