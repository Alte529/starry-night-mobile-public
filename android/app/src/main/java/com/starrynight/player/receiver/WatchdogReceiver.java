package com.starrynight.player.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.starrynight.player.service.MusicService;
import androidx.core.content.ContextCompat;
import java.io.File;

/**
 * 看门狗兜底：进程/服务被系统彻底回收后，由 AlarmManager 定时唤醒；
 * 仅当存在持久化播放状态且上次在播时拉起播放服务，避免空挂前台通知。
 */
public class WatchdogReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (MusicService.getInstance() != null) return;
        File state = new File(context.getFilesDir(), MusicService.STATE_FILE);
        if (!state.exists()) return;
        try {
            ContextCompat.startForegroundService(context, new Intent(context, MusicService.class));
        } catch (Exception ignored) {
            // 后台启动前台服务受限等异常静默忽略，下个周期再试
        }
    }
}
