package com.starrynight.player.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.app.AlarmManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.MediaMetadataRetriever;
import android.media.audiofx.PresetReverb;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.media.session.MediaButtonReceiver;
import com.starrynight.player.MainActivity;
import com.starrynight.player.widget.MusicWidgetProvider;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONObject;

/**
 * 离线播放前台服务：MediaPlayer 内核 + MediaSessionCompat 媒体键/线控 + 通知栏控件 + 音频焦点。
 * 状态/进度/切歌/结束通过 {@link PlayerListener} 推给 Capacitor 插件层。
 */
public class MusicService extends Service {

    public static final String CHANNEL_ID = "starrynight_playback";
    private static final int NOTIF_ID = 1001;
    public static final String STATE_FILE = "playback_state.json";
    public static final int REPEAT_OFF = 0;
    public static final int REPEAT_ONE = 1;

    // 看门狗：进程/服务被回收后由系统重建，按持久化状态续播
    private static final long WATCHDOG_INTERVAL_MS = 30_000L;
    private static final long WATCHDOG_ALARM_INTERVAL_MS = 15 * 60_000L;

    public interface PlayerListener {
        void onStateChanged(boolean playing, long position, long duration);
        void onTrackChanged(JSONObject track);
        void onEnded();
    }

    private static final CopyOnWriteArrayList<PlayerListener> LISTENERS = new CopyOnWriteArrayList<>();

    public static void addListener(PlayerListener l) { if (l != null) LISTENERS.addIfAbsent(l); }
    public static void removeListener(PlayerListener l) { LISTENERS.remove(l); }

    public static void start(Context context) {
        Intent i = new Intent(context, MusicService.class);
        ContextCompat.startForegroundService(context, i);
    }

    private static MusicService instance;

    public static MusicService getInstance() { return instance; }

    public static void setQueueStatic(List<JSONObject> tracks, int startIndex) {
        if (instance != null) instance.setQueue(tracks, startIndex);
    }

    public static void playTrackStatic(JSONObject track) {
        if (instance != null) instance.playTrack(track);
    }
    public static void togglePlayStatic() { if (instance != null) instance.togglePlay(); }
    public static void nextStatic() { if (instance != null) instance.next(); }
    public static void prevStatic() { if (instance != null) instance.prev(); }
    public static void seekToStatic(long ms) { if (instance != null) instance.seekTo(ms); }
    public static void setRepeatStatic(int mode) { if (instance != null) instance.setRepeatMode(mode); }
    public static void setReverbStatic(boolean on) { if (instance != null) instance.setReverb(on); }

    private MediaPlayer player;
    private MediaSessionCompat session;
    private AudioManager audioManager;
    private Handler progressHandler;
    private Runnable progressTick;
    private Runnable watchdogTick;

    private PresetReverb reverb;
    private boolean reverbOn = false;

    private final List<JSONObject> queue = new ArrayList<>();
    private int currentIndex = -1;
    private int repeatMode = REPEAT_OFF;
    private boolean playing = false;
    private long durationMs = 0;
    private String currentCoverPath;

    // 服务重建时待恢复的播放位置与是否续播
    private long pendingPosition = 0;
    private boolean pendingPlay = false;

