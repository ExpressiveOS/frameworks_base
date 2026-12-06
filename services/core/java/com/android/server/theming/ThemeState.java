/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.server.theming;

import android.annotation.Hide;
import android.annotation.Nullable;
import android.content.theming.ThemeStyle;

import com.android.internal.annotations.VisibleForTesting;

import java.io.PrintWriter;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Represents the immutable theme state for a specific user.
 */
@Hide
@VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
public record ThemeState(
        int userId,
        boolean isSetup,
        ThemeSeeds seeds,
        float contrast,
        int style,
        Set<Integer> childProfiles,
        long timeStamp,
        boolean blackTheme
) {
    ThemeState(int userId, boolean isSetup, ThemeSeeds seeds, float contrast,
            @ThemeStyle.Type Integer style, Set<Integer> childProfiles, long timeStamp) {
        this(userId, isSetup, seeds, contrast, style, childProfiles, timeStamp, false);
    }

    ThemeState(int userId, boolean isSetup, ThemeSeeds seeds, float contrast,
            @ThemeStyle.Type Integer style, Set<Integer> childProfiles, long timeStamp,
            boolean blackTheme) {
        this(userId, isSetup, seeds == null ? ThemeSeeds.of() : seeds,
                contrast, style == null ? 0 : style.intValue(),
                Collections.unmodifiableSet(new HashSet<>(childProfiles)),
                timeStamp, blackTheme);
    }

    ThemeState withSeedColors(ThemeSeeds newSeedColors) {
        if (Objects.equals(seeds, newSeedColors)) {
            return this;
        }

        return new ThemeState(
                userId,
                isSetup,
                newSeedColors,
                contrast,
                style,
                childProfiles,
                timeStamp,
                blackTheme
        );
    }

    ThemeState withStyle(@Nullable @ThemeStyle.Type Integer newStyle) {
        if (newStyle == null || newStyle.equals(style)) {
            return this;
        }

        return new ThemeState(
                userId,
                isSetup,
                seeds,
                contrast,
                newStyle,
                childProfiles,
                timeStamp,
                blackTheme
        );
    }

    ThemeState withContrast(float newContrast) {
        if (contrast == newContrast) {
            return this;
        }

        return new ThemeState(
                userId,
                isSetup,
                seeds,
                newContrast,
                style,
                childProfiles,
                timeStamp,
                blackTheme
        );
    }

    ThemeState withBlackTheme(boolean newBlackTheme) {
        if (blackTheme == newBlackTheme) {
            return this;
        }

        return new ThemeState(
                userId,
                isSetup,
                seeds,
                contrast,
                style,
                childProfiles,
                timeStamp,
                newBlackTheme
        );
    }

    ThemeState removeProfile(int profileId) {
        if (!childProfiles.contains(profileId)) {
            return this;
        }

        HashSet<Integer> newChildProfiles = new HashSet<>(childProfiles);
        newChildProfiles.remove(profileId);

        return new ThemeState(
                userId,
                isSetup,
                seeds,
                contrast,
                style,
                newChildProfiles,
                timeStamp,
                blackTheme
        );
    }

    ThemeState withSetupComplete() {
        if (isSetup) {
            return this;
        }

        return new ThemeState(
                userId,
                true,
                seeds,
                contrast,
                style,
                childProfiles,
                timeStamp,
                blackTheme
        );
    }

    ThemeState addProfile(int profileId) {
        if (childProfiles.contains(profileId)) {
            return this;
        }

        HashSet<Integer> newChildProfiles = new HashSet<>(childProfiles);
        newChildProfiles.add(profileId);

        return new ThemeState(
                userId,
                isSetup,
                seeds,
                contrast,
                style,
                Collections.unmodifiableSet(newChildProfiles),
                timeStamp,
                blackTheme
        );
    }

    // Use this to cause a difference between states, forcing an update.
    ThemeState withTimeStamp() {
        return new ThemeState(
                userId,
                true,
                seeds,
                contrast,
                style,
                childProfiles,
                System.currentTimeMillis(),
                blackTheme
        );
    }

    @Override
    public String toString() {
        return "{" + "\"userId\":" + userId + "," + "\"isSetup\":" + isSetup + "," + "\"seeds\":"
                + seeds + "," + "\"contrast\":" + contrast + "," + "\"style\":\""
                + ThemeStyle.toString(style) + "\"," + "\"childProfiles\":"
                + childProfiles + "," + "\"timeStamp\":" + timeStamp + ","
                + "\"blackTheme\":" + blackTheme + "}";
    }

    void dump(PrintWriter pw, String prefix) {
        pw.println(prefix + "seeds: " + seeds);
        pw.println(prefix + "contrast: " + contrast);
        pw.println(prefix + "style: " + ThemeStyle.toString(style));
        pw.println(prefix + "blackTheme: " + blackTheme);
        pw.println(prefix + "childProfiles: " + childProfiles);
        pw.println(prefix + "timeStamp: " + timeStamp);
    }
}
