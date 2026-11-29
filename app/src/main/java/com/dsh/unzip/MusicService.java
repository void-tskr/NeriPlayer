package com.dsh.unzip;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.IBinder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 后台音乐播放：通知栏可暂停/切歌，退出 App 继续放。 */
public class MusicService extends Service {

    static final String ACTION_SET = "com.dsh.unzip.music.SET";
    static final String ACTION_TOGGLE = "com.dsh.unzip.music.TOGGLE";
    static final String ACTION_NEXT = "com.dsh.unzip.music.NEXT";
    static final String ACTION_PREV = "com.dsh.unzip.music.PREV";
    static final String ACTION_STOP = "com.dsh.unzip.music.STOP";
    static final String ACTION_SEEK = "com.dsh.unzip.music.SEEK";
    static final String ACTION_SHUFFLE = "com.dsh.unzip.music.SHUFFLE";
    static final String ACTION_REPEAT = "com.dsh.unzip.music.REPEAT";
    static final String EXTRA_PATHS = "paths";
    static final String EXTRA_INDEX = "index";
    static final String EXTRA_MS = "ms";

    private static final String CHANNEL = "music";
    private static final int NOTIFY_ID = 8201;

    private static MusicService instance;

    private MediaPlayer mp;
    private android.media.session.MediaSession session;
    private final List<File> playlist = new ArrayList<>();
    private int index;
    private boolean shuffle;
    private int repeat = 1;
    private boolean prepared;
    private boolean foreground;

    static boolean isPlaying() {
        return instance != null && instance.mp != null && instance.prepared
                && instance.mp.isPlaying();
    }

    static int position() {
        if (instance == null || instance.mp == null || !instance.prepared) {
            return 0;
        }
        try {
            return instance.mp.getCurrentPosition();
        } catch (Exception e) {
            return 0;
        }
    }

    static int duration() {
        if (instance == null || instance.mp == null || !instance.prepared) {
            return 0;
        }
        try {
            return instance.mp.getDuration();
        } catch (Exception e) {
            return 0;
        }
    }

    static List<File> queue() {
        return instance == null ? new ArrayList<File>() : instance.playlist;
    }

    static File currentFile() {
        if (instance == null || instance.playlist.isEmpty()) {
            return null;
        }
        return instance.playlist.get(instance.index);
    }

    static int currentIndex() {
        return instance == null ? -1 : instance.index;
    }

    static boolean shuffleOn() {
        return instance != null && instance.shuffle;
    }

