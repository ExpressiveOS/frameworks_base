/*
 * Copyright (C) 2024-2026 Lunaris AOSP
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

package com.android.systemui.cutoutprogress;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.SystemClock;

import com.android.systemui.util.MediaSessionManagerHelper;

public final class MusicProgressTracker {

    public interface Callbacks {
        void onMusicProgress(float fraction);
        void onMusicPlayingChanged(boolean isPlaying);
        void onTrackChanged(String title, String artist, long durationMs);
        void onAlbumArtChanged(Drawable art);
    }

    private static final long INTERACTIVE_TICK_MS = 300L;
    private static final long AOD_TICK_MS = 1_000L;
    private static final long RESYNC_INTERVAL_MS = 2_000L;
    private static final float MIN_SPEED = 0.01f;

    private final MediaSessionManagerHelper mHelper;
    private final Callbacks mCallbacks;
    private final Handler mMainHandler;

    private boolean mStarted = false;
    private boolean mIsPlaying = false;
    private boolean mScreenOn = true;
    private boolean mDozing = false;
    private boolean mShowOnAod = false;

    private long mPositionAtSync = 0L;
    private long mElapsedAtSync = 0L;
    private float mPlaybackSpeed = 1f;
    private long mDurationMs = -1L;
    private long mLastResyncMs = 0L;

    private String mLastTrackId = null;
    private Bitmap mLastArtBitmap = null;

    private boolean mTickScheduled = false;

    private final MediaSessionManagerHelper.MediaMetadataListener mListener =
            new MediaSessionManagerHelper.MediaMetadataListener() {
                @Override
                public void onMediaMetadataChanged() {
                    handleMetadataChanged();
                }

                @Override
                public void onPlaybackStateChanged() {
                    handlePlaybackStateChanged();
                }
            };

    private final Runnable mTickRunnable = () -> {
        mTickScheduled = false;
        if (shouldTick()) {
            dispatchInterpolatedProgress();
            scheduleTick();
        }
    };

    public MusicProgressTracker(MediaSessionManagerHelper helper, Handler mainHandler,
            Callbacks callbacks) {
        mHelper = helper;
        mMainHandler = mainHandler;
        mCallbacks = callbacks;
    }

    public void start() {
        if (mStarted) return;
        mStarted = true;
        mHelper.addMediaMetadataListener(mListener);
        handleMetadataChanged();
        handlePlaybackStateChanged();
    }

    public void stop() {
        if (!mStarted) return;
        mStarted = false;
        mHelper.removeMediaMetadataListener(mListener);
        stopTicks();
        mIsPlaying = false;
        mLastTrackId = null;
        mLastArtBitmap = null;
    }

    public void setActiveState(boolean screenOn, boolean dozing, boolean showOnAod) {
        mScreenOn = screenOn;
        mDozing = dozing;
        mShowOnAod = showOnAod;
        if (shouldTick()) {
            dispatchInterpolatedProgress();
            scheduleTick();
        } else {
            stopTicks();
        }
    }

    private boolean shouldTick() {
        if (!mStarted || !mIsPlaying || mDurationMs <= 0) return false;
        if (mScreenOn && !mDozing) return true;
        return mDozing && mShowOnAod;
    }

    private long currentTickIntervalMs() {
        return (mDozing && mShowOnAod) ? AOD_TICK_MS : INTERACTIVE_TICK_MS;
    }

    private void handleMetadataChanged() {
        MediaMetadata md = mHelper.getCurrentMediaMetadata();

        long dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : -1L;
        mDurationMs = dur > 0 ? dur : -1L;

        String title = strOrEmpty(md != null ? md.getString(MediaMetadata.METADATA_KEY_TITLE) : null);
        String artist = strOrEmpty(md != null ? md.getString(MediaMetadata.METADATA_KEY_ARTIST) : null);
        String newId = title + "|" + artist;
        if (!newId.equals(mLastTrackId)) {
            mLastTrackId = newId;
            mCallbacks.onTrackChanged(title, artist, mDurationMs);
        }

        Bitmap art = mHelper.getMediaBitmap();
        if (art != mLastArtBitmap) {
            mLastArtBitmap = art;
            mCallbacks.onAlbumArtChanged(
                    art != null ? new BitmapDrawable(null, art) : null);
        }
        if (shouldTick()) {
            scheduleTick();
        } else {
            stopTicks();
        }
    }

    private void handlePlaybackStateChanged() {
        PlaybackState ps = mHelper.getMediaControllerPlaybackState();
        boolean nowPlaying = mHelper.isMediaPlaying();

        if (nowPlaying) {
            if (ps != null) syncFromPlaybackState(ps);
            if (!mIsPlaying) {
                mIsPlaying = true;
                mCallbacks.onMusicPlayingChanged(true);
            }
            if (shouldTick()) {
                dispatchInterpolatedProgress();
                scheduleTick();
            } else {
                stopTicks();
            }
        } else {
            if (mDurationMs > 0 && ps != null) {
                mCallbacks.onMusicProgress(fraction(ps.getPosition(), mDurationMs));
            }
            if (mIsPlaying) {
                mIsPlaying = false;
                mCallbacks.onMusicPlayingChanged(false);
            }
            stopTicks();
        }
    }

    private void syncFromPlaybackState(PlaybackState ps) {
        mPositionAtSync = ps.getPosition();
        long psTime = ps.getLastPositionUpdateTime();
        mElapsedAtSync = psTime > 0 ? psTime : SystemClock.elapsedRealtime();
        float speed = ps.getPlaybackSpeed();
        mPlaybackSpeed = speed > MIN_SPEED ? speed : 1f;
        mLastResyncMs = SystemClock.elapsedRealtime();
    }

    private void dispatchInterpolatedProgress() {
        if (mDurationMs <= 0) return;

        long nowMs = SystemClock.elapsedRealtime();
        long pos = mPositionAtSync + (long) ((nowMs - mElapsedAtSync) * mPlaybackSpeed);

        if (nowMs - mLastResyncMs >= RESYNC_INTERVAL_MS) {
            PlaybackState ps = mHelper.getMediaControllerPlaybackState();
            if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) {
                syncFromPlaybackState(ps);
                pos = mPositionAtSync;
            }
        }

        mCallbacks.onMusicProgress(fraction(pos, mDurationMs));
    }

    private void scheduleTick() {
        if (!mTickScheduled && shouldTick()) {
            mTickScheduled = true;
            mMainHandler.postDelayed(mTickRunnable, currentTickIntervalMs());
        }
    }

    private void stopTicks() {
        mMainHandler.removeCallbacks(mTickRunnable);
        mTickScheduled = false;
    }

    private static float fraction(long posMs, long durMs) {
        if (durMs <= 0) return 0f;
        return Math.max(0f, Math.min(1f, (float) posMs / durMs));
    }

    private static String strOrEmpty(String s) {
        return s != null ? s : "";
    }
}
