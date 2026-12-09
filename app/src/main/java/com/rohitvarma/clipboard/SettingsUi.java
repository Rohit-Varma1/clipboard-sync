package com.rohitvarma.clipboard;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/** The settings screen's shared pieces: a group heading with one line on what's in it, the line under
 *  each section's title saying what it's for, and rows that open another screen. */
final class SettingsUi {
 static final int TEXT = 0xFFF3F1F8, MUTED = 0xB3FFFFFF, GROUP = 0xFFB9ADFF, DANGER = 0xFFFF9C9C;
 private SettingsUi() {}

 static int dp(Context context, float value) {
  return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
 }

 /** A group of sections: its name, and one plain line on what the group is for. */
 static View group(Context context, String title, String explanation) {
  LinearLayout box = new LinearLayout(context);
  box.setOrientation(LinearLayout.VERTICAL);
  TextView name = text(context, title.toUpperCase(Locale.ROOT), 12, GROUP);
  name.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
  name.setLetterSpacing(0.12f);
  name.setAccessibilityHeading(true);
  box.addView(name);
  TextView line = text(context, explanation, 13, MUTED);
  line.setPadding(0, dp(context, 3), 0, 0);
  box.addView(line);
  LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
  lp.topMargin = dp(context, 30);
  box.setLayoutParams(lp);
  return box;
 }

 /** The line right under a section's title: what this section is for. */
 static TextView subtitle(Context context, String text) {
  TextView t = text(context, text, 13, MUTED);
  t.setPadding(0, dp(context, 3), 0, dp(context, 4));
  return t;
 }

 /** A card that opens another screen: its name, one line on what's there, and a chevron. */
 static View link(Context context, String title, String explanation, int titleColour, Runnable onTap) {
  return card(context, title, explanation, titleColour, onTap, true);
 }

 /** A card that does something right here (no chevron: it doesn't open another screen). */
 static View action(Context context, String title, String explanation, int titleColour, Runnable onTap) {
  return card(context, title, explanation, titleColour, onTap, false);
 }

 private static View card(Context context, String title, String explanation, int titleColour, Runnable onTap, boolean opens) {
  LinearLayout card = new LinearLayout(context);
  card.setGravity(Gravity.CENTER_VERTICAL);
  card.setPadding(dp(context, 16), dp(context, 14), dp(context, 12), dp(context, 14));
  card.setMinimumHeight(dp(context, 64));
  GradientDrawable bg = new GradientDrawable();
  bg.setColor(0x14FFFFFF);
  bg.setCornerRadius(dp(context, 16));
  card.setBackground(bg);
  LinearLayout words = new LinearLayout(context);
  words.setOrientation(LinearLayout.VERTICAL);
  TextView name = text(context, title, 16, titleColour);
  name.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
  words.addView(name);
  TextView line = text(context, explanation, 13, MUTED);
  line.setPadding(0, dp(context, 3), 0, 0);
  words.addView(line);
  card.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
  if (onTap != null) {
   if (opens) {
    TextView chevron = text(context, "›", 24, MUTED);
    chevron.setPadding(dp(context, 10), 0, dp(context, 4), 0);
    chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    card.addView(chevron);
   }
   card.setOnClickListener(v -> onTap.run());
   TypedArray ripple = context.obtainStyledAttributes(new int[]{android.R.attr.selectableItemBackground});
   card.setForeground(ripple.getDrawable(0));
   ripple.recycle();
   card.setContentDescription(title + ". " + explanation);
  }
  card.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
  tighten(card);
  return card;
 }

 /** Cards inside a group sit closer together than the groups do. */
 static void tighten(View card) {
  ViewGroup.LayoutParams params = card.getLayoutParams();
  LinearLayout.LayoutParams lp = params instanceof LinearLayout.LayoutParams
   ? (LinearLayout.LayoutParams) params : new LinearLayout.LayoutParams(-1, -2);
  lp.topMargin = dp(card.getContext(), 10);
  lp.bottomMargin = 0;
  card.setLayoutParams(lp);
 }

 private static TextView text(Context context, String value, int sp, int colour) {
  TextView t = new TextView(context);
  t.setText(value);
  t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
  t.setTextColor(colour);
  return t;
 }
}