    private final AudioManager.OnAudioFocusChangeListener focusListener = focusChange -> {
        switch (focusChange) {
            case AudioManager.AUDIOFOCUS_LOSS:
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                pause();
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                if (!playing && currentIndex >= 0) play();
                break;
            default:
                break;
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        progressHandler = new Handler(Looper.getMainLooper());

        session = new MediaSessionCompat(this, "StarryNightSession");
        session.setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(mediaSessionCallback);
        session.setActive(true);
        // 媒体键/耳机按键接收器：线控与蓝牙按键经 MediaButtonReceiver 回调进 session
        PendingIntent mediaButtonIntent = PendingIntent.getBroadcast(this, 0,
                new Intent(this, MediaButtonReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        session.setMediaButtonReceiver(mediaButtonIntent);

        createNotificationChannel();
        setupProgressTick();
        // 启动即挂前台占位通知，避免 Android 14+ 未及时 startForeground 超时崩溃
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        // 服务被系统回收后重建：恢复上次曲目、进度与播放状态
        restoreState();
        setupWatchdog();
        scheduleWatchdogAlarm();
        MusicWidgetProvider.refresh(this);
    }

    private void setupProgressTick() {
        progressTick = new Runnable() {
            @Override
            public void run() {
                if (player != null && playing) {
                    long pos = player.getCurrentPosition();
                    dispatchState(pos, durationMs);
                    progressHandler.postDelayed(this, 500);
                }
            }
        };
    }

    // ---- 队列与播放控制（供插件调用）----

    public synchronized void setQueue(List<JSONObject> tracks, int startIndex) {
        JSONObject recovered = (currentIndex >= 0 && currentIndex < queue.size())
                ? queue.get(currentIndex) : null;
        queue.clear();
        if (tracks != null) queue.addAll(tracks);
        if (startIndex >= 0 && startIndex < queue.size()) {
            // 显式指定曲目播放：从头播，重置位置
            currentIndex = startIndex;
            pendingPosition = 0;
            pendingPlay = true;
            loadAndPlay(queue.get(currentIndex));
        } else {
            // 只推队列不切歌：对齐到恢复曲目在新队列里的位置，保留恢复的进度/播放态
            if (recovered != null) {
                int rid = recovered.optInt("id", -1);
                int found = -1;
                for (int i = 0; i < queue.size(); i++) {
                    if (queue.get(i).optInt("id", -1) == rid) { found = i; break; }
                }
                currentIndex = found >= 0 ? found : (queue.isEmpty() ? -1 : 0);
            } else if (player == null) {
                currentIndex = queue.isEmpty() ? -1 : 0;
            }
        }
    }

    public synchronized void playTrack(JSONObject track) {
        int idx = queue.indexOf(track);
        if (idx < 0) {
            queue.add(track);
            idx = queue.size() - 1;
        }
        currentIndex = idx;
        pendingPosition = 0;
        pendingPlay = true;
        loadAndPlay(track);
    }

    public void togglePlay() {
        if (playing) pause();
        else play();
    }

    public void play() {
        if (player == null || currentIndex < 0) return;
        if (audioManager != null) {
            audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        player.start();
        playing = true;
        refreshSessionState();
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        progressHandler.removeCallbacks(progressTick);
        progressHandler.post(progressTick);
        dispatchState(player.getCurrentPosition(), durationMs);
        saveState();
        MusicWidgetProvider.refresh(this);
    }

    public void pause() {
        if (player != null && playing) {
            player.pause();
        }
        playing = false;
        progressHandler.removeCallbacks(progressTick);
        refreshSessionState();
        refreshNotification();
        dispatchState(player != null ? player.getCurrentPosition() : 0, durationMs);
        saveState();
        MusicWidgetProvider.refresh(this);
    }

    public synchronized void next() {
        if (queue.isEmpty()) return;
        int next = currentIndex + 1;
        if (next >= queue.size()) next = 0;
        currentIndex = next;
        pendingPosition = 0;
        pendingPlay = true;
        loadAndPlay(queue.get(currentIndex));
    }

    public synchronized void prev() {
        if (queue.isEmpty()) return;
        int prev = currentIndex - 1;
        if (prev < 0) prev = queue.size() - 1;
        currentIndex = prev;
        pendingPosition = 0;
        pendingPlay = true;
        loadAndPlay(queue.get(currentIndex));
    }

    public void seekTo(long ms) {
        if (player == null) return;
        long target = Math.max(0, Math.min(ms, durationMs > 0 ? durationMs : ms));
        try {
            player.seekTo(target, MediaPlayer.SEEK_CLOSEST_SYNC);
        } catch (Exception e) {
            player.seekTo((int) target);
        }
        dispatchState(player.getCurrentPosition(), durationMs);
    }

    public void setRepeatMode(int mode) {
        this.repeatMode = mode == REPEAT_ONE ? REPEAT_ONE : REPEAT_OFF;
        saveState();
        // 回推状态，让 Web 循环键高亮与原生一致
        dispatchState(player != null ? player.getCurrentPosition() : 0, durationMs);
    }

    public void setReverb(boolean on) {
        this.reverbOn = on;
        applyReverb();
    }

    /** 把预设混响挂到当前播放器音频会话；未就绪时记录开关，待 onPrepared 后再挂。 */
    private void applyReverb() {
        if (player == null) return;
        try {
            if (reverb == null) {
                reverb = new PresetReverb(0, player.getAudioSessionId());
                reverb.setPreset(PresetReverb.PRESET_MEDIUMROOM);
            }
            reverb.setEnabled(reverbOn);
        } catch (Exception ignored) {}
    }

    public int getRepeatMode() { return repeatMode; }
    public int currentIndex() { return currentIndex; }
    public JSONObject currentTrack() {
        if (currentIndex >= 0 && currentIndex < queue.size()) return queue.get(currentIndex);
        return null;
    }
    public boolean isPlaying() { return playing; }

    public JSONObject getState() {
        JSONObject s = new JSONObject();
        try {
            s.put("playing", playing);
            s.put("position", player != null ? player.getCurrentPosition() : 0);
            s.put("duration", durationMs);
            s.put("repeatMode", repeatMode);
            s.put("index", currentIndex);
            if (currentIndex >= 0 && currentIndex < queue.size()) s.put("track", queue.get(currentIndex));
        } catch (Exception ignored) {}
        return s;
    }

    private void loadAndPlay(JSONObject track) {
        if (track == null) return;
        releasePlayer();

        String src = track.optString("src", "");
        File audio = new File(getFilesDir(), src);
        if (!audio.exists()) {
            // 兜底：直接用绝对路径
            audio = new File(src);
            if (!audio.exists()) {
                dispatchTrack(track);
                return;
            }
        }

        player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setDataSource(this, Uri.fromFile(audio));
            player.setOnPreparedListener(mp -> {
                durationMs = mp.getDuration();
                dispatchTrack(track);
                if (pendingPosition > 0) {
                    mp.seekTo((int) Math.min(pendingPosition, durationMs));
                }
                if (pendingPlay) {
                    mp.start();
                    playing = true;
                } else {
                    playing = false;
                }
                applyReverb();
                refreshSessionState();
                startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                progressHandler.removeCallbacks(progressTick);
                if (playing) progressHandler.post(progressTick);
                dispatchState(player != null ? player.getCurrentPosition() : 0, durationMs);
                saveState();
            });
            player.setOnCompletionListener(mp -> onCompletion());
            player.setOnErrorListener((mp, what, extra) -> {
                playing = false;
                dispatchState(0, durationMs);
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) {
            releasePlayer();
        }
    }

    private void onCompletion() {
        if (repeatMode == REPEAT_ONE) {
            if (player != null) {
                player.seekTo(0);
                player.start();
                playing = true;
            }
            dispatchState(0, durationMs);
            return;
        }
        // 顺序列表循环：下一首；队尾由 next() 环绕回第一首，不暂停结束
        next();
    }

    private void releasePlayer() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            player.release();
            player = null;
        }
        if (reverb != null) {
            try { reverb.release(); } catch (Exception ignored) {}
            reverb = null;
        }
        playing = false;
        durationMs = 0;
    }

    // ---- 播放状态持久化 / 服务重建续播（看门狗）----

    private void saveState() {
        try {
            JSONObject track = currentTrack();
            JSONObject state = new JSONObject();
            state.put("index", currentIndex);
            state.put("position", player != null ? player.getCurrentPosition() : 0);
            state.put("playing", playing);
            state.put("repeatMode", repeatMode);
            if (track != null) state.put("track", track);
            else state.put("track", JSONObject.NULL);
            File f = new File(getFilesDir(), STATE_FILE);
            File tmp = new File(getFilesDir(), STATE_FILE + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(state.toString(2).getBytes("UTF-8"));
            out.flush();
            out.getFD().sync();
            out.close();
            try {
                java.nio.file.Files.move(tmp.toPath(), f.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicFail) {
                java.nio.file.Files.copy(tmp.toPath(), f.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                if (tmp.exists()) tmp.delete();
            }
        } catch (Exception ignored) {}
    }

    private void clearState() {
        try {
            File f = new File(getFilesDir(), STATE_FILE);
            if (f.exists()) f.delete();
        } catch (Exception ignored) {}
    }

    private void restoreState() {
        File f = new File(getFilesDir(), STATE_FILE);
        if (!f.exists()) return;
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            JSONObject state = new JSONObject(new String(out.toByteArray(), "UTF-8"));
            repeatMode = state.optInt("repeatMode", REPEAT_OFF);
            JSONObject track = state.optJSONObject("track");
            if (track == null) return;
            queue.clear();
            queue.add(track);
            currentIndex = 0;
            pendingPosition = state.optLong("position", 0);
            pendingPlay = state.optBoolean("playing", false);
            loadAndPlay(track);
        } catch (Exception ignored) {}
    }

    private void setupWatchdog() {
        watchdogTick = new Runnable() {
            @Override
            public void run() {
                // 存活期心跳：播放内核意外丢失时按持久化状态自愈
                if (playing && player == null) restoreState();
                progressHandler.postDelayed(this, WATCHDOG_INTERVAL_MS);
            }
        };
        progressHandler.postDelayed(watchdogTick, WATCHDOG_INTERVAL_MS);
    }

    private void scheduleWatchdogAlarm() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(this, com.starrynight.player.receiver.WatchdogReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(this, 0, i,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + WATCHDOG_ALARM_INTERVAL_MS, pi);
        } catch (Exception ignored) {}
    }

    // ---- MediaSession 回调（媒体键 / 蓝牙线控 / 通知控件）----

    private final MediaSessionCompat.Callback mediaSessionCallback = new MediaSessionCompat.Callback() {
        @Override
        public void onPlay() { play(); }
        @Override
        public void onPause() { pause(); }
        @Override
        public void onSkipToNext() { next(); }
        @Override
        public void onSkipToPrevious() { prev(); }
        @Override
        public void onSeekTo(long pos) { seekTo(pos); }
        @Override
        public void onStop() { pause(); stopSelf(); }
    };

    private void refreshSessionState() {
        if (session == null) return;
        int state = playing ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED;
        session.setPlaybackState(new PlaybackStateCompat.Builder()
                .setState(state, player != null ? player.getCurrentPosition() : 0, 1.0f)
                .setActions(PlaybackStateCompat.ACTION_PLAY | PlaybackStateCompat.ACTION_PAUSE
                        | PlaybackStateCompat.ACTION_SKIP_TO_NEXT | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackStateCompat.ACTION_SEEK_TO)
                .build());
    }

    private void dispatchTrack(JSONObject track) {
        refreshMetadata(track);
        for (PlayerListener l : LISTENERS) l.onTrackChanged(track);
        try {
            Notification n = buildNotification();
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, n);
        } catch (Exception ignored) {}
        MusicWidgetProvider.refresh(this);
    }

    private void dispatchState(long position, long duration) {
        for (PlayerListener l : LISTENERS) l.onStateChanged(playing, position, duration);
    }

    private void refreshMetadata(JSONObject track) {
        if (session == null || track == null) return;
        String coverRel = track.optString("cover", "");
        Bitmap art = null;
        if (!coverRel.isEmpty()) {
            File cf = new File(getFilesDir(), coverRel);
            if (!cf.exists()) cf = new File(coverRel);
            if (cf.exists()) art = decodeBitmap(cf, 256);
        }
        currentCoverPath = coverRel;
        MediaMetadataCompat.Builder b = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, track.optString("title", "未知曲目"))
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, track.optString("artist", ""))
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs);
        if (art != null) b.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(b.build());
    }

