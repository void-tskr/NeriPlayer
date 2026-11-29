package com.dsh.unzip;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/** 桌宠悬浮窗：待机 / 干活 / 完成 / 出错 / 睡觉，可拖动贴边，长按出菜单。 */
public class PetService extends Service {

    static final String ACTION_START = "com.dsh.unzip.pet.START";
    static final String ACTION_STOP = "com.dsh.unzip.pet.STOP";
    static final String ACTION_STATE = "com.dsh.unzip.pet.STATE";
    static final String ACTION_PLAY = "com.dsh.unzip.pet.PLAY";
    static final String EXTRA_ANIM = "anim";
    static final String EXTRA_STATE = "state";

    private static final String CHANNEL = "pet";
    private static final int NOTIFY_ID = 7101;

    private WindowManager wm;
    private PetView view;
    private WindowManager.LayoutParams lp;
    private PetPack pack;
    private final Handler h = new Handler(Looper.getMainLooper());

    private String state = "idle";
    private PetPack.Anim anim;
    private Bitmap sheet;
    private String sheetName;
    private int frame;
    private long nextAt;

    private View menu;
    private View menuScrim;
    private FrameLayout wheelView;
    private final View[] wheelBtns = new View[4];
    private int wheelHot = -1;
    private WindowManager.LayoutParams menuLp;
    private boolean menuOpen;
    private boolean stopped;

    private int sizePx;
    private long downAt;
    private float downRawX, downRawY;
    private int downWinX, downWinY;
    private boolean dragged;
    private long lastTapAt;

    private final Runnable tick = new Runnable() {
        public void run() {
            step();
            h.postDelayed(this, 24);
        }
    };

    private final Runnable idle = new Runnable() {
        public void run() {
            setState("idle");
        }
    };

    private final Runnable sleepy = new Runnable() {
        public void run() {
            if ("idle".equals(state)) {
                setState("sleep");
            }
        }
    };

    private final Runnable longPress = new Runnable() {
        public void run() {
            if (!dragged && !menuOpen) {
                showMenu();
            }
        }
    };

