package com.dragonpet.overlay;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.view.animation.Animation;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.TranslateAnimation;
import android.widget.*;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PetService extends Service {
    static final String SHOW = "com.dragonpet.overlay.SHOW";
    static final String PREFS_NAME = "pet";
    static final String PREF_ZOOM = "zoom";
    static final String PREF_PREVENT_SLEEP = "preventSleep";
    static final int MIN_ZOOM = 60;
    static final int MAX_ZOOM = 150;
    static final int DEFAULT_ZOOM = 100;
    private static final String EXIT = "com.dragonpet.overlay.EXIT";
    private static final String CHATGPT = "com.openai.chatgpt";
    private static final String WECHAT = "com.tencent.mm";
    private static final String ALIPAY = "com.eg.android.AlipayGphone";
    private static final String NETEASE = "com.netease.cloudmusic";
    private static final int NOTIFICATION = 1;
    private static final int PET_WIDTH_DP = 99;
    private static final int PET_HEIGHT_DP = 135;
    private static final float HELD_HEIGHT = 0.99f;
    private static final float GRIP_X = 0.622f;
    private static final float GRIP_Y = 0.035f;
    private static final long IDLE_TIME = 120000;
    private static final long SINGLE_TAP_MS = 150;
    private static final long DOUBLE_TAP_MS = 150;
    private static final long DOCK_DELAY_MS = 2000;
    private static final int DOCK_DASH_MS = 130;
    private static final int DOCK_ANIMATION_MS = 585;
    private static final int PAGE_SLIDE_MS = 220;
    private static final int MENU_OPEN_MS = 380;
    private static final int MENU_CLOSE_MS = 200;
    private static final float MENU_CORNER_FRACTION = 0.043f;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService appLoader = Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "Pet app catalog"));

    private FavoriteAppsPage.Cache favoriteCache = new FavoriteAppsPage.Cache();
    private WindowManager windows;
    private SharedPreferences prefs;
    private Sprite sprite;
    private Context menuContext;
    private Dialog menu;
    private ValueAnimator menuOpening;
    private FrameLayout menuPanel;
    private GradientDrawable menuGlass;
    private Dialog fadingMenu;
    private ValueAnimator menuClosing;
    private WindowManager.LayoutParams petParams;
    private Bitmap base, leftWing, rightWing, sleep, held, peek, wind;
    private PoseMotion standingMotion, heldMotion, sleepMotion, peekMotion;
    private float density;
    private int zoom;
    private int side;
    private boolean sleeping, dragging, preventSleep;
    private long tappedAt;
    private long menuOutsideDown = -1;
    private final Runnable fallAsleep = () -> { if (!preventSleep && !dragging && menu == null && side == 0) sleepNow(); };
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsListener = (settings, key) -> {
        if (PREF_ZOOM.equals(key)) {
            int value = settings.getInt(PREF_ZOOM, DEFAULT_ZOOM);
            if (sprite == null) zoom = value;
            else if (zoom != value) resize(value);
        } else if (PREF_PREVENT_SLEEP.equals(key)) {
            preventSleep = settings.getBoolean(PREF_PREVENT_SLEEP, false);
            if (preventSleep && sleeping && sprite != null) {
                sleeping = false;
                sprite.invalidate();
            }
            resetIdle();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        windows = getSystemService(WindowManager.class);
        density = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        zoom = prefs.getInt(PREF_ZOOM, DEFAULT_ZOOM);
        preventSleep = prefs.getBoolean(PREF_PREVENT_SLEEP, false);
        prefs.registerOnSharedPreferenceChangeListener(settingsListener);
        warmFavoriteApps();
        base = bitmap("standing-hair-base.png");
        leftWing = bitmap("standing-wing-left.png");
        rightWing = bitmap("standing-wing-right.png");
        sleep = bitmap("sleep.png");
        held = bitmap("held.png");
        peek = bitmap("peek.png");
        wind = bitmap("wind.png");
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
        int width = dp(PET_WIDTH_DP * zoom / 100f);
        int height = dp(PET_HEIGHT_DP * zoom / 100f);
        int x = prefs.getInt("x", area.right - width);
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
        sprite.pendingDockSide = sprite.nearEdge(area);
        sprite.scheduleDock();
        resetIdle();
    }

    private boolean raisePetAboveMenu() {
        Sprite pet = sprite;
        if (pet == null) return false;
        // The later application overlay is above the dialog. Keep the same Sprite
        // instance so its pose and the pending double-tap window are preserved.
        pet.reorderingWindow = true;
        try {
            windows.removeViewImmediate(pet);
            windows.addView(pet, petParams);
            return true;
        } catch (WindowManager.BadTokenException | SecurityException e) {
            sprite = null;
            stopSelf();
            return false;
        } finally {
            pet.reorderingWindow = false;
        }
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
        sprite.clearDockRequest();
        sprite.cancelDockAnimation();
        handler.removeCallbacks(fallAsleep);
        sprite.invalidate();
    }

    private void hidePet() {
        dismissMenu(false);
        handler.removeCallbacks(fallAsleep);
        if (sprite != null) {
            windows.removeView(sprite);
            sprite = null;
        }
        foreground(true);
    }

    private void dismissMenu() {
        dismissMenu(true);
    }

    private void finishMenuFade() {
        if (menuClosing != null) {
            ValueAnimator previous = menuClosing;
            menuClosing = null;
            previous.cancel();
        }
        if (fadingMenu != null) {
            fadingMenu.dismiss();
            fadingMenu = null;
        }
    }

    private void dismissMenu(boolean animate) {
        if (!animate) finishMenuFade();
        if (menu == null) return;
        if (menuOpening != null) {
            ValueAnimator opening = menuOpening;
            menuOpening = null;
            opening.cancel();
        }
        Dialog closing = menu;
        FrameLayout panel = menuPanel;
        GradientDrawable glass = menuGlass;
        menu = null;
        menuPanel = null;
        menuGlass = null;
        if (animate && ValueAnimator.areAnimatorsEnabled() && panel.isLaidOut()) {
            animateMenuClose(closing, panel, glass);
        } else {
            closing.dismiss();
        }
        if (sprite != null) sprite.scheduleDock();
        resetIdle();
    }

    private void animateMenuClose(Dialog dialog, FrameLayout panel, GradientDrawable glass) {
        finishMenuFade();
        fadingMenu = dialog;
        Window window = dialog.getWindow();
        if (Build.VERSION.SDK_INT >= 31) window.setBackgroundBlurRadius(0);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        panel.setBackground(glass);
        window.clearFlags(WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        window.getDecorView().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);

        float initialScale = panel.getScaleX();
        ValueAnimator closing = ValueAnimator.ofFloat(0f, 1f);
        closing.setDuration(MENU_CLOSE_MS);
        closing.setInterpolator(new DecelerateInterpolator());
        closing.addUpdateListener(animation -> {
            float progress = (float) animation.getAnimatedValue();
            float scale = initialScale * (1f - 0.78f * progress);
            panel.setScaleX(scale);
            panel.setScaleY(scale);
            panel.setAlpha(1f - progress);
        });
        closing.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (menuClosing != animation) return;
                menuClosing = null;
                fadingMenu = null;
                dialog.dismiss();
            }
        });
        menuClosing = closing;
        closing.start();
    }

    private TextView option(String label, Runnable action) {
        TextView button = new TextView(this) {
            @Override public CharSequence getAccessibilityClassName() {
                return Button.class.getName();
            }
        };
        button.setText(label);
        button.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        button.setSingleLine(true);
        button.setIncludeFontPadding(true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(4), dp(1), dp(4), dp(1));
        button.setTextColor(0xff392548);
        button.setFocusable(true);
        GradientDrawable face = new GradientDrawable();
        face.setColor(0xd9faf4ff);
        face.setCornerRadius(dp(5));
        face.setStroke(dp(1), 0xb3d8cae5);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x337e53aa), face, null));
        LinearLayout.LayoutParams item = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(34));
        item.setMargins(dp(6), dp(5), dp(6), dp(5));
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

    private void warmFavoriteApps() {
        String saved = prefs.getString(FavoriteAppsPage.FAVORITES, "");
        if (saved.isEmpty()) return;
        FavoriteAppsPage.Cache cache = favoriteCache;
        int size = dp(32);
        appLoader.submit(() -> cache.warm(getPackageManager(), saved.split(","), size));
    }

    private void toggleMenu() {
        if (menu != null) { dismissMenu(); return; }
        resetIdle();
        ViewFlipper pages = new ViewFlipper(this);
        FavoriteAppsPage favorites = new FavoriteAppsPage(this, prefs, appLoader, favoriteCache, this::dismissMenu);
        TextView pageNumber = new TextView(this);
        pageNumber.setTextSize(11);
        pageNumber.setSingleLine(true);
        pageNumber.setGravity(Gravity.CENTER);
        pageNumber.setTextColor(0xff59436d);
        FrameLayout panel = new FrameLayout(this) {
            private final int slop = ViewConfiguration.get(PetService.this).getScaledTouchSlop();
            private float downX, downY;
            private boolean swiping;

            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    float radius = getWidth() * MENU_CORNER_FRACTION;
                    float x = event.getX();
                    float y = event.getY();
                    float cornerX = Math.max(radius, Math.min(getWidth() - radius, x));
                    float cornerY = Math.max(radius, Math.min(getHeight() - radius, y));
                    if (Math.hypot(x - cornerX, y - cornerY) > radius) {
                        dismissMenu();
                        return true;
                    }
                }
                return super.dispatchTouchEvent(event);
            }

            @Override public boolean onInterceptTouchEvent(MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = event.getX();
                    downY = event.getY();
                    swiping = false;
                } else if (action == MotionEvent.ACTION_MOVE) {
                    float dx = Math.abs(event.getX() - downX);
                    float dy = Math.abs(event.getY() - downY);
                    swiping = dx > slop && dx > dy;
                }
                return swiping;
            }

            @Override public boolean onTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    if (Math.abs(dx) >= dp(24) && Math.abs(dx) > Math.abs(dy)) {
                        int direction = dx < 0 ? 1 : -1;
                        pages.setInAnimation(pageSlide(direction, 0));
                        pages.setOutAnimation(pageSlide(0, -direction));
                        pages.setDisplayedChild(pages.getDisplayedChild() + direction);
                        pageNumber.setText((pages.getDisplayedChild() + 1) + " / " + pages.getChildCount());
                    }
                    swiping = false;
                }
                return true;
            }
        };
        Rect area = workArea();
        int bubbleSize = Math.min(dp(300), Math.min(area.width(), area.height()) - dp(12));
        FrameLayout.LayoutParams pageArea = new FrameLayout.LayoutParams(
                Math.round(bubbleSize * 0.86f),
                Math.min(favorites.preferredHeight(), Math.max(1, bubbleSize - dp(52))), Gravity.CENTER);
        panel.addView(pages, pageArea);
        LinearLayout settings = new LinearLayout(this);
        settings.setOrientation(LinearLayout.VERTICAL);
        settings.setGravity(Gravity.CENTER_VERTICAL);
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
        LinearLayout shortcuts = new LinearLayout(this);
        shortcuts.setOrientation(LinearLayout.VERTICAL);
        shortcuts.setGravity(Gravity.CENTER_VERTICAL);
        pages.addView(shortcuts, new FrameLayout.LayoutParams(-1, -1));
        pages.addView(favorites, new FrameLayout.LayoutParams(-1, -1));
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
        recognitionLabel.setTextSize(13);
        recognitionLabel.setTextColor(0xff392548);
        recognizeAction.addView(recognitionLabel);
        pages.addView(settings, new FrameLayout.LayoutParams(-1, -1));

        pageNumber.setText("1 / " + pages.getChildCount());
        FrameLayout.LayoutParams footer = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        footer.bottomMargin = dp(12);
        panel.addView(pageNumber, footer);
        showGlassMenu(panel, area, bubbleSize);
    }

    private boolean isOverPet(float x, float y) {
        return sprite != null && x >= petParams.x && x < petParams.x + petParams.width
                && y >= petParams.y && y < petParams.y + petParams.height;
    }

    private void showGlassMenu(FrameLayout panel, Rect area, int size) {
        finishMenuFade();
        if (menuContext == null) {
            menuContext = Build.VERSION.SDK_INT >= 30
                    ? createDisplayContext(windows.getDefaultDisplay())
                            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                    : this;
        }
        Dialog dialog = new Dialog(menuContext, R.style.PetGlassMenu) {
            private final int[] panelLocation = new int[2];
            private boolean petTap, petTapMoved;
            private float petTapX, petTapY;

            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                int action = event.getActionMasked();
                float x = event.getRawX();
                float y = event.getRawY();
                if (action == MotionEvent.ACTION_DOWN) {
                    petTap = isOverPet(x, y) && sprite.isSecondTap(event.getDownTime(), x, y);
                    if (petTap) {
                        sprite.removeCallbacks(sprite.singleTap);
                        petTapX = x;
                        petTapY = y;
                        petTapMoved = false;
                        return true;
                    }
                    if (menuOpening != null && panel.isLaidOut()) {
                        panel.getLocationOnScreen(panelLocation);
                        if (x < panelLocation[0] || y < panelLocation[1]
                                || x >= panelLocation[0] + panel.getWidth() * panel.getScaleX()
                                || y >= panelLocation[1] + panel.getHeight() * panel.getScaleY()) {
                            dismissMenu();
                            return true;
                        }
                    }
                } else if (petTap) {
                    if (action == MotionEvent.ACTION_POINTER_DOWN || (sprite != null
                            && Math.hypot(x - petTapX, y - petTapY) >= sprite.touchSlop)) {
                        petTapMoved = true;
                    }
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        petTap = false;
                        if (sprite != null) sprite.cancelTap();
                        if (action == MotionEvent.ACTION_UP && !petTapMoved
                                && event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout()) {
                            openChatGPT();
                        }
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_OUTSIDE) {
                    // The pet handles its own tap even while the dialog is visible.
                    if (isOverPet(x, y)) return true;
                    menuOutsideDown = event.getDownTime();
                    dismissMenu();
                    return true;
                }
                return super.dispatchTouchEvent(event);
            }
        };
        dialog.setContentView(panel);
        Window window = dialog.getWindow();
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xc9fffaff, 0xb5ede3fa, 0xc1e5d6f5});
        glass.setStroke(dp(1), 0xd9ffffff);
        glass.setCornerRadius(size * MENU_CORNER_FRACTION);
        WindowManager.LayoutParams params = window.getAttributes();
        params.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        params.flags &= ~WindowManager.LayoutParams.FLAG_DIM_BEHIND;
        params.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        params.format = PixelFormat.TRANSLUCENT;
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.windowAnimations = 0;
        params.width = size;
        params.height = size;
        int endX = area.centerX() - size / 2;
        int endY = area.centerY() - size / 2;
        int startX = petParams.x + petParams.width / 2 - size / 2;
        int startY = petParams.y + Math.round(petParams.height * 0.36f) - size / 2;
        boolean animated = ValueAnimator.areAnimatorsEnabled();
        if (animated) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            panel.setBackground(glass);
            panel.setScaleX(0.20f);
            panel.setScaleY(0.20f);
            params.flags |= WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        } else {
            window.setBackgroundDrawable(glass);
            if (Build.VERSION.SDK_INT >= 31) window.setBackgroundBlurRadius(dp(26));
        }
        params.x = animated ? startX : endX;
        params.y = animated ? startY : endY;
        window.setAttributes(params);
        try {
            dialog.show();
        } catch (WindowManager.BadTokenException | SecurityException e) {
            return;
        }
        menu = dialog;
        menuPanel = panel;
        menuGlass = glass;
        if (!raisePetAboveMenu()) {
            dismissMenu(false);
            return;
        }
        if (!animated) return;

        // Keep the surface at its final size. Scaling the entire panel makes the glass
        // and its controls grow together, independently of window-manager relayouts.
        ValueAnimator opening = ValueAnimator.ofFloat(0f, 1f);
        opening.setDuration(MENU_OPEN_MS);
        opening.setInterpolator(new DecelerateInterpolator());
        opening.addUpdateListener(animation -> {
            float progress = (float) animation.getAnimatedValue();
            float scale = 0.20f + 0.80f * progress;
            panel.setScaleX(scale);
            panel.setScaleY(scale);
            params.x = startX + Math.round((endX - startX) * progress);
            params.y = startY + Math.round((endY - startY) * progress);
            window.setAttributes(params);
        });
        opening.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (menuOpening != animation || menu != dialog) return;
                menuOpening = null;
                params.flags &= ~WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
                window.setAttributes(params);
                panel.setBackground(null);
                window.setBackgroundDrawable(glass);
                if (Build.VERSION.SDK_INT >= 31) window.setBackgroundBlurRadius(dp(26));
            }
        });
        menuOpening = opening;
        panel.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                panel.getViewTreeObserver().removeOnPreDrawListener(this);
                panel.postOnAnimation(() -> {
                    if (menuOpening == opening && menu == dialog) opening.start();
                });
                return true;
            }
        });
    }

    private Animation pageSlide(float from, float to) {
        TranslateAnimation slide = new TranslateAnimation(
                Animation.RELATIVE_TO_SELF, from, Animation.RELATIVE_TO_SELF, to,
                Animation.RELATIVE_TO_SELF, 0, Animation.RELATIVE_TO_SELF, 0);
        slide.setDuration(PAGE_SLIDE_MS);
        slide.setInterpolator(new DecelerateInterpolator());
        return slide;
    }

    private void resize(int value) {
        zoom = value;
        int bottom = petParams.y + petParams.height;
        int center = petParams.x + petParams.width / 2;
        petParams.width = dp(PET_WIDTH_DP * zoom / 100f);
        petParams.height = dp(PET_HEIGHT_DP * zoom / 100f);
        positionPet(center - petParams.width / 2, bottom - petParams.height, workArea(), true);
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

    private void openCamera() {
        dismissMenu();
        try {
            startActivity(new Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException ignored) {
            Toast.makeText(this, "无法打开系统相机", Toast.LENGTH_SHORT).show();
        }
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
        dismissMenu(false);
        density = getResources().getDisplayMetrics().density;
        favoriteCache = new FavoriteAppsPage.Cache();
        warmFavoriteApps();
        if (sprite != null) {
            sprite.cancelDockAnimation();
            positionPet(petParams.x, petParams.y, workArea(), true);
            sprite.scheduleDock();
        }
    }

    @Override public void onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(settingsListener);
        appLoader.shutdownNow();
        dismissMenu(false);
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
        private final Path handClip = new Path();
        private final int touchSlop;
        private final int doubleTapSlop;
        private float touchX, touchY, firstTapX, firstTapY;
        private int pendingDockSide;
        private float lastHeldX, heldTilt;
        private boolean gestureActive, longPressHandled, reorderingWindow;
        private long firstTapAt = -1;
        private final Runnable singleTap = this::performClick;
        private long dockStartedAt;
        private final Runnable alignDockWindow = () -> {
            if (side == 0 || sprite != this) return;
            positionPet(petParams.x, petParams.y, workArea(), true);
            prefs.edit().putInt("x", petParams.x).putInt("y", petParams.y).apply();
            invalidate();
        };
        private final Runnable dockAfterDrop = () -> {
            if (pendingDockSide == 0 || gestureActive || dragging || sleeping || menu != null) return;
            Rect area = workArea();
            if (nearEdge(area) != pendingDockSide) {
                pendingDockSide = 0;
                return;
            }
            cancelTap();
            side = pendingDockSide;
            pendingDockSide = 0;
            if (ValueAnimator.areAnimatorsEnabled()) {
                dockStartedAt = SystemClock.uptimeMillis();
                postDelayed(alignDockWindow, DOCK_DASH_MS);
                invalidate();
            } else {
                alignDockWindow.run();
            }
        };

        private void scheduleDock() {
            removeCallbacks(dockAfterDrop);
            if (pendingDockSide != 0 && !gestureActive && !dragging && !sleeping && menu == null) {
                postDelayed(dockAfterDrop, DOCK_DELAY_MS);
            }
        }

        private void clearDockRequest() {
            pendingDockSide = 0;
            removeCallbacks(dockAfterDrop);
        }

        private void cancelDockAnimation() {
            dockStartedAt = 0;
            removeCallbacks(alignDockWindow);
        }

        private int nearEdge(Rect area) {
            int left = petParams.x - area.left;
            int right = area.right - petParams.x - petParams.width;
            if (Math.min(left, right) > dp(12)) return 0;
            return left <= right ? -1 : 1;
        }

        private void cancelTap() {
            firstTapAt = -1;
            removeCallbacks(singleTap);
        }

        private boolean isSecondTap(long downTime, float x, float y) {
            return firstTapAt >= 0 && downTime >= firstTapAt && downTime - firstTapAt <= DOUBLE_TAP_MS
                    && Math.hypot(x - firstTapX, y - firstTapY) <= doubleTapSlop;
        }

        private void handleTap(long eventTime, long downTime) {
            if (isSecondTap(downTime, touchX, touchY)) {
                cancelTap();
                openChatGPT();
            } else if (downTime == menuOutsideDown) {
                cancelTap();
            } else {
                firstTapAt = eventTime;
                firstTapX = touchX;
                firstTapY = touchY;
                postDelayed(singleTap, SINGLE_TAP_MS);
            }
        }

        @Override protected void onDetachedFromWindow() {
            if (!reorderingWindow) {
                removeCallbacks(longPress);
                clearDockRequest();
                cancelDockAnimation();
                cancelTap();
            }
            super.onDetachedFromWindow();
        }

        private final Runnable longPress = () -> {
            cancelTap();
            longPressHandled = true;
            performLongClick();
        };

        Sprite() {
            super(PetService.this);
            ViewConfiguration gestures = ViewConfiguration.get(PetService.this);
            touchSlop = gestures.getScaledTouchSlop();
            doubleTapSlop = Math.min(gestures.getScaledDoubleTapSlop(), dp(42));
            setClickable(true);
            setContentDescription("龙娘桌宠，单点菜单，双击 ChatGPT，长按相机");
            setOnLongClickListener(v -> { openCamera(); return true; });
        }

        private void drawPose(Canvas canvas, Bitmap pose, float height, float align, PoseMotion motion, long time) {
            float width = height * pose.getWidth() / pose.getHeight();
            float x = (getWidth() - width) * align;
            target.set(x, getHeight() - height, x + width, getHeight());
            if (motion == null) canvas.drawBitmap(pose, null, target, paint);
            else motion.draw(canvas, target, paint, time);
        }

        private void drawStanding(Canvas canvas, long time, boolean animated) {
            float age = (time % 4100) / 4100f;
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

        private float dockEase(long age, int start, int end) {
            float remaining = 1f - Math.max(0f, Math.min(1f, (age - start) / (float)(end - start)));
            return 1f - remaining * remaining * remaining;
        }

        private void drawDockAnimation(Canvas canvas, long age, long time) {
            float width = getWidth();
            float height = getHeight();
            if (age < DOCK_DASH_MS) {
                canvas.save();
                canvas.translate(side * width * 1.06f * dockEase(age, 0, 125), 0);
                paint.setAlpha(Math.round(255 * (1f - dockEase(age, 85, 130))));
                drawStanding(canvas, time, true);
                paint.setAlpha(255);
                canvas.restore();
            }

            canvas.save();
            if (side < 0) canvas.scale(-1, 1, width / 2f, height / 2f);
            if (age >= 60 && age < 285) {
                float windWidth = width * 0.76f;
                float windHeight = windWidth * wind.getHeight() / wind.getWidth();
                float x = width - windWidth - width * 0.10f
                        + width * (-0.36f + 0.42f * dockEase(age, 95, 280));
                float top = height * 0.39f;
                target.set(x, top, x + windWidth, top + windHeight);
                float opacity = 0.95f * dockEase(age, 60, 115)
                        - 0.15f * dockEase(age, 115, 180) - 0.80f * dockEase(age, 180, 285);
                paint.setAlpha(Math.round(255 * opacity));
                canvas.drawBitmap(wind, null, target, paint);
                paint.setAlpha(255);
            }

            float peekHeight = height * 0.82f;
            float peekWidth = peekHeight * peek.getWidth() / peek.getHeight();
            target.set(width - peekWidth, height - peekHeight, width, height);
            if (age >= 337) {
                float shift = peekHeight * (0.655f - 0.694f * dockEase(age, 337, 474)
                        + 0.052f * dockEase(age, 474, 530) - 0.013f * dockEase(age, 530, 585));
                canvas.save();
                canvas.translate(shift, 0);
                paint.setAlpha(Math.round(255 * dockEase(age, 337, 380)));
                canvas.drawBitmap(peek, null, target, paint);
                paint.setAlpha(255);
                canvas.restore();
            }
            drawDockHand(canvas, age, 245, 480, 0.474f);
            drawDockHand(canvas, age, 291, 510, 0.587f);
            canvas.restore();
        }

        private void drawDockHand(Canvas canvas, long age, int start, int fade, float centerY) {
            if (age < start || age >= 560) return;
            float width = target.width();
            float height = target.height();
            float x = target.left + 0.952f * width;
            float y = target.top + centerY * height;
            float shift = height * (0.070f - 0.079f * dockEase(age, start, start + 48)
                    + 0.009f * dockEase(age, start + 48, start + 78));
            canvas.save();
            canvas.translate(shift, 0);
            handClip.rewind();
            handClip.addOval(x - width * 0.054f, y - height * 0.036f,
                    x + width * 0.054f, y + height * 0.036f, Path.Direction.CW);
            canvas.clipPath(handClip);
            paint.setAlpha(Math.round(255 * dockEase(age, start, start + 27) * (1f - dockEase(age, fade, 560))));
            canvas.drawBitmap(peek, null, target, paint);
            paint.setAlpha(255);
            canvas.restore();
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
                long dockAge = time - dockStartedAt;
                if (animated && dockStartedAt > 0 && dockAge < DOCK_ANIMATION_MS) {
                    drawDockAnimation(canvas, dockAge, time);
                    postInvalidateOnAnimation();
                    return;
                }
                dockStartedAt = 0;
                canvas.save();
                if (side < 0) canvas.scale(-1, 1, getWidth() / 2f, getHeight() / 2f);
                drawPose(canvas, peek, getHeight() * 0.82f, 1f, animated ? peekMotion : null, time);
                canvas.restore();
            } else {
                long sinceTap = SystemClock.uptimeMillis() - tappedAt;
                if (tappedAt > 0 && sinceTap < 295) {
                    float squash = 1 - 0.095f * (float)Math.sin(sinceTap / 295f * Math.PI);
                    canvas.scale(1, squash, getWidth() / 2f, getHeight());
                }
                drawStanding(canvas, time, animated);
            }
            if (animated && isShown()) postInvalidateDelayed(65);
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    touchX = e.getRawX(); touchY = e.getRawY();
                    if (isSecondTap(e.getDownTime(), touchX, touchY)) removeCallbacks(singleTap);
                    else cancelTap();
                    removeCallbacks(dockAfterDrop);
                    gestureActive = true;
                    longPressHandled = false;
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                    resetIdle();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!gestureActive || longPressHandled) return true;
                    float dx = e.getRawX() - touchX;
                    float dy = e.getRawY() - touchY;
                    if (!dragging && Math.hypot(dx, dy) < touchSlop) return true;
                    cancelTap();
                    if (!dragging) {
                        clearDockRequest();
                        cancelDockAnimation();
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
                    if (!gestureActive) return true;
                    gestureActive = false;
                    removeCallbacks(longPress);
                    if (dragging) {
                        dragging = false;
                        petParams.flags &= ~WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
                        Rect area = workArea();
                        positionPet(petParams.x, petParams.y, area, true);
                        prefs.edit().putInt("x", petParams.x).putInt("y", petParams.y).apply();
                        pendingDockSide = nearEdge(area);
                        invalidate();
                    } else if (!longPressHandled) {
                        handleTap(e.getEventTime(), e.getDownTime());
                    }
                    scheduleDock();
                    resetIdle();
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    if (!gestureActive) return true;
                    gestureActive = false;
                    cancelTap();
                    removeCallbacks(longPress);
                    if (dragging) {
                        dragging = false;
                        petParams.flags &= ~WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
                        positionPet(petParams.x, petParams.y, workArea(), true);
                    }
                    scheduleDock();
                    resetIdle();
                    invalidate();
                    return true;
                default:
                    return true;
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            if (side != 0) {
                Rect area = workArea();
                cancelDockAnimation();
                pendingDockSide = side;
                int edgeX = side < 0 ? area.left : area.right - petParams.width;
                side = 0;
                positionPet(edgeX, petParams.y, area, true);
                prefs.edit().putInt("x", petParams.x).putInt("y", petParams.y).apply();
                tappedAt = SystemClock.uptimeMillis();
                dismissMenu();
                scheduleDock();
                invalidate();
                resetIdle();
                return true;
            }
            if (sleeping) sleeping = false;
            else tappedAt = SystemClock.uptimeMillis();
            toggleMenu();
            invalidate();
            resetIdle();
            return true;
        }
    }
}