    private Bitmap decodeBitmap(File f, int req) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        int sample = 1;
        while (o.outWidth / sample > req) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
    }

    // ---- 通知 ----

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "播放控制", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("音乐后台播放与媒体控制");
        ch.setShowBadge(true);
        ch.setVibrationPattern(new long[]{0L});
        nm.createNotificationChannel(ch);
    }

    private void refreshNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) {}
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        JSONObject track = currentIndex >= 0 && currentIndex < queue.size() ? queue.get(currentIndex) : new JSONObject();
        String title = track.optString("title", "Starry Night");
        String artist = track.optString("artist", "");

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(artist)
                .setContentIntent(contentIntent)
                .setSmallIcon(android.R.drawable.stat_sys_headset)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                        .setMediaSession(session != null ? session.getSessionToken() : null)
                        .setShowActionsInCompactView(0, 1, 2));

        // 封面兜底：写入通知 largeIcon（部分 ROM 不渲染 metadata albumArt）
        String coverRel = track.optString("cover", "");
        if (!coverRel.isEmpty()) {
            File cf = new File(getFilesDir(), coverRel);
            if (!cf.exists()) cf = new File(coverRel);
            if (cf.exists()) {
                Bitmap art = decodeBitmap(cf, 256);
                if (art != null) b.setLargeIcon(art);
            }
        }

        b.addAction(android.R.drawable.ic_media_previous, "上一首",
                transportPendingIntent("prev"));
        b.addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                playing ? "暂停" : "播放", transportPendingIntent("toggle"));
        b.addAction(android.R.drawable.ic_media_next, "下一首",
                transportPendingIntent("next"));

        return b.build();
    }

    private PendingIntent transportPendingIntent(String action) {
        Intent i = new Intent(this, MusicService.class);
        i.setAction("com.starrynight.player." + action);
        return PendingIntent.getService(this, action.hashCode(), i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 先交给 MediaButtonReceiver 解析媒体键/耳机按键，回调进 session callback
        if (session != null) MediaButtonReceiver.handleIntent(session, intent);
        if (intent != null && intent.getAction() != null) {
            switch (intent.getAction()) {
                case "com.starrynight.player.prev": prev(); break;
                case "com.starrynight.player.next": next(); break;
                case "com.starrynight.player.toggle": togglePlay(); break;
                default: break;
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 划掉任务不终止播放；保留看门狗 Alarm，进程被回收后可拉起续播
        scheduleWatchdogAlarm();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        releasePlayer();
        if (progressHandler != null) {
            progressHandler.removeCallbacks(progressTick);
            if (watchdogTick != null) progressHandler.removeCallbacks(watchdogTick);
        }
        if (session != null) { session.setActive(false); session.release(); }
        if (reverb != null) { try { reverb.release(); } catch (Exception ignored) {} reverb = null; }
        if (audioManager != null) audioManager.abandonAudioFocus(focusListener);
        super.onDestroy();
    }
}