    static int repeatMode() {
        return instance == null ? 1 : instance.repeat;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        mp = new MediaPlayer();
        mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            public void onPrepared(MediaPlayer m) {
                prepared = true;
                m.start();
                updateNotification();
                updateSession();
            }
        });
        setupSession();
        mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            public void onCompletion(MediaPlayer m) {
                if (repeat == 2) {
                    m.seekTo(0);
                    m.start();
                    updateSession();
                } else {
                    next();
                }
            }
        });
        mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            public boolean onError(MediaPlayer m, int what, int extra) {
                prepared = false;
                return false;
            }
        });
        startForeground();
    }

    private void setupSession() {
        try {
            session = new android.media.session.MediaSession(this, "dsh-music");
            session.setCallback(new android.media.session.MediaSession.Callback() {
                @Override
                public void onPlay() {
                    if (mp != null && prepared && !mp.isPlaying()) {
                        mp.start();
                        updateNotification();
                        updateSession();
                    }
                }

                @Override
                public void onPause() {
                    if (mp != null && prepared && mp.isPlaying()) {
                        mp.pause();
                        updateNotification();
                        updateSession();
                    }
                }

                @Override
                public void onSkipToNext() {
                    next();
                }

                @Override
                public void onSkipToPrevious() {
                    prev();
                }

                @Override
                public void onSeekTo(long pos) {
                    if (mp != null && prepared) {
                        mp.seekTo((int) pos);
                        updateSession();
                    }
                }
            });
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            session.setSessionActivity(PendingIntent.getActivity(this, 10, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            session.setActive(true);
        } catch (Exception ignored) {
        }
    }

    private void updateSession() {
        if (session == null) {
            return;
        }
        try {
            long actions = android.media.session.PlaybackState.ACTION_PLAY
                    | android.media.session.PlaybackState.ACTION_PAUSE
                    | android.media.session.PlaybackState.ACTION_PLAY_PAUSE
                    | android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT
                    | android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | android.media.session.PlaybackState.ACTION_SEEK_TO;
            int state = isPlaying()
                    ? android.media.session.PlaybackState.STATE_PLAYING
                    : android.media.session.PlaybackState.STATE_PAUSED;
            session.setPlaybackState(new android.media.session.PlaybackState.Builder()
                    .setActions(actions)
                    .setState(state, position(), 1f)
                    .build());
            File f = currentFile();
            if (f != null) {
                session.setMetadata(new android.media.MediaMetadata.Builder()
                        .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, f.getName())
                        .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, duration())
                        .build());
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        instance = null;
        if (session != null) {
            try {
                session.setActive(false);
                session.release();
            } catch (Exception ignored) {
            }
        }
        try {
            mp.release();
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            return START_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_SET.equals(action)) {
            playlist.clear();
            String[] paths = intent.getStringArrayExtra(EXTRA_PATHS);
            if (paths != null) {
                for (String p : paths) {
                    playlist.add(new File(p));
                }
            }
            index = intent.getIntExtra(EXTRA_INDEX, 0);
            play();
        } else if (ACTION_TOGGLE.equals(action)) {
            toggle();
        } else if (ACTION_NEXT.equals(action)) {
            next();
        } else if (ACTION_PREV.equals(action)) {
            prev();
        } else if (ACTION_SEEK.equals(action)) {
            if (mp != null && prepared) {
                mp.seekTo(Math.max(0, intent.getIntExtra(EXTRA_MS, 0)));
            }
        } else if (ACTION_SHUFFLE.equals(action)) {
            shuffle = !shuffle;
            updateNotification();
        } else if (ACTION_REPEAT.equals(action)) {
            repeat = (repeat + 1) % 3;
            updateNotification();
        } else if (ACTION_STOP.equals(action)) {
            stopSelf();
        }
        return START_STICKY;
    }

    private void play() {
        if (playlist.isEmpty()) {
            return;
        }
        if (index < 0) {
            index = 0;
        }
        if (index >= playlist.size()) {
            index = 0;
        }
        prepared = false;
        try {
            mp.reset();
            mp.setDataSource(playlist.get(index).getAbsolutePath());
            mp.prepareAsync();
            updateNotification();
        } catch (Exception e) {
            prepared = false;
        }
    }

    private void toggle() {
        if (mp == null) {
            return;
        }
        if (prepared && mp.isPlaying()) {
            mp.pause();
        } else if (prepared) {
            mp.start();
        } else {
            play();
        }
        updateNotification();
        updateSession();
    }

    private void next() {
        if (playlist.isEmpty()) {
            return;
        }
        if (shuffle && playlist.size() > 1) {
            int n = index;
            while (n == index) {
                n = (int) (Math.random() * playlist.size());
            }
            index = n;
        } else {
            if (index == playlist.size() - 1 && repeat == 0) {
                index = playlist.size() - 1;
                prepared = false;
                return;
            }
            index = (index + 1) % playlist.size();
        }
        play();
    }

    private void prev() {
        if (playlist.isEmpty()) {
            return;
        }
        if (mp != null && prepared && mp.getCurrentPosition() > 3000) {
            mp.seekTo(0);
            return;
        }
        index = (index - 1 + playlist.size()) % playlist.size();
        play();
    }

    private void startForeground() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "音乐播放",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        startForeground(NOTIFY_ID, buildNotification());
        foreground = true;
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("music_open", true);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        File f = currentFile();
        String title = f == null ? "未在播放" : f.getName();
        String text = isPlaying() ? "正在播放" : "已暂停";

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        int icon = getResources().getIdentifier("ic_launcher", "mipmap", getPackageName());
        b.setSmallIcon(icon != 0 ? icon : android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pi)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setVisibility(Notification.VISIBILITY_PUBLIC);

        b.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_media_previous, "上一首",
                PendingIntent.getService(this, 1,
                        new Intent(this, MusicService.class).setAction(ACTION_PREV),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());
        b.addAction(new Notification.Action.Builder(
                isPlaying() ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                isPlaying() ? "暂停" : "播放",
                PendingIntent.getService(this, 2,
                        new Intent(this, MusicService.class).setAction(ACTION_TOGGLE),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());
        b.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_media_next, "下一首",
                PendingIntent.getService(this, 3,
                        new Intent(this, MusicService.class).setAction(ACTION_NEXT),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build());

        if (session != null) {
            try {
                b.setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
            } catch (Exception ignored) {
            }
        }
        return b.build();
    }

    private void updateNotification() {
        if (!foreground) {
            return;
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTIFY_ID, buildNotification());
        } catch (Exception ignored) {
        }
    }
}
