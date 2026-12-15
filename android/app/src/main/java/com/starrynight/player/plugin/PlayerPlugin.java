package com.starrynight.player.plugin;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.PluginMethod;
import com.starrynight.player.service.MusicService;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/**
 * 播放控制桥接：委托给 {@link MusicService}，并把状态/进度/切歌/结束事件推给 Web 层。
 */
@CapacitorPlugin(name = "PlayerPlugin")
public class PlayerPlugin extends Plugin {

    private final MusicService.PlayerListener listener = new MusicService.PlayerListener() {
        @Override
        public void onStateChanged(boolean playing, long position, long duration) {
            JSObject d = new JSObject();
            d.put("playing", playing);
            d.put("position", position);
            d.put("duration", duration);
            MusicService s = MusicService.getInstance();
            if (s != null) {
                d.put("repeatMode", s.getRepeatMode());
                d.put("index", s.currentIndex());
            }
            notifyListeners("onState", d);
        }

        @Override
        public void onTrackChanged(JSONObject track) {
            JSObject d = new JSObject();
            d.put("track", track);
            notifyListeners("onTrack", d);
        }

        @Override
        public void onEnded() {
            notifyListeners("onEnded", new JSObject());
        }
    };

    @Override
    public void load() {
        MusicService.addListener(listener);
        MusicService.start(getContext());
        // Android 13+ 通知权限需运行时申请，否则媒体通知控件不显示
        if (Build.VERSION.SDK_INT >= 33 && getActivity() != null) {
            if (getContext().checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                getActivity().requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1001);
            }
        }
    }

    @PluginMethod
    public void setQueue(PluginCall call) {
        JSArray arr = call.getArray("tracks");
        List<JSONObject> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) list.add(o);
            }
        }
        Integer idx = call.getInt("index", -1);
        MusicService.start(getContext());
        MusicService.setQueueStatic(list, idx == null ? -1 : idx);
        call.resolve();
    }

    @PluginMethod
    public void playTrack(PluginCall call) {
        JSObject track = call.getObject("track");
        if (track == null) {
            call.reject("缺少曲目数据");
            return;
        }
        MusicService.start(getContext());
        MusicService.playTrackStatic(track);
        call.resolve();
    }

    @PluginMethod
    public void togglePlay(PluginCall call) {
        MusicService.start(getContext());
        MusicService.togglePlayStatic();
        call.resolve();
    }

    @PluginMethod
    public void next(PluginCall call) {
        MusicService.nextStatic();
        call.resolve();
    }

    @PluginMethod
    public void prev(PluginCall call) {
        MusicService.prevStatic();
        call.resolve();
    }

    @PluginMethod
    public void seekTo(PluginCall call) {
        Integer position = call.getInt("position", 0);
        MusicService.seekToStatic(position == null ? 0 : position);
        call.resolve();
    }

    @PluginMethod
    public void setRepeat(PluginCall call) {
        Integer mode = call.getInt("mode", MusicService.REPEAT_OFF);
        MusicService.setRepeatStatic(mode == null ? MusicService.REPEAT_OFF : mode);
        call.resolve();
    }

    @PluginMethod
    public void setReverb(PluginCall call) {
        Boolean on = call.getBoolean("on", false);
        MusicService.setReverbStatic(on != null && on);
        call.resolve();
    }

    @PluginMethod
    public void getState(PluginCall call) {
        MusicService s = MusicService.getInstance();
        if (s == null) {
            JSObject empty = new JSObject();
            empty.put("playing", false);
            empty.put("position", 0);
            empty.put("duration", 0);
            empty.put("repeatMode", MusicService.REPEAT_OFF);
            empty.put("index", -1);
            call.resolve(empty);
            return;
        }
        try {
            call.resolve(JSObject.fromJSONObject(s.getState()));
        } catch (Exception e) {
            JSObject empty = new JSObject();
            empty.put("playing", false);
            empty.put("position", 0);
            empty.put("duration", 0);
            empty.put("repeatMode", MusicService.REPEAT_OFF);
            empty.put("index", -1);
            call.resolve(empty);
        }
    }

    @PluginMethod
    public void getNotificationPermission(PluginCall call) {
        JSObject res = new JSObject();
        if (Build.VERSION.SDK_INT < 33) {
            res.put("granted", true);
            res.put("denied", false);
            res.put("neverAskAgain", false);
            call.resolve(res);
            return;
        }
        int r = getContext().checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS);
        boolean granted = r == PackageManager.PERMISSION_GRANTED;
        boolean neverAsk = !granted && (getActivity() == null
                || !getActivity().shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS));
        res.put("granted", granted);
        res.put("denied", !granted);
        res.put("neverAskAgain", neverAsk);
        call.resolve(res);
    }

    @PluginMethod
    public void openNotificationSettings(PluginCall call) {
        try {
            Intent i = new Intent("android.settings.APP_NOTIFICATION_SETTINGS");
            i.putExtra("android.provider.extra.APP_PACKAGE", getContext().getPackageName());
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            call.reject(e.getMessage());
        }
    }

    @Override
    protected void handleOnDestroy() {
        MusicService.removeListener(listener);
    }
}
