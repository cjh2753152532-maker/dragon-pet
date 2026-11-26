package com.dragonpet.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.io.InputStream;

public final class PetService extends Service {
    static final String SHOW = "com.dragonpet.overlay.SHOW";
    private static final String EXIT = "com.dragonpet.overlay.EXIT";
    private static final String CHATGPT = "com.openai.chatgpt";
    private static final String WECHAT = "com.tencent.mm";
    private static final String ALIPAY = "com.eg.android.AlipayGphone";
    private static final String NETEASE = "com.netease.cloudmusic";
    private static final int NOTIFICATION = 1;
    private static final float HELD_HEIGHT = 0.99f;
    private static final float GRIP_X = 0.622f;
    private static final float GRIP_Y = 0.035f;
    private static final long IDLE_TIME = 120000;
    private static final long DOUBLE_TAP_MS = 300;
    private static final long MENU_IDLE_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable menuTimeout = this::dismissMenu;
    private WindowManager windows;
    private SharedPreferences prefs;
    private Sprite sprite;
    private View menu;
    private WindowManager.LayoutParams petParams;
    private Bitmap base, leftWing, rightWing, sleep, held, peek, cloud;
    private PoseMotion standingMotion, heldMotion, sleepMotion, peekMotion;
    private float density;
    private int zoom;
    private int side;
    private boolean sleeping, dragging, preventSleep;
    private long tappedAt, undockedAt;
    private int undockDirection;
    private final Runnable fallAsleep = () -> { if (!preventSleep && !dragging && menu == null && side == 0) sleepNow(); };

    @Override public void onCreate() {
        super.onCreate();
        windows = getSystemService(WindowManager.class);
        density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences("pet", MODE_PRIVATE);
        zoom = prefs.getInt("zoom", 100);
        preventSleep = prefs.getBoolean("preventSleep", false);
        base = bitmap("standing-hair-base.png");
        leftWing = bitmap("standing-wing-left.png");
        rightWing = bitmap("standing-wing-right.png");
        sleep = bitmap("sleep.png");
        held = bitmap("held.png");
        peek = bitmap("peek.png");
        cloud = bitmap("cloud.png");
        standingMotion = new PoseMotion(bitmap("motion-standing.png"), 32, 4100);
        heldMotion = new PoseMotion(bitmap("motion-held.png"), 16, 2200);
        sleepMotion = new PoseMotion(bitmap("motion-sleep.png"), 16, 3250);
        peekMotion = new PoseMotion(bitmap("motion-peek.png"), 16, 3900);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && EXIT.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        foreground(false);
        if (sprite == null) showPet();
        return START_NOT_STICKY;
    }

    private Bitmap bitmap(String name) {
        try (InputStream input = getAssets().open(name)) {
            Bitmap result = BitmapFactory.decodeStream(input);
            if (result != null) return result;
            throw new IllegalStateException("Unreadable asset " + name);
        } catch (IOException e) { throw new IllegalStateException(name, e); }
    }

    private int dp(float value) { return Math.round(value * density); }

