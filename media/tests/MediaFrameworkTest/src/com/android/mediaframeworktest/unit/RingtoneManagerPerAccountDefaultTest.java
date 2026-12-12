/*
 * Copyright (C) 2026 ExpressiveOS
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

package com.android.mediaframeworktest.unit;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.when;

import android.media.RingtoneManager;
import android.net.Uri;
import android.provider.Settings;
import android.telephony.SubscriptionManager;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.dx.mockito.inline.extended.ExtendedMockito;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockitoSession;

@RunWith(AndroidJUnit4.class)
@SmallTest
public class RingtoneManagerPerAccountDefaultTest {

    private MockitoSession mMockitoSession;

    @Before
    public void setUp() {
        mMockitoSession = ExtendedMockito.mockitoSession()
                .mockStatic(SubscriptionManager.class)
                .startMocking();
    }

    @After
    public void tearDown() {
        if (mMockitoSession != null) {
            mMockitoSession.finishMocking();
        }
    }

    @Test
    public void getDefaultUri_whenVoiceSlotIs1_returnsPrimaryDefaultUri() {
        when(SubscriptionManager.getDefaultVoicePhoneId()).thenReturn(1);

        assertEquals(
                Settings.System.DEFAULT_RINGTONE_URI,
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE));
    }

    @Test
    public void getCacheForType_whenVoiceSlotIs1_returnsPrimaryCacheUri() {
        when(SubscriptionManager.getDefaultVoicePhoneId()).thenReturn(1);

        assertEquals(
                Uri.parse("content://0@settings/system/ringtone_cache"),
                RingtoneManager.getCacheForType(RingtoneManager.TYPE_RINGTONE, 0));
    }
}
