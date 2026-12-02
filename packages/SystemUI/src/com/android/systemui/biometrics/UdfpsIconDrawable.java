/*
 * Copyright (C) 2025 VoltageOS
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

package com.android.systemui.biometrics;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.ColorFilter;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;

import com.android.internal.util.expressiveos.Utils;
import com.android.systemui.Dependency;
import com.android.systemui.tuner.TunerService;

/**
 * Abstract base class for drawable displayed when the finger is not touching the
 * sensor area.
 */
public abstract class UdfpsIconDrawable extends Drawable {

    private static final String TAG = "UdfpsIconDrawable";
    private static final String UDFPS_ICON = "system:" + Settings.System.UDFPS_ICON;
    private static final String UDFPS_RESOURCES_PACKAGE = "org.expressiveos.udfps.icons";

    @NonNull private final Context mContext;
    private Drawable mUdfpsDrawable;
    private Resources mUdfpsRes;
    private String[] mUdfpsIcons;
    private boolean mRegistered;

    private final TunerService.Tunable mTunable = (key, newValue) -> {
        if (UDFPS_ICON.equals(key)) {
            updateSelectedIcon(TunerService.parseInteger(newValue, 0));
        }
    };

    public UdfpsIconDrawable(@NonNull Context context) {
        mContext = context;
        init();
    }

    private void init() {
        if (Utils.isPackageInstalled(mContext, UDFPS_RESOURCES_PACKAGE)) {
            try {
                PackageManager pm = mContext.getPackageManager();
                mUdfpsRes = pm.getResourcesForApplication(UDFPS_RESOURCES_PACKAGE);
                int res = mUdfpsRes.getIdentifier("udfps_icons", "array", UDFPS_RESOURCES_PACKAGE);
                if (res != 0) {
                    mUdfpsIcons = mUdfpsRes.getStringArray(res);
                    int selectedIcon = Settings.System.getIntForUser(
                            mContext.getContentResolver(),
                            Settings.System.UDFPS_ICON,
                            0,
                            UserHandle.USER_CURRENT);
                    updateSelectedIcon(selectedIcon);
                }
            } catch (PackageManager.NameNotFoundException | Resources.NotFoundException e) {
                Log.e(TAG, "Failed to load UDFPS icon resources", e);
                mUdfpsRes = null;
                mUdfpsIcons = null;
            }
        }
    }

    private void updateSelectedIcon(int selectedIcon) {
        if (mUdfpsDrawable != null) {
            mUdfpsDrawable.setCallback(null);
            mUdfpsDrawable = null;
        }
        if (mUdfpsRes != null && mUdfpsIcons != null
                && selectedIcon > 0 && selectedIcon < mUdfpsIcons.length) {
            mUdfpsDrawable = loadDrawable(mUdfpsRes, mUdfpsIcons[selectedIcon]);
            if (mUdfpsDrawable != null) {
                mUdfpsDrawable.setBounds(getBounds());
            }
        }
        invalidateSelf();
    }

    public void register() {
        if (!mRegistered && mUdfpsIcons != null) {
            Dependency.get(TunerService.class).addTunable(mTunable, UDFPS_ICON);
            mRegistered = true;
        }
    }

    public void destroy() {
        if (mRegistered) {
            Dependency.get(TunerService.class).removeTunable(mTunable);
            mRegistered = false;
        }
        if (mUdfpsDrawable != null) {
            mUdfpsDrawable.setCallback(null);
            mUdfpsDrawable = null;
        }
    }

    @Override
    public void setAlpha(int alpha) {
        if (mUdfpsDrawable != null) {
            mUdfpsDrawable.setAlpha(alpha);
        }
        invalidateSelf();
    }

    @Nullable
    Drawable getUdfpsDrawable() {
        return mUdfpsDrawable;
    }

    @Nullable
    private Drawable loadDrawable(Resources res, String resName) {
        if (res == null || resName == null || resName.isEmpty()) {
            return null;
        }
        int resId = res.getIdentifier(resName, "drawable", UDFPS_RESOURCES_PACKAGE);
        if (resId == 0) {
            return null;
        }
        try {
            return ResourcesCompat.getDrawable(res, resId, null);
        } catch (Resources.NotFoundException e) {
            Log.w(TAG, "UDFPS icon drawable not found: " + resName, e);
            return null;
        }
    }

    @Override
    public void setBounds(int left, int top, int right, int bottom) {
        super.setBounds(left, top, right, bottom);
        if (mUdfpsDrawable != null) {
            mUdfpsDrawable.setBounds(left, top, right, bottom);
        }
        invalidateSelf();
    }

    @Override
    public void setBounds(Rect bounds) {
        super.setBounds(bounds);
        if (mUdfpsDrawable != null) {
            mUdfpsDrawable.setBounds(bounds);
        }
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        if (mUdfpsDrawable != null) {
            mUdfpsDrawable.setBounds(bounds);
        }
        invalidateSelf();
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        // Do not set color filter
    }

    @Override
    public int getOpacity() {
        return 0;
    }
}
