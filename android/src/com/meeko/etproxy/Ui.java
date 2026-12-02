package com.meeko.etproxy;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** 轻量 UI 工厂：统一圆角卡片、输入框、按钮、开关行的观感。 */
public class Ui {

    public static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    public static int color(Context c, int res) {
        return c.getResources().getColor(res);
    }

    public static Drawable bg(Context c, int res) {
        return c.getResources().getDrawable(res);
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = column(c);
        l.setBackground(bg(c, R.drawable.card));
        l.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
        return l;
    }

    public static TextView text(Context c, String s, float sp, int col, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(col);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    public static TextView title(Context c, String s) {
        TextView t = text(c, s, 15, color(c, R.color.text), true);
        return t;
    }

    public static TextView sub(Context c, String s) {
        TextView t = text(c, s, 12, color(c, R.color.sub), false);
        t.setLineSpacing(dp(c, 2), 1f);
        return t;
    }

    public static TextView sectionTitle(Context c, String s) {
        TextView t = text(c, s, 13, color(c, R.color.sub), true);
        t.setPadding(dp(c, 6), dp(c, 18), 0, dp(c, 8));
        return t;
    }

    /** 分组标题 + 右侧小按钮，例如「网络组  ＋添加」 */
    public static LinearLayout sectionTitleWithAction(Context c, String title, String action,
                                                      View.OnClickListener click) {
        LinearLayout r = row(c);
        r.setGravity(android.view.Gravity.CENTER_VERTICAL);
        r.setPadding(dp(c, 6), dp(c, 16), 0, dp(c, 4));
        r.addView(sectionTitleInline(c, title), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView btn = text(c, action, 12, color(c, R.color.primary), true);
        btn.setPadding(dp(c, 8), dp(c, 4), dp(c, 2), dp(c, 4));
        btn.setOnClickListener(click);
        r.addView(btn);
        return r;
    }

    private static TextView sectionTitleInline(Context c, String s) {
        return text(c, s, 13, color(c, R.color.sub), true);
    }

    public static TextView chip(Context c, String s, int textColor) {
        TextView t = text(c, s, 12, textColor, false);
        t.setBackground(bg(c, R.drawable.chip));
        t.setPadding(dp(c, 10), dp(c, 5), dp(c, 10), dp(c, 5));
        return t;
    }

    public static EditText input(Context c, String hint) {
        EditText e = new EditText(c);
        e.setTextSize(14);
        e.setHintTextColor(color(c, R.color.sub));
        e.setTextColor(color(c, R.color.text));
        e.setHint(hint);
        e.setSingleLine(true);
        e.setBackground(bg(c, R.drawable.in_bg));
        e.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        return e;
    }

    public static EditText inputMulti(Context c, String hint, int lines) {
        EditText e = input(c, hint);
        e.setSingleLine(false);
        e.setMinLines(lines);
        e.setGravity(Gravity.TOP);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        return e;
    }

    public static LinearLayout field(Context c, String label, EditText e) {
        LinearLayout l = column(c);
        TextView t = text(c, label, 12, color(c, R.color.sub), false);
        l.addView(t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 6);
        l.addView(e, lp);
        return l;
    }

    public static Button primary(Context c, String label) {
        Button b = new Button(c);
        b.setText(label);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setTextColor(0xFFFFFFFF);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(bg(c, R.drawable.btn_primary));
        b.setPadding(dp(c, 15), dp(c, 15), dp(c, 15), dp(c, 15));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(c, 52));
        return b;
    }

    public static Button ghost(Context c, String label) {
        Button b = new Button(c);
        b.setText(label);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setTextColor(color(c, R.color.text));
        b.setBackground(bg(c, R.drawable.btn_ghost));
        b.setStateListAnimator(null);
        b.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        b.setMinHeight(dp(c, 46));
        return b;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(color(c, R.color.line));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(c, 10);
        lp.bottomMargin = dp(c, 10);
        v.setLayoutParams(lp);
        return v;
    }

    public static View space(Context c, int h) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, h)));
        return v;
    }

    /** 竖直方向占位，直接 addView 用 */
    public static View spacerH(Context c, int h) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(c, h)));
        return v;
    }

    public static LinearLayout switchRow(Context c, String t, String d, boolean checked,
                                         CompoundButton.OnCheckedChangeListener l) {
        LinearLayout r = row(c);
        r.setPadding(0, dp(c, 8), 0, dp(c, 8));
        LinearLayout texts = column(c);
        texts.addView(text(c, t, 14, color(c, R.color.text), false));
        if (d != null && !d.isEmpty()) {
            TextView s = sub(c, d);
            s.setPadding(0, dp(c, 2), 0, 0);
            texts.addView(s);
        }
        r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(c);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(l);
        r.addView(sw);
        return r;
    }

    public static void toast(Context c, String msg) {
        Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
    }
}
