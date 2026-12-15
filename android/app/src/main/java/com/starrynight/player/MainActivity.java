package com.starrynight.player;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.getcapacitor.BridgeActivity;
import com.starrynight.player.plugin.LibraryPlugin;
import com.starrynight.player.plugin.PlayerPlugin;

public class MainActivity extends BridgeActivity {

    private static final int REQ_NOTIFICATION = 1001;
    private static final String BG = "#0b1626";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 尽早启用 edge-to-edge，避免主题/布局在系统栏预留内边距
        applyEdgeToEdge();
    }

    @Override
    public void load() {
        registerPlugin(PlayerPlugin.class);
        registerPlugin(LibraryPlugin.class);
        super.load();
        // BridgeActivity.onCreate 会把主题强制覆盖成库内 NoActionBar，这里恢复我们的透明深色主题
        setTheme(R.style.AppTheme);
        applyEdgeToEdge();
        lockDownWebView();
    }

    /** 真正 edge-to-edge：内容延伸到状态栏/导航栏之后，系统栏背景透明；深色背景上状态栏图标用浅色。 */
    private void applyEdgeToEdge() {
        Window w = getWindow();
        if (w == null) return;
        // 让 DecorView 不自动为系统栏预留内边距，内容可铺到状态栏/导航栏后方
        WindowCompat.setDecorFitsSystemWindows(w, false);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        // 清除 DecorView 可能残留的系统栏内边距，背景统一为页面深色
        View decor = w.getDecorView();
        decor.setBackgroundColor(Color.parseColor(BG));
        decor.setPadding(0, 0, 0, 0);
        WebView web = (getBridge() != null) ? getBridge().getWebView() : null;
        if (web != null) {
            web.setBackgroundColor(Color.parseColor(BG));
            web.setPadding(0, 0, 0, 0);
        }
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(w, decor);
        if (controller != null) {
            // false = 状态栏/导航栏图标用浅色（适配深色背景）
            controller.setAppearanceLightStatusBars(false);
            controller.setAppearanceLightNavigationBars(false);
            // 隐藏底部手势导航指示条（灰色横条），不显示在页面上
            controller.hide(WindowInsetsCompat.Type.navigationBars());
        }
        // 焦点/弹窗/返回后系统可能重新显示导航栏，insets 回调里反复重藏
        decor.setOnApplyWindowInsetsListener((v, insets) -> {
            WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, v);
            if (c != null) c.hide(WindowInsetsCompat.Type.navigationBars());
            return insets;
        });
        decor.requestApplyInsets();
    }

    @Override
    public void onResume() {
        super.onResume();
        // 回到前台再次隐藏底部导航手势条
        applyEdgeToEdge();
        ensureNotificationPermission();
        // 从系统通知设置返回 App 后，主动通知 Web 复查权限并收起残留提示条
        notifyWebRefresh();
    }

    private void notifyWebRefresh() {
        if (getBridge() == null || getBridge().getWebView() == null) return;
        getBridge().getWebView().evaluateJavascript(
                "window.refreshNotificationPermission && window.refreshNotificationPermission();", null);
    }

    /** Activity 就绪后兜底申请通知权限：插件 load 时机可能早于 Activity attach，导致权限申请被跳过。 */
    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATION);
        }
    }

    /** 关闭 WebView 跨域文件访问，防止本地页面被读取/跨目录访问私有文件。 */
    private void lockDownWebView() {
        WebView.setWebContentsDebuggingEnabled(false);
        if (getBridge() == null || getBridge().getWebView() == null) return;
        WebView web = getBridge().getWebView();
        web.setBackgroundColor(Color.parseColor("#0b1626"));
        WebSettings s = web.getSettings();
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
    }
}