    private final Runnable snapStep = new Runnable() {
        public void run() {
            int target = lp.x + sizePx / 2 < screenW() / 2 ? 12 : screenW() - sizePx - 12;
            int dx = target - lp.x;
            if (Math.abs(dx) <= 6) {
                lp.x = target;
                applyLayout();
                return;
            }
            lp.x += dx / 2;
            applyLayout();
            h.postDelayed(this, 16);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        startForeground();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopPet();
            return START_NOT_STICKY;
        }
        if (ACTION_PLAY.equals(action)) {
            if (intent != null && pack != null) {
                PetPack.Anim a = pack.anims.get(intent.getStringExtra(EXTRA_ANIM));
                if (a != null) {
                    playOnce(a);
                }
            }
            return START_STICKY;
        }
        if (ACTION_STATE.equals(action)) {
            if (intent != null) {
                setState(intent.getStringExtra(EXTRA_STATE));
            }
            return START_STICKY;
        }
        if (hiddenToday()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (view == null) {
            if (!attach()) {
                stopSelf();
                return START_NOT_STICKY;
            }
            h.post(tick);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopped = true;
        h.removeCallbacksAndMessages(null);
        removeMenu();
        if (view != null && wm != null) {
            try {
                wm.removeView(view);
            } catch (Exception ignored) {
            }
            view = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------- 悬浮窗 ----------------

    private boolean attach() {
        File dir = petDir();
        if (dir == null) {
            toast("桌宠素材没找到");
            return false;
        }
        try {
            pack = PetPack.load(dir);
        } catch (Exception e) {
            toast("素材读取失败：" + e.getMessage());
            return false;
        }
        sizePx = dp(prefs().getInt("pet_size", 120));

        view = new PetView(this);
        view.setAlpha(1f);
        lp = new WindowManager.LayoutParams(sizePx, sizePx,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = prefs().getInt("pet_x", screenW() - sizePx - dp(12));
        lp.y = prefs().getInt("pet_y", screenH() / 2);
        try {
            wm.addView(view, lp);
        } catch (Exception e) {
            view = null;
            toast("悬浮窗添加失败：" + e.getMessage());
            return false;
        }
        view.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                return touch(e);
            }
        });
        setState("idle");
        return true;
    }

    private boolean touch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if ("sleep".equals(state) || "done".equals(state) || "error".equals(state)) {
                    setState("idle");
                }
                downAt = SystemClock.uptimeMillis();
                downRawX = e.getRawX();
                downRawY = e.getRawY();
                downWinX = lp.x;
                downWinY = lp.y;
                dragged = false;
                h.postDelayed(longPress, 500);
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = e.getRawX() - downRawX;
                float dy = e.getRawY() - downRawY;
                if (Math.abs(dx) > dp(10) || Math.abs(dy) > dp(10)) {
                    dragged = true;
                    h.removeCallbacks(longPress);
                }
                if (dragged) {
                    lp.x = downWinX + (int) dx;
                    lp.y = downWinY + (int) dy;
                    applyLayout();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                h.removeCallbacks(longPress);
                if (menuOpen) {
                    return true;
                }
                if (!dragged) {
                    long now = SystemClock.uptimeMillis();
                    if (now - downAt < 600) {
                        if (now - lastTapAt < 340) {
                            lastTapAt = 0;
                            doubleTap();
                        } else {
                            lastTapAt = now;
                            tap();
                        }
                    }
                } else {
                    prefs().edit().putInt("pet_y", lp.y).apply();
                    h.removeCallbacks(snapStep);
                    h.post(snapStep);
                    prefs().edit().putInt("pet_x", lp.x).apply();
                }
                return true;
            default:
                return false;
        }
    }

    private void applyLayout() {
        if (view != null) {
            try {
                wm.updateViewLayout(view, lp);
            } catch (Exception ignored) {
            }
        }
    }

    private void tap() {
        reaction(950);
    }

    private void doubleTap() {
        reaction(700);
        openApp(null);
    }

    private static final String[] REACTIONS = {
            "click", "dizzy", "jug", "sweep", "annoy", "hug", "carry", "move", "wake", "think"
    };
    private String lastReaction;

    /** 点一下：从素材里的互动动画随机挑一段，播完回待机。 */
    private void reaction(long ms) {
        PetPack.Anim a = pickReaction();
        if (a == null) {
            a = pack.pick("idle");
        }
        apply(a);
        if (anim != null) {
            anim.loop = true;
        }
        h.removeCallbacks(idle);
        h.removeCallbacks(sleepy);
        h.postDelayed(idle, ms);
    }

    private PetPack.Anim pickReaction() {
        java.util.List<PetPack.Anim> pool = new java.util.ArrayList<>();
        for (PetPack.Anim a : pack.anims.values()) {
            String n = a.name.toLowerCase(java.util.Locale.US);
            for (String p : REACTIONS) {
                if (n.startsWith(p)) {
                    pool.add(a);
                    break;
                }
            }
        }
        if (pool.isEmpty()) {
            return null;
        }
        if (pool.size() == 1) {
            return pool.get(0);
        }
        java.util.Random r = new java.util.Random();
        for (int i = 0; i < 6; i++) {
            PetPack.Anim a = pool.get(r.nextInt(pool.size()));
            if (!a.name.equals(lastReaction)) {
                lastReaction = a.name;
                return a;
            }
        }
        lastReaction = pool.get(0).name;
        return pool.get(0);
    }

    private void playOnce(PetPack.Anim a) {
        if (a == null) {
            return;
        }
        apply(a);
        anim.loop = false;
        h.postDelayed(new Runnable() {
            public void run() {
                setState("idle");
            }
        }, Math.max(700, a.frames.size() * 160));
    }

    // ---------------- 状态 ----------------

    void setState(String s) {
        if (s == null || pack == null) {
            return;
        }
        state = s;
        apply(pack.pickState(s));
        h.removeCallbacks(idle);
        h.removeCallbacks(sleepy);
        long now = SystemClock.uptimeMillis();
        if ("done".equals(s) || "error".equals(s)) {
            h.postDelayed(idle, 2600);
            h.postDelayed(sleepy, 2600 + pack.sleepAfterMs);
        } else if ("idle".equals(s)) {
            h.postDelayed(sleepy, pack.sleepAfterMs);
        } else if (!"sleep".equals(s)) {
            h.postDelayed(sleepy, pack.sleepAfterMs * 2);
        }
    }

    private void apply(PetPack.Anim a) {
        if (a == null) {
            return;
        }
        anim = a;
        frame = 0;
        nextAt = 0;
        loadSheet(a.sheet);
    }

    private void loadSheet(String sheet) {
        if (sheet == null || petDir() == null) {
            return;
        }
        if (sheet.equals(sheetName) && this.sheet != null) {
            return;
        }
        Bitmap bmp = BitmapFactory.decodeFile(new File(petDir(), sheet).getAbsolutePath());
        if (bmp == null) {
            return;
        }
        if (this.sheet != null) {
            this.sheet.recycle();
        }
        this.sheet = bmp;
        sheetName = sheet;
    }

    private void step() {
        if (anim == null || sheet == null || view == null) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now < nextAt) {
            return;
        }
        if (frame >= anim.frames.size()) {
            if (anim.loop) {
                frame = 0;
            } else {
                anim.loop = true;
                setState("idle");
                return;
            }
        }
        nextAt = now + anim.frames.get(frame)[1];
        view.setFrame(sheet, anim, frame);
        frame++;
        view.invalidate();
    }

