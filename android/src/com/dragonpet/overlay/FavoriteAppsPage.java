package com.dragonpet.overlay;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

final class FavoriteAppsPage extends LinearLayout {
    static final String FAVORITES = "favoriteApps";
    private static final int TEXT = 0xff392548;
    private static final int HEADER_HEIGHT = 38;
    private static final int TILE_HEIGHT = 54;

    private final SharedPreferences prefs;
    private final PackageManager packages;
    private final Runnable onLaunch;
    private final ExecutorService worker;
    private final Cache cache;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> icons = new LruCache<>(72);
    private final Set<String> pendingIcons = new HashSet<>();
    private volatile boolean attached;
    private Future<?> catalogTask;
    private final LinkedHashSet<String> selected = new LinkedHashSet<>();
    private final Map<String, App> byPackage = new LinkedHashMap<>();
    private final List<App> installed = new ArrayList<>();
    private final List<App> pinned = new ArrayList<>();
    private final GridView grid;
    private final ListView picker;
    private final TextView heading, empty;
    private final Button edit;
    private final AppsAdapter gridAdapter;
    private boolean loaded, editing;
    private View dropHighlight;
    private int dragX, dragY, scrollDirection;
    private final Runnable scrollDuringDrag = this::scrollDrag;

    FavoriteAppsPage(Context context, SharedPreferences prefs, ExecutorService worker, Cache cache, Runnable onLaunch) {
        super(context);
        this.prefs = prefs;
        this.onLaunch = onLaunch;
        this.worker = worker;
        this.cache = cache;
        packages = context.getPackageManager();
        String saved = prefs.getString(FAVORITES, "");
        if (!saved.isEmpty()) selected.addAll(Arrays.asList(saved.split(",")));
        for (String name : selected) {
            App app = cache.apps.get(name);
            if (app != null) byPackage.put(name, app);
        }
        setOrientation(VERTICAL);

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        addView(header, new LayoutParams(MATCH_PARENT, dp(HEADER_HEIGHT)));
        heading = text(13);
        header.addView(heading, new LayoutParams(0, MATCH_PARENT, 1));
        edit = new Button(context);
        edit.setAllCaps(false);
        edit.setTextColor(TEXT);
        edit.setTextSize(12);
        edit.setPadding(dp(8), 0, dp(8), 0);
        edit.setMinWidth(0);
        edit.setMinimumWidth(0);
        header.addView(edit, new LayoutParams(WRAP_CONTENT, MATCH_PARENT));
        edit.setOnClickListener(v -> {
            setEditing(!editing);
            if (editing) loadApps();
        });

        FrameLayout body = new FrameLayout(context);
        addView(body, new LayoutParams(MATCH_PARENT, 0, 1));
        grid = new GridView(context);
        grid.setNumColumns(3);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(4));
        grid.setVerticalSpacing(0);
        grid.setPadding(0, 0, 0, 0);
        gridAdapter = new AppsAdapter(pinned, true);
        grid.setAdapter(gridAdapter);
        grid.setOnItemClickListener((parent, view, position, id) -> launch(pinned.get(position)));
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (pinned.size() > 1) {
                view.startDragAndDrop(null, new View.DragShadowBuilder(view), pinned.get(position), 0);
            }
            return true;
        });
        grid.setOnDragListener((view, event) -> handleDrag(event));
        body.addView(grid, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        picker = new ListView(context);
        picker.setAdapter(new AppsAdapter(installed, false));
        picker.setDivider(null);
        picker.setOnItemClickListener((parent, view, position, id) -> {
            String packageName = installed.get(position).packageName();
            if (!selected.remove(packageName)) selected.add(packageName);
            saveOrder();
            ((AppItem) view).checked.setChecked(selected.contains(packageName));
        });
        body.addView(picker, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        empty = text(12);
        empty.setGravity(Gravity.CENTER);
        body.addView(empty, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        setEditing(false);
    }

    int preferredHeight() {
        return dp(HEADER_HEIGHT) + 3 * dp(TILE_HEIGHT);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        if (byPackage.size() != selected.size()) loadApps();
    }

    private void loadApps() {
        if (loaded || catalogTask != null) return;
        List<String> favorites = new ArrayList<>(selected);
        int iconSize = dp(32);
        catalogTask = worker.submit(() -> {
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            Map<String, App> result = new LinkedHashMap<>();
            for (ResolveInfo entry : packages.queryIntentActivities(launcher, 0)) {
                if (Thread.currentThread().isInterrupted()) return;
                if (entry.activityInfo == null || !entry.activityInfo.exported) continue;
                String packageName = entry.activityInfo.packageName;
                if (!result.containsKey(packageName)) result.put(packageName, new App(entry, packages));
            }

            // Prepare the first visible grid before asking it to lay out its cells.
            int warmed = 0;
            for (String packageName : favorites) {
                if (Thread.currentThread().isInterrupted()) return;
                App app = result.get(packageName);
                if (app == null) continue;
                cache.apps.put(packageName, app);
                if (cache.icons.get(packageName) == null) {
                    Bitmap image = renderIcon(packages, app, iconSize);
                    if (image != null) cache.icons.put(packageName, image);
                }
                if (++warmed == 9) break;
            }
            List<App> sorted = new ArrayList<>(result.values());
            Collator order = Collator.getInstance();
            sorted.sort((first, second) -> order.compare(first.label, second.label));
            main.post(() -> {
                if (!attached) return;
                for (String name : selected) {
                    if (!result.containsKey(name)) {
                        cache.apps.remove(name);
                        cache.icons.remove(name);
                    }
                }
                byPackage.clear();
                byPackage.putAll(result);
                installed.addAll(sorted);
                loaded = true;
                catalogTask = null;
                ((BaseAdapter) picker.getAdapter()).notifyDataSetChanged();
                setEditing(editing);
            });
        });
    }

    private static Bitmap renderIcon(PackageManager packages, App app, int size) {
        try {
            Drawable drawable = app.entry.loadIcon(packages);
            if (drawable == null) drawable = packages.getDefaultActivityIcon();
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, size, size);
            drawable.draw(new Canvas(bitmap));
            return bitmap;
        } catch (RuntimeException failure) {
            android.util.Log.w("FavoriteApps", "Could not draw app icon", failure);
            return null;
        }
    }

    private void bindIcon(App app, ImageView view) {
        String packageName = app.packageName();
        view.setTag(packageName);
        boolean favorite = selected.contains(packageName);
        Bitmap icon = favorite ? cache.icons.get(packageName) : null;
        if (icon == null) icon = icons.get(packageName);
        if (favorite && icon != null) cache.icons.put(packageName, icon);
        view.setImageBitmap(icon);
        if (icon != null || !pendingIcons.add(packageName)) return;
        int size = dp(32);
        worker.execute(() -> {
            if (!attached) return;
            Bitmap loadedIcon = renderIcon(packages, app, size);
            if (loadedIcon != null) (favorite ? cache.icons : icons).put(packageName, loadedIcon);
            main.post(() -> {
                if (!attached) return;
                pendingIcons.remove(packageName);
                if (loadedIcon == null) return;
                if (selected.contains(packageName)) cache.icons.put(packageName, loadedIcon);
                updateVisibleIcons(grid, packageName, loadedIcon);
                updateVisibleIcons(picker, packageName, loadedIcon);
            });
        });
    }

    private void updateVisibleIcons(ViewGroup list, String packageName, Bitmap bitmap) {
        for (int i = 0; i < list.getChildCount(); i++) {
            AppItem item = (AppItem) list.getChildAt(i);
            if (packageName.equals(item.icon.getTag())) item.icon.setImageBitmap(bitmap);
        }
    }

    private void setEditing(boolean enabled) {
        editing = enabled;
        heading.setText(editing ? "选择常用应用" : "常用应用");
        edit.setText(editing ? "完成" : "添加 / 管理");
        if (!editing) {
            pinned.clear();
            for (String packageName : selected) {
                App app = byPackage.get(packageName);
                if (app != null) pinned.add(app);
            }
            gridAdapter.notifyDataSetChanged();
        }
        picker.setVisibility(editing && !installed.isEmpty() ? VISIBLE : GONE);
        grid.setVisibility(!editing && !pinned.isEmpty() ? VISIBLE : GONE);
        boolean loading = !loaded && (editing || !selected.isEmpty());
        empty.setText(loading ? "正在加载应用…" : editing ? "没有可打开的应用" : "点「添加 / 管理」选择应用");
        empty.setVisibility((editing ? installed.isEmpty() : pinned.isEmpty()) ? VISIBLE : GONE);
    }

    private boolean handleDrag(DragEvent event) {
        if (!(event.getLocalState() instanceof App)) return false;
        switch (event.getAction()) {
            case DragEvent.ACTION_DRAG_STARTED:
                return !editing;
            case DragEvent.ACTION_DRAG_LOCATION:
                dragX = (int) event.getX();
                dragY = (int) event.getY();
                updateDropHighlight();
                int edge = Math.min(dp(24), grid.getHeight() / 4);
                int direction = dragY < edge ? -1 : dragY >= grid.getHeight() - edge ? 1 : 0;
                if (direction != scrollDirection) {
                    grid.removeCallbacks(scrollDuringDrag);
                    scrollDirection = direction;
                    if (scrollDirection != 0) grid.postOnAnimation(scrollDuringDrag);
                }
                return true;
            case DragEvent.ACTION_DROP:
                int target = grid.pointToPosition((int) event.getX(), (int) event.getY());
                finishDrag();
                return swapApps((App) event.getLocalState(), target);
            case DragEvent.ACTION_DRAG_EXITED:
            case DragEvent.ACTION_DRAG_ENDED:
                finishDrag();
                return true;
            default:
                return true;
        }
    }

    private void scrollDrag() {
        if (scrollDirection == 0 || !grid.canScrollVertically(scrollDirection)) return;
        grid.scrollListBy(scrollDirection * dp(5));
        updateDropHighlight();
        grid.postOnAnimation(scrollDuringDrag);
    }

    private void updateDropHighlight() {
        int position = grid.pointToPosition(dragX, dragY);
        View target = position >= 0 ? grid.getChildAt(position - grid.getFirstVisiblePosition()) : null;
        if (target == dropHighlight) return;
        clearDropHighlight();
        if (target != null) {
            GradientDrawable background = new GradientDrawable();
            background.setColor(0x507f57ac);
            background.setCornerRadius(dp(8));
            target.setBackground(background);
            dropHighlight = target;
        }
    }

    private void clearDropHighlight() {
        if (dropHighlight != null) {
            dropHighlight.setBackground(null);
            dropHighlight = null;
        }
    }

    private void finishDrag() {
        grid.removeCallbacks(scrollDuringDrag);
        scrollDirection = 0;
        clearDropHighlight();
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        if (catalogTask != null) {
            catalogTask.cancel(true);
            catalogTask = null;
        }
        main.removeCallbacksAndMessages(null);
        pendingIcons.clear();
        finishDrag();
        super.onDetachedFromWindow();
    }

    private boolean swapApps(App source, int target) {
        int original = pinned.indexOf(source);
        if (original < 0 || target < 0 || target >= pinned.size() || original == target) return false;
        List<String> order = new ArrayList<>(selected);
        int sourceOrder = order.indexOf(source.packageName());
        int targetOrder = order.indexOf(pinned.get(target).packageName());
        if (sourceOrder < 0 || targetOrder < 0) return false;
        Collections.swap(order, sourceOrder, targetOrder);
        Collections.swap(pinned, original, target);
        selected.clear();
        selected.addAll(order);
        saveOrder();
        gridAdapter.notifyDataSetChanged();
        return true;
    }

    private void saveOrder() {
        for (String name : selected) {
            App app = byPackage.get(name);
            if (app == null) continue;
            cache.apps.put(name, app);
            Bitmap image = icons.get(name);
            if (image != null) cache.icons.put(name, image);
        }
        prefs.edit().putString(FAVORITES, TextUtils.join(",", selected)).apply();
    }

    private void launch(App app) {
        Intent intent = Intent.makeMainActivity(new ComponentName(app.packageName(), app.entry.activityInfo.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            getContext().startActivity(intent);
            onLaunch.run();
        } catch (ActivityNotFoundException | SecurityException ignored) {
            Toast.makeText(getContext(), "无法打开 " + app.label, Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView text(int size) {
        TextView view = new TextView(getContext());
        view.setTextSize(size);
        view.setTextColor(TEXT);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    static final class Cache {
        final LruCache<String, App> apps = new LruCache<>(128);
        final LruCache<String, Bitmap> icons = new LruCache<>(96);

        void warm(PackageManager packages, String[] favorites, int size) {
            for (String name : favorites) {
                if (Thread.currentThread().isInterrupted()) return;
                Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setPackage(name);
                for (ResolveInfo entry : packages.queryIntentActivities(launcher, 0)) {
                    if (entry.activityInfo == null || !entry.activityInfo.exported) continue;
                    App app = new App(entry, packages);
                    apps.put(name, app);
                    Bitmap image = renderIcon(packages, app, size);
                    if (image != null) icons.put(name, image);
                    break;
                }
            }
        }
    }

    private static final class App {
        final ResolveInfo entry;
        final String label;

        App(ResolveInfo entry, PackageManager packages) {
            this.entry = entry;
            CharSequence name = entry.loadLabel(packages);
            label = TextUtils.isEmpty(name) ? packageName() : name.toString();
        }

        String packageName() { return entry.activityInfo.packageName; }
    }

    private final class AppsAdapter extends BaseAdapter {
        private final List<App> items;
        private final boolean tiled;

        AppsAdapter(List<App> items, boolean tiled) {
            this.items = items;
            this.tiled = tiled;
        }

        @Override public int getCount() { return items.size(); }
        @Override public App getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            AppItem item = recycled == null ? new AppItem(tiled) : (AppItem) recycled;
            App app = getItem(position);
            item.label.setText(app.label);
            bindIcon(app, item.icon);
            if (item.checked != null) item.checked.setChecked(selected.contains(app.packageName()));
            return item;
        }
    }

    private final class AppItem extends LinearLayout {
        final ImageView icon;
        final TextView label;
        final CheckBox checked;

        AppItem(boolean tiled) {
            super(FavoriteAppsPage.this.getContext());
            setOrientation(tiled ? VERTICAL : HORIZONTAL);
            setGravity(Gravity.CENTER);
            setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
            setLayoutParams(new android.widget.AbsListView.LayoutParams(MATCH_PARENT, dp(tiled ? TILE_HEIGHT : 43)));
            icon = new ImageView(getContext());
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int iconSize = dp(tiled ? 30 : 27);
            addView(icon, new LayoutParams(iconSize, iconSize));
            label = text(tiled ? 11 : 13);
            if (tiled) {
                label.setGravity(Gravity.CENTER);
                addView(label, new LayoutParams(MATCH_PARENT, dp(17)));
                checked = null;
            } else {
                LayoutParams name = new LayoutParams(0, MATCH_PARENT, 1);
                name.setMarginStart(dp(8));
                addView(label, name);
                checked = new CheckBox(getContext());
                checked.setClickable(false);
                checked.setFocusable(false);
                checked.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                addView(checked, new LayoutParams(WRAP_CONTENT, MATCH_PARENT));
            }
        }
    }
}
