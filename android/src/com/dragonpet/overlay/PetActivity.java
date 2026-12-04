package com.dragonpet.overlay;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

public final class PetActivity extends Activity {
    private Button start;
    private boolean requestingOverlay;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        int padding = (int)(28 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        ScrollView screen = new ScrollView(this);
        screen.setFillViewport(true);
        screen.setBackgroundColor(0xfffaf5ff);
        screen.addView(content);
        TextView title = new TextView(this);
        title.setText("龙娘桌宠");
        title.setTextSize(28);
        title.setTextColor(0xff352446);
        content.addView(title);
        TextView hint = new TextView(this);
        hint.setText("单点打开气泡，左右滑动翻页，长按打开相机。\n隐藏后，可从通知或此页面恢复。");
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, padding / 2, 0, padding / 2);
        content.addView(hint);
        start = new Button(this);
        start.setOnClickListener(v -> begin());
        content.addView(start);
        Button stop = new Button(this);
        stop.setText("退出桌宠");
        stop.setOnClickListener(v -> {
            stopService(new Intent(this, PetService.class));
            Toast.makeText(this, "桌宠已退出", Toast.LENGTH_SHORT).show();
        });
        content.addView(stop);
        addSettings(content, padding);
        setContentView(screen);
    }

    private void addSettings(LinearLayout content, int padding) {
        SharedPreferences settings = getSharedPreferences(PetService.PREFS_NAME, MODE_PRIVATE);
        int zoom = settings.getInt(PetService.PREF_ZOOM, PetService.DEFAULT_ZOOM);
        TextView size = new TextView(this);
        size.setText("桌宠大小  " + zoom + "%");
        size.setTextColor(0xff352446);
        size.setTextSize(16);
        size.setPadding(0, padding, 0, 0);
        content.addView(size);

        SeekBar slider = new SeekBar(this);
        slider.setMax(PetService.MAX_ZOOM - PetService.MIN_ZOOM);
        slider.setProgress(zoom - PetService.MIN_ZOOM);
        slider.setContentDescription("桌宠大小");
        content.addView(slider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int value = PetService.MIN_ZOOM + progress;
                size.setText("桌宠大小  " + value + "%");
                if (fromUser) settings.edit().putInt(PetService.PREF_ZOOM, value).apply();
            }
        });

        CheckBox prevent = new CheckBox(this);
        prevent.setText("防睡眠");
        prevent.setChecked(settings.getBoolean(PetService.PREF_PREVENT_SLEEP, false));
        prevent.setOnCheckedChangeListener((button, checked) ->
                settings.edit().putBoolean(PetService.PREF_PREVENT_SLEEP, checked).apply());
        content.addView(prevent);
    }

    @Override protected void onResume() {
        super.onResume();
        boolean allowed = Settings.canDrawOverlays(this);
        start.setText(allowed ? "显示桌宠" : "开启悬浮窗权限");
        if (requestingOverlay) {
            requestingOverlay = false;
            if (allowed) begin();
        }
    }

    private void begin() {
        if (!Settings.canDrawOverlays(this)) {
            requestingOverlay = true;
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName())));
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                !getPreferences(0).getBoolean("notificationRequested", false)) {
            getPreferences(0).edit().putBoolean("notificationRequested", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            return;
        }
        launchPet();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 1) launchPet();
    }

    private void launchPet() {
        startForegroundService(new Intent(this, PetService.class).setAction(PetService.SHOW));
        moveTaskToBack(true);
    }
}
