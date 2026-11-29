package com.android.systemui.clocks;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.AttributeSet;
import android.widget.TextView;

import java.util.Calendar;

public class WordClockView extends TextView {
    private static final String[] WORDS = {
            "Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine",
            "Ten", "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen",
            "Seventeen", "Eighteen", "Nineteen", "Twenty", "Twenty-One", "Twenty-Two",
            "Twenty-Three", "Twenty-Four", "Twenty-Five", "Twenty-Six", "Twenty-Seven",
            "Twenty-Eight", "Twenty-Nine", "Thirty", "Thirty-One", "Thirty-Two",
            "Thirty-Three", "Thirty-Four", "Thirty-Five", "Thirty-Six", "Thirty-Seven",
            "Thirty-Eight", "Thirty-Nine", "Forty", "Forty-One", "Forty-Two",
            "Forty-Three", "Forty-Four", "Forty-Five", "Forty-Six", "Forty-Seven",
            "Forty-Eight", "Forty-Nine", "Fifty", "Fifty-One", "Fifty-Two", "Fifty-Three",
            "Fifty-Four", "Fifty-Five", "Fifty-Six", "Fifty-Seven", "Fifty-Eight",
            "Fifty-Nine"
    };

    private boolean mReceiverRegistered;

    private final BroadcastReceiver mTimeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (isAttachedToWindow() && getVisibility() == VISIBLE) {
                updateClock();
            }
        }
    };

    public WordClockView(Context context) {
        super(context);
        updateClock();
    }

    public WordClockView(Context context, AttributeSet attrs) {
        super(context, attrs);
        updateClock();
    }

    public WordClockView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        updateClock();
    }

    public void updateClock() {
        Calendar cal = Calendar.getInstance();
        int hour = cal.get(Calendar.HOUR);
        if (hour == 0) {
            hour = 12;
        }
        int minute = cal.get(Calendar.MINUTE);
        setText(convertToWords(hour) + "\n" + convertToWords(minute));
    }

    private static String convertToWords(int num) {
        return (num >= 0 && num < WORDS.length) ? WORDS[num] : "";
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!mReceiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_TIME_TICK);
            filter.addAction(Intent.ACTION_TIME_CHANGED);
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            getContext().registerReceiver(mTimeReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            mReceiverRegistered = true;
        }
        updateClock();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (mReceiverRegistered) {
            try {
                getContext().unregisterReceiver(mTimeReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            mReceiverRegistered = false;
        }
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        if (isVisible) {
            updateClock();
        }
    }
}
