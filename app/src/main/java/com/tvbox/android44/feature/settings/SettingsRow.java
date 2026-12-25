package com.tvbox.android44.feature.settings;

import android.content.Context;
import android.content.res.TypedArray;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;

import com.tvbox.android44.R;

/** One remote focus stop for the label, current value and disclosure indicator. */
public final class SettingsRow extends LinearLayout {
    private final TextView label;
    private final TextView value;
    private final TextView indicator;
    private SwitchCompat toggle;

    public SettingsRow(Context context, AttributeSet attrs) {
        super(context, attrs);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(dp(52));
        setPadding(dp(14), dp(9), dp(13), dp(9));
        setBackgroundResource(R.drawable.bg_settings_row);
        setFocusable(true);
        setClickable(true);

        label = text(context, 16, R.color.text_primary);
        label.setMaxLines(2);
        value = text(context, 14, R.color.text_secondary);
        value.setDuplicateParentStateEnabled(true);
        value.setTextColor(androidx.appcompat.content.res.AppCompatResources.getColorStateList(context, R.color.tv_settings_value));
        value.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        value.setMaxLines(1);
        LayoutParams valueLayout = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.82f);
        valueLayout.leftMargin = dp(6);
        addView(label, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        addView(value, valueLayout);

        indicator = text(context, 18, R.color.accent);
        indicator.setText(R.string.settings_row_arrow);
        LayoutParams indicatorLayout = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        indicatorLayout.leftMargin = dp(7);
        addView(indicator, indicatorLayout);
        TypedArray attributes = context.obtainStyledAttributes(attrs, new int[]{android.R.attr.text});
        try { label.setText(attributes.getText(0)); }
        finally { attributes.recycle(); }
        setValue(null);
    }

    public void setLabel(int text) {
        label.setText(text);
        updateAccessibility();
    }

    public void setValue(CharSequence text) {
        value.setText(text);
        value.setVisibility(TextUtils.isEmpty(text) ? GONE : VISIBLE);
        updateAccessibility();
    }

    public void setToggleState(boolean checked) {
        if (toggle == null) {
            indicator.setVisibility(GONE);
            toggle = new SwitchCompat(getContext()) {
                @Override public boolean onTouchEvent(MotionEvent event) {
                    // Taps and D-pad clicks both go through the single settings row.
                    return false;
                }
            };
            toggle.setFocusable(false);
            toggle.setClickable(false);
            toggle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(toggle, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            value.getLayoutParams().width = LayoutParams.WRAP_CONTENT;
            ((LayoutParams) value.getLayoutParams()).weight = 0;
            ((LayoutParams) value.getLayoutParams()).rightMargin = dp(8);
        }
        toggle.setChecked(checked);
        setValue(getResources().getText(checked ? R.string.enabled : R.string.disabled));
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (toggle != null) {
            info.setClassName("android.widget.Switch");
            info.setCheckable(true);
            info.setChecked(toggle.isChecked());
        }
    }

    private void updateAccessibility() {
        setContentDescription(TextUtils.isEmpty(value.getText()) ? label.getText()
                : label.getText() + " · " + value.getText());
    }

    private TextView text(Context context, int size, int color) {
        TextView view = new TextView(context);
        view.setTextColor(getResources().getColor(color));
        view.setTextSize(size);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
