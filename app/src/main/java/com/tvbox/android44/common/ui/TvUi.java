package com.tvbox.android44.common.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.graphics.drawable.DrawableCompat;

import com.tvbox.android44.R;
import com.tvbox.android44.domain.model.Movie;
import com.tvbox.android44.domain.model.WatchHistoryItem;

public final class TvUi {
    private TvUi() { }

    public static void shortcut(TextView view, CharSequence label, CharSequence key) {
        SpannableString text = new SpannableString(label + " " + key);
        int start = text.length() - key.length();
        text.setSpan(new RelativeSizeSpan(0.75f), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(view.getResources().getColor(R.color.accent)),
                start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.setText(text);
    }

    public static Drawable icon(Context context, @DrawableRes int resource, int color, int sizeDp) {
        Drawable icon = DrawableCompat.wrap(AppCompatResources.getDrawable(context, resource)).mutate();
        DrawableCompat.setTint(icon, context.getResources().getColor(color));
        int pixels = Math.round(sizeDp * context.getResources().getDisplayMetrics().density);
        icon.setBounds(0, 0, pixels, pixels);
        return icon;
    }

    public static void leadingIcon(TextView view, @DrawableRes int resource) {
        view.setCompoundDrawables(icon(view.getContext(), resource, R.color.text_primary, 16), null, null, null);
        view.setCompoundDrawablePadding(Math.round(6 * view.getResources().getDisplayMetrics().density));
    }

    public static String movieMetadata(Movie movie) {
        if (TextUtils.isEmpty(movie.year)) return TextUtils.isEmpty(movie.typeName) ? movie.remarks : movie.typeName;
        return TextUtils.isEmpty(movie.typeName) ? movie.year : movie.year + " · " + movie.typeName;
    }

    public static String watchProgress(Context context, WatchHistoryItem item) {
        if (item.duration > item.position && item.position > 0) {
            long minutes = (item.duration - item.position - 1) / 60000L + 1;
            return context.getString(R.string.tv_remaining_minutes, minutes);
        }
        if (item.duration > 0 && item.position >= item.duration) return context.getString(R.string.tv_finished);
        if (item.position > 0) return android.text.format.DateUtils.formatElapsedTime(item.position / 1000);
        return context.getString(R.string.tv_just_started);
    }
}
