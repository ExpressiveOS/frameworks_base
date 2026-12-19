/*
 * Copyright (C) 2016 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.systemui.statusbar;

import static com.google.common.truth.Truth.assertThat;

import static junit.framework.Assert.assertEquals;
import static junit.framework.Assert.assertFalse;
import static junit.framework.Assert.assertNotNull;
import static junit.framework.Assert.assertNull;
import static junit.framework.Assert.assertTrue;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import android.app.Notification;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.ShapeDrawable;
import android.os.Bundle;
import android.os.UserHandle;
import android.platform.test.annotations.EnableFlags;
import android.service.notification.StatusBarNotification;
import android.view.View.MeasureSpec;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.internal.statusbar.StatusBarIcon;
import com.android.internal.util.ContrastColorUtil;
import com.android.systemui.SysuiTestCase;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.notification.NotificationContentDescription;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.junit.runner.RunWith;
import org.mockito.ArgumentMatcher;
import org.robolectric.shadows.ShadowLooper;

@SmallTest
@RunWith(AndroidJUnit4.class)
public class StatusBarIconViewTest extends SysuiTestCase {

    private static final int TEST_STATUS_BAR_HEIGHT = 150;

    @Rule
    public ExpectedException mThrown = ExpectedException.none();

    private StatusBarIconView mIconView;
    private StatusBarIcon mStatusBarIcon = mock(StatusBarIcon.class);

    private PackageManager mPackageManagerSpy;
    private Context mContext;
    private Resources mMockResources;

    @Before
    public void setUp() throws Exception {
        // Set up context such that asking for "mockPackage" resources returns mMockResources.
        mMockResources = mock(Resources.class);
        doReturn(new Configuration()).when(mMockResources).getConfiguration();
        mPackageManagerSpy = spy(getContext().getPackageManager());
        doReturn(mMockResources).when(mPackageManagerSpy)
                .getResourcesForApplication(eq("mockPackage"));
        doReturn(mMockResources).when(mPackageManagerSpy).getResourcesForApplication(argThat(
                (ArgumentMatcher<ApplicationInfo>) o -> "mockPackage".equals(o.packageName)));
        mContext = new ContextWrapper(getContext()) {
            @Override
            public PackageManager getPackageManager() {
                return mPackageManagerSpy;
            }
        };

        mIconView = new StatusBarIconView(mContext, "test_slot", null);
        mStatusBarIcon = new StatusBarIcon(UserHandle.ALL, "mockPackage",
                Icon.createWithResource(mContext, R.drawable.ic_android), 0, 0, "",
                StatusBarIcon.Type.SystemIcon);
    }

    @Test
    public void testSetClearsGrayscale() {
        mIconView.setTag(R.id.icon_is_grayscale, true);
        mIconView.set(mStatusBarIcon);
        assertNull(mIconView.getTag(R.id.icon_is_grayscale));
    }

    @Test
    public void testSettingOomingIconDoesNotThrowOom() {
        when(mMockResources.getDrawable(anyInt(), any())).thenThrow(new OutOfMemoryError("mocked"));
        mStatusBarIcon.icon = Icon.createWithResource("mockPackage", R.drawable.ic_android);

        assertFalse(mIconView.set(mStatusBarIcon));
    }

    @Test
    public void testGetContrastedStaticDrawableColor() {
        mIconView.setStaticDrawableColor(Color.DKGRAY);
        int color = mIconView.getContrastedStaticDrawableColor(Color.WHITE);
        assertEquals("Color should not change when we have enough contrast",
                Color.DKGRAY, color);

        mIconView.setStaticDrawableColor(Color.WHITE);
        color = mIconView.getContrastedStaticDrawableColor(Color.WHITE);
        assertTrue("Similar colors should be shifted to satisfy contrast",
                ContrastColorUtil.satisfiesTextContrast(Color.WHITE, color));

        mIconView.setStaticDrawableColor(Color.GREEN);
        color = mIconView.getContrastedStaticDrawableColor(0xcc000000);
        assertEquals("Transparent backgrounds should fallback to drawable color",
                color, mIconView.getStaticDrawableColor());
    }

    @Test
    public void testGiantImageNotAllowed() {
        Bitmap largeBitmap = Bitmap.createBitmap(6000, 6000, Bitmap.Config.ARGB_8888);
        Icon icon = Icon.createWithBitmap(largeBitmap);
        StatusBarIcon largeIcon = new StatusBarIcon(UserHandle.ALL, "mockPackage",
                icon, 0, 0, "", StatusBarIcon.Type.SystemIcon);
        assertTrue(mIconView.set(largeIcon));

        // The view should downscale the bitmap.
        BitmapDrawable drawable = (BitmapDrawable) mIconView.getDrawable();
        assertThat(drawable.getBitmap().getWidth()).isLessThan(1000);
        assertThat(drawable.getBitmap().getHeight()).isLessThan(1000);
    }

    @Test
    public void testNullNotifInfo() {
        Bitmap bitmap = Bitmap.createBitmap(60, 60, Bitmap.Config.ARGB_8888);
        Icon icon = Icon.createWithBitmap(bitmap);
        StatusBarIcon largeIcon = new StatusBarIcon(UserHandle.ALL, "mockPackage",
                icon, 0, 0, "", StatusBarIcon.Type.SystemIcon);
        mIconView.setNotification(getMockSbn());
        mIconView.getIcon(largeIcon);
        // no crash? good

        mIconView.setNotification(null);
        mIconView.getIcon(largeIcon);
        // no crash? good
    }

    @Test
    public void testNullIcon() {
        Icon mockIcon = mock(Icon.class);
        when(mockIcon.loadDrawableAsUser(any(), anyInt())).thenReturn(null);
        mStatusBarIcon.icon = mockIcon;
        mIconView.set(mStatusBarIcon);

        Bitmap bitmap = Bitmap.createBitmap(60, 60, Bitmap.Config.ARGB_8888);
        Icon icon = Icon.createWithBitmap(bitmap);
        StatusBarIcon largeIcon = new StatusBarIcon(UserHandle.ALL, "mockPackage",
                icon, 0, 0, "", StatusBarIcon.Type.SystemIcon);
        mIconView.getIcon(largeIcon);
        // No crash? good
    }

    @Test
    public void testContentDescForNotification_invalidAi_noCrash() {
        Notification n = new Notification.Builder(mContext, "test")
                .setSmallIcon(0)
                .build();
        // should be ApplicationInfo
        n.extras.putParcelable(Notification.EXTRA_BUILDER_APPLICATION_INFO, new Bundle());
        NotificationContentDescription.contentDescForNotification(mContext, n);

        // no crash, good
    }

    @Test
    public void setIcon_withPreloaded_usesPreloaded() {
        Icon mockIcon = mock(Icon.class);
        when(mockIcon.loadDrawableAsUser(any(), anyInt())).thenReturn(new ColorDrawable(1));
        mStatusBarIcon.icon = mockIcon;
        mStatusBarIcon.preloadedIcon = new ShapeDrawable();

        mIconView.set(mStatusBarIcon);

        assertThat(mIconView.getDrawable()).isNotNull();
        assertThat(mIconView.getDrawable()).isInstanceOf(ShapeDrawable.class);
    }

    @Test
    public void testUpdateIconScale_constrainedDrawableSizeLessThanDpIconSize() {
        int dpIconSize = 60;
        int dpDrawingSize = 30;
        // the icon view layout size would be 60x150
        //   (the height is always 150 due to TEST_STATUS_BAR_HEIGHT)
        setUpIconView(dpIconSize, dpDrawingSize, dpIconSize);
        mIconView.setNotification(getMockSbn());
        // the raw drawable size is 50x50. When put the drawable into iconView whose
        // layout size is 60x150, the drawable size would not be constrained and thus keep 50x50
        setIconDrawableWithSize(/* width= */ 50, /* height= */ 50);
        mIconView.maybeUpdateIconScaleDimens();

        // WHEN both the constrained drawable width/height are less than dpIconSize,
        // THEN the icon is scaled down from dpIconSize to fit the dpDrawingSize
        float scaleToFitDrawingSize = (float) dpDrawingSize / dpIconSize;
        assertEquals(scaleToFitDrawingSize, mIconView.getIconScale(), 0.01f);
    }

    @Test
    public void testUpdateIconScale_constrainedDrawableHeightLargerThanDpIconSize() {
        int dpIconSize = 60;
        int dpDrawingSize = 30;
        // the icon view layout size would be 60x150
        //   (the height is always 150 due to TEST_STATUS_BAR_HEIGHT)
        setUpIconView(dpIconSize, dpDrawingSize, dpIconSize);
        mIconView.setNotification(getMockSbn());
        // the raw drawable size is 50x100. When put the drawable into iconView whose
        // layout size is 60x150, the drawable size would not be constrained and thus keep 50x100
        setIconDrawableWithSize(/* width= */ 50, /* height= */ 100);
        mIconView.maybeUpdateIconScaleDimens();

        // WHEN constrained drawable larger side length 100 >= dpIconSize
        // THEN the icon is scaled down from larger side length 100 to ensure both side
        //      length fit in dpDrawingSize.
        float scaleToFitDrawingSize = (float) dpDrawingSize / 100;
        assertEquals(scaleToFitDrawingSize, mIconView.getIconScale(), 0.01f);
    }

    @Test
    public void testUpdateIconScale_constrainedDrawableWidthLargerThanDpIconSize() {
        int dpIconSize = 60;
        int dpDrawingSize = 30;
        // the icon view layout size would be 60x150
        //   (the height is always 150 due to TEST_STATUS_BAR_HEIGHT)
        setUpIconView(dpIconSize, dpDrawingSize, dpIconSize);
        mIconView.setNotification(getMockSbn());
        // the raw drawable size is 100x50. When put the drawable into iconView whose
        // layout size is 60x150, the drawable size would be constrained to 60x30
        setIconDrawableWithSize(/* width= */ 100, /* height= */ 50);
        mIconView.maybeUpdateIconScaleDimens();

        // WHEN constrained drawable larger side length 60 >= dpIconSize
        // THEN the icon is scaled down from larger side length 60 to ensure both side
        //      length fit in dpDrawingSize.
        float scaleToFitDrawingSize = (float) dpDrawingSize / 60;
        assertEquals(scaleToFitDrawingSize, mIconView.getIconScale(), 0.01f);
    }

    @Test
    public void testUpdateIconScale_smallerFontAndRawDrawableSizeLessThanDpIconSize() {
        int dpIconSize = 60;
        int dpDrawingSize = 30;
        // smaller font scaling causes the spIconSize < dpIconSize
        int spIconSize = 40;
        // the icon view layout size would be 40x150
        //   (the height is always 150 due to TEST_STATUS_BAR_HEIGHT)
        setUpIconView(dpIconSize, dpDrawingSize, spIconSize);
        mIconView.setNotification(getMockSbn());
        // the raw drawable size is 50x50. When put the drawable into iconView whose
        // layout size is 40x150, the drawable size would be constrained to 40x40
        setIconDrawableWithSize(/* width= */ 50, /* height= */ 50);
        mIconView.maybeUpdateIconScaleDimens();

        // WHEN both the raw/constrained drawable width/height are less than dpIconSize,
        // THEN the icon is scaled up from constrained drawable size to the raw drawable size
        float scaleToBackRawDrawableSize = (float) 50 / 40;
        // THEN the icon is scaled down from dpIconSize to fit the dpDrawingSize
        float scaleToFitDrawingSize = (float) dpDrawingSize / dpIconSize;
        // THEN the scaled icon should be scaled down further to fit spIconSize
        float scaleToFitSpIconSize = (float) spIconSize / dpIconSize;
        assertEquals(scaleToBackRawDrawableSize * scaleToFitDrawingSize * scaleToFitSpIconSize,
                mIconView.getIconScale(), 0.01f);
    }

    @Test
    public void testUpdateIconScale_smallerFontAndConstrainedDrawableSizeLessThanDpIconSize() {
        int dpIconSize = 60;
        int dpDrawingSize = 30;
        // smaller font scaling causes the spIconSize < dpIconSize
        int spIconSize = 40;
        // the icon view layout size would be 40x150
        //   (the height is always 150 due to TEST_STATUS_BAR_HEIGHT)
        setUpIconView(dpIconSize, dpDrawingSize, spIconSize);
        mIconView.setNotification(getMockSbn());
        // the raw drawable size is 70x70. When put the drawable into iconView whose
        // layout size is 40x150, the drawable size would be constrained to 40x40
        setIconDrawableWithSize(/* width= */ 70, /* height= */ 70);
        mIconView.maybeUpdateIconScaleDimens();

        // WHEN the raw drawable width/height are larger than dpIconSize,
        //      but the constrained drawable width/height are less than dpIconSize,
        // THEN the icon is scaled up from constrained drawable size to fit dpIconSize
        float scaleToFitDpIconSize = (float) dpIconSize / 40;
        // THEN the icon is scaled down from dpIconSize to fit the dpDrawingSize
        float scaleToFitDrawingSize = (float) dpDrawingSize / dpIconSize;
        // THEN the scaled icon should be scaled down further to fit spIconSize
        float scaleToFitSpIconSize = (float) spIconSize / dpIconSize;
        assertEquals(scaleToFitDpIconSize * scaleToFitDrawingSize * scaleToFitSpIconSize,
                mIconView.getIconScale(), 0.01f);
    }

    @Test
    public void testUpdateIconScale_smallerFontAndConstrainedDrawableHeightLargerThanDpIconSize() {
        int dpIconSize = 60;
        int dpDrawingSize = 30;
        // smaller font scaling causes the spIconSize < dpIconSize
        int spIconSize = 40;
        // the icon view layout size would be 40x150
        //   (the height is always 150 due to TEST_STATUS_BAR_HEIGHT)
        setUpIconView(dpIconSize, dpDrawingSize, spIconSize);
        mIconView.setNotification(getMockSbn());
        // the raw drawable size is 50x100. When put the drawable into iconView whose
        // layout size is 40x150, the drawable size would be constrained to 40x80
        setIconDrawableWithSize(/* width= */ 50, /* height= */ 100);
        mIconView.maybeUpdateIconScaleDimens();

        // WHEN constrained drawable larger side length 80 >= dpIconSize
        // THEN the icon is scaled down from larger side length 80 to ensure both side
        //      length fit in dpDrawingSize.
        float scaleToFitDrawingSize = (float) dpDrawingSize / 80;
        // THEN the scaled icon should be scaled down further to fit spIconSize
        float scaleToFitSpIconSize = (float) spIconSize / dpIconSize;
        assertEquals(scaleToFitDrawingSize * scaleToFitSpIconSize, mIconView.getIconScale(), 0.01f);
    }

    @Test
    public void testUpdateIconScale_largerFontAndConstrainedDrawableSizeLessThanDpIconSize() {
        int dpIconSize = 60;
        int dpDrawingSize = 30;
        // larger font scaling causes the spIconSize > dpIconSize
        int spIconSize = 80;
        // the icon view layout size would be 80x150
        //   (the height is always 150 due to TEST_STATUS_BAR_HEIGHT)
        setUpIconView(dpIconSize, dpDrawingSize, spIconSize);
        mIconView.setNotification(getMockSbn());
        // the raw drawable size is 50x50. When put the drawable into iconView whose
        // layout size is 80x150, the drawable size would not be constrained and thus keep 50x50
        setIconDrawableWithSize(/* width= */ 50, /* height= */ 50);
        mIconView.maybeUpdateIconScaleDimens();

        // WHEN both the constrained drawable width/height are less than dpIconSize,
        // THEN the icon is scaled down from dpIconSize to fit the dpDrawingSize
        float scaleToFitDrawingSize = (float) dpDrawingSize / dpIconSize;
        // THEN the scaled icon should be scaled up to fit spIconSize
        float scaleToFitSpIconSize = (float) spIconSize / dpIconSize;
        assertEquals(scaleToFitDrawingSize * scaleToFitSpIconSize, mIconView.getIconScale(), 0.01f);
    }

    @Test
    public void testUpdateIconScale_largerFontAndConstrainedDrawableHeightLargerThanDpIconSize() {
        int dpIconSize = 60;
        int dpDrawingSize = 30;
        // larger font scaling causes the spIconSize > dpIconSize
        int spIconSize = 80;
        // the icon view layout size would be 80x150
        //   (the height is always 150 due to TEST_STATUS_BAR_HEIGHT)
        setUpIconView(dpIconSize, dpDrawingSize, spIconSize);
        mIconView.setNotification(getMockSbn());
        // the raw drawable size is 50x100. When put the drawable into iconView whose
        // layout size is 80x150, the drawable size would not be constrained and thus keep 50x100
        setIconDrawableWithSize(/* width= */ 50, /* height= */ 100);
        mIconView.maybeUpdateIconScaleDimens();

        // WHEN constrained drawable larger side length 100 >= dpIconSize
        // THEN the icon is scaled down from larger side length 100 to ensure both side
        //      length fit in dpDrawingSize.
        float scaleToFitDrawingSize = (float) dpDrawingSize / 100;
        // THEN the scaled icon should be scaled up to fit spIconSize
        float scaleToFitSpIconSize = (float) spIconSize / dpIconSize;
        assertEquals(scaleToFitDrawingSize * scaleToFitSpIconSize, mIconView.getIconScale(), 0.01f);
    }

    @Test
    public void testUpdateIconScale_largerFontAndConstrainedDrawableWidthLargerThanDpIconSize() {
        int dpIconSize = 60;
        int dpDrawingSize = 30;
        // larger font scaling causes the spIconSize > dpIconSize
        int spIconSize = 80;
        // the icon view layout size would be 80x150
        //   (the height is always 150 due to TEST_STATUS_BAR_HEIGHT)
        setUpIconView(dpIconSize, dpDrawingSize, spIconSize);
        mIconView.setNotification(getMockSbn());
        // the raw drawable size is 100x50. When put the drawable into iconView whose
        // layout size is 80x150, the drawable size would not be constrained and thus keep 80x40
        setIconDrawableWithSize(/* width= */ 100, /* height= */ 50);
        mIconView.maybeUpdateIconScaleDimens();

        // WHEN constrained drawable larger side length 80 >= dpIconSize
        // THEN the icon is scaled down from larger side length 80 to ensure both side
        //      length fit in dpDrawingSize.
        float scaleToFitDrawingSize = (float) dpDrawingSize / 80;
        // THEN the scaled icon should be scaled up to fit spIconSize
        float scaleToFitSpIconSize = (float) spIconSize / dpIconSize;
        assertEquals(scaleToFitDrawingSize * scaleToFitSpIconSize,
                mIconView.getIconScale(), 0.01f);
    }

    @Test
    public void set_iconThatWantsFixedSpace_setsScaleType() {
        mIconView.setScaleType(ImageView.ScaleType.FIT_START);
        StatusBarIcon icon = new StatusBarIcon(UserHandle.ALL, "mockPackage",
                Icon.createWithResource(mContext, R.drawable.ic_android), 0, 0, "",
                StatusBarIcon.Type.SystemIcon, StatusBarIcon.Shape.FIXED_SPACE);

        mIconView.set(icon);

        assertThat(mIconView.getScaleType()).isEqualTo(ImageView.ScaleType.FIT_CENTER);
    }

    @Test
    public void set_iconWithOtherShape_keepsScaleType() {
        mIconView.setScaleType(ImageView.ScaleType.FIT_START);
        StatusBarIcon icon = new StatusBarIcon(UserHandle.ALL, "mockPackage",
                Icon.createWithResource(mContext, R.drawable.ic_android), 0, 0, "",
                StatusBarIcon.Type.SystemIcon, StatusBarIcon.Shape.WRAP_CONTENT);

        mIconView.set(icon);

        assertThat(mIconView.getScaleType()).isEqualTo(ImageView.ScaleType.FIT_START);
    }

    @Test
    @EnableFlags(com.android.systemui.Flags.FLAG_STATUS_ICONS_IN_COMPOSE_REFRESH)
    public void refreshedSystemIcon_hotspot_scalesToComposableHeightAndAddsHorizontalPadding() {
        StatusBarIconView hotspotView = new StatusBarIconView(mContext, "hotspot", null);
        StatusBarIcon icon = new StatusBarIcon(
                UserHandle.ALL,
                mContext.getPackageName(),
                Icon.createWithResource(mContext, R.drawable.stat_sys_hotspot),
                0,
                0,
                "",
                StatusBarIcon.Type.SystemIcon);

        assertTrue(hotspotView.set(icon));

        Drawable drawable = hotspotView.getDrawable();
        assertThat(drawable).isNotNull();
        Resources res = mContext.getResources();
        float expectedHeight = res.getDimension(R.dimen.status_bar_composable_icon_height);
        int horizPadding = res.getDimensionPixelSize(R.dimen.status_bar_horizontal_padding);
        float expectedScale = expectedHeight / drawable.getIntrinsicHeight();
        assertEquals(expectedScale, hotspotView.getIconScale(), 0.01f);

        int containerHeight = res.getDimensionPixelSize(R.dimen.status_bar_icon_size_sp);
        hotspotView.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                MeasureSpec.makeMeasureSpec(containerHeight, MeasureSpec.EXACTLY));
        int expectedMeasuredWidth =
                Math.round(drawable.getIntrinsicWidth() * expectedScale) + 2 * horizPadding;
        assertEquals(expectedMeasuredWidth, hotspotView.getMeasuredWidth());

        hotspotView.layout(0, 0, hotspotView.getMeasuredWidth(), hotspotView.getMeasuredHeight());
        Bitmap bitmap = Bitmap.createBitmap(
                hotspotView.getMeasuredWidth(),
                hotspotView.getMeasuredHeight(),
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        hotspotView.draw(canvas);

        Matrix totalMatrix = new Matrix(hotspotView.getImageMatrix());
        totalMatrix.postScale(
                hotspotView.getIconScale(),
                hotspotView.getIconScale(),
                hotspotView.getWidth() / 2,
                hotspotView.getHeight() / 2);
        RectF mappedBounds = new RectF(
                0f, 0f, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
        totalMatrix.mapRect(mappedBounds);
        assertEquals(expectedHeight, mappedBounds.height(), 1.0f);
        assertEquals((float) horizPadding, mappedBounds.left, 1.5f);
        assertEquals(
                (float) horizPadding,
                hotspotView.getMeasuredWidth() - mappedBounds.right,
                1.5f);
    }

    @Test
    @EnableFlags(com.android.systemui.Flags.FLAG_STATUS_ICONS_IN_COMPOSE_REFRESH)
    public void refreshedSystemIcon_vpnDndAndAlarm_useComposableHeightTiers() {
        Resources res = mContext.getResources();
        int horizPadding = res.getDimensionPixelSize(R.dimen.status_bar_horizontal_padding);
        int containerHeight = res.getDimensionPixelSize(R.dimen.status_bar_icon_size_sp);

        // VPN uses 8sp tier (status_bar_composable_vpn_icon_height)
        StatusBarIconView vpnView = new StatusBarIconView(mContext, "vpn", null);
        assertTrue(vpnView.set(new StatusBarIcon(
                UserHandle.ALL,
                mContext.getPackageName(),
                Icon.createWithResource(mContext, R.drawable.stat_sys_vpn_ic),
                0,
                0,
                "",
                StatusBarIcon.Type.SystemIcon)));
        float vpnExpectedScale = res.getDimension(R.dimen.status_bar_composable_vpn_icon_height)
                / vpnView.getDrawable().getIntrinsicHeight();
        assertEquals(vpnExpectedScale, vpnView.getIconScale(), 0.01f);

        // DND uses 15sp tier (status_bar_composable_icon_height_with_embedded_padding)
        StatusBarIconView dndView = new StatusBarIconView(mContext, "zen", null);
        assertTrue(dndView.set(new StatusBarIcon(
                UserHandle.ALL,
                mContext.getPackageName(),
                Icon.createWithResource(mContext, R.drawable.stat_sys_dnd),
                0,
                0,
                "",
                StatusBarIcon.Type.SystemIcon)));
        float dndExpectedScale = res.getDimension(
                R.dimen.status_bar_composable_icon_height_with_embedded_padding)
                / dndView.getDrawable().getIntrinsicHeight();
        assertEquals(dndExpectedScale, dndView.getIconScale(), 0.01f);

        // Alarm (25.5dp x 24dp vector) shrinks measured width proportionally instead of reserving 25.5dp
        StatusBarIconView alarmView = new StatusBarIconView(mContext, "alarm_clock", null);
        assertTrue(alarmView.set(new StatusBarIcon(
                UserHandle.ALL,
                mContext.getPackageName(),
                Icon.createWithResource(mContext, R.drawable.stat_sys_alarm),
                0,
                0,
                "",
                StatusBarIcon.Type.SystemIcon)));
        alarmView.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                MeasureSpec.makeMeasureSpec(containerHeight, MeasureSpec.EXACTLY));
        int expectedAlarmWidth = Math.round(
                alarmView.getDrawable().getIntrinsicWidth() * alarmView.getIconScale())
                + 2 * horizPadding;
        assertEquals(expectedAlarmWidth, alarmView.getMeasuredWidth());
    }

    @Test
    @EnableFlags(com.android.systemui.Flags.FLAG_STATUS_ICONS_IN_COMPOSE_REFRESH)
    public void nonRefreshedSystemIcon_nfc_preservesLegacySystemIconScaling() {
        StatusBarIconView nfcView = new StatusBarIconView(mContext, "nfc", null);
        assertTrue(nfcView.set(new StatusBarIcon(
                UserHandle.ALL,
                mContext.getPackageName(),
                Icon.createWithResource(mContext, R.drawable.stat_sys_nfc),
                0,
                0,
                "",
                StatusBarIcon.Type.SystemIcon)));

        int nfcHeight = nfcView.getDrawable().getIntrinsicHeight();
        int nfcWidth = nfcView.getDrawable().getIntrinsicWidth();
        StatusBarIconView baselineLegacyView = new StatusBarIconView(mContext, "legacy", null);
        Bitmap bmp = Bitmap.createBitmap(nfcWidth, nfcHeight, Bitmap.Config.ARGB_8888);
        baselineLegacyView.setImageDrawable(new BitmapDrawable(mContext.getResources(), bmp));
        baselineLegacyView.maybeUpdateIconScaleDimens();

        assertEquals(baselineLegacyView.getIconScale(), nfcView.getIconScale(), 0.01f);
    }

    @Test
    public void testShowCount_updatesOverlayWhenToggledWithoutForce() {
        getContext().getOrCreateTestableResources().addOverride(
                R.drawable.ic_notification_overlay, new ColorDrawable(0xFF000000));
        StatusBarIconView notifView = new StatusBarIconView(mContext, "notif", getMockSbn());
        notifView.setShowCount(false);
        StatusBarIcon iconWithCount = new StatusBarIcon(UserHandle.ALL, "mockPackage",
                Icon.createWithResource(mContext, R.drawable.ic_android), 0, 3, "",
                StatusBarIcon.Type.NotifSmallIcon);

        assertTrue(notifView.set(iconWithCount));
        assertNull(notifView.mNumberText);

        // Re-applying with showCount=true and force=false (as in IconManager) must show the count.
        notifView.setShowCount(true);
        assertTrue(notifView.set(iconWithCount));
        assertEquals("3", notifView.mNumberText);

        notifView.setShowCount(false);
        assertNull(notifView.mNumberText);
    }

    @Test
    public void testColoredIcons_loadsLauncherIconWhenNotifContextAppContextIsNullAndUnattached()
            throws Exception {
        StatusBarIconView.clearAppIconCacheForTest();
        final String asyncPkg = "mockColoredPkgAsync";
        final int expectedUserId = android.app.ActivityManager.getCurrentUser();
        ApplicationInfo mockAppInfo = new ApplicationInfo();
        mockAppInfo.packageName = asyncPkg;
        doReturn(mockAppInfo).when(mPackageManagerSpy)
                .getApplicationInfoAsUser(eq(asyncPkg), eq(0), eq(expectedUserId));
        Bitmap launcherBmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888);
        launcherBmp.eraseColor(Color.RED);
        BitmapDrawable launcherIcon = new BitmapDrawable(mContext.getResources(), launcherBmp);
        java.util.concurrent.CountDownLatch loadStarted =
                new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch allowFinish =
                new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            loadStarted.countDown();
            allowFinish.await(2000, java.util.concurrent.TimeUnit.MILLISECONDS);
            return launcherIcon;
        }).when(mPackageManagerSpy).getApplicationIcon(eq(mockAppInfo));

        // Simulate ContextImpl created via createApplicationContext(..., CONTEXT_RESTRICTED),
        // whose getApplicationContext() returns null for foreign notification packages.
        Context restrictedPkgContext = new ContextWrapper(mContext) {
            @Override
            public Context getApplicationContext() {
                return null;
            }
        };
        StatusBarNotification sbn = getMockSbn();
        when(sbn.getPackageContext(any())).thenReturn(restrictedPkgContext);

        StatusBarIconView notifView = new StatusBarIconView(mContext, "notif", sbn);
        StatusBarIconView staleView = new StatusBarIconView(mContext, "notif_stale", sbn);
        assertFalse(notifView.isAttachedToWindow());
        notifView.setStaticDrawableColor(Color.WHITE);
        notifView.setIconStyle(true);
        staleView.setStaticDrawableColor(Color.WHITE);
        staleView.setIconStyle(true);

        StatusBarIcon smallNotifIcon = new StatusBarIcon(UserHandle.ALL, asyncPkg,
                Icon.createWithResource(mContext, R.drawable.ic_android), 0, 0, "",
                StatusBarIcon.Type.NotifSmallIcon);
        assertTrue(notifView.set(smallNotifIcon));
        assertTrue(staleView.set(smallNotifIcon));

        // While cold-cache load is in flight, fallback monochrome icon MUST remain tinted WHITE.
        assertTrue(loadStarted.await(2000, java.util.concurrent.TimeUnit.MILLISECONDS));
        assertEquals(Color.WHITE, notifView.getStaticDrawableColor());
        assertEquals(Color.WHITE, notifView.getCurrentSetColorForTest());
        assertNotNull(notifView.getColorFilter());

        // Rebind staleView to a different package before async completion to verify stale guard.
        StatusBarIcon otherPkgIcon = new StatusBarIcon(UserHandle.ALL,
                mContext.getPackageName(),
                Icon.createWithResource(mContext, R.drawable.ic_android), 0, 0, "",
                StatusBarIcon.Type.NotifSmallIcon);
        assertTrue(staleView.set(otherPkgIcon));

        allowFinish.countDown();

        // Wait with explicit 2000ms deadline for ForkJoinPool load + main-looper Handler post.
        long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                2000);
        while (System.nanoTime() < deadlineNanos) {
            ShadowLooper.idleMainLooper();
            Drawable current = notifView.getDrawable();
            if (current instanceof BitmapDrawable
                    && ((BitmapDrawable) current).getBitmap().getPixel(0, 0) == Color.RED) {
                break;
            }
            Thread.sleep(10);
        }
        ShadowLooper.idleMainLooper();

        assertThat(notifView.getDrawable()).isInstanceOf(BitmapDrawable.class);
        assertEquals(Color.RED,
                ((BitmapDrawable) notifView.getDrawable()).getBitmap().getPixel(0, 0));
        assertNull(notifView.getColorFilter());
        assertEquals(StatusBarIconView.NO_COLOR, notifView.getStaticDrawableColor());
        assertEquals(StatusBarIconView.NO_COLOR, notifView.getCurrentSetColorForTest());

        // staleView switched to SystemUI pkg before completion and must remain tinted WHITE.
        assertEquals(Color.WHITE, staleView.getCurrentSetColorForTest());
        assertNotNull(staleView.getColorFilter());

        // Toggling colored icons OFF restores the static drawable tint immediately.
        notifView.setIconStyle(false);
        assertEquals(Color.WHITE, notifView.getStaticDrawableColor());
        assertEquals(Color.WHITE, notifView.getCurrentSetColorForTest());
        assertNotNull(notifView.getColorFilter());
    }

    @Test
    public void testColoredIcons_shelfSetIconColorRestoresTintWhenToggledOff() throws Exception {
        StatusBarIconView.clearAppIconCacheForTest();
        final String shelfPkg = "mockColoredShelfPkg";
        ApplicationInfo mockAppInfo = new ApplicationInfo();
        mockAppInfo.packageName = shelfPkg;
        doReturn(mockAppInfo).when(mPackageManagerSpy)
                .getApplicationInfoAsUser(eq(shelfPkg), eq(0), anyInt());
        Bitmap launcherBmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888);
        launcherBmp.eraseColor(Color.BLUE);
        BitmapDrawable launcherIcon = new BitmapDrawable(mContext.getResources(), launcherBmp);
        doReturn(launcherIcon).when(mPackageManagerSpy).getApplicationIcon(eq(mockAppInfo));

        StatusBarIconView shelfView = new StatusBarIconView(mContext, "shelf", getMockSbn());
        StatusBarIcon smallNotifIcon = new StatusBarIcon(UserHandle.ALL, shelfPkg,
                Icon.createWithResource(mContext, R.drawable.ic_android), 0, 0, "",
                StatusBarIcon.Type.NotifSmallIcon);

        // Shelf icons receive ExpandableNotificationRow.updateShelfIconColor()
        // (setStaticDrawableColor) followed by NotificationIconContainer.applyToView()
        // (setIconColor override).
        shelfView.setIconStyle(false);
        assertTrue(shelfView.set(smallNotifIcon));
        shelfView.setStaticDrawableColor(Color.GREEN);
        shelfView.setIconColor(Color.BLACK, false);
        assertEquals(Color.GREEN, shelfView.getStaticDrawableColor());
        assertEquals(Color.BLACK, shelfView.getCurrentSetColorForTest());
        assertNotNull(shelfView.getColorFilter());

        shelfView.setIconStyle(true);
        long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                2000);
        while (System.nanoTime() < deadlineNanos) {
            ShadowLooper.idleMainLooper();
            if (shelfView.getColorFilter() == null) {
                break;
            }
            Thread.sleep(10);
        }
        ShadowLooper.idleMainLooper();
        assertNull(shelfView.getColorFilter());
        assertEquals(StatusBarIconView.NO_COLOR, shelfView.getStaticDrawableColor());
        assertEquals(StatusBarIconView.NO_COLOR, shelfView.getCurrentSetColorForTest());

        // Toggling colored icons OFF must restore BOTH mDrawableColor (Color.GREEN) AND the shelf
        // setIconColor override (Color.BLACK) immediately without calling setIconColor again.
        shelfView.setIconStyle(false);
        assertEquals(Color.GREEN, shelfView.getStaticDrawableColor());
        assertEquals(Color.BLACK, shelfView.getCurrentSetColorForTest());
        assertNotNull(shelfView.getColorFilter());
    }

    @Test
    public void testUseColoredIcons_restrictedNullAppContextDoesNotPinStaticObserver() {
        boolean prevTracked = StatusBarIconView.isColoredIconsTrackedForTest();
        Context restrictedPkgContext = new ContextWrapper(mContext) {
            @Override
            public Context getApplicationContext() {
                return null;
            }
        };
        try {
            StatusBarIconView.setColoredIconsTrackedForTest(false);
            android.provider.Settings.System.putIntForUser(
                    mContext.getContentResolver(),
                    android.provider.Settings.System.STATUSBAR_COLORED_ICONS,
                    1,
                    UserHandle.USER_CURRENT);
            android.provider.Settings.System.putIntForUser(
                    mContext.getContentResolver(),
                    android.provider.Settings.System.STATUSBAR_NOTIF_COUNT,
                    1,
                    UserHandle.USER_CURRENT);

            assertTrue(StatusBarIconView.useColoredIcons(restrictedPkgContext));
            assertTrue(StatusBarIconView.showNotificationCount(restrictedPkgContext));
            assertFalse(StatusBarIconView.isColoredIconsTrackedForTest());
        } finally {
            android.provider.Settings.System.putIntForUser(
                    mContext.getContentResolver(),
                    android.provider.Settings.System.STATUSBAR_COLORED_ICONS,
                    0,
                    UserHandle.USER_CURRENT);
            android.provider.Settings.System.putIntForUser(
                    mContext.getContentResolver(),
                    android.provider.Settings.System.STATUSBAR_NOTIF_COUNT,
                    0,
                    UserHandle.USER_CURRENT);
            StatusBarIconView.setColoredIconsTrackedForTest(prevTracked);
        }
    }

    private static StatusBarNotification getMockSbn() {
        StatusBarNotification sbn = mock(StatusBarNotification.class);
        when(sbn.getNotification()).thenReturn(mock(Notification.class));
        return sbn;
    }

    /**
     * Setup iconView dimens for testing. The result icon view layout width would
     * be spIconSize and height would be 150.
     *
     * @param dpIconSize corresponding to status_bar_icon_size
     * @param dpDrawingSize corresponding to status_bar_icon_drawing_size
     * @param spIconSize corresponding to status_bar_icon_size_sp under different font scaling
     */
    private void setUpIconView(int dpIconSize, int dpDrawingSize, int spIconSize) {
        mIconView.setIncreasedSize(false);
        mIconView.mOriginalStatusBarIconSize = dpIconSize;
        mIconView.mStatusBarIconDrawingSize = dpDrawingSize;

        mIconView.mNewStatusBarIconSize = spIconSize;
        mIconView.mScaleToFitNewIconSize = (float) spIconSize / dpIconSize;

        // the layout width would be spIconSize + 2 * iconPadding, and we assume iconPadding
        // is 0 here.
        ViewGroup.LayoutParams lp = new ViewGroup.LayoutParams(spIconSize, TEST_STATUS_BAR_HEIGHT);
        mIconView.setLayoutParams(lp);
    }

    private void setIconDrawableWithSize(int width, int height) {
        Bitmap bitmap = Bitmap.createBitmap(
                width, height, Bitmap.Config.ARGB_8888);
        Icon icon = Icon.createWithBitmap(bitmap);
        mStatusBarIcon = new StatusBarIcon(UserHandle.ALL, "mockPackage",
                icon, 0, 0, "", StatusBarIcon.Type.SystemIcon);
        // Since we only want to verify icon scale logic here, we directly use
        // {@link StatusBarIconView#setImageDrawable(Drawable)} to set the image drawable
        // to iconView instead of call {@link StatusBarIconView#set(StatusBarIcon)}. It's to prevent
        // the icon drawable size being scaled down when internally calling
        // {@link StatusBarIconView#getIcon(Context,Context,StatusBarIcon)}.
        mIconView.setImageDrawable(icon.loadDrawable(mContext));
    }
}