    private void foreground(boolean hidden) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("pet", "龙娘桌宠", NotificationManager.IMPORTANCE_LOW));
        PendingIntent restore = PendingIntent.getService(this, 1, new Intent(this, PetService.class).setAction(SHOW),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent exit = PendingIntent.getService(this, 2, new Intent(this, PetService.class).setAction(EXIT),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = new Notification.Builder(this, "pet")
            .setSmallIcon(R.drawable.notification).setOngoing(true).setContentTitle("龙娘桌宠")
            .setContentText(hidden ? "已隐藏 · 点此恢复" : "已显示 · 长按角色打开菜单")
            .setContentIntent(restore).addAction(new Notification.Action.Builder(null, "退出", exit).build()).build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIFICATION, notification);
    }

    private Rect workArea() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowMetrics metrics = windows.getCurrentWindowMetrics();
            Rect area = new Rect(metrics.getBounds());
            Insets inset = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            area.inset(inset.left, inset.top, inset.right, inset.bottom);
            return area;
        }
        Rect area = new Rect();
        if (sprite != null) sprite.getWindowVisibleDisplayFrame(area);
        if (!area.isEmpty()) return area;
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        windows.getDefaultDisplay().getMetrics(metrics);
        return new Rect(0, 0, metrics.widthPixels, metrics.heightPixels);
    }

    private WindowManager.LayoutParams overlay(int width, int height) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        return params;
    }

    private void showPet() {
        Rect area = workArea();
        sprite = new Sprite();
        int width = dp(132 * zoom / 100f);
        int height = dp(180 * zoom / 100f);
        int x = prefs.getInt("x", area.right - width - dp(12));
        int y = prefs.getInt("y", area.bottom - height - dp(32));
        sleeping = false;
        dragging = false;
        side = 0;
        petParams = overlay(width, height);
        positionPet(x, y, area, false);
        try {
            windows.addView(sprite, petParams);
        } catch (WindowManager.BadTokenException | SecurityException e) {
            sprite = null;
            stopSelf();
            return;
        }
        resetIdle();
    }

    private void positionPet(int x, int y, Rect area, boolean update) {
        if (side < 0) x = area.left;
        if (side > 0) x = area.right - petParams.width;
        petParams.x = Math.max(area.left, Math.min(area.right - petParams.width, x));
        petParams.y = Math.max(area.top, Math.min(area.bottom - petParams.height, y));
        if (update) windows.updateViewLayout(sprite, petParams);
    }

    private void resetIdle() {
        handler.removeCallbacks(fallAsleep);
        if (!preventSleep && sprite != null) handler.postDelayed(fallAsleep, IDLE_TIME);
    }

    private void sleepNow() {
        dismissMenu();
        side = 0;
        sleeping = true;
        handler.removeCallbacks(fallAsleep);
        sprite.invalidate();
    }

    private void hidePet() {
        dismissMenu();
        handler.removeCallbacks(fallAsleep);
        if (sprite != null) {
            windows.removeView(sprite);
            sprite = null;
        }
        foreground(true);
    }

    private void dismissMenu() {
        handler.removeCallbacks(menuTimeout);
        if (menu == null) return;
        windows.removeView(menu);
        menu = null;
        resetIdle();
    }

    private TextView option(String label, Runnable action) {
        TextView button = new TextView(this) {
            @Override public CharSequence getAccessibilityClassName() {
                return Button.class.getName();
            }
        };
        button.setText(label);
        button.setAutoSizeTextTypeUniformWithConfiguration(8, 10, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        button.setSingleLine(true);
        button.setIncludeFontPadding(true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(4), dp(1), dp(4), dp(1));
        button.setTextColor(0xff392548);
        button.setFocusable(true);
        GradientDrawable face = new GradientDrawable();
        face.setColor(0xfff7efff);
        face.setCornerRadius(dp(5));
        face.setStroke(dp(1), 0xffded1ed);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x337e53aa), face, null));
        LinearLayout.LayoutParams item = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(21));
        item.setMargins(dp(2), dp(1), dp(2), dp(1));
        button.setLayoutParams(item);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void addMenuColumn(LinearLayout row, TextView button) {
        LinearLayout.LayoutParams column = (LinearLayout.LayoutParams) button.getLayoutParams();
        column.width = 0;
        column.weight = 1;
        row.addView(button, column);
    }

    private void addPageArrow(LinearLayout row, TextView button, String description) {
        LinearLayout.LayoutParams item = (LinearLayout.LayoutParams) button.getLayoutParams();
        item.width = dp(27);
        item.height = dp(19);
        button.setContentDescription(description);
        row.addView(button, item);
    }

    private void toggleMenu() {
        if (menu != null) { dismissMenu(); return; }
        resetIdle();
        FrameLayout panel = new FrameLayout(this) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                handler.removeCallbacks(menuTimeout);
                boolean handled = super.dispatchTouchEvent(event);
                int action = event.getActionMasked();
                if (menu == this && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                    handler.postDelayed(menuTimeout, MENU_IDLE_MS);
                }
                return handled;
            }
        };
        panel.setClickable(true);
        Rect area = workArea();
        boolean left = petParams.x + petParams.width / 2 > area.centerX();
        ImageView balloon = new ImageView(this);
        balloon.setImageBitmap(cloud);
        balloon.setScaleType(ImageView.ScaleType.FIT_XY);
        if (left) balloon.setScaleX(-1);
        panel.addView(balloon, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams inner = new FrameLayout.LayoutParams(-1, -2);
        inner.setMargins(dp(44), dp(20), dp(44), dp(28));
        panel.addView(content, inner);
        ViewFlipper pages = new ViewFlipper(this);
        content.addView(pages, new LinearLayout.LayoutParams(-1, dp(50)));
        LinearLayout settings = new LinearLayout(this);
        settings.setOrientation(LinearLayout.VERTICAL);
        settings.setGravity(Gravity.CENTER_VERTICAL);
        pages.addView(settings, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER);
        addMenuColumn(actions, option("立即睡觉", this::sleepNow));
        addMenuColumn(actions, option("隐藏", this::hidePet));
        settings.addView(actions);
        LinearLayout closeActions = new LinearLayout(this);
        closeActions.setGravity(Gravity.CENTER);
        addMenuColumn(closeActions, option("退出", this::stopSelf));
        addMenuColumn(closeActions, option("关闭", this::dismissMenu));
        settings.addView(closeActions);
        CheckBox prevent = new CheckBox(this);
        prevent.setText("防睡眠");
        prevent.setTextSize(10);
        prevent.setSingleLine(true);
        prevent.setIncludeFontPadding(false);
        prevent.setPadding(0, 0, dp(2), 0);
        prevent.setTextColor(0xff392548);
        prevent.setMinHeight(0);
        prevent.setMinimumHeight(0);
        prevent.setChecked(preventSleep);
        prevent.setOnCheckedChangeListener((button, checked) -> {
            preventSleep = checked;
            prefs.edit().putBoolean("preventSleep", checked).apply();
            if (checked && sleeping) { sleeping = false; sprite.invalidate(); }
            resetIdle();
        });
        LinearLayout shortcuts = new LinearLayout(this);
        shortcuts.setOrientation(LinearLayout.VERTICAL);
        shortcuts.setGravity(Gravity.CENTER_VERTICAL);
        pages.addView(shortcuts, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout wechat = new LinearLayout(this);
        wechat.setGravity(Gravity.CENTER);
        addMenuColumn(wechat, option("微信扫一扫", () -> openWeChatShortcut(false)));
        addMenuColumn(wechat, option("微信付款码", () -> openWeChatShortcut(true)));
        shortcuts.addView(wechat);
        LinearLayout alipay = new LinearLayout(this);
        alipay.setGravity(Gravity.CENTER);
        addMenuColumn(alipay, option("支付宝扫一扫", () -> openShortcut(ALIPAY, "支付宝", "扫一扫",
                "alipays://platformapi/startapp?saId=10000007")));
        addMenuColumn(alipay, option("支付宝付款码", () -> openShortcut(ALIPAY, "支付宝", "付款码",
                "alipays://platformapi/startapp?saId=20000056")));
        shortcuts.addView(alipay);
        LinearLayout recognition = new LinearLayout(this);
        recognition.setGravity(Gravity.CENTER);
        pages.addView(recognition, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout recognizeAction = new LinearLayout(this);
        recognizeAction.setOrientation(LinearLayout.VERTICAL);
        recognizeAction.setGravity(Gravity.CENTER);
        recognition.addView(recognizeAction);
        ImageButton microphone = new ImageButton(this);
        microphone.setImageResource(R.drawable.recognize);
        microphone.setScaleType(ImageView.ScaleType.FIT_CENTER);
        microphone.setPadding(0, 0, 0, 0);
        microphone.setBackgroundColor(Color.TRANSPARENT);
        microphone.setContentDescription("打开网易云音乐听歌识曲");
        microphone.setOnClickListener(v -> openShortcut(NETEASE, "网易云音乐", "听歌识曲",
                "orpheus://identify", "orpheus://nm/IdentifyActivity"));
        recognizeAction.addView(microphone, new LinearLayout.LayoutParams(dp(31), dp(31)));
        TextView recognitionLabel = new TextView(this);
        recognitionLabel.setText("网易云听歌识曲");
        recognitionLabel.setTextSize(10);
        recognitionLabel.setTextColor(0xff392548);
        recognizeAction.addView(recognitionLabel);
        LinearLayout sizePage = new LinearLayout(this);
        sizePage.setOrientation(LinearLayout.VERTICAL);
        sizePage.setGravity(Gravity.CENTER);
        pages.addView(sizePage, new FrameLayout.LayoutParams(-1, -1));
        TextView sizeTitle = new TextView(this);
        sizeTitle.setText("桌宠大小");
        sizeTitle.setTextSize(10);
        sizeTitle.setTextColor(0xff392548);
        LinearLayout sizeHeader = new LinearLayout(this);
        sizeHeader.setGravity(Gravity.CENTER_VERTICAL);
        sizeHeader.addView(sizeTitle);
        LinearLayout.LayoutParams preventLayout = new LinearLayout.LayoutParams(-2, dp(23));
        preventLayout.setMarginStart(dp(13));
        sizeHeader.addView(prevent, preventLayout);
        sizePage.addView(sizeHeader);
        LinearLayout zoomRow = new LinearLayout(this);
        zoomRow.setGravity(Gravity.CENTER_VERTICAL);

        SeekBar slider = new SeekBar(this);
        slider.setMax(90);
        slider.setProgress(zoom - 60);
        slider.setContentDescription("桌宠大小");
        slider.setPadding(dp(4), 0, dp(2), 0);
        zoomRow.addView(slider, new LinearLayout.LayoutParams(0, dp(23), 1));
        TextView label = new TextView(this);
        label.setText(zoom + "%");
        label.setTextSize(10);
        label.setSingleLine(true);
        label.setTextColor(0xff392548);
        zoomRow.addView(label);
        sizePage.addView(zoomRow);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                label.setText((60 + progress) + "%");
            }
            @Override public void onStopTrackingTouch(SeekBar bar) { resize(60 + bar.getProgress()); }
        });

        LinearLayout footer = new LinearLayout(this);
        footer.setGravity(Gravity.CENTER);
        TextView pageNumber = new TextView(this);
        pageNumber.setText("1 / " + pages.getChildCount());
        pageNumber.setTextSize(10);
        pageNumber.setGravity(Gravity.CENTER);
        pageNumber.setTextColor(0xff59436d);
        TextView previous = option("‹", () -> {
            pages.showPrevious();
            pageNumber.setText((pages.getDisplayedChild() + 1) + " / " + pages.getChildCount());
        });
        TextView next = option("›", () -> {
            pages.showNext();
            pageNumber.setText((pages.getDisplayedChild() + 1) + " / " + pages.getChildCount());
        });
        addPageArrow(footer, previous, "上一页");
        footer.addView(pageNumber, new LinearLayout.LayoutParams(dp(39), dp(19)));
        addPageArrow(footer, next, "下一页");
        content.addView(footer);
        WindowManager.LayoutParams parameters = overlay(Math.min(area.width(), dp(254)), dp(128));
        parameters.x = Math.max(area.left, Math.min(area.right - parameters.width,
                left ? petParams.x + petParams.width - parameters.width : petParams.x));
        int above = petParams.y - parameters.height + dp(7);
        parameters.y = above >= area.top ? above :
                Math.min(area.bottom - parameters.height, petParams.y + petParams.height - dp(7));
        menu = panel;
        windows.addView(panel, parameters);
        handler.postDelayed(menuTimeout, MENU_IDLE_MS);
    }

    private void resize(int value) {
        zoom = value;
        int bottom = petParams.y + petParams.height;
        int center = petParams.x + petParams.width / 2;
        petParams.width = dp(132 * zoom / 100f);
        petParams.height = dp(180 * zoom / 100f);
        positionPet(center - petParams.width / 2, bottom - petParams.height, workArea(), true);
        prefs.edit().putInt("zoom", zoom).apply();
    }

    private void openWeChatShortcut(boolean payment) {
        dismissMenu();
        Intent home = getPackageManager().getLaunchIntentForPackage(WECHAT);
        if (home == null) {
            Toast.makeText(this, "未找到微信", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent shortcut = new Intent(home).setAction("com.tencent.mm.action.BIZSHORTCUT")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (payment) {
            shortcut.putExtra("LauncherUI.Shortcut.LaunchType", "launch_type_offline_wallet");
        } else {
            shortcut.putExtra("LauncherUI.From.Scaner.Shortcut", true);
        }
        try {
            startActivity(shortcut);
        } catch (ActivityNotFoundException | SecurityException e) {
            openShortcut(WECHAT, "微信", payment ? "收付款" : "扫一扫");
        }
    }

    private void openShortcut(String appPackage, String appName, String destination, String... urls) {
        dismissMenu();
        for (String url : urls) {
            Intent jump = new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .setPackage(appPackage).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(jump); return; }
            catch (ActivityNotFoundException | SecurityException ignored) {}
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(appPackage);
        if (launch != null) {
            try {
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                Toast.makeText(this, "请在" + appName + "内打开「" + destination + "」", Toast.LENGTH_SHORT).show();
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {}
        }
        Toast.makeText(this, "无法打开" + appName, Toast.LENGTH_SHORT).show();
    }

    private void openChatGPT() {
        dismissMenu();
        Intent launch = getPackageManager().getLaunchIntentForPackage(CHATGPT);
        if (launch != null) {
            try { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; }
            catch (ActivityNotFoundException | SecurityException ignored) {}
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "无法打开 ChatGPT", Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        dismissMenu();
        if (sprite != null) positionPet(petParams.x, petParams.y, workArea(), true);
    }

    @Override public void onDestroy() {
        dismissMenu();
        handler.removeCallbacksAndMessages(null);
        if (sprite != null) { windows.removeView(sprite); sprite = null; }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private static final class PoseMotion {
        private final Bitmap atlas;
        private final int frameWidth, frameHeight, count, period;
        private final Rect source = new Rect();

        PoseMotion(Bitmap atlas, int count, int period) {
            this.atlas = atlas;
            this.count = count;
            this.period = period;
            this.frameWidth = atlas.getWidth() / 8;
            this.frameHeight = atlas.getHeight() / ((count + 7) / 8);
        }

        void draw(Canvas canvas, RectF target, Paint paint, long time) {
            int frame = (int)((time % period) * count / period);
            int x = (frame % 8) * frameWidth;
            int y = (frame / 8) * frameHeight;
            source.set(x, y, x + frameWidth, y + frameHeight);
            canvas.drawBitmap(atlas, source, target, paint);
        }
    }

    private final class Sprite extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF target = new RectF();
        private final int touchSlop;
        private float touchX, touchY;
        private int fromY;
        private float lastHeldX, heldTilt;
        private boolean menuInvoked, dockSwipe;
        private long firstTapAt = -1;
        private final Runnable singleTap = () -> {
            firstTapAt = -1;
            performClick();
        };

        private void cancelTap() {
            removeCallbacks(singleTap);
            firstTapAt = -1;
        }

        private void handleTap(long eventTime) {
            if (menu != null) {
                cancelTap();
                performClick();
                return;
            }
            if (firstTapAt >= 0 && eventTime - firstTapAt <= DOUBLE_TAP_MS) {
                cancelTap();
                openChatGPT();
                return;
            }
            cancelTap();
            firstTapAt = eventTime;
            postDelayed(singleTap, DOUBLE_TAP_MS + 1);
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(longPress);
            cancelTap();
            super.onDetachedFromWindow();
        }

        private final Runnable longPress = () -> {
            cancelTap();
            menuInvoked = true;
            performLongClick();
        };

        Sprite() {
            super(PetService.this);
            touchSlop = ViewConfiguration.get(PetService.this).getScaledTouchSlop();
            setContentDescription("龙娘桌宠，长按打开菜单");
            setOnLongClickListener(v -> { toggleMenu(); return true; });
        }

        private void drawPose(Canvas canvas, Bitmap pose, float height, float align, PoseMotion motion, long time) {
            float width = height * pose.getWidth() / pose.getHeight();
            float x = (getWidth() - width) * align;
            target.set(x, getHeight() - height, x + width, getHeight());
            if (motion == null) canvas.drawBitmap(pose, null, target, paint);
            else motion.draw(canvas, target, paint, time);
        }

        @Override public void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            boolean animated = android.animation.ValueAnimator.areAnimatorsEnabled();
            long time = animated ? SystemClock.uptimeMillis() : 0L;
            float age = (time % 4100) / 4100f;
            if (sleeping) {
                float h = getHeight() * (0.65f + 0.012f * (float)Math.sin(age * Math.PI * 2));
                drawPose(canvas, sleep, h, 0.5f, animated ? sleepMotion : null, time);
            } else if (dragging) {
                float height = getHeight() * HELD_HEIGHT;
                float width = height * held.getWidth() / held.getHeight();
                float anchorX = (getWidth() - width) / 2 + GRIP_X * width;
                float anchorY = getHeight() - height + GRIP_Y * height;
                canvas.save();
                canvas.rotate(heldTilt, anchorX, anchorY);
                drawPose(canvas, held, height, 0.5f, animated ? heldMotion : null, time);
                canvas.restore();
                if (Math.abs(heldTilt) > 0.15f) {
                    heldTilt *= 0.82f;
                    postInvalidateDelayed(24);
                }
            } else if (side != 0) {
                canvas.save();
                if (side < 0) canvas.scale(-1, 1, getWidth() / 2f, getHeight() / 2f);
                drawPose(canvas, peek, getHeight() * 0.82f, 1f, animated ? peekMotion : null, time);
                canvas.restore();
            } else {
                long sinceUndock = SystemClock.uptimeMillis() - undockedAt;
                if (undockedAt > 0 && sinceUndock < 235) {
                    float t = sinceUndock / 235f;
                    float travel = (1 - t) * (1 - t);
                    canvas.translate(-undockDirection * dp(9) * travel, 0);
                }
                long sinceTap = SystemClock.uptimeMillis() - tappedAt;
                if (tappedAt > 0 && sinceTap < 295) {
                    float squash = 1 - 0.095f * (float)Math.sin(sinceTap / 295f * Math.PI);
                    canvas.scale(1, squash, getWidth() / 2f, getHeight());
                }
                float h = getHeight() * 0.94f;
                drawPose(canvas, base, h, 0.5f, animated ? standingMotion : null, time);
                RectF poseBounds = new RectF(target);
                float angle = 3.6f * (float)Math.sin(age * Math.PI * 4);
                canvas.save();
                canvas.rotate(angle, poseBounds.left + poseBounds.width() * 0.373f,
                        poseBounds.top + poseBounds.height() * 0.619f);
                canvas.drawBitmap(leftWing, null, poseBounds, paint);
                canvas.restore();
                canvas.save();
                float rightAngle = animated ? (float)(-3.6 * Math.sin(age * Math.PI * 4 + 0.17)) : 0;
                canvas.rotate(rightAngle, poseBounds.left + poseBounds.width() * 0.652f,
                        poseBounds.top + poseBounds.height() * 0.619f);
                canvas.drawBitmap(rightWing, null, poseBounds, paint);
                canvas.restore();
            }
            if (animated && isShown()) postInvalidateDelayed(65);
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    touchX = e.getRawX(); touchY = e.getRawY();
                    fromY = petParams.y;
                    menuInvoked = false;
                    dockSwipe = false;
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                    resetIdle();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (menuInvoked) return true;
                    float dx = e.getRawX() - touchX;
                    float dy = e.getRawY() - touchY;
                    if (!dragging && Math.hypot(dx, dy) < touchSlop) return true;
                    cancelTap();
                    if (side != 0) {
                        dockSwipe = true;
                        removeCallbacks(longPress);
                        if (Math.abs(dy) >= touchSlop) {
                            dismissMenu();
                            positionPet(petParams.x, fromY + Math.round(dy), workArea(), true);
                        }
                        return true;
                    }
                    if (!dragging) {
                        dismissMenu();
                        removeCallbacks(longPress);
                        sleeping = false;
                        dragging = true;
                        lastHeldX = e.getRawX();
                        heldTilt = 0;
                        petParams.flags |= WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
                        side = 0;
                    }
                    float height = petParams.height * HELD_HEIGHT;
                    float width = height * held.getWidth() / held.getHeight();
                    float anchorX = (petParams.width - width) / 2 + GRIP_X * width;
                    float anchorY = petParams.height - height + GRIP_Y * height;
                    petParams.x = Math.round(e.getRawX() - anchorX);
                    petParams.y = Math.round(e.getRawY() - anchorY);
                    heldTilt = Math.max(-8, Math.min(8, (e.getRawX() - lastHeldX) / density * 0.8f));
                    lastHeldX = e.getRawX();
                    windows.updateViewLayout(this, petParams);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    removeCallbacks(longPress);
                    if (dragging) {
                        dragging = false;
                        petParams.flags &= ~WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
                        Rect area = workArea();
                        if (petParams.x <= area.left + dp(12)) side = -1;
                        else if (petParams.x + petParams.width >= area.right - dp(12)) side = 1;
                        positionPet(petParams.x, petParams.y, area, true);
                        prefs.edit().putInt("x", petParams.x).putInt("y", petParams.y).apply();
                        invalidate();
                    } else if (dockSwipe) {
                        prefs.edit().putInt("y", petParams.y).apply();
                    } else if (!menuInvoked) handleTap(e.getEventTime());
                    resetIdle();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    cancelTap();
                    removeCallbacks(longPress);
                    if (dragging) {
                        dragging = false;
                        petParams.flags &= ~WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
                        positionPet(petParams.x, petParams.y, workArea(), true);
                    }
                    resetIdle();
                    invalidate();
                    return true;
                default:
                    return true;
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            if (menu != null) dismissMenu();
            else if (side != 0) {
                Rect area = workArea();
                undockDirection = -side;
                int x = petParams.x + undockDirection * dp(27);
                side = 0;
                positionPet(x, petParams.y, area, true);
                prefs.edit().putInt("x", petParams.x).putInt("y", petParams.y).apply();
                undockedAt = SystemClock.uptimeMillis();
            } else if (sleeping) sleeping = false;
            else tappedAt = SystemClock.uptimeMillis();
            invalidate();
            resetIdle();
            return true;
        }
    }
}