    // ---------------- 菜单 ----------------

    private void showMenu() {
        if (menuOpen) {
            return;
        }
        menuOpen = true;

        View scrim = new View(this);
        scrim.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                removeMenu();
            }
        });
        WindowManager.LayoutParams slp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        try {
            wm.addView(scrim, slp);
        } catch (Exception e) {
            menuOpen = false;
            return;
        }
        menuScrim = scrim;

        final int r = dp(104);
        final int size = r * 2 + dp(96);
        final FrameLayout wheel = new FrameLayout(this);
        wheelView = wheel;

        final String[] labels = {"压缩", "解压", "隐藏", "关闭"};
        final int[] icons = {Kit.IconView.ZIPPER, Kit.IconView.ARCHIVE,
                Kit.IconView.STAR, Kit.IconView.CLOSE};
        final int[] tints = {Kit.ACCENT, 0xFF34C759, 0xFFFFD60A, 0xFFFF453A};
        final Runnable[] actions = {
                new Runnable() {
                    public void run() {
                        openApp("compress");
                    }
                },
                new Runnable() {
                    public void run() {
                        openApp("unzip");
                    }
                },
                new Runnable() {
                    public void run() {
                        prefs().edit().putLong("pet_hide_until",
                                System.currentTimeMillis() + 24 * 3600 * 1000L).apply();
                        hideMenuThenStop();
                    }
                },
                new Runnable() {
                    public void run() {
                        prefs().edit().putBoolean("pet_on", false).apply();
                        hideMenuThenStop();
                    }
                }
        };

        boolean petOnRight = lp.x + sizePx / 2 > screenW() / 2;
        int base = petOnRight ? 180 : 0;
        final int[] cx = {size / 2};
        final int[] cy = {size / 2};
        final int[] hitX = new int[labels.length];
        final int[] hitY = new int[labels.length];

        for (int i = 0; i < labels.length; i++) {
            double a = Math.toRadians(base - 60 + i * 40);
            int bx = (int) (cx[0] + Math.cos(a) * r);
            int by = (int) (cy[0] + Math.sin(a) * r);
            hitX[i] = bx;
            hitY[i] = by;

            FrameLayout btn = new FrameLayout(this);
            btn.setBackground(Kit.roundStroke(this, 0xF01A1D24, 100, 0x40FFFFFF, 0.5f));
            btn.addView(new Kit.IconView(this, icons[i], tints[i], 0),
                    new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(52), dp(52));
            blp.leftMargin = bx - dp(26);
            blp.topMargin = by - dp(26);
            wheel.addView(btn, blp);
            wheelBtns[i] = btn;

            TextView label = Kit.text(this, labels[i], 12, 0xFFFFFFFF, Kit.MED);
            label.setGravity(Gravity.CENTER);
            int lx = (int) (cx[0] + Math.cos(a) * (r + dp(40)));
            int ly = (int) (cy[0] + Math.sin(a) * (r + dp(40)));
            FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(dp(64), dp(20));
            llp.leftMargin = lx - dp(32);
            llp.topMargin = ly - dp(10);
            wheel.addView(label, llp);
        }

        wheel.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    wheelHot = -1;
                    hotIndex(e.getX(), e.getY());
                    return true;
                }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_MOVE) {
                    hotIndex(e.getX(), e.getY());
                    return true;
                }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                    int idx = hotIndex(e.getX(), e.getY());
                    if (idx >= 0 && idx < actions.length) {
                        removeMenu();
                        actions[idx].run();
                    } else {
                        removeMenu();
                    }
                    return true;
                }
                return true;
            }

            private int hotIndex(float x, float y) {
                int best = -1;
                float bestD = dp(46) * dp(46);
                for (int i = 0; i < hitX.length; i++) {
                    float dx = x - hitX[i];
                    float dy = y - hitY[i];
                    float d = dx * dx + dy * dy;
                    if (d < bestD) {
                        bestD = d;
                        best = i;
                    }
                }
                wheelHot = best;
                highlight();
                return best;
            }
        });

        menuLp = new WindowManager.LayoutParams(
                size, size,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        menuLp.gravity = Gravity.TOP | Gravity.START;
        menuLp.x = lp.x + sizePx / 2 - size / 2;
        menuLp.y = lp.y + sizePx / 2 - size / 2;
        menu = wheel;
        wheel.setAlpha(0f);
        wheel.setScaleX(0.9f);
        wheel.setScaleY(0.9f);
        try {
            wm.addView(wheel, menuLp);
        } catch (Exception e) {
            menuOpen = false;
            menu = null;
            removeMenu();
            return;
        }
        wheel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start();
    }

    private void highlight() {
        for (int i = 0; i < wheelBtns.length; i++) {
            View b = wheelBtns[i];
            if (b != null) {
                b.animate().scaleX(i == wheelHot ? 1.15f : 1f)
                        .scaleY(i == wheelHot ? 1.15f : 1f).setDuration(90).start();
            }
        }
    }

    private void openApp(String action) {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (action != null) {
            i.putExtra("pet_action", action);
        }
        startActivity(i);
    }

    private void hideMenuThenStop() {
        removeMenu();
        stopPet();
    }

    private void removeMenu() {
        if (menu != null) {
            try {
                wm.removeView(menu);
            } catch (Exception ignored) {
            }
            menu = null;
        }
        if (menuScrim != null) {
            try {
                wm.removeView(menuScrim);
            } catch (Exception ignored) {
            }
            menuScrim = null;
        }
        menuOpen = false;
    }

    private void stopPet() {
        stopForeground(true);
        stopSelf();
    }

    // ---------------- 工具 ----------------

    private void toast(String m) {
        android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int screenW() {
        return getResources().getDisplayMetrics().widthPixels;
    }

    private int screenH() {
        return getResources().getDisplayMetrics().heightPixels;
    }

    private android.content.SharedPreferences prefs() {
        return getSharedPreferences("prefs", MODE_PRIVATE);
    }

    private boolean hiddenToday() {
        return prefs().getLong("pet_hide_until", 0L) > System.currentTimeMillis();
    }

    private File petDir() {
        String path = prefs().getString("pet_dir", null);
        if (path == null) {
            return null;
        }
        File f = new File(path);
        return f.isDirectory() ? f : null;
    }

    private void startForeground() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "桌宠",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent i = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        int icon = getResources().getIdentifier("ic_launcher", "mipmap", getPackageName());
        b.setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_menu_info_details)
                .setContentTitle("桌宠在运行")
                .setContentText("点一下可以回到解压助手")
                .setOngoing(true)
                .setContentIntent(pi);
        startForeground(NOTIFY_ID, b.build());
    }

    /** 只画当前帧的小视图。 */
    private static class PetView extends View {
        private Bitmap bmp;
        private final Rect src = new Rect();
        private final Rect dst = new Rect();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

        PetView(Context c) {
            super(c);
        }

        void setFrame(Bitmap sheet, PetPack.Anim a, int frameIndex) {
            bmp = sheet;
            int[] fr = a.frames.get(Math.min(frameIndex, a.frames.size() - 1));
            int cell = fr[0];
            int col = cell % a.cols;
            int row = cell / a.cols;
            src.set(col * a.frameW, row * a.frameH,
                    (col + 1) * a.frameW, (row + 1) * a.frameH);
            dst.set(0, 0, getWidth(), getHeight());
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (bmp == null || bmp.isRecycled() || src.isEmpty()) {
                return;
            }
            canvas.drawBitmap(bmp, src, dst, paint);
        }
    }
}
