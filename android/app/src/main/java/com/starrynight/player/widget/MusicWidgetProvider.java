package com.starrynight.player.widget;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.widget.RemoteViews;
import com.starrynight.player.MainActivity;
import com.starrynight.player.R;
import com.starrynight.player.service.MusicService;
import java.io.File;
import org.json.JSONObject;

/**
 * 桌面原子组件：显示当前歌名/歌手/封面，组件内上一首 / 播放暂停 / 下一首。
 * 按钮通过 PendingIntent 直接驱动 {@link MusicService}；状态变化由 Service 调 {@link #refresh(Context)} 主动刷新。
 */
public class MusicWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] widgetIds) {
        for (int id : widgetIds) {
            manager.updateAppWidget(id, buildViews(context));
        }
    }

    private RemoteViews buildViews(Context context) {
        RemoteViews rv = new RemoteViews(context.getPackageName(), R.layout.widget_music);

        MusicService s = MusicService.getInstance();
        String title = "未在播放";
        String artist = "";
        boolean playing = false;
        String coverRel = "";
        if (s != null) {
            JSONObject track = s.currentTrack();
            if (track != null) {
                title = track.optString("title", "未知曲目");
                artist = track.optString("artist", "");
                coverRel = track.optString("cover", "");
            }
            playing = s.isPlaying();
        }

        rv.setTextViewText(R.id.widget_title, title);
        rv.setTextViewText(R.id.widget_artist, artist);
        rv.setImageViewResource(R.id.widget_play,
                playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);

        Bitmap art = decodeCover(context, coverRel);
        if (art != null) {
            rv.setImageViewBitmap(R.id.widget_cover, art);
        }

        rv.setOnClickPendingIntent(R.id.widget_prev, pendingService(context, "com.starrynight.player.prev"));
        rv.setOnClickPendingIntent(R.id.widget_play, pendingService(context, "com.starrynight.player.toggle"));
        rv.setOnClickPendingIntent(R.id.widget_next, pendingService(context, "com.starrynight.player.next"));

        PendingIntent openApp = PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        rv.setOnClickPendingIntent(R.id.widget_cover, openApp);
        rv.setOnClickPendingIntent(R.id.widget_title, openApp);
        return rv;
    }

    private PendingIntent pendingService(Context context, String action) {
        Intent i = new Intent(context, MusicService.class);
        i.setAction(action);
        return PendingIntent.getService(context, action.hashCode(), i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Bitmap decodeCover(Context context, String rel) {
        if (rel == null || rel.isEmpty()) return null;
        File f = new File(context.getFilesDir(), rel);
        if (!f.exists()) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outWidth / sample > 96) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
        } catch (Exception e) {
            return null;
        }
    }

    /** 供 Service 在切歌 / 播放状态变化时刷新所有已添加的组件。 */
    public static void refresh(Context context) {
        if (context == null) return;
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        ComponentName cn = new ComponentName(context, MusicWidgetProvider.class);
        int[] ids = manager.getAppWidgetIds(cn);
        RemoteViews rv = new MusicWidgetProvider().buildViews(context);
        for (int id : ids) {
            manager.updateAppWidget(id, rv);
        }
    }
}
