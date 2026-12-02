/*
 * Copyright (C) 2015 The Android Open Source Project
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
package com.android.systemui.tuner;

import static android.view.WindowInsets.Type.displayCutout;
import static android.view.WindowInsets.Type.systemBars;

import android.app.Activity;
import android.graphics.Insets;
import android.os.Bundle;
import android.util.Log;
import android.view.MenuItem;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Toolbar;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentFactory;
import androidx.fragment.app.FragmentTransaction;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;
import com.android.systemui.Dependency;
import com.android.systemui.demomode.DemoModeController;
import com.android.systemui.fragments.FragmentService;
import com.android.systemui.res.R;
import com.android.systemui.util.settings.GlobalSettings;

import com.google.android.material.color.DynamicColors;

import javax.inject.Inject;

public class TunerActivity extends CollapsingToolbarBaseActivity implements
        PreferenceFragmentCompat.OnPreferenceStartFragmentCallback,
        PreferenceFragmentCompat.OnPreferenceStartScreenCallback {

    private static final String TAG_TUNER = "tuner";

    private final DemoModeController mDemoModeController;
    private final GlobalSettings mGlobalSettings;

    @Inject
    TunerActivity(
            DemoModeController demoModeController,
            GlobalSettings globalSettings
    ) {
        super();
        mDemoModeController = demoModeController;
        mGlobalSettings = globalSettings;
    }

    protected void onCreate(Bundle savedInstanceState) {
        getSupportFragmentManager().setFragmentFactory(new FragmentFactory() {
            @NonNull
            @Override
            public Fragment instantiate(@NonNull ClassLoader classLoader,
                    @NonNull String className) {
                if (DemoModeFragment.class.getName().equals(className)) {
                    return new DemoModeFragment(mDemoModeController, mGlobalSettings);
                }
                return super.instantiate(classLoader, className);
            }
        });
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.tuner_activity);
        Toolbar toolbar = findViewById(R.id.action_bar);
        if (toolbar != null) {
            setActionBar(toolbar);
            toolbar.setOnApplyWindowInsetsListener((v, w) -> {
                final Insets insets = w.getInsets(displayCutout() | systemBars());
                v.setPadding(insets.left, insets.top, insets.right, 0);
                return WindowInsets.CONSUMED;
            });
        }
        View contentFrame = findViewById(R.id.content_frame);
        if (contentFrame != null) {
            contentFrame.setOnApplyWindowInsetsListener((v, w) -> {
                final Insets insets = w.getInsets(displayCutout() | systemBars());
                v.setPadding(insets.left, 0, insets.right, insets.bottom);
                return WindowInsets.CONSUMED;
            });
        }


        if (getSupportFragmentManager().findFragmentByTag(TAG_TUNER) == null) {
            final String action = getIntent().getAction();
            final PreferenceFragmentCompat fragment;
            if ("com.android.settings.action.DEMO_MODE".equals(action)) {
                fragment = new DemoModeFragment(mDemoModeController, mGlobalSettings);
            } else if ("com.android.settings.action.STATUS_BAR_TUNER".equals(action)) {
                fragment = new StatusBarTuner();
            } else {
                fragment = new TunerFragment();
            }

            getSupportFragmentManager().beginTransaction().replace(R.id.content_frame,
                    fragment, TAG_TUNER).commit();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        Dependency.destroy(FragmentService.class, s -> s.destroyAll());
    }

    @Override
    public void onBackPressed() {
        if (!getSupportFragmentManager().popBackStackImmediate()) {
            super.onBackPressed();
        }
    }

    @Override
    public boolean onPreferenceStartFragment(PreferenceFragmentCompat caller, Preference pref) {
        final String fragmentName = pref.getFragment();
        if (fragmentName == null) {
            return false;
        }
        try {
            Fragment raw = getSupportFragmentManager().getFragmentFactory()
                    .instantiate(getClassLoader(), fragmentName);
            if (!(raw instanceof PreferenceFragmentCompat)) {
                Log.w("TunerActivity", "Fragment is not PreferenceFragmentCompat: " + fragmentName);
                return false;
            }
            PreferenceFragmentCompat fragment = (PreferenceFragmentCompat) raw;
            final Bundle b = new Bundle(1);
            b.putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pref.getKey());
            fragment.setArguments(b);
            FragmentTransaction transaction = getSupportFragmentManager().beginTransaction();
            setTitle(pref.getTitle());
            transaction.replace(R.id.content_frame, fragment);
            transaction.addToBackStack("PreferenceFragment");
            transaction.commit();
            return true;
        } catch (Fragment.InstantiationException | ClassCastException e) {
            Log.d("TunerActivity", "Problem launching fragment", e);
            return false;
        }
    }

    @Override
    public boolean onPreferenceStartScreen(PreferenceFragmentCompat caller, PreferenceScreen pref) {
        FragmentTransaction transaction = getSupportFragmentManager().beginTransaction();
        SubSettingsFragment fragment = new SubSettingsFragment();
        final Bundle b = new Bundle(1);
        b.putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pref.getKey());
        fragment.setArguments(b);
        fragment.setTargetFragment(caller, 0);
        transaction.replace(R.id.content_frame, fragment);
        transaction.addToBackStack("PreferenceFragment");
        transaction.commit();
        return true;
    }

    public static class SubSettingsFragment extends PreferenceFragmentCompat {
        private PreferenceScreen mParentScreen;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            Fragment target = getTargetFragment();
            if (!(target instanceof PreferenceFragmentCompat)) {
                return;
            }
            PreferenceScreen targetScreen = ((PreferenceFragmentCompat) target)
                    .getPreferenceScreen();
            if (targetScreen == null) {
                return;
            }
            mParentScreen = (PreferenceScreen) targetScreen.findPreference(rootKey);
            if (mParentScreen == null) {
                return;
            }
            PreferenceScreen screen =
                    getPreferenceManager().createPreferenceScreen(
                            getPreferenceManager().getContext());
            setPreferenceScreen(screen);
            // Copy all the preferences over to this screen so they go into the attached state.
            while (mParentScreen.getPreferenceCount() > 0) {
                Preference p = mParentScreen.getPreference(0);
                mParentScreen.removePreference(p);
                screen.addPreference(p);
            }
        }

        @Override
        public void onDestroy() {
            super.onDestroy();
            // Copy all the preferences back so we don't lose them.
            PreferenceScreen screen = getPreferenceScreen();
            if (screen != null && mParentScreen != null) {
                while (screen.getPreferenceCount() > 0) {
                    Preference p = screen.getPreference(0);
                    screen.removePreference(p);
                    mParentScreen.addPreference(p);
                }
            }
        }
    }

}
