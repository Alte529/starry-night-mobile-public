package com.starrynight.player.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.starrynight.player.service.MusicService;
import androidx.core.content.ContextCompat;
import java.io.File;

/**
 * 开机自启接收器。
 * 手机重启后 AlarmManager 已设闹钟会被系统清空，看门狗无法兜底；由 BOOT_COMPLETED（含锁定后启动）
 * 拉起播放服务，服务 onCreate 恢复上次曲目/进度/播放态并重建 MediaSession 与通知。
 * 无可恢复持久化状态时不拉起服务，避免空挂前台通知。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.LOCKED_BOOT_COMPLETED".equals(action)) {
            return;
        }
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
