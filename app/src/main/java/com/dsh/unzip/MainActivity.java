package com.dsh.unzip;

import android.app.Activity;
import android.app.Dialog;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int SCREEN_HOME = 0;
    private static final int SCREEN_BROWSE = 1;
    private static final int SCREEN_SETTINGS = 2;
    private static final int SCREEN_COMPRESS_SETUP = 3;
    private static final int SCREEN_ZIP_PREVIEW = 4;
    private static final int SCREEN_GALLERY = 5;
    private static final int SCREEN_PET = 6;
    private static final int SCREEN_ALBUMS = 7;
    private static final int SCREEN_ALBUM = 8;
    private static final int SCREEN_MUSIC = 9;
    private static final int SCREEN_PLAYER = 10;
    private static final int SCREEN_LYRICS = 11;

    private static final int PICK_NONE = 0;
    private static final int PICK_COMPRESS = 1;
    private static final int PICK_UNZIP = 2;
    private int pickMode = PICK_NONE;
    private static final int REQ_PICK_FILES = 101;
    private static final int REQ_PICK_ARCHIVE = 102;
    private static final int REQ_PICK_IMAGES = 103;
    private static final int REQ_PICK_PET = 105;
    private static final int REQ_PICK_AUDIO = 106;
    private static final int REQ_PICK_LRC = 107;
    private File pendingDir;
    private int pendingAction = 0;
    private boolean previewListOpen;
    private File previewFile;
    private boolean hasCustomBg;
    private int galleryMode;
    private File galleryTargetDir;
    private boolean pendingGallery;
    private android.util.LruCache<String, android.graphics.Bitmap> thumbCache;
    private int aboutTaps;
    private File clipFile;
    private boolean clipCut;
    private final java.util.LinkedHashSet<String> picked = new java.util.LinkedHashSet<>();

    private FrameLayout root;
    private FrameLayout content;
    private View scrim;
    private LinearLayout drawer;
    private boolean drawerOpen;
    private int screen = SCREEN_HOME;
    private File cwd;
    private String sortKey = "default";
    private boolean sortDesc = false;
    private boolean gateShown;

    private final List<File> items = new ArrayList<>();
    private final ArrayList<File> nav = new ArrayList<>();

    /** 自定义背景：图片居中裁切 + 半透明蒙层，深色模式压得更狠。 */
    private android.graphics.drawable.Drawable customBackground(boolean dark) {
        File f = new File(getFilesDir(), "bg.jpg");
        android.graphics.BitmapFactory.Options bounds =
                new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        int sample = 1;
        while (bounds.outWidth / sample > 1440 || bounds.outHeight / sample > 1440) {
            sample *= 2;
        }
        android.graphics.BitmapFactory.Options opts =
                new android.graphics.BitmapFactory.Options();
        opts.inSampleSize = sample;
        android.graphics.Bitmap bmp =
                android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        if (bmp == null) {
            return Kit.background(this);
        }
        android.graphics.drawable.Drawable bd = new Kit.CropDrawable(bmp);
        android.graphics.drawable.ColorDrawable scrim =
                new android.graphics.drawable.ColorDrawable(dark ? 0xB3000000 : 0x00000000);
        android.graphics.drawable.LayerDrawable layer =
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{bd, scrim});
        return layer;
    }

    private void applyPageBackground(View page) {
        page.setBackgroundColor(hasCustomBg ? 0x00000000 : Kit.PAGE_BG);
    }

    private int dp(float v) {
        return Kit.dp(this, v);
    }

    /** 按下去轻微变暗，抬手恢复，行和卡片通用。 */
    private View overlayFab(View page, View.OnClickListener click) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout fab = new FrameLayout(this);
        fab.setBackground(Kit.round(this, Kit.ACCENT, 100));
        fab.setElevation(dp(6));
        fab.addView(new Kit.IconView(this, Kit.IconView.PLUS, 0xFFFFFFFF, 0),
                new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        fab.setOnClickListener(click);
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(dp(54), dp(54),
                Gravity.BOTTOM | Gravity.END);
        flp.rightMargin = dp(20);
        flp.bottomMargin = dp(84);
        wrap.addView(fab, flp);
        return wrap;
    }

    /** 底部模块栏：相册 / 压缩 / 设置。 */
    private View selectionBar(final List<File> items, final Runnable refresh) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(Kit.NAV_BG);

        View line = new View(this);
        line.setBackgroundColor(Kit.SEPARATOR);
        wrap.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(8), dp(16), dp(8));

        boolean all = !items.isEmpty() && selection.size() == items.size();
        TextView allBtn = Kit.text(this, all ? "取消全选" : "全选", 15, Kit.ACCENT, Kit.MED);
        allBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
        allBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (selection.size() == items.size()) {
                    selection.clear();
                } else {
                    for (File f : items) {
                        selection.add(f.getAbsolutePath());
                    }
                }
                refresh.run();
            }
        });
        bar.addView(allBtn);

        TextView del = Kit.text(this, selection.isEmpty() ? "删除" : "删除 " + selection.size(),
                15, selection.isEmpty() ? Kit.TEXT_3 : Kit.RED, Kit.MED);
        del.setPadding(dp(16), dp(8), dp(8), dp(8));
        del.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (selection.isEmpty()) {
                    return;
                }
                formDialog("删除", "删除选中的 " + selection.size() + " 个文件？", null, "删除", true,
                        new Runnable() {
                            public void run() {
                                for (String p : selection) {
                                    File f = new File(p);
                                    if (MusicService.currentFile() != null
                                            && MusicService.currentFile().getAbsolutePath().equals(p)) {
                                        startService(new Intent(MainActivity.this, MusicService.class)
                                                .setAction(MusicService.ACTION_STOP));
                                    }
                                    f.delete();
                                }
                                selection.clear();
                                selecting = false;
                                refresh.run();
                            }
                        });
            }
        });
        bar.addView(del, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView cancel = Kit.text(this, "取消", 15, Kit.TEXT_2, Kit.MED);
        cancel.setPadding(dp(8), dp(8), dp(8), dp(8));
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                selecting = false;
                selection.clear();
                refresh.run();
            }
        });
        bar.addView(cancel);
        wrap.addView(bar);
        return wrap;
    }

    private View bottomTabs(int active) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Kit.NAV_BG);
        bar.setPadding(0, dp(6), 0, dp(6));
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View line = new View(this);
        line.setBackgroundColor(Kit.SEPARATOR);

        String[] labels = {"相册", "音乐", "压缩", "设置"};
        int[] icons = {Kit.IconView.GALLERY, Kit.IconView.MUSIC, Kit.IconView.ZIPPER, Kit.IconView.GEAR};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            boolean on = idx == active;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(0, dp(6), 0, dp(2));
            Kit.IconView icon = new Kit.IconView(this, icons[i],
                    on ? Kit.ACCENT : Kit.TEXT_3, 0);
            cell.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView label = Kit.text(this, labels[i], 10,
                    on ? Kit.ACCENT : Kit.TEXT_3, Kit.REG);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(3);
            cell.addView(label, lp);
            cell.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (idx == 0 && screen == SCREEN_ALBUMS
                            || idx == 1 && screen == SCREEN_MUSIC
                            || idx == 2 && screen == SCREEN_HOME
                            || idx == 3 && screen == SCREEN_SETTINGS) {
                        return;
                    }
                    long now = System.currentTimeMillis();
                    if (now - lastTabAt < 260) {
                        return;
                    }
                    lastTabAt = now;
                    selecting = false;
                    selection.clear();
                    if (idx == 0) {
                        showAlbums();
                    } else if (idx == 1) {
                        showMusic();
                    } else if (idx == 2) {
                        showHome();
                    } else {
                        showSettings();
                    }
                }
            });
            pressable(cell);
            bar.addView(cell, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        View mini = miniBar();
        if (mini != null) {
            wrap.addView(mini);
        }
        wrap.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));
        wrap.addView(bar);
        return wrap;
    }

    private void restoreScroll(final ScrollView sv, final String key) {
        final int y = prefs().getInt(key, 0);
        sv.post(new Runnable() {
            public void run() {
                sv.scrollTo(0, y);
            }
        });
        sv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            public void onScrollChange(View v, int sx, int sy, int osx, int osy) {
                if (Math.abs(sy - prefs().getInt(key, 0)) > 12) {
                    prefs().edit().putInt(key, sy).apply();
                }
            }
        });
    }

    private void pressable(final View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    view.animate().alpha(0.55f).setDuration(70).start();
                } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP
                        || e.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) {
                    view.animate().alpha(1f).setDuration(140).start();
                }
                return false;
            }
        });
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean darkMode = getSharedPreferences("prefs", MODE_PRIVATE)
                .getBoolean("dark", false);
        Kit.applyTheme(darkMode);

        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(Kit.BG_TOP));
        getWindow().setStatusBarColor(Kit.NAV_BG);
        getWindow().setNavigationBarColor(Kit.PAGE_BG);
        int flags = 0;
        if (!darkMode) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);

        root = new FrameLayout(this);
        hasCustomBg = new File(getFilesDir(), "bg.jpg").exists();
        if (hasCustomBg) {
            root.setBackground(customBackground(darkMode));
        } else {
            root.setBackground(Kit.background(this));
        }

        content = new FrameLayout(this) {
            @Override
            public void addView(View child) {
                super.addView(child);
                enter(child);
            }

            @Override
            public void addView(View child, ViewGroup.LayoutParams params) {
                super.addView(child, params);
                enter(child);
            }

            private void enter(View child) {
                child.setAlpha(0f);
                child.setTranslationY(dp(12));
                child.animate().alpha(1f).translationY(0f)
                        .setDuration(200)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
        };
        content.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(content);

        scrim = new View(this);
        scrim.setBackgroundColor(0x66000000);
        scrim.setAlpha(0f);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeDrawer();
            }
        });
        root.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        drawer = buildDrawer();
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                dp(302), ViewGroup.LayoutParams.MATCH_PARENT);
        drawer.setLayoutParams(dlp);
        root.addView(drawer);

        setContentView(root);

        thumbCache = new android.util.LruCache<String, android.graphics.Bitmap>(24 * 1024 * 1024) {
            @Override
            protected int sizeOf(String key, android.graphics.Bitmap value) {
                return value.getByteCount();
            }
        };
        sortKey = getSharedPreferences("prefs", MODE_PRIVATE).getString("sort_key", "default");
        sortDesc = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("sort_desc", false);

        boolean resumeSettings = getSharedPreferences("prefs", MODE_PRIVATE)
                .getBoolean("resume_settings", false);
        if (resumeSettings) {
            getSharedPreferences("prefs", MODE_PRIVATE).edit()
                    .putBoolean("resume_settings", false).apply();
        }
        if (hasPermission()) {
            if (resumeSettings) {
                showSettings();
            } else {
                showAlbums();
            }
        } else {
            showPermissionGate();
        }

        if (prefs().getBoolean("pet_on", false) && Settings.canDrawOverlays(this)) {
            startService(new Intent(this, PetService.class)
                    .setAction(PetService.ACTION_START));
        }

        handleIntent(getIntent());
        handlePetAction(getIntent());
        if (getIntent() != null && getIntent().getBooleanExtra("music_open", false)) {
            getIntent().removeExtra("music_open");
            showMusic();
        }
        return;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        handlePetAction(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (gateShown && hasPermission()) {
            gateShown = false;
            showHome();
        }
    }

    @Override
    public void onBackPressed() {
        if (drawerOpen) {
            closeDrawer();
            return;
        }
        if (screen == SCREEN_BROWSE) {
            goUp();
            return;
        }
        if (screen == SCREEN_GALLERY) {
            if (galleryMode == 1) {
                showSettings();
            } else if (cwd != null) {
                browse(cwd, false);
            } else {
                showHome();
            }
            return;
        }
        if (screen == SCREEN_LYRICS) {
            showPlayer();
            return;
        }
        if (screen == SCREEN_PLAYER) {
            showMusic();
            return;
        }
        if (screen == SCREEN_MUSIC) {
            showAlbums();
            return;
        }
        if (screen == SCREEN_ALBUM) {
            showAlbums();
            return;
        }
        if (screen == SCREEN_PET) {
            showSettings();
            return;
        }
        if (screen == SCREEN_SETTINGS || screen == SCREEN_HOME) {
            showAlbums();
            return;
        }
        super.onBackPressed();
    }

    // ---------------- 权限 ----------------

    private boolean hasPermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void showPermissionGate() {
        gateShown = true;
        screen = -1;
        content.removeAllViews();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        applyPageBackground(box);
        box.setPadding(dp(32), dp(60), dp(32), dp(40));

        Kit.IconView icon = new Kit.IconView(this, Kit.IconView.FOLDER, Kit.ACCENT, Kit.ACCENT_SOFT);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(72), dp(72));
        ilp.bottomMargin = dp(24);
        box.addView(icon, ilp);

        TextView title = Kit.text(this, "需要文件访问权限", 22, Kit.TEXT, Kit.MED);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView desc = Kit.text(this, "解压助手要读取你的文件才能浏览、压缩和解压。\n所有处理都在本机完成，不会上传。", 14, Kit.TEXT_2, Kit.REG);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(dp(6), 1f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(12);
        box.addView(desc, dlp);

        TextView btn = Kit.pill(this, "去授权", true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(180), dp(50));
        blp.topMargin = dp(28);
        box.addView(btn, blp);
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
            }
        });

        content.addView(box);
    }

    // ---------------- 首页 ----------------

    private void showHome() {
        screen = SCREEN_HOME;
        cwd = null;
        pickMode = PICK_NONE;
        picked.clear();
        nav.clear();
        content.removeAllViews();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        applyPageBackground(page);
        page.addView(yellowHeader("压缩", false, "我的文件夹"));

        migrateInbox();
        items.clear();
        items.addAll(libraryFiles());
        sortItems();
        page.addView(fileListView(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        page.addView(bottomTabs(2));
        content.addView(withFab(page, libraryDir()));
    }

    /** 黄色顶栏：菜单/返回 + 标题 + 搜索 + 更多。 */
    private View yellowHeader(String title, boolean back, String label) {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setBackgroundColor(Kit.NAV_BG);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), 0, dp(8), 0);
        head.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        LinearLayout leftBox = new LinearLayout(this);
        leftBox.setOrientation(LinearLayout.HORIZONTAL);
        leftBox.setGravity(Gravity.CENTER_VERTICAL);
        leftBox.setClickable(true);
        if (back) {
            leftBox.addView(new Kit.IconView(this, Kit.IconView.BACK, Kit.ACCENT, 0),
                    new LinearLayout.LayoutParams(dp(12), dp(20)));
            TextView left = Kit.text(this, "返回", 17, Kit.ACCENT, Kit.REG);
            left.setPadding(dp(4), 0, dp(10), 0);
            leftBox.addView(left);
            leftBox.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    goUpOrHome();
                }
            });
        } else {
            FrameLayout menu = new FrameLayout(this);
            menu.addView(new Kit.IconView(this, Kit.IconView.MENU, Kit.ACCENT, 0),
                    new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
            menu.setPadding(dp(8), 0, 0, 0);
            leftBox.addView(menu, new LinearLayout.LayoutParams(dp(44), dp(44)));
            leftBox.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    openDrawer();
                }
            });
        }
        bar.addView(leftBox, new LinearLayout.LayoutParams(dp(84),
                ViewGroup.LayoutParams.MATCH_PARENT));

        TextView t = Kit.text(this, "", 17, Kit.TEXT, Kit.MED);
        t.setGravity(Gravity.CENTER);
        bar.addView(t, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.HORIZONTAL);
        right.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        FrameLayout search = new FrameLayout(this);
        search.setClickable(true);
        search.addView(new Kit.IconView(this, Kit.IconView.SEARCH, Kit.ACCENT, 0),
                new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        search.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                toast("搜索下一版加");
            }
        });
        right.addView(search, new LinearLayout.LayoutParams(dp(36), dp(36)));
        FrameLayout more = new FrameLayout(this);
        more.setClickable(true);
        more.addView(new Kit.IconView(this, Kit.IconView.MORE, Kit.ACCENT, 0),
                new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        more.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showOverflowMenu(v);
            }
        });
        right.addView(more, new LinearLayout.LayoutParams(dp(36), dp(36)));
        bar.addView(right, new LinearLayout.LayoutParams(dp(84),
                ViewGroup.LayoutParams.MATCH_PARENT));

        // 大标题
        TextView big = Kit.text(this, title, 30, Kit.TEXT, Kit.BOLD);
        big.setLetterSpacing(-0.01f);
        big.setPadding(dp(16), dp(2), dp(16), dp(2));
        head.addView(big);

        if (label != null) {
            TextView l = Kit.text(this, label, 13, Kit.TEXT_2, Kit.REG);
            l.setPadding(dp(16), dp(4), dp(16), dp(10));
            head.addView(l);
        } else {
            head.addView(new View(this), new LinearLayout.LayoutParams(1, dp(10)));
        }

        head.addView(sortTabs());

        View line = new View(this);
        line.setBackgroundColor(Kit.SEPARATOR);
        head.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return head;
    }

    private View sortTabs() {
        String[] keys = {"default", "name", "date", "type", "size"};
        String[] labels = {"默认", "名称", "日期", "类型", "大小"};

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBackground(Kit.round(this, Kit.FILL, 9));
        box.setPadding(dp(2), dp(2), dp(2), dp(2));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        blp.leftMargin = dp(16);
        blp.rightMargin = dp(16);
        blp.topMargin = dp(2);
        blp.bottomMargin = dp(12);
        box.setLayoutParams(blp);

        for (int i = 0; i < keys.length; i++) {
            final String key = keys[i];
            final boolean on = sortKey.equals(key);
            String label = labels[i] + (on ? (sortDesc ? "↓" : "↑") : "");
            final TextView cell = Kit.text(this, label, 13, on ? Kit.TEXT : Kit.TEXT,
                    on ? Kit.MED : Kit.REG);
            cell.setGravity(Gravity.CENTER);
            cell.setSingleLine(true);
            if (on) {
                cell.setBackground(Kit.round(this, Kit.SURFACE, 7));
                cell.setElevation(dp(2));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(28), 1f);
            box.addView(cell, lp);
            cell.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (sortKey.equals(key)) {
                        sortDesc = !sortDesc;
                    } else {
                        sortKey = key;
                        sortDesc = "date".equals(key) || "size".equals(key);
                    }
                    prefs().edit().putString("sort_key", sortKey)
                            .putBoolean("sort_desc", sortDesc).apply();
                    refresh();
                }
            });
        }

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.HORIZONTAL);
        outer.addView(box, new LinearLayout.LayoutParams(0, dp(32), 1f) {{
            leftMargin = dp(16);
            rightMargin = dp(16);
        }});
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, 0, 0, dp(10));
        wrap.addView(outer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(32)));
        return wrap;
    }

    private View fileListView() {
        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setDividerHeight(0);
        lv.setSelector(new android.graphics.drawable.ColorDrawable(0x00000000));
        lv.setBackgroundColor(hasCustomBg ? 0x00000000 : Kit.SURFACE);
        lv.setAdapter(new FileAdapter());
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                handleItemClick(items.get(position));
            }
        });
        lv.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                showMenu(view, items.get(position));
                return true;
            }
        });
        return lv;
    }

    private void goUpOrHome() {
        goUp();
    }

    private void showOverflowMenu(View anchor) {
        LinearLayout box = menuBox();
        box.addView(action("导入文件", Kit.IconView.PLUS, false, new Runnable() {
            public void run() {
                pickIncoming(1);
            }
        }));
        popup(box, anchor);
    }

    /** 首页两个大操作卡片。 */
    /** 旧版本的「收件箱」目录：内容搬到库根，然后删掉。 */
    private void migrateInbox() {
        File old = new File(libraryDir(), "收件箱");
        if (!old.isDirectory()) {
            return;
        }
        File[] kids = old.listFiles();
        if (kids != null) {
            for (File k : kids) {
                File target = new File(libraryDir(), k.getName());
                int n = 1;
                while (target.exists()) {
                    target = new File(libraryDir(), k.getName() + "(" + (n++) + ")");
                }
                k.renameTo(target);
            }
        }
        old.delete();
    }

    private List<File> libraryFiles() {
        List<File> out = new ArrayList<>();
        File[] kids = libraryDir().listFiles();
        if (kids != null) {
            for (File f : kids) {
                if (!f.getName().startsWith(".")) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, new Comparator<File>() {
            public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) {
                    return a.isDirectory() ? -1 : 1;
                }
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        return out;
    }

    private View pickBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(10), dp(16), dp(10));
        bar.setBackgroundColor(Kit.NAV_BG);

        View top = new View(this);
        top.setBackgroundColor(Kit.SEPARATOR);

        String label = pickMode == PICK_COMPRESS
                ? (picked.isEmpty() ? "未选择文件" : "已选 " + picked.size() + " 项")
                : "选择一个压缩包";

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));
        wrap.addView(bar);

        bar.addView(Kit.text(this, label, 15, Kit.TEXT_2, Kit.REG),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView action = Kit.text(this, pickMode == PICK_COMPRESS ? "下一步" : "取消",
                15, 0xFFFFFFFF, Kit.MED);
        action.setGravity(Gravity.CENTER);
        action.setBackground(Kit.round(this, Kit.ACCENT, 8));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(88), dp(36));
        bar.addView(action, alp);
        action.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (pickMode == PICK_UNZIP) {
                    showHome();
                    return;
                }
                if (picked.isEmpty()) {
                    toast("先选几个文件");
                    return;
                }
                List<File> files = new ArrayList<>();
                for (String path : picked) {
                    files.add(new File(path));
                }
                showCompressSetup(files);
            }
        });
        return wrap;
    }

    private void pickIncoming(int action) {
        pendingAction = action;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        if (action == 2) {
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/zip", "application/x-zip-compressed",
                    "application/x-7z-compressed", "application/x-rar-compressed",
                    "application/gzip", "application/x-tar", "application/octet-stream"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
            startActivityForResult(i, REQ_PICK_ARCHIVE);
        } else {
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_PICK_FILES);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                uris.add(data.getClipData().getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }

        if (requestCode == REQ_PICK_IMAGES) {
            File dir = pendingDir != null ? pendingDir : libraryDir();
            int n = 0;
            for (Uri u : uris) {
                if (importUri(u, dir) != null) {
                    n++;
                }
            }
            pendingDir = null;
            toast("已导入 " + n + " 张图片");
            refresh();
            return;
        }

        File targetDir = pendingDir != null ? pendingDir : libraryDir();
        pendingDir = null;

        List<File> imported = new ArrayList<>();
        for (Uri u : uris) {
            File f = importUri(u, targetDir);
            if (f != null) {
                imported.add(f);
            }
        }
        if (imported.isEmpty()) {
            toast("导入失败");
            return;
        }
        if (requestCode == REQ_PICK_ARCHIVE) {
            File first = imported.get(0);
            if (isArchive(first.getName())) {
                showZipPreview(first);
            } else {
                toast("这不是压缩包");
                showHome();
            }
        } else if (requestCode == REQ_PICK_FILES) {
            if (pendingAction == 2) {
                showHome();
            } else {
                showCompressSetup(imported);
            }
        }
    }

    // ---------------- 播放器视觉辅助 ----------------

    static final int AM_PINK = 0xFFFA2D48;

    /** 从封面提取主色：忽略接近纯白/纯黑的像素，取中等饱和度里最有代表性的色相。 */
    private int dominantColor(android.graphics.Bitmap bmp) {
        if (bmp == null) {
            return 0xFF2A1B22;
        }
        int w = 24;
        int h = 24;
        android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(bmp, w, h, true);
        long r = 0, g = 0, b = 0;
        int n = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = small.getPixel(x, y);
                int rr = (c >> 16) & 0xFF;
                int gg = (c >> 8) & 0xFF;
                int bb = c & 0xFF;
                int max = Math.max(rr, Math.max(gg, bb));
                int min = Math.min(rr, Math.min(gg, bb));
                float sat = max == 0 ? 0 : (max - min) / (float) max;
                float lum = (rr + gg + bb) / 765f;
                if (lum > 0.88f || lum < 0.08f || sat < 0.12f) {
                    continue;
                }
                r += rr;
                g += gg;
                b += bb;
                n++;
            }
        }
        int col = n == 0 ? 0xFF2A1B22 : (0xFF000000 | ((int) (r / n) << 16)
                | ((int) (g / n) << 8) | (int) (b / n));
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(col, hsv);
        hsv[1] = Math.min(1f, Math.max(0.35f, hsv[1]));
        hsv[2] = Math.max(0.22f, Math.min(0.46f, hsv[2]));
        return android.graphics.Color.HSVToColor(hsv);
    }

    /** 从上往下：主色 → 近黑。 */
    private android.graphics.drawable.Drawable gradientOf(int color) {
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(color, hsv);
        hsv[1] = Math.max(0.55f, hsv[1]);
        hsv[2] = Math.max(0.42f, Math.min(0.62f, hsv[2] + 0.12f));
        int top = android.graphics.Color.HSVToColor(hsv);
        hsv[2] *= 0.45f;
        int mid = android.graphics.Color.HSVToColor(hsv);
        return new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, mid, 0xFF0A090B});
    }

    /** 液态玻璃：半透明白 + 细描边。 */
    private android.graphics.drawable.Drawable glass() {
        return Kit.roundStroke(this, 0x24FFFFFF, 22, 0x33FFFFFF, 0.5f);
    }

    private android.content.SharedPreferences favPrefs() {
        return getSharedPreferences("favs_audio", MODE_PRIVATE);
    }

    private boolean isFavSong(File f) {
        return favPrefs().getStringSet("set", new java.util.HashSet<String>())
                .contains(f.getAbsolutePath());
    }

    private void toggleFavSong(File f) {
        java.util.Set<String> set = new java.util.HashSet<>(
                favPrefs().getStringSet("set", new java.util.HashSet<String>()));
        if (!set.remove(f.getAbsolutePath())) {
            set.add(f.getAbsolutePath());
        }
        favPrefs().edit().putStringSet("set", set).apply();
    }

    private void haptic() {
        try {
            android.os.Vibrator v = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v != null) {
                v.vibrate(18);
            }
        } catch (Exception ignored) {
        }
    }

    // ---------------- 音乐元数据 / 歌词 / 模糊 ----------------

    private String[] metaOf(File f) {
        String title = f.getName();
        String artist = "";
        String album = "";
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            String t = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE);
            String a = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST);
            String al = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM);
            if (t != null && !t.trim().isEmpty()) {
                title = t;
            }
            if (a != null) {
                artist = a;
            }
            if (al != null) {
                album = al;
            }
        } catch (Exception ignored) {
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
        return new String[]{title, artist, album};
    }

    private static class LyricLine {
        long time;
        String text;
    }

    private List<LyricLine> loadLyrics(File audio) {
        List<LyricLine> out = new ArrayList<>();
        String name = audio.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        File lrc = new File(audio.getParentFile(), base + ".lrc");
        if (!lrc.isFile()) {
            lrc = new File(audio.getParentFile(), base + ".LRC");
        }
        if (!lrc.isFile()) {
            return out;
        }
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(lrc), "UTF-8"));
            String line;
            long offset = 0;
            java.util.regex.Pattern time = java.util.regex.Pattern.compile("\\[(\\d{1,2}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");
            while ((line = br.readLine()) != null) {
                if (line.startsWith("\uFEFF")) {
                    line = line.substring(1);
                }
                if (line.startsWith("[offset:")) {
                    try {
                        offset = Long.parseLong(line.replaceAll("[^0-9-]", ""));
                    } catch (Exception ignored) {
                    }
                    continue;
                }
                java.util.regex.Matcher m = time.matcher(line);
                List<Long> times = new ArrayList<>();
                int lastEnd = 0;
                while (m.find()) {
                    long mm = Long.parseLong(m.group(1));
                    long ss = Long.parseLong(m.group(2));
                    long frac = m.group(3) == null ? 0 : Long.parseLong((m.group(3) + "00").substring(0, 3));
                    times.add(mm * 60000 + ss * 1000 + frac);
                    lastEnd = m.end();
                }
                if (times.isEmpty()) {
                    continue;
                }
                String text = line.substring(lastEnd).trim();
                if (text.isEmpty()) {
                    continue;
                }
                for (long t : times) {
                    LyricLine l = new LyricLine();
                    l.time = t + offset;
                    l.text = text;
                    out.add(l);
                }
            }
            br.close();
        } catch (Exception ignored) {
        }
        Collections.sort(out, new Comparator<LyricLine>() {
            public int compare(LyricLine a, LyricLine b) {
                return Long.compare(a.time, b.time);
            }
        });
        return out;
    }

    /** 封面做背景：缩小、模糊、放大，API 31+ 用 RenderEffect。 */
    private android.graphics.Bitmap blurOf(android.graphics.Bitmap src) {
        if (src == null) {
            return null;
        }
        int w = Math.max(1, src.getWidth() / 12);
        int h = Math.max(1, src.getHeight() / 12);
        android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(src, w, h, true);
        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(w, h,
                android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        android.graphics.Paint paint = new android.graphics.Paint(
                android.graphics.Paint.FILTER_BITMAP_FLAG);
        c.drawBitmap(small, 0, 0, paint);
        return android.graphics.Bitmap.createScaledBitmap(out,
                Math.max(1, src.getWidth() / 2), Math.max(1, src.getHeight() / 2), true);
    }

    private String fmtSec(int ms) {
        int s = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    // ---------------- 音乐 ----------------


    private File musicDir() {
        File d = new File(libraryDir(), "音乐");
        d.mkdirs();
        return d;
    }

    private File pendingLyricAudio;

    private boolean isAudioName(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(".mp3") || n.endsWith(".flac") || n.endsWith(".wav")
                || n.endsWith(".m4a") || n.endsWith(".aac") || n.endsWith(".ogg")
                || n.endsWith(".opus") || n.endsWith(".ape") || n.endsWith(".wma");
    }

    private List<File> audioFiles() {
        List<File> out = new ArrayList<>();
        ArrayList<File> stack = new ArrayList<>();
        stack.add(libraryDir());
        while (!stack.isEmpty() && out.size() < 800) {
            File d = stack.remove(stack.size() - 1);
            File[] kids = d.listFiles();
            if (kids == null) {
                continue;
            }
            for (File f : kids) {
                if (f.isDirectory()) {
                    stack.add(f);
                } else if (isAudioName(f.getName())) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return out;
    }

    private void showMusic() {
        screen = SCREEN_MUSIC;
        selecting = false;
        selection.clear();
        content.removeAllViews();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        applyPageBackground(page);
        musicTracks = audioFiles();
        final List<File> tracks = musicTracks;
        page.addView(topBar("音乐", tracks.size() + " 首", false, false));

        if (tracks.isEmpty()) {
            TextView empty = Kit.text(this, "还没有音乐\n点右下角 + 导入音频文件，或解压音乐压缩包", 14, Kit.TEXT_2, Kit.REG);
            empty.setGravity(Gravity.CENTER);
            page.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            ListView lv = new ListView(this);
            lv.setDivider(null);
            lv.setDividerHeight(0);
            lv.setBackgroundColor(hasCustomBg ? 0x00000000 : Kit.SURFACE);
            musicAdapter = new MusicAdapter(tracks);
            lv.setAdapter(musicAdapter);
            lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                    if (selecting) {
                        toggleSelect(tracks.get(position));
                        if (musicAdapter != null) {
                            musicAdapter.notifyDataSetChanged();
                        }
                    } else {
                        playTrack(tracks, position);
                    }
                }
            });
            lv.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
                public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                    if (!selecting) {
                        selecting = true;
                        selection.clear();
                    }
                    toggleSelect(tracks.get(position));
                    if (musicAdapter != null) {
                        musicAdapter.notifyDataSetChanged();
                    }
                    updateMusicBottom();
                    return true;
                }
            });
            page.addView(lv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        musicPageRef = page;
        musicBottomRef = null;
        updateMusicBottom();
        content.addView(overlayFab(page, new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("audio/*");
                startActivityForResult(i, REQ_PICK_AUDIO);
            }
        }));
    }

    private class MusicAdapter extends BaseAdapter {
        private final List<File> data;

        MusicAdapter(List<File> data) {
            this.data = data;
        }

        public int getCount() {
            return data.size();
        }

        public Object getItem(int p) {
            return data.get(p);
        }

        public long getItemId(int p) {
            return p;
        }

        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout cell;
            if (convertView instanceof LinearLayout) {
                cell = (LinearLayout) convertView;
            } else {
                cell = new LinearLayout(MainActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), dp(10), dp(14), dp(10));
                row.setTag("row");
                cell.addView(row);
                View sep = new View(MainActivity.this);
                sep.setBackgroundColor(Kit.SEPARATOR);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
                slp.leftMargin = dp(66);
                cell.addView(sep, slp);
            }
            LinearLayout row = (LinearLayout) cell.findViewWithTag("row");
            row.removeAllViews();
            File f = data.get(position);

            Kit.IconView icon = new Kit.IconView(MainActivity.this,
                    Kit.IconView.MUSIC, Kit.ACCENT, (Kit.ACCENT & 0x00FFFFFF) | 0x22000000);
            row.addView(icon, new LinearLayout.LayoutParams(dp(38), dp(38)));

            LinearLayout texts = new LinearLayout(MainActivity.this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(12);
            row.addView(texts, tlp);

            String name = f.getName();
            TextView title = Kit.text(MainActivity.this, name, 16, Kit.TEXT, Kit.REG);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            texts.addView(title);

            String ext = name.contains(".")
                    ? name.substring(name.lastIndexOf('.') + 1).toUpperCase(Locale.US) : "";
            TextView meta = Kit.text(MainActivity.this,
                    ext + " · " + Kit.size(f.length()), 12, Kit.TEXT_2, Kit.REG);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = dp(2);
            texts.addView(meta, mlp);

            TextView check = Kit.text(MainActivity.this, "✓", 12, 0xFFFFFFFF, Kit.MED);
            check.setGravity(Gravity.CENTER);
            check.setTag("check");
            check.setBackground(Kit.round(MainActivity.this, Kit.ACCENT, 100));
            row.addView(check, new LinearLayout.LayoutParams(dp(20), dp(20)));
            boolean on = selecting && selection.contains(f.getAbsolutePath());
            check.setVisibility(on ? View.VISIBLE : View.GONE);
            row.setAlpha(on ? 0.6f : 1f);
            return cell;
        }
    }

    private void showTrackMenu(final File track) {
        showChoiceSheet(track.getName(), new String[]{"删除这首歌", "查看音频参数"},
                new String[]{"从 App 里删掉这个文件", "打开播放页看采样率、位深"}, -1,
                new OnChoice() {
                    public void onPick(int index) {
                        if (index == 0) {
                            confirmDeleteTrack(track);
                        } else {
                            List<File> list = audioFiles();
                            int i = list.indexOf(track);
                            if (i >= 0) {
                                playTrack(list, i);
                            }
                        }
                    }
                });
    }

    private void confirmDeleteTrack(final File track) {
        formDialog("删除", "确定从 App 里删除「" + track.getName() + "」吗？", null, "删除", true,
                new Runnable() {
                    public void run() {
                        File cur = MusicService.currentFile();
                        if (cur != null && cur.getAbsolutePath().equals(track.getAbsolutePath())) {
                            startService(new Intent(MainActivity.this, MusicService.class)
                                    .setAction(MusicService.ACTION_STOP));
                            stopService(new Intent(MainActivity.this, MusicService.class));
                        }
                        if (track.delete()) {
                            toast("已删除");
                        } else {
                            toast("删除失败");
                        }
                        showMusic();
                    }
                });
    }

    private void playTrack(List<File> tracks, int index) {
        File target = tracks.get(index);
        File cur = MusicService.currentFile();
        if (cur != null && cur.getAbsolutePath().equals(target.getAbsolutePath())) {
            showPlayer();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 204);
        }
        String[] paths = new String[tracks.size()];
        for (int i = 0; i < tracks.size(); i++) {
            paths[i] = tracks.get(i).getAbsolutePath();
        }
        Intent i = new Intent(this, MusicService.class);
        i.setAction(MusicService.ACTION_SET);
        i.putExtra(MusicService.EXTRA_PATHS, paths);
        i.putExtra(MusicService.EXTRA_INDEX, index);
        startService(i);
        if (screen != SCREEN_PLAYER) {
            ui.postDelayed(new Runnable() {
                public void run() {
                    showPlayer();
                }
            }, 250);
        }
    }

    private SeekBar playerSeek;
    private final Runnable playerTick = new Runnable() {
        public void run() {
            if (screen != SCREEN_PLAYER) {
                return;
            }
            File cur = MusicService.currentFile();
            if (cur != null && (playerFile == null
                    || !playerFile.getAbsolutePath().equals(cur.getAbsolutePath()))) {
                bindEngine();
            }
            int dur = MusicService.duration();
            int pos = MusicService.position();
            updateProgress(pos, dur);
            if (playerMode == 1) {
                updateLyrics(pos, false);
            }
            ui.postDelayed(this, playerMode == 1 ? 120 : 500);
        }
    };

    private String fmtTime(int ms) {
        int s = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private File playerFile;
    private int playerMode;
    private int playerColor = 0xFF2A1B22;
    private View pagePlayer, pageLyrics, pageQueue;
    private View playerBg;
    private FrameLayout playerHost;
    private ImageView npCover, lpCover, qpCover;
    private TextView npTitle, npArtist, lpTitle, lpArtist, qpTitle, qpArtist;
    private TextView npFav, lpFav, qpFav;
    private TextView npPos, npRemain, lpPos, lpRemain, qpPos, qpRemain;
    private View playerPlayPlay;
    private View playerPlayPause;
    private LinearLayout lyricList;
    private ScrollView lyricScroll;
    private LinearLayout queueList;
    private TextView qpShuffle, qpRepeat;
    private List<LyricLine> lyricsCache;
    private int lyricCurrentIndex = -1;

    private void showPlayer() {
        screen = SCREEN_PLAYER;
        ui.removeCallbacks(playerTick);
        content.removeAllViews();
        playerFile = null;
        playerMode = 0;
        lyricCurrentIndex = -1;

        FrameLayout root = new FrameLayout(this);
        playerBg = new View(this);
        playerBg.setBackground(gradientOf(playerColor));
        root.addView(playerBg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        playerHost = new FrameLayout(this);
        root.addView(playerHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pagePlayer = buildNowPlaying();
        pageLyrics = buildLyricsView();
        pageQueue = buildQueueView();
        playerHost.addView(pageLyrics);
        playerHost.addView(pageQueue);
        playerHost.addView(pagePlayer);
        pageLyrics.setVisibility(View.GONE);
        pageQueue.setVisibility(View.GONE);

        content.addView(root);
        root.setTranslationY(dp(80));
        root.animate().translationY(0f).setDuration(320)
                .setInterpolator(new DecelerateInterpolator()).start();

        bindEngine();
        ui.post(playerTick);
    }

    private View buildNowPlaying() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(20), dp(52), dp(20), dp(20));

        npCover = new ImageView(this);
        npCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        npCover.setElevation(dp(8));
        npCover.setOnTouchListener(new View.OnTouchListener() {
            float downY;

            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    downY = e.getY();
                    return false;
                }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                    if (e.getY() - downY > dp(90)) {
                        onBackPressed();
                        return true;
                    }
                }
                return false;
            }
        });
        npCover.setBackground(Kit.round(this, 0x33000000, 18));
        npCover.setElevation(dp(6));
        int coverSize = Math.min(
                getResources().getDisplayMetrics().widthPixels - dp(40), dp(420));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(coverSize, coverSize);
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        p.addView(npCover, clp);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trlp.topMargin = dp(24);
        p.addView(titleRow, trlp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        titleRow.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        npTitle = Kit.text(this, "", 22, 0xFFFFFFFF, Kit.MED);
        npTitle.setSingleLine(true);
        npTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(npTitle);
        npArtist = Kit.text(this, "", 16, 0x99FFFFFF, Kit.REG);
        npArtist.setSingleLine(true);
        npArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(npArtist);

        npFav = starButton();
        titleRow.addView(npFav, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView dots = dotsButton();
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(38), dp(38));
        dlp.leftMargin = dp(8);
        titleRow.addView(dots, dlp);

        npFav.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (playerFile != null) {
                    toggleFavSong(playerFile);
                    bindFav();
                    haptic();
                }
            }
        });
        dots.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showSongMenu();
            }
        });

        playerSeek = progressBar();
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(14);
        p.addView(playerSeek, slp);

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        npPos = Kit.text(this, "0:00", 11, 0x99FFFFFF, Kit.REG);
        npRemain = Kit.text(this, "-0:00", 11, 0x99FFFFFF, Kit.REG);
        times.addView(npPos, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        npRemain.setGravity(Gravity.END);
        times.addView(npRemain, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        p.addView(times);

        p.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));
        p.addView(transportRow());
        p.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 0.4f));
        p.addView(bottomIcons(0));
        return p;
    }

    private View buildLyricsView() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(20), dp(40), dp(20), dp(20));

        p.addView(compactHeader(1));
        lyricScroll = new ScrollView(this);
        lyricScroll.setClipToPadding(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(14);
        p.addView(lyricScroll, slp);
        lyricList = new LinearLayout(this);
        lyricList.setOrientation(LinearLayout.VERTICAL);
        lyricList.setPadding(0, dp(60), 0, dp(240));
        lyricScroll.addView(lyricList);

        p.addView(progressBlock(1));
        p.addView(transportRow());
        p.addView(bottomIcons(1));
        return p;
    }

    private View buildQueueView() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(20), dp(40), dp(20), dp(20));

        p.addView(compactHeader(2));
        p.addView(queueButtons());

        TextView up = Kit.text(this, "继续播放", 17, 0xFFFFFFFF, Kit.BOLD);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = dp(18);
        p.addView(up, ulp);
        TextView from = Kit.text(this, "来自当前专辑", 12, 0x66FFFFFF, Kit.REG);
        p.addView(from);

        ScrollView qs = new ScrollView(this);
        p.addView(qs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        queueList = new LinearLayout(this);
        queueList.setOrientation(LinearLayout.VERTICAL);
        queueList.setPadding(0, dp(8), 0, dp(8));
        qs.addView(queueList);

        p.addView(progressBlock(2));
        p.addView(transportRow());
        p.addView(bottomIcons(2));
        return p;
    }

    private View compactHeader(int which) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(Kit.round(this, 0x33000000, 6));
        row.addView(cover, new LinearLayout.LayoutParams(dp(44), dp(44)));
        if (which == 1) {
            lpCover = cover;
        } else {
            qpCover = cover;
        }

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(12);
        row.addView(texts, tlp);
        TextView title = Kit.text(this, "", 15, 0xFFFFFFFF, Kit.MED);
        title.setSingleLine(true);
        texts.addView(title);
        TextView artist = Kit.text(this, "", 12, 0x8CFFFFFF, Kit.REG);
        artist.setSingleLine(true);
        texts.addView(artist);
        if (which == 1) {
            lpTitle = title;
            lpArtist = artist;
        } else {
            qpTitle = title;
            qpArtist = artist;
        }

        TextView fav = starButton();
        row.addView(fav, new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView dots = dotsButton();
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(36), dp(36));
        dlp.leftMargin = dp(6);
        row.addView(dots, dlp);
        if (which == 1) {
            lpFav = fav;
        } else {
            qpFav = fav;
        }
        View.OnClickListener favClick = new View.OnClickListener() {
            public void onClick(View v) {
                if (playerFile != null) {
                    toggleFavSong(playerFile);
                    bindFav();
                    haptic();
                }
            }
        };
        fav.setOnClickListener(favClick);
        dots.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showSongMenu();
            }
        });
        return row;
    }

    private TextView starButton() {
        TextView t = Kit.text(this, "☆", 22, 0xB3FFFFFF, Kit.REG);
        t.setGravity(Gravity.CENTER);
        t.setBackground(glass());
        return t;
    }

    private TextView dotsButton() {
        TextView t = Kit.text(this, "⋯", 20, 0xFFFFFFFF, Kit.MED);
        t.setGravity(Gravity.CENTER);
        t.setBackground(glass());
        return t;
    }

    private SeekBar progressBar() {
        SeekBar sb = new SeekBar(this);
        if (Build.VERSION.SDK_INT >= 21) {
            sb.setProgressTintList(android.content.res.ColorStateList.valueOf(AM_PINK));
            sb.setProgressBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(0x33FFFFFF));
            sb.setThumbTintList(android.content.res.ColorStateList.valueOf(AM_PINK));
        }
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
            }

            public void onStartTrackingTouch(SeekBar bar) {
                bar.animate().scaleY(1.6f).setDuration(120).start();
            }

            public void onStopTrackingTouch(SeekBar bar) {
                bar.animate().scaleY(1f).setDuration(120).start();
                Intent i = new Intent(MainActivity.this, MusicService.class);
                i.setAction(MusicService.ACTION_SEEK);
                i.putExtra(MusicService.EXTRA_MS, bar.getProgress());
                startService(i);
            }
        });
        return sb;
    }

    private View progressBlock(int which) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(10);
        box.setLayoutParams(blp);

        SeekBar sb = progressBar();
        box.addView(sb);

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        TextView pos = Kit.text(this, "0:00", 11, 0x99FFFFFF, Kit.REG);
        TextView rem = Kit.text(this, "-0:00", 11, 0x99FFFFFF, Kit.REG);
        times.addView(pos, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rem.setGravity(Gravity.END);
        times.addView(rem, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(times);

        if (which == 0) {
            playerSeek = sb;
        } else if (which == 1) {
            lpPos = pos;
            lpRemain = rem;
        } else {
            qpPos = pos;
            qpRemain = rem;
        }
        return box;
    }

    private View transportRow() {
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctlp.topMargin = dp(14);

        Kit.IconView prev = new Kit.IconView(this, Kit.IconView.PREV, 0xFFFFFFFF, 0);
        playerPlayPlay = new Kit.IconView(this, Kit.IconView.PLAY, 0xFFFFFFFF, 0);
        playerPlayPause = new Kit.IconView(this, Kit.IconView.PAUSE, 0xFFFFFFFF, 0);
        FrameLayout playBox = new FrameLayout(this);
        playBox.addView(playerPlayPlay, new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER));
        playBox.addView(playerPlayPause, new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER));
        playerPlayPause.setVisibility(MusicService.isPlaying() ? View.VISIBLE : View.GONE);
        playerPlayPlay.setVisibility(MusicService.isPlaying() ? View.GONE : View.VISIBLE);
        playBox.setClickable(true);
        playBox.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, MusicService.class)
                        .setAction(MusicService.ACTION_TOGGLE));
                haptic();
            }
        });
        Kit.IconView next = new Kit.IconView(this, Kit.IconView.NEXT, 0xFFFFFFFF, 0);

        controls.addView(prev, new LinearLayout.LayoutParams(dp(64), dp(60)));
        LinearLayout.LayoutParams mid = new LinearLayout.LayoutParams(dp(64), dp(60));
        mid.leftMargin = dp(20);
        mid.rightMargin = dp(20);
        controls.addView(playBox, mid);
        controls.addView(next, new LinearLayout.LayoutParams(dp(64), dp(60)));

        prev.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, MusicService.class)
                        .setAction(MusicService.ACTION_PREV));
                haptic();
            }
        });
        next.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, MusicService.class)
                        .setAction(MusicService.ACTION_NEXT));
                haptic();
            }
        });
        return controls;
    }

    private View bottomIcons(int active) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(18);

        Kit.IconView lyrics = new Kit.IconView(this, Kit.IconView.BUBBLE,
                active == 1 ? AM_PINK : 0x8CFFFFFF, 0);
        Kit.IconView air = new Kit.IconView(this, Kit.IconView.AIRPLAY, 0x8CFFFFFF, 0);
        Kit.IconView queue = new Kit.IconView(this, Kit.IconView.LIST,
                active == 2 ? AM_PINK : 0x8CFFFFFF, 0);
        for (Kit.IconView t : new Kit.IconView[]{lyrics, air, queue}) {
            row.addView(t, new LinearLayout.LayoutParams(0, dp(40), 1f));
        }
        lyrics.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                switchMode(1);
            }
        });
        queue.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                switchMode(2);
            }
        });
        air.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                toast("投送需要系统支持，暂未接入");
            }
        });
        return row;
    }

    /** 封面在“大图 ↔ 左上角小图”之间飞行，反向可逆。 */
    private void flyCover(boolean toSmall) {
        if (npCover == null || playerHost == null || npCover.getDrawable() == null) {
            return;
        }
        final int hostW = playerHost.getWidth();
        if (hostW <= 0) {
            return;
        }
        final int size = dp(300);
        final int small = dp(44);
        final ImageView fly = new ImageView(this);
        fly.setImageDrawable(npCover.getDrawable());
        fly.setScaleType(ImageView.ScaleType.CENTER_CROP);
        fly.setBackground(npCover.getBackground());
        final int x0 = (hostW - size) / 2;
        final int y0 = dp(52);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.leftMargin = x0;
        lp.topMargin = y0;
        playerHost.addView(fly, lp);
        fly.setPivotX(0f);
        fly.setPivotY(0f);
        final float scale = small / (float) size;
        final float tx = dp(22) - x0;
        final float ty = dp(40) - y0;

        if (toSmall) {
            npCover.setVisibility(View.INVISIBLE);
            if (lpCover != null) {
                lpCover.setVisibility(View.INVISIBLE);
            }
            fly.animate().scaleX(scale).scaleY(scale).translationX(tx).translationY(ty)
                    .setDuration(320).setInterpolator(new DecelerateInterpolator())
                    .withEndAction(new Runnable() {
                        public void run() {
                            playerHost.removeView(fly);
                            if (lpCover != null) {
                                lpCover.setVisibility(View.VISIBLE);
                            }
                        }
                    }).start();
        } else {
            fly.setScaleX(scale);
            fly.setScaleY(scale);
            fly.setTranslationX(tx);
            fly.setTranslationY(ty);
            if (lpCover != null) {
                lpCover.setVisibility(View.INVISIBLE);
            }
            fly.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                    .setDuration(320).setInterpolator(new DecelerateInterpolator())
                    .withEndAction(new Runnable() {
                        public void run() {
                            playerHost.removeView(fly);
                            if (npCover != null) {
                                npCover.setVisibility(View.VISIBLE);
                            }
                        }
                    }).start();
        }
    }

    private void switchMode(int mode) {
        if (mode == playerMode) {
            return;
        }
        if (mode == 1 && playerMode == 0) {
            flyCover(true);
        } else if (mode == 0 && playerMode == 1) {
            flyCover(false);
        }
        final View from = playerMode == 0 ? pagePlayer : playerMode == 1 ? pageLyrics : pageQueue;
        final View to = mode == 0 ? pagePlayer : mode == 1 ? pageLyrics : pageQueue;
        playerMode = mode;
        from.setVisibility(View.GONE);
        to.setVisibility(View.VISIBLE);
        to.setAlpha(0f);
        to.setTranslationY(dp(24));
        to.animate().alpha(1f).translationY(0f).setDuration(320)
                .setInterpolator(new android.view.animation.OvershootInterpolator(0.8f)).start();
        if (mode == 1) {
            updateLyrics(MusicService.position(), true);
        }
        if (mode == 2) {
            buildQueueRows();
        }
    }

    private View queueButtons() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(16);

        qpShuffle = Kit.text(this, "⇄", 18, 0xFFFFFFFF, Kit.MED);
        qpRepeat = Kit.text(this, repeatLabel(), 12, 0xFFFFFFFF, Kit.REG);
        TextView inf = Kit.text(this, "∞", 20, 0xFFFFFFFF, Kit.REG);
        for (TextView t : new TextView[]{qpShuffle, qpRepeat, inf}) {
            t.setGravity(Gravity.CENTER);
            t.setBackground(glass());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1f);
            lp.leftMargin = dp(4);
            lp.rightMargin = dp(4);
            row.addView(t, lp);
        }
        qpShuffle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, MusicService.class)
                        .setAction(MusicService.ACTION_SHUFFLE));
                qpShuffle.setTextColor(MusicService.shuffleOn() ? AM_PINK : 0xFFFFFFFF);
                haptic();
            }
        });
        qpRepeat.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, MusicService.class)
                        .setAction(MusicService.ACTION_REPEAT));
                qpRepeat.setText(repeatLabel());
                haptic();
            }
        });
        inf.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                toast("自动播放（∞）暂未实现");
            }
        });
        row.setLayoutParams(rlp);
        return row;
    }

    private void bindEngine() {
        final File f = MusicService.currentFile();
        if (f == null) {
            onBackPressed();
            return;
        }
        playerFile = f;
        final AudioProbe probe = AudioProbe.probe(f);
        final String[] meta = metaOf(f);
        final android.graphics.Bitmap art = embeddedArt(f);
        lyricsCache = loadLyrics(f);
        lyricCurrentIndex = -1;

        if (art != null) {
            int color = dominantColor(art);
            if (color != playerColor) {
                playerColor = color;
                playerBg.animate().alpha(0.4f).setDuration(160).withEndAction(new Runnable() {
                    public void run() {
                        playerBg.setBackground(gradientOf(playerColor));
                        playerBg.animate().alpha(1f).setDuration(220).start();
                    }
                }).start();
            }
        }
        ImageView[] covers = {npCover, lpCover, qpCover};
        for (ImageView cv : covers) {
            if (cv != null) {
                cv.setImageBitmap(art);
            }
        }
        String artistText = meta[1].isEmpty() ? "未知歌手" : meta[1];
        if (npTitle != null) {
            npTitle.setText(meta[0]);
            npArtist.setText(artistText);
        }
        if (lpTitle != null) {
            lpTitle.setText(meta[0]);
            lpArtist.setText(artistText);
        }
        if (qpTitle != null) {
            qpTitle.setText(meta[0]);
            qpArtist.setText(artistText);
        }
        bindFav();
        if (playerSeek != null) {
            playerSeek.setMax((int) Math.max(1, probe.durationMs));
        }
        buildLyricRows();
        buildQueueRows();
        updateProgress(MusicService.position(), (int) probe.durationMs);
    }

    private void bindFav() {
        boolean fav = playerFile != null && isFavSong(playerFile);
        TextView[] stars = {npFav, lpFav, qpFav};
        for (TextView st : stars) {
            if (st != null) {
                st.setText(fav ? "★" : "☆");
                st.setTextColor(fav ? AM_PINK : 0xB3FFFFFF);
            }
        }
    }

    /** 歌词行：底下一层暗色，再用裁剪画一层亮色，按播放进度从左往右扫。 */
    private static class KtvLine extends TextView {
        private float sweep;
        private int dim = 0x59FFFFFF;
        private int bright = 0xFFFFFFFF;

        KtvLine(Context c) {
            super(c);
        }

        void setSweep(float v) {
            if (Math.abs(v - sweep) < 0.01f) {
                return;
            }
            sweep = Math.max(0f, Math.min(1f, v));
            invalidate();
        }

        void setColors(int dimColor, int brightColor) {
            dim = dimColor;
            bright = brightColor;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final android.text.TextPaint tp = getPaint();
            final int old = tp.getColor();
            tp.setColor(dim);
            super.onDraw(canvas);
            if (sweep > 0.001f) {
                canvas.save();
                canvas.clipRect(0, 0, getWidth() * sweep, getHeight());
                tp.setColor(bright);
                super.onDraw(canvas);
                canvas.restore();
            }
            tp.setColor(old);
        }
    }

    private void buildLyricRows() {
        if (lyricList == null) {
            return;
        }
        lyricList.removeAllViews();
        lyricCurrentIndex = -1;
        if (lyricsCache == null || lyricsCache.isEmpty()) {
            TextView hint = Kit.text(this, "没有歌词\n在歌曲同目录放一个同名 .lrc", 15,
                    0x66FFFFFF, Kit.REG);
            hint.setLineSpacing(dp(6), 1f);
            lyricList.addView(hint);
            return;
        }
        for (final LyricLine line : lyricsCache) {
            KtvLine tv = new KtvLine(this);
            tv.setText(line.text);
            tv.setTextSize(24);
            tv.setTypeface(Kit.BOLD);
            tv.setLineSpacing(dp(4), 1f);
            tv.setPadding(0, dp(12), 0, dp(12));
            tv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Intent i = new Intent(MainActivity.this, MusicService.class);
                    i.setAction(MusicService.ACTION_SEEK);
                    i.putExtra(MusicService.EXTRA_MS, (int) line.time);
                    startService(i);
                }
            });
            lyricList.addView(tv);
        }
    }

    private void buildQueueRows() {
        if (queueList == null) {
            return;
        }
        queueList.removeAllViews();
        List<File> queue = MusicService.queue();
        int current = MusicService.currentIndex();
        for (int i = 0; i < queue.size(); i++) {
            final int idx = i;
            File f = queue.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));

            ImageView cover = new ImageView(this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackground(Kit.round(this, 0x22000000, 10));
            android.graphics.Bitmap art = decodeSmall(f, 120);
            if (art != null) {
                cover.setImageBitmap(art);
            }
            row.addView(cover, new LinearLayout.LayoutParams(dp(44), dp(44)));

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(12);
            row.addView(texts, tlp);
            String[] queueMeta = metaOf(f);
            TextView title = Kit.text(this, queueMeta[0], 16,
                    i == current ? AM_PINK : 0xFFFFFFFF, Kit.MED);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(title);
            texts.addView(Kit.text(this, queueMeta[1], 12, 0x66FFFFFF, Kit.REG));

            if (i == current) {
                texts.addView(equalizer());
            } else {
                TextView num = Kit.text(this, String.valueOf(i + 1), 12, 0x66FFFFFF, Kit.REG);
                num.setGravity(Gravity.CENTER);
                row.addView(num, new LinearLayout.LayoutParams(dp(28), dp(28)));
            }

            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    playQueueIndex(idx);
                    haptic();
                }
            });
            queueList.addView(row);
        }
    }

    private View equalizer() {
        LinearLayout bars = new LinearLayout(this);
        bars.setOrientation(LinearLayout.HORIZONTAL);
        bars.setGravity(Gravity.BOTTOM);
        for (int i = 0; i < 3; i++) {
            View b = new View(this);
            b.setBackgroundColor(AM_PINK);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(3), dp(6 + i * 4));
            lp.rightMargin = dp(2);
            bars.addView(b, lp);
        }
        return bars;
    }

    private void playQueueIndex(int index) {
        List<File> queue = MusicService.queue();
        if (index < 0 || index >= queue.size()) {
            return;
        }
        String[] paths = new String[queue.size()];
        for (int i = 0; i < queue.size(); i++) {
            paths[i] = queue.get(i).getAbsolutePath();
        }
        Intent i = new Intent(this, MusicService.class);
        i.setAction(MusicService.ACTION_SET);
        i.putExtra(MusicService.EXTRA_PATHS, paths);
        i.putExtra(MusicService.EXTRA_INDEX, index);
        startService(i);
    }

    private void updateProgress(int pos, int dur) {
        if (playerSeek != null && dur > 0 && !playerSeek.isPressed()) {
            playerSeek.setMax(dur);
            playerSeek.setProgress(pos);
        }
        String p = fmtSec(pos);
        String r = "-" + fmtSec(Math.max(0, dur - pos));
        if (npPos != null) {
            npPos.setText(p);
            npRemain.setText(r);
        }
        if (lpPos != null) {
            lpPos.setText(p);
            lpRemain.setText(r);
        }
        if (qpPos != null) {
            qpPos.setText(p);
            qpRemain.setText(r);
        }
        if (playerPlayPlay != null && playerPlayPause != null) {
            boolean playing = MusicService.isPlaying();
            playerPlayPlay.setVisibility(playing ? View.GONE : View.VISIBLE);
            playerPlayPause.setVisibility(playing ? View.VISIBLE : View.GONE);
        }
    }

    /** 歌词随音频进度推进，弹簧式滚动到当前行。 */
    private void updateLyrics(int pos, boolean force) {
        if (lyricList == null || lyricsCache == null || lyricsCache.isEmpty()) {
            return;
        }
        int current = 0;
        for (int i = 0; i < lyricsCache.size(); i++) {
            if (lyricsCache.get(i).time <= pos) {
                current = i;
            } else {
                break;
            }
        }
        if (!force && current == lyricCurrentIndex) {
            return;
        }
        lyricCurrentIndex = current;
        long lineStart = lyricsCache.get(current).time;
        long lineEnd = current + 1 < lyricsCache.size()
                ? lyricsCache.get(current + 1).time
                : lineStart + 6000;
        float sweep = (pos - lineStart) / (float) Math.max(1, lineEnd - lineStart);
        for (int i = 0; i < lyricList.getChildCount(); i++) {
            View v = lyricList.getChildAt(i);
            if (!(v instanceof KtvLine)) {
                continue;
            }
            boolean on = i == current;
            KtvLine tv = (KtvLine) v;
            tv.setTextSize(on ? 30 : 24);
            tv.setTypeface(on ? Kit.BOLD : Kit.MED);
            tv.setColors(on ? 0x99FFFFFF : 0x59FFFFFF, 0xFFFFFFFF);
            tv.setSweep(on ? Math.max(0f, Math.min(1f, sweep)) : 0f);
        }
        final View target = lyricList.getChildAt(current);
        if (target != null && lyricScroll != null) {
            lyricScroll.post(new Runnable() {
                public void run() {
                    lyricScroll.smoothScrollTo(0,
                            target.getTop() - lyricScroll.getHeight() / 2
                                    + target.getHeight() / 2);
                }
            });
        }
    }

    private void showSongMenu() {
        if (playerFile == null) {
            return;
        }
        final File f = playerFile;
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Kit.round(this, 0xF21C1A1E, 22));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(16), dp(16), dp(14));

        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(Kit.round(this, 0x22000000, 6));
        android.graphics.Bitmap art = embeddedArt(f);
        if (art != null) {
            cover.setImageBitmap(art);
        }
        head.addView(cover, new LinearLayout.LayoutParams(dp(56), dp(56)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(12);
        head.addView(texts, tlp);
        String[] meta = metaOf(f);
        TextView t1 = Kit.text(this, meta[0], 15, 0xFFFFFFFF, Kit.MED);
        t1.setSingleLine(true);
        texts.addView(t1);
        TextView t2 = Kit.text(this, meta[1], 13, AM_PINK, Kit.REG);
        texts.addView(t2);
        TextView t3 = Kit.text(this, meta[2], 11, 0x66FFFFFF, Kit.REG);
        texts.addView(t3);
        card.addView(head);

        View line = new View(this);
        line.setBackgroundColor(0x22FFFFFF);
        card.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));

        String[] labels = {"添加到资料库", "添加到播放列表…", "分享歌曲", "查看制作人员",
                "创建电台", "睡眠定时", "喜爱", "减少推荐"};
        for (int i = 0; i < labels.length; i++) {
            final boolean isFav = i == 6;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), dp(14), dp(18), dp(14));
            row.setClickable(true);

            TextView icon = Kit.text(this, menuGlyph(i), 18, AM_PINK, Kit.MED);
            icon.setWidth(dp(30));
            row.addView(icon);
            TextView label = Kit.text(this,
                    isFav ? (isFavSong(f) ? "取消喜爱" : "喜爱") : labels[i],
                    15, 0xFFFFFFFF, Kit.REG);
            row.addView(label);

            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (isFav) {
                        toggleFavSong(f);
                        bindFav();
                        haptic();
                        dialog.dismiss();
                    } else {
                        toast("这个功能暂时只有界面");
                        dialog.dismiss();
                    }
                }
            });
            card.addView(row);
        }

        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.5f);
        }
        dialog.show();
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private String menuGlyph(int i) {
        switch (i) {
            case 0:
                return "+";
            case 1:
                return "≡";
            case 2:
                return "↗";
            case 3:
                return "ⓘ";
            case 4:
                return "◉";
            case 5:
                return "☾";
            case 6:
                return "☆";
            default:
                return "⊘";
        }
    }

    private List<LyricLine> playerLyrics;
    private File playerLyricFile;

    /** 只显示当前行前后几行，随进度滚动，点行可跳转。 */
    private String repeatLabel() {
        int mode = MusicService.repeatMode();
        return mode == 0 ? "顺序" : mode == 1 ? "列表循环" : "单曲循环";
    }

    /** 全屏歌词：模糊封面背景、流式滚动、点行跳转。 */
    private View miniBar() {
        final File f = MusicService.currentFile();
        if (f == null) {
            return null;
        }
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(8), dp(12), dp(8));
        bar.setBackground(Kit.roundStroke(this, Kit.SURFACE, 12, Kit.SEPARATOR, 0.5f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(10);
        lp.rightMargin = dp(10);
        lp.bottomMargin = dp(6);
        bar.setLayoutParams(lp);

        final String[] meta = metaOf(f);
        ImageView cover = new ImageView(this);
        android.graphics.Bitmap small = decodeSmall(f, 120);
        if (small != null) {
            cover.setImageBitmap(small);
        }
        cover.setBackground(Kit.round(this, Kit.SURFACE_2, 6));
        bar.addView(cover, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(10);
        bar.addView(texts, tlp);
        texts.addView(Kit.text(this, meta[0], 14, Kit.TEXT, Kit.MED));
        texts.addView(Kit.text(this, meta[1], 11, Kit.TEXT_2, Kit.REG));

        TextView play = Kit.text(this, MusicService.isPlaying() ? "❚❚" : "▶", 16,
                Kit.TEXT, Kit.MED);
        play.setPadding(dp(10), dp(6), dp(6), dp(6));
        bar.addView(play);

        bar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showPlayer();
            }
        });
        play.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, MusicService.class)
                        .setAction(MusicService.ACTION_TOGGLE));
                ((TextView) v).setText(MusicService.isPlaying() ? "▶" : "❚❚");
            }
        });
        bar.setOnTouchListener(new View.OnTouchListener() {
            float downY;
            float downX;

            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    downY = e.getY();
                    downX = e.getX();
                    return false;
                }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                    float dy = e.getY() - downY;
                    float dx = e.getX() - downX;
                    if (Math.abs(dy) > Math.abs(dx) && dy < -dp(26)) {
                        showPlayer();
                        return true;
                    }
                    if (Math.abs(dx) > dp(60) && Math.abs(dx) > Math.abs(dy)) {
                        startService(new Intent(MainActivity.this, MusicService.class)
                                .setAction(dx < 0 ? MusicService.ACTION_NEXT
                                        : MusicService.ACTION_PREV));
                        haptic();
                        return true;
                    }
                }
                return false;
            }
        });
        return bar;
    }

    private TextView circleButtonText(String text, int size) {
        TextView v = Kit.text(this, text, size, Kit.TEXT, Kit.MED);
        v.setGravity(Gravity.CENTER);
        v.setBackground(Kit.round(this, Kit.SURFACE_2, 100));
        v.setClickable(true);
        return v;
    }

    private android.graphics.Bitmap embeddedArt(File f) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            byte[] pic = r.getEmbeddedPicture();
            if (pic != null) {
                return android.graphics.BitmapFactory.decodeByteArray(pic, 0, pic.length);
            }
        } catch (Exception ignored) {
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    // ---------------- 相册 ----------------


    private void showGallery(int mode, File dir) {
        galleryMode = mode;
        galleryTargetDir = dir;
        String perm = Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_IMAGES"
                : android.Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(perm)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingGallery = true;
            requestPermissions(new String[]{perm}, 203);
            return;
        }
        buildGalleryScreen();
    }

    private void buildGalleryScreen() {
        screen = SCREEN_GALLERY;
        content.removeAllViews();

        final List<Uri> photos = loadPhotos();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        applyPageBackground(page);
        page.addView(topBar("照片", photos.size() + " 张照片", true, false));

        if (photos.isEmpty()) {
            TextView empty = Kit.text(this, "相册里还没有照片", 15, Kit.TEXT_2, Kit.REG);
            empty.setGravity(Gravity.CENTER);
            page.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            content.addView(page);
            return;
        }

        GridView grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(2));
        grid.setVerticalSpacing(dp(2));
        grid.setPadding(dp(2), dp(2), dp(2), dp(2));
        grid.setClipToPadding(false);
        grid.setVerticalScrollBarEnabled(false);
        grid.setAdapter(new PhotoAdapter(photos));
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Uri uri = photos.get(position);
                if (galleryMode == 1) {
                    saveBackground(uri);
                } else {
                    File dir = galleryTargetDir != null ? galleryTargetDir : libraryDir();
                    File out = importUri(uri, dir);
                    if (out != null) {
                        toast("已导入 " + out.getName());
                        if (dir.getAbsolutePath().startsWith(albumsDir().getAbsolutePath())) {
                            showAlbum(dir);
                        } else if (screen == SCREEN_GALLERY) {
                            showHome();
                        }
                    }
                }
            }
        });
        page.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        content.addView(page);
    }

    private List<Uri> loadPhotos() {
        List<Uri> out = new ArrayList<>();
        try {
            android.database.Cursor c = getContentResolver().query(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[]{android.provider.MediaStore.Images.Media._ID},
                    null, null, android.provider.MediaStore.Images.Media.DATE_ADDED + " DESC");
            if (c != null) {
                while (c.moveToNext() && out.size() < 20000) {
                    long id = c.getLong(0);
                    out.add(android.content.ContentUris.withAppendedId(
                            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id));
                }
                c.close();
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private class PhotoAdapter extends BaseAdapter {
        private final List<Uri> data;

        PhotoAdapter(List<Uri> data) {
            this.data = data;
        }

        public int getCount() {
            return data.size();
        }

        public Object getItem(int position) {
            return data.get(position);
        }

        public long getItemId(int position) {
            return position;
        }

        public View getView(int position, View convertView, ViewGroup parent) {
            SquareImage iv;
            if (convertView instanceof SquareImage) {
                iv = (SquareImage) convertView;
            } else {
                iv = new SquareImage(MainActivity.this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackgroundColor(Kit.SURFACE_2);
            }
            loadThumb(data.get(position), iv);
            return iv;
        }
    }

    private void loadThumb(final Uri uri, final ImageView iv) {
        final String key = uri.toString();
        android.graphics.Bitmap cached = thumbCache.get(key);
        if (cached != null) {
            iv.setTag(key);
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(null);
        iv.setTag(key);
        thumbPool.execute(new Runnable() {
            public void run() {
                android.graphics.Bitmap bmp = null;
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        bmp = getContentResolver().loadThumbnail(uri,
                                new android.util.Size(dp(160), dp(160)), null);
                    } else {
                        long id = android.content.ContentUris.parseId(uri);
                        bmp = android.provider.MediaStore.Images.Thumbnails.getThumbnail(
                                getContentResolver(), id,
                                android.provider.MediaStore.Images.Thumbnails.MINI_KIND, null);
                    }
                } catch (Exception ignored) {
                }
                final android.graphics.Bitmap result = bmp;
                if (result != null) {
                    thumbCache.put(key, result);
                }
                ui.post(new Runnable() {
                    public void run() {
                        if (key.equals(iv.getTag()) && result != null) {
                            iv.setImageBitmap(result);
                        }
                    }
                });
            }
        });
    }

    private static class SquareImage extends ImageView {
        SquareImage(android.content.Context c) {
            super(c);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, widthSpec);
        }
    }

    private void saveBackground(Uri uri) {
        try {
            File tmp = new File(getCacheDir(), "bg_src");
            InputStream in = getContentResolver().openInputStream(uri);
            OutputStream os = new FileOutputStream(tmp);
            byte[] buf = new byte[64 * 1024];
            int n;
            while (in != null && (n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
            if (in != null) {
                in.close();
            }
            os.close();

            android.graphics.BitmapFactory.Options bounds =
                    new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(tmp.getAbsolutePath(), bounds);
            int sample = 1;
            while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) {
                sample *= 2;
            }
            android.graphics.BitmapFactory.Options opts =
                    new android.graphics.BitmapFactory.Options();
            opts.inSampleSize = sample;
            android.graphics.Bitmap bmp =
                    android.graphics.BitmapFactory.decodeFile(tmp.getAbsolutePath(), opts);
            if (bmp == null) {
                toast("这张图读不出来");
                return;
            }
            FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "bg.jpg"));
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out);
            out.close();
            tmp.delete();
            prefs().edit().putBoolean("resume_settings", true).apply();
            recreate();
        } catch (Exception e) {
            toast("设置失败：" + e.getMessage());
        }
    }

    private File importUri(Uri uri, File dir) {
        try {
            String name = queryName(uri);
            if (name == null) {
                name = "文件";
            }
            if (!name.contains(".")) {
                String type = getContentResolver().getType(uri);
                String ext = extForMime(type);
                if (ext != null) {
                    name = name + ext;
                }
            }
            dir.mkdirs();
            File out = new File(dir, name);
            int n = 1;
            while (out.exists()) {
                out = new File(dir, "(" + (n++) + ")" + name);
            }
            InputStream in = getContentResolver().openInputStream(uri);
            OutputStream os = new FileOutputStream(out);
            byte[] buf = new byte[64 * 1024];
            int r;
            while (in != null && (r = in.read(buf)) > 0) {
                os.write(buf, 0, r);
            }
            if (in != null) {
                in.close();
            }
            os.close();
            return out;
        } catch (Exception e) {
            toast("导入失败：" + e.getMessage());
            return null;
        }
    }

    // ---------------- 文件管理（隐藏在设置里） ----------------

    private void openLibraryFolder(File dir) {
        nav.clear();
        nav.add(libraryDir());
        if (!dir.equals(libraryDir())) {
            browse(dir, true);
        } else {
            browse(libraryDir(), true);
        }
    }

    private void openFileManager(int mode) {
        pickMode = mode;
        picked.clear();
        nav.clear();
        browseAsRoot(Environment.getExternalStorageDirectory());
    }

    private void handleItemClick(File f) {
        if (f.isDirectory()) {
            browse(f);
            return;
        }
        boolean archive = isArchive(f.getName());
        if (pickMode == PICK_COMPRESS) {
            String path = f.getAbsolutePath();
            if (!picked.remove(path)) {
                picked.add(path);
            }
            browse(cwd, false);
            return;
        }
        if (pickMode == PICK_UNZIP) {
            if (archive) {
                showZipPreview(f);
            } else {
                toast("先选一个压缩包");
            }
            return;
        }
        if (archive) {
            showZipPreview(f);
        } else {
            openFile(f);
        }
    }

    private void openFile(File f) {
        String n = f.getName().toLowerCase(Locale.US);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp")) {
            showImage(f);
        } else if (n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".json")
                || n.endsWith(".xml") || n.endsWith(".csv") || n.endsWith(".log")
                || n.endsWith(".ini") || n.endsWith(".html")) {
            showTextEditor(f);
        } else {
            toast("这个类型暂时不能预览，可以长按改名或删除");
        }
    }

    private void showImage(File f) {
        android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        int sample = 1;
        while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) {
            sample *= 2;
        }
        android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
        opts.inSampleSize = sample;
        android.graphics.Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        if (bmp == null) {
            toast("图片打不开");
            return;
        }
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(0xFF000000);
        wrap.setPadding(dp(8), dp(8), dp(8), dp(8));
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        wrap.addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        d.setContentView(wrap);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF000000));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, dp(420));
            w.setGravity(Gravity.CENTER);
        }
        d.show();
    }

    private void showTextEditor(final File f) {
        String text;
        try {
            if (f.length() > 1024 * 1024) {
                toast("文件太大，超过 1MB 不支持编辑");
                return;
            }
            byte[] data = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int read = 0;
            while (read < data.length) {
                int n = in.read(data, read, data.length - read);
                if (n <= 0) {
                    break;
                }
                read += n;
            }
            in.close();
            text = new String(data, "UTF-8");
        } catch (Exception e) {
            toast("读不出来：" + e.getMessage());
            return;
        }

        final EditText input = new EditText(this);
        input.setText(text);
        input.setTextSize(14);
        input.setTextColor(Kit.TEXT);
        input.setBackground(Kit.roundStroke(this, Kit.SURFACE_2, 12, Kit.STROKE, 1));
        input.setPadding(dp(12), dp(12), dp(12), dp(12));
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setSingleLine(false);
        input.setHorizontallyScrolling(false);
        input.setTypeface(Typeface.MONOSPACE);
        input.setMinLines(10);

        formDialog(f.getName(), null, input, "保存", false, new Runnable() {
            public void run() {
                try {
                    java.io.FileOutputStream os = new java.io.FileOutputStream(f);
                    os.write(input.getText().toString().getBytes("UTF-8"));
                    os.close();
                    toast("已保存");
                    refresh();
                } catch (Exception e) {
                    toast("保存失败：" + e.getMessage());
                }
            }
        });
    }

    private boolean isArchive(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(".zip") || n.endsWith(".7z") || n.endsWith(".rar")
                || n.endsWith(".tar") || n.endsWith(".gz") || n.endsWith(".tgz")
                || n.endsWith(".bz2") || n.endsWith(".xz") || n.endsWith(".dzp");
    }

    private TextView groupLabel(String s) {
        TextView v = Kit.text(this, s, 12, Kit.TEXT_3, Kit.MED);
        v.setLetterSpacing(0.1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(16);
        lp.bottomMargin = dp(8);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout group() {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(Kit.round(this, Kit.SURFACE, 10));
        g.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(2);
        g.setLayoutParams(lp);
        return g;
    }
    private Dialog formDialog(String title, String message, View body, String okLabel,
                              final boolean danger, final Runnable onOk) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Kit.round(this, Kit.SURFACE, 14));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(16), dp(19), dp(16), dp(16));
        if (title != null) {
            TextView t = Kit.text(this, title, 17, Kit.TEXT, Kit.MED);
            t.setGravity(Gravity.CENTER);
            texts.addView(t);
        }
        if (message != null) {
            TextView m = Kit.text(this, message, 13, Kit.TEXT, Kit.REG);
            m.setGravity(Gravity.CENTER);
            m.setLineSpacing(dp(3), 1f);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = dp(4);
            texts.addView(m, mlp);
        }
        if (body != null) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(12);
            texts.addView(body, blp);
        }
        box.addView(texts);

        View line = new View(this);
        line.setBackgroundColor(Kit.SEPARATOR);
        box.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        TextView cancel = Kit.text(this, "取消", 17, Kit.ACCENT, Kit.REG);
        cancel.setGravity(Gravity.CENTER);
        actions.addView(cancel, new LinearLayout.LayoutParams(0, dp(44), 1f));

        View vline = new View(this);
        vline.setBackgroundColor(Kit.SEPARATOR);
        actions.addView(vline, new LinearLayout.LayoutParams(Math.max(1, dp(0.5f)),
                ViewGroup.LayoutParams.MATCH_PARENT));

        TextView ok = Kit.text(this, okLabel, 17, danger ? Kit.RED : Kit.ACCENT, Kit.MED);
        ok.setGravity(Gravity.CENTER);
        actions.addView(ok, new LinearLayout.LayoutParams(0, dp(44), 1f));

        box.addView(actions);

        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(24), 0, dp(24), 0);
        wrap.addView(box);
        d.setContentView(wrap);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.setLayout(dp(270), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.4f);
        }
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                d.dismiss();
            }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                d.dismiss();
                onOk.run();
            }
        });
        d.show();
        return d;
    }

    private EditText inputField(String text) {
        EditText e = new EditText(this);
        e.setText(text);
        e.setSingleLine(true);
        e.setTextSize(15);
        e.setTextColor(Kit.TEXT);
        e.setHintTextColor(Kit.TEXT_3);
        e.setBackground(Kit.roundStroke(this, Kit.SURFACE_2, 12, Kit.STROKE, 1));
        e.setPadding(dp(12), dp(12), dp(12), dp(12));
        return e;
    }

    private void refresh() {
        rebuildCurrentScreen();
    }

    private long lastTabAt;
    private boolean selecting;
    private final java.util.LinkedHashSet<String> selection = new java.util.LinkedHashSet<>();
    private List<File> albumPhotos;
    private BaseAdapter albumAdapter;
    private LinearLayout albumPageRef;
    private View albumBottomRef;
    private List<File> musicTracks;
    private BaseAdapter musicAdapter;
    private LinearLayout musicPageRef;
    private View musicBottomRef;

    private View withFab(View page, final File dir) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(dp(58), dp(58),
                Gravity.BOTTOM | Gravity.END);
        flp.rightMargin = dp(20);
        flp.bottomMargin = dp(96);
        wrap.addView(makeFab(dir), flp);
        return wrap;
    }

    private View makeFab(final File dir) {
        FrameLayout fab = new FrameLayout(this);
        fab.setBackground(Kit.round(this, Kit.ACCENT, 100));
        fab.setElevation(dp(6));
        fab.addView(new Kit.IconView(this, Kit.IconView.PLUS, 0xFFFFFFFF, 0),
                new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
        fab.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showCreateSheet(dir);
            }
        });
        fab.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start();
                } else if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP
                        || e.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                }
                return false;
            }
        });
        return fab;
    }

    /** 右下角加号展开的放射菜单，和截图一致：粘贴 / 文件夹 / 文件 / 相机 / 相册 / 关闭。 */
    private View sheetAction(int icon, String label, final Runnable run) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);

        TextView row = Kit.text(this, label, 20, Kit.ACCENT, Kit.REG);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(16), 0, dp(16), 0);
        row.setBackgroundColor(0x00000000);
        row.setClickable(true);
        cell.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        View line = new View(this);
        line.setBackgroundColor(Kit.SEPARATOR);
        cell.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));

        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                run.run();
            }
        });
        return cell;
    }
    private void showCreateSheet(final File dir) {
        final Dialog[] dlg = new Dialog[1];
        LinearLayout box = sheetBox("新建 / 导入");
        if (clipFile != null) {
            box.addView(sheetAction(Kit.IconView.COPY, "粘贴「" + clipFile.getName() + "」", new Runnable() {
                public void run() {
                    if (dlg[0] != null) {
                        dlg[0].dismiss();
                    }
                    pasteInto(dir);
                }
            }));
        }
        box.addView(sheetAction(Kit.IconView.FOLDER, "新建文件夹", new Runnable() {
            public void run() {
                if (dlg[0] != null) {
                    dlg[0].dismiss();
                }
                newFolder(dir);
            }
        }));
        box.addView(sheetAction(Kit.IconView.FILE, "新建文本文件", new Runnable() {
            public void run() {
                if (dlg[0] != null) {
                    dlg[0].dismiss();
                }
                newFile(dir);
            }
        }));
        box.addView(sheetAction(Kit.IconView.IMAGE, "从相册导入", new Runnable() {
            public void run() {
                if (dlg[0] != null) {
                    dlg[0].dismiss();
                }
                importFromGallery(dir);
            }
        }));
        box.addView(sheetAction(Kit.IconView.ARCHIVE, "从文件导入压缩包", new Runnable() {
            public void run() {
                if (dlg[0] != null) {
                    dlg[0].dismiss();
                }
                pendingDir = dir;
                pickIncoming(2);
            }
        }));
        dlg[0] = showSheet(box);
    }

    private void newFolder(final File dir) {
        final EditText input = inputField("");
        input.setHint("文件夹名称");
        formDialog("新建文件夹", null, input, "创建", false, new Runnable() {
            public void run() {
                String name = input.getText().toString().trim();
                if (name.isEmpty()) {
                    toast("名字不能为空");
                    return;
                }
                File d = new File(dir, name);
                if (d.exists()) {
                    toast("已经有同名文件夹");
                    return;
                }
                if (d.mkdirs()) {
                    toast("已创建");
                    refresh();
                } else {
                    toast("创建失败");
                }
            }
        });
    }

    private void newFile(final File dir) {
        final EditText input = inputField("新建文本.txt");
        formDialog("新建文件", null, input, "创建", false, new Runnable() {
            public void run() {
                String name = input.getText().toString().trim();
                if (name.isEmpty()) {
                    toast("名字不能为空");
                    return;
                }
                File f = new File(dir, name);
                try {
                    if (f.createNewFile()) {
                        refresh();
                        showTextEditor(f);
                    } else {
                        toast("已经有同名文件");
                    }
                } catch (Exception e) {
                    toast("创建失败：" + e.getMessage());
                }
            }
        });
    }

    private void importFromGallery(final File dir) {
        pendingDir = dir;
        showGallery(2, dir);
    }

    /** 先申请相册权限，再直接调起系统相册选择器。 */
    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == 203 && pendingGallery) {
            pendingGallery = false;
            buildGalleryScreen();
        }
    }

    // ---------------- 设置存储 / 任务 ----------------

    private SharedPreferences prefs() {
        return getSharedPreferences("prefs", MODE_PRIVATE);
    }

    private int prefFormat() {
        return prefs().getInt("format", Engine.FMT_ZIP);
    }

    private int prefLevel() {
        return prefs().getInt("level", 5);
    }

    private int prefDest() {
        return prefs().getInt("dest", 0);
    }

    private int prefEnc() {
        return prefs().getInt("enc", 0);
    }

    private boolean prefDeleteAfter() {
        return prefs().getBoolean("deleteAfter", false);
    }

    private void putPref(String key, int value) {
        prefs().edit().putInt(key, value).apply();
    }

    private void putPref(String key, boolean value) {
        prefs().edit().putBoolean(key, value).apply();
    }

    private String encName() {
        int e = prefEnc();
        return e == 1 ? "gbk" : e == 2 ? "utf-8" : "auto";
    }

    private String encLabel() {
        int e = prefEnc();
        return e == 1 ? "GBK" : e == 2 ? "UTF-8" : "自动检测";
    }

    /** App 自己的文件库：解压结果、压缩包都放这里，不散落到手机目录。 */
    private File libraryDir() {
        File base = getExternalFilesDir(null);
        if (base == null) {
            base = getFilesDir();
        }
        if (!base.exists()) {
            base.mkdirs();
        }
        return base;
    }

    private File destDir() {
        return libraryDir();
    }

    private String destLabel() {
        return "我的文件夹";
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService thumbPool =
            java.util.concurrent.Executors.newFixedThreadPool(3);
    private final java.util.concurrent.ExecutorService pool =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile boolean cancelFlag;
    private Dialog jobDialog;
    private ProgressBar jobBar;
    private TextView jobPct;
    private TextView jobName;

    private interface JobFn {
        void run(Engine.Cb cb) throws Exception;
    }

    private void runJob(String title, final JobFn fn, final Runnable onSuccess) {
        cancelFlag = false;
        sendPetState("working");
        showJobDialog(title);
        pool.execute(new Runnable() {
            public void run() {
                try {
                    fn.run(new Engine.Cb() {
                        public void progress(final int p, final String name) {
                            ui.post(new Runnable() {
                                public void run() {
                                    updateJob(p, name);
                                }
                            });
                        }

                        public boolean cancelled() {
                            return cancelFlag;
                        }
                    });
                    ui.post(new Runnable() {
                        public void run() {
                            closeJobDialog();
                            sendPetState("done");
                            if (onSuccess != null) {
                                onSuccess.run();
                            }
                        }
                    });
                } catch (final Engine.Cancelled c) {
                    ui.post(new Runnable() {
                        public void run() {
                            closeJobDialog();
                            sendPetState("idle");
                            toast("已取消");
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        public void run() {
                            closeJobDialog();
                            sendPetState("error");
                            String msg = e.getMessage() == null ? "出错了" : e.getMessage();
                            toast(msg);
                            if (msg.contains("密码")) {
                                askPassword();
                            }
                        }
                    });
                }
            }
        });
    }

    private void showJobDialog(String title) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Kit.round(this, Kit.SURFACE, 24));
        box.setPadding(dp(22), dp(20), dp(22), dp(16));

        jobName = Kit.text(this, title, 16, Kit.TEXT, Kit.MED);
        box.addView(jobName);

        jobPct = Kit.text(this, "0%", 30, Kit.TEXT, Kit.MED);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(10);
        box.addView(jobPct, plp);

        jobBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        jobBar.setMax(100);
        jobBar.setProgress(0);
        if (Build.VERSION.SDK_INT >= 21) {
            jobBar.setProgressTintList(android.content.res.ColorStateList.valueOf(Kit.ACCENT));
        }
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        blp.topMargin = dp(12);
        box.addView(jobBar, blp);

        TextView cancel = Kit.text(this, "取消", 14, Kit.TEXT_3, Kit.MED);
        cancel.setPadding(0, dp(16), 0, 0);
        cancel.setGravity(Gravity.END);
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                cancelFlag = true;
                toast("正在取消…");
            }
        });
        box.addView(cancel);

        jobDialog = new Dialog(this);
        jobDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(30), 0, dp(30), 0);
        wrap.addView(box);
        jobDialog.setContentView(wrap);
        Window w = jobDialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.setLayout(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.5f);
        }
        jobDialog.setCancelable(false);
        jobDialog.show();
    }

    private void updateJob(int p, String name) {
        if (jobBar == null) {
            return;
        }
        jobBar.setProgress(p);
        jobPct.setText(p + "%");
        if (name != null) {
            jobName.setText(shorten(name));
        }
    }

    private void closeJobDialog() {
        if (jobDialog != null) {
            try {
                jobDialog.dismiss();
            } catch (Exception ignored) {
            }
            jobDialog = null;
        }
    }

    private String shorten(String s) {
        return s.length() > 28 ? "…" + s.substring(s.length() - 27) : s;
    }

    private void askPassword() {
        final EditText input = inputField("");
        input.setHint("压缩包密码");
        formDialog("需要密码", "这个压缩包有密码，输入后继续解压", input, "解压", false,
                new Runnable() {
                    public void run() {
                        if (previewFile != null) {
                            startExtract(previewFile, input.getText().toString());
                        }
                    }
                });
    }

    // ---------------- 压缩设置 ----------------

    private int setupFmt = -1;
    private int setupLevel = -1;
    private List<File> compressFiles = new ArrayList<>();

    private void showCompressSetup(List<File> files) {
        screen = SCREEN_COMPRESS_SETUP;
        compressFiles = files;
        if (setupFmt < 0) {
            setupFmt = prefFormat();
        }
        if (setupLevel < 0) {
            setupLevel = prefLevel();
        }
        long total = 0;
        for (File f : files) {
            total += f.length();
        }

        content.removeAllViews();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        applyPageBackground(page);
        page.addView(topBar("压缩设置", files.size() + " 个文件 · " + Kit.size(total), true, false));

        ScrollView scroll = new ScrollView(this);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(10), dp(18), dp(24));
        scroll.addView(body);

        final List<File> filesRef = files;
        LinearLayout card = group();
        card.addView(optionRow("压缩格式", Engine.formatNames()[setupFmt], new Runnable() {
            public void run() {
                showFormatSheet(setupFmt, new OnChoice() {
                    public void onPick(int index) {
                        setupFmt = index;
                        putPref("format", index);
                        showCompressSetup(filesRef);
                    }
                });
            }
        }));
        card.addView(optionRow("压缩等级", String.valueOf(setupLevel), new Runnable() {
            public void run() {
                showLevelSheet(setupLevel, new OnChoice() {
                    public void onPick(int index) {
                        setupLevel = index + 1;
                        putPref("level", setupLevel);
                        showCompressSetup(filesRef);
                    }
                });
            }
        }));
        card.addView(optionRow("保存到", destLabel(), new Runnable() {
            public void run() {
                showDestSheet();
            }
        }));
        body.addView(card);

        TextView note = Kit.text(this, "压缩在后台进行，可以随时取消；完成后文件保存在「" + destLabel() + "」。",
                12, Kit.TEXT_3, Kit.REG);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(14);
        body.addView(note, nlp);

        TextView action = Kit.pill(this, "开始压缩", true);
        action.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        alp.topMargin = dp(24);
        action.setLayoutParams(alp);
        action.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startCompress();
            }
        });
        body.addView(action);

        content.addView(page);
    }

    private void startCompress() {
        if (compressFiles.isEmpty()) {
            toast("没有要压缩的文件");
            return;
        }
        final String ext = Engine.formatNames()[setupFmt];
        String base = compressFiles.size() == 1
                ? stripExt(compressFiles.get(0).getName()) : "压缩包_" + stamp();
        final File out = uniqueFile(destDir(), base + "." + ext);
        final int fmt = setupFmt;
        final int lvl = setupLevel;
        runJob("正在压缩 " + compressFiles.size() + " 个文件", new JobFn() {
            public void run(Engine.Cb cb) throws Exception {
                Engine.compress(compressFiles, out, fmt, lvl, cb);
            }
        }, new Runnable() {
            public void run() {
                toast("已保存到 " + out.getName());
                showHome();
            }
        });
    }

    private void startExtract(final File archive, final String password) {
        final File dest = uniqueDir(libraryDir(), stripExt(archive.getName()));
        runJob("正在解压 " + archive.getName(), new JobFn() {
            public void run(Engine.Cb cb) throws Exception {
                Engine.extract(archive, dest, encName(), password, cb);
            }
        }, new Runnable() {
            public void run() {
                if (prefDeleteAfter()) {
                    archive.delete();
                }
                pickMode = PICK_NONE;
                openLibraryFolder(dest);
                toast("已解压到「" + dest.getName() + "」");
                maybeImportImages(dest);
            }
        });
    }

    private String stamp() {
        return new java.text.SimpleDateFormat("MMdd_HHmm", Locale.getDefault())
                .format(new java.util.Date());
    }

    private String stripExt(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(0, i) : name;
    }

    private File uniqueDir(File parent, String name) {
        File d = new File(parent, name);
        int n = 1;
        while (d.exists()) {
            d = new File(parent, name + "(" + (n++) + ")");
        }
        d.mkdirs();
        return d;
    }

    private File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        int n = 1;
        while (f.exists()) {
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            String ext = dot > 0 ? name.substring(dot) : "";
            f = new File(dir, base + "(" + (n++) + ")" + ext);
        }
        return f;
    }

    // ---------------- 弹窗 ----------------

    private interface OnChoice {
        void onPick(int index);
    }

    private interface WheelChange {
        void onChange(int index);
    }

    private Dialog showSheet(LinearLayout content) {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(8), 0, dp(8), dp(8));
        outer.addView(content);

        TextView cancel = Kit.text(this, "取消", 20, Kit.ACCENT, Kit.MED);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(Kit.round(this, Kit.SURFACE, 14));
        cancel.setClickable(true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        clp.topMargin = dp(8);
        outer.addView(cancel, clp);

        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(0, 0, 0, dp(10));
        wrap.addView(outer);
        dialog.setContentView(wrap);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.4f);
        }
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        dialog.show();
        outer.setTranslationY(dp(40));
        outer.animate().translationY(0).setDuration(200).start();
        return dialog;
    }
    private LinearLayout sheetBox(String title) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Kit.roundStroke(this, Kit.SURFACE, 14, Kit.SEPARATOR, 0.5f));
        box.setClipToOutline(true);

        if (title != null) {
            TextView t = Kit.text(this, title, 13, Kit.TEXT_2, Kit.REG);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(16), dp(14), dp(16), dp(14));
            box.addView(t);

            View line = new View(this);
            line.setBackgroundColor(Kit.SEPARATOR);
            box.addView(line, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));
        }
        return box;
    }
    private void showChoiceSheet(String title, String[] names, String[] descs, int selected,
                                 final OnChoice pick) {
        final Dialog[] dlg = new Dialog[1];
        LinearLayout box = sheetBox(title);
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            boolean on = selected == i;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(12), dp(14), dp(12));
            row.setClickable(true);

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            texts.addView(Kit.text(this, names[i], 17, Kit.TEXT, Kit.REG));
            if (descs != null && i < descs.length && descs[i] != null) {
                TextView d = Kit.text(this, descs[i], 13, Kit.TEXT_2, Kit.REG);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                dlp.topMargin = dp(3);
                texts.addView(d, dlp);
            }

            TextView check = Kit.text(this, on ? "✓" : "", 17, Kit.ACCENT, Kit.MED);
            check.setMinWidth(dp(24));
            check.setGravity(Gravity.CENTER);
            row.addView(check);

            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (dlg[0] != null) {
                        dlg[0].dismiss();
                    }
                    pick.onPick(idx);
                }
            });
            box.addView(row);

            View line = new View(this);
            line.setBackgroundColor(Kit.SEPARATOR);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
            llp.leftMargin = dp(16);
            box.addView(line, llp);
        }
        dlg[0] = showSheet(box);
    }
    private void showFormatSheet(int selected, final OnChoice pick) {
        String[] descs = {"兼容性最好，电脑手机都能直接打开",
                "压缩率更高，需要专门的解压软件",
                "只打包不压缩，完整保留目录结构"};
        showChoiceSheet("选择压缩格式", Engine.formatNames(), descs, selected, pick);
    }

    private void showLevelSheet(int selectedLevel, final OnChoice pick) {
        final Dialog[] dlg = new Dialog[1];
        LinearLayout box = sheetBox("压缩等级");

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(6), 0, 0);

        final WheelView wheel = new WheelView(this);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(5 * 46));
        content.addView(wheel, wlp);
        wheel.setValue(selectedLevel - 1);

        final TextView desc = Kit.text(this, levelDesc(selectedLevel), 13, Kit.TEXT_2, Kit.REG);
        desc.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dplp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dplp.bottomMargin = dp(10);
        content.addView(desc, dplp);

        wheel.setOnChangeListener(new WheelChange() {
            public void onChange(int index) {
                desc.setText(levelDesc(index + 1));
            }
        });
        box.addView(content);

        View okLine = new View(this);
        okLine.setBackgroundColor(Kit.SEPARATOR);
        box.addView(okLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));

        TextView ok = Kit.text(this, "使用这个等级", 17, Kit.ACCENT, Kit.MED);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(0, dp(15), 0, dp(15));
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int lv = wheel.getValue() + 1;
                if (dlg[0] != null) {
                    dlg[0].dismiss();
                }
                pick.onPick(lv - 1);
            }
        });
        box.addView(ok);

        dlg[0] = showSheet(box);
    }

    /** iOS 风格滚轮：上下拖动、自动吸附，中间高亮。 */
    private class WheelView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int itemHeight = dp(46);
        private int count = 9;
        private float offset = 2f;
        private float lastY;
        private float downY;
        private boolean dragging;
        private ValueAnimator anim;
        private WheelChange listener;

        WheelView(Context c) {
            super(c);
            band.setColor(Kit.FILL);
        }

        void setOnChangeListener(WheelChange l) {
            listener = l;
        }

        int getValue() {
            return Math.max(0, Math.min(count - 1, Math.round(offset)));
        }

        void setValue(int index) {
            offset = Math.max(0, Math.min(count - 1, index));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;

            android.graphics.RectF r = new android.graphics.RectF(
                    dp(40), cy - itemHeight / 2f, getWidth() - dp(40), cy + itemHeight / 2f);
            canvas.drawRoundRect(r, dp(10), dp(10), band);

            int center = getValue();
            for (int i = 0; i < count; i++) {
                float d = i - offset;
                if (Math.abs(d) > 2.4f) {
                    continue;
                }
                float y = cy + d * itemHeight;
                float alpha = Math.max(0.18f, 1f - Math.abs(d) * 0.34f);
                float scale = Math.max(0.72f, 1f - Math.abs(d) * 0.09f);
                paint.setTextSize(dp(23) * scale);
                paint.setColor(Kit.TEXT);
                paint.setAlpha((int) (255 * alpha));
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTypeface(i == center ? Kit.MED : Kit.REG);
                canvas.drawText(String.valueOf(i + 1), cx, y + dp(8), paint);
            }
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            switch (e.getAction()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    if (anim != null) {
                        anim.cancel();
                    }
                    lastY = e.getY();
                    downY = e.getY();
                    dragging = true;
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    float dy = e.getY() - lastY;
                    lastY = e.getY();
                    offset = Math.max(-0.45f, Math.min(count - 1 + 0.45f,
                            offset - dy / itemHeight));
                    invalidate();
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (dragging) {
                        dragging = false;
                        snap();
                    }
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }

        private void snap() {
            final float target = Math.max(0, Math.min(count - 1, Math.round(offset)));
            anim = ValueAnimator.ofFloat(offset, target);
            anim.setDuration(180);
            anim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                public void onAnimationUpdate(android.animation.ValueAnimator a) {
                    offset = (Float) a.getAnimatedValue();
                    invalidate();
                }
            });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    offset = target;
                    invalidate();
                    if (listener != null) {
                        listener.onChange((int) target);
                    }
                }
            });
            anim.start();
        }
    }

    private String levelDesc(int level) {
        if (level <= 3) {
            return "速度快，文件略大";
        }
        if (level <= 6) {
            return "平衡，日常推荐";
        }
        return "压缩率最高，速度较慢";
    }

    private void showBgSheet() {
        final Dialog[] dlg = new Dialog[1];
        LinearLayout box = sheetBox("自定义背景");
        box.addView(sheetAction(0, "从相册选择图片", new Runnable() {
            public void run() {
                if (dlg[0] != null) {
                    dlg[0].dismiss();
                }
                showGallery(1, null);
            }
        }));
        if (new File(getFilesDir(), "bg.jpg").exists()) {
            box.addView(sheetAction(0, "恢复默认背景", new Runnable() {
                public void run() {
                    if (dlg[0] != null) {
                        dlg[0].dismiss();
                    }
                    prefs().edit().putBoolean("resume_settings", true).apply();
                    new File(getFilesDir(), "bg.jpg").delete();
                    recreate();
                }
            }));
        }
        dlg[0] = showSheet(box);
    }

    private void showDestSheet() {
        showChoiceSheet("解压 / 压缩保存到", new String[]{"下载目录", "收件箱"},
                new String[]{"/sdcard/Download", "App 内部，随卸载清除"},
                prefDest(), new OnChoice() {
                    public void onPick(int index) {
                        putPref("dest", index);
                        rebuildCurrentScreen();
                    }
                });
    }

    private void rebuildCurrentScreen() {
        if (screen == SCREEN_COMPRESS_SETUP) {
            showCompressSetup(compressFiles);
        } else if (screen == SCREEN_ZIP_PREVIEW && previewFile != null) {
            showZipPreview(previewFile);
        } else if (screen == SCREEN_SETTINGS) {
            showSettings();
        } else if (screen == SCREEN_BROWSE && cwd != null) {
            browse(cwd, false);
        } else if (screen == SCREEN_ALBUM && cwd != null) {
            showAlbum(cwd);
        } else if (screen == SCREEN_MUSIC) {
            showMusic();
        } else if (screen == SCREEN_ALBUMS) {
            showAlbums();
        } else {
            showAlbums();
        }
    }

    private View optionRow(String name, String value, final Runnable run) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setBackgroundColor(hasCustomBg ? 0x00000000 : Kit.SURFACE);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), 0, dp(14), 0);
        row.setMinimumHeight(dp(50));
        row.setClickable(true);

        row.addView(Kit.text(this, name, 17, Kit.TEXT, Kit.REG),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Kit.text(this, value, 17, Kit.TEXT_2, Kit.REG);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setMaxWidth(dp(170));
        row.addView(v);

        Kit.IconView chevron = new Kit.IconView(this, Kit.IconView.CHEVRON, Kit.TEXT_3, 0);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(10), dp(16));
        clp.leftMargin = dp(6);
        row.addView(chevron, clp);

        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                run.run();
            }
        });
        pressable(row);
        cell.addView(row);

        View sep = new View(this);
        sep.setBackgroundColor(Kit.SEPARATOR);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
        slp.leftMargin = dp(16);
        cell.addView(sep, slp);
        return cell;
    }
    // ---------------- 解压预览 ----------------

    private void showZipPreview(final File file) {
        screen = SCREEN_ZIP_PREVIEW;
        if (previewFile == null || !previewFile.getAbsolutePath().equals(file.getAbsolutePath())) {
            previewListOpen = false;
        }
        previewFile = file;
        content.removeAllViews();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        applyPageBackground(page);
        page.addView(topBar(file.getName(), Kit.size(file.length()), true, false));

        List<String> names = new ArrayList<>();
        long bytes = 0;
        boolean readable = false;
        try {
            names = Engine.list(file, null);
            readable = true;
        } catch (Exception e) {
            readable = false;
        }

        ScrollView scroll = new ScrollView(this);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(10), dp(18), dp(24));
        scroll.addView(body);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(18), dp(16), dp(18), dp(16));
        info.setBackground(Kit.roundStroke(this, Kit.SURFACE, 20, Kit.STROKE, 1));
        info.addView(Kit.text(this, readable ? names.size() + " 个条目" : "无法预览",
                17, Kit.TEXT, Kit.MED));
        TextView sub = Kit.text(this, readable ? "解压后文件会放进单独的文件夹"
                        : "格式无法预览，但仍可尝试解压",
                12, Kit.TEXT_3, Kit.REG);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(4);
        info.addView(sub, slp);
        body.addView(info);

        LinearLayout opts = group();
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.topMargin = dp(14);
        opts.setLayoutParams(olp);
        opts.addView(optionRow("解压到", "我的文件夹", new Runnable() {
            public void run() {
                toast("解压会生成同名文件夹，留在 App 里");
            }
        }));
        opts.addView(optionRow("文件名编码", encLabel(), new Runnable() {
            public void run() {
                showChoiceSheet("文件名编码", new String[]{"自动检测", "GBK", "UTF-8"},
                        new String[]{"先按 UTF-8 读，发现乱码自动换 GBK", "中文老压缩包常用", "较新的压缩包常用"},
                        prefEnc(), new OnChoice() {
                            public void onPick(int index) {
                                putPref("enc", index);
                                rebuildCurrentScreen();
                            }
                        });
            }
        }));
        if (readable && !names.isEmpty()) {
            opts.addView(optionRow(previewListOpen ? "包内文件" : "查看包内 " + names.size() + " 个文件",
                    previewListOpen ? "收起" : "展开", new Runnable() {
                        public void run() {
                            previewListOpen = !previewListOpen;
                            showZipPreview(file);
                        }
                    }));
        }
        body.addView(opts);

        if (previewListOpen && readable && !names.isEmpty()) {
            TextView label = Kit.text(this, "包内文件", 13, Kit.TEXT_3, Kit.MED);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(20);
            llp.bottomMargin = dp(8);
            body.addView(label, llp);

            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setBackground(Kit.roundStroke(this, Kit.SURFACE, 20, Kit.STROKE, 1));
            for (int i = 0; i < names.size() && i < 40; i++) {
                String n = names.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(11), dp(14), dp(11));

                Kit.IconView iv = new Kit.IconView(this, Kit.IconView.FILE,
                        Kit.tintFor(n.endsWith("/"), n), 0);
                row.addView(iv, new LinearLayout.LayoutParams(dp(18), dp(18)));

                TextView name = Kit.text(this, n, 13, Kit.TEXT, Kit.REG);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                nlp.leftMargin = dp(10);
                row.addView(name, nlp);
                list.addView(row);
            }
            body.addView(list);
        }

        TextView action = Kit.pill(this, "开始解压", true);
        action.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        alp.topMargin = dp(24);
        action.setLayoutParams(alp);
        action.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startExtract(file, null);
            }
        });
        body.addView(action);

        content.addView(page);
    }

    // ---------------- 浏览 ----------------

    private void browse(File dir) {
        browse(dir, true);
    }

    /** 从首页、抽屉、外部分享进入：重置浏览路径，返回时直接回首页。 */
    private void browseAsRoot(File dir) {
        nav.clear();
        browse(dir, true);
    }

    private void browse(File dir, boolean push) {
        if (dir == null) {
            return;
        }
        File[] list = dir.listFiles();
        if (list == null) {
            toast("这个目录没有读取权限");
            return;
        }
        screen = SCREEN_BROWSE;
        cwd = dir;
        if (push) {
            if (nav.isEmpty() || !nav.get(nav.size() - 1).equals(dir)) {
                nav.add(dir);
            }
        } else if (nav.isEmpty()) {
            nav.add(dir);
        } else {
            nav.set(nav.size() - 1, dir);
        }

        content.removeAllViews();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        applyPageBackground(page);

        String label = dir.equals(libraryDir()) ? "我的文件夹"
                : (dir.getParentFile() != null && dir.getParentFile().equals(libraryDir())
                ? "我的文件夹" : (dir.getParentFile() == null ? "" : dir.getParentFile().getName()));
        page.addView(yellowHeader(displayName(dir), true, label));

        items.clear();
        items.addAll(java.util.Arrays.asList(list));
        sortItems();
        page.addView(fileListView(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (pickMode != PICK_NONE) {
            page.addView(pickBar());
            content.addView(page);
        } else if (items.isEmpty()) {
            FrameLayout wrap = new FrameLayout(this);
            wrap.addView(page, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            TextView empty = Kit.text(this, "这个文件夹是空的\n点右下角 + 新建或导入", 14, 0xFF8E8E93, Kit.REG);
            empty.setGravity(Gravity.CENTER);
            wrap.addView(empty, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(dp(58), dp(58),
                    Gravity.BOTTOM | Gravity.END);
            flp.rightMargin = dp(20);
            flp.bottomMargin = dp(84);
            wrap.addView(makeFab(dir), flp);
            content.addView(wrap);
        } else {
            content.addView(withFab(page, dir));
        }
    }

    /** 按进入路径回退，退到头就回首页。 */
    private void goUp() {
        if (screen != SCREEN_BROWSE || nav.size() <= 1) {
            showHome();
            return;
        }
        nav.remove(nav.size() - 1);
        browse(nav.get(nav.size() - 1), false);
    }

    /** 类型分组：压缩包 0、图片 1、视频 2、音频 3、文档 4、安装包 5、其他 6。 */
    private int typeRank(File f) {
        if (f.isDirectory()) {
            return -1;
        }
        String n = f.getName().toLowerCase(Locale.US);
        if (n.endsWith(".zip") || n.endsWith(".7z") || n.endsWith(".rar") || n.endsWith(".tar")
                || n.endsWith(".gz") || n.endsWith(".tgz") || n.endsWith(".bz2")
                || n.endsWith(".xz") || n.endsWith(".zst") || n.endsWith(".dzp")) {
            return 0;
        }
        if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp")
                || n.endsWith(".gif") || n.endsWith(".bmp") || n.endsWith(".heic")) {
            return 1;
        }
        if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".mov") || n.endsWith(".avi")
                || n.endsWith(".webm")) {
            return 2;
        }
        if (n.endsWith(".mp3") || n.endsWith(".flac") || n.endsWith(".wav") || n.endsWith(".m4a")
                || n.endsWith(".ogg") || n.endsWith(".aac")) {
            return 3;
        }
        if (n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".pdf") || n.endsWith(".doc")
                || n.endsWith(".docx") || n.endsWith(".xls") || n.endsWith(".xlsx")
                || n.endsWith(".ppt") || n.endsWith(".pptx") || n.endsWith(".json")
                || n.endsWith(".xml") || n.endsWith(".csv")) {
            return 4;
        }
        if (n.endsWith(".apk") || n.endsWith(".apks") || n.endsWith(".xapk")) {
            return 5;
        }
        return 6;
    }

    private String displayName(File dir) {
        if (dir == null) {
            return "";
        }
        if (dir.equals(libraryDir())) {
            return "我的文件夹";
        }
        String n = dir.getName();
        return n == null || n.isEmpty() ? dir.getAbsolutePath() : n;
    }

    private void sortItems() {
        Collections.sort(items, new Comparator<File>() {
            public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) {
                    return a.isDirectory() ? -1 : 1;
                }
                int r;
                if ("default".equals(sortKey)) {
                    r = a.getName().compareToIgnoreCase(b.getName());
                } else if ("size".equals(sortKey)) {
                    r = Long.compare(a.length(), b.length());
                } else if ("date".equals(sortKey)) {
                    r = Long.compare(a.lastModified(), b.lastModified());
                } else if ("type".equals(sortKey)) {
                    int ra = typeRank(a);
                    int rb = typeRank(b);
                    r = ra != rb ? Integer.compare(ra, rb)
                            : a.getName().compareToIgnoreCase(b.getName());
                } else {
                    r = a.getName().compareToIgnoreCase(b.getName());
                }
                return sortDesc ? -r : r;
            }
        });
    }

    // ---------------- 适配器 ----------------

    private class FileAdapter extends BaseAdapter {
        public int getCount() {
            return items.size();
        }

        public Object getItem(int position) {
            return items.get(position);
        }

        public long getItemId(int position) {
            return position;
        }

        public View getView(int position, View convertView, ViewGroup parent) {
            return buildRow(items.get(position));
        }
    }

    private LinearLayout buildRow(final File f) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setBackgroundColor(hasCustomBg ? 0x00000000 : Kit.SURFACE);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(10), dp(8), dp(10));
        cell.addView(row);

        boolean selected = picked.contains(f.getAbsolutePath());
        if (selected) {
            row.setBackgroundColor(Kit.ACCENT_SOFT);
        }

        if (f.isDirectory()) {
            Kit.IconView icon = new Kit.IconView(this, Kit.IconView.FOLDER_FILLED,
                    Kit.FOLDER_BLUE, 0);
            row.addView(icon, new LinearLayout.LayoutParams(dp(30), dp(30)));

            File[] kids = f.listFiles();
            int count = kids == null ? 0 : kids.length;

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(12);
            row.addView(texts, tlp);

            TextView name = Kit.text(this, f.getName(), 17, Kit.TEXT, Kit.REG);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            texts.addView(name);

            TextView meta = Kit.text(this, count + " 项", 13, Kit.TEXT_2, Kit.REG);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = dp(2);
            texts.addView(meta, mlp);
        } else {
            int tint = Kit.tintFor(false, f.getName());
            Kit.IconView icon = new Kit.IconView(this, Kit.iconFor(false, f.getName()), tint,
                    (tint & 0x00FFFFFF) | 0x1A000000);
            row.addView(icon, new LinearLayout.LayoutParams(dp(30), dp(30)));

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(12);
            row.addView(texts, tlp);

            TextView name = Kit.text(this, f.getName(), 17, Kit.TEXT, Kit.REG);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            texts.addView(name);

            TextView meta = Kit.text(this, Kit.size(f.length()) + " · " + Kit.date(f.lastModified()),
                    13, Kit.TEXT_2, Kit.REG);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = dp(2);
            texts.addView(meta, mlp);
        }

        Kit.IconView chevron = new Kit.IconView(this, Kit.IconView.CHEVRON, Kit.TEXT_3, 0);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(12), dp(18));
        clp.leftMargin = dp(6);
        row.addView(chevron, clp);

        final LinearLayout rowRef = row;
        FrameLayout more = new FrameLayout(this);
        more.addView(new Kit.IconView(this, Kit.IconView.MORE, Kit.ACCENT, 0),
                new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        more.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showMenu(rowRef, f);
            }
        });
        row.addView(more, new LinearLayout.LayoutParams(dp(36), dp(36)));

        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                handleItemClick(f);
            }
        });
        pressable(row);

        View sep = new View(this);
        sep.setBackgroundColor(Kit.SEPARATOR);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
        slp.leftMargin = dp(58);
        cell.addView(sep, slp);
        return cell;
    }

    // ---------------- 顶栏 / 底栏 ----------------

    // ---------------- 桌宠 ----------------

    private String petName() {
        String n = prefs().getString("pet_name", null);
        return n == null ? "未导入" : n;
    }

    private void togglePet() {
        if (prefs().getBoolean("pet_on", false)) {
            prefs().edit().putBoolean("pet_on", false).apply();
            stopService(new Intent(this, PetService.class));
            toast("桌宠已关闭");
            showSettings();
            return;
        }
        if (!ensurePetPack()) {
            toast("先导入一个宠物包");
            return;
        }
        try {
            PetPack check = PetPack.load(new File(prefs().getString("pet_dir", "")));
            if (check.anims.isEmpty()) {
                toast("素材里没有动画");
                return;
            }
        } catch (Exception e) {
            toast("素材读取失败：" + e.getMessage());
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("需要「显示在其他应用上层」权限");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
            return;
        }
        prefs().edit().putBoolean("pet_on", true)
                .putLong("pet_hide_until", 0L).apply();
        startService(new Intent(this, PetService.class).setAction(PetService.ACTION_START));
        toast("桌宠已开启");
        showSettings();
    }

    private void showPetSheet() {
        final Dialog[] dlg = new Dialog[1];
        LinearLayout box = sheetBox("宠物包");
        box.addView(sheetAction(0, "导入宠物包（zip）", new Runnable() {
            public void run() {
                if (dlg[0] != null) {
                    dlg[0].dismiss();
                }
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES,
                        new String[]{"application/zip", "application/octet-stream"});
                startActivityForResult(i, REQ_PICK_PET);
            }
        }));
        if (new File(getFilesDir(), "pets").isDirectory()) {
            box.addView(sheetAction(0, "移除当前宠物", new Runnable() {
                public void run() {
                    if (dlg[0] != null) {
                        dlg[0].dismiss();
                    }
                    prefs().edit().remove("pet_dir").remove("pet_name").apply();
                    stopService(new Intent(MainActivity.this, PetService.class));
                    toast("已移除");
                    showSettings();
                }
            }));
        }
        dlg[0] = showSheet(box);
    }

    /** 没有宠物包时，自动试一下下载目录里那份。 */
    private boolean ensurePetPack() {
        String dir = prefs().getString("pet_dir", null);
        if (dir != null && new File(dir, "pack.json").isFile()) {
            return true;
        }
        File auto = new File(Environment.getExternalStorageDirectory(),
                "Download/DSH-Go/大肥鱼-完整包.zip");
        if (auto.isFile()) {
            try {
                installPet(auto);
                return true;
            } catch (Exception e) {
                toast("导入失败：" + e.getMessage());
            }
        }
        return false;
    }

    private void installPet(File zip) throws Exception {
        File pets = new File(getFilesDir(), "pets");
        File tmp = new File(pets, "import-" + System.currentTimeMillis());
        tmp.mkdirs();
        unzipTo(zip, tmp);
        PetPack pack = PetPack.load(tmp);
        File target = new File(pets, pack.id);
        if (target.exists()) {
            delete(target);
        }
        if (!tmp.renameTo(target)) {
            throw new Exception("无法保存宠物包");
        }
        prefs().edit().putString("pet_dir", target.getAbsolutePath())
                .putString("pet_name", pack.name).apply();
        toast("已导入「" + pack.name + "」");
    }

    private void unzipTo(File zip, File dir) throws Exception {
        java.util.zip.ZipInputStream in =
                new java.util.zip.ZipInputStream(new java.io.FileInputStream(zip));
        byte[] buf = new byte[64 * 1024];
        java.util.zip.ZipEntry e;
        String root = dir.getCanonicalPath();
        while ((e = in.getNextEntry()) != null) {
            String name = e.getName().replace('\\', '/');
            while (name.startsWith("/")) {
                name = name.substring(1);
            }
            if (name.isEmpty() || name.contains("..")) {
                continue;
            }
            File out = new File(dir, name);
            if (!out.getCanonicalPath().startsWith(root)) {
                continue;
            }
            if (e.isDirectory()) {
                out.mkdirs();
            } else {
                out.getParentFile().mkdirs();
                java.io.OutputStream os = new java.io.FileOutputStream(out);
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                }
                os.close();
            }
        }
        in.close();
    }

    private void sendPetState(String state) {
        if (!prefs().getBoolean("pet_on", false)) {
            return;
        }
        Intent i = new Intent(this, PetService.class);
        i.setAction(PetService.ACTION_STATE);
        i.putExtra(PetService.EXTRA_STATE, state);
        startService(i);
    }

    // ---------------- 相册 ----------------

    private File albumsDir() {
        File d = new File(getFilesDir(), "albums");
        d.mkdirs();
        return d;
    }

    private List<File> albumDirs() {
        List<File> out = new ArrayList<>();
        File[] kids = albumsDir().listFiles();
        if (kids != null) {
            for (File f : kids) {
                if (f.isDirectory()) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        if (out.isEmpty()) {
            File first = new File(albumsDir(), "默认相册");
            first.mkdirs();
            out.add(first);
        }
        return out;
    }

    private int countImages(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return 0;
        }
        int n = 0;
        for (File f : kids) {
            if (f.isFile() && isImageName(f.getName())) {
                n++;
            }
        }
        return n;
    }

    private boolean isImageName(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp");
    }

    private List<File> imagesIn(File dir) {
        List<File> out = new ArrayList<>();
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File f : kids) {
                if (f.isFile() && isImageName(f.getName())) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        return out;
    }

    private void showAlbums() {
        screen = SCREEN_ALBUMS;
        selecting = false;
        selection.clear();
        content.removeAllViews();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        applyPageBackground(page);
        List<File> albums = albumDirs();
        int total = 0;
        for (File a : albums) {
            total += countImages(a);
        }
        page.addView(topBar("相册", albums.size() + " 个相册 · " + total + " 张照片", false, false));

        ScrollView scroll = new ScrollView(this);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(10), dp(16), dp(20));
        scroll.addView(body);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Kit.round(this, Kit.SURFACE, 12));
        card.setClipToOutline(true);

        for (final File album : albums) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            row.setMinimumHeight(dp(68));

            FrameLayout cover = new FrameLayout(this);
            cover.setBackground(Kit.round(this, Kit.SURFACE_2, 8));
            File[] imgs = album.listFiles();
            File firstImage = null;
            if (imgs != null) {
                for (File f : imgs) {
                    if (f.isFile() && isImageName(f.getName())) {
                        firstImage = f;
                        break;
                    }
                }
            }
            if (firstImage != null) {
                android.graphics.Bitmap bmp = decodeSmall(firstImage, 120);
                if (bmp != null) {
                    ImageView iv = new ImageView(this);
                    iv.setImageBitmap(bmp);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    cover.addView(iv, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
            } else {
                cover.addView(new Kit.IconView(this, Kit.IconView.GALLERY, Kit.TEXT_3, 0),
                        new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
            }
            row.addView(cover, new LinearLayout.LayoutParams(dp(48), dp(48)));

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(12);
            row.addView(texts, tlp);
            texts.addView(Kit.text(this, album.getName(), 17, Kit.TEXT, Kit.REG));
            TextView sub = Kit.text(this, countImages(album) + " 张", 13, Kit.TEXT_2, Kit.REG);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(2);
            texts.addView(sub, slp);

            row.addView(new Kit.IconView(this, Kit.IconView.CHEVRON, Kit.TEXT_3, 0),
                    new LinearLayout.LayoutParams(dp(10), dp(16)));

            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    showAlbum(album);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    showAlbumMenu(album);
                    return true;
                }
            });
            pressable(row);
            card.addView(row);
            if (album != albums.get(albums.size() - 1)) {
                View line = new View(this);
                line.setBackgroundColor(Kit.SEPARATOR);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
                llp.leftMargin = dp(74);
                card.addView(line, llp);
            }
        }
        body.addView(card);
        page.addView(bottomTabs(0));
        content.addView(overlayFab(page, new View.OnClickListener() {
            public void onClick(View v) {
                createAlbum();
            }
        }));
    }

    /** 全屏看图：左右翻页带跟手拖动，图片双指缩放。 */
    private void showViewer(final List<File> photos, int start) {
        if (photos.isEmpty()) {
            return;
        }
        final Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        final PhotoPager pager = new PhotoPager(this);
        root.addView(pager, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final TextView counter = Kit.text(this, "", 14, 0xFFFFFFFF, Kit.MED);
        counter.setPadding(dp(18), dp(44), dp(18), dp(8));
        root.addView(counter, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));

        TextView close = Kit.text(this, "✕", 22, 0xFFFFFFFF, Kit.REG);
        close.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(dp(48), dp(48),
                Gravity.TOP | Gravity.END);
        clp.topMargin = dp(28);
        clp.rightMargin = dp(12);
        root.addView(close, clp);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dialog.dismiss();
            }
        });

        final TextView edgeHint = Kit.text(this, "", 12, 0xB3FFFFFF, Kit.REG);
        edgeHint.setAlpha(0f);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        elp.bottomMargin = dp(110);
        root.addView(edgeHint, elp);
        pager.edgeHint = edgeHint;

        pager.setPhotos(photos, Math.max(0, Math.min(photos.size() - 1, start)));
        pager.onPage = new Runnable() {
            public void run() {
                counter.setText((pager.position() + 1) + " / " + photos.size());
            }
        };
        counter.setText((pager.position() + 1) + " / " + photos.size());

        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setBackgroundColor(0xF00A0A0A);
        tools.setPadding(0, dp(12), 0, dp(18));

        tools.addView(viewerTool("编辑", Kit.IconView.EDIT, new View.OnClickListener() {
            public void onClick(View v) {
                showEditSheet(pager.current());
            }
        }));
        tools.addView(viewerTool("属性", Kit.IconView.INFO, new View.OnClickListener() {
            public void onClick(View v) {
                showPhotoProps(pager.current());
            }
        }));
        tools.addView(viewerTool("删除", Kit.IconView.TRASH, new View.OnClickListener() {
            public void onClick(View v) {
                final File f = pager.current();
                formDialog("删除", "删除这张照片？", null, "删除", true, new Runnable() {
                    public void run() {
                        f.delete();
                        photos.remove(f);
                        if (photos.isEmpty()) {
                            dialog.dismiss();
                            refresh();
                            return;
                        }
                        pager.setPhotos(photos, Math.min(pager.position(), photos.size() - 1));
                        counter.setText((pager.position() + 1) + " / " + photos.size());
                    }
                });
            }
        }));
        tools.addView(viewerTool("更多", Kit.IconView.MORE, new View.OnClickListener() {
            public void onClick(View v) {
                showChoiceSheet("更多", new String[]{"复制路径", "设为背景"},
                        new String[]{"把文件路径复制到剪贴板", "用作 App 背景"}, -1, new OnChoice() {
                            public void onPick(int i) {
                                if (i == 0) {
                                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                            getSystemService(CLIPBOARD_SERVICE);
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                            "path", pager.current().getAbsolutePath()));
                                    toast("路径已复制");
                                } else {
                                    saveBackground(Uri.fromFile(pager.current()));
                                    dialog.dismiss();
                                }
                            }
                        });
            }
        }));

        root.addView(tools, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF000000));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
        }
        dialog.show();
    }

    /** 三页横向翻页：跟手拖动、边缘阻尼、松手平滑吸附。 */
    private class PhotoPager extends ViewGroup {
        private final PhotoView[] pages = new PhotoView[3];
        private List<File> photos = new ArrayList<>();
        private int index;
        Runnable onPage;
        TextView edgeHint;
        private float downX, downY;
        private boolean horizontal;
        private boolean laidOut;
        private android.view.VelocityTracker velocity;
        private android.animation.ValueAnimator anim;
        private boolean cancelPending;

        PhotoPager(Context c) {
            super(c);
            for (int i = 0; i < 3; i++) {
                pages[i] = new PhotoView(c);
                addView(pages[i]);
            }
        }

        void setPhotos(List<File> list, int at) {
            photos = list;
            index = Math.max(0, Math.min(list.size() - 1, at));
            rebind();
            if (getWidth() > 0) {
                scrollTo(getWidth(), 0);
            }
        }

        int position() {
            return index;
        }

        File current() {
            return photos.get(Math.max(0, Math.min(photos.size() - 1, index)));
        }

        private void rebind() {
            index = Math.max(0, Math.min(photos.size() - 1, index));
            loadPage(1, index);
            loadPage(0, index - 1);
            loadPage(2, index + 1);
            if (onPage != null) {
                onPage.run();
            }
        }

        /** 把第 pi 张放进 slot 页，先铺缩略图再异步换高清。 */
        private void loadPage(int slot, int pi) {
            PhotoView pv = pages[slot];
            if (pi < 0 || pi >= photos.size()) {
                pv.setTag(null);
                pv.setBitmap(null);
                return;
            }
            final File f = photos.get(pi);
            final String key = f.getAbsolutePath();
            pv.setTag(key);
            android.graphics.Bitmap quick = thumbCache.get(key);
            if (quick == null) {
                quick = decodeSmall(f, 320);
                if (quick != null) {
                    thumbCache.put(key, quick);
                }
            }
            pv.setBitmap(quick);
            thumbPool.execute(new Runnable() {
                public void run() {
                    final android.graphics.Bitmap bmp = decodeSmall(f, 2048);
                    ui.post(new Runnable() {
                        public void run() {
                            if (key.equals(pv.getTag())) {
                                pv.setBitmap(bmp);
                            }
                        }
                    });
                }
            });
        }

        /** 翻页后交换三页内容，再把滚动条回中，避免中间出现一帧空白。 */
        private void commit(int delta) {
            if (delta > 0) {
                assign(pages[0], pages[1]);
                assign(pages[1], pages[2]);
                index++;
                loadPage(2, index + 1);
            } else {
                assign(pages[2], pages[1]);
                assign(pages[1], pages[0]);
                index--;
                loadPage(0, index - 1);
            }
            scrollTo(getWidth(), 0);
            if (onPage != null) {
                onPage.run();
            }
        }

        private void assign(PhotoView dst, PhotoView src) {
            dst.setTag(src.getTag());
            dst.setBitmap(src.bitmap());
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec);
            int h = MeasureSpec.getSize(hSpec);
            setMeasuredDimension(w, h);
            for (int i = 0; i < 3; i++) {
                pages[i].measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l;
            int h = b - t;
            for (int i = 0; i < 3; i++) {
                pages[i].layout(i * w, 0, (i + 1) * w, h);
            }
            if (!laidOut) {
                laidOut = true;
                scrollTo(w, 0);
                pages[1].resetPosition();
            }
        }

        @Override
        public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    horizontal = false;
                    if (velocity == null) {
                        velocity = android.view.VelocityTracker.obtain();
                    }
                    velocity.addMovement(e);
                    return false;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (pages[1].isZoomed()) {
                        return false;
                    }
                    float dx = Math.abs(e.getX() - downX);
                    float dy = Math.abs(e.getY() - downY);
                    if (dx > dp(10) && dx > dy) {
                        horizontal = true;
                        cancelAnim();
                        if (velocity == null) {
                            velocity = android.view.VelocityTracker.obtain();
                        }
                        return true;
                    }
                    return false;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            if (velocity == null) {
                velocity = android.view.VelocityTracker.obtain();
            }
            velocity.addMovement(e);
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    cancelAnim();
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (horizontal) {
                        float dx = e.getX() - downX;
                        boolean atStart = index == 0 && dx > 0;
                        boolean atEnd = index == photos.size() - 1 && dx < 0;
                        if (atStart || atEnd) {
                            float pull = Math.min(Math.abs(dx), dp(90)) * 0.45f;
                            if (Math.abs(dx) > dp(20) && edgeHint != null) {
                                edgeHint.setText(atStart ? "已经是第一张" : "已经是最后一张");
                                edgeHint.animate().alpha(1f).setDuration(120).start();
                            }
                            dx = atStart ? pull : -pull;
                        }
                        int nx = (int) (getWidth() - dx);
                        nx = Math.max(0, Math.min(2 * getWidth(), nx));
                        scrollTo(nx, 0);
                    }
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (!horizontal) {
                        recycleVelocity();
                        return true;
                    }
                    float offset = getScrollX() - getWidth();
                    velocity.computeCurrentVelocity(1000);
                    float vx = velocity.getXVelocity();
                    boolean toNext = offset > getWidth() / 4f || vx < -900;
                    boolean toPrev = offset < -getWidth() / 4f || vx > 900;
                    horizontal = false;
                    recycleVelocity();
                    if (edgeHint != null) {
                        edgeHint.animate().alpha(0f).setDuration(150).start();
                    }
                    if (toNext && index < photos.size() - 1) {
                        animateTo(2 * getWidth(), 1);
                    } else if (toPrev && index > 0) {
                        animateTo(0, -1);
                    } else {
                        animateTo(getWidth(), 0);
                    }
                    return true;
            }
            return true;
        }

        private void animateTo(final int targetX, final int delta) {
            cancelAnim();
            anim = android.animation.ValueAnimator.ofInt(getScrollX(), targetX);
            anim.setDuration(260);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                public void onAnimationUpdate(android.animation.ValueAnimator a) {
                    scrollTo((Integer) a.getAnimatedValue(), 0);
                }
            });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    if (cancelPending) {
                        return;
                    }
                    anim = null;
                    if (delta != 0) {
                        commit(delta);
                    } else if (onPage != null) {
                        onPage.run();
                    }
                }
            });
            anim.start();
        }

        private void cancelAnim() {
            if (anim != null) {
                cancelPending = true;
                anim.cancel();
                anim = null;
                cancelPending = false;
                scrollTo(getWidth(), 0);
            }
        }

        private void recycleVelocity() {
            if (velocity != null) {
                velocity.recycle();
                velocity = null;
            }
        }
    }

    private View viewerTool(String label, int icon, View.OnClickListener click) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setClickable(true);
        cell.setOnClickListener(click);
        cell.addView(new Kit.IconView(this, icon, 0xFFE6E6E6, 0),
                new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView t = Kit.text(this, label, 10, 0xFFE6E6E6, Kit.REG);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        cell.addView(t, lp);
        cell.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return cell;
    }

    private void showPhotoProps(File f) {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        String text = "文件名\n" + f.getName() + "\n\n"
                + "尺寸\n" + o.outWidth + " × " + o.outHeight + "\n\n"
                + "大小\n" + Kit.size(f.length()) + "\n\n"
                + "修改时间\n" + Kit.date(f.lastModified()) + "\n\n"
                + "路径\n" + f.getAbsolutePath();
        formDialog("属性", text, null, "知道了", false, new Runnable() {
            public void run() {
            }
        });
    }

    private void showEditSheet(final File f) {
        showChoiceSheet("编辑图片", new String[]{"顺时针旋转 90°", "左右翻转", "另存为副本"},
                new String[]{"修正方向", "镜像", "保留原图，生成新文件"}, -1, new OnChoice() {
                    public void onPick(int i) {
                        editPhoto(f, i);
                    }
                });
    }

    private void editPhoto(final File f, int op) {
        final android.graphics.Bitmap src = decodeSmall(f, 2048);
        if (src == null) {
            toast("图片读取失败");
            return;
        }
        android.graphics.Bitmap out;
        if (op == 0) {
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.postRotate(90);
            out = android.graphics.Bitmap.createBitmap(src, 0, 0,
                    src.getWidth(), src.getHeight(), m, true);
        } else if (op == 1) {
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.postScale(-1, 1);
            out = android.graphics.Bitmap.createBitmap(src, 0, 0,
                    src.getWidth(), src.getHeight(), m, true);
        } else {
            out = src;
        }
        File dir = f.getParentFile();
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        File target = new File(dir, base + "_编辑.jpg");
        int k = 1;
        while (target.exists()) {
            target = new File(dir, base + "_编辑(" + (k++) + ").jpg");
        }
        try {
            java.io.FileOutputStream os = new java.io.FileOutputStream(target);
            out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, os);
            os.close();
            toast(op == 2 ? "已另存为副本" : "已保存编辑结果");
            refresh();
        } catch (Exception e) {
            toast("保存失败");
        }
    }

    /** 矩阵缩放：双指缩放、放大后拖动并夹紧边界、双击放大/复原。 */
    private static class PhotoView extends View {
        private Bitmap bmp;
        private final Matrix matrix = new Matrix();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final android.view.ScaleGestureDetector scaleDetector;
        private final android.view.GestureDetector tapDetector;
        private float baseScale = 1f;
        private float scale = 1f;
        private float lastX, lastY;

        PhotoView(Context c) {
            super(c);
            setLayerType(View.LAYER_TYPE_HARDWARE, null);
            scaleDetector = new android.view.ScaleGestureDetector(c,
                    new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override
                        public boolean onScale(android.view.ScaleGestureDetector d) {
                            float factor = d.getScaleFactor();
                            float target = Math.max(1f, Math.min(6f, scale * factor));
                            factor = target / scale;
                            scale = target;
                            matrix.postScale(factor, factor, d.getFocusX(), d.getFocusY());
                            clamp();
                            invalidate();
                            return true;
                        }
                    });
            tapDetector = new android.view.GestureDetector(c,
                    new android.view.GestureDetector.SimpleOnGestureListener() {
                        @Override
                        public boolean onDoubleTap(android.view.MotionEvent e) {
                            if (scale > 1.05f) {
                                resetPosition();
                            } else {
                                scale = 2.2f;
                                matrix.postScale(2.2f, 2.2f, e.getX(), e.getY());
                                clamp();
                                invalidate();
                            }
                            return true;
                        }
                    });
        }

        void setBitmap(Bitmap b) {
            bmp = b;
            resetPosition();
            invalidate();
        }

        boolean isZoomed() {
            return scale > 1.02f;
        }

        Bitmap bitmap() {
            return bmp;
        }

        void resetPosition() {
            scale = 1f;
            if (bmp == null || getWidth() == 0 || bmp.isRecycled()) {
                invalidate();
                return;
            }
            baseScale = Math.min(getWidth() / (float) bmp.getWidth(),
                    getHeight() / (float) bmp.getHeight());
            matrix.setScale(baseScale, baseScale);
            matrix.postTranslate((getWidth() - bmp.getWidth() * baseScale) / 2f,
                    (getHeight() - bmp.getHeight() * baseScale) / 2f);
            invalidate();
        }

        private void clamp() {
            if (bmp == null) {
                return;
            }
            float[] v = new float[9];
            matrix.getValues(v);
            float w = bmp.getWidth() * v[Matrix.MSCALE_X];
            float h = bmp.getHeight() * v[Matrix.MSCALE_Y];
            float tx = v[Matrix.MTRANS_X];
            float ty = v[Matrix.MTRANS_Y];
            if (w <= getWidth()) {
                tx = (getWidth() - w) / 2f;
            } else {
                tx = Math.max(getWidth() - w, Math.min(0f, tx));
            }
            if (h <= getHeight()) {
                ty = (getHeight() - h) / 2f;
            } else {
                ty = Math.max(getHeight() - h, Math.min(0f, ty));
            }
            v[Matrix.MTRANS_X] = tx;
            v[Matrix.MTRANS_Y] = ty;
            matrix.setValues(v);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            resetPosition();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (bmp != null && !bmp.isRecycled()) {
                canvas.drawBitmap(bmp, matrix, paint);
            }
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            scaleDetector.onTouchEvent(e);
            tapDetector.onTouchEvent(e);
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    lastX = e.getX();
                    lastY = e.getY();
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    float dx = e.getX() - lastX;
                    float dy = e.getY() - lastY;
                    lastX = e.getX();
                    lastY = e.getY();
                    if (scale > 1.02f && !scaleDetector.isInProgress()) {
                        matrix.postTranslate(dx, dy);
                        clamp();
                        invalidate();
                    }
                    return true;
                case android.view.MotionEvent.ACTION_POINTER_UP:
                    int remain = e.getActionIndex() == 0 ? 1 : 0;
                    lastX = e.getX(remain);
                    lastY = e.getY(remain);
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (scale <= 1.02f && !scaleDetector.isInProgress()) {
                        resetPosition();
                    }
                    return true;
            }
            return true;
        }
    }

    private android.graphics.Bitmap decodeSmall(File f, int px) {
        try {
            android.graphics.BitmapFactory.Options b = new android.graphics.BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), b);
            int sample = 1;
            while (b.outWidth / sample > px || b.outHeight / sample > px) {
                sample *= 2;
            }
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            return android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Exception e) {
            return null;
        }
    }

    private void showAlbumMenu(final File album) {
        showChoiceSheet(album.getName(), new String[]{"重命名", "删除相册"},
                new String[]{"给这个相册换个名字", "照片会一起删掉"}, -1, new OnChoice() {
                    public void onPick(int index) {
                        if (index == 0) {
                            renameAlbum(album);
                        } else {
                            deleteAlbum(album);
                        }
                    }
                });
    }

    private void deleteAlbum(final File album) {
        formDialog("删除相册", "「" + album.getName() + "」里的 " + countImages(album)
                + " 张照片会一起删除，确定吗？", null, "删除", true, new Runnable() {
            public void run() {
                File[] kids = album.listFiles();
                if (kids != null) {
                    for (File k : kids) {
                        k.delete();
                    }
                }
                album.delete();
                toast("已删除");
                showAlbums();
            }
        });
    }

    private void renameAlbum(final File album) {
        final EditText input = inputField(album.getName());
        input.setSelectAllOnFocus(true);
        formDialog("重命名相册", null, input, "确定", false, new Runnable() {
            public void run() {
                String n = input.getText().toString().trim();
                if (n.isEmpty()) {
                    return;
                }
                File target = new File(albumsDir(), n);
                if (target.exists()) {
                    toast("已有同名相册");
                    return;
                }
                if (album.renameTo(target)) {
                    toast("已重命名");
                    showAlbums();
                }
            }
        });
    }

    private void showAlbum(final File album) {
        screen = SCREEN_ALBUM;
        cwd = album;
        content.removeAllViews();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        applyPageBackground(page);
        albumPhotos = imagesIn(album);
        final List<File> photos = albumPhotos;
        page.addView(topBar(album.getName(), photos.size() + " 张照片", true, false));

        if (photos.isEmpty()) {
            TextView empty = Kit.text(this, "这个相册还没有照片\n点右下角 + 从系统相册导入", 14, Kit.TEXT_2, Kit.REG);
            empty.setGravity(Gravity.CENTER);
            page.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            GridView grid = new GridView(this);
            grid.setNumColumns(3);
            grid.setHorizontalSpacing(dp(2));
            grid.setVerticalSpacing(dp(2));
            grid.setPadding(dp(2), dp(2), dp(2), dp(2));
            grid.setClipToPadding(false);
            grid.setVerticalScrollBarEnabled(false);
            albumAdapter = new AlbumAdapter(photos);
            grid.setAdapter(albumAdapter);
            grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                    if (selecting) {
                        toggleSelect(photos.get(position));
                        if (albumAdapter != null) {
                            albumAdapter.notifyDataSetChanged();
                        }
                    } else {
                        showViewer(photos, position);
                    }
                }
            });
            grid.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
                public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                    if (!selecting) {
                        selecting = true;
                        selection.clear();
                    }
                    toggleSelect(photos.get(position));
                    if (albumAdapter != null) {
                        albumAdapter.notifyDataSetChanged();
                    }
                    updateAlbumBottom(album);
                    return true;
                }
            });
            page.addView(grid, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        albumPageRef = page;
        albumBottomRef = null;
        updateAlbumBottom(album);
        content.addView(overlayFab(page, new View.OnClickListener() {
            public void onClick(View v) {
                showAlbumImportSheet(album);
            }
        }));
    }

    private void showAlbumImportSheet(final File album) {
        final Dialog[] dlg = new Dialog[1];
        LinearLayout box = sheetBox("添加照片");
        box.addView(sheetAction(0, "从系统相册导入", new Runnable() {
            public void run() {
                if (dlg[0] != null) {
                    dlg[0].dismiss();
                }
                showGallery(2, album);
            }
        }));
        dlg[0] = showSheet(box);
    }

    private void pruneMissing(List<File> list) {
        for (int i = list.size() - 1; i >= 0; i--) {
            if (!list.get(i).exists()) {
                list.remove(i);
            }
        }
    }

    private void updateAlbumBottom(final File album) {
        if (albumPageRef == null) {
            return;
        }
        if (albumBottomRef != null) {
            albumPageRef.removeView(albumBottomRef);
        }
        albumBottomRef = selecting
                ? selectionBar(albumPhotos, new Runnable() {
                    public void run() {
                        pruneMissing(albumPhotos);
                        if (albumAdapter != null) {
                            albumAdapter.notifyDataSetChanged();
                        }
                        if (albumPhotos.isEmpty()) {
                            showAlbum(album);
                            return;
                        }
                        updateAlbumBottom(album);
                    }
                })
                : bottomTabs(0);
        albumPageRef.addView(albumBottomRef);
    }

    private void updateMusicBottom() {
        if (musicPageRef == null) {
            return;
        }
        if (musicBottomRef != null) {
            musicPageRef.removeView(musicBottomRef);
        }
        musicBottomRef = selecting
                ? selectionBar(musicTracks, new Runnable() {
                    public void run() {
                        pruneMissing(musicTracks);
                        if (musicAdapter != null) {
                            musicAdapter.notifyDataSetChanged();
                        }
                        if (musicTracks.isEmpty()) {
                            showMusic();
                            return;
                        }
                        updateMusicBottom();
                    }
                })
                : bottomTabs(1);
        musicPageRef.addView(musicBottomRef);
    }

    private void toggleSelect(File f) {
        String p = f.getAbsolutePath();
        if (!selection.remove(p)) {
            selection.add(p);
        }
    }

    private void showPhotoMenu(final File photo) {
        formDialog(photo.getName(), null, null, "删除", true, new Runnable() {
            public void run() {
                photo.delete();
                refresh();
            }
        });
    }

    private List<File> imagesInTree(File dir, int limit) {
        List<File> out = new ArrayList<>();
        ArrayList<File> stack = new ArrayList<>();
        stack.add(dir);
        while (!stack.isEmpty() && out.size() < limit) {
            File d = stack.remove(stack.size() - 1);
            File[] kids = d.listFiles();
            if (kids == null) {
                continue;
            }
            for (File f : kids) {
                if (f.isDirectory()) {
                    stack.add(f);
                } else if (isImageName(f.getName())) {
                    out.add(f);
                }
            }
        }
        return out;
    }

    private void maybeImportImages(final File extracted) {
        final List<File> imgs = imagesInTree(extracted, 500);
        if (imgs.isEmpty()) {
            return;
        }
        formDialog("导入相册", "解压出 " + imgs.size() + " 张图片，要放进相册吗？", null,
                "选择相册", false, new Runnable() {
                    public void run() {
                        pickAlbumFor(imgs);
                    }
                });
    }

    private void pickAlbumFor(final List<File> imgs) {
        final List<File> albums = albumDirs();
        String[] names = new String[albums.size() + 1];
        String[] descs = new String[albums.size() + 1];
        for (int i = 0; i < albums.size(); i++) {
            names[i] = albums.get(i).getName();
            descs[i] = countImages(albums.get(i)) + " 张";
        }
        names[albums.size()] = "新建相册…";
        descs[albums.size()] = "创建一个新分类";
        showChoiceSheet("导入到相册", names, descs, -1, new OnChoice() {
            public void onPick(int index) {
                if (index == albums.size()) {
                    final EditText input = inputField("新相册");
                    formDialog("新建相册", null, input, "创建", false, new Runnable() {
                        public void run() {
                            String n = input.getText().toString().trim();
                            if (n.isEmpty()) {
                                return;
                            }
                            File d = new File(albumsDir(), n);
                            d.mkdirs();
                            copyImages(imgs, d);
                        }
                    });
                } else {
                    copyImages(imgs, albums.get(index));
                }
            }
        });
    }

    private void copyImages(List<File> imgs, File album) {
        int n = 0;
        for (File src : imgs) {
            try {
                File target = new File(album, src.getName());
                int k = 1;
                while (target.exists()) {
                    int dot = src.getName().lastIndexOf('.');
                    String base = dot > 0 ? src.getName().substring(0, dot) : src.getName();
                    String ext = dot > 0 ? src.getName().substring(dot) : "";
                    target = new File(album, base + "(" + (k++) + ")" + ext);
                }
                InputStream in = new java.io.FileInputStream(src);
                OutputStream os = new java.io.FileOutputStream(target);
                byte[] buf = new byte[64 * 1024];
                int r;
                while ((r = in.read(buf)) > 0) {
                    os.write(buf, 0, r);
                }
                in.close();
                os.close();
                n++;
            } catch (Exception ignored) {
            }
        }
        toast("已导入 " + n + " 张到「" + album.getName() + "」");
        showAlbum(album);
    }

    private class AlbumAdapter extends BaseAdapter {
        private final List<File> data;

        AlbumAdapter(List<File> data) {
            this.data = data;
        }

        public int getCount() {
            return data.size();
        }

        public Object getItem(int position) {
            return data.get(position);
        }

        public long getItemId(int position) {
            return position;
        }

        public View getView(int position, View convertView, ViewGroup parent) {
            FrameLayout cell;
            SquareImage iv;
            TextView check;
            if (convertView instanceof FrameLayout) {
                cell = (FrameLayout) convertView;
                iv = (SquareImage) cell.getChildAt(0);
                check = (TextView) cell.getChildAt(1);
            } else {
                cell = new FrameLayout(MainActivity.this);
                iv = new SquareImage(MainActivity.this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackgroundColor(Kit.SURFACE_2);
                cell.addView(iv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                check = Kit.text(MainActivity.this, "✓", 14, 0xFFFFFFFF, Kit.MED);
                check.setGravity(Gravity.CENTER);
                check.setBackground(Kit.round(MainActivity.this, Kit.ACCENT, 100));
                FrameLayout.LayoutParams ck = new FrameLayout.LayoutParams(dp(22), dp(22),
                        Gravity.TOP | Gravity.END);
                ck.topMargin = dp(6);
                ck.rightMargin = dp(6);
                cell.addView(check, ck);
            }
            boolean on = selecting && selection.contains(data.get(position).getAbsolutePath());
            check.setVisibility(on ? View.VISIBLE : View.GONE);
            iv.setAlpha(on ? 0.55f : 1f);
            loadFileThumb(data.get(position), iv);
            return cell;
        }
    }

    private void loadFileThumb(final File f, final ImageView iv) {
        final String key = f.getAbsolutePath();
        android.graphics.Bitmap cached = thumbCache.get(key);
        if (cached != null) {
            iv.setTag(key);
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(null);
        iv.setTag(key);
        thumbPool.execute(new Runnable() {
            public void run() {
                final android.graphics.Bitmap bmp = decodeSmall(f, dp(200));
                if (bmp != null) {
                    thumbCache.put(key, bmp);
                }
                ui.post(new Runnable() {
                    public void run() {
                        if (key.equals(iv.getTag()) && bmp != null) {
                            iv.setImageBitmap(bmp);
                        }
                    }
                });
            }
        });
    }

    private void createAlbum() {
        final EditText input = inputField("");
        input.setHint("相册名称");
        formDialog("新建相册", null, input, "创建", false, new Runnable() {
            public void run() {
                String n = input.getText().toString().trim();
                if (n.isEmpty()) {
                    toast("名字不能为空");
                    return;
                }
                File d = new File(albumsDir(), n);
                if (d.exists()) {
                    toast("已有同名相册");
                    return;
                }
                d.mkdirs();
                showAlbums();
            }
        });
    }

    // ---------------- 宠物设置页 ----------------

    private void showPetSettings() {
        screen = SCREEN_PET;
        content.removeAllViews();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Kit.PAGE_BG);
        page.addView(topBar("宠物", petName(), true, false));

        ScrollView scroll = new ScrollView(this);
        restoreScroll(scroll, "scroll_pet");
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(8), dp(16), dp(28));
        scroll.addView(body);

        // 宠物包
        body.addView(groupLabel("宠物包"));
        LinearLayout g1 = group();
        g1.addView(optionRow("当前宠物", petName(), new Runnable() {
            public void run() {
                showPetSheet();
            }
        }));
        g1.addView(optionRow("导入宠物包", "zip", new Runnable() {
            public void run() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES,
                        new String[]{"application/zip", "application/octet-stream"});
                startActivityForResult(i, REQ_PICK_PET);
            }
        }));
        body.addView(g1);

        // 大小
        body.addView(groupLabel("大小"));
        LinearLayout g2 = group();
        LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setPadding(dp(12), dp(10), dp(12), dp(10));
        int current = prefs().getInt("pet_size", 120);
        int[] sizes = {80, 120, 160};
        String[] labels = {"小", "标准", "大"};
        for (int i = 0; i < sizes.length; i++) {
            final int px = sizes[i];
            boolean on = current == px;
            TextView chip = Kit.text(this, labels[i], 14, on ? 0xFFFFFFFF : Kit.TEXT, Kit.MED);
            chip.setGravity(Gravity.CENTER);
            chip.setBackground(Kit.round(this, on ? Kit.ACCENT : Kit.SURFACE_2, 8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            lp.leftMargin = dp(4);
            lp.rightMargin = dp(4);
            sizeRow.addView(chip, lp);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    setPetSize(px);
                }
            });
        }
        TextView custom = Kit.text(this, "自定义", 14, Kit.ACCENT, Kit.MED);
        custom.setGravity(Gravity.CENTER);
        custom.setBackground(Kit.round(this, Kit.SURFACE_2, 8));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        clp.leftMargin = dp(4);
        clp.rightMargin = dp(4);
        sizeRow.addView(custom, clp);
        custom.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showSizeSheet();
            }
        });
        g2.addView(sizeRow);
        body.addView(g2);

        // 动作预览
        PetPack pack = null;
        try {
            String dir = prefs().getString("pet_dir", null);
            if (dir != null) {
                pack = PetPack.load(new File(dir));
            }
        } catch (Exception ignored) {
        }
        body.addView(groupLabel("动作预览"));
        if (pack == null) {
            TextView na = Kit.text(this, "还没有宠物包，先导入一个 zip", 13, Kit.TEXT_3, Kit.REG);
            na.setPadding(dp(16), dp(18), dp(16), dp(18));
            na.setBackground(Kit.round(this, Kit.SURFACE, 10));
            body.addView(na);
        } else {
            LinearLayout list = group();
            LinearLayout row = null;
            int n = 0;
            for (final String name : pack.anims.keySet()) {
                if (n % 3 == 0) {
                    row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setPadding(dp(10), dp(8), dp(10), dp(8));
                    list.addView(row);
                }
                TextView chip = Kit.text(this, name, 13, Kit.TEXT, Kit.REG);
                chip.setGravity(Gravity.CENTER);
                chip.setSingleLine(true);
                chip.setBackground(Kit.round(this, Kit.SURFACE_2, 8));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
                lp.leftMargin = dp(4);
                lp.rightMargin = dp(4);
                row.addView(chip, lp);
                chip.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        playPetAnim(name);
                    }
                });
                n++;
            }
            if (n % 3 != 0) {
                for (int k = n % 3; k < 3; k++) {
                    row.addView(new View(this), new LinearLayout.LayoutParams(0, dp(34), 1f));
                }
            }
            body.addView(list);
            TextView hint = Kit.text(this, "点一下让悬浮的宠物播放这段动作", 12, Kit.TEXT_3, Kit.REG);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.topMargin = dp(8);
            body.addView(hint, hlp);
        }

        // 显示
        body.addView(groupLabel("显示"));
        LinearLayout g4 = group();
        g4.addView(switchRow("App 外显示", prefs().getBoolean("pet_on", false),
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                        if (on) {
                            startPetFlow();
                        } else {
                            prefs().edit().putBoolean("pet_on", false).apply();
                            stopService(new Intent(MainActivity.this, PetService.class));
                            showPetSettings();
                        }
                    }
                }));
        g4.addView(optionRow("今天不再显示", "关闭后随时可恢复", new Runnable() {
            public void run() {
                prefs().edit().putLong("pet_hide_until",
                        System.currentTimeMillis() + 24 * 3600 * 1000L).apply();
                stopService(new Intent(MainActivity.this, PetService.class));
                toast("今天不再出现");
                showPetSettings();
            }
        }));
        g4.addView(optionRow("恢复显示", "取消今日隐藏", new Runnable() {
            public void run() {
                prefs().edit().putLong("pet_hide_until", 0L).apply();
                toast("已恢复");
                showPetSettings();
            }
        }));
        body.addView(g4);

        content.addView(page);
    }

    private void setPetSize(int px) {
        prefs().edit().putInt("pet_size", px).apply();
        restartPet();
        showPetSettings();
        toast("大小已调整");
    }

    private void showSizeSheet() {
        final LinearLayout box = sheetBox("自定义大小");
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(10), dp(20), dp(18));

        final TextView value = Kit.text(this, prefs().getInt("pet_size", 120) + " dp", 20,
                Kit.TEXT, Kit.MED);
        value.setGravity(Gravity.CENTER);
        content.addView(value);

        final android.widget.SeekBar seek = new android.widget.SeekBar(this);
        seek.setMax(180);
        seek.setProgress(Math.max(0, prefs().getInt("pet_size", 120) - 60));
        if (Build.VERSION.SDK_INT >= 21) {
            seek.setProgressTintList(android.content.res.ColorStateList.valueOf(Kit.ACCENT));
            seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Kit.ACCENT));
        }
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(14);
        content.addView(seek, slp);

        seek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar bar, int progress, boolean fromUser) {
                value.setText((progress + 60) + " dp");
            }

            public void onStartTrackingTouch(android.widget.SeekBar bar) {
            }

            public void onStopTrackingTouch(android.widget.SeekBar bar) {
            }
        });
        box.addView(content);

        View line = new View(this);
        line.setBackgroundColor(Kit.SEPARATOR);
        box.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))));
        TextView ok = Kit.text(this, "使用这个大小", 17, Kit.ACCENT, Kit.MED);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(0, dp(15), 0, dp(15));
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int px = seek.getProgress() + 60;
                prefs().edit().putInt("pet_size", px).apply();
                dismissSheet();
                restartPet();
                showPetSettings();
            }
        });
        box.addView(ok);
        lastSheet = showSheet(box);
    }

    private Dialog lastSheet;

    private void dismissSheet() {
        if (lastSheet != null) {
            lastSheet.dismiss();
            lastSheet = null;
        }
    }

    private void startPetFlow() {
        if (!ensurePetPack()) {
            toast("先导入一个宠物包");
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("需要「显示在其他应用上层」权限");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
            return;
        }
        prefs().edit().putBoolean("pet_on", true)
                .putLong("pet_hide_until", 0L).apply();
        startService(new Intent(this, PetService.class).setAction(PetService.ACTION_START));
        toast("桌宠已开启");
        showPetSettings();
    }

    private void restartPet() {
        if (!prefs().getBoolean("pet_on", false)) {
            return;
        }
        stopService(new Intent(this, PetService.class));
        ui.postDelayed(new Runnable() {
            public void run() {
                startService(new Intent(MainActivity.this, PetService.class)
                        .setAction(PetService.ACTION_START));
            }
        }, 250);
    }

    private void playPetAnim(String name) {
        Intent i = new Intent(this, PetService.class);
        i.setAction(PetService.ACTION_PLAY);
        i.putExtra(PetService.EXTRA_ANIM, name);
        startService(i);
        toast("播放 " + name);
    }

    private View switchRow(String name, boolean checked,
                           android.widget.CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setBackgroundColor(hasCustomBg ? 0x00000000 : Kit.SURFACE);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(6), dp(16), dp(6));
        row.setMinimumHeight(dp(50));
        row.addView(Kit.text(this, name, 17, Kit.TEXT, Kit.REG),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        if (Build.VERSION.SDK_INT >= 21) {
            sw.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
            sw.setTrackTintList(android.content.res.ColorStateList.valueOf(
                    checked ? Kit.GREEN : Kit.STROKE));
        }
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw);
        cell.addView(row);

        View sep = new View(this);
        sep.setBackgroundColor(Kit.SEPARATOR);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f)));
        slp.leftMargin = dp(16);
        cell.addView(sep, slp);
        return cell;
    }

    private View topBar(String title, String sub, boolean back, boolean showSort) {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setBackgroundColor(Kit.NAV_BG);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), 0, dp(8), 0);
        head.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        LinearLayout leftBox = new LinearLayout(this);
        leftBox.setOrientation(LinearLayout.HORIZONTAL);
        leftBox.setGravity(Gravity.CENTER_VERTICAL);
        if (back) {
            leftBox.setClickable(true);
            leftBox.addView(new Kit.IconView(this, Kit.IconView.BACK, Kit.ACCENT, 0),
                    new LinearLayout.LayoutParams(dp(12), dp(20)));
            TextView left = Kit.text(this, "返回", 17, Kit.ACCENT, Kit.REG);
            left.setPadding(dp(4), 0, dp(10), 0);
            leftBox.addView(left);
            leftBox.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    onBackPressed();
                }
            });
        }
        bar.addView(leftBox, new LinearLayout.LayoutParams(dp(84),
                ViewGroup.LayoutParams.MATCH_PARENT));

        TextView t = Kit.text(this, title, 17, Kit.TEXT, Kit.MED);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(t, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        bar.addView(new View(this), new LinearLayout.LayoutParams(dp(84),
                ViewGroup.LayoutParams.MATCH_PARENT));

        if (sub != null) {
            TextView sb = Kit.text(this, sub, 13, Kit.TEXT_2, Kit.REG);
            sb.setPadding(dp(16), 0, dp(16), dp(8));
            sb.setSingleLine(true);
            sb.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            head.addView(sb);
        }

        View line = new View(this);
        line.setBackgroundColor(Kit.SEPARATOR);
        head.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return head;
    }
    // ---------------- 设置 ----------------

    private void showSettings() {
        screen = SCREEN_SETTINGS;
        content.removeAllViews();

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        applyPageBackground(page);
        page.addView(topBar("设置", "压缩与解压的默认值", true, false));

        ScrollView scroll = new ScrollView(this);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(8), dp(18), dp(24));
        scroll.addView(body);

        body.addView(groupLabel("压缩"));
        LinearLayout g1 = group();
        g1.addView(optionRow("默认格式", Engine.formatNames()[prefFormat()], new Runnable() {
            public void run() {
                showFormatSheet(prefFormat(), new OnChoice() {
                    public void onPick(int index) {
                        putPref("format", index);
                        setupFmt = index;
                        showSettings();
                    }
                });
            }
        }));
        g1.addView(optionRow("默认等级", "等级 " + prefLevel(), new Runnable() {
            public void run() {
                showLevelSheet(prefLevel(), new OnChoice() {
                    public void onPick(int index) {
                        putPref("level", index + 1);
                        setupLevel = index + 1;
                        showSettings();
                    }
                });
            }
        }));
        body.addView(g1);

        body.addView(groupLabel("解压"));
        LinearLayout g2 = group();
        g2.addView(optionRow("解压位置", "我的文件夹（固定）", new Runnable() {
            public void run() {
                toast("解压结果统一放在 App 的「我的文件夹」里");
            }
        }));
        g2.addView(optionRow("文件名编码", encLabel(), new Runnable() {
            public void run() {
                showChoiceSheet("文件名编码", new String[]{"自动检测", "GBK", "UTF-8"},
                        new String[]{"先按 UTF-8 读，发现乱码自动换 GBK", "中文老压缩包常用", "较新的压缩包常用"},
                        prefEnc(), new OnChoice() {
                            public void onPick(int index) {
                                putPref("enc", index);
                                showSettings();
                            }
                        });
            }
        }));
        g2.addView(switchRow("解压后删除压缩包", prefDeleteAfter(),
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                        putPref("deleteAfter", on);
                    }
                }));
        body.addView(g2);

        body.addView(groupLabel("外观"));
        LinearLayout g5 = group();
        g5.addView(optionRow("背景图", new File(getFilesDir(), "bg.jpg").exists()
                ? "已设置" : "默认", new Runnable() {
            public void run() {
                showBgSheet();
            }
        }));
        g5.addView(switchRow("深色模式", prefs().getBoolean("dark", false),
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                        prefs().edit().putBoolean("dark", on)
                                .putBoolean("resume_settings", true).apply();
                        recreate();
                    }
                }));
        body.addView(g5);


        body.addView(groupLabel("桌宠"));
        LinearLayout g6 = group();
        g6.addView(optionRow("宠物设置", petName(), new Runnable() {
            public void run() {
                showPetSettings();
            }
        }));
        body.addView(g6);

        body.addView(groupLabel("关于"));
        LinearLayout g4 = group();
        View about = optionRow("解压助手", "v0.7", new Runnable() {
            public void run() {
                aboutTaps++;
                if (aboutTaps >= 5) {
                    aboutTaps = 0;
                    openFileManager(PICK_NONE);
                } else if (aboutTaps >= 3) {
                    toast("再点 " + (5 - aboutTaps) + " 次");
                }
            }
        });
        g4.addView(about);
        body.addView(g4);

        page.addView(bottomTabs(3));
        content.addView(page);
    }

    // ---------------- 抽屉 ----------------

    private LinearLayout buildDrawer() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Kit.SURFACE);
        box.setPadding(dp(0), statusBarInset(), dp(0), dp(16));
        box.setTranslationX(-dp(330));

        TextView title = Kit.text(this, "解压助手", 26, Kit.TEXT, Kit.BOLD);
        title.setPadding(dp(20), dp(20), dp(20), dp(4));
        box.addView(title);

        TextView sub = Kit.text(this, "解压 · 压缩 · 文件管理", 13, Kit.TEXT_2, Kit.REG);
        sub.setPadding(dp(20), 0, dp(20), dp(18));
        box.addView(sub);

        box.addView(drawerAction("压缩文件", Kit.IconView.ZIPPER, new Runnable() {
            public void run() {
                pickIncoming(1);
            }
        }));
        box.addView(drawerAction("解压文件", Kit.IconView.ARCHIVE, new Runnable() {
            public void run() {
                pickIncoming(2);
            }
        }));

        box.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));
        return box;
    }

    private int statusBarInset() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }

    private View drawerAction(String label, int icon, final Runnable run) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(13), dp(20), dp(13));
        row.setClickable(true);

        Kit.IconView iv = new Kit.IconView(this, icon, Kit.ACCENT, 0);
        row.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));
        row.addView(Kit.text(this, "   " + label, 17, Kit.TEXT, Kit.REG));

        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeDrawer();
                run.run();
            }
        });
        pressable(row);
        return row;
    }

    private void openDrawer() {
        drawerOpen = true;
        scrim.setVisibility(View.VISIBLE);
        drawer.animate().translationX(0).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        scrim.animate().alpha(1f).setDuration(220).start();
    }

    private void closeDrawer() {
        drawerOpen = false;
        drawer.animate().translationX(-dp(330)).setDuration(200)
                .setInterpolator(new DecelerateInterpolator()).start();
        scrim.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
            public void run() {
                scrim.setVisibility(View.GONE);
            }
        }).start();
    }

    // ---------------- 菜单 / 对话框 ----------------

    private void showMenu(View anchor, final File f) {
        LinearLayout box = menuBox();

        box.addView(action("压缩", Kit.IconView.ZIPPER, false, new Runnable() {
            public void run() {
                toast("压缩功能下一阶段接上");
            }
        }));
        box.addView(action("重命名", Kit.IconView.EDIT, false, new Runnable() {
            public void run() {
                showRename(f);
            }
        }));
        box.addView(action("复制", Kit.IconView.COPY, false, new Runnable() {
            public void run() {
                clipFile = f;
                clipCut = false;
                toast("已复制，进入目标文件夹点「粘贴到此处」");
            }
        }));
        box.addView(action("剪切", Kit.IconView.CUT, false, new Runnable() {
            public void run() {
                clipFile = f;
                clipCut = true;
                toast("已剪切，进入目标文件夹点「粘贴到此处」");
            }
        }));
        box.addView(action("属性", Kit.IconView.INFO, false, new Runnable() {
            public void run() {
                showProps(f);
            }
        }));
        box.addView(action(isFav(f) ? "取消收藏" : "添加到收藏", Kit.IconView.STAR, false, new Runnable() {
            public void run() {
                toggleFav(f);
            }
        }));
        box.addView(action("二维码传输", Kit.IconView.GRID, false, new Runnable() {
            public void run() {
                toast("局域网传输还没做");
            }
        }));
        box.addView(action("分享", Kit.IconView.SHARE, false, new Runnable() {
            public void run() {
                toast("分享下一阶段");
            }
        }));
        box.addView(action("删除", Kit.IconView.TRASH, true, new Runnable() {
            public void run() {
                confirmDelete(f);
            }
        }));

        popup(box, anchor);
    }

    private LinearLayout menuBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(6), dp(6), dp(6), dp(6));
        box.setBackground(Kit.roundStroke(this, Kit.SURFACE, 18, Kit.STROKE, 1));
        return box;
    }

    private LinearLayout menuItem(String label, int icon, int color) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(11), dp(12), dp(11));
        row.setClickable(true);
        Kit.IconView iv = new Kit.IconView(this, icon, color, 0);
        row.addView(iv, new LinearLayout.LayoutParams(dp(18), dp(18)));
        row.addView(Kit.text(this, "  " + label, 14, color, Kit.REG));
        return row;
    }

    private View action(String label, int icon, final boolean danger, final Runnable run) {
        LinearLayout row = menuItem(label, icon, danger ? 0xFFFF3B30 : Kit.TEXT);
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dismissMenus();
                run.run();
            }
        });
        return row;
    }

    private void popup(View box, View anchor) {
        int w = dp(210);
        PopupWindow pw = new PopupWindow(box, w, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
        pw.setElevation(dp(14));
        pw.setOutsideTouchable(true);

        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int x = loc[0] + anchor.getWidth() - w;
        x = Math.max(dp(8), Math.min(x, screenW - w - dp(8)));
        int y = loc[1] + anchor.getHeight() + dp(4);
        pw.showAtLocation(root, Gravity.NO_GRAVITY, x, y);
        activePopup = pw;
    }

    private PopupWindow activePopup;

    private void dismissMenus() {
        if (activePopup != null) {
            activePopup.dismiss();
            activePopup = null;
        }
    }

    private void showRename(final File f) {
        final EditText input = inputField(f.getName());
        input.setSelectAllOnFocus(true);
        formDialog("重命名", null, input, "确定", false, new Runnable() {
            public void run() {
                String name = input.getText().toString().trim();
                if (name.isEmpty()) {
                    toast("名字不能为空");
                    return;
                }
                File target = new File(f.getParentFile(), name);
                if (target.exists()) {
                    toast("已经有同名文件了");
                    return;
                }
                if (f.renameTo(target)) {
                    toast("已重命名");
                    refresh();
                } else {
                    toast("重命名失败");
                }
            }
        });
    }

    private void showProps(File f) {
        String text = "路径\n" + f.getAbsolutePath() + "\n\n"
                + "大小\n" + (f.isDirectory() ? "文件夹" : Kit.size(f.length())) + "\n\n"
                + "修改时间\n" + Kit.date(f.lastModified()) + "\n\n"
                + "类型\n" + (f.isDirectory() ? "目录" : (f.getName().contains(".")
                ? f.getName().substring(f.getName().lastIndexOf('.') + 1).toUpperCase(Locale.US)
                : "未知")) + "\n\n"
                + "可读 / 可写\n" + (f.canRead() ? "是" : "否") + " / " + (f.canWrite() ? "是" : "否");
        formDialog(f.getName(), text, null, "知道了", false, new Runnable() {
            public void run() {
            }
        });
    }

    private void confirmDelete(final File f) {
        formDialog("删除", "确定删除「" + f.getName() + "」吗？此操作不可撤销。", null, "删除", true,
                new Runnable() {
                    public void run() {
                        delete(f);
                        refresh();
                    }
                });
    }

    private void delete(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    delete(k);
                }
            }
        }
        if (!f.delete()) {
            toast("删除失败：" + f.getName());
        } else {
            toast("已删除");
        }
    }

    private boolean isFav(File f) {
        return prefs().getStringSet("favs", new java.util.HashSet<String>())
                .contains(f.getAbsolutePath());
    }

    private void toggleFav(File f) {
        java.util.Set<String> set = new java.util.HashSet<>(
                prefs().getStringSet("favs", new java.util.HashSet<String>()));
        if (!set.remove(f.getAbsolutePath())) {
            set.add(f.getAbsolutePath());
            toast("已加入收藏");
        } else {
            toast("已取消收藏");
        }
        prefs().edit().putStringSet("favs", set).apply();
    }

    private void pasteInto(File dir) {
        if (clipFile == null || dir == null) {
            return;
        }
        File target = newTarget(dir, clipFile.getName());
        try {
            if (clipCut && clipFile.renameTo(target)) {
                clipFile = null;
                toast("已移动到「" + dir.getName() + "」");
            } else {
                copyRecursive(clipFile, target);
                if (clipCut) {
                    delete(clipFile);
                    clipFile = null;
                    toast("已移动到「" + dir.getName() + "」");
                } else {
                    toast("已粘贴到「" + dir.getName() + "」");
                }
            }
            rebuild();
        } catch (Exception e) {
            toast("粘贴失败：" + e.getMessage());
        }
    }

    private File newTarget(File dir, String name) {
        File f = new File(dir, name);
        int n = 1;
        while (f.exists()) {
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            String ext = dot > 0 ? name.substring(dot) : "";
            f = new File(dir, base + "(" + (n++) + ")" + ext);
        }
        return f;
    }

    private void copyRecursive(File src, File dst) throws Exception {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    copyRecursive(k, new File(dst, k.getName()));
                }
            }
            return;
        }
        dst.getParentFile().mkdirs();
        java.io.InputStream in = new java.io.FileInputStream(src);
        java.io.OutputStream os = new java.io.FileOutputStream(dst);
        byte[] buf = new byte[128 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
        }
        in.close();
        os.close();
    }

    private void rebuild() {
        if (screen == SCREEN_BROWSE && cwd != null) {
            browse(cwd, false);
        } else if (screen == SCREEN_HOME) {
            showHome();
        }
    }

    // ---------------- 最近文件 / 外部传入 ----------------

    /** 选择模式下的底栏：显示已选数量，下一步进入压缩设置。 */
    private void handlePetAction(Intent intent) {
        if (intent == null) {
            return;
        }
        String a = intent.getStringExtra("pet_action");
        if (a == null) {
            return;
        }
        intent.removeExtra("pet_action");
        if ("compress".equals(a)) {
            pickIncoming(1);
        } else if ("unzip".equals(a)) {
            pickIncoming(2);
        }
    }

    private void handleIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_VIEW.equals(action) && !Intent.ACTION_SEND.equals(action)
                && !Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            return;
        }
        List<Uri> uris = new ArrayList<>();
        if (intent.getData() != null) {
            uris.add(intent.getData());
        }
        Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (stream != null && !uris.contains(stream)) {
            uris.add(stream);
        }
        ArrayList<Uri> multi = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
        if (multi != null) {
            for (Uri u : multi) {
                if (!uris.contains(u)) {
                    uris.add(u);
                }
            }
        }
        if (uris.isEmpty()) {
            return;
        }
        List<File> imported = new ArrayList<>();
        for (Uri u : uris) {
            File f = importUri(u, libraryDir());
            if (f != null) {
                imported.add(f);
            }
        }
        if (imported.isEmpty()) {
            return;
        }
        boolean hasAudio = false;
        for (File f : imported) {
            if (isAudioName(f.getName())) {
                hasAudio = true;
            }
        }
        if (hasAudio) {
            showMusic();
        } else {
            showHome();
        }
        toast("已导入 " + imported.size() + " 个文件");
        if (imported.size() == 1 && isArchive(imported.get(0).getName())) {
            showZipPreview(imported.get(0));
        }
    }

    private String extForMime(String mime) {
        if (mime == null) {
            return null;
        }
        if (mime.contains("mpeg")) {
            return ".mp3";
        }
        if (mime.contains("flac")) {
            return ".flac";
        }
        if (mime.contains("wav") || mime.contains("x-wav")) {
            return ".wav";
        }
        if (mime.contains("mp4") || mime.contains("m4a")) {
            return ".m4a";
        }
        if (mime.contains("ogg")) {
            return ".ogg";
        }
        if (mime.contains("opus")) {
            return ".opus";
        }
        if (mime.contains("aac")) {
            return ".aac";
        }
        if (mime.contains("zip")) {
            return ".zip";
        }
        return null;
    }

    private String queryName(Uri uri) {
        String name = null;
        android.database.Cursor c = getContentResolver().query(uri, null, null, null, null);
        if (c != null) {
            try {
                if (c.moveToFirst()) {
                    int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) {
                        name = c.getString(idx);
                    }
                }
            } finally {
                c.close();
            }
        }
        if (name == null) {
            name = uri.getLastPathSegment();
        }
        return name == null ? "received.bin" : name;
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }
}
